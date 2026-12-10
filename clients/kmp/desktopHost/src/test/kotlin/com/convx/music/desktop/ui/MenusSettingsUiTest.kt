package com.convx.music.desktop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.music.desktop.MemorySettings
import com.convx.music.playback.PlaybackAudioQuality
import com.convx.music.playback.presentation.PlaybackSettingsStateHolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val artistRef = CatalogArtist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UCart"), "Banda")

private fun song(id: String, explicit: Boolean = false, video: Boolean = false, item: String? = "set-$id") = CatalogEntry.Track(
    id = CatalogId(YOUTUBE_MUSIC_PROVIDER, id), title = "Canción $id", artworkUrls = emptyList(),
    artists = listOf(artistRef), album = CatalogAlbumReference(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPREalb"), "Disco"),
    durationMillis = 180_000L, isExplicit = explicit, isVideo = video, isPlayable = true, playlistItemId = item,
)

/** BrowserActions that log every call as "name:arg". */
private class Log {
    val calls = mutableListOf<String>()
    var saved = false
    var subscribed: Boolean? = null
    val actions = BrowserActions(
        openEntry = { calls += "open:${it.id.value}" },
        playTracks = { t, i, s -> calls += "play:${t.size}:$i:$s" },
        enqueue = { calls += "enqueue:${it.id.value}" },
        isSaved = { saved }, isPending = { false },
        setSaved = { t, v -> calls += "saved:${t.id.value}:$v" },
        addToPlaylist = { calls += "addToPlaylist:${it.id.value}" },
        addCollectionToPlaylist = { calls += "collectionToPlaylist:${it.id.value}" },
        loadMore = {}, goBack = { calls += "back" }, selectHomeFilter = {}, selectSearchFilter = {}, retry = {},
        playNext = { calls += "next:${it.id.value}" },
        startRadio = { calls += "radio:${it.id.value}" },
        copyLink = { calls += "link:${it.id.value}" },
        showDetails = { calls += "details:${it.id.value}" },
        playCollection = { e, s -> calls += "playCollection:${e.id.value}:$s" },
        playCollectionNext = { calls += "collectionNext:${it.id.value}" },
        enqueueCollection = { calls += "collectionQueue:${it.id.value}" },
        radioFromCollection = { calls += "collectionRadio:${it.id.value}" },
        artistRadio = { calls += "artistRadio:${it.id.value}" },
        subscribe = { a, s -> calls += "subscribe:${a.id.value}:$s" },
        isSubscribed = { subscribed },
        removeFromPlaylist = { p, t -> calls += "removeFromPlaylist:${p.id.value}:${t.id.value}" },
        removeFromHistory = { calls += "history:${it.id.value}" },
        movePlaylistTrack = { _, t, n -> calls += "move:${t.id.value}->${n.id.value}" },
        renamePlaylist = { calls += "rename:${it.id.value}" },
        deletePlaylist = { calls += "delete:${it.id.value}" },
    )
}

class MenuContentTest {
    @Test
    fun youTubeTrackMenuHasEveryActionInOrder() {
        val log = Log()
        val track = song("t1").copy(historyRemoveToken = "tok")
        val items = trackMenuItems(track, log.actions) { log.calls += "play-row" }
        assertEquals(
            listOf(
                "Reproducir", "Reproducir a continuación", "Añadir a la cola", "Iniciar radio", "Me gusta",
                "Añadir a una playlist…", "Ir al álbum", "Ir al artista", "Descargar", "Copiar enlace",
                "Quitar del historial", "Detalles",
            ),
            items.map { it.label },
        )
        items.filter { it.label != "Descargar" }.forEach { it.onClick() }
        assertEquals(
            listOf(
                "play-row", "next:t1", "enqueue:t1", "radio:t1", "saved:t1:true", "addToPlaylist:t1",
                "open:MPREalb", "open:UCart", "link:t1", "history:t1", "details:t1",
            ),
            log.calls,
        )
        log.saved = true
        val liked = trackMenuItems(track, log.actions) {}.first { it.label == "Quitar de Me gusta" }
        liked.onClick()
        assertEquals("saved:t1:false", log.calls.last())
    }

    @Test
    fun localAndGreyedOutTracksOnlyOfferWhatWorks() {
        val log = Log()
        val local = song("C:/Música/a.mp3").copy(id = CatalogId("local", "C:/Música/a.mp3"), album = null, artists = listOf(CatalogArtist(null, "X")))
        assertEquals(listOf("Reproducir", "Reproducir a continuación", "Añadir a la cola", "Detalles"), trackMenuItems(local, log.actions) {}.map { it.label })
        val grey = song("g").copy(isPlayable = false)
        val labels = trackMenuItems(grey, log.actions) {}.map { it.label }
        assertTrue(labels.none { it.startsWith("Reproducir") || it == "Añadir a la cola" || it == "Iniciar radio" }, labels.toString())
        assertTrue("Copiar enlace" in labels && "Detalles" in labels)
    }

    @Test
    fun albumAndPlaylistMenus() {
        val log = Log()
        val album = CatalogEntry.Album(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPREa"), "Disco", emptyList(), listOf(artistRef), "2022", 10)
        val items = entryMenuItems(album, log.actions) { log.calls += "opened" }
        assertEquals(
            listOf(
                "Abrir", "Reproducir", "Aleatorio", "Reproducir a continuación", "Añadir a la cola", "Añadir a una playlist…",
                "Iniciar radio", "Descargar", "Copiar enlace",
            ),
            items.map { it.label },
        )
        items.filter { it.label != "Descargar" }.forEach { it.onClick() }
        assertEquals(
            listOf(
                "opened", "playCollection:MPREa:false", "playCollection:MPREa:true", "collectionNext:MPREa", "collectionQueue:MPREa",
                "collectionToPlaylist:MPREa", "collectionRadio:MPREa", "link:MPREa",
            ),
            log.calls,
        )
        val playlist = CatalogEntry.Playlist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "VLPLx"), "Lista", emptyList(), null, 3, false)
        assertEquals(items.map { it.label }, entryMenuItems(playlist, log.actions) {}.map { it.label })
    }

    @Test
    fun localFoldersCannotBeAddedToAPlaylist() {
        val log = Log()
        val folder = CatalogEntry.Playlist(CatalogId("local", "C:/Música"), "Música", emptyList(), null, 3, false)
        val labels = entryMenuItems(folder, log.actions) {}.map { it.label }
        assertTrue("Añadir a una playlist…" !in labels && "Descargar" !in labels, labels.toString())
    }

    @Test
    fun searchGroupTitlesAreShownInSpanish() {
        mapOf(
            "Top result" to "Mejor resultado", "Other" to "Otros resultados", "Songs" to "Canciones", "Videos" to "Vídeos",
            "Episodes" to "Episodios", "Albums" to "Álbumes", "Artists" to "Artistas", "Playlists" to "Playlists",
        ).forEach { (english, spanish) -> assertEquals(spanish, localizeSectionTitle(english)) }
        assertEquals("También te puede gustar", localizeSectionTitle("You Might Also Like"))
        assertEquals("A los fans también les gusta", localizeSectionTitle("Fans might also like"))
        assertEquals("Sencillos", localizeSectionTitle("Singles"))
        // YouTube's own titles (already in the content language) pass through.
        assertEquals("Canciones más escuchadas", localizeSectionTitle("Canciones más escuchadas"))
    }

    @Test
    fun pickerAndLibraryMessagesAreShownInSpanish() {
        assertEquals("Añadida a «Fiesta»", localizeMessage("Added to Fiesta."))
        assertEquals("Se añadieron 12 canciones a «Fiesta»", localizeMessage("Added 12 tracks to Fiesta."))
        assertEquals("Se añadieron 11 de 12 canciones a «Fiesta»", localizeMessage("Added 11 of 12 tracks to Fiesta."))
        assertEquals("Playlist «Nueva» creada con la canción", localizeMessage("Created and added to Nueva."))
        assertEquals("Playlist «Nueva» creada con 12 canciones", localizeMessage("Created Nueva with 12 tracks."))
        assertEquals("Playlist «Nueva» creada con 3 de 12 canciones", localizeMessage("Created Nueva with 3 of 12 tracks."))
        assertEquals(
            "Se creó la playlist, pero no se pudo añadir la canción. No tienes conexión. Los cambios en playlists la necesitan.",
            localizeMessage("Playlist created, but couldn't add the track. You're offline. Playlist changes need a connection."),
        )
        // A playlist whose name has dots or "with" keeps it whole.
        assertEquals("Se añadieron 2 canciones a «Mix vol. 2»", localizeMessage("Added 2 tracks to Mix vol. 2."))
        assertEquals("Playlist «Yo with you» creada con 2 canciones", localizeMessage("Created Yo with you with 2 tracks."))
        listOf(
            "This track can't be changed in your music library.", "Sign in again to update your music library.",
            "You're offline. Library changes need a connection.", "The music service couldn't update this track.",
            "Couldn't update your music library. Try again.", "This track can't be added to a playlist.",
            "These tracks can't be added to a playlist.", "This playlist can't be changed.", "Enter a playlist name first.",
            "You're offline. Playlist changes need a connection.", "The music service couldn't update this playlist.",
            "Couldn't load more playlists. Try again.", "No editable playlists found.",
        ).forEach { english -> assertTrue(localizeMessage(english) != english, "sin traducir: $english") }
    }

    @Test
    fun artistMenuShowsTheSubscriptionThatAppliesAndRadio() {
        val log = Log()
        val artist = CatalogEntry.Artist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "UCx"), "Banda", emptyList(), null)
        fun labels() = entryMenuItems(artist, log.actions) {}.map { it.label }
        log.subscribed = null
        assertEquals(listOf("Abrir", "Suscribirse", "Cancelar suscripción", "Iniciar radio", "Copiar enlace"), labels())
        log.subscribed = false
        assertEquals(listOf("Abrir", "Suscribirse", "Iniciar radio", "Copiar enlace"), labels())
        log.subscribed = true
        assertEquals(listOf("Abrir", "Cancelar suscripción", "Iniciar radio", "Copiar enlace"), labels())
        entryMenuItems(artist, log.actions) {}.forEach { if (it.label != "Abrir") it.onClick() }
        assertEquals(listOf("subscribe:UCx:false", "artistRadio:UCx", "link:UCx"), log.calls)
    }

    @Test
    fun contentFiltersHideExplicitTracksAndVideosEverywhere() {
        val state = CatalogScreenState(
            sections = listOf(
                CatalogSection("a", "Mix", listOf(song("ok"), song("e", explicit = true), song("v", video = true))),
                CatalogSection("b", "Solo explícitas", listOf(song("e2", explicit = true))),
                CatalogSection("c", "Álbumes", listOf(CatalogEntry.Album(CatalogId(YOUTUBE_MUSIC_PROVIDER, "MPREz"), "Z", emptyList(), emptyList(), null, null))),
            ),
        )
        fun ids(s: CatalogScreenState) = s.sections.map { section -> section.id to section.entries.map { it.id.value } }
        assertEquals(ids(state), ids(state.withContentFilters(false, false)))
        assertEquals(listOf("a" to listOf("ok", "v"), "c" to listOf("MPREz")), ids(state.withContentFilters(true, false)))
        assertEquals(listOf("a" to listOf("ok", "e"), "b" to listOf("e2"), "c" to listOf("MPREz")), ids(state.withContentFilters(false, true)))
        assertEquals(listOf("a" to listOf("ok"), "c" to listOf("MPREz")), ids(state.withContentFilters(true, true)))
    }
}

