package com.convx.music.desktop

import com.convx.music.playback.PlaybackPhase
import com.convx.storage.domain.NetworkMedia
import com.convx.storage.domain.NetworkProtocol
import com.convx.storage.domain.NetworkServer
import com.convx.storage.domain.SourceCredentials
import com.convx.storage.domain.StorageError
import com.convx.storage.domain.StorageException
import com.convx.storage.presentation.playbackRequest
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Music on a WebDAV server, end to end: a small WebDAV folder on 127.0.0.1 that wants a login, the
 * desktop's saved (DPAPI) sources, browsing, cover art and real playback through the local HTTP bridge
 * and FFmpeg, seeking included (the bridge asks the server for byte ranges).
 */
class NetworkMusicTest {
    private val dir: File = Files.createTempDirectory("convx-network").toFile()
    private val songA = writeWav(File(dir, "a.wav"), 40_000L to true)
    private val songB = writeWav(File(dir, "b.wav"), 2_000L to true)
    private val cover = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)
    private val ranges = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/dav/") { exchange ->
            exchange.use {
                val auth = it.requestHeaders.getFirst("Authorization")
                if (auth != "Basic " + Base64.getEncoder().encodeToString("ana:secreta".toByteArray())) {
                    it.responseHeaders.add("WWW-Authenticate", "Basic realm=\"dav\"")
                    it.sendResponseHeaders(401, -1)
                    return@use
                }
                val path = it.requestURI.rawPath
                when (it.requestMethod) {
                    "PROPFIND" -> {
                        val body = when (path) {
                            "/dav/music/" -> multistatus(
                                path,
                                folder("/dav/music/Disco%20uno/"),
                                file("/dav/music/Ana%20Lopez%20-%20Primera.wav", songA.length()),
                                file("/dav/music/notas.txt", 5),
                            )
                            "/dav/music/Disco%20uno/" -> multistatus(
                                path,
                                file("/dav/music/Disco%20uno/02%20Segunda.wav", songB.length()),
                                file("/dav/music/Disco%20uno/cover.png", cover.size.toLong()),
                            )
                            else -> null
                        }
                        if (body == null) it.sendResponseHeaders(404, -1)
                        else {
                            val bytes = body.toByteArray()
                            it.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
                            it.sendResponseHeaders(207, bytes.size.toLong())
                            it.responseBody.write(bytes)
                        }
                    }
                    "GET" -> {
                        val bytes = when (path) {
                            "/dav/music/Ana%20Lopez%20-%20Primera.wav" -> songA.readBytes()
                            "/dav/music/Disco%20uno/02%20Segunda.wav" -> songB.readBytes()
                            "/dav/music/Disco%20uno/cover.png" -> cover
                            else -> null
                        }
                        if (bytes == null) { it.sendResponseHeaders(404, -1); return@use }
                        val range = it.requestHeaders.getFirst("Range")
                        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
                        if (range != null) ranges += "${path.substringAfterLast('/')}@$start"
                        val part = bytes.copyOfRange(start.toInt().coerceAtMost(bytes.size), bytes.size)
                        if (range != null) it.responseHeaders.add("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                        it.sendResponseHeaders(if (range != null) 206 else 200, part.size.toLong())
                        it.responseBody.write(part)
                    }
                    else -> it.sendResponseHeaders(405, -1)
                }
            }
        }
        // Several connections at once, like a real server: FFmpeg opens a second one while the first is open.
        executor = java.util.concurrent.Executors.newCachedThreadPool { job -> Thread(job, "fake-dav").apply { isDaemon = true } }
        start()
    }
    private val address = "http://127.0.0.1:${server.address.port}/dav/music/"
    private val sourcesFile = File(dir, "network-sources.bin").toPath()
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        opened.reversed().forEach { runCatching { onEdt { it.close() } } }
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun music() = DesktopNetworkMusic(sourcesFile).also { opened += it }

    @Test
    fun aWebDavFolderIsBrowsedAndPlayedWithSeeking() = runBlocking {
        val music = music()
        val source = NetworkServer.create(NetworkProtocol.WEBDAV, "Mi NAS", address, SourceCredentials("ana", "secreta"))
        music.repository.test(source)
        music.repository.save(source)

        // The folder lists the sub-folder first, then the audio file; the text file is not a track.
        val top = music.repository.browse(source.id, "")
        assertEquals(listOf("Disco uno" to true, "Ana Lopez - Primera.wav" to false, "notas.txt" to false), top.map { it.name to it.directory })
        val tracks = top.filter { !it.directory && NetworkMedia.isAudio(it.name) }.map { NetworkMedia.track(source.id, it, emptyList()) }
        assertEquals(1, tracks.size)
        assertEquals("Primera", tracks.single().title)
        assertEquals("Ana Lopez", tracks.single().artist)

        // The sub-folder's cover is the tracks' artwork and is read through the same login.
        val inner = music.repository.browse(source.id, "Disco uno")
        val second = NetworkMedia.track(source.id, inner.first { it.name.endsWith(".wav") }, inner.filter { NetworkMedia.isImage(it.name) })
        assertEquals("02 Segunda", second.title)
        val artwork = requireNotNull(second.artwork)
        assertTrue(music.repository.readArtwork(artwork, 1 shl 20).contentEquals(cover), "cover bytes")

        // A whole scan finds both songs, walking into the sub-folder.
        assertEquals(setOf("Primera", "02 Segunda"), music.repository.scan(source.id, 100).tracks.map { it.title }.toSet())

        // Played for real: FFmpeg reads through the bridge; YouTube's resolver never sees these tracks.
        val fallback = FileResolver(emptyMap())
        val player = onEdt { DesktopPlaybackController(music.resolver(fallback), MemorySettings(), MemoryCheckpoints()) }
        opened += AutoCloseable { player.release() }
        onEdt { player.playQueue(listOf(tracks.single().playbackRequest(), second.playbackRequest()), 0) }
        waitFor("playing from the server", timeoutMs = 20_000) {
            player.playbackSnapshot.value.let { it.isPlaying && it.positionMs > 500 }
        }
        assertEquals(tracks.single().id, player.playbackSnapshot.value.track?.id)
        onEdt { player.seekTo(36_000) }
        waitFor("playing on after the seek", timeoutMs = 10_000) { player.playbackSnapshot.value.positionMs >= 36_800 }
        assertTrue(ranges.any { it.startsWith("Ana%20Lopez%20-%20Primera.wav@") && it.substringAfter('@').toLong() > 5_000_000 }, "seek asked for a later range: $ranges")
        waitFor("the queue reaches the second song and ends", timeoutMs = 20_000) {
            player.playbackSnapshot.value.let { it.mediaItemIndex == 1 && it.phase == PlaybackPhase.ENDED }
        }
        assertTrue(fallback.starts.isEmpty(), "nothing went to the fallback: ${fallback.starts}")
    }

    @Test
    fun aWrongPasswordIsReportedAsALoginFailure() = runBlocking {
        val music = music()
        val wrong = NetworkServer.create(NetworkProtocol.WEBDAV, "Mi NAS", address, SourceCredentials("ana", "otra"))
        val failure = assertFailsWith<StorageException> { music.repository.test(wrong) }
        assertEquals(StorageError.AUTHENTICATION, failure.error)
    }

    @Test
    fun savedServersComeBackWithTheirPasswordWhichIsNotStoredInPlainText() = runBlocking {
        val first = music()
        val source = NetworkServer.create(NetworkProtocol.WEBDAV, "Mi NAS", address, SourceCredentials("ana", "secreta"))
        first.repository.save(source)
        onEdt { first.close() }

        val raw = Files.readAllBytes(sourcesFile).toString(Charsets.ISO_8859_1)
        assertFalse("secreta" in raw, "the password is encrypted on disk")
        assertFalse("Mi NAS" in raw, "the whole file is encrypted")

        val again = music()
        val loaded = again.repository.loadServers().single()
        assertEquals("Mi NAS", loaded.name)
        assertEquals("secreta", loaded.credentials.password)
        assertEquals(1, again.repository.browse(loaded.id, "").count { !it.directory && NetworkMedia.isAudio(it.name) })

        // A file that can't be decrypted is reported, not taken for "no servers" (which a save would then wipe).
        Files.write(sourcesFile, byteArrayOf(1, 2, 3, 4))
        val broken = music()
        val failure = assertFailsWith<StorageException> { broken.repository.loadServers() }
        assertEquals(StorageError.CREDENTIALS_UNAVAILABLE, failure.error)
    }

    private fun multistatus(self: String, vararg children: String) = """<?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">${folder(self)}${children.joinToString("")}</d:multistatus>"""

    private fun folder(href: String) = """<d:response><d:href>$href</d:href><d:propstat><d:prop>
        <d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""

    private fun file(href: String, size: Long) = """<d:response><d:href>$href</d:href><d:propstat><d:prop>
        <d:resourcetype/><d:getcontentlength>$size</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
}
