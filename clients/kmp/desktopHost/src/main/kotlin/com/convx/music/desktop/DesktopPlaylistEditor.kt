package com.convx.music.desktop

import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.presentation.CatalogStateHolder
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Editing the user's own playlists: remove, reorder, rename and delete. Every change shows at once on the
 * open page (optimistic) and is undone with a notice if YouTube refuses it.
 */
internal class DesktopPlaylistEditor(
    private val innertube: InnertubeRepository,
    private val catalog: CatalogStateHolder,
    private val sidebar: com.convx.music.catalog.presentation.CatalogSidebarStateHolder,
    private val isSignedIn: () -> Boolean,
    private val notify: (String) -> Unit,
) {
    /**
     * Re-reads the sidebar playlists a little later, after a refused edit, to show YouTube's real state.
     * Not after one that worked: YouTube keeps listing the old name (or the deleted playlist) for a few
     * seconds, and the sidebar would flip back to it.
     */
    private fun resyncSidebar() {
        scope.launch {
            kotlinx.coroutines.delay(RESYNC_DELAY_MS)
            sidebar.refresh(isSignedIn())
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    // Edits reach YouTube one at a time and in the order they were made: quick clicks on the arrows
    // otherwise race, and YouTube applies the moves out of order.
    private val requests = kotlinx.coroutines.sync.Mutex()

    private suspend fun <T> inOrder(call: suspend () -> T): T = requests.withLock { withContext(Dispatchers.IO) { call() } }

    fun remove(playlist: CatalogEntry.Playlist, track: CatalogEntry.Track) {
        val itemId = track.playlistItemId ?: return notify("Esta canción no se puede quitar desde aquí")
        val before = openTracks() ?: return
        catalog.editOpenPlaylist(tracks = { list -> list.filterNot { it.playlistItemId == itemId } })
        scope.launch {
            val ok = inOrder { innertube.removeFromPlaylist(playlist.apiId, track.id.value, itemId).isSuccess }
            if (ok) notify("«${track.title}» quitada de la playlist")
            else {
                catalog.editOpenPlaylist(tracks = { before })
                notify("No se pudo quitar la canción")
            }
        }
    }

    /**
     * Moves [track] to where [neighbor] (the row above or below it on screen) is. Works on the tracks
     * themselves, not on screen positions, since hidden tracks (explicit, videos) are not on screen.
     */
    fun moveNextTo(playlist: CatalogEntry.Playlist, track: CatalogEntry.Track, neighbor: CatalogEntry.Track) {
        val tracks = openTracks() ?: return
        val from = tracks.indexOfFirst { it.playlistItemId != null && it.playlistItemId == track.playlistItemId }
        val to = tracks.indexOfFirst { it.playlistItemId != null && it.playlistItemId == neighbor.playlistItemId }
        if (from < 0 || to < 0) return
        move(playlist, from, to)
    }

    /** Moves the track at [from] to position [to] of the open playlist. */
    fun move(playlist: CatalogEntry.Playlist, from: Int, to: Int) {
        val before = openTracks() ?: return
        if (from !in before.indices || to !in before.indices || from == to) return
        val moved = before[from]
        val itemId = moved.playlistItemId ?: return
        val after = before.toMutableList().apply { add(to, removeAt(from)) }
        // YouTube places the item before its new successor (none = at the end).
        val successor = after.getOrNull(to + 1)?.playlistItemId
        catalog.editOpenPlaylist(tracks = { after })
        scope.launch {
            val ok = inOrder { innertube.moveSongPlaylist(playlist.apiId, itemId, successor).isSuccess }
            if (!ok) {
                catalog.editOpenPlaylist(tracks = { before })
                notify("No se pudo mover la canción")
            }
        }
    }

    fun rename(playlist: CatalogEntry.Playlist, name: String) {
        val title = name.trim()
        if (title.isEmpty() || title == playlist.title) return
        catalog.editOpenPlaylist(title = title)
        sidebar.editPlaylists { list -> list.map { if (it.id == playlist.id) it.copy(title = title) else it } }
        scope.launch {
            val ok = inOrder { innertube.renamePlaylist(playlist.apiId, title).isSuccess }
            if (ok) {
                notify("Playlist renombrada")
            } else {
                catalog.editOpenPlaylist(title = playlist.title)
                notify("No se pudo renombrar la playlist")
                resyncSidebar()
            }
        }
    }

    /** Removes the playlist from the sidebar and the page at once; the request follows. */
    fun delete(playlist: CatalogEntry.Playlist) {
        sidebar.editPlaylists { list -> list.filterNot { it.id == playlist.id } }
        if ((catalog.state.value.currentEntry as? CatalogEntry.Playlist)?.id == playlist.id) catalog.goBack()
        catalog.removeEntryFromPage(playlist.id)
        scope.launch {
            val ok = inOrder { innertube.deletePlaylist(playlist.apiId).isSuccess }
            notify(if (ok) "Playlist «${playlist.title}» eliminada" else "No se pudo eliminar la playlist")
            if (!ok) resyncSidebar()
        }
    }

    fun close() = scope.cancel()

    private fun openTracks(): List<CatalogEntry.Track>? {
        val state = catalog.state.value
        val playlist = state.currentEntry as? CatalogEntry.Playlist ?: return null
        return state.sections.firstOrNull { it.id == "playlist-${playlist.id.value}" }
            ?.entries?.filterIsInstance<CatalogEntry.Track>()
    }

    private companion object {
        const val RESYNC_DELAY_MS = 3_000L
    }

    /** The playlist API takes the id without the browse prefix. */
    private val CatalogEntry.Playlist.apiId: String get() = id.value.removePrefix("VL")
}