@OptIn(ExperimentalTestApi::class)
class PlaylistPageUiTest {
    private val own = CatalogEntry.Playlist(CatalogId(YOUTUBE_MUSIC_PROVIDER, "VLPLmine"), "Mi lista", emptyList(), null, 5, isEditable = true, author = CatalogArtist(null, "Yo"))

    private fun page(tracks: List<CatalogEntry.Track>, playlist: CatalogEntry.Playlist = own) = CatalogScreenState(
        sections = listOf(CatalogSection("playlist-${playlist.id.value}", playlist.title, tracks)),
        pageTitle = playlist.title, canGoBack = true, currentEntry = playlist,
    )

    @Test
    fun ownPlaylistHeaderOffersRenameAndDelete() = runComposeUiTest {
        val log = Log()
        setContent { ConvxDesktopTheme { CatalogPage(page(listOf(song("a"), song("b"))), PageMode.LIBRARY, "", log.actions, null, 0.dp) } }
        onNodeWithTag("icon:ellipsis").performClick()
        waitForIdle()
        onNodeWithText("Renombrar…").assertExists()
        onNodeWithText("Eliminar playlist…").performClick()
        waitForIdle()
        assertEquals("delete:VLPLmine", log.calls.last())
        onNodeWithTag("icon:ellipsis").performClick()
        waitForIdle()
        onNodeWithText("Renombrar…").performClick()
        assertEquals("rename:VLPLmine", log.calls.last())
    }

