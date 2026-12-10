package com.convx.music.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.DarkDefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogLibraryCollection
import com.convx.music.catalog.presentation.CatalogLibraryActionStateHolder
import com.convx.music.catalog.presentation.CatalogPlaylistActionState
import com.convx.music.catalog.presentation.CatalogPlaylistActionStateHolder
import com.convx.music.catalog.presentation.CatalogSearchStateHolder
import com.convx.music.catalog.presentation.CatalogSidebarStateHolder
import com.convx.music.catalog.CatalogId
import com.convx.music.desktop.likeState
import com.convx.music.desktop.toCatalogTrack
import com.convx.music.catalog.presentation.CatalogStateHolder
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackQueueSnapshot
import com.convx.music.playback.presentation.PlaybackFullPlayer
import com.convx.music.playback.presentation.PlaybackSettingsStateHolder
import com.convx.music.playback.presentation.PlaybackSharedElements
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

@Composable
fun DesktopAppShell(
    playbackController: PlaybackController,
    downloads: com.convx.music.desktop.DesktopDownloads,
    networkMusic: com.convx.music.desktop.DesktopNetworkMusic? = null,
    integrations: com.convx.music.desktop.DesktopIntegrations? = null,
    background: com.convx.music.desktop.DesktopBackground? = null,
    playStats: com.convx.music.desktop.DesktopPlayStats? = null,
    listenTogether: com.convx.music.desktop.DesktopListenTogether? = null,
    updater: com.convx.music.desktop.DesktopUpdater? = null,
    /** Closes Convx (used to install an update). */
    onQuit: () -> Unit = {},
    isSignedIn: Boolean,
    accountName: String?,
    accountStatus: String,
    accountActionLabel: String,
    accountActionEnabled: Boolean,
    onAccountAction: () -> Unit,
    onSignInRequested: () -> Unit,
    statusMessages: List<String>,
    sleepTimerActive: Boolean,
    onSleepTimer: () -> Unit,
    modulesContent: @Composable (Modifier) -> Unit,
) {
    val catalog: CatalogStateHolder = koinInject()
    val searchHolder: CatalogSearchStateHolder = koinInject()
    val sidebarHolder: CatalogSidebarStateHolder = koinInject()
    val libraryActions: CatalogLibraryActionStateHolder = koinInject()
    val playlistActions: CatalogPlaylistActionStateHolder = koinInject()
    val playbackSettings: PlaybackSettingsStateHolder = koinInject()
    val innertubeRepository: com.music.innertube.InnertubeRepository = koinInject()
    val catalogRepository: com.convx.music.catalog.MusicCatalogRepository = koinInject()
    DisposableEffect(catalog, searchHolder, sidebarHolder, libraryActions, playlistActions) {
        onDispose {
            catalog.close()
            searchHolder.close()
            sidebarHolder.close()
            libraryActions.close()
            playlistActions.close()
        }
    }

    val networkScope = rememberCoroutineScope()
    val networkLibrary = remember(networkMusic) {
        networkMusic?.let { com.convx.storage.presentation.NetworkLibraryStateHolder(it.repository, networkScope) }
    }
    DisposableEffect(networkLibrary) { onDispose { networkLibrary?.close() } }

    val state by catalog.state.collectAsState()
    val searchState by searchHolder.state.collectAsState()
    val accountPlaylists by sidebarHolder.playlists.collectAsState()
    val libraryActionState by libraryActions.state.collectAsState()
    val playlistActionState by playlistActions.state.collectAsState()
    // A playlist made from the picker shows in the sidebar at once; YouTube's list follows a moment later.
    LaunchedEffect(playlistActionState.createdPlaylist?.id) {
        val created = playlistActionState.createdPlaylist ?: return@LaunchedEffect
        sidebarHolder.editPlaylists { list ->
            if (list.any { it.id == created.id }) list
            else list.indexOfFirst { it.isEditable }.let { at ->
                if (at < 0) list + created else list.toMutableList().apply { add(at, created) }
            }
        }
        delay(4_000)
        sidebarHolder.refresh(isSignedIn)
    }
    val settings by playbackSettings.state.collectAsState()
    val playback by playbackController.playbackSnapshot.collectAsState()
    val queue: PlaybackQueueSnapshot by playbackController.queueSnapshot.collectAsState()

    var destination by remember { mutableStateOf(Destination.HOME) }
    var navToken by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var queueOpen by remember { mutableStateOf(false) }
    var playerExpanded by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { searchHolder.setOnline(true) }
    // Dev aid: CONVX_DEV_QUERY=<text> opens the search page with that query; CONVX_DEV_PAGE=<Destination> opens a page.
    // These are read in the installed app too; they do nothing unless the variables are set.
    LaunchedEffect(Unit) {
        System.getenv("CONVX_DEV_PAGE")?.let { name -> Destination.entries.firstOrNull { it.name == name } }?.let {
            destination = it
            navToken++
        }
        val devQuery = System.getenv("CONVX_DEV_QUERY")?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        delay(1_500)
        query = devQuery
        destination = Destination.SEARCH
        navToken++
        // CONVX_DEV_OPEN=1 then opens the first album/playlist of the results.
        if (System.getenv("CONVX_DEV_OPEN") != "1") return@LaunchedEffect
        val first = catalog.state.first { it.pageTitle == "Search" && it.searchQuery == devQuery && !it.isLoading && it.sections.isNotEmpty() }
            .sections.flatMap { it.entries }.firstOrNull { it is CatalogEntry.Album || it is CatalogEntry.Playlist }
        first?.let(catalog::openEntry)
    }
    // CONVX_DEV_PAUSE=1 pauses as soon as playback starts, to inspect the player chrome silently.
    LaunchedEffect(playback.isPlaying) {
        if (playback.isPlaying && System.getenv("CONVX_DEV_PAUSE") == "1") playbackController.pause()
    }
    LaunchedEffect(isSignedIn) { sidebarHolder.refresh(isSignedIn) }
    LaunchedEffect(destination, navToken, isSignedIn) {
        when (destination) {
            Destination.HOME -> catalog.loadHome(includeRecentActivity = isSignedIn)
            Destination.EXPLORE -> catalog.loadExplore()
            Destination.CHARTS -> catalog.loadCharts()
            Destination.RADIO -> catalog.loadRadio()
            Destination.SEARCH -> if (catalog.state.value.searchQuery != query || catalog.state.value.pageTitle != "Search") {
                catalog.search(query, immediately = true)
            }
            Destination.MODULES, Destination.SETTINGS, Destination.LOCAL, Destination.NETWORK, Destination.DOWNLOADS, Destination.STATS, Destination.TOGETHER -> Unit
            else -> {
                val collection = destination.libraryCollection() ?: return@LaunchedEffect
                if (isSignedIn) catalog.loadLibrary(collection) else catalog.clear(destination.title)
            }
        }
    }
    LaunchedEffect(playback.track == null) { if (playback.track == null) playerExpanded = false }

    fun select(target: Destination) {
        if (target != Destination.SEARCH && destination == Destination.SEARCH) searchHolder.dismissSuggestions()
        destination = target
        navToken++
    }

    // Full catalog data of queued tracks, so the player menu can open their album/artist.
    val knownTracks = remember { androidx.compose.runtime.mutableStateMapOf<String, CatalogEntry.Track>() }
    // Library state of tracks as the catalog (or the radio) reported it when they were queued, so the
    // player can show the right heart for the current track (playback requests do not carry it).
    val knownLibraryState = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean?>() }
    val localLibrary = remember { com.convx.music.desktop.LocalLibrary() }
    DisposableEffect(localLibrary) { onDispose { localLibrary.close() } }
    val radio = remember(playbackController) {
        com.convx.music.desktop.DesktopRadio(
            innertubeRepository, playbackController,
            allow = { song ->
                val current = playbackSettings.state.value
                !(current.hideExplicit && song.explicit) && !(current.hideVideoSongs && song.isVideoSong)
            },
            onSongs = { songs ->
                songs.forEach { song ->
                    song.likeState()?.let { knownLibraryState[song.id] = it }
                    if (song.id !in knownTracks) knownTracks[song.id] = song.toCatalogTrack(song.likeState())
                }
            },
        )
    }
    DisposableEffect(radio) { onDispose { radio.close() } }
    // Short confirmations from menu actions ("Enlace copiado", "Añadido a la cola").
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(3_000)
            notice = null
        }
    }
    var detailsTrack by remember { mutableStateOf<CatalogEntry.Track?>(null) }
    val subscriptionOverrides = remember { androidx.compose.runtime.mutableStateMapOf<CatalogId, Boolean>() }
    val entryActions = remember(radio) {
        com.convx.music.desktop.DesktopEntryActions(catalogRepository, innertubeRepository, playbackController, radio, downloads) { notice = it }
    }
    DisposableEffect(entryActions) { onDispose { entryActions.close() } }
    val currentIsSignedInForEditor by androidx.compose.runtime.rememberUpdatedState(isSignedIn)
    val playlistEditor = remember(catalog) {
        com.convx.music.desktop.DesktopPlaylistEditor(
            innertubeRepository,
            catalog,
            sidebarHolder,
            isSignedIn = { currentIsSignedInForEditor },
            notify = { notice = it },
        )
    }
    DisposableEffect(playlistEditor) { onDispose { playlistEditor.close() } }
    var renamingPlaylist by remember { mutableStateOf<CatalogEntry.Playlist?>(null) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showUpdate by remember { mutableStateOf(false) }
    val updateState = updater?.state?.collectAsState()?.value ?: com.convx.music.desktop.UpdateState.Idle
    var deletingPlaylist by remember { mutableStateOf<CatalogEntry.Playlist?>(null) }
    // One "Me gusta" source for every heart (rows, player bar, full player); see LikeHeart.kt.
    val currentIsSignedIn by androidx.compose.runtime.rememberUpdatedState(isSignedIn)
    val currentSignInRequest by androidx.compose.runtime.rememberUpdatedState(onSignInRequested)
    val likes = remember(libraryActions) {
        Likes(libraryActions, { currentIsSignedIn }, { currentSignInRequest() }, knownLibraryState)
    }
    val currentTrackId = playback.track?.let { CatalogId(it.providerId, it.id) }
    // Right-click menu of a queued track; known catalog data adds album/artist/playlist items.
    val queueEntryMenu: (Int, com.convx.music.playback.PlaybackQueueEntry) -> List<androidx.compose.foundation.ContextMenuItem> = { index, entry ->
        val request = com.convx.music.playback.PlaybackRequestTrack(
            providerId = entry.providerId, id = entry.id, title = entry.title, artists = entry.artists,
            durationMs = entry.durationMs, artworkUrl = entry.artworkUrl,
        )
        buildList {
            add(androidx.compose.foundation.ContextMenuItem("Reproducir") { playbackController.playQueueItem(index) })
            if (index != playbackController.queueSnapshot.value.currentIndex) {
                add(androidx.compose.foundation.ContextMenuItem("Quitar de la cola") { playbackController.removeQueueItem(index) })
            }
            add(androidx.compose.foundation.ContextMenuItem("Iniciar radio") { entryActions.startRadio(request) })
            knownTracks[entry.id]?.let { track ->
                add(androidx.compose.foundation.ContextMenuItem("Añadir a una playlist…") {
                    if (isSignedIn) playlistActions.openPicker(track) else onSignInRequested()
                })
                track.album?.id?.let { albumId ->
                    add(androidx.compose.foundation.ContextMenuItem("Ir al álbum") {
                        playerExpanded = false
                        catalog.openEntry(CatalogEntry.Album(albumId, track.album!!.title, track.album!!.artworkUrls, track.artists, null, null))
                    })
                }
                track.artists.firstOrNull { it.id != null }?.let { artist ->
                    add(androidx.compose.foundation.ContextMenuItem("Ir al artista") {
                        playerExpanded = false
                        catalog.openEntry(CatalogEntry.Artist(artist.id!!, artist.name, emptyList(), null))
                    })
                }
            }
            knownTracks[entry.id]?.takeIf { entry.providerId == com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER && !downloads.isDownloaded(entry.id) }?.let { track ->
                add(androidx.compose.foundation.ContextMenuItem("Descargar") { entryActions.download(listOf(track), "«${track.title}»") })
            }
            add(androidx.compose.foundation.ContextMenuItem("Copiar enlace") { entryActions.copyTrackLink(request) })
        }
    }
    // Content language/country chosen in Settings (or Windows'); a change reloads the current page.
    LaunchedEffect(settings.contentLanguage, settings.contentCountry) {
        val wanted = com.convx.music.desktop.desktopContentLocale(settings.contentLanguage, settings.contentCountry)
        if (innertubeRepository.locale != wanted) {
            innertubeRepository.locale = wanted
            navToken++
        }
    }
    // Album/artist ids of the playing track when the queue does not know them (radio, restored queue).
    LaunchedEffect(playback.track?.id) {
        val playing = playback.track ?: return@LaunchedEffect
        if (playing.providerId != com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER) return@LaunchedEffect
        val known = knownTracks[playing.id]
        if (known != null && known.album?.id != null && known.artists.all { it.id != null }) return@LaunchedEffect
        // music/get_queue returns exactly the asked track with artist and album ids (the "next" endpoint
        // only lists the tracks that follow it).
        val item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            innertubeRepository.queue(videoIds = listOf(playing.id))
        }.getOrNull()?.firstOrNull { it.id == playing.id } ?: return@LaunchedEffect
        val inLibrary = knownLibraryState[playing.id] ?: known?.isInLibrary ?: item.likeState()
        if (knownLibraryState[playing.id] == null && inLibrary != null) knownLibraryState[playing.id] = inLibrary
        knownTracks[playing.id] = item.toCatalogTrack(inLibrary)
    }
    // "Me gusta" state of a playing track nobody reported it for (queue restored at start-up, a track queued
    // from a list that does not carry it). get_queue omits it; "next" lists the track with its library tokens.
    LaunchedEffect(playback.track?.id, isSignedIn) {
        val playing = playback.track ?: return@LaunchedEffect
        if (!isSignedIn || playing.providerId != com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER) return@LaunchedEffect
        if (knownLibraryState[playing.id] != null) return@LaunchedEffect
        val reported = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            innertubeRepository.next(com.music.innertube.models.WatchEndpoint(videoId = playing.id), null)
        }.getOrNull()?.items?.firstOrNull { it.id == playing.id }?.likeState() ?: return@LaunchedEffect
        if (knownLibraryState[playing.id] == null) knownLibraryState[playing.id] = reported
    }
    val currentTrackEntry: CatalogEntry.Track? = playback.track?.let { snapshot ->
        knownTracks[snapshot.id] ?: CatalogEntry.Track(
            id = CatalogId(snapshot.providerId, snapshot.id),
            title = snapshot.title,
            artworkUrls = listOfNotNull(snapshot.artworkUrl),
            artists = snapshot.artists.map { com.convx.music.catalog.CatalogArtist(null, it) },
            album = null,
            durationMillis = playback.durationMs,
            isExplicit = false,
            isVideo = false,
            isPlayable = true,
        )
    }
    val actions = remember(catalog, playbackController, libraryActions, playlistActions, isSignedIn) {
        BrowserActions(
            openEntry = catalog::openEntry,
            playTracks = { tracks, index, shuffle ->
                val playable = tracks.filter { it.isPlayable }
                val start = tracks.getOrNull(index)?.let { playable.indexOf(it) }?.takeIf { it >= 0 } ?: 0
                val clicked = tracks.getOrNull(index)?.takeIf { it.isPlayable }
                // A track picked from search, Home or a shelf starts its radio (as YouTube Music and the
                // Android app do); inside an album, playlist or the library the list itself is played.
                val inCollection = catalog.state.value.canGoBack || destination.libraryCollection() != null ||
                    destination == Destination.LOCAL || destination == Destination.NETWORK || destination == Destination.DOWNLOADS || destination == Destination.STATS || destination == Destination.TOGETHER
                tracks.forEach { knownTracks[it.id.value] = it }
                if (clicked != null && !shuffle && !inCollection) {
                    knownLibraryState[clicked.id.value] = clicked.isInLibrary
                    radio.start(clicked.toRequest())
                } else if (playable.isNotEmpty()) {
                    radio.stop()
                    playable.forEach { knownLibraryState[it.id.value] = it.isInLibrary }
                    if (shuffle) playbackController.setShuffleEnabled(true)
                    playbackController.playQueue(playable.map { it.toRequest() }, start)
                }
            },
            enqueue = {
                knownLibraryState[it.id.value] = it.isInLibrary
                knownTracks[it.id.value] = it
                entryActions.enqueue(listOf(it.toRequest()), "«${it.title}»")
            },
            playNext = {
                knownLibraryState[it.id.value] = it.isInLibrary
                knownTracks[it.id.value] = it
                entryActions.playNext(listOf(it.toRequest()), "«${it.title}»")
            },
            startRadio = {
                knownLibraryState[it.id.value] = it.isInLibrary
                knownTracks[it.id.value] = it
                entryActions.startRadio(it.toRequest())
            },
            copyLink = entryActions::copyLink,
            showDetails = { detailsTrack = it },
            playCollection = entryActions::playCollection,
            playCollectionNext = entryActions::playCollectionNext,
            enqueueCollection = entryActions::enqueueCollection,
            radioFromCollection = entryActions::radioFromCollection,
            artistRadio = entryActions::startArtistRadio,
            subscribe = { artist, subscribe ->
                if (!isSignedIn) onSignInRequested()
                else {
                    val previous = subscriptionOverrides[artist.id] ?: artist.isSubscribed
                    subscriptionOverrides[artist.id] = subscribe // optimistic
                    entryActions.subscribe(artist, subscribe) {
                        if (previous == null) subscriptionOverrides.remove(artist.id) else subscriptionOverrides[artist.id] = previous
                    }
                }
            },
            isSubscribed = { artist -> subscriptionOverrides[artist.id] ?: artist.isSubscribed },
            removeFromPlaylist = playlistEditor::remove,
            removeFromHistory = { track ->
                catalog.removeEntryFromPage(track.id) // optimistic
                entryActions.removeFromHistory(track) { navToken++ } // reload the page if YouTube refused
            },
            movePlaylistTrack = playlistEditor::moveNextTo,
            renamePlaylist = { renamingPlaylist = it },
            deletePlaylist = { deletingPlaylist = it },
            // Same source as the hearts, so a menu never offers "Me gusta" for a track whose heart is full.
            isSaved = { track -> libraryActions.isSaved(track.id, likes.fallback(track.id, track.isInLibrary)) },
            isPending = libraryActions::isPending,
            setSaved = { track, saved ->
                if (isSignedIn) libraryActions.setSaved(track.id, likes.fallback(track.id, track.isInLibrary), saved)
                else onSignInRequested()
            },
            addToPlaylist = { track -> if (isSignedIn) playlistActions.openPicker(track) else onSignInRequested() },
            addCollectionToPlaylist = { entry ->
                if (isSignedIn) entryActions.addCollectionToPlaylist(entry, playlistActions::openPicker) else onSignInRequested()
            },
            loadMore = catalog::loadMore,
            goBack = catalog::goBack,
            selectHomeFilter = catalog::selectHomeFilter,
            selectSearchFilter = { filter -> catalog.search(catalog.state.value.searchQuery, filter, immediately = true) },
            retry = { navToken++ },
            download = { entryActions.download(listOf(it), "«${it.title}»") },
            downloadCollection = entryActions::downloadCollection,
            removeDownload = { track ->
                downloads.remove(track.id.value)
                notice = "«${track.title}» ya no está descargada"
            },
            cancelDownload = { downloads.cancel(it.id.value) },
            downloadStatus = { track ->
                val current = downloads.state.value
                when {
                    track.id.value in current.downloadedIds -> TrackDownload.DONE
                    current.active[track.id.value].let { it == com.convx.music.desktop.DownloadStatus.Queued || it is com.convx.music.desktop.DownloadStatus.Downloading } -> TrackDownload.RUNNING
                    else -> TrackDownload.NONE
                }
            },
        )
    }
    // Dev aid: with CONVX_DEV_QUERY, CONVX_DEV_PLAY=1 plays the first song of the results (a check that needs no clicks).
    LaunchedEffect(Unit) {
        val devQuery = System.getenv("CONVX_DEV_QUERY")?.takeIf { System.getenv("CONVX_DEV_PLAY") == "1" && it.isNotBlank() } ?: return@LaunchedEffect
        val tracks = catalog.state.first { it.pageTitle == "Search" && it.searchQuery == devQuery && !it.isLoading && it.sections.isNotEmpty() }
            .sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>().filter { it.isPlayable }
        if (tracks.isNotEmpty()) actions.playTracks(tracks, 0, false)
    }
    // Smoke test (scripts/smoke.ps1): open pages, add a music folder and play, through the same actions as clicks.
    com.convx.music.desktop.SmokeCommand("page") { name ->
        destination = Destination.valueOf(name)
        navToken++
    }
    com.convx.music.desktop.SmokeCommand("local-folder") { path -> localLibrary.addFolder(java.io.File(path)) }
    com.convx.music.desktop.SmokeCommand("play-local") {
        val tracks = localLibrary.state.value.tracks
        check(tracks.isNotEmpty()) { "no local tracks" }
        actions.playTracks(tracks.map { it.toCatalogTrack() }, 0, false)
    }
    com.convx.music.desktop.SmokeCommand("play") { text ->
        query = text
        destination = Destination.SEARCH
        navToken++
        networkScope.launch {
            val tracks = catalog.state.first { it.pageTitle == "Search" && it.searchQuery == text && !it.isLoading && it.sections.isNotEmpty() }
                .sections.flatMap { it.entries }.filterIsInstance<CatalogEntry.Track>().filter { it.isPlayable }
            if (tracks.isNotEmpty()) actions.playTracks(tracks, 0, false)
        }
    }
    com.convx.music.desktop.SmokeReport("page") { destination.name }
    com.convx.music.desktop.SmokeReport("local") {
        val state = localLibrary.state.value
        mapOf(
            "folders" to state.folders.size,
            "tracks" to state.tracks.size,
            "withCover" to state.tracks.count { it.coverPath != null },
            "scanning" to state.isScanning,
        )
    }

    // Menu of the playing track, shared by the full player's "⋯" and a right click on the player bar.
    val currentTrackMenu: () -> List<androidx.compose.foundation.ContextMenuItem> = {
        currentTrackEntry?.let { track ->
            trackMenuItems(track, actions) {}
                .filterNot { it.label in setOf("Reproducir", "Reproducir a continuación", "Añadir a la cola") }
                .map { item ->
                    if (item.label == "Ir al álbum" || item.label == "Ir al artista") {
                        androidx.compose.foundation.ContextMenuItem(item.label) { playerExpanded = false; item.onClick() }
                    } else item
                } + androidx.compose.foundation.ContextMenuItem("Reintentar audio") {
                    (playbackController as? com.convx.music.desktop.DesktopPlaybackController)?.retryCurrent()
                }
        }.orEmpty()
    }

    val downloadsState by downloads.state.collectAsState()
    CompositionLocalProvider(
        LocalContextMenuRepresentation provides DarkDefaultContextMenuRepresentation,
        LocalLikes provides likes,
        LocalDownloads provides downloadsState,
    ) {
        Box(
            Modifier.fillMaxSize().background(Cx.Background).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.isCtrlPressed && (event.key == Key.F || event.key == Key.K || event.key == Key.L) -> {
                        runCatching { searchFocus.requestFocus() }; true
                    }
                    // Esc closes the topmost dialog before anything behind it.
                    event.key == Key.Escape && deletingPlaylist != null -> { deletingPlaylist = null; true }
                    event.key == Key.Escape && renamingPlaylist != null -> { renamingPlaylist = null; true }
                    event.key == Key.Escape && playlistActionState.isPickerVisible -> { playlistActions.dismissPicker(); true }
                    event.key == Key.Escape && detailsTrack != null -> { detailsTrack = null; true }
                    event.key == Key.Escape && showEqualizer -> { showEqualizer = false; true }
                    event.key == Key.Escape && playerExpanded -> { playerExpanded = false; true }
                    event.key == Key.Escape && queueOpen -> { queueOpen = false; true }
                    event.key == Key.Escape && state.canGoBack && !destination.isLocalPage -> { catalog.goBack(); true }
                    else -> false
                }
            },
        ) {
            Row(Modifier.fillMaxSize().padding(10.dp)) {
                DesktopSidebar(
                    headerExtra = { UpdatePill(updateState) { showUpdate = true } },
                    selected = destination,
                    selectedPlaylistId = (state.currentEntry as? CatalogEntry.Playlist)?.id?.value
                        ?.takeIf { id -> accountPlaylists.any { it.id.value == id } },
                    onSelect = ::select,
                    query = query,
                    onQueryChange = { value ->
                        query = value
                        if (destination != Destination.SEARCH) select(Destination.SEARCH)
                        searchHolder.editQuery(value)
                        catalog.search(value)
                    },
                    onQuerySubmit = {
                        if (destination != Destination.SEARCH) select(Destination.SEARCH)
                        val submitted = searchHolder.submit(query)
                        catalog.search(submitted, immediately = true)
                    },
                    searchFocus = searchFocus,
                    playlists = accountPlaylists,
                    onOpenPlaylist = { playlist ->
                        if (destination.isLocalPage) destination = Destination.PLAYLISTS
                        catalog.openEntry(playlist)
                    },
                    accountName = accountName,
                    accountStatus = accountStatus,
                    accountActionLabel = accountActionLabel,
                    accountActionEnabled = accountActionEnabled,
                    onAccountAction = onAccountAction,
                )
                Spacer(Modifier.width(10.dp))

                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val bottomInset = if (playback.track != null) PlayerBarHeight + 28.dp else 0.dp
                    if (destination == Destination.MODULES) {
                        modulesContent(Modifier.fillMaxSize().padding(bottom = bottomInset))
                    } else if (destination == Destination.LOCAL) {
                        LocalMusicPage(
                            library = localLibrary,
                            actions = actions,
                            playingTrackId = playback.track?.id,
                            bottomInset = bottomInset,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (destination == Destination.NETWORK && networkLibrary != null) {
                        NetworkMusicPage(
                            holder = networkLibrary,
                            actions = actions,
                            playingTrackId = playback.track?.id,
                            bottomInset = bottomInset,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (destination == Destination.TOGETHER && listenTogether != null) {
                        ListenTogetherPage(listenTogether, bottomInset = bottomInset, modifier = Modifier.fillMaxSize())
                    } else if (destination == Destination.STATS && playStats != null) {
                        StatsPage(
                            stats = playStats,
                            actions = actions,
                            onArtist = { name ->
                                query = name
                                select(Destination.SEARCH)
                                catalog.search(searchHolder.submit(name), immediately = true)
                            },
                            playingTrackId = playback.track?.id,
                            bottomInset = bottomInset,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (destination == Destination.DOWNLOADS) {
                        DownloadsPage(
                            downloads = downloads,
                            actions = actions,
                            playingTrackId = playback.track?.id,
                            bottomInset = bottomInset,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (destination == Destination.SETTINGS) {
                        DesktopSettingsPage(
                            accountName = accountName,
                            accountStatus = accountStatus,
                            accountActionLabel = accountActionLabel,
                            accountActionEnabled = accountActionEnabled,
                            onAccountAction = onAccountAction,
                            volume = settings.volume,
                            onVolumeChange = playbackSettings::setVolume,
                            normalizeVolume = settings.normalizeVolume,
                            onNormalizeVolumeChange = playbackSettings::setNormalizeVolume,
                            playbackSettings = settings,
                            settingsHolder = playbackSettings,
                            onOpenEqualizer = { showEqualizer = true },
                            sleepTimerActive = sleepTimerActive,
                            onSleepTimer = onSleepTimer,
                            dataDirectory = com.convx.music.desktop.DesktopPaths.dataDirectory.toFile(),
                            logFile = com.convx.music.desktop.appLogFile().toFile(),
                            version = System.getProperty("jpackage.app-version") ?: "desarrollo",
                            integrations = integrations,
                            background = background,
                            updater = updater,
                            onShowUpdate = { showUpdate = true },
                            modifier = Modifier.padding(bottom = bottomInset),
                        )
                    } else {
                        val showLanding = destination == Destination.SEARCH && !state.canGoBack && query.isBlank()
                        val rawPage = if (showLanding) state.copy(sections = searchState.landing, isLoading = false, message = null) else state
                        // Content settings: hide explicit tracks and/or music videos everywhere they are listed.
                        val pageState = rawPage.withContentFilters(settings.hideExplicit, settings.hideVideoSongs)
                        CatalogPage(
                            state = pageState,
                            mode = when (destination) {
                                Destination.HOME -> PageMode.HOME
                                Destination.SEARCH -> if (showLanding) PageMode.BROWSE else PageMode.SEARCH
                                Destination.EXPLORE, Destination.CHARTS, Destination.RADIO -> PageMode.BROWSE
                                else -> PageMode.LIBRARY
                            },
                            title = if (destination == Destination.SEARCH && query.isNotBlank()) "Resultados" else destination.title,
                            actions = actions,
                            playingTrackId = playback.track?.id,
                            bottomInset = bottomInset,
                            headerExtra = if (showLanding && searchState.recentQueries.isNotEmpty()) {
                                {
                                    RecentSearches(
                                        searchState.recentQueries,
                                        onSelect = { recent ->
                                            query = recent
                                            searchHolder.submit(recent)
                                            catalog.search(recent, immediately = true)
                                        },
                                        onClear = searchHolder::clearHistory,
                                    )
                                }
                            } else null,
                            emptyContent = when {
                                destination.requiresAccount && !isSignedIn -> {
                                    {
                                        MessageState(
                                            "Inicia sesión con tu cuenta de YouTube Music para ver tu biblioteca.",
                                            onSignInRequested,
                                            actionLabel = "Iniciar sesión",
                                            icon = "person.crop.circle",
                                        )
                                    }
                                }
                                destination == Destination.SEARCH && query.isNotBlank() -> {
                                    { MessageState("Sin resultados para “$query”.", null, icon = "magnifyingglass") }
                                }
                                destination.requiresAccount -> {
                                    { MessageState("Aún no hay nada aquí.", null, icon = destination.icon) }
                                }
                                else -> null
                            },
                        )
                    }

                    StatusToast(
                        messages = statusMessages + listOfNotNull(
                            notice,
                            libraryActionState.message,
                            playlistActionState.message.takeIf { !playlistActionState.isPickerVisible },
                        ),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 12.dp),
                    )

                    androidx.compose.animation.AnimatedVisibility(
                        visible = playback.track != null,
                        enter = slideInVertically { it } + fadeIn(),
                        exit = slideOutVertically { it } + fadeOut(),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        DesktopPlayerBar(
                            playback = playback,
                            controller = playbackController,
                            volume = settings.volume,
                            onVolumeChange = playbackSettings::setVolume,
                            queueOpen = queueOpen,
                            onToggleQueue = { queueOpen = !queueOpen },
                            sleepTimerActive = sleepTimerActive,
                            onSleepTimer = onSleepTimer,
                            onExpand = { playerExpanded = true },
                            modifier = Modifier.widthIn(max = 1100.dp).fillMaxWidth(),
                            showLike = playback.track?.providerId == com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER,
                            artistNames = currentTrackEntry?.let { artistLinks(it.artists, catalog::openEntry) },
                            trackMenu = currentTrackMenu,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = queueOpen,
                    enter = slideInHorizontally { it } + fadeIn(),
                    exit = slideOutHorizontally { it } + fadeOut(),
                ) {
                    QueuePanel(
                        queue = queue,
                        controller = playbackController,
                        onClose = { queueOpen = false },
                        modifier = Modifier.padding(start = 10.dp).width(340.dp).fillMaxHeight(),
                        entryMenu = queueEntryMenu,
                        artistLinksFor = { entry -> knownTracks[entry.id]?.let { artistLinks(it.artists, catalog::openEntry) } },
                    )
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = playerExpanded && playback.track != null,
                enter = slideInVertically(tween(320)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(280)) { it } + fadeOut(tween(200)),
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    PlaybackFullPlayer(
                        playback = playback,
                        controller = playbackController,
                        sharedElements = PlaybackSharedElements(),
                        darkTheme = true,
                        sleepTimerActive = sleepTimerActive,
                        headerTitle = "Reproduciendo",
                        onCollapse = { playerExpanded = false },
                        onOpenQueue = { playerExpanded = false; queueOpen = true },
                        onOpenSleepTimer = onSleepTimer,
                        fontFamily = LocalCxFont.current,
                        lyricsContent = com.convx.music.desktop.rememberDesktopLyricsContent(playback, playbackController),
                        isLiked = currentTrackId?.let { id ->
                            libraryActionState.savedOverrides[id] ?: likes.fallback(id) ?: false
                        },
                        onToggleLike = { currentTrackId?.let(likes::toggle) },
                        headerMenu = { if (playback.track != null) MoreMenuButton(items = currentTrackMenu) },
                        equalizerAvailable = true,
                        equalizerEnabled = settings.equalizerEnabled,
                        onOpenEqualizer = { showEqualizer = true },
                        onArtistClick = currentTrackEntry?.takeIf { entry -> entry.artists.any { it.id != null } }?.let { entry ->
                            { index: Int ->
                                entry.artists.getOrNull(index)?.id?.let { id ->
                                    playerExpanded = false
                                    catalog.openEntry(CatalogEntry.Artist(id, entry.artists[index].name, emptyList(), null))
                                }
                            }
                        },
                        queueContent = { queueModifier, closeQueue ->
                            QueuePanel(
                                queue = queue, controller = playbackController, onClose = closeQueue, modifier = queueModifier,
                                entryMenu = queueEntryMenu,
                                artistLinksFor = { entry ->
                                    knownTracks[entry.id]?.let { track ->
                                        artistLinks(track.artists) { target -> playerExpanded = false; catalog.openEntry(target) }
                                    }
                                },
                            )
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (showEqualizer) {
                EqualizerDialog(settings, playbackSettings, onDismiss = { showEqualizer = false })
            }
            if (showUpdate && updater != null) {
                UpdateDialog(
                    state = updateState,
                    currentVersion = updater.currentVersion,
                    canInstall = updater.canInstall,
                    onDownload = updater::download,
                    onCancelDownload = updater::cancelDownload,
                    onInstall = { updater.install(onQuit) },
                    onOpenPage = { url -> runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) } },
                    onDismiss = { showUpdate = false },
                )
                // Nothing left to offer (e.g. a check found the app up to date): close the dialog.
                LaunchedEffect(updateState) { if (updateState.offered() == null) showUpdate = false }
            }

            renamingPlaylist?.let { playlist ->
                TextInputDialog(
                    title = "Renombrar playlist",
                    initial = playlist.title,
                    confirmLabel = "Guardar",
                    onConfirm = { name -> playlistEditor.rename(playlist, name); renamingPlaylist = null },
                    onDismiss = { renamingPlaylist = null },
                )
            }
            deletingPlaylist?.let { playlist ->
                ConfirmDialog(
                    title = "¿Eliminar «${playlist.title}»?",
                    message = "La playlist se borrará de tu cuenta de YouTube Music. No se puede deshacer.",
                    confirmLabel = "Eliminar",
                    onConfirm = { playlistEditor.delete(playlist); deletingPlaylist = null },
                    onDismiss = { deletingPlaylist = null },
                )
            }

            detailsTrack?.let { track ->
                TrackDetailsDialog(track, onCopyLink = { entryActions.copyLink(track) }, onDismiss = { detailsTrack = null })
            }

            if (playlistActionState.isPickerVisible) {
                PlaylistPicker(
                    state = playlistActionState,
                    onDismiss = playlistActions::dismissPicker,
                    onSelect = playlistActions::addToPlaylist,
                    onCreate = playlistActions::createPlaylistAndAdd,
                    onLoadMore = playlistActions::loadMorePlaylists,
                    onRetry = playlistActions::retryPlaylists,
                )
            }
        }
    }
}

private fun Destination.libraryCollection(): CatalogLibraryCollection? = when (this) {
    Destination.RECENT -> CatalogLibraryCollection.RECENT_ACTIVITY
    Destination.SONGS -> CatalogLibraryCollection.LIKED_TRACKS
    Destination.ALBUMS -> CatalogLibraryCollection.LIKED_ALBUMS
    Destination.ARTISTS -> CatalogLibraryCollection.ARTISTS
    Destination.PLAYLISTS -> CatalogLibraryCollection.PLAYLISTS
    Destination.HISTORY -> CatalogLibraryCollection.HISTORY
    else -> null
}

@Composable
private fun RecentSearches(recent: List<String>, onSelect: (String) -> Unit, onClear: () -> Unit) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CxText("Búsquedas recientes", size = 15.sp, weight = FontWeight.SemiBold, color = Cx.SecondaryLabel, modifier = Modifier.weight(1f))
            CxText("Borrar", size = 13.sp, weight = FontWeight.SemiBold, color = Cx.Accent, modifier = Modifier.cxClickable(onClick = onClear).padding(horizontal = 8.dp, vertical = 4.dp))
        }
        CxCarousel(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp), showArrows = false) {
            items(recent.take(15)) { item ->
                val shape = RoundedCornerShape(50)
                Row(
                    Modifier.clip(shape).background(Cx.CardSecondary, shape)
                        .cxClickable(shape = shape, hoverColor = Color.White.copy(alpha = 0.08f)) { onSelect(item) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SfIcon("clock", 12.dp, Cx.SecondaryLabel)
                    Spacer(Modifier.width(6.dp))
                    CxText(item, size = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun StatusToast(messages: List<String>, modifier: Modifier = Modifier) {
    val latest = messages.lastOrNull { it.isNotBlank() }
    // The text stays while the toast fades out (it showed an empty pill once the message cleared).
    var shown by remember { mutableStateOf<String?>(null) }
    if (latest != null) shown = latest
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(latest) {
        if (latest == null) { visible = false; return@LaunchedEffect }
        visible = true
        delay(5_000)
        visible = false
    }
    AnimatedVisibility(visible = visible && latest != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut(), modifier = modifier) {
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier.shadow(12.dp, shape).clip(shape).background(Color(0xFF2C2C2E), shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SfIcon("info.circle", 14.dp, Cx.Accent)
            Spacer(Modifier.width(10.dp))
            CxText(localizeMessage(shown.orEmpty()), size = 13.sp, maxLines = 2)
        }
    }
}

@Composable
private fun PlaylistPicker(
    state: CatalogPlaylistActionState,
    onDismiss: () -> Unit,
    onSelect: (CatalogEntry.Playlist) -> Unit,
    onCreate: (String) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    var newName by remember(state.selectedTrack?.id) { mutableStateOf("") }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.width(420.dp).heightIn(max = 560.dp)
                .shadow(24.dp, shape).clip(shape).background(Cx.Card, shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    CxText("Añadir a una playlist", size = 18.sp, weight = FontWeight.Bold)
                    val subtitle = state.selectionTitle?.let { title ->
                        val count = state.selectedTracks.size
                        "$title · $count ${if (count == 1) "canción" else "canciones"}"
                    }
                        ?: state.selectedTrack?.title
                    subtitle?.let { CxText(it, size = 13.sp, color = Cx.SecondaryLabel, maxLines = 1) }
                }
                IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val fieldShape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.weight(1f).height(36.dp).clip(fieldShape).background(Cx.Fill, fieldShape).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (newName.isEmpty()) CxText("Nueva playlist", size = 14.sp, color = Cx.SecondaryLabel)
                    BasicTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        enabled = !state.isCreatingPlaylist,
                        textStyle = cxStyle(14.sp),
                        cursorBrush = SolidColor(Cx.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                PillButton(
                    if (state.isCreatingPlaylist) "Creando…" else "Crear",
                    "plus",
                    { onCreate(newName) },
                    filled = true,
                    enabled = newName.isNotBlank() && !state.isCreatingPlaylist,
                )
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Cx.Separator))
            when {
                state.isLoadingPlaylists -> CxText("Cargando playlists…", size = 13.sp, color = Cx.SecondaryLabel)
                state.playlists.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CxText(localizeMessage(state.playlistError ?: "No tienes playlists editables."), size = 13.sp, color = Cx.SecondaryLabel, maxLines = 3)
                    if (state.playlistError != null) PillButton("Reintentar", null, onRetry, filled = false)
                }
                else -> LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(state.playlists, key = { it.id.value }) { playlist ->
                        Row(
                            Modifier.fillMaxWidth().height(52.dp)
                                .cxClickable(enabled = state.pendingPlaylistIds.isEmpty() && !state.isCreatingPlaylist) { onSelect(playlist) }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)).background(Cx.CardSecondary)) {
                                com.convx.music.catalog.presentation.RemoteArtwork(playlist.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
                            }
                            CxText(playlist.title, size = 14.sp, modifier = Modifier.weight(1f).padding(start = 12.dp))
                            if (playlist.id in state.pendingPlaylistIds) CxText("Añadiendo…", size = 12.sp, color = Cx.SecondaryLabel)
                        }
                    }
                    if (state.continuationToken != null || state.isLoadingMorePlaylists) {
                        item {
                            CxText(
                                if (state.isLoadingMorePlaylists) "Cargando…" else "Cargar más",
                                size = 13.sp, weight = FontWeight.SemiBold, color = Cx.Accent,
                                modifier = Modifier.cxClickable(enabled = !state.isLoadingMorePlaylists, onClick = onLoadMore).padding(10.dp),
                            )
                        }
                    }
                }
            }
            state.message?.let { CxText(localizeMessage(it), size = 12.sp, color = Cx.SecondaryLabel, maxLines = 2) }
        }
    }
}

/** Pages rendered by the desktop shell itself rather than by the catalog. */
private val Destination.isLocalPage: Boolean
    get() = this == Destination.MODULES || this == Destination.SETTINGS || this == Destination.LOCAL || this == Destination.NETWORK || this == Destination.DOWNLOADS || this == Destination.STATS || this == Destination.TOGETHER
