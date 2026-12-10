package com.convx.music.desktop

import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.CatalogSearchFilter
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackQueueSnapshot
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackSnapshot
import com.music.innertube.InnertubeAudioStreamResolver
import com.music.innertube.YouTubeRepository
import com.music.innertube.catalog.InnertubeMusicCatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * End to end against the real YouTube Music (only with -Pnetwork=true): the album menu's "Descargar"
 * path (DesktopEntryActions → DesktopDownloads → the real resolver), every file decoded in full, then
 * played from disk through OfflineAudioStreamResolver.
 */
class RealDownloadTest {
    private val repository = YouTubeRepository()
    private val catalog = InnertubeMusicCatalogRepository(repository)

    init {
        com.music.innertube.DesktopStreamChallenges.solver = DesktopSignatureSolver()
    }

    /** Only the two flows DesktopRadio watches; nothing else is called while downloading. */
    private val controller = java.lang.reflect.Proxy.newProxyInstance(
        PlaybackController::class.java.classLoader, arrayOf(PlaybackController::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getQueueSnapshot" -> MutableStateFlow(PlaybackQueueSnapshot.EMPTY)
            "getPlaybackSnapshot" -> MutableStateFlow(PlaybackSnapshot.EMPTY)
            else -> error("unexpected call ${method.name}")
        }
    } as PlaybackController

    private fun firstResult(query: String, filter: CatalogSearchFilter): CatalogEntry {
        val page = runBlocking { catalog.search(query, filter, null) }
        val entries = (page as? CatalogResult.Success)?.value?.sections?.flatMap { it.entries } ?: fail("search failed: $page")
        return entries.firstOrNull { (filter == CatalogSearchFilter.ALBUMS && it is CatalogEntry.Album) || (filter == CatalogSearchFilter.PLAYLISTS && it is CatalogEntry.Playlist) }
            ?: fail("no result for $query")
    }