    @Test
    fun someoneElsesPlaylistCannotBeEdited() = runComposeUiTest {
        val log = Log()
        val theirs = own.copy(id = CatalogId(YOUTUBE_MUSIC_PROVIDER, "VLPLtheirs"), isEditable = false)
        setContent { ConvxDesktopTheme { CatalogPage(page(listOf(song("a"), song("b")), theirs), PageMode.LIBRARY, "", log.actions, null, 0.dp) } }
        onNodeWithTag("icon:ellipsis").performClick()
        waitForIdle()
        onAllNodesWithText("Renombrar…").assertCountEquals(0)
        onAllNodesWithText("Eliminar playlist…").assertCountEquals(0)
        onAllNodesWithTag("icon:chevron.up").assertCountEquals(0)
    }

    @Test
    fun arrowsMoveTheRowNextToItOnScreenEvenWithHiddenTracks() = runComposeUiTest {
        val log = Log()
        // b is explicit and hidden: on screen a, c, d.
        val raw = page(listOf(song("a"), song("b", explicit = true), song("c"), song("d")))
        setContent { ConvxDesktopTheme { CatalogPage(raw.withContentFilters(true, false), PageMode.LIBRARY, "", log.actions, null, 0.dp) } }
        onAllNodesWithText("Canción b").assertCountEquals(0)
        onNodeWithText("Canción c").performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag("icon:chevron.up").performClick()
        assertEquals("move:c->a", log.calls.last(), "c goes above a, the row above it on screen")
        onNodeWithText("Canción c").performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag("icon:chevron.down").performClick()
        assertEquals("move:c->d", log.calls.last())
        // First row: no way up; last row: no way down.
        onNodeWithText("Canción a").performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag("icon:chevron.up").assertIsNotEnabled()
        onNodeWithText("Canción d").performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag("icon:chevron.down").assertIsNotEnabled()
    }

