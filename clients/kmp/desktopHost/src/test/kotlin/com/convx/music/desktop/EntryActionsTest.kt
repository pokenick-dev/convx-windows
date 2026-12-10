package com.convx.music.desktop

import com.convx.music.catalog.CatalogAlbumPage
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogError
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogPlaylistPage
import com.convx.music.catalog.CatalogResult
import com.convx.music.catalog.CatalogTrackPage
import com.convx.music.catalog.MusicCatalogRepository
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.music.innertube.InnertubeRepository
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun catalogTrack(id: String, playable: Boolean = true) = CatalogEntry.Track(
    id = CatalogId(YOUTUBE_MUSIC_PROVIDER, id), title = "Canción $id", artworkUrls = emptyList(),
    artists = listOf(CatalogArtist(null, "Artista")), album = null, durationMillis = 1_000L,
    isExplicit = false, isVideo = false, isPlayable = playable,
)

/** Album "AL" with tracks al1..al5 (al3 greyed out), playlist "VLPL" of 3 pages, everything else missing. */
private class FakeCatalog : MusicCatalogRepository by (java.lang.reflect.Proxy.newProxyInstance(
    MusicCatalogRepository::class.java.classLoader, arrayOf(MusicCatalogRepository::class.java),
) { _, method, _ -> throw UnsupportedOperationException(method.name) } as MusicCatalogRepository) {
    val album = CatalogEntry.Album(CatalogId(YOUTUBE_MUSIC_PROVIDER, "AL"), "Álbum", listOf("https://img/al.jpg"), listOf(CatalogArtist(null, "Banda")), "2024", 5)
    val playlist = CatalogEntry.Playlist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "VLPL"), "Lista", emptyList(), null, 250, false)
    val broken = CatalogEntry.Album(CatalogId(YOUTUBE_MUSIC_PROVIDER, "BROKEN"), "Roto", emptyList(), emptyList(), null, null)

    override suspend fun album(id: CatalogId): CatalogResult<CatalogAlbumPage> =
        if (id == album.id) CatalogResult.Success(CatalogAlbumPage(album, (1..5).map { catalogTrack("al$it", playable = it != 3) }))
        else CatalogResult.Failure(CatalogError.Offline)

    override suspend fun playlist(id: CatalogId) =
        CatalogResult.Success(CatalogPlaylistPage(playlist, (1..100).map { catalogTrack("p$it") }, continuationToken = "page2"))

    override suspend fun playlistContinuation(id: CatalogId, continuationToken: String) = CatalogResult.Success(
        when (continuationToken) {
            "page2" -> CatalogTrackPage((101..200).map { catalogTrack("p$it") }, "page3")
            else -> CatalogTrackPage((201..250).map { catalogTrack("p$it") }, null)
        },
    )
}

class EntryActionsTest {
    private val dir: File = Files.createTempDirectory("convx-actions").toFile()
    private val notices = CopyOnWriteArrayList<String>()
    private val files = (listOf("a", "b", "c", "d", "e", "f") + (1..5).map { "al$it" } + (1..250).map { "p$it" })
        .associateWith { File(dir, "tone.wav") }
    private val player = onEdt { DesktopPlaybackController(FileResolver(files), MemorySettings(), MemoryCheckpoints()) }
    private val catalog = FakeCatalog()
    private val innertubeCalls = CopyOnWriteArrayList<String>()
    private var innertubeFails = false
    private val innertube = object : InnertubeRepository by unusedInnertube() {
        override suspend fun subscribeChannel(channelId: String, subscribe: Boolean) =
            (if (innertubeFails) httpFailed() else httpOk()).also { innertubeCalls += "subscribe:$channelId:$subscribe" }

        override suspend fun feedback(tokens: List<String>): Result<Boolean> {
            innertubeCalls += "feedback:${tokens.joinToString()}"
            return Result.success(!innertubeFails)
        }
    }
    private val downloads = DesktopDownloads(dir.toPath().resolve("downloads"))
    private val radio = onEdt { DesktopRadio(innertube, player) }
    private val actions = DesktopEntryActions(catalog, innertube, player, radio, downloads) { notices += it }

