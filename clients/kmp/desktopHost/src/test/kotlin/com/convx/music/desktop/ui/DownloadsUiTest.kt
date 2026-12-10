package com.convx.music.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.desktop.DesktopDownloads
import com.convx.music.desktop.DownloadStatus
import com.convx.music.desktop.DownloadsState
import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackAudioStream
import com.convx.music.playback.PlaybackRequestTrack
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private fun track(id: String, provider: String = YOUTUBE_MUSIC_PROVIDER, playable: Boolean = true) = CatalogEntry.Track(
    id = CatalogId(provider, id), title = "Canción $id", artworkUrls = emptyList(),
    artists = listOf(CatalogArtist(null, "Artista $id")), album = CatalogAlbumReference(null, "Álbum $id"),
    durationMillis = 200_000L, isExplicit = false, isVideo = false, isPlayable = playable,
)

/** BrowserActions whose download callbacks are recorded. */
private class RecordingActions(status: TrackDownload = TrackDownload.NONE) {
    val calls = mutableListOf<String>()
    var played: Triple<List<CatalogEntry.Track>, Int, Boolean>? = null
    var status = status
    val actions = BrowserActions(
        openEntry = {}, playTracks = { t, i, s -> played = Triple(t, i, s) }, enqueue = {}, isSaved = { false },
        isPending = { false }, setSaved = { _, _ -> }, addToPlaylist = {}, loadMore = {}, goBack = {},
        selectHomeFilter = {}, selectSearchFilter = {}, retry = {},
        download = { calls += "download:${it.id.value}" },
        downloadCollection = { calls += "collection:${it.id.value}" },
        removeDownload = { calls += "remove:${it.id.value}" },
        cancelDownload = { calls += "cancel:${it.id.value}" },
        downloadStatus = { this.status },
    )
}

class DownloadMenuTest {
    @Test
    fun trackMenuOffersTheRightDownloadAction() {
        val recorder = RecordingActions()
        fun labels() = trackMenuItems(track("a"), recorder.actions) {}.map { it.label }

        recorder.status = TrackDownload.NONE
        assertTrue("Descargar" in labels() && "Quitar descarga" !in labels() && "Cancelar descarga" !in labels(), labels().toString())
        recorder.status = TrackDownload.RUNNING
        assertTrue("Cancelar descarga" in labels() && "Descargar" !in labels(), labels().toString())
        recorder.status = TrackDownload.DONE
        assertTrue("Quitar descarga" in labels() && "Descargar" !in labels(), labels().toString())
        // Placed right before "Copiar enlace".
        assertEquals(labels().indexOf("Copiar enlace") - 1, labels().indexOf("Quitar descarga"))
    }

    @Test
    fun menuItemsCallTheirAction() {
        val recorder = RecordingActions()
        fun click(label: String) = trackMenuItems(track("x"), recorder.actions) {}.first { it.label == label }.onClick()
        recorder.status = TrackDownload.NONE; click("Descargar")
        recorder.status = TrackDownload.RUNNING; click("Cancelar descarga")
        recorder.status = TrackDownload.DONE; click("Quitar descarga")
        assertEquals(listOf("download:x", "cancel:x", "remove:x"), recorder.calls)
    }

    @Test
    fun localAndUnplayableTracksCannotBeDownloaded() {
        val recorder = RecordingActions()
        val local = trackMenuItems(track("C:/m/a.mp3", provider = "local"), recorder.actions) {}.map { it.label }
        val grey = trackMenuItems(track("g", playable = false), recorder.actions) {}.map { it.label }
        listOf(local, grey).forEach { labels ->
            assertTrue(labels.none { it.contains("escarga") || it == "Descargar" }, labels.toString())
        }
    }