    @Test
    fun rightClickOnAnOwnPlaylistRowOffersRemove() = runComposeUiTest {
        val log = Log()
        setContent { ConvxDesktopTheme { CatalogPage(page(listOf(song("a"), song("b"))), PageMode.LIBRARY, "", log.actions, null, 0.dp) } }
        onNodeWithText("Canción b").performMouseInput { moveTo(center); press(androidx.compose.ui.test.MouseButton.Secondary); release(androidx.compose.ui.test.MouseButton.Secondary) }
        waitForIdle()
        onNodeWithText("Quitar de esta playlist").performClick()
        assertEquals("removeFromPlaylist:VLPLmine:b", log.calls.last())
    }

    @Test
    fun headerPlayAndShuffleUseEveryLoadedTrack() = runComposeUiTest {
        val log = Log()
        val tracks = (1..150).map { song("p$it") }
        setContent { ConvxDesktopTheme { CatalogPage(page(tracks), PageMode.LIBRARY, "", log.actions, null, 0.dp) } }
        onNodeWithText("Reproducir").performClick()
        assertEquals("play:150:0:false", log.calls.last())
        onNodeWithText("Aleatorio").performClick()
        assertTrue(log.calls.last().startsWith("play:150:") && log.calls.last().endsWith(":true"), log.calls.last())
    }
}