    init {
        writeWav(File(dir, "tone.wav"), 20_000L to true)
    }

    @AfterTest
    fun tearDown() {
        onEdt { actions.close(); radio.close(); player.release() }
        downloads.close()
        dir.deleteRecursively()
    }

    private fun ids() = player.queueSnapshot.value.entries.map { it.id }
    private fun current() = player.queueSnapshot.value.let { it.entries.getOrNull(it.currentIndex)?.id }
    private fun lastNotice() = notices.lastOrNull()

    private fun startWith(vararg queue: String, at: Int = 0) {
        onEdt { player.playQueue(queue.map { request(it) }, at) }
        waitFor("queue started") { current() == queue[at] }
    }

    @Test
    fun playNextOnAnEmptyQueueSimplyPlays() {
        onEdt { actions.playNext(listOf(request("a")), "«a»") }
        waitFor("a playing") { player.playbackSnapshot.value.isPlaying && current() == "a" }
        assertEquals(listOf("a"), ids())
    }

    @Test
    fun playNextGoesRightAfterTheCurrentTrack() {
        startWith("a", "b", "c", at = 1)
        onEdt { actions.playNext(listOf(request("d")), "«d»") }
        assertEquals(listOf("a", "b", "d", "c"), ids())
        assertEquals("«d» se reproducirá a continuación", lastNotice())
        // A second "next" goes before the first one, as in every music app.
        onEdt { actions.playNext(listOf(request("e")), "«e»") }
        assertEquals(listOf("a", "b", "e", "d", "c"), ids())
        assertEquals("b", current(), "the playing track does not change")
    }

    @Test
    fun playNextOfSeveralKeepsTheirOrder() {
        startWith("a", "b")
        onEdt { actions.playNext(listOf(request("c"), request("d"), request("e")), "«Álbum»") }
        assertEquals(listOf("a", "c", "d", "e", "b"), ids())
        assertEquals("«Álbum»: 3 canciones se reproducirán a continuación", lastNotice())
    }

