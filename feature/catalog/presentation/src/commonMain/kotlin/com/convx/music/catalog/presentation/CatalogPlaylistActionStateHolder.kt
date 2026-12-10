package com.convx.music.catalog.presentation

import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogError
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogLibraryCollection
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.MusicCatalogRepository
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.library.AddSongToMusicPlaylist
import com.convx.music.library.CreateMusicPlaylist
import com.convx.music.library.MusicLibraryMutationError
import com.convx.music.library.MusicLibraryMutationResult
import com.convx.music.library.MusicPlaylistCreationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CatalogPlaylistActionState(
    val selectedTrack: CatalogEntry.Track? = null,
    val playlists: List<CatalogEntry.Playlist> = emptyList(),
    val isLoadingPlaylists: Boolean = false,
    val isLoadingMorePlaylists: Boolean = false,
    val continuationToken: String? = null,
    val playlistError: String? = null,
    val pendingPlaylistIds: Set<CatalogId> = emptySet(),
    val isCreatingPlaylist: Boolean = false,
    val message: String? = null,
    /** The rest of the tracks when a whole album or playlist is being added ([selectedTrack] is the first). */
    val extraTracks: List<CatalogEntry.Track> = emptyList(),
    /** What the picker adds when it is more than one track, e.g. the album title. */
    val selectionTitle: String? = null,
    /** The last playlist this picker created, so account lists elsewhere (the sidebar) can show it. */
    val createdPlaylist: CatalogEntry.Playlist? = null,
) {
    val isPickerVisible: Boolean get() = selectedTrack != null
    val selectedTracks: List<CatalogEntry.Track> get() = listOfNotNull(selectedTrack) + extraTracks
}

