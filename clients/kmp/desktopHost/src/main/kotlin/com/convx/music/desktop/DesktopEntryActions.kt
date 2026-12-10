package com.convx.music.desktop

import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.MusicCatalogRepository
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackRequestTrack
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * What the context menus do, shared by rows, cards, the queue and the player menu:
 * queue placement, whole albums/playlists without opening them, radio, links and subscriptions.
 * Short confirmations go through [notify].
 */
internal class DesktopEntryActions(
    private val catalog: MusicCatalogRepository,
    private val innertube: InnertubeRepository,
    private val controller: PlaybackController,
    private val radio: DesktopRadio,
    private val downloads: DesktopDownloads,
    private val notify: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)

    /** Puts [tracks] right after the current one (or plays them when nothing is queued). */
    fun playNext(tracks: List<PlaybackRequestTrack>, label: String) {
        if (tracks.isEmpty()) return
        val queue = controller.queueSnapshot.value
        if (queue.entries.isEmpty() || queue.currentIndex < 0) {
            radio.stop()
            controller.playQueue(tracks, 0)
            return
        }
        val placed = placeAt(tracks, queue.currentIndex + 1)
        notifyPlacement(tracks, placed, label, "se reproducirá a continuación", "se reproducirán a continuación")
    }

    /** Adds [tracks] at the end of the queue. */
    fun enqueue(tracks: List<PlaybackRequestTrack>, label: String) {
        if (tracks.isEmpty()) return
        val queue = controller.queueSnapshot.value
        if (queue.entries.isEmpty() || queue.currentIndex < 0) {
            radio.stop()
            controller.playQueue(tracks, 0)
            return
        }
        val placed = placeAt(tracks, queue.entries.size)
        notifyPlacement(tracks, placed, label, "añadida a la cola", "añadidas a la cola")
    }

    /**
     * Places [tracks] starting at [target] and returns those actually placed. A track still to come in the
     * queue (or playing now) is left where it is; one that already played is moved up again, since the
     * player keeps a single copy of each track.
     */
    private fun placeAt(tracks: List<PlaybackRequestTrack>, target: Int): List<PlaybackRequestTrack> {
        val before = controller.queueSnapshot.value
        val placeable = tracks.filter { track ->
            val index = before.entries.indexOfFirst { it.id == track.id && it.providerId == track.providerId }
            index < 0 || index < before.currentIndex
        }
        if (placeable.isEmpty()) return emptyList()
        controller.appendQueue(placeable)
        var position = target
        for (track in placeable) {
            val snapshot = controller.queueSnapshot.value
            val from = snapshot.entries.indexOfFirst { it.id == track.id && it.providerId == track.providerId }
            if (from < 0) continue
            val to = (if (from < position) position - 1 else position).coerceIn(0, snapshot.entries.lastIndex)
            if (from != to) controller.moveQueueItem(from, to)
            position = to + 1
        }
        return placeable
    }

    private fun notifyPlacement(
        requested: List<PlaybackRequestTrack>,
        placed: List<PlaybackRequestTrack>,
        label: String,
        oneDone: String,
        manyDone: String,
    ) {
        val current = controller.queueSnapshot.value.let { it.entries.getOrNull(it.currentIndex) }
        notify(
            when {
                placed.isEmpty() && requested.size == 1 && requested[0].id == current?.id -> "$label ya está sonando"
                placed.isEmpty() -> if (requested.size == 1) "$label ya está en la cola" else "Esas canciones ya están en la cola"
                placed.size == requested.size -> if (requested.size == 1) "$label $oneDone" else "$label: ${songs(placed.size)} $manyDone"
                else -> {
                    val skipped = requested.size - placed.size
                    "${songs(placed.size)} ${if (placed.size == 1) oneDone else manyDone} " +
                        "($skipped ${if (skipped == 1) "ya estaba" else "ya estaban"} en la cola)"
                }
            },
        )
    }

    fun startRadio(track: PlaybackRequestTrack) {
        radio.start(track)
        notify("Radio de «${track.title}»")
    }

    /** The artist's radio, as YouTube Music offers it on the artist page. */
    fun startArtistRadio(artist: CatalogEntry.Artist) {
        scope.launch {
            val endpoint = try {
                withContext(Dispatchers.IO) { innertube.artist(artist.id.value) }.getOrNull()?.artist?.let { it.radioEndpoint ?: it.shuffleEndpoint }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (endpoint != null && radio.startFromEndpoint(endpoint)) notify("Radio de ${artist.title}")
            else notify("No se pudo iniciar la radio de ${artist.title}")
        }
    }

    /** Plays a whole album or playlist without opening its page. */
    fun playCollection(entry: CatalogEntry, shuffle: Boolean) = withTracks(entry) { tracks ->
        radio.stop()
        if (shuffle) controller.setShuffleEnabled(true)
        controller.playQueue(tracks, if (shuffle) tracks.indices.random() else 0)
    }

    fun playCollectionNext(entry: CatalogEntry) = withTracks(entry) { playNext(it, "«${entry.title}»") }

    fun enqueueCollection(entry: CatalogEntry) = withTracks(entry) { enqueue(it, "«${entry.title}»") }

    fun radioFromCollection(entry: CatalogEntry) = withTracks(entry) { tracks -> startRadio(tracks.first()) }

    /** Saves [tracks] for offline listening. */
    fun download(tracks: List<CatalogEntry.Track>, label: String) {
        val added = downloads.download(tracks)
        notify(
            when {
                added == 0 && tracks.size == 1 -> "$label ya está descargada"
                added == 0 -> "Esas canciones ya están descargadas"
                tracks.size == 1 -> "Descargando $label"
                added == tracks.size -> "Descargando $label: ${songs(added)}"
                else -> (tracks.size - added).let { skipped ->
                    "Descargando ${songs(added)} ($skipped ${if (skipped == 1) "ya estaba descargada" else "ya estaban descargadas"})"
                }
            },
        )
    }

    /** Downloads every playable track of an album or playlist without opening it. */
    fun downloadCollection(entry: CatalogEntry) {
        scope.launch {
            val tracks = try {
                withContext(Dispatchers.IO) { collectionCatalogTracks(entry) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (tracks.isEmpty()) notify("No se pudieron cargar las canciones")
            else download(
                // Album rows rarely carry their own cover or album: take them from the album itself.
                tracks.map { track ->
                    if (entry !is CatalogEntry.Album) track
                    else track.copy(
                        artworkUrls = track.artworkUrls.ifEmpty { entry.artworkUrls },
                        album = track.album ?: com.convx.music.catalog.CatalogAlbumReference(entry.id, entry.title, entry.artworkUrls),
                        artists = track.artists.ifEmpty { entry.artists },
                    )
                },
                "«${entry.title}»",
            )
        }
    }

    /** Loads every track of an album or playlist (all pages) and hands them to [pick] (the playlist picker). */
    fun addCollectionToPlaylist(entry: CatalogEntry, pick: (List<CatalogEntry.Track>, String) -> Unit) {
        scope.launch {
            val tracks = try {
                withContext(Dispatchers.IO) { collectionCatalogTracks(entry) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (tracks.isEmpty()) notify("No se pudieron cargar las canciones") else pick(tracks, entry.title)
        }
    }

    fun copyLink(entry: CatalogEntry) {
        val link = linkFor(entry) ?: return
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(link), null)
        notify("Enlace copiado")
    }

    fun copyTrackLink(track: PlaybackRequestTrack) {
        if (track.providerId != YOUTUBE_MUSIC_PROVIDER) return
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection("https://music.youtube.com/watch?v=${track.id}"), null)
        notify("Enlace copiado")
    }

    fun subscribe(artist: CatalogEntry.Artist, subscribe: Boolean, onFailure: () -> Unit = {}) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { innertube.subscribeChannel(artist.id.value, subscribe) }
            if (result.isFailure) onFailure()
            notify(
                when {
                    result.isFailure -> "No se pudo actualizar la suscripción"
                    subscribe -> "Te suscribiste a ${artist.title}"
                    else -> "Cancelaste la suscripción a ${artist.title}"
                },
            )
        }
    }

    /** Removes one listen from the YouTube history; [onFailure] undoes the optimistic removal. */
    fun removeFromHistory(track: CatalogEntry.Track, onFailure: () -> Unit) {
        val token = track.historyRemoveToken ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { innertube.feedback(listOf(token)) }.getOrDefault(false)
            if (ok) notify("«${track.title}» quitada del historial")
            else {
                onFailure()
                notify("No se pudo quitar del historial")
            }
        }
    }

    fun close() = scope.cancel()

    private fun withTracks(entry: CatalogEntry, block: (List<PlaybackRequestTrack>) -> Unit) {
        scope.launch {
            val tracks = try {
                withContext(Dispatchers.IO) { collectionTracks(entry) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (tracks.isEmpty()) notify("No se pudieron cargar las canciones") else block(tracks)
        }
    }

    private suspend fun collectionTracks(entry: CatalogEntry): List<PlaybackRequestTrack> =
        collectionCatalogTracks(entry).map { it.toRequest() }

    private suspend fun collectionCatalogTracks(entry: CatalogEntry): List<CatalogEntry.Track> {
        val tracks = when (entry) {
            is CatalogEntry.Album -> (catalog.album(entry.id) as? CatalogResult.Success)?.value?.tracks.orEmpty()
            is CatalogEntry.Playlist -> {
                val first = (catalog.playlist(entry.id) as? CatalogResult.Success)?.value ?: return emptyList()
                val all = first.tracks.toMutableList()
                var token = first.continuationToken
                var pages = 0
                val seen = all.mapTo(mutableSetOf()) { it.playlistItemId ?: it.id.value }
                var repeated = 0
                while (token != null && pages < MAX_PLAYLIST_PAGES) {
                    val page = (catalog.playlistContinuation(entry.id, token) as? CatalogResult.Success)?.value ?: break
                    val fresh = page.tracks.filter { seen.add(it.playlistItemId ?: it.id.value) }
                    // YouTube sometimes answers with rows already loaded (a visitor id issued seconds ago):
                    // ask again with the same token a moment later, a few times at most.
                    if (fresh.isEmpty() && page.tracks.isNotEmpty()) {
                        if (++repeated > MAX_REPEATED_PAGES) break
                        kotlinx.coroutines.delay(1_000L * repeated)
                        continue
                    }
                    repeated = 0
                    all += fresh
                    token = page.continuationToken
                    pages++
                }
                all
            }
            else -> emptyList()
        }
        return tracks.filter { it.isPlayable }
    }

    private fun CatalogEntry.Track.toRequest() = PlaybackRequestTrack(
        providerId = id.providerId,
        id = id.value,
        title = title,
        artists = artists.map { it.name },
        durationMs = durationMillis,
        artworkUrl = artworkUrls.firstOrNull(),
    )

    private companion object {
        const val MAX_PLAYLIST_PAGES = 10
        const val MAX_REPEATED_PAGES = 4

        fun linkFor(entry: CatalogEntry): String? {
            if (entry.id.providerId != YOUTUBE_MUSIC_PROVIDER) return null
            val id = entry.id.value
            return when (entry) {
                is CatalogEntry.Track -> "https://music.youtube.com/watch?v=$id"
                is CatalogEntry.Album -> "https://music.youtube.com/browse/$id"
                is CatalogEntry.Playlist -> "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
                is CatalogEntry.Artist -> "https://music.youtube.com/channel/$id"
                is CatalogEntry.Browse -> null
            }
        }
    }
}
