package com.convx.music.desktop

import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackAudioStream
import com.convx.music.playback.PlaybackRequestTrack
import com.music.innertube.AudioStreamUnavailableException
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Fake googlevideo: ranged audio, expiring URLs, servers that ignore Range, errors and slow answers. */
private class FakeMediaServer {
    val files = ConcurrentHashMap<String, ByteArray>()
    /** Tokens that answer 403 once this many bytes of the file were served with them (URL "expired"). */
    val expireAfter = ConcurrentHashMap<String, Long>()
    val ignoreRange = ConcurrentHashMap.newKeySet<String>()
    val statusFor = ConcurrentHashMap<String, Int>()
    @Volatile var delayPerRequestMs = 0L
    val requests = CopyOnWriteArrayList<String>()
    val servedBytes = AtomicInteger()
    val concurrent = AtomicInteger()
    val maxConcurrent = AtomicInteger()
    private val servedPerToken = ConcurrentHashMap<String, Long>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange -> handle(exchange) }
        start()
    }
    val base get() = "http://127.0.0.1:${server.address.port}"

    fun url(name: String, token: String = "t1") = "$base/$name?token=$token"

    private fun handle(exchange: HttpExchange) {
        val active = concurrent.incrementAndGet()
        maxConcurrent.accumulateAndGet(active) { a, b -> maxOf(a, b) }
        try {
            val name = exchange.requestURI.path.removePrefix("/")
            val token = exchange.requestURI.query?.substringAfter("token=") ?: ""
            val range = exchange.requestHeaders.getFirst("Range")
            requests += "$name $token $range ua=${exchange.requestHeaders.getFirst("User-Agent")?.take(11)}"
            if (delayPerRequestMs > 0) Thread.sleep(delayPerRequestMs)
            statusFor[name]?.let { status -> exchange.sendResponseHeaders(status, -1); return }
            val data = files[name] ?: run { exchange.sendResponseHeaders(404, -1); return }
            val limit = expireAfter[token]
            if (limit != null && (servedPerToken[token] ?: 0L) >= limit) {
                exchange.sendResponseHeaders(403, -1); return
            }
            if (range == null || name in ignoreRange) {
                exchange.sendResponseHeaders(200, data.size.toLong())
                exchange.responseBody.use { it.write(data) }
                servedBytes.addAndGet(data.size)
                return
            }
            val (startText, endText) = range.removePrefix("bytes=").split("-")
            val start = startText.toLong()
            val end = minOf(endText.toLong(), data.size - 1L)
            val slice = data.copyOfRange(start.toInt(), end.toInt() + 1)
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${data.size}")
            exchange.sendResponseHeaders(206, slice.size.toLong())
            exchange.responseBody.use { it.write(slice) }
            servedBytes.addAndGet(slice.size)
            servedPerToken.merge(token, slice.size.toLong(), Long::plus)
        } finally {
            concurrent.decrementAndGet()
            exchange.close()
        }
    }

    fun stop() = server.stop(0)
}

/** Resolver double: hands out the fake server's URLs and counts calls; can be made to fail. */
private class FakeResolver(private val server: FakeMediaServer) : AudioStreamResolver {
    val calls = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile var failure: Throwable? = null
    var mimeType = "audio/mp4; codecs=\"mp4a.40.2\""
    /** Overrides [mimeType] for the n-th resolve of a track (1-based). */
    val mimeForCall = ConcurrentHashMap<Int, String>()
    var loudness: Double? = -3.5

    override suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream> {
        val count = calls.getOrPut(track.id) { AtomicInteger() }.incrementAndGet()
        failure?.let { return Result.failure(it) }
        return Result.success(
            PlaybackAudioStream(server.url(track.id, token = "${track.id}-$count"), mimeForCall[count] ?: mimeType, 180_000L, 128_000, loudness),
        )
    }
}