/** Coordinates the editable remote playlists and add-track mutation for a single picker. */
class CatalogPlaylistActionStateHolder(
    private val catalog: MusicCatalogRepository,
    private val addTrackToPlaylist: AddSongToMusicPlaylist,
    private val createPlaylist: CreateMusicPlaylist,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val mutableState = MutableStateFlow(CatalogPlaylistActionState())
    private var playlistRequest: Job? = null

    val state: StateFlow<CatalogPlaylistActionState> = mutableState.asStateFlow()

    fun openPicker(track: CatalogEntry.Track) {
        if (track.id.providerId != YOUTUBE_MUSIC_PROVIDER || track.id.value.isBlank()) {
            mutableState.value = mutableState.value.copy(message = "This track can't be added to a playlist.")
            return
        }

        playlistRequest?.cancel()
        mutableState.value = CatalogPlaylistActionState(
            selectedTrack = track,
            isLoadingPlaylists = true,
        )
        playlistRequest = scope.launch { loadPlaylistPage() }
    }

    /** Opens the picker for several tracks at once (an album or playlist), added in order. */
    fun openPicker(tracks: List<CatalogEntry.Track>, title: String) {
        val addable = tracks.filter { it.id.providerId == YOUTUBE_MUSIC_PROVIDER && it.id.value.isNotBlank() }
            .distinctBy { it.id }
        if (addable.isEmpty()) {
            mutableState.value = mutableState.value.copy(message = "These tracks can't be added to a playlist.")
            return
        }
        playlistRequest?.cancel()
        mutableState.value = CatalogPlaylistActionState(
            selectedTrack = addable.first(),
            extraTracks = addable.drop(1),
            selectionTitle = title,
            isLoadingPlaylists = true,
        )
        playlistRequest = scope.launch { loadPlaylistPage() }
    }

    fun loadMorePlaylists() {
        val current = mutableState.value
        val token = current.continuationToken ?: return
        if (current.selectedTrack == null || current.isLoadingPlaylists || current.isLoadingMorePlaylists) return
        playlistRequest?.cancel()
        playlistRequest = scope.launch { loadPlaylistPage(token, append = true) }
    }

    fun retryPlaylists() {
        val current = mutableState.value
        if (current.selectedTrack == null || current.isLoadingPlaylists || current.isLoadingMorePlaylists) return
        playlistRequest?.cancel()
        playlistRequest = scope.launch {
            val append = current.playlists.isNotEmpty()
            loadPlaylistPage(current.continuationToken.takeIf { append }, append = append)
        }
    }

    fun addToPlaylist(playlist: CatalogEntry.Playlist) {
        val current = mutableState.value
        val track = current.selectedTrack ?: return
        val tracks = current.selectedTracks
        if (current.pendingPlaylistIds.isNotEmpty() || current.isCreatingPlaylist) return
        if (!playlist.isEditable || playlist.id.providerId != YOUTUBE_MUSIC_PROVIDER || playlist.id.value.isBlank()) {
            mutableState.value = current.copy(message = "This playlist can't be changed.")
            return
        }

        mutableState.value = current.copy(
            pendingPlaylistIds = current.pendingPlaylistIds + playlist.id,
            message = null,
        )
        scope.launch {
            val (added, error) = addAll(playlist.id.value, tracks)
            val latest = mutableState.value
            val pending = latest.pendingPlaylistIds - playlist.id
            mutableState.value = if (added > 0) {
                latest.closedFor(track).copy(
                    pendingPlaylistIds = pending,
                    message = when {
                        tracks.size == 1 -> "Added to ${playlist.title}."
                        added == tracks.size -> "Added $added tracks to ${playlist.title}."
                        else -> "Added $added of ${tracks.size} tracks to ${playlist.title}."
                    },
                )
            } else {
                latest.copy(pendingPlaylistIds = pending, message = (error ?: MusicLibraryMutationError.UNAVAILABLE).toMessage())
            }
        }
    }

    fun createPlaylistAndAdd(title: String) {
        val current = mutableState.value
        val track = current.selectedTrack ?: return
        val tracks = current.selectedTracks
        val normalizedTitle = title.trim()
        if (normalizedTitle.isBlank()) {
            mutableState.value = current.copy(message = "Enter a playlist name first.")
            return
        }
        if (current.pendingPlaylistIds.isNotEmpty() || current.isCreatingPlaylist) return

        mutableState.value = current.copy(isCreatingPlaylist = true, message = null)
        scope.launch {
            val created = try {
                withContext(workDispatcher) { createPlaylist(normalizedTitle) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                MusicPlaylistCreationResult.Failure(MusicLibraryMutationError.UNAVAILABLE)
            }

            when (created) {
                is MusicPlaylistCreationResult.Failure -> {
                    mutableState.value = mutableState.value.copy(
                        isCreatingPlaylist = false,
                        message = created.error.toMessage(),
                    )
                }
                is MusicPlaylistCreationResult.Success -> {
                    val playlist = CatalogEntry.Playlist(
                        id = CatalogId(YOUTUBE_MUSIC_PROVIDER, created.playlistId),
                        title = normalizedTitle,
                        artworkUrls = emptyList(),
                        description = null,
                        trackCount = 0,
                        isEditable = true,
                    )
                    val (added, error) = addAll(playlist.id.value, tracks)
                    val latest = mutableState.value
                    val updatedPlaylists = (latest.playlists + playlist).distinctBy(CatalogEntry.Playlist::id)
                    mutableState.value = when {
                        added == tracks.size -> latest.closedFor(track).copy(
                            playlists = updatedPlaylists,
                            isCreatingPlaylist = false,
                            createdPlaylist = playlist.copy(trackCount = added),
                            message = if (tracks.size == 1) "Created and added to $normalizedTitle."
                            else "Created $normalizedTitle with $added tracks.",
                        )
                        added > 0 -> latest.closedFor(track).copy(
                            playlists = updatedPlaylists,
                            isCreatingPlaylist = false,
                            createdPlaylist = playlist.copy(trackCount = added),
                            message = "Created $normalizedTitle with $added of ${tracks.size} tracks.",
                        )
                        else -> latest.copy(
                            playlists = updatedPlaylists,
                            isCreatingPlaylist = false,
                            createdPlaylist = playlist.copy(trackCount = added),
                            message = "Playlist created, but couldn't add the track. " +
                                (error ?: MusicLibraryMutationError.UNAVAILABLE).toMessage(),
                        )
                    }
                }
            }
        }
    }

    fun dismissPicker() {
        playlistRequest?.cancel()
        playlistRequest = null
        mutableState.value = mutableState.value.copy(
            selectedTrack = null,
            extraTracks = emptyList(),
            selectionTitle = null,
            playlists = emptyList(),
            isLoadingPlaylists = false,
            isLoadingMorePlaylists = false,
            continuationToken = null,
            playlistError = null,
        )
    }

    fun clearMessage() {
        mutableState.value = mutableState.value.copy(message = null)
    }

    fun close() {
        playlistRequest?.cancel()
        scope.cancel()
    }

    /** Adds [tracks] one by one, in order; returns how many were added and the first error. */
    private suspend fun addAll(
        playlistId: String,
        tracks: List<CatalogEntry.Track>,
    ): Pair<Int, MusicLibraryMutationError?> {
        var added = 0
        var firstError: MusicLibraryMutationError? = null
        // One request per batch; a batch YouTube refuses (or a provider that can't batch) goes one by one,
        // so a single unavailable track doesn't sink the rest. The order is kept either way.
        for (batch in tracks.chunked(BATCH_SIZE)) {
            if (batch.size > 1) {
                when (val result = attempt { addTrackToPlaylist.all(playlistId, batch.map { it.id.value }) }) {
                    MusicLibraryMutationResult.Success -> { added += batch.size; continue }
                    is MusicLibraryMutationResult.Failure ->
                        if (result.error.stopsEverything()) return added to (firstError ?: result.error)
                }
            }
            for (track in batch) {
                when (val result = attempt { addTrackToPlaylist(playlistId, track.id.value) }) {
                    MusicLibraryMutationResult.Success -> added++
                    is MusicLibraryMutationResult.Failure -> {
                        if (firstError == null) firstError = result.error
                        if (result.error.stopsEverything()) return added to firstError
                    }
                }
            }
        }
        return added to firstError
    }

    private suspend fun attempt(call: suspend () -> MusicLibraryMutationResult): MusicLibraryMutationResult = try {
        withContext(workDispatcher) { call() }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        MusicLibraryMutationResult.Failure(MusicLibraryMutationError.UNAVAILABLE)
    }

    /** Signed out or offline: the rest would fail the same way. */
    private fun MusicLibraryMutationError.stopsEverything() =
        this == MusicLibraryMutationError.UNAUTHORIZED || this == MusicLibraryMutationError.OFFLINE

    private companion object {
        const val BATCH_SIZE = 50
    }

    /** Closes the picker if it still shows the selection that started with [first]. */
    private fun CatalogPlaylistActionState.closedFor(first: CatalogEntry.Track) =
        if (selectedTrack?.id == first.id) copy(selectedTrack = null, extraTracks = emptyList(), selectionTitle = null) else this

    private suspend fun loadPlaylistPage(token: String? = null, append: Boolean = false) {
        val selectedTrackId = mutableState.value.selectedTrack?.id ?: return
        mutableState.value = mutableState.value.copy(
            isLoadingPlaylists = !append,
            isLoadingMorePlaylists = append,
            playlistError = null,
        )

        val result = try {
            withContext(workDispatcher) {
                catalog.library(CatalogLibraryCollection.PLAYLISTS, token)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            CatalogResult.Failure(CatalogError.Unknown)
        }

        val latest = mutableState.value
        if (latest.selectedTrack?.id != selectedTrackId) return
        mutableState.value = when (result) {
            is CatalogResult.Success -> {
                val pagePlaylists = result.value.entries
                    .filterIsInstance<CatalogEntry.Playlist>()
                    .filter { it.isEditable && it.id.providerId == YOUTUBE_MUSIC_PROVIDER }
                val nextToken = result.value.continuationToken
                if (append && nextToken != null && nextToken == token) {
                    latest.copy(
                        isLoadingPlaylists = false,
                        isLoadingMorePlaylists = false,
                        playlistError = "Couldn't load more playlists. Try again.",
                    )
                } else {
                    val combinedPlaylists = if (append) {
                        (latest.playlists + pagePlaylists).distinctBy(CatalogEntry.Playlist::id)
                    } else {
                        pagePlaylists
                    }
                    latest.copy(
                        playlists = combinedPlaylists,
                        isLoadingPlaylists = false,
                        isLoadingMorePlaylists = false,
                        continuationToken = nextToken,
                        playlistError = if (combinedPlaylists.isEmpty() && nextToken == null) {
                            "No editable playlists found."
                        } else {
                            null
                        },
                    )
                }
            }
            is CatalogResult.Failure -> latest.copy(
                isLoadingPlaylists = false,
                isLoadingMorePlaylists = false,
                playlistError = result.error.toMessage(),
            )
        }
    }
}

private fun MusicLibraryMutationError.toMessage(): String = when (this) {
    MusicLibraryMutationError.UNAUTHORIZED -> "Sign in again to update your music library."
    MusicLibraryMutationError.OFFLINE -> "You're offline. Playlist changes need a connection."
    MusicLibraryMutationError.REJECTED -> "The music service couldn't update this playlist."
    MusicLibraryMutationError.UNAVAILABLE -> "Couldn't update your music library. Try again."
}