    @Test
    fun enqueueAddsAtTheEndAndNeverDuplicates() {
        startWith("a", "b", "c")
        onEdt { actions.enqueue(listOf(request("d")), "«d»") }
        assertEquals(listOf("a", "b", "c", "d"), ids())
        assertEquals("«d» añadida a la cola", lastNotice())
        onEdt { actions.enqueue(listOf(request("c")), "«c»") }
        assertEquals(listOf("a", "b", "c", "d"), ids())
        assertEquals("«c» ya está en la cola", lastNotice())
        onEdt { actions.enqueue(listOf(request("a")), "«a»") }
        assertEquals("«a» ya está sonando", lastNotice())
        onEdt { actions.enqueue(listOf(request("c"), request("e"), request("f")), "«x»") }
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), ids())
        assertEquals("2 canciones añadidas a la cola (1 ya estaba en la cola)", lastNotice())
        onEdt { actions.enqueue(listOf(request("d"), request("e"), request("g")), "«y»") }
        assertEquals("1 canción añadida a la cola (2 ya estaban en la cola)", lastNotice())
    }

    @Test
    fun aTrackThatAlreadyPlayedIsMovedUpAgain() {
        startWith("a", "b", "c", at = 2)
        onEdt { actions.playNext(listOf(request("a")), "«a»") }
        assertEquals(listOf("b", "c", "a"), ids())
        assertEquals("c", current())
        onEdt { player.requestSkip(forward = true) }
        waitFor("a plays next") { current() == "a" }
    }

    @Test
    fun playNextOfTheTrackThatIsPlayingSaysSo() {
        startWith("a", "b")
        onEdt { actions.playNext(listOf(request("a")), "«a»") }
        assertEquals(listOf("a", "b"), ids())
        assertEquals("«a» ya está sonando", lastNotice())
    }

    @Test
    fun albumMenuPlaysOnlyItsPlayableTracks() {
        onEdt { actions.playCollection(catalog.album, shuffle = false) }
        waitFor("album queued") { ids().size == 4 }
        assertEquals(listOf("al1", "al2", "al4", "al5"), ids())
        assertEquals("al1", current())
        assertTrue(!player.playbackSnapshot.value.shuffleEnabled)
    }

    @Test
    fun albumShuffleTurnsShuffleOnAndQueuesEverything() {
        onEdt { actions.playCollection(catalog.album, shuffle = true) }
        waitFor("album queued") { ids().size == 4 }
        assertTrue(player.playbackSnapshot.value.shuffleEnabled)
        assertEquals(setOf("al1", "al2", "al4", "al5"), ids().toSet())
        assertEquals(0, player.queueSnapshot.value.currentIndex)
    }

    @Test
    fun albumNextAndQueueFromTheMenu() {
        startWith("a", "b")
        onEdt { actions.playCollectionNext(catalog.album) }
        waitFor("album placed") { ids().size == 6 }
        assertEquals(listOf("a", "al1", "al2", "al4", "al5", "b"), ids())
        assertEquals("«Álbum»: 4 canciones se reproducirán a continuación", lastNotice())
        onEdt { actions.enqueueCollection(catalog.playlist) }
        waitFor("playlist queued") { ids().size == 256 }
        assertEquals("p250", ids().last(), "every page of the playlist is queued")
        assertEquals("«Lista»: 250 canciones añadidas a la cola", lastNotice())
    }

    @Test
    fun aCollectionThatCannotLoadSaysSo() {
        startWith("a")
        onEdt { actions.enqueueCollection(catalog.broken) }
        waitFor("notice") { lastNotice() == "No se pudieron cargar las canciones" }
        assertEquals(listOf("a"), ids())
        onEdt { actions.downloadCollection(catalog.broken) }
        waitFor("notice again") { notices.count { it == "No se pudieron cargar las canciones" } == 2 }
    }

    @Test
    fun radioFromAnAlbumStartsWithItsFirstTrack() {
        val radioInnertube = object : InnertubeRepository by unusedInnertube() {
            override suspend fun next(endpoint: com.music.innertube.models.WatchEndpoint, continuation: String?) =
                Result.failure<com.music.innertube.pages.NextResult>(java.io.IOException("offline"))
        }
        val radioPlayer = player
        val ownRadio = onEdt { DesktopRadio(radioInnertube, radioPlayer) }
        val own = DesktopEntryActions(catalog, radioInnertube, radioPlayer, ownRadio, downloads) { notices += it }
        try {
            onEdt { own.radioFromCollection(catalog.album) }
            waitFor("radio started") { current() == "al1" }
            assertEquals("Radio de «Canción al1»", lastNotice())
        } finally {
            onEdt { own.close(); ownRadio.close() }
        }
    }

    @Test
    fun addingAPlaylistToAnotherHandsThePickerEveryPage() {
        val picked = CopyOnWriteArrayList<Pair<List<String>, String>>()
        onEdt { actions.addCollectionToPlaylist(catalog.playlist) { tracks, title -> picked += tracks.map { it.id.value } to title } }
        waitFor("picker opened") { picked.isNotEmpty() }
        assertEquals((1..250).map { "p$it" }, picked.single().first)
        assertEquals(catalog.playlist.title, picked.single().second)

        onEdt { actions.addCollectionToPlaylist(catalog.broken) { _, _ -> picked += emptyList<String>() to "x" } }
        waitFor("notice") { lastNotice() == "No se pudieron cargar las canciones" }
        assertEquals(1, picked.size, "a list that fails to load opens no picker")
    }

    @Test
    fun radioReportsTheLikeStateYouTubeGaveForItsTracks() {
        // The player heart of a radio track comes from this: "next" lists each song with its library tokens.
        // Both library tokens are always there; the like button is what tells "Me gusta".
        fun song(id: String, liked: Boolean?) = com.music.innertube.models.SongItem(
            id = id, title = "Canción $id", artists = listOf(com.music.innertube.models.Artist("A", "UCa")),
            thumbnail = "", libraryAddToken = "add", libraryRemoveToken = "remove", liked = liked,
        )
        val radioInnertube = object : InnertubeRepository by unusedInnertube() {
            override suspend fun next(endpoint: com.music.innertube.models.WatchEndpoint, continuation: String?) =
                Result.success(
                    com.music.innertube.pages.NextResult(
                        items = listOf(song("a", true), song("b", false), song("c", null), song("d", true)),
                        continuation = null,
                        endpoint = endpoint,
                    ),
                )
        }
        val reported = CopyOnWriteArrayList<com.music.innertube.models.SongItem>()
        val ownRadio = onEdt {
            DesktopRadio(radioInnertube, player, allow = { it.id != "d" }, onSongs = { reported += it })
        }
        try {
            onEdt { ownRadio.start(request("a")) }
            waitFor("radio queued") { ids() == listOf("a", "b", "c") }
            assertEquals(listOf("a", "b", "c"), reported.map { it.id }, "only the songs that pass the filter")
            assertEquals(listOf(true, false, null), reported.map { it.likeState() })
        } finally {
            onEdt { ownRadio.close() }
        }
    }

    @Test
    fun copyLinkPutsTheYouTubeMusicAddressOnTheClipboard() {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val saved = runCatching { clipboard.getData(DataFlavor.stringFlavor) as String }.getOrNull()
        fun copied() = clipboard.getData(DataFlavor.stringFlavor) as String
        try {
            onEdt { actions.copyLink(catalogTrack("vid123")) }
            assertEquals("https://music.youtube.com/watch?v=vid123", copied())
            onEdt { actions.copyLink(catalog.album) }
            assertEquals("https://music.youtube.com/browse/AL", copied())
            onEdt { actions.copyLink(catalog.playlist) }
            assertEquals("https://music.youtube.com/playlist?list=PL", copied())
            onEdt { actions.copyLink(CatalogEntry.Artist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UC9"), "X", emptyList(), null)) }
            assertEquals("https://music.youtube.com/channel/UC9", copied())
            onEdt { actions.copyTrackLink(request("q1")) }
            assertEquals("https://music.youtube.com/watch?v=q1", copied())
            assertEquals(5, notices.count { it == "Enlace copiado" })
            // Local files have no link.
            onEdt { actions.copyLink(catalogTrack("x").copy(id = CatalogId("local", "C:/a.mp3"))) }
            assertEquals("https://music.youtube.com/watch?v=q1", copied())
        } finally {
            if (saved != null) onEdt { clipboard.setContents(java.awt.datatransfer.StringSelection(saved), null) }
        }
    }

    @Test
    fun subscribeAndItsFailure() {
        val artist = CatalogEntry.Artist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UCx"), "Banda", emptyList(), null)
        onEdt { actions.subscribe(artist, true) }
        waitFor("subscribed") { lastNotice() == "Te suscribiste a Banda" }
        onEdt { actions.subscribe(artist, false) }
        waitFor("unsubscribed") { lastNotice() == "Cancelaste la suscripción a Banda" }
        assertEquals(listOf("subscribe:UCx:true", "subscribe:UCx:false"), innertubeCalls.toList())
        innertubeFails = true
        var undone = false
        onEdt { actions.subscribe(artist, true) { undone = true } }
        waitFor("failure") { lastNotice() == "No se pudo actualizar la suscripción" }
        assertTrue(undone, "the optimistic change is undone")
    }

    @Test
    fun removeFromHistoryAndItsFailure() {
        val listened = catalogTrack("h1").copy(historyRemoveToken = "TOKEN")
        var undone = false
        onEdt { actions.removeFromHistory(listened) { undone = true } }
        waitFor("removed") { lastNotice() == "«Canción h1» quitada del historial" }
        assertEquals(listOf("feedback:TOKEN"), innertubeCalls.toList())
        assertTrue(!undone)
        innertubeFails = true
        onEdt { actions.removeFromHistory(listened) { undone = true } }
        waitFor("failure") { lastNotice() == "No se pudo quitar del historial" }
        assertTrue(undone, "the row comes back")
        // Without a token there is nothing to call.
        onEdt { actions.removeFromHistory(catalogTrack("h2")) { } }
        Thread.sleep(200)
        assertEquals(2, innertubeCalls.size)
    }
}