@OptIn(ExperimentalTestApi::class)
class EmptyLibraryUiTest {
    @Test
    fun aLibraryListWithNoItemsShowsTheEmptyMessage() = runComposeUiTest {
        // YouTube returns "Álbumes" with its section but no albums when none are saved.
        val empty = CatalogScreenState(sections = listOf(CatalogSection("library-albums", "Álbumes", emptyList())), pageTitle = "Álbumes")
        setContent {
            ConvxDesktopTheme {
                CatalogPage(empty, PageMode.LIBRARY, "Álbumes", Log().actions, null, 0.dp) {
                    CxText("Aún no hay nada aquí.")
                }
            }
        }
        onNodeWithText("Aún no hay nada aquí.").assertExists()
    }

    @Test
    fun aListWithItemsDoesNotShowIt() = runComposeUiTest {
        val full = CatalogScreenState(sections = listOf(CatalogSection("library-songs", "Canciones", listOf(song("a")))), pageTitle = "Canciones")
        setContent {
            ConvxDesktopTheme {
                CatalogPage(full, PageMode.LIBRARY, "Canciones", Log().actions, null, 0.dp) {
                    CxText("Aún no hay nada aquí.")
                }
            }
        }
        onNodeWithText("Canción a").assertExists()
        onAllNodesWithText("Aún no hay nada aquí.").assertCountEquals(0)
    }
}