    @Test
    fun albumFromItsMenuDownloadsCompletelyAndPlaysOffline() {
        assumeTrue("network test, run with -Pnetwork=true", System.getProperty("convx.test.network") == "true")
        val dir = Files.createTempDirectory("convx-real-download")
        val downloads = DesktopDownloads(dir)
        // Records the duration YouTube reports for each stream it hands out.
        val streamDurations = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val real = InnertubeAudioStreamResolver(repository)
        val recording = object : com.convx.music.playback.AudioStreamResolver {
            override suspend fun resolve(track: PlaybackRequestTrack) = real.resolve(track).onSuccess { stream ->
                stream.durationMs?.let { streamDurations[track.id] = it }
            }
        }
        val offline = OfflineAudioStreamResolver(downloads, recording)
        val notices = CopyOnWriteArrayList<String>()
        val radio = DesktopRadio(repository, controller) { true }
        val actions = DesktopEntryActions(catalog, repository, controller, radio, downloads) { notices += it }
        try {
            val album = firstResult("Bad Bunny Un Verano Sin Ti", CatalogSearchFilter.ALBUMS) as CatalogEntry.Album
            val albumTracks = (runBlocking { catalog.album(album.id) } as CatalogResult.Success).value.tracks.filter { it.isPlayable }
            println("[real] album «${album.title}»: ${albumTracks.size} playable tracks")
            assertTrue(albumTracks.size >= 3)

            val started = System.currentTimeMillis()
            actions.downloadCollection(album)
            val deadline = started + 10 * 60_000
            while (true) {
                val state = downloads.state.value
                val done = albumTracks.count { downloads.isDownloaded(it.id.value) }
                val failed = state.active.filterValues { it is DownloadStatus.Failed }
                if (done + failed.size == albumTracks.size && notices.isNotEmpty()) break
                if (System.currentTimeMillis() > deadline) fail("timeout: $done/${albumTracks.size} done, active=${state.active}")
                Thread.sleep(500)
            }
            val seconds = (System.currentTimeMillis() - started) / 1000
            println("[real] notices=$notices; ${downloads.state.value.tracks.size} files, ${downloads.state.value.totalBytes / 1_048_576} MB in ${seconds}s")
            assertEquals("Descargando «${album.title}»: ${albumTracks.size} canciones", notices.first())
            val failures = downloads.state.value.active.filterValues { it is DownloadStatus.Failed }
            assertTrue(failures.isEmpty(), "failed: $failures")

            for (track in albumTracks) {
                val (saved, file) = downloads.downloaded(track.id.value) ?: fail("${track.title} not saved")
                assertEquals(album.title, saved.album, "album filled in from the album page")
                assertEquals(streamDurations[track.id.value], saved.durationMs, "saved length is the audio's")
                assertTrue(saved.artwork != null && dir.resolve(saved.artwork!!).toFile().length() > 1_000, "cover saved for ${track.title}")
                val grabber = FFmpegFrameGrabber(file)
                try {
                    grabber.start()
                    val fileMs = grabber.lengthInTime / 1000
                    // The complete stream, as long as YouTube says it is (the album page's length can differ by seconds).
                    val expected = streamDurations[track.id.value] ?: fail("no stream duration for ${track.title}")
                    assertTrue(abs(fileMs - expected) < 1_000, "${track.title}: file $fileMs ms vs stream $expected ms")
                    if (abs(fileMs - (track.durationMillis ?: fileMs)) > 3_000) {
                        println("[real] note: ${track.title} lists ${track.durationMillis} ms on the album page, stream is $expected ms")
                    }
                    // Decode the last seconds: a truncated download would end early or fail here.
                    grabber.setTimestamp((fileMs - 4_000).coerceAtLeast(0) * 1000)
                    var samples = 0
                    while (true) { val frame = grabber.grabSamples() ?: break; samples += frame.samples?.size ?: 0 }
                    assertTrue(samples > 0, "${track.title}: tail decodes")
                } finally {
                    grabber.stop(); grabber.release()
                }
                val stream = runBlocking { offline.resolve(PlaybackRequestTrack("youtube_music", track.id.value, track.title, listOf())) }.getOrThrow()
                assertEquals(file.absolutePath, stream.url)
                println("[real] ok ${track.title} (${file.length() / 1024} KB, ${saved.mimeType})")
            }

            // Asking again downloads nothing.
            notices.clear()
            actions.downloadCollection(album)
            val until = System.currentTimeMillis() + 60_000
            while (notices.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(200)
            assertEquals("Esas canciones ya están descargadas", notices.firstOrNull())

            // Plays from disk through the real audio deck.
            val first = downloads.downloaded(albumTracks.first().id.value)!!.second
            val deck = FfmpegAudioDeck()
            deck.gain = 0.0
            deck.load(first.absolutePath, 60_000L, playWhenReady = true) // also seeks inside the saved file
            val playDeadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < playDeadline && deck.positionMs < 62_000 && deck.status != FfmpegAudioDeck.Status.FAILED) Thread.sleep(100)
            val position = deck.positionMs
            deck.stop()
            assertTrue(position >= 62_000, "played from 60 s to $position ms (status ${deck.status}, ${deck.errorMessage})")
        } finally {
            actions.close(); radio.close(); downloads.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun playlistFromItsMenuQueuesEveryTrack() {
        assumeTrue("network test, run with -Pnetwork=true", System.getProperty("convx.test.network") == "true")
        val dir = Files.createTempDirectory("convx-real-playlist")
        val downloads = DesktopDownloads(dir)
        OfflineAudioStreamResolver(downloads, InnertubeAudioStreamResolver(repository))
        val notices = CopyOnWriteArrayList<String>()
        val radio = DesktopRadio(repository, controller) { true }
        val actions = DesktopEntryActions(catalog, repository, controller, radio, downloads) { notices += it }
        try {
            val playlist = firstResult("reggaeton clásico", CatalogSearchFilter.PLAYLISTS)
            actions.downloadCollection(playlist)
            val until = System.currentTimeMillis() + 60_000
            while (notices.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(200)
            println("[real] playlist «${playlist.title}»: $notices, queued ${downloads.state.value.pending.size}")
            assertTrue(notices.firstOrNull()?.startsWith("Descargando «${playlist.title}»") == true, notices.toString())
            assertTrue(downloads.state.value.pending.size >= 10, "whole playlist queued: ${downloads.state.value.pending.size}")
            // Let two finish, then cancel the rest.
            val deadline = System.currentTimeMillis() + 3 * 60_000
            while (downloads.state.value.tracks.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(300)
            assertTrue(downloads.state.value.tracks.size >= 2, "two finished: ${downloads.state.value.active.values.distinct()}")
            downloads.cancelAll()
            Thread.sleep(1_500)
            assertTrue(downloads.state.value.active.isEmpty())
            assertTrue(dir.toFile().listFiles()!!.none { it.name.endsWith(".part") })
        } finally {
            actions.close(); radio.close(); downloads.close()
            dir.toFile().deleteRecursively()
        }
    }
}
