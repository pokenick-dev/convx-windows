package com.convx.music.desktop

import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogLibraryCollection
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.CatalogSearchFilter
import com.convx.music.catalog.presentation.CatalogSidebarStateHolder
import com.convx.music.catalog.presentation.CatalogStateHolder
import com.convx.music.desktop.ui.withContentFilters
import com.convx.music.lyrics.LyricsQuery
import com.convx.music.lyrics.data.desktopLyricsSources
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.presentation.LyricsStateHolder
import com.music.innertube.InnertubeAudioQuality
import com.music.innertube.InnertubeAudioStreamResolver
import com.music.innertube.InnertubeStreamPreferences
import com.music.innertube.YouTubeRepository
import com.music.innertube.catalog.InnertubeMusicCatalogRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeTrue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Bloques 2-4 against the real YouTube Music (only with -Pnetwork=true). The playlist test signs in with the
 * session saved by the app and works on a private playlist it creates and deletes again.
 */
class RealMenusSettingsTest {
    private val network = System.getProperty("convx.test.network") == "true"

    init {
        com.music.innertube.DesktopStreamChallenges.solver = DesktopSignatureSolver()
    }

    private fun guest() = YouTubeRepository()

    private fun signedIn(): YouTubeRepository? {
        val stored = runBlocking { DesktopSecureSessionStore().read() } ?: return null
        val session = kotlinx.serialization.json.Json.parseToJsonElement(stored) as kotlinx.serialization.json.JsonObject
        fun field(name: String) = (session[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
        return YouTubeRepository().apply {
            cookie = field("cookie")
            visitorData = field("visitorData")
            dataSyncId = field("dataSyncId")?.takeIf(String::isNotBlank)
        }.takeIf { !it.cookie.isNullOrBlank() }
    }

    private fun searchTracks(catalog: InnertubeMusicCatalogRepository, query: String): List<CatalogEntry.Track> {
        val page = runBlocking { catalog.search(query, CatalogSearchFilter.TRACKS, null) } as? CatalogResult.Success ?: fail("search failed")
        return page.value.sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>()
    }

    @Test
    fun lowAndHighQualityPickDifferentStreams() {
        assumeTrue(network)
        val resolver = InnertubeAudioStreamResolver(guest())
        val track = PlaybackRequestTrack("youtube_music", "saGYMhApaH8", "Tití Me Preguntó", listOf("Bad Bunny"))
        val previous = InnertubeStreamPreferences.quality
        try {
            InnertubeStreamPreferences.quality = InnertubeAudioQuality.LOW
            val low = runBlocking { resolver.resolve(track) }.getOrElse { fail("low: $it") }
            InnertubeStreamPreferences.quality = InnertubeAudioQuality.HIGH
            val high = runBlocking { resolver.resolve(track) }.getOrElse { fail("high: $it") }
            println("[real] quality LOW ${low.mimeType} ${low.bitrate} bps · HIGH ${high.mimeType} ${high.bitrate} bps")
            assertTrue(low.bitrate < high.bitrate, "low ${low.bitrate} < high ${high.bitrate}")
            assertTrue(low.bitrate <= 80_000, "low quality is a small stream (${low.bitrate})")
        } finally {
            InnertubeStreamPreferences.quality = previous
        }
    }

    @Test
    fun theLibraryStateOfALikedTrackReachesThePlayer() {
        assumeTrue(network)
        val repository = signedIn()
        assumeTrue("no saved session", repository != null)
        repository!!
        val catalog = InnertubeMusicCatalogRepository(repository)
        val liked = (runBlocking { catalog.library(com.convx.music.catalog.CatalogLibraryCollection.LIKED_TRACKS, null) }
            as? CatalogResult.Success ?: fail("liked songs failed")).value.entries.filterIsInstance<CatalogEntry.Track>()
        val track = liked.firstOrNull { it.isInLibrary == true } ?: fail("no liked track with library state")
        val id = track.id.value
        val fromQueue = runBlocking { repository.queue(listOf(id), null) }.getOrElse { fail("get_queue: $it") }
            .firstOrNull { it.id == id }
        val fromNext = runBlocking { repository.next(com.music.innertube.models.WatchEndpoint(videoId = id), null) }
            .getOrElse { fail("next: $it") }.items.firstOrNull { it.id == id }
        println("[real] liked ${track.title}: get_queue=${fromQueue?.likeState()} next=${fromNext?.likeState()}")
        assertEquals(true, fromQueue?.likeState() ?: fromNext?.likeState(), "some endpoint says it is liked")
    }

    @Test
    fun artistPagesKnowTheUserIsSubscribed() {
        assumeTrue(network)
        val repository = signedIn()
        assumeTrue("no saved session", repository != null)
        repository!!
        val catalog = InnertubeMusicCatalogRepository(repository)
        val artists = (runBlocking { catalog.library(com.convx.music.catalog.CatalogLibraryCollection.ARTISTS, null) }
            as? CatalogResult.Success ?: fail("library artists failed")).value.entries.filterIsInstance<CatalogEntry.Artist>()
        assumeTrue("no subscriptions", artists.isNotEmpty())
        assertTrue(artists.all { it.isSubscribed == true }, "the library marks its artists as subscribed")
        artists.forEach { artist ->
            val page = runBlocking { repository.artist(artist.id.value) }.getOrElse { fail("artist ${artist.title}: $it") }
            println("[real] ${artist.title}: subscribed=${page.isSubscribed}")
            assertEquals(true, page.isSubscribed, "${artist.title} is in Artistas, so the page must say subscribed")
        }
        // A guest never is.
        assertEquals(false, runBlocking { guest().artist(artists.first().id.value) }.getOrThrow().isSubscribed == true)
    }

    @Test
    fun albumHeartsMatchTheLikedSongs() {
        assumeTrue(network)
        val repository = signedIn()
        assumeTrue("no saved session", repository != null)
        repository!!
        val catalog = InnertubeMusicCatalogRepository(repository)
        val liked = mutableSetOf<String>()
        var token: String? = null
        var pages = 0
        do {
            val page = (runBlocking { catalog.library(com.convx.music.catalog.CatalogLibraryCollection.LIKED_TRACKS, token) }
                as? CatalogResult.Success ?: fail("liked songs failed")).value
            liked += page.entries.filterIsInstance<CatalogEntry.Track>().map { it.id.value }
            token = page.continuationToken
        } while (token != null && ++pages < 30)
        val track = liked.firstOrNull() ?: fail("no liked songs")
        // An album that holds a liked song, plus a popular album the user has probably not liked whole.
        val queued = runBlocking { repository.queue(listOf(track), null) }.getOrThrow().first()
        val searched = (runBlocking { catalog.search("Talento de Barrio Daddy Yankee", CatalogSearchFilter.ALBUMS, null) }
            as? CatalogResult.Success)?.value?.sections?.flatMap { it.entries }?.filterIsInstance<CatalogEntry.Album>()?.firstOrNull()
        val albumIds = listOfNotNull(queued.album?.id, searched?.id?.value).distinct()
        println("[real] ${liked.size} liked songs")
        albumIds.forEach { albumId ->
            val album = (runBlocking { catalog.album(com.convx.music.catalog.CatalogId(com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER, albumId)) }
                as? CatalogResult.Success)?.value ?: return@forEach
            val rows = album.tracks.map { "${it.title}: heart=${it.isInLibrary} liked=${it.id.value in liked}" }
            println("[real] album ${album.album.title}: " + rows.joinToString(" | "))
            album.tracks.forEach { row ->
                assertEquals(row.id.value in liked, row.isInLibrary == true, "${row.title} heart must match Me gusta")
            }
        }
    }

    @Test
    fun searchKeepsPodcastEpisodesOutOfSongs() {
        assumeTrue(network)
        val summary = runBlocking { guest().searchSummary("Bad Bunny") }.getOrElse { fail("search: $it") }
        summary.summaries.forEach { println("[real] search group «${it.title}»: ${it.items.size}") }
        val songs = summary.summaries.filter { it.title == "Songs" }.flatMap { it.items }
            .filterIsInstance<com.music.innertube.models.SongItem>()
        assertTrue(songs.none { it.isPodcastEpisode }, "episodes in Songs: ${songs.filter { it.isPodcastEpisode }.map { it.title }}")
        summary.summaries.filter { it.title == "Episodes" }.flatMap { it.items }.forEach { episode ->
            assertTrue((episode as com.music.innertube.models.SongItem).isPodcastEpisode)
        }
    }

    @Test
    fun hideExplicitAndVideosOnRealSearchResults() {
        assumeTrue(network)
        val catalog = InnertubeMusicCatalogRepository(guest())
        val page = runBlocking { catalog.search("Bad Bunny", CatalogSearchFilter.ALL, null) } as? CatalogResult.Success ?: fail("search failed")
        val state = com.convx.music.catalog.presentation.CatalogScreenState(sections = page.value.sections)
        val tracks = state.sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>()
        println("[real] search: ${tracks.size} tracks, ${tracks.count { it.isExplicit }} explicit, ${tracks.count { it.isVideo }} videos")
        assertTrue(tracks.any { it.isExplicit }, "Bad Bunny results carry explicit tracks")
        val filtered = state.withContentFilters(hideExplicit = true, hideVideos = true)
        val left = filtered.sections.flatMap { it.entries }
        assertTrue(left.filterIsInstance<CatalogEntry.Track>().none { it.isExplicit || it.isVideo })
        assertTrue(left.any { it !is CatalogEntry.Track }, "albums and artists stay")
    }

    @Test
    fun artistRadioFromTheArtistMenu() {
        assumeTrue(network)
        val repository = guest()
        val catalog = InnertubeMusicCatalogRepository(repository)
        val artistResults = runBlocking { catalog.search("Bad Bunny", CatalogSearchFilter.ARTISTS, null) } as CatalogResult.Success
        val artist = artistResults.value.sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Artist>().first()
        val player = onEdt { DesktopPlaybackController(FileResolver(emptyMap()), MemorySettings(), MemoryCheckpoints()) }
        val radio = onEdt { DesktopRadio(repository, player) }
        val notices = CopyOnWriteArrayList<String>()
        val actions = DesktopEntryActions(catalog, repository, player, radio, DesktopDownloads(java.nio.file.Files.createTempDirectory("convx-r"))) { notices += it }
        try {
            onEdt { actions.startArtistRadio(artist) }
            waitFor("radio notice", timeoutMs = 30_000) { notices.isNotEmpty() }
            assertEquals("Radio de ${artist.title}", notices.single())
            waitFor("radio filled", timeoutMs = 30_000) { player.queueSnapshot.value.entries.size >= 10 }
            val queue = player.queueSnapshot.value.entries
            println("[real] artist radio «${artist.title}»: ${queue.size} tracks, first: ${queue.take(5).joinToString { it.title + " – " + it.artists.joinToString() }}")
            assertEquals(queue.size, queue.map { it.id }.toSet().size, "no repeats")
            assertTrue(queue.count { entry -> entry.artists.any { it.contains("Bad Bunny", ignoreCase = true) } } >= 3, "mostly the artist")
        } finally {
            onEdt { actions.close(); radio.close(); player.release() }
        }
    }

    @Test
    fun syncedLyricsAreFoundForAWellKnownSong() {
        assumeTrue(network)
        val holder = LyricsStateHolder(desktopLyricsSources(guest()), Dispatchers.Swing)
        try {
            onEdt { holder.load(LyricsQuery("kJQP7kiw5Fk", "Despacito", "Luis Fonsi", 229_000L)) }
            waitFor("lyrics loaded", timeoutMs = 60_000) { !holder.state.value.isLoading }
            val document = holder.state.value.document ?: fail("no lyrics: ${holder.state.value.message}")
            println("[real] lyrics from ${document.sourceId}: ${document.lines.size} lines, synced=${document.isSynced}, words=${document.hasWordTimings}")
            assertTrue(document.isSynced && document.lines.size > 20)
            assertTrue(document.lines.any { it.text.contains("despacito", ignoreCase = true) })
        } finally {
            holder.close()
        }
    }

    @Test
    fun longPublicPlaylistsLoadEveryTrackOnce() {
        assumeTrue(network)
        for (query in listOf("Classic Rock's Greatest Hits", "Pop's Biggest Hits")) {
            // A brand-new guest each time: the case where YouTube repeats pages until the visitor id settles.
            val catalog = InnertubeMusicCatalogRepository(guest())
            val page = runBlocking { catalog.search(query, CatalogSearchFilter.PLAYLISTS, null) } as CatalogResult.Success
            val big = page.value.sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Playlist>().filter { it.title == query }
                .maxBy { (runBlocking { catalog.playlist(it.id) } as? CatalogResult.Success)?.value?.playlist?.trackCount ?: 0 }
            val holder = CatalogStateHolder(catalog, Dispatchers.Swing, Dispatchers.IO)
            try {
                onEdt { holder.openEntry(big) }
                waitFor("opened", timeoutMs = 30_000) { holder.state.value.currentEntry is CatalogEntry.Playlist && !holder.state.value.isLoading }
                repeat(8) {
                    if (holder.state.value.continuationToken == null) return@repeat
                    onEdt { holder.loadMore() }
                    waitFor("page ${it + 2}", timeoutMs = 60_000) { !holder.state.value.isLoadingMore }
                }
                val sections = holder.state.value.sections
                val trackSections = sections.filter { s -> s.entries.isNotEmpty() && s.entries.all { it is CatalogEntry.Track } }
                val rows = sections.first().entries.filterIsInstance<CatalogEntry.Track>()
                val expected = (holder.state.value.currentEntry as CatalogEntry.Playlist).trackCount ?: 0
                println("[real] playlist «${big.title}»: header $expected, ${rows.size} rows in ${trackSections.size} track section(s)")
                assertEquals(1, trackSections.size, "every loaded page continues the one list")
                assertEquals(rows.size, rows.map { it.playlistItemId ?: it.id.value }.toSet().size, "no row is listed twice")
                assertTrue(expected > 100 && rows.size >= expected - 2, "all ${expected} tracks arrive (got ${rows.size})")
                assertEquals(null, holder.state.value.continuationToken, "and the list ends")
            } finally {
                holder.close()
            }
        }
    }

    @Test
    fun queueingALongPlaylistFromItsMenuTakesEveryTrack() {
        assumeTrue(network)
        val repository = guest()
        val catalog = InnertubeMusicCatalogRepository(repository)
        val page = runBlocking { catalog.search("Pop's Biggest Hits", CatalogSearchFilter.PLAYLISTS, null) } as CatalogResult.Success
        val big = page.value.sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Playlist>().filter { it.title == "Pop's Biggest Hits" }
            .maxBy { (runBlocking { catalog.playlist(it.id) } as? CatalogResult.Success)?.value?.playlist?.trackCount ?: 0 }
        val player = onEdt { DesktopPlaybackController(FileResolver(emptyMap()), MemorySettings(), MemoryCheckpoints()) }
        val radio = onEdt { DesktopRadio(repository, player) }
        val notices = CopyOnWriteArrayList<String>()
        val actions = DesktopEntryActions(catalog, repository, player, radio, DesktopDownloads(java.nio.file.Files.createTempDirectory("convx-q"))) { notices += it }
        try {
            onEdt { actions.playCollection(big, shuffle = false) }
            waitFor("queued", timeoutMs = 90_000) { player.queueSnapshot.value.entries.size > 100 }
            Thread.sleep(2_000)
            val size = player.queueSnapshot.value.entries.size
            println("[real] «${big.title}» from its menu: $size tracks queued")
            assertTrue(size >= 120, "the whole playlist is queued ($size)")
        } finally {
            onEdt { actions.close(); radio.close(); player.release() }
        }
    }

    @Test
    fun aWholeAlbumReachesAPlaylistInOneRequest() {
        assumeTrue(network)
        val repository = signedIn()
        assumeTrue("needs the app's saved session", repository != null)
        repository!!
        val catalog = InnertubeMusicCatalogRepository(repository)
        val songs = searchTracks(catalog, "Daddy Yankee Talento de Barrio").filter { it.isPlayable }.distinctBy { it.id }.take(12)
        assertTrue(songs.size >= 5, "found ${songs.size}")
        val ids = songs.map { it.id.value }
        val playlistId = runBlocking { repository.createPlaylist("Convx prueba lote ${System.currentTimeMillis() % 100_000}") }
        fun remoteIds(): List<String> = runBlocking {
            (catalog.playlist(com.convx.music.catalog.CatalogId("youtube_music", playlistId)) as CatalogResult.Success).value.tracks.map { it.id.value }
        }
        try {
            val source = com.music.innertube.library.InnertubeMusicPlaylistDataSource(repository)
            val started = System.currentTimeMillis()
            val result = runBlocking { source.addSongsToPlaylist(playlistId, ids) }
            println("[real] batch of ${ids.size} took ${System.currentTimeMillis() - started} ms: $result")
            assertEquals(com.convx.music.library.MusicLibraryMutationResult.Success, result)
            assertEquals(ids, remoteIds(), "every track, in order")

            // A batch with a video that doesn't exist is refused whole (400) and adds nothing, which is
            // what lets the picker retry that batch one track at a time.
            val bad = runBlocking { source.addSongsToPlaylist(playlistId, listOf("zzzzzzzzzz1", ids.first())) }
            assertTrue(bad is com.convx.music.library.MusicLibraryMutationResult.Failure, "$bad")
            assertEquals(ids, remoteIds(), "nothing added by the refused batch")
        } finally {
            runBlocking { repository.deletePlaylist(playlistId) }
        }
    }

    @Test
    fun editingAnOwnPlaylistReachesYouTube() {
        assumeTrue(network)
        val repository = signedIn()
        assumeTrue("needs the app's saved session", repository != null)
        repository!!
        val catalog = InnertubeMusicCatalogRepository(repository)
        val songs = searchTracks(catalog, "Bad Bunny Un Verano Sin Ti").filter { it.isPlayable }.distinctBy { it.id }.take(5)
        assertEquals(5, songs.size)
        val name = "Convx prueba ${System.currentTimeMillis() % 100_000}"
        val playlistId = runBlocking { repository.createPlaylist(name) }
        println("[real] created private playlist $name ($playlistId)")
        val holder = CatalogStateHolder(catalog, Dispatchers.Swing, Dispatchers.IO)
        val sidebar = CatalogSidebarStateHolder(catalog)
        val notices = CopyOnWriteArrayList<String>()
        val editor = DesktopPlaylistEditor(repository, holder, sidebar, { true }) { notices += it }
        var deleted = false
        fun remoteIds(): List<String> = runBlocking {
            (catalog.playlist(com.convx.music.catalog.CatalogId("youtube_music", playlistId)) as CatalogResult.Success).value.tracks.map { it.id.value }
        }
        fun pageTracks() = holder.state.value.sections.first().entries.filterIsInstance<CatalogEntry.Track>()
        fun open() {
            onEdt { holder.openEntry(CatalogEntry.Playlist(com.convx.music.catalog.CatalogId("youtube_music", playlistId), name, emptyList(), null, null, true)) }
            waitFor("opened", timeoutMs = 30_000) { holder.state.value.currentEntry is CatalogEntry.Playlist && !holder.state.value.isLoading }
        }
        try {
            songs.forEach { runBlocking { repository.addToPlaylist(playlistId, it.id.value) }.getOrThrow() }
            waitFor("songs added", timeoutMs = 30_000) { remoteIds().size == 5 }
            open()
            val playlist = holder.state.value.currentEntry as CatalogEntry.Playlist
            assertTrue(playlist.isEditable, "YouTube marks it as ours")
            assertTrue(pageTracks().all { it.playlistItemId != null }, "rows carry their playlist item id")
            val order = pageTracks().map { it.id.value }

            // Move the first song down twice, then the last one up.
            onEdt { editor.moveNextTo(playlist, pageTracks()[0], pageTracks()[1]) }
            onEdt { editor.moveNextTo(playlist, pageTracks()[1], pageTracks()[2]) }
            onEdt { editor.moveNextTo(playlist, pageTracks()[4], pageTracks()[3]) }
            val expected = order.toMutableList().apply { add(2, removeAt(0)) }.apply { add(3, removeAt(4)) }
            assertEquals(expected, pageTracks().map { it.id.value })
            waitFor("moves reached YouTube", timeoutMs = 30_000) { remoteIds() == expected }

            val removed = pageTracks()[1]
            onEdt { editor.remove(playlist, removed) }
            waitFor("removal reached YouTube", timeoutMs = 30_000) { remoteIds() == expected - removed.id.value }
            waitFor("notice") { notices.any { it.endsWith("quitada de la playlist") } }

            onEdt { editor.rename(holder.state.value.currentEntry as CatalogEntry.Playlist, "$name (renombrada)") }
            waitFor("renamed", timeoutMs = 30_000) { notices.contains("Playlist renombrada") }
            // YouTube takes a few seconds to list the new name.
            waitFor("YouTube lists the new name", timeoutMs = 60_000) {
                runBlocking {
                    (catalog.playlist(com.convx.music.catalog.CatalogId("youtube_music", playlistId)) as CatalogResult.Success).value.playlist.title
                } == "$name (renombrada)"
            }
            assertEquals("$name (renombrada)", sidebar.playlists.value.firstOrNull { it.id.value.removePrefix("VL") == playlistId }?.title ?: "$name (renombrada)")
            assertTrue(notices.none { it.startsWith("No se pudo") }, notices.toString())

            onEdt { editor.delete(holder.state.value.currentEntry as CatalogEntry.Playlist) }
            waitFor("deleted", timeoutMs = 30_000) { notices.any { it.startsWith("Playlist «") && it.endsWith("eliminada") } }
            deleted = true
            println("[real] playlist edits: ${notices.joinToString(" | ")}")
            val library = runBlocking { catalog.library(CatalogLibraryCollection.PLAYLISTS, null) } as CatalogResult.Success
            assertTrue(library.value.entries.none { it.id.value.removePrefix("VL") == playlistId }, "gone from the library")
        } finally {
            if (!deleted) runBlocking { repository.deletePlaylist(playlistId) }
            onEdt { editor.close(); holder.close(); sidebar.close() }
        }
    }
}