    @Test
    fun albumsAndPlaylistsCanBeDownloadedButNotArtists() {
        val recorder = RecordingActions()
        val album = CatalogEntry.Album(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPREb"), "Álbum", emptyList(), emptyList(), null, null)
        val artist = CatalogEntry.Artist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UCx"), "Artista", emptyList(), null)
        val albumItems = entryMenuItems(album, recorder.actions) {}
        assertTrue(albumItems.any { it.label == "Descargar" }, albumItems.map { it.label }.toString())
        albumItems.first { it.label == "Descargar" }.onClick()
        assertEquals(listOf("collection:MPREb"), recorder.calls)
        assertTrue(entryMenuItems(artist, recorder.actions) {}.none { it.label == "Descargar" })
    }
}

@OptIn(ExperimentalTestApi::class)
class DownloadsPageTest {
    private val dir = Files.createTempDirectory("convx-downloads-ui")
    private val payload = ByteArray(300_000) { (it % 251).toByte() }
    @Volatile private var delayMs = 0L
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            if (delayMs > 0) Thread.sleep(delayMs)
            val range = exchange.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split("-")
            val start = range[0].toInt()
            val end = minOf(range[1].toInt(), payload.size - 1)
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
            exchange.sendResponseHeaders(206, (end - start + 1).toLong())
            exchange.responseBody.use { it.write(payload, start, end - start + 1) }
        }
        start()
    }
    private val resolver = object : AudioStreamResolver {
        @Volatile var fail = false
        override suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream> =
            if (fail) Result.failure(IllegalStateException("No hay red"))
            else Result.success(PlaybackAudioStream("http://127.0.0.1:${server.address.port}/${track.id}", "audio/mp4", null, 0))
    }
    private val downloads = DesktopDownloads(dir, chunkBytes = 20_000).also { it.networkResolver = resolver }

    @AfterTest
    fun tearDown() {
        downloads.close()
        server.stop(0)
        dir.toFile().deleteRecursively()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("Timed out: $what")
            Thread.sleep(20)
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.showPage(recorder: RecordingActions) = setContent {
        val state by downloads.state.collectAsState()
        ConvxDesktopTheme {
            CompositionLocalProvider(LocalDownloads provides state) {
                DownloadsPage(downloads, recorder.actions, playingTrackId = null, bottomInset = 0.dp)
            }
        }
    }

    @Test
    fun emptyPageExplainsHowToDownload() = runComposeUiTest {
        showPage(RecordingActions())
        onAllNodesWithText("Descargas")[0].assertExists()
        onNodeWithText("Nada descargado todavía").assertExists()
        onNodeWithText("Descarga canciones, álbumes o playlists", substring = true).assertExists()
        onAllNodesWithText("Borrar todo").assertCountEquals(0)
    }

    @Test
    fun downloadedTracksAreListedPlayedAndCleared() = runComposeUiTest {
        downloads.download(listOf(track("v1"), track("v2")))
        waitFor("both downloaded") { downloads.isDownloaded("v1") && downloads.isDownloaded("v2") }
        val recorder = RecordingActions()
        showPage(recorder)
        waitForIdle()
        onNodeWithText("2 canciones", substring = true).assertExists()
        onNodeWithText("Canción v1").assertExists()
        onNodeWithText("Canción v2").assertExists()

        onNodeWithText("Reproducir").performClick()
        val (tracks, index, shuffle) = recorder.played ?: fail("Reproducir did nothing")
        assertEquals(setOf("v1", "v2"), tracks.map { it.id.value }.toSet())
        assertEquals(0, index)
        assertEquals(false, shuffle)
        onNodeWithText("Aleatorio").performClick()
        assertEquals(true, recorder.played!!.third)

        onNodeWithText("Borrar todo").performClick()
        onNodeWithText("¿Borrar todas las descargas?").assertExists()
        onNodeWithText("Cancelar").performClick()
        onAllNodesWithText("¿Borrar todas las descargas?").assertCountEquals(0)
        assertTrue(downloads.isDownloaded("v1"), "cancel keeps the downloads")

        onNodeWithText("Borrar todo").performClick()
        onNodeWithText("Borrar").performClick()
        waitForIdle()
        assertTrue(downloads.state.value.tracks.isEmpty())
        onNodeWithText("Nada descargado todavía").assertExists()
        waitFor("files deleted") { dir.toFile().listFiles()!!.none { it.name.endsWith(".m4a") } }
    }

    @Test
    fun runningDownloadsShowProgressAndCanBeCancelled() = runComposeUiTest {
        delayMs = 150
        downloads.download(listOf(track("s1"), track("s2"), track("s3")))
        showPage(RecordingActions())
        waitUntil(timeoutMillis = 10_000) { downloads.state.value.active.values.any { (it as? DownloadStatus.Downloading)?.progress != null } }
        waitForIdle()
        onNodeWithText("En curso").assertExists()
        onNodeWithText("descargando 3", substring = true).assertExists()
        onNodeWithText("Canción s3").assertExists()
        onAllNodesWithText("En espera", substring = true).assertCountEquals(1) // only two run at once
        onAllNodesWithText("%", substring = true).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty(), "a percentage is shown") }

        onNodeWithText("Cancelar todas").performClick()
        waitForIdle()
        onAllNodesWithText("En curso").assertCountEquals(0)
        assertTrue(downloads.state.value.active.isEmpty())
    }

    @Test
    fun failedDownloadShowsItsReason() = runComposeUiTest {
        resolver.fail = true
        downloads.download(listOf(track("bad")))
        waitFor("failure") { downloads.state.value.active["bad"] is DownloadStatus.Failed }
        showPage(RecordingActions())
        waitForIdle()
        onNodeWithText("No hay red").assertExists()
        onNodeWithText("Canción bad").assertExists()
        onNodeWithText("Nada descargado todavía").assertExists()
    }

    @Test
    fun rowBadgeShowsProgressPercentage() = runComposeUiTest {
        setContent {
            ConvxDesktopTheme {
                DownloadBadge("id", DownloadsState(active = mapOf("id" to DownloadStatus.Downloading(0.42f))))
            }
        }
        onNodeWithText("42%").assertExists()
    }
}
