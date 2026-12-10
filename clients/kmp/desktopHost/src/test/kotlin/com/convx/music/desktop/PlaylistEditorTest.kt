package com.convx.music.desktop

import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogLibraryCollection
import com.convx.music.catalog.CatalogLibraryPage
import com.convx.music.catalog.CatalogPlaylistPage
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.CatalogTrackPage
import com.convx.music.catalog.MusicCatalogRepository
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.catalog.presentation.CatalogSidebarStateHolder
import com.convx.music.catalog.presentation.CatalogStateHolder
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A fake YouTube that keeps the playlist on its side and applies remove / move / rename / delete the way
 * YouTube does (a moved item goes before its new successor), so every edit made on the open page can be
 * compared with what the "server" ends up with.
 */
private class FakeYouTubePlaylists(size: Int, private val pageSize: Int = 100) {
    data class Item(val setVideoId: String, val videoId: String, val explicit: Boolean = false)

    val server = (1..size).map { Item("set$it", "v$it", explicit = it % 3 == 0) }.toMutableList()
    var title = "Mi lista"
    var deleted = false
    var fail = false
    /** How long YouTube takes to answer a move (ms); varied to catch requests that overtake each other. */
    var latency: () -> Long = { 0L }
    val calls = CopyOnWriteArrayList<String>()
    val playlistId = CatalogId(YOUTUBE_MUSIC_PROVIDER, "VLPLmine")

    fun entry() = CatalogEntry.Playlist(playlistId, title, emptyList(), null, server.size, isEditable = true, author = CatalogArtist(null, "Yo"))

    private fun Item.track() = CatalogEntry.Track(
        id = CatalogId(YOUTUBE_MUSIC_PROVIDER, videoId), title = "Canción $videoId", artworkUrls = emptyList(),
        artists = listOf(CatalogArtist(null, "Artista")), album = null, durationMillis = 180_000L,
        isExplicit = explicit, isVideo = false, isPlayable = true, playlistItemId = setVideoId,
    )

    val catalog = object : MusicCatalogRepository by (java.lang.reflect.Proxy.newProxyInstance(
        MusicCatalogRepository::class.java.classLoader, arrayOf(MusicCatalogRepository::class.java),
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as MusicCatalogRepository) {
        override suspend fun playlist(id: CatalogId) = CatalogResult.Success(
            CatalogPlaylistPage(entry(), server.take(pageSize).map { it.track() }, continuationToken = if (server.size > pageSize) "1" else null),
        )

        override suspend fun playlistContinuation(id: CatalogId, continuationToken: String): CatalogResult<CatalogTrackPage> {
            val page = continuationToken.toInt()
            val items = server.drop(page * pageSize).take(pageSize)
            return CatalogResult.Success(CatalogTrackPage(items.map { it.track() }, if (server.size > (page + 1) * pageSize) "${page + 1}" else null))
        }

        override suspend fun library(collection: CatalogLibraryCollection, continuationToken: String?) =
            CatalogResult.Success(CatalogLibraryPage(collection, if (deleted) emptyList() else listOf(entry())))
    }

    val innertube = object : InnertubeRepository by unusedInnertube() {
        override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String) = synchronized(server) {
            calls += "remove:$playlistId:$videoId:$setVideoId"
            if (fail) return httpFailed()
            check(server.removeIf { it.setVideoId == setVideoId && it.videoId == videoId }) { "no such item" }
            httpOk()
        }

        override suspend fun moveSongPlaylist(playlistId: String, setVideoId: String, successorSetVideoId: String?): Result<io.ktor.client.statement.HttpResponse> {
            kotlinx.coroutines.delay(latency())
            return applyMove(playlistId, setVideoId, successorSetVideoId)
        }

        private fun applyMove(playlistId: String, setVideoId: String, successorSetVideoId: String?) = synchronized(server) {
            calls += "move:$playlistId:$setVideoId:$successorSetVideoId"
            if (fail) return httpFailed()
            val item = server.first { it.setVideoId == setVideoId }
            server.remove(item)
            val at = successorSetVideoId?.let { successor -> server.indexOfFirst { it.setVideoId == successor } } ?: server.size
            check(at >= 0) { "unknown successor" }
            server.add(at, item)
            httpOk()
        }

        override suspend fun renamePlaylist(playlistId: String, name: String) = run {
            calls += "rename:$playlistId:$name"
            if (fail) httpFailed() else httpOk().also { title = name }
        }

        override suspend fun deletePlaylist(playlistId: String) = run {
            calls += "delete:$playlistId"
            if (fail) httpFailed() else httpOk().also { deleted = true }
        }
    }
}

class PlaylistEditorTest {
    private val notices = CopyOnWriteArrayList<String>()
    private val closers = mutableListOf<() -> Unit>()

    @AfterTest
    fun tearDown() = closers.forEach { onEdt(it) }