class DesktopDownloadsTest {
    private lateinit var dir: Path
    private lateinit var server: FakeMediaServer
    private lateinit var resolver: FakeResolver
    private val opened = mutableListOf<DesktopDownloads>()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("convx-downloads-test")
        server = FakeMediaServer()
        resolver = FakeResolver(server)
        server.files["cover"] = Random(1).nextBytes(3_000)
    }

    @AfterTest
    fun tearDown() {
        opened.forEach { it.close() }
        server.stop()
        dir.toFile().deleteRecursively()
    }

    private fun downloads(chunk: Long = 64 * 1024, parallel: Int = 2): DesktopDownloads =
        DesktopDownloads(dir, chunkBytes = chunk, maxParallel = parallel).also {
            it.networkResolver = resolver
            opened += it
        }

    private fun track(id: String, provider: String = YOUTUBE_MUSIC_PROVIDER, playable: Boolean = true) = CatalogEntry.Track(
        id = CatalogId(provider, id),
        title = "Title $id",
        artworkUrls = listOf("${server.base}/cover?token=art"),
        artists = listOf(CatalogArtist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UC$id"), "Artist $id"), CatalogArtist(null, "Guest")),
        album = CatalogAlbumReference(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPRE$id"), "Album $id"),
        durationMillis = 123_000L,
        isExplicit = true,
        isVideo = false,
        isPlayable = playable,
    )

    private fun audio(id: String, size: Int): ByteArray = Random(id.hashCode()).nextBytes(size).also { server.files[id] = it }

    private fun waitUntil(timeoutMs: Long = 15_000, what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for: $what")
            Thread.sleep(20)
        }
    }

    private fun DesktopDownloads.awaitDone(id: String) = waitUntil(what = "$id downloaded (state=${state.value.active[id]})") {
        isDownloaded(id) || state.value.active[id] is DownloadStatus.Failed
    }

    private fun filesIn() = dir.toFile().listFiles()!!.map { it.name }.sorted()

    @Test
    fun downloadsTheWholeFileInRangedChunks() {
        val data = audio("vid1", 5 * 1024 * 1024 + 12_345)
        val d = downloads(chunk = 256 * 1024)
        val progress = CopyOnWriteArrayList<Float>()
        val watcher = Thread {
            while (!Thread.currentThread().isInterrupted) {
                (d.state.value.active["vid1"] as? DownloadStatus.Downloading)?.progress?.let(progress::add)
                try { Thread.sleep(2) } catch (_: InterruptedException) { break }
            }
        }.apply { start() }
        assertEquals(1, d.download(listOf(track("vid1"))))
        d.awaitDone("vid1")
        watcher.interrupt()

        val (saved, file) = assertNotNull(d.downloaded("vid1"))
        assertContentEquals(data, file.readBytes())
        assertEquals("vid1.m4a", file.name)
        assertEquals(data.size.toLong(), saved.size)
        assertEquals(listOf("Artist vid1", "Guest"), saved.artists)
        assertEquals(listOf("UCvid1", null), saved.artistIds)
        assertEquals("Album vid1", saved.album)
        assertEquals("MPREvid1", saved.albumId)
        assertEquals(180_000L, saved.durationMs, "the stream length wins over the listing")
        assertEquals(-3.5, saved.loudnessDb)
        assertTrue(saved.isExplicit)
        assertContentEquals(server.files["cover"], dir.resolve(assertNotNull(saved.artwork)).toFile().readBytes())
        // Ranged: ceil(size / chunk) requests for the audio, each with the browser user agent.
        val audioRequests = server.requests.filter { it.startsWith("vid1 ") }
        assertEquals((data.size + 256 * 1024 - 1) / (256 * 1024), audioRequests.size)
        assertTrue(audioRequests.all { it.contains("bytes=") && it.endsWith("ua=Mozilla/5.0") }, audioRequests.toString())
        assertTrue(progress.isNotEmpty(), "progress was reported")
        assertEquals(progress.sorted(), progress.toList(), "progress never goes back")
        assertTrue(d.state.value.active.isEmpty() && d.state.value.pending.isEmpty())
        assertEquals(listOf("index.json", "vid1.jpg", "vid1.m4a"), filesIn(), "no .part or temp files left")
    }

    @Test
    fun expiredUrlIsResolvedAgainAndTheDownloadResumes() {
        val data = audio("vid2", 1_000_000)
        server.expireAfter["vid2-1"] = 300_000 // the first URL dies after ~300 KB
        val d = downloads(chunk = 100_000)
        d.download(listOf(track("vid2")))
        d.awaitDone("vid2")
        val (_, file) = assertNotNull(d.downloaded("vid2"), "state=${d.state.value.active}")
        assertContentEquals(data, file.readBytes())
        assertEquals(2, resolver.calls["vid2"]!!.get(), "resolved once more after the 403")
        // Resumed, not restarted: about one file's worth of audio bytes was served (plus the cover).
        assertTrue(server.servedBytes.get() < data.size + 10_000, "served ${server.servedBytes.get()}")
        val resumed = server.requests.first { it.startsWith("vid2 vid2-2") }
        assertTrue(resumed.contains("bytes=300000-"), resumed)
    }

    @Test
    fun urlThatKeepsExpiringFailsAfterRetries() {
        audio("vid3", 500_000)
        (1..5).forEach { server.expireAfter["vid3-$it"] = 100_000 }
        val d = downloads(chunk = 100_000)
        d.download(listOf(track("vid3")))
        d.awaitDone("vid3")
        assertEquals(DownloadStatus.Failed("Error del servidor (403)"), d.state.value.active["vid3"])
        assertEquals(3, resolver.calls["vid3"]!!.get())
        assertNull(d.downloaded("vid3"))
        assertFalse(filesIn().any { it.startsWith("vid3") }, filesIn().toString())
    }

    @Test
    fun serverThatIgnoresRangeStillGivesTheWholeFile() {
        val data = audio("vid4", 400_000)
        server.ignoreRange += "vid4"
        val d = downloads(chunk = 50_000)
        d.download(listOf(track("vid4")))
        d.awaitDone("vid4")
        assertContentEquals(data, assertNotNull(d.downloaded("vid4")).second.readBytes())
        assertEquals(1, server.requests.count { it.startsWith("vid4 ") })
    }

    @Test
    fun exactChunkMultipleAndTinyFiles() {
        val exact = audio("exact", 200_000)
        val tiny = audio("tiny", 1)
        val d = downloads(chunk = 50_000)
        d.download(listOf(track("exact"), track("tiny")))
        d.awaitDone("exact"); d.awaitDone("tiny")
        assertContentEquals(exact, assertNotNull(d.downloaded("exact")).second.readBytes())
        assertContentEquals(tiny, assertNotNull(d.downloaded("tiny")).second.readBytes())
        assertEquals(4, server.requests.count { it.startsWith("exact ") })
    }

    @Test
    fun unavailableTrackFailsWithAReadableReasonAndCanBeRetried() {
        val data = audio("vid5", 120_000)
        resolver.failure = AudioStreamUnavailableException(AudioStreamUnavailableException.Reason.SIGN_IN_REQUIRED, "login")
        val d = downloads()
        d.download(listOf(track("vid5")))
        d.awaitDone("vid5")
        assertEquals(DownloadStatus.Failed("Requiere iniciar sesión"), d.state.value.active["vid5"])
        assertEquals(listOf("vid5"), d.state.value.pending.map { it.id.value }, "failed download stays listed")

        resolver.failure = AudioStreamUnavailableException(AudioStreamUnavailableException.Reason.NO_STREAM, "none")
        d.retry("vid5")
        waitUntil(what = "second failure") { resolver.calls["vid5"]!!.get() == 2 && d.state.value.active["vid5"] is DownloadStatus.Failed }
        assertEquals(DownloadStatus.Failed("YouTube no permite descargarla"), d.state.value.active["vid5"])

        resolver.failure = null
        d.retry("vid5")
        waitUntil(what = "retry success") { d.isDownloaded("vid5") }
        assertContentEquals(data, d.downloaded("vid5")!!.second.readBytes())
        assertTrue(d.state.value.pending.isEmpty() && d.state.value.active.isEmpty())
    }

    @Test
    fun serverErrorsAndOfflineAreReported() {
        audio("err", 10_000)
        server.statusFor["err"] = 500
        val d = downloads()
        d.download(listOf(track("err")))
        d.awaitDone("err")
        assertEquals(DownloadStatus.Failed("Error del servidor (500)"), d.state.value.active["err"])
        assertEquals(1, resolver.calls["err"]!!.get(), "a 500 is not retried by resolving again")

        resolver.failure = java.net.ConnectException("refused")
        d.download(listOf(track("net")))
        d.awaitDone("net")
        assertEquals(DownloadStatus.Failed("Sin conexión"), d.state.value.active["net"])
        assertFalse(filesIn().any { it.endsWith(".part") })
    }

    @Test
    fun missingPlayerFailsInsteadOfHanging() {
        val d = DesktopDownloads(dir, chunkBytes = 1000).also { opened += it } // no networkResolver
        d.download(listOf(track("early")))
        d.awaitDone("early")
        assertEquals(DownloadStatus.Failed("El reproductor todavía no está listo"), d.state.value.active["early"])
    }

    @Test
    fun cancelStopsTheDownloadAndLeavesNothingBehind() {
        audio("slow", 2_000_000)
        server.delayPerRequestMs = 60
        val d = downloads(chunk = 20_000)
        d.download(listOf(track("slow")))
        waitUntil(what = "some progress") { ((d.state.value.active["slow"] as? DownloadStatus.Downloading)?.progress ?: 0f) > 0.02f }
        d.cancel("slow")
        assertNull(d.state.value.active["slow"])
        assertTrue(d.state.value.pending.isEmpty())
        val requestsAtCancel = server.requests.size
        Thread.sleep(600)
        assertTrue(server.requests.size <= requestsAtCancel + 1, "stopped requesting (${server.requests.size} vs $requestsAtCancel)")
        assertFalse(d.isDownloaded("slow"))
        assertFalse(filesIn().any { it.startsWith("slow") }, filesIn().toString())
        assertNull(d.state.value.active["slow"], "a late progress update must not bring it back")
    }

    @Test
    fun cancelAllEmptiesTheQueue() {
        (1..5).forEach { audio("q$it", 400_000) }
        server.delayPerRequestMs = 80
        val d = downloads(chunk = 20_000)
        d.download((1..5).map { track("q$it") })
        assertEquals(5, d.state.value.active.size)
        d.cancelAll()
        assertTrue(d.state.value.active.isEmpty() && d.state.value.pending.isEmpty())
        Thread.sleep(500)
        assertTrue(d.state.value.tracks.isEmpty())
        assertFalse(filesIn().any { it.startsWith("q") }, filesIn().toString())
    }

    @Test
    fun atMostTwoDownloadsRunAtOnceAndTheRestWait() {
        (1..6).forEach { audio("p$it", 100_000) }
        server.delayPerRequestMs = 40
        val d = downloads(chunk = 25_000)
        d.download((1..6).map { track("p$it") })
        waitUntil(what = "some running") { d.state.value.active.values.any { it is DownloadStatus.Downloading } }
        val statuses = d.state.value.active.values
        assertTrue(statuses.count { it is DownloadStatus.Downloading } <= 2, statuses.toString())
        assertTrue(statuses.count { it == DownloadStatus.Queued } >= 4, statuses.toString())
        (1..6).forEach { d.awaitDone("p$it") }
        assertTrue((1..6).all { d.isDownloaded("p$it") })
        assertTrue(server.maxConcurrent.get() <= 2, "max concurrent requests ${server.maxConcurrent.get()}")
        assertEquals((6 downTo 1).map { "p$it" }.toSet(), d.state.value.tracks.map { it.id }.toSet())
    }

    @Test
    fun duplicatesOtherProvidersAndUnplayableTracksAreSkipped() {
        audio("dup", 50_000)
        server.delayPerRequestMs = 50
        val d = downloads(chunk = 10_000)
        assertEquals(1, d.download(listOf(track("dup"), track("dup"))))
        assertEquals(0, d.download(listOf(track("dup"))), "already queued/running")
        assertEquals(0, d.download(listOf(track("C:/music/a.mp3", provider = LocalLibrary.PROVIDER))))
        assertEquals(0, d.download(listOf(track("grey", playable = false))))
        d.awaitDone("dup")
        assertEquals(0, d.download(listOf(track("dup"))), "already downloaded")
        assertEquals(1, resolver.calls["dup"]!!.get())
        assertEquals(listOf("dup"), d.state.value.tracks.map { it.id })
    }

    @Test
    fun albumsKeepTheirOrderAndTheLatestRequestComesFirst() {
        // Later tracks are smaller, so they finish first: the list must still follow the album.
        (1..6).forEach { audio("a$it", 200_000 - it * 25_000) }
        audio("single", 5_000)
        val d = downloads(chunk = 10_000)
        d.download((1..6).map { track("a$it") })
        (1..6).forEach { d.awaitDone("a$it") }
        assertEquals((1..6).map { "a$it" }, d.state.value.tracks.map { it.id })
        d.download(listOf(track("single")))
        d.awaitDone("single")
        val expected = listOf("single") + (1..6).map { "a$it" }
        assertEquals(expected, d.state.value.tracks.map { it.id })
        d.close()
        assertEquals(expected, downloads().state.value.tracks.map { it.id }, "same order after a restart")
    }

    @Test
    fun removingAFileThePlayerHasOpenDeletesItOnceReleased() {
        audio("busy", 50_000)
        val d = downloads()
        d.download(listOf(track("busy")))
        d.awaitDone("busy")
        val audioFile = dir.resolve("busy.m4a").toFile()
        val lock = java.io.FileInputStream(audioFile) // like FFmpeg while playing: Windows refuses the delete
        try {
            d.remove("busy")
            assertFalse(d.isDownloaded("busy"), "gone from the list at once")
            Thread.sleep(300)
            assertTrue(audioFile.exists(), "locked file cannot go yet")
            assertFalse(dir.resolve("busy.jpg").toFile().exists(), "the cover is not locked and goes at once")
            assertTrue(dir.resolve("pending-deletes.json").toFile().exists(), "remembered for later")
        } finally {
            lock.close()
        }
        waitUntil(timeoutMs = 12_000, what = "deleted after release") { !audioFile.exists() }
        waitUntil(what = "nothing pending") { !dir.resolve("pending-deletes.json").toFile().exists() }
    }

    @Test
    fun lockedLeftoversAreDeletedOnTheNextStart() {
        audio("left", 20_000)
        val first = downloads()
        first.download(listOf(track("left")))
        first.awaitDone("left")
        val lock = java.io.FileInputStream(dir.resolve("left.m4a").toFile())
        first.remove("left")
        Thread.sleep(200)
        first.close() // app closed while the file was still open
        lock.close()
        assertTrue(dir.resolve("left.m4a").toFile().exists())
        val second = downloads()
        assertFalse(dir.resolve("left.m4a").toFile().exists(), "deleted when the app starts again")
        assertTrue(second.state.value.tracks.isEmpty())
    }

    @Test
    fun downloadingAgainWhileTheOldFileIsLockedKeepsTheNewOne() {
        val data = audio("again", 30_000)
        val d = downloads()
        d.download(listOf(track("again")))
        d.awaitDone("again")
        val lock = java.io.FileInputStream(dir.resolve("again.m4a").toFile())
        d.remove("again")
        d.download(listOf(track("again")))
        d.awaitDone("again")
        assertEquals(DownloadStatus.Failed("El archivo está en uso; inténtalo de nuevo"), d.state.value.active["again"])
        lock.close()
        d.retry("again")
        waitUntil(what = "re-downloaded") { d.isDownloaded("again") }
        Thread.sleep(6_000) // past a sweep retry: the pending delete must not take the new file
        assertTrue(d.isDownloaded("again"))
        assertContentEquals(data, dir.resolve("again.m4a").toFile().readBytes())
        assertTrue(dir.resolve("again.jpg").toFile().exists())
        assertFalse(dir.resolve("pending-deletes.json").toFile().exists())
    }

    @Test
    fun formatChangeAfterAnExpiredUrlRestartsUnderTheRightName() {
        val data = audio("fmt", 300_000)
        server.expireAfter["fmt-1"] = 100_000
        resolver.mimeForCall[2] = "audio/webm; codecs=\"opus\""
        val d = downloads(chunk = 50_000)
        d.download(listOf(track("fmt")))
        d.awaitDone("fmt")
        val (saved, file) = assertNotNull(d.downloaded("fmt"), "state=${d.state.value.active}")
        assertEquals("fmt.webm", file.name)
        assertTrue(saved.mimeType.contains("webm"))
        assertContentEquals(data, file.readBytes(), "restarted from 0, not appended to the mp4 part")
        assertFalse(filesIn().any { it.endsWith(".part") || it == "fmt.m4a" }, filesIn().toString())
    }

    @Test
    fun removeDeletesAudioAndCover() {
        audio("r1", 30_000); audio("r2", 30_000)
        val d = downloads()
        d.download(listOf(track("r1"), track("r2")))
        d.awaitDone("r1"); d.awaitDone("r2")
        d.remove("r1")
        assertFalse(d.isDownloaded("r1"))
        waitUntil(what = "r1 files gone") { filesIn().none { it.startsWith("r1") } }
        assertTrue(d.isDownloaded("r2"))
        d.removeAll()
        waitUntil(what = "all files gone") { filesIn() == listOf("index.json") }
        assertTrue(d.state.value.tracks.isEmpty())
        assertEquals(0L, d.state.value.totalBytes)
    }

    @Test
    fun downloadsSurviveARestartAndBrokenEntriesAreDropped() {
        val a = audio("keep", 40_000); audio("lost", 40_000)
        val first = downloads()
        first.download(listOf(track("keep"), track("lost")))
        first.awaitDone("keep"); first.awaitDone("lost")
        first.close()
        Files.delete(dir.resolve("lost.m4a")) // deleted by hand
        Files.writeString(dir.resolve("half.m4a.part"), "interrupted") // app closed mid-download

        val second = downloads()
        assertEquals(listOf("keep"), second.state.value.tracks.map { it.id })
        assertContentEquals(a, second.downloaded("keep")!!.second.readBytes())
        assertFalse(dir.resolve("half.m4a.part").toFile().exists())
        // The cleaned index is what a third start sees.
        val third = downloads()
        assertEquals(listOf("keep"), third.state.value.tracks.map { it.id })
    }

    @Test
    fun corruptIndexStartsEmptyWithoutCrashing() {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("index.json"), "{not json")
        val d = downloads()
        assertTrue(d.state.value.tracks.isEmpty())
        audio("after", 1_000)
        d.download(listOf(track("after")))
        d.awaitDone("after")
        assertTrue(d.isDownloaded("after"))
    }

    @Test
    fun webmStreamsKeepTheirContainer() {
        audio("opus", 20_000)
        resolver.mimeType = "audio/webm; codecs=\"opus\""
        val d = downloads()
        d.download(listOf(track("opus")))
        d.awaitDone("opus")
        assertEquals("opus.webm", d.downloaded("opus")!!.second.name)
    }

    @Test
    fun missingCoverDoesNotFailTheDownload() {
        audio("nocover", 5_000)
        server.files.remove("cover")
        val d = downloads()
        d.download(listOf(track("nocover")))
        d.awaitDone("nocover")
        val (saved, _) = assertNotNull(d.downloaded("nocover"))
        assertNull(saved.artwork)
        with(d) { assertTrue(saved.toCatalogTrack().artworkUrls.isEmpty()) }
    }

    @Test
    fun downloadedTrackBecomesAFullCatalogTrack() {
        audio("cat", 5_000)
        val d = downloads()
        d.download(listOf(track("cat")))
        d.awaitDone("cat")
        val entry = with(d) { d.state.value.tracks.single().toCatalogTrack() }
        assertEquals(CatalogId(YOUTUBE_MUSIC_PROVIDER, "cat"), entry.id)
        assertEquals("Title cat", entry.title)
        assertEquals(listOf(CatalogArtist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UCcat"), "Artist cat"), CatalogArtist(null, "Guest")), entry.artists)
        assertEquals(CatalogAlbumReference(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPREcat"), "Album cat"), entry.album)
        assertTrue(entry.isPlayable && entry.isExplicit)
        val art = entry.artworkUrls.single()
        assertTrue(art.startsWith("file:/"), art)
        assertTrue(File(java.net.URI(art)).isFile)
    }

    @Test
    fun offlineResolverPlaysSavedFilesAndDelegatesTheRest() = runBlocking {
        audio("off", 8_000)
        val d = downloads()
        val delegate = FakeResolver(server)
        val offline = OfflineAudioStreamResolver(d, delegate)
        assertTrue(d.networkResolver === delegate, "the offline step hands its delegate to the downloader")
        d.download(listOf(track("off")))
        d.awaitDone("off")

        val local = offline.resolve(PlaybackRequestTrack(YOUTUBE_MUSIC_PROVIDER, "off", "t", listOf("a"))).getOrThrow()
        assertEquals(dir.resolve("off.m4a").toFile().absolutePath, local.url)
        assertEquals(-3.5, local.loudnessDb)
        assertEquals(180_000L, local.durationMs)
        assertEquals(1, delegate.calls["off"]!!.get(), "only the download itself resolved it")

        val remote = offline.resolve(PlaybackRequestTrack(YOUTUBE_MUSIC_PROVIDER, "other", "t", listOf("a"))).getOrThrow()
        assertTrue(remote.url.startsWith("http"))
        val local2 = offline.resolve(PlaybackRequestTrack("local", "off", "t", listOf("a"))).getOrThrow()
        assertTrue(local2.url.startsWith("http"), "same id from another provider is not taken from downloads")

        // File deleted behind the app's back: falls back to the network instead of failing.
        Files.delete(dir.resolve("off.m4a"))
        val fallback = offline.resolve(PlaybackRequestTrack(YOUTUBE_MUSIC_PROVIDER, "off", "t", listOf("a"))).getOrThrow()
        assertTrue(fallback.url.startsWith("http"))
    }

    @Test
    fun failedThenCancelledDownloadDisappears() {
        resolver.failure = IllegalStateException("boom")
        val d = downloads()
        d.download(listOf(track("gone")))
        d.awaitDone("gone")
        assertIs<DownloadStatus.Failed>(d.state.value.active["gone"])
        d.cancel("gone")
        assertTrue(d.state.value.active.isEmpty() && d.state.value.pending.isEmpty())
        // A failed track can be asked for again from its menu.
        resolver.failure = null
        audio("gone", 1_000)
        assertEquals(1, d.download(listOf(track("gone"))))
        d.awaitDone("gone")
        assertTrue(d.isDownloaded("gone"))
    }
}