@OptIn(ExperimentalTestApi::class)
class SettingsAndDialogsUiTest {
    @Test
    fun settingsSwitchesAndQualityAreSaved() = runComposeUiTest {
        val repository = MemorySettings()
        val holder = PlaybackSettingsStateHolder(repository)
        setContent {
            ConvxDesktopTheme {
                val settings = holder.state.collectAsState().value
                DesktopSettingsPage(
                    accountName = "Yo", accountStatus = "", accountActionLabel = "Cerrar sesión", accountActionEnabled = true, onAccountAction = {},
                    volume = settings.volume, onVolumeChange = holder::setVolume,
                    normalizeVolume = settings.normalizeVolume, onNormalizeVolumeChange = holder::setNormalizeVolume,
                    playbackSettings = settings, settingsHolder = holder, onOpenEqualizer = {}, sleepTimerActive = false, onSleepTimer = {},
                    dataDirectory = java.io.File("."), logFile = null, version = "test",
                )
            }
        }
        fun flip(name: String) {
            onNodeWithTag("switch:$name").performClick()
            waitForIdle()
        }
        flip("Saltar silencios")
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.skipSilence }
        flip("Ocultar contenido explícito")
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.hideExplicit }
        flip("Ocultar vídeos musicales")
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.hideVideoSongs }
        flip("Normalizar volumen")
        waitUntil(timeoutMillis = 5_000) { !repository.flow.value.normalizeVolume }
        flip("Saltar silencios")
        waitUntil(timeoutMillis = 5_000) { !repository.flow.value.skipSilence }

        onNodeWithText("Automática").performClick()
        waitForIdle()
        onNodeWithText("Baja (ahorra datos)").performClick()
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.audioQuality == PlaybackAudioQuality.LOW }
        onNodeWithText("Baja (ahorra datos)").performClick()
        waitForIdle()
        onNodeWithText("Alta").performClick()
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.audioQuality == PlaybackAudioQuality.HIGH }
        onNodeWithText("Alta").assertExists()
    }

    @Test
    fun crossfadeAndAutoMixAreSetFromSettings() = runComposeUiTest {
        val repository = MemorySettings()
        val holder = PlaybackSettingsStateHolder(repository)
        setContent {
            ConvxDesktopTheme {
                val settings = holder.state.collectAsState().value
                DesktopSettingsPage(
                    accountName = "Yo", accountStatus = "", accountActionLabel = "Cerrar sesión", accountActionEnabled = true, onAccountAction = {},
                    volume = settings.volume, onVolumeChange = holder::setVolume,
                    normalizeVolume = settings.normalizeVolume, onNormalizeVolumeChange = holder::setNormalizeVolume,
                    playbackSettings = settings, settingsHolder = holder, onOpenEqualizer = {}, sleepTimerActive = false, onSleepTimer = {},
                    dataDirectory = java.io.File("."), logFile = null, version = "test",
                )
            }
        }
        // Duration and AutoMix only show while the crossfade is on.
        onAllNodesWithText("AutoMix").assertCountEquals(0)
        onNodeWithTag("switch:Fundido entre canciones").performClick()
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.crossfadeEnabled }
        waitForIdle()
        onNodeWithText("Duración del fundido").assertExists()
        onNodeWithText("5 s").assertExists()
        onNodeWithTag("switch:AutoMix").performClick()
        waitUntil(timeoutMillis = 5_000) { repository.flow.value.autoMixEnabled }
        assertEquals(com.convx.music.playback.PlaybackTransitionMode.AUTO_MIX, repository.flow.value.transitionMode)
        // Turning the crossfade off turns AutoMix off with it.
        onNodeWithTag("switch:Fundido entre canciones").performClick()
        waitUntil(timeoutMillis = 5_000) { !repository.flow.value.crossfadeEnabled }
        assertEquals(false, repository.flow.value.autoMixEnabled)
        waitForIdle()
        onAllNodesWithText("AutoMix").assertCountEquals(0)
    }

    @Test
    fun renameDialogTrimsNothingButRefusesBlankNames() = runComposeUiTest {
        var confirmed: String? = null
        var dismissed = false
        setContent { ConvxDesktopTheme { TextInputDialog("Renombrar playlist", "Mi lista", "Guardar", { confirmed = it }, { dismissed = true }) } }
        val field = onNode(androidx.compose.ui.test.hasSetTextAction())
        field.assertTextEquals("Mi lista")
        field.performTextClearance()
        onNodeWithText("Guardar").assertIsNotEnabled()
        field.performTextInput("Viaje 2026")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Viaje 2026", confirmed)
        onNodeWithText("Cancelar").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun confirmDialogButtons() = runComposeUiTest {
        val calls = mutableListOf<String>()
        setContent { ConvxDesktopTheme { ConfirmDialog("¿Eliminar «Mi lista»?", "No se puede deshacer.", "Eliminar", { calls += "yes" }, { calls += "no" }) } }
        onNodeWithText("Cancelar").performClick()
        onNodeWithText("Eliminar").performClick()
        assertEquals(listOf("no", "yes"), calls)
    }

    @Test
    fun trackDetailsShowWhatTheTrackIs() = runComposeUiTest {
        var copied = false
        setContent { ConvxDesktopTheme { TrackDetailsDialog(song("dQw4", explicit = true, video = true), { copied = true }, {}) } }
        onNodeWithText("Disco").assertExists()
        onNodeWithText("3:00").assertExists()
        onNodeWithText("Sí").assertExists()
        onNodeWithText("Vídeo musical").assertExists()
        onNodeWithText("dQw4").assertExists()
        onNodeWithText("Copiar enlace").performClick()
        assertTrue(copied)
    }
}