    private class Setup(val yt: FakeYouTubePlaylists, val catalog: CatalogStateHolder, val sidebar: CatalogSidebarStateHolder, val editor: DesktopPlaylistEditor)

    private fun open(size: Int, pageSize: Int = 100): Setup {
        val yt = FakeYouTubePlaylists(size, pageSize)
        val catalog = CatalogStateHolder(yt.catalog, Dispatchers.Swing, Dispatchers.IO)
        val sidebar = CatalogSidebarStateHolder(yt.catalog)
        val editor = DesktopPlaylistEditor(yt.innertube, catalog, sidebar, { true }) { notices += it }
        closers += { editor.close(); catalog.close(); sidebar.close() }
        onEdt {
            catalog.loadLibrary(CatalogLibraryCollection.PLAYLISTS)
            sidebar.refresh(true)
        }
        waitFor("library loaded") { !catalog.state.value.isLoading && sidebar.playlists.value.isNotEmpty() }
        onEdt { catalog.openEntry(yt.entry()) }
        waitFor("playlist open") { (catalog.state.value.currentEntry as? CatalogEntry.Playlist)?.id == yt.playlistId && !catalog.state.value.isLoading }
        return Setup(yt, catalog, sidebar, editor)
    }

    /** Every track the open page lists, in order, across loaded pages. */
    private fun Setup.pageIds() = catalog.state.value.sections
        .filter { it.id.startsWith("playlist-${yt.playlistId.value}") && !it.id.contains("related") }
        .flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>().map { it.id.value }

    private fun Setup.pageTracks() = catalog.state.value.sections
        .filter { it.id.startsWith("playlist-${yt.playlistId.value}") && !it.id.contains("related") }
        .flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>()

    private fun Setup.serverIds() = synchronized(yt.server) { yt.server.map { it.videoId } }

    private fun Setup.playlist() = catalog.state.value.currentEntry as CatalogEntry.Playlist

    @Test
    fun removingATrackUpdatesThePageAndYouTube() {
        val s = open(5)
        val third = s.pageTracks()[2]
        onEdt { s.editor.remove(s.playlist(), third) }
        assertEquals(listOf("v1", "v2", "v4", "v5"), s.pageIds(), "removed from the page at once")
        assertEquals(4, s.playlist().trackCount, "the header count follows")
        waitFor("server updated") { s.serverIds() == listOf("v1", "v2", "v4", "v5") }
        assertEquals("remove:PLmine:v3:set3", s.yt.calls.single(), "the API takes the id without VL")
        waitFor("notice") { notices.lastOrNull() == "«Canción v3» quitada de la playlist" }
    }

    @Test
    fun aRefusedRemovalPutsTheTrackBack() {
        val s = open(4)
        s.yt.fail = true
        onEdt { s.editor.remove(s.playlist(), s.pageTracks()[0]) }
        waitFor("notice") { notices.lastOrNull() == "No se pudo quitar la canción" }
        assertEquals(listOf("v1", "v2", "v3", "v4"), s.pageIds())
        assertEquals(4, s.playlist().trackCount, "and so does the count")
    }

    @Test
    fun movingTracksUpAndDownMatchesYouTube() {
        val s = open(12)
        val random = Random(7)
        repeat(40) { step ->
            val count = s.pageIds().size
            val from = random.nextInt(count)
            val to = if (random.nextBoolean()) from - 1 else from + 1
            if (to !in 0 until count) return@repeat
            val expected = s.pageIds().toMutableList().apply { add(to, removeAt(from)) }
            onEdt { s.editor.move(s.playlist(), from, to) }
            assertEquals(expected, s.pageIds(), "step $step: page shows the move at once")
            waitFor("step $step reaches YouTube") { s.serverIds() == expected }
        }
        // The first and the last row can move to the very ends.
        onEdt { s.editor.move(s.playlist(), 1, 0) }
        waitFor("to top") { s.serverIds() == s.pageIds() }
        onEdt { s.editor.move(s.playlist(), 10, 11) }
        waitFor("to bottom") { s.serverIds() == s.pageIds() }
        assertTrue(s.yt.calls.last().endsWith(":null"), "moving to the end has no successor: ${s.yt.calls.last()}")
    }

    @Test
    fun movingWithExplicitTracksHiddenMovesTheRowsOnScreen() {
        val s = open(9) // v3, v6 and v9 are explicit and hidden
        fun visible() = s.pageTracks().filterNot { it.isExplicit }
        val random = Random(3)
        repeat(25) { step ->
            val rows = visible()
            val index = random.nextInt(rows.size)
            val neighbor = if (random.nextBoolean()) index - 1 else index + 1
            if (neighbor !in rows.indices) return@repeat
            val expected = rows.map { it.id.value }.toMutableList().apply { add(neighbor, removeAt(index)) }
            onEdt { s.editor.moveNextTo(s.playlist(), rows[index], rows[neighbor]) }
            assertEquals(expected, visible().map { it.id.value }, "step $step: the two rows on screen swap")
            waitFor("step $step reaches YouTube") { s.serverIds() == s.pageIds() }
        }
        assertEquals(9, s.serverIds().size)
    }

