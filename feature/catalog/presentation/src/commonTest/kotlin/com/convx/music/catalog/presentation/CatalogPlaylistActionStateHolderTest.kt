package com.convx.music.catalog.presentation

import com.convx.music.catalog.CatalogAlbumPage
import com.convx.music.catalog.CatalogArtistPage
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogError
import com.convx.music.catalog.CatalogHomePage
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogLibraryCollection
import com.convx.music.catalog.CatalogLibraryPage
import com.convx.music.catalog.CatalogPlaylistPage
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.CatalogSearchFilter
import com.convx.music.catalog.CatalogSearchPage
import com.convx.music.catalog.CatalogTrackPage
import com.convx.music.catalog.MusicCatalogRepository
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.library.AddSongToMusicPlaylist
import com.convx.music.library.CreateMusicPlaylist
import com.convx.music.library.MusicLibraryMutationError
import com.convx.music.library.MusicLibraryMutationResult
import com.convx.music.library.MusicPlaylistCreationResult
import com.convx.music.library.MusicPlaylistRemoteDataSource
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogPlaylistActionStateHolderTest {
    @Test
    fun pickerFiltersNonEditableAndForeignPlaylistsThenAddsTrack() = runTest {
        val repository = FakeMusicCatalogRepository().apply {
            playlistPages[null] = CatalogResult.Success(
                CatalogLibraryPage(
                    collection = CatalogLibraryCollection.PLAYLISTS,
                    entries = listOf(
                        playlist("editable"),
                        playlist("read-only", editable = false),
                        playlist("other-provider", provider = "another-provider"),
                    ),
                ),
            )
        }
        val remote = FakeMusicPlaylistRemoteDataSource()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            repository,
            AddSongToMusicPlaylist(remote),
            CreateMusicPlaylist(remote),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-1"))
        advanceUntilIdle()
        assertEquals(listOf("editable"), holder.state.value.playlists.map { it.id.value })
        assertFalse(holder.state.value.isLoadingPlaylists)

        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf("editable" to "song-1"), remote.requests)
        assertFalse(holder.state.value.isPickerVisible)
        assertEquals("Added to editable.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun failedAddLeavesPickerOpenAndShowsRecoverableMessage() = runTest {
        val repository = FakeMusicCatalogRepository().apply {
            playlistPages[null] = CatalogResult.Success(
                CatalogLibraryPage(CatalogLibraryCollection.PLAYLISTS, listOf(playlist("editable"))),
            )
        }
        val remote = FakeMusicPlaylistRemoteDataSource(
            result = MusicLibraryMutationResult.Failure(MusicLibraryMutationError.OFFLINE),
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            repository,
            AddSongToMusicPlaylist(remote),
            CreateMusicPlaylist(remote),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-2"))
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertTrue(holder.state.value.isPickerVisible)
        assertTrue(holder.state.value.pendingPlaylistIds.isEmpty())
        assertEquals("You're offline. Playlist changes need a connection.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun loadingMoreAppendsUniqueEditablePlaylistsAndStopsRepeatedCursor() = runTest {
        val repository = FakeMusicCatalogRepository().apply {
            playlistPages[null] = CatalogResult.Success(
                CatalogLibraryPage(CatalogLibraryCollection.PLAYLISTS, listOf(playlist("first")), "page-2"),
            )
            playlistPages["page-2"] = CatalogResult.Success(
                CatalogLibraryPage(CatalogLibraryCollection.PLAYLISTS, listOf(playlist("second")), "page-2"),
            )
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            repository,
            AddSongToMusicPlaylist(FakeMusicPlaylistRemoteDataSource()),
            CreateMusicPlaylist(FakeMusicPlaylistRemoteDataSource()),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-3"))
        advanceUntilIdle()
        holder.loadMorePlaylists()
        advanceUntilIdle()

        assertEquals(listOf("first"), holder.state.value.playlists.map { it.id.value })
        assertEquals("page-2", holder.state.value.continuationToken)
        assertEquals("Couldn't load more playlists. Try again.", holder.state.value.playlistError)
        assertFalse(holder.state.value.isLoadingMorePlaylists)
        holder.close()
    }

    @Test
    fun rejectsTrackFromAnotherProviderWithoutCallingRemote() = runTest {
        val remote = FakeMusicPlaylistRemoteDataSource()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            FakeMusicCatalogRepository(),
            AddSongToMusicPlaylist(remote),
            CreateMusicPlaylist(remote),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-4", provider = "another-provider"))
        advanceUntilIdle()

        assertFalse(holder.state.value.isPickerVisible)
        assertTrue(remote.requests.isEmpty())
        assertEquals("This track can't be added to a playlist.", holder.state.value.message)
        assertNull(holder.state.value.selectedTrack)
        holder.close()
    }

    @Test
    fun createAndAddCreatesRemotePlaylistBeforeAddingTheTrack() = runTest {
        val remote = FakeMusicPlaylistRemoteDataSource(
            createdPlaylistId = "new-playlist",
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            FakeMusicCatalogRepository(),
            AddSongToMusicPlaylist(remote),
            CreateMusicPlaylist(remote),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-5"))
        advanceUntilIdle()
        holder.createPlaylistAndAdd("  New Mix  ")
        advanceUntilIdle()

        assertEquals(listOf("New Mix"), remote.createRequests)
        assertEquals(listOf("new-playlist" to "song-5"), remote.requests)
        assertFalse(holder.state.value.isPickerVisible)
        assertEquals("Created and added to New Mix.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun createdPlaylistRemainsAvailableWhenAddingTheTrackFails() = runTest {
        val remote = FakeMusicPlaylistRemoteDataSource(
            result = MusicLibraryMutationResult.Failure(MusicLibraryMutationError.OFFLINE),
            createdPlaylistId = "created-before-failure",
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = CatalogPlaylistActionStateHolder(
            FakeMusicCatalogRepository(),
            AddSongToMusicPlaylist(remote),
            CreateMusicPlaylist(remote),
            dispatcher,
            dispatcher,
        )

        holder.openPicker(track("song-6"))
        advanceUntilIdle()
        holder.createPlaylistAndAdd("Saved for later")
        advanceUntilIdle()

        assertTrue(holder.state.value.isPickerVisible)
        assertEquals(listOf("created-before-failure"), holder.state.value.playlists.map { it.id.value })
        assertEquals(
            "Playlist created, but couldn't add the track. You're offline. Playlist changes need a connection.",
            holder.state.value.message,
        )
        holder.close()
    }

    private fun TestScopeHolder.holder(remote: FakeMusicPlaylistRemoteDataSource) = CatalogPlaylistActionStateHolder(
        repository, AddSongToMusicPlaylist(remote), CreateMusicPlaylist(remote), dispatcher, dispatcher,
    )

    private class TestScopeHolder(val repository: FakeMusicCatalogRepository, val dispatcher: kotlinx.coroutines.CoroutineDispatcher)

    private fun kotlinx.coroutines.test.TestScope.setup(): TestScopeHolder = TestScopeHolder(
        FakeMusicCatalogRepository().apply {
            playlistPages[null] = CatalogResult.Success(
                CatalogLibraryPage(CatalogLibraryCollection.PLAYLISTS, listOf(playlist("editable"))),
            )
        },
        StandardTestDispatcher(testScheduler),
    )

    @Test
    fun aWholeAlbumIsAddedInOrderAndThePickerCloses() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource()
        val holder = env.holder(remote)

        // Duplicates and tracks from other providers (local files) are left out.
        holder.openPicker(
            listOf(track("t1"), track("t2"), track("t1"), track("local", provider = "local"), track("t3")),
            "Álbum",
        )
        advanceUntilIdle()
        assertTrue(holder.state.value.isPickerVisible)
        assertEquals("Álbum", holder.state.value.selectionTitle)
        assertEquals(listOf("t1", "t2", "t3"), holder.state.value.selectedTracks.map { it.id.value })

        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf("editable" to "t1", "editable" to "t2", "editable" to "t3"), remote.requests)
        assertFalse(holder.state.value.isPickerVisible)
        assertTrue(holder.state.value.selectedTracks.isEmpty())
        assertNull(holder.state.value.selectionTitle)
        assertEquals("Added 3 tracks to editable.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun aTrackYouTubeRejectsDoesNotStopTheRest() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource(failing = mapOf("t2" to MusicLibraryMutationError.REJECTED))
        val holder = env.holder(remote)
        holder.openPicker(listOf(track("t1"), track("t2"), track("t3")), "Álbum")
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf("t1", "t2", "t3"), remote.requests.map { it.second })
        assertFalse(holder.state.value.isPickerVisible)
        assertEquals("Added 2 of 3 tracks to editable.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun aLongPlaylistGoesInBatchesOfFifty() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource().apply { batches = mutableListOf() }
        val holder = env.holder(remote)
        holder.openPicker((1..120).map { track("t$it") }, "Grande")
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf(50, 50, 20), remote.batches!!.map { it.size })
        assertEquals((1..120).map { "t$it" }, remote.batches!!.flatten(), "in order")
        assertTrue(remote.requests.isEmpty(), "no one-by-one requests")
        assertEquals("Added 120 tracks to editable.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun aRefusedBatchIsRetriedOneByOneInOrder() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource(failing = mapOf("t7" to MusicLibraryMutationError.REJECTED))
            .apply { batches = mutableListOf() }
        val holder = env.holder(remote)
        holder.openPicker((1..60).map { track("t$it") }, "Grande")
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf(50, 10), remote.batches!!.map { it.size })
        assertEquals((1..50).map { "t$it" }, remote.requests.map { it.second }, "first batch one by one, in order")
        assertEquals("Added 59 of 60 tracks to editable.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun anOfflineBatchStopsWithoutRetrying() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource().apply {
            batches = mutableListOf()
            batchError = MusicLibraryMutationError.OFFLINE
        }
        val holder = env.holder(remote)
        holder.openPicker((1..60).map { track("t$it") }, "Grande")
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(1, remote.batches!!.size)
        assertTrue(remote.requests.isEmpty())
        assertTrue(holder.state.value.isPickerVisible)
        assertEquals("You're offline. Playlist changes need a connection.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun offlineStopsAtTheFirstTrackAndKeepsThePickerOpen() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource(result = MusicLibraryMutationResult.Failure(MusicLibraryMutationError.OFFLINE))
        val holder = env.holder(remote)
        holder.openPicker(listOf(track("t1"), track("t2"), track("t3")), "Álbum")
        advanceUntilIdle()
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()

        assertEquals(listOf("t1"), remote.requests.map { it.second })
        assertTrue(holder.state.value.isPickerVisible)
        assertEquals(3, holder.state.value.selectedTracks.size)
        assertEquals("You're offline. Playlist changes need a connection.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun aNewPlaylistCanBeCreatedWithAWholeAlbum() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource()
        val holder = env.holder(remote)
        holder.openPicker(listOf(track("t1"), track("t2")), "Álbum")
        advanceUntilIdle()
        holder.createPlaylistAndAdd("  Nueva  ")
        advanceUntilIdle()

        assertEquals(listOf("Nueva"), remote.createRequests)
        assertEquals(listOf("created-playlist" to "t1", "created-playlist" to "t2"), remote.requests)
        assertFalse(holder.state.value.isPickerVisible)
        assertEquals("Created Nueva with 2 tracks.", holder.state.value.message)
        // The sidebar learns about it from here.
        val created = holder.state.value.createdPlaylist
        assertEquals("created-playlist", created?.id?.value)
        assertEquals("Nueva", created?.title)
        assertEquals(2, created?.trackCount)
        holder.close()
    }

    @Test
    fun onlyLocalTracksCannotBeAddedToAPlaylist() = runTest {
        val env = setup()
        val holder = env.holder(FakeMusicPlaylistRemoteDataSource())
        holder.openPicker(listOf(track("a", provider = "local")), "Carpeta")
        advanceUntilIdle()
        assertFalse(holder.state.value.isPickerVisible)
        assertEquals("These tracks can't be added to a playlist.", holder.state.value.message)
        holder.close()
    }

    @Test
    fun aSingleTrackAfterAnAlbumStartsAFreshSelection() = runTest {
        val env = setup()
        val remote = FakeMusicPlaylistRemoteDataSource()
        val holder = env.holder(remote)
        holder.openPicker(listOf(track("t1"), track("t2")), "Álbum")
        advanceUntilIdle()
        holder.dismissPicker()
        holder.openPicker(track("solo"))
        advanceUntilIdle()
        assertNull(holder.state.value.selectionTitle)
        assertEquals(listOf("solo"), holder.state.value.selectedTracks.map { it.id.value })
        holder.addToPlaylist(holder.state.value.playlists.single())
        advanceUntilIdle()
        assertEquals(listOf("editable" to "solo"), remote.requests)
        assertEquals("Added to editable.", holder.state.value.message)
        holder.close()
    }

    private class FakeMusicPlaylistRemoteDataSource(
        private val result: MusicLibraryMutationResult = MusicLibraryMutationResult.Success,
        private val createdPlaylistId: String = "created-playlist",
        /** Songs whose add fails, with the error. */
        private val failing: Map<String, MusicLibraryMutationError> = emptyMap(),
    ) : MusicPlaylistRemoteDataSource {
        val requests = mutableListOf<Pair<String, String>>()
        val createRequests = mutableListOf<String>()

        override suspend fun addSongToPlaylist(playlistId: String, songId: String): MusicLibraryMutationResult {
            requests += playlistId to songId
            return failing[songId]?.let { MusicLibraryMutationResult.Failure(it) } ?: result
        }

        /** When set, adds several at once: all or nothing, failing with this if any of them fails. */
        var batchError: MusicLibraryMutationError? = null
        var batches: MutableList<List<String>>? = null

        override suspend fun addSongsToPlaylist(playlistId: String, songIds: List<String>): MusicLibraryMutationResult {
            val log = batches ?: return MusicLibraryMutationResult.Failure(MusicLibraryMutationError.REJECTED)
            log += songIds
            batchError?.let { return MusicLibraryMutationResult.Failure(it) }
            if (songIds.any { it in failing }) return MusicLibraryMutationResult.Failure(MusicLibraryMutationError.REJECTED)
            return result
        }

        override suspend fun createPlaylist(title: String): MusicPlaylistCreationResult {
            createRequests += title
            return MusicPlaylistCreationResult.Success(createdPlaylistId)
        }
    }

    private class FakeMusicCatalogRepository : MusicCatalogRepository {
        val playlistPages = mutableMapOf<String?, CatalogResult<CatalogLibraryPage>>()

        override suspend fun home(continuationToken: String?) = failure<CatalogHomePage>()
        override suspend fun explore() = failure<CatalogHomePage>()
        override suspend fun charts(continuationToken: String?) = failure<CatalogHomePage>()
        override suspend fun browse(id: CatalogId, params: String?) = failure<CatalogHomePage>()
        override suspend fun search(query: String, filter: CatalogSearchFilter, continuationToken: String?) =
            failure<CatalogSearchPage>()
        override suspend fun playlist(id: CatalogId) = failure<CatalogPlaylistPage>()
        override suspend fun playlistContinuation(id: CatalogId, continuationToken: String) = failure<CatalogTrackPage>()
        override suspend fun album(id: CatalogId) = failure<CatalogAlbumPage>()
        override suspend fun artist(id: CatalogId) = failure<CatalogArtistPage>()

        override suspend fun library(
            collection: CatalogLibraryCollection,
            continuationToken: String?,
        ): CatalogResult<CatalogLibraryPage> = playlistPages[continuationToken] ?: failure()

        private fun <T> failure(): CatalogResult<T> = CatalogResult.Failure(CatalogError.Unknown)
    }

    private companion object {
        fun track(id: String, provider: String = YOUTUBE_MUSIC_PROVIDER) = CatalogEntry.Track(
            id = CatalogId(provider, id),
            title = id,
            artworkUrls = emptyList(),
            artists = emptyList(),
            album = null,
            durationMillis = null,
            isExplicit = false,
            isVideo = false,
            isPlayable = true,
        )

        fun playlist(id: String, editable: Boolean = true, provider: String = YOUTUBE_MUSIC_PROVIDER) =
            CatalogEntry.Playlist(
                id = CatalogId(provider, id),
                title = id,
                artworkUrls = emptyList(),
                description = null,
                trackCount = null,
                isEditable = editable,
            )
    }
}