    @Test
    fun quickClicksReachYouTubeInTheOrderTheyWereMade() {
        val s = open(10)
        val random = Random(11)
        s.yt.latency = { random.nextLong(0, 250) }
        // Ten fast clicks, without waiting for YouTube in between.
        repeat(10) {
            val rows = s.pageTracks()
            val index = random.nextInt(rows.size - 1)
            onEdt { s.editor.moveNextTo(s.playlist(), rows[index], rows[index + 1]) }
        }
        waitFor("all moves answered") { s.yt.calls.size == 10 }
        assertEquals(s.pageIds(), s.serverIds(), "YouTube ends with the order shown")
    }

    @Test
    fun aRefusedMoveIsUndone() {
        val s = open(3)
        s.yt.fail = true
        onEdt { s.editor.move(s.playlist(), 0, 1) }
        waitFor("notice") { notices.lastOrNull() == "No se pudo mover la canción" }
        assertEquals(listOf("v1", "v2", "v3"), s.pageIds())
    }

    @Test
    fun renameShowsEverywhereAndIsUndoneIfRefused() {
        val s = open(3)
        onEdt { s.editor.rename(s.playlist(), "  Nueva  ") }
        assertEquals("Nueva", s.playlist().title, "the header shows the new name at once (trimmed)")
        assertEquals("Nueva", s.sidebar.playlists.value.single().title, "and the sidebar")
        waitFor("renamed") { notices.lastOrNull() == "Playlist renombrada" }
        assertEquals("rename:PLmine:Nueva", s.yt.calls.single())
        // Same or blank name: nothing to do.
        onEdt { s.editor.rename(s.playlist(), "Nueva"); s.editor.rename(s.playlist(), "   ") }
        Thread.sleep(300)
        assertEquals(1, s.yt.calls.size)

        s.yt.fail = true
        onEdt { s.editor.rename(s.playlist(), "Otra") }
        waitFor("refused") { notices.lastOrNull() == "No se pudo renombrar la playlist" }
        assertEquals("Nueva", s.playlist().title)
        // The sidebar follows YouTube again a moment later.
        waitFor("sidebar resynced", timeoutMs = 8_000) { s.sidebar.playlists.value.single().title == "Nueva" }
    }

    @Test
    fun aSuccessfulRenameIsNotUndoneByYouTubeStillListingTheOldName() {
        val s = open(3)
        val staleTitle = s.yt.title
        onEdt { s.editor.rename(s.playlist(), "Nueva") }
        waitFor("renamed") { notices.lastOrNull() == "Playlist renombrada" }
        s.yt.title = staleTitle // YouTube's lists lag behind for a while
        Thread.sleep(4_000)
        assertEquals("Nueva", s.sidebar.playlists.value.single().title)
    }

    @Test
    fun deleteLeavesThePageAndTheSidebar() {
        val s = open(3)
        onEdt { s.editor.delete(s.playlist()) }
        assertTrue(s.sidebar.playlists.value.isEmpty(), "gone from the sidebar at once")
        assertTrue(s.catalog.state.value.currentEntry !is CatalogEntry.Playlist, "back to the previous page")
        waitFor("deleted") { notices.lastOrNull() == "Playlist «Mi lista» eliminada" }
        assertEquals("delete:PLmine", s.yt.calls.single())
        s.yt.deleted = false // YouTube still lists it for a while
        Thread.sleep(4_000)
        assertTrue(s.sidebar.playlists.value.isEmpty(), "it does not come back while YouTube lags")
    }

    @Test
    fun tracksBeyondTheFirstPageCanBeRemovedAndMoved() {
        val s = open(230)
        onEdt { s.catalog.loadMore() }
        waitFor("page 2") { s.pageIds().size == 200 }
        onEdt { s.catalog.loadMore() }
        waitFor("page 3") { s.pageIds().size == 230 }
        assertEquals((1..230).map { "v$it" }, s.pageIds())

        val far = s.pageTracks()[150]
        onEdt { s.editor.remove(s.playlist(), far) }
        waitFor("removed far track") { s.serverIds().size == 229 }
        assertEquals(s.serverIds(), s.pageIds())

        onEdt { s.editor.move(s.playlist(), 180, 179) }
        waitFor("moved far track") { s.serverIds() == s.pageIds() && s.yt.calls.any { it.startsWith("move:") } }
        assertEquals("v182", s.pageIds()[179])
        // Moving across a page boundary.
        onEdt { s.editor.move(s.playlist(), 100, 99) }
        waitFor("moved across pages") { s.serverIds() == s.pageIds() && s.yt.calls.count { it.startsWith("move:") } == 2 }
    }
}
