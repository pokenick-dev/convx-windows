package com.convx.music.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogSearchFilter
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.music.catalog.presentation.RemoteArtwork
import com.convx.music.playback.PlaybackRequestTrack
import kotlin.math.max

/** Everything a catalog page needs to act on entries; built once by the app shell. */
class BrowserActions(
    val openEntry: (CatalogEntry) -> Unit,
    val playTracks: (tracks: List<CatalogEntry.Track>, index: Int, shuffle: Boolean) -> Unit,
    val enqueue: (CatalogEntry.Track) -> Unit,
    val isSaved: (CatalogEntry.Track) -> Boolean,
    val isPending: (CatalogEntry.Track) -> Boolean,
    val setSaved: (CatalogEntry.Track, Boolean) -> Unit,
    val addToPlaylist: (CatalogEntry.Track) -> Unit,
    /** Adds every track of an album or playlist to one of the user's playlists (opens the picker). */
    val addCollectionToPlaylist: (CatalogEntry) -> Unit = {},
    val loadMore: () -> Unit,
    val goBack: () -> Unit,
    val selectHomeFilter: (CatalogEntry.Browse?) -> Unit,
    val selectSearchFilter: (CatalogSearchFilter) -> Unit,
    val retry: () -> Unit,
    val playNext: (CatalogEntry.Track) -> Unit = {},
    val startRadio: (CatalogEntry.Track) -> Unit = {},
    val copyLink: (CatalogEntry) -> Unit = {},
    val showDetails: (CatalogEntry.Track) -> Unit = {},
    val playCollection: (CatalogEntry, shuffle: Boolean) -> Unit = { _, _ -> },
    val playCollectionNext: (CatalogEntry) -> Unit = {},
    val enqueueCollection: (CatalogEntry) -> Unit = {},
    val radioFromCollection: (CatalogEntry) -> Unit = {},
    val artistRadio: (CatalogEntry.Artist) -> Unit = {},
    val subscribe: (CatalogEntry.Artist, Boolean) -> Unit = { _, _ -> },
    /** Known follow state of an artist (with optimistic changes); null when unknown. */
    val isSubscribed: (CatalogEntry.Artist) -> Boolean? = { it.isSubscribed },
    val removeFromPlaylist: (CatalogEntry.Playlist, CatalogEntry.Track) -> Unit = { _, _ -> },
    val removeFromHistory: (CatalogEntry.Track) -> Unit = {},
    /** Moves a track of the user's playlist to the place of the row next to it on screen. */
    val movePlaylistTrack: (CatalogEntry.Playlist, track: CatalogEntry.Track, neighbor: CatalogEntry.Track) -> Unit = { _, _, _ -> },
    val renamePlaylist: (CatalogEntry.Playlist) -> Unit = {},
    val deletePlaylist: (CatalogEntry.Playlist) -> Unit = {},
    val download: (CatalogEntry.Track) -> Unit = {},
    val downloadCollection: (CatalogEntry) -> Unit = {},
    val removeDownload: (CatalogEntry.Track) -> Unit = {},
    val cancelDownload: (CatalogEntry.Track) -> Unit = {},
    val downloadStatus: (CatalogEntry.Track) -> TrackDownload = { TrackDownload.NONE },
)

/** The page without explicit tracks and/or music videos (Settings › Contenido); empty sections are dropped. */
fun CatalogScreenState.withContentFilters(hideExplicit: Boolean, hideVideos: Boolean): CatalogScreenState =
    if (!hideExplicit && !hideVideos) this else copy(
        sections = sections.map { section ->
            section.copy(entries = section.entries.filterNot { entry ->
                entry is CatalogEntry.Track && ((hideExplicit && entry.isExplicit) || (hideVideos && entry.isVideo))
            })
        }.filter { it.entries.isNotEmpty() },
    )

/** Whether a track is saved for offline listening, as the menus need it. */
enum class TrackDownload { NONE, RUNNING, DONE }

/** Current downloads, for the row indicators; provided by the app shell. */
val LocalDownloads = androidx.compose.runtime.staticCompositionLocalOf { com.convx.music.desktop.DownloadsState() }

/** The context menu of a track; shared by rows, cards and the queue. */
fun trackMenuItems(track: CatalogEntry.Track, actions: BrowserActions, onPlay: () -> Unit): List<ContextMenuItem> = buildList {
    if (track.isPlayable) {
        add(ContextMenuItem("Reproducir", onPlay))
        add(ContextMenuItem("Reproducir a continuación") { actions.playNext(track) })
        add(ContextMenuItem("Añadir a la cola") { actions.enqueue(track) })
        if (track.id.providerId == YOUTUBE_MUSIC_PROVIDER) add(ContextMenuItem("Iniciar radio") { actions.startRadio(track) })
    }
    if (track.id.providerId == YOUTUBE_MUSIC_PROVIDER) {
        val saved = actions.isSaved(track)
        add(ContextMenuItem(if (saved) "Quitar de Me gusta" else "Me gusta") { actions.setSaved(track, !saved) })
        add(ContextMenuItem("Añadir a una playlist…") { actions.addToPlaylist(track) })
    }
    track.album?.takeIf { it.id != null }?.let { album ->
        add(ContextMenuItem("Ir al álbum") {
            actions.openEntry(CatalogEntry.Album(album.id!!, album.title, album.artworkUrls, track.artists, null, null))
        })
    }
    track.artists.firstOrNull { it.id != null }?.let { artist ->
        add(ContextMenuItem("Ir al artista") {
            actions.openEntry(CatalogEntry.Artist(artist.id!!, artist.name, emptyList(), null))
        })
    }
    if (track.id.providerId == YOUTUBE_MUSIC_PROVIDER && track.isPlayable) {
        when (actions.downloadStatus(track)) {
            TrackDownload.NONE -> add(ContextMenuItem("Descargar") { actions.download(track) })
            TrackDownload.RUNNING -> add(ContextMenuItem("Cancelar descarga") { actions.cancelDownload(track) })
            TrackDownload.DONE -> add(ContextMenuItem("Quitar descarga") { actions.removeDownload(track) })
        }
    }
    if (track.id.providerId == YOUTUBE_MUSIC_PROVIDER) add(ContextMenuItem("Copiar enlace") { actions.copyLink(track) })
    if (track.historyRemoveToken != null) add(ContextMenuItem("Quitar del historial") { actions.removeFromHistory(track) })
    add(ContextMenuItem("Detalles") { actions.showDetails(track) })
}

/** The context menu of an album, playlist, artist or browse card. */
fun entryMenuItems(entry: CatalogEntry, actions: BrowserActions, onOpen: () -> Unit): List<ContextMenuItem> = buildList {
    add(ContextMenuItem("Abrir", onOpen))
    when (entry) {
        is CatalogEntry.Album, is CatalogEntry.Playlist -> {
            add(ContextMenuItem("Reproducir") { actions.playCollection(entry, false) })
            add(ContextMenuItem("Aleatorio") { actions.playCollection(entry, true) })
            add(ContextMenuItem("Reproducir a continuación") { actions.playCollectionNext(entry) })
            add(ContextMenuItem("Añadir a la cola") { actions.enqueueCollection(entry) })
            if (entry.id.providerId == YOUTUBE_MUSIC_PROVIDER) {
                add(ContextMenuItem("Añadir a una playlist…") { actions.addCollectionToPlaylist(entry) })
            }
            add(ContextMenuItem("Iniciar radio") { actions.radioFromCollection(entry) })
            if (entry.id.providerId == YOUTUBE_MUSIC_PROVIDER) add(ContextMenuItem("Descargar") { actions.downloadCollection(entry) })
            add(ContextMenuItem("Copiar enlace") { actions.copyLink(entry) })
        }
        is CatalogEntry.Artist -> {
            // Only the action that applies; both when YouTube did not say (e.g. search results).
            val subscribed = actions.isSubscribed(entry)
            if (subscribed != true) add(ContextMenuItem("Suscribirse") { actions.subscribe(entry, true) })
            if (subscribed != false) add(ContextMenuItem("Cancelar suscripción") { actions.subscribe(entry, false) })
            if (entry.id.providerId == YOUTUBE_MUSIC_PROVIDER) add(ContextMenuItem("Iniciar radio") { actions.artistRadio(entry) })
            add(ContextMenuItem("Copiar enlace") { actions.copyLink(entry) })
        }
        else -> Unit
    }
}

/** How the page frames its content; decided by the shell from the selected destination. */
enum class PageMode { HOME, BROWSE, SEARCH, LIBRARY }

val ContentGutter = 32.dp
private val CardWidth = 176.dp
private val CardGap = 18.dp
private val TrackColumnWidth = 340.dp

fun CatalogEntry.Track.toRequest() = PlaybackRequestTrack(
    providerId = id.providerId,
    id = id.value,
    title = title,
    artists = artists.map { it.name },
    durationMs = durationMillis,
    artworkUrl = artworkUrls.firstOrNull(),
)

fun CatalogEntry.subtitleText(): String = when (this) {
    is CatalogEntry.Track -> artists.joinToString { it.name }
    is CatalogEntry.Album -> listOfNotNull(artists.joinToString { it.name }.ifBlank { null }, year).joinToString(" · ")
    is CatalogEntry.Artist -> subtitle.orEmpty()
    is CatalogEntry.Playlist -> author?.name ?: description.orEmpty()
    is CatalogEntry.Browse -> ""
}

/** Shared catalog messages are English; the desktop shell speaks Spanish like the rest of its chrome. */
fun localizeMessage(message: String): String = when (message) {
    "You appear to be offline." -> "Parece que no tienes conexión."
    "Sign in to load this content." -> "Inicia sesión para ver este contenido."
    "The music service is busy. Try again shortly." -> "El servicio está ocupado. Inténtalo en un momento."
    "This item is no longer available." -> "Este elemento ya no está disponible."
    "The music service is temporarily unavailable." -> "El servicio de música no está disponible ahora mismo."
    "The music service returned an unsupported response." -> "El servicio devolvió una respuesta no compatible."
    "Couldn't load music right now." -> "No se pudo cargar la música."
    "Couldn't load more items. Try again." -> "No se pudieron cargar más elementos."
    // Library ("Me gusta") and playlist picker messages.
    "This track can't be changed in your music library." -> "Esta canción no se puede cambiar en tu biblioteca."
    "Sign in again to update your music library." -> "Vuelve a iniciar sesión para cambiar tu biblioteca."
    "You're offline. Library changes need a connection." -> "No tienes conexión. Los cambios en la biblioteca la necesitan."
    "The music service couldn't update this track." -> "YouTube Music no pudo actualizar esta canción."
    "Couldn't update your music library. Try again." -> "No se pudo actualizar tu biblioteca. Inténtalo de nuevo."
    "This track can't be added to a playlist." -> "Esta canción no se puede añadir a una playlist."
    "These tracks can't be added to a playlist." -> "Estas canciones no se pueden añadir a una playlist."
    "This playlist can't be changed." -> "Esta playlist no se puede cambiar."
    "Enter a playlist name first." -> "Escribe primero un nombre para la playlist."
    "You're offline. Playlist changes need a connection." -> "No tienes conexión. Los cambios en playlists la necesitan."
    "The music service couldn't update this playlist." -> "YouTube Music no pudo actualizar esta playlist."
    "Couldn't load more playlists. Try again." -> "No se pudieron cargar más playlists."
    "No editable playlists found." -> "No tienes playlists editables."
    else -> localizePlaylistMessage(message) ?: message
}

private val addedTracks = Regex("""Added (\d+) tracks to (.+)\.""")
private val addedSomeTracks = Regex("""Added (\d+) of (\d+) tracks to (.+)\.""")
private val createdWithTracks = Regex("""Created (.+) with (\d+) tracks\.""")
private val createdWithSomeTracks = Regex("""Created (.+) with (\d+) of (\d+) tracks\.""")

/** The picker's messages that carry a playlist name or a count. */
private fun localizePlaylistMessage(message: String): String? {
    addedSomeTracks.matchEntire(message)?.destructured?.let { (added, total, name) ->
        return "Se añadieron $added de $total canciones a «$name»"
    }
    addedTracks.matchEntire(message)?.destructured?.let { (added, name) -> return "Se añadieron $added canciones a «$name»" }
    createdWithSomeTracks.matchEntire(message)?.destructured?.let { (name, added, total) ->
        return "Playlist «$name» creada con $added de $total canciones"
    }
    createdWithTracks.matchEntire(message)?.destructured?.let { (name, added) -> return "Playlist «$name» creada con $added canciones" }
    if (message.startsWith("Created and added to ") && message.endsWith(".")) {
        return "Playlist «${message.removePrefix("Created and added to ").removeSuffix(".")}» creada con la canción"
    }
    if (message.startsWith("Added to ") && message.endsWith(".")) {
        return "Añadida a «${message.removePrefix("Added to ").removeSuffix(".")}»"
    }
    if (message.startsWith("Playlist created, but couldn't add the track. ")) {
        return "Se creó la playlist, pero no se pudo añadir la canción. " +
            localizeMessage(message.removePrefix("Playlist created, but couldn't add the track. "))
    }
    return null
}

/**
 * Section titles the shared catalog builds itself are English (YouTube's own titles already arrive in
 * the content language), so the few app-made ones are translated here.
 */
fun localizeSectionTitle(title: String): String = when (title.lowercase()) {
    // Shelves YouTube names in English on album, playlist and artist pages.
    "you might also like" -> "También te puede gustar"
    "fans might also like" -> "A los fans también les gusta"
    "other versions" -> "Otras versiones"
    "more from" -> "Más de"
    "related playlists" -> "Playlists relacionadas"
    "featured on" -> "Aparece en"
    "singles" -> "Sencillos"
    "singles & eps" -> "Sencillos y EP"
    "top songs" -> "Canciones populares"
    "latest episodes" -> "Últimos episodios"
    "quick picks" -> "Selección rápida"
    "mixed for you" -> "Mixes para ti"
    "similar artists" -> "Artistas similares"
    else -> localizeKnownSectionTitle(title)
}

private fun localizeKnownSectionTitle(title: String): String = when (title) {
    "Listen Again" -> "Volver a escuchar"
    "New releases" -> "Novedades"
    "Moods & genres" -> "Estados de ánimo y géneros"
    "Charts" -> "Listas"
    "Recent activity" -> "Actividad reciente"
    "Liked songs" -> "Canciones que te gustan"
    "Your Playlists" -> "Tus playlists"
    "Recommended Albums" -> "Álbumes recomendados"
    "Artists You Might Like" -> "Artistas que te pueden gustar"
    "Recommended Playlists" -> "Playlists recomendadas"
    "Discover" -> "Descubrir"
    // Search groups the shared catalog names itself (YouTube sends a signed-out search as one flat list).
    "Top result" -> "Mejor resultado"
    "Other" -> "Otros resultados"
    "Songs" -> "Canciones"
    "Videos" -> "Vídeos"
    "Episodes" -> "Episodios"
    "Albums" -> "Álbumes"
    "Artists" -> "Artistas"
    "Playlists" -> "Playlists"
    else -> title
}

@Composable
fun CatalogPage(
    state: CatalogScreenState,
    mode: PageMode,
    title: String,
    actions: BrowserActions,
    playingTrackId: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    headerExtra: (@Composable () -> Unit)? = null,
    emptyContent: (@Composable () -> Unit)? = null,
) {
    // A fresh list position for every page so drilling in and out never lands mid-scroll.
    val pageKey = "${mode.name}|${state.pageTitle}|${state.currentEntry?.id}|${state.selectedHomeFilter?.id}|${state.searchFilter}"
    val listState = remember(pageKey) { LazyListState() }
    LaunchedEffect(listState, state.continuationToken, state.isLoading, state.isLoadingMore, state.continuationError) {
        if (state.continuationToken == null || state.isLoading || state.isLoadingMore || state.continuationError != null) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (last, count) ->
            if (count > 0 && last >= count - 4) actions.loadMore()
        }
    }
    val detail = state.canGoBack
    val entry = state.currentEntry
    val firstTrackSection = state.sections.indexOfFirst { section ->
        section.entries.isNotEmpty() && section.entries.all { it is CatalogEntry.Track }
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 20.dp, bottom = bottomInset + 24.dp),
        ) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = ContentGutter)) {
                    if (detail) {
                        IconButton("chevron.left", actions.goBack, Modifier.padding(bottom = 8.dp).background(Cx.Fill, CircleShape), size = 34.dp, iconSize = 15.dp)
                    }
                    when {
                        detail && entry != null && entry !is CatalogEntry.Browse && entry !is CatalogEntry.Track -> DetailHeader(
                            entry = entry,
                            tracks = state.sections.getOrNull(firstTrackSection)?.entries?.filterIsInstance<CatalogEntry.Track>().orEmpty(),
                            actions = actions,
                        )
                        else -> CxText(
                            if (detail) state.pageTitle else title,
                            size = 34.sp,
                            weight = FontWeight.Bold,
                            lineHeight = 41.sp,
                            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                        )
                    }
                    if (mode == PageMode.HOME && !detail && state.homeFilters.isNotEmpty()) {
                        CxCarousel(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 10.dp),
                            showArrows = false,
                        ) {
                            item { ScopePill("Todo", state.selectedHomeFilter == null) { actions.selectHomeFilter(null) } }
                            // Home filters share one browse id and differ only by params.
                            itemsIndexed(state.homeFilters, key = { index, it -> "$index:${it.id.value}:${it.params}" }) { _, filter ->
                                val selected = state.selectedHomeFilter == filter
                                ScopePill(filter.title, selected) {
                                    actions.selectHomeFilter(if (selected) null else filter)
                                }
                            }
                        }
                    }
                    if (mode == PageMode.SEARCH && !detail && state.searchQuery.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                            listOf(
                                CatalogSearchFilter.ALL to "Todo",
                                CatalogSearchFilter.TRACKS to "Canciones",
                                CatalogSearchFilter.ALBUMS to "Álbumes",
                                CatalogSearchFilter.ARTISTS to "Artistas",
                                CatalogSearchFilter.PLAYLISTS to "Playlists",
                            ).forEach { (filter, label) ->
                                ScopePill(label, state.searchFilter == filter) { actions.selectSearchFilter(filter) }
                            }
                        }
                    }
                    headerExtra?.invoke()
                    Spacer(Modifier.height(12.dp))
                }
            }

            when {
                state.isLoading -> item(key = "loading") { LoadingSkeleton() }
                state.message != null && state.sections.all { it.entries.isEmpty() } -> item(key = "message") {
                    MessageState(localizeMessage(state.message.orEmpty()), actions.retry)
                }
                // A library list YouTube returns with no items (e.g. no saved albums) still has its section.
                state.sections.all { it.entries.isEmpty() } && emptyContent != null -> item(key = "empty") { emptyContent() }
            }

            if (!state.isLoading) {
                state.sections.forEachIndexed { sectionIndex, section ->
                    if (section.entries.isEmpty()) return@forEachIndexed
                    val allTracks = section.entries.all { it is CatalogEntry.Track }
                    val allBrowse = section.entries.all { it is CatalogEntry.Browse }
                    val isMainTrackList = detail && sectionIndex == firstTrackSection &&
                        (entry is CatalogEntry.Album || entry is CatalogEntry.Playlist)
                    val asTrackList = allTracks && (isMainTrackList || mode == PageMode.LIBRARY ||
                        (mode == PageMode.SEARCH && state.searchFilter == CatalogSearchFilter.TRACKS))
                    val asGrid = !allTracks && (mode == PageMode.LIBRARY ||
                        (mode == PageMode.SEARCH && state.searchFilter != CatalogSearchFilter.ALL))
                    val showTitle = !isMainTrackList && section.title.isNotBlank() &&
                        !(mode == PageMode.LIBRARY && state.sections.size == 1)

                    if (showTitle) item(key = "title:$sectionIndex:${section.id}") {
                        SectionHeader(section, actions)
                    }
                    when {
                        asTrackList -> {
                            val tracks = section.entries.filterIsInstance<CatalogEntry.Track>()
                            val showArtwork = entry !is CatalogEntry.Album
                            // The user's own playlist: rows can be removed and reordered.
                            val editablePlaylist = (entry as? CatalogEntry.Playlist)?.takeIf { it.isEditable && isMainTrackList }
                            itemsIndexed(tracks, key = { index, track -> "track:$sectionIndex:$index:${track.id.value}" }) { index, track ->
                                TrackListRow(
                                    track = track,
                                    index = index,
                                    showArtwork = showArtwork,
                                    playing = track.id.value == playingTrackId,
                                    actions = actions,
                                    onPlay = { actions.playTracks(tracks, index, false) },
                                    editablePlaylist = editablePlaylist,
                                    above = tracks.getOrNull(index - 1),
                                    below = tracks.getOrNull(index + 1),
                                )
                            }
                            item(key = "after:$sectionIndex") { Spacer(Modifier.height(28.dp)) }
                        }
                        allTracks -> item(key = "grid:$sectionIndex:${section.id}") {
                            TrackShelf(section.entries.filterIsInstance<CatalogEntry.Track>(), playingTrackId, actions)
                        }
                        allBrowse -> item(key = "browse:$sectionIndex:${section.id}") {
                            BrowseShelf(section.entries.filterIsInstance<CatalogEntry.Browse>(), actions)
                        }
                        asGrid -> {
                            item(key = "cardgrid:$sectionIndex:${section.id}") {
                                CardGrid(section.entries, actions)
                            }
                        }
                        else -> item(key = "shelf:$sectionIndex:${section.id}") {
                            CardShelf(section.entries, actions)
                        }
                    }
                }
                when {
                    state.isLoadingMore -> item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CxText("Cargando más…", size = 13.sp, color = Cx.SecondaryLabel)
                        }
                    }
                    state.continuationError != null -> item(key = "more-error") {
                        MessageState(localizeMessage(state.continuationError.orEmpty()), actions.loadMore)
                    }
                    state.message != null && state.sections.isNotEmpty() -> item(key = "inline-message") {
                        CxText(localizeMessage(state.message.orEmpty()), size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.padding(horizontal = ContentGutter))
                    }
                }
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp, top = 8.dp, bottom = bottomInset),
            style = defaultScrollbarStyle().copy(
                unhoverColor = Color.White.copy(alpha = 0.12f),
                hoverColor = Color.White.copy(alpha = 0.3f),
                thickness = 7.dp,
                shape = RoundedCornerShape(4.dp),
            ),
        )
    }
}

@Composable
private fun SectionHeader(section: CatalogSection, actions: BrowserActions) {
    val more = section.more
    Column(Modifier.fillMaxWidth().padding(start = ContentGutter, end = ContentGutter, top = 18.dp, bottom = 12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (more != null) Modifier.cxClickable(onClick = { actions.openEntry(more) }).padding(end = 6.dp) else Modifier,
        ) {
            CxText(localizeSectionTitle(section.title), size = 22.sp, weight = FontWeight.Bold, lineHeight = 28.sp)
            if (more != null) {
                Spacer(Modifier.width(6.dp))
                SfIcon("chevron.right", 14.dp, Cx.SecondaryLabel, SfWeight.Bold)
            }
        }
        section.subtitle?.takeIf { it.isNotBlank() }?.let {
            CxText(it, size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun DetailHeader(entry: CatalogEntry, tracks: List<CatalogEntry.Track>, actions: BrowserActions) {
    val isArtist = entry is CatalogEntry.Artist
    val artShape: Shape = if (isArtist) CircleShape else RoundedCornerShape(12.dp)
    val kind = when (entry) {
        is CatalogEntry.Album -> "ÁLBUM"
        is CatalogEntry.Playlist -> "PLAYLIST"
        is CatalogEntry.Artist -> "ARTISTA"
        else -> ""
    }
    val meta = when (entry) {
        is CatalogEntry.Album -> listOfNotNull(entry.year, entry.trackCount?.let { if (it == 1) "1 canción" else "$it canciones" }).joinToString(" · ")
        is CatalogEntry.Playlist -> listOfNotNull(entry.trackCount?.let { if (it == 1) "1 canción" else "$it canciones" }).joinToString(" · ")
        else -> ""
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        Box(
            Modifier.size(if (isArtist) 200.dp else 236.dp)
                .clip(artShape)
                .background(Cx.CardSecondary)
                .border(0.5.dp, Color.White.copy(alpha = 0.08f), artShape),
        ) {
            RemoteArtwork(entry.artworkUrls.lastOrNull() ?: entry.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (kind.isNotEmpty()) CxText(kind, size = 11.sp, weight = FontWeight.SemiBold, color = Cx.SecondaryLabel, letterSpacing = 0.6.sp)
            CxText(entry.title, size = if (isArtist) 40.sp else 30.sp, weight = FontWeight.Bold, maxLines = 2, lineHeight = if (isArtist) 46.sp else 36.sp)
            val subtitle = when (entry) {
                is CatalogEntry.Album -> entry.artists.joinToString { it.name }
                is CatalogEntry.Playlist -> entry.author?.name.orEmpty()
                is CatalogEntry.Artist -> entry.subtitle.orEmpty()
                else -> ""
            }
            if (subtitle.isNotBlank()) {
                CxText(subtitle, size = 20.sp, weight = FontWeight.Medium, color = if (isArtist) Cx.SecondaryLabel else Cx.Accent)
            }
            if (meta.isNotBlank()) CxText(meta, size = 13.sp, color = Cx.SecondaryLabel)
            val description = (entry as? CatalogEntry.Playlist)?.description ?: (entry as? CatalogEntry.Artist)?.description
            if (!description.isNullOrBlank() && description != subtitle) {
                CxText(description, size = 13.sp, color = Cx.SecondaryLabel, maxLines = 3, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
            }
            val playable = tracks.filter { it.isPlayable }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 14.dp)) {
                PillButton("Reproducir", "play.fill", { actions.playTracks(playable, 0, false) }, filled = true, enabled = playable.isNotEmpty())
                PillButton("Aleatorio", "shuffle", { actions.playTracks(playable, playable.indices.random(), true) }, filled = false, enabled = playable.isNotEmpty())
                // The rest of the entry's actions (play next, queue, radio, link / subscribe), minus "Abrir".
                MoreMenuButton(
                    items = {
                        entryMenuItems(entry, actions) {}.filterNot { it.label == "Abrir" || it.label == "Reproducir" || it.label == "Aleatorio" } +
                            ((entry as? CatalogEntry.Playlist)?.takeIf { it.isEditable }?.let { playlist ->
                                listOf(
                                    ContextMenuItem("Renombrar…") { actions.renamePlaylist(playlist) },
                                    ContextMenuItem("Eliminar playlist…") { actions.deletePlaylist(playlist) },
                                )
                            } ?: emptyList())
                    },
                    size = 38.dp,
                    iconSize = 16.dp,
                    tint = Cx.Accent,
                )
            }
        }
    }
}

@Composable
private fun TrackListRow(
    track: CatalogEntry.Track,
    index: Int,
    showArtwork: Boolean,
    playing: Boolean,
    actions: BrowserActions,
    onPlay: () -> Unit,
    editablePlaylist: CatalogEntry.Playlist? = null,
    above: CatalogEntry.Track? = null,
    below: CatalogEntry.Track? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    ContextMenuArea(items = {
        trackMenuItems(track, actions, onPlay) + listOfNotNull(
            editablePlaylist?.let { playlist ->
                ContextMenuItem("Quitar de esta playlist") { actions.removeFromPlaylist(playlist, track) }
            },
        )
    }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ContentGutter - 10.dp)
                .hoverable(interaction)
                .cxClickable(enabled = track.isPlayable, onClick = onPlay)
                .padding(horizontal = 10.dp)
                .height(54.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
                when {
                    playing -> SfIcon("speaker.wave.2.fill", 13.dp, Cx.Accent)
                    hovered && !showArtwork && track.isPlayable -> SfIcon("play.fill", 12.dp, Cx.Label)
                    !showArtwork -> CxText("${index + 1}", size = 14.sp, color = Cx.SecondaryLabel)
                    else -> CxText("${index + 1}", size = 12.sp, color = Cx.TertiaryLabel)
                }
            }
            if (showArtwork) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(5.dp)).background(Cx.CardSecondary)) {
                    RemoteArtwork(track.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
                    if (hovered && track.isPlayable) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                            SfIcon("play.fill", 14.dp, Color.White)
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1.4f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxText(
                        track.title,
                        size = 14.sp,
                        weight = FontWeight.Medium,
                        color = if (playing) Cx.Accent else if (track.isPlayable) Cx.Label else Cx.TertiaryLabel,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (track.isExplicit) {
                        Spacer(Modifier.width(6.dp))
                        SfIcon("e.square.fill", 13.dp, Cx.SecondaryLabel)
                    }
                }
                if (showArtwork) LinkedNames(artistLinks(track.artists, actions.openEntry), size = 12.sp)
            }
            if (!showArtwork) {
                Spacer(Modifier.width(12.dp))
                LinkedNames(artistLinks(track.artists, actions.openEntry), size = 13.sp, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.width(12.dp))
                val album = track.album
                LinkedNames(
                    listOfNotNull(album?.let { reference ->
                        NameLink(reference.title, reference.id?.let { id ->
                            { actions.openEntry(CatalogEntry.Album(id, reference.title, reference.artworkUrls, track.artists, null, null)) }
                        })
                    }),
                    size = 13.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            if (editablePlaylist != null && hovered && track.playlistItemId != null) {
                IconButton("chevron.up", { above?.let { actions.movePlaylistTrack(editablePlaylist, track, it) } }, size = 28.dp, iconSize = 11.dp, tint = Cx.SecondaryLabel, enabled = above?.playlistItemId != null)
                IconButton("chevron.down", { below?.let { actions.movePlaylistTrack(editablePlaylist, track, it) } }, size = 28.dp, iconSize = 11.dp, tint = Cx.SecondaryLabel, enabled = below?.playlistItemId != null)
            }
            TrackRowActions(track, hovered, actions)
            CxText(formatDuration(track.durationMillis), size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(48.dp).padding(start = 8.dp))
        }
    }
    Box(Modifier.fillMaxWidth().padding(start = ContentGutter + if (showArtwork) 84.dp else 30.dp, end = ContentGutter).height(0.5.dp).background(Cx.Separator))
}

@Composable
private fun TrackRowActions(track: CatalogEntry.Track, hovered: Boolean, actions: BrowserActions) {
    if (track.id.providerId != YOUTUBE_MUSIC_PROVIDER) return
    val saved = rememberIsLiked(track.id, track.isInLibrary)
    val downloads = LocalDownloads.current
    Row(Modifier.width(100.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        DownloadBadge(track.id.value, downloads)
        if (hovered) {
            IconButton("plus", { actions.addToPlaylist(track) }, size = 30.dp, iconSize = 13.dp, tint = Cx.Accent)
        }
        if (hovered || saved) {
            LikeHeart(track.id, track.isInLibrary)
        }
    }
}

/** Small mark next to a row: saved offline, or the progress of its download. */
@Composable
internal fun DownloadBadge(id: String, downloads: com.convx.music.desktop.DownloadsState) {
    when (val status = downloads.active[id]) {
        is com.convx.music.desktop.DownloadStatus.Downloading -> CxText(
            status.progress?.let { "${(it * 100).toInt()}%" } ?: "…",
            size = 11.sp,
            color = Cx.Accent,
            modifier = Modifier.padding(end = 6.dp),
        )
        com.convx.music.desktop.DownloadStatus.Queued -> SfIcon("arrow.down.circle", 14.dp, Cx.SecondaryLabel, modifier = Modifier.padding(end = 6.dp))
        is com.convx.music.desktop.DownloadStatus.Failed -> SfIcon("exclamationmark.circle", 14.dp, Cx.Accent, modifier = Modifier.padding(end = 6.dp))
        null -> if (id in downloads.downloadedIds) {
            SfIcon("arrow.down.circle.fill", 14.dp, Cx.SecondaryLabel, modifier = Modifier.padding(end = 6.dp))
        }
    }
}

@Composable
private fun TrackContextMenu(
    track: CatalogEntry.Track,
    actions: BrowserActions,
    onPlay: () -> Unit,
    content: @Composable () -> Unit,
) {
    ContextMenuArea(items = { trackMenuItems(track, actions, onPlay) }, content = content)
}

/** Apple Music "quick picks": tracks stacked four high, paged sideways. */
@Composable
private fun TrackShelf(tracks: List<CatalogEntry.Track>, playingTrackId: String?, actions: BrowserActions) {
    val columns = remember(tracks) { tracks.chunked(4) }
    CxCarousel(
        contentPadding = PaddingValues(horizontal = ContentGutter),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
        modifier = Modifier.padding(bottom = 18.dp),
    ) {
        itemsIndexed(columns) { columnIndex, column ->
            Column(Modifier.width(TrackColumnWidth)) {
                column.forEachIndexed { rowIndex, track ->
                    val index = columnIndex * 4 + rowIndex
                    CompactTrackRow(track, track.id.value == playingTrackId, actions) { actions.playTracks(tracks, index, false) }
                    if (rowIndex < column.lastIndex) {
                        Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(Cx.Separator))
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactTrackRow(track: CatalogEntry.Track, playing: Boolean, actions: BrowserActions, onPlay: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    TrackContextMenu(track, actions, onPlay) {
        Row(
            Modifier.fillMaxWidth().height(60.dp).hoverable(interaction).cxClickable(enabled = track.isPlayable, onClick = onPlay).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(6.dp)).background(Cx.CardSecondary)) {
                RemoteArtwork(track.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
                if ((hovered && track.isPlayable) || playing) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                        SfIcon(if (playing) "speaker.wave.2.fill" else "play.fill", 15.dp, Color.White)
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                CxText(track.title, size = 14.sp, weight = FontWeight.Medium, color = if (playing) Cx.Accent else Cx.Label)
                LinkedNames(artistLinks(track.artists, actions.openEntry), size = 12.sp)
            }
            DownloadBadge(track.id.value, LocalDownloads.current)
            if (hovered) {
                IconButton("ellipsis", { actions.addToPlaylist(track) }, size = 28.dp, iconSize = 14.dp, tint = Cx.Accent)
            }
        }
    }
}

@Composable
private fun CardShelf(entries: List<CatalogEntry>, actions: BrowserActions) {
    CxCarousel(
        contentPadding = PaddingValues(horizontal = ContentGutter),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
        modifier = Modifier.padding(bottom = 18.dp),
    ) {
        itemsIndexed(entries, key = { index, entry -> "$index:${entry.id.value}" }) { _, entry ->
            EntryCard(entry, CardWidth, actions, entries)
        }
    }
}

@Composable
private fun CardGrid(entries: List<CatalogEntry>, actions: BrowserActions) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = ContentGutter)) {
        val columns = max(2, ((maxWidth + CardGap) / (CardWidth + CardGap)).toInt())
        val cardWidth = (maxWidth - CardGap * (columns - 1)) / columns
        Column(verticalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.padding(bottom = 24.dp)) {
            entries.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(CardGap)) {
                    row.forEach { entry -> EntryCard(entry, cardWidth, actions, entries) }
                }
            }
        }
    }
}

@Composable
private fun EntryCard(entry: CatalogEntry, width: Dp, actions: BrowserActions, siblings: List<CatalogEntry>) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val isArtist = entry is CatalogEntry.Artist
    val shape: Shape = if (isArtist) CircleShape else RoundedCornerShape(8.dp)
    val onClick = {
        if (entry is CatalogEntry.Track) {
            val tracks = siblings.filterIsInstance<CatalogEntry.Track>()
            actions.playTracks(tracks, tracks.indexOf(entry).coerceAtLeast(0), false)
        } else {
            actions.openEntry(entry)
        }
    }
    val card: @Composable () -> Unit = {
        Column(
            Modifier.width(width).hoverable(interaction).cxClickable(hoverColor = Color.Transparent, onClick = onClick),
            horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(1f)
                    .graphicsLayer { val s = if (hovered) 1.02f else 1f; scaleX = s; scaleY = s }
                    .clip(shape)
                    .background(Cx.CardSecondary)
                    .border(0.5.dp, Color.White.copy(alpha = 0.06f), shape),
            ) {
                RemoteArtwork(entry.artworkUrls.lastOrNull() ?: entry.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
                if (entry.artworkUrls.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        SfIcon(if (isArtist) "music.microphone" else "music.note", 40.dp, Cx.TertiaryLabel)
                    }
                }
                if (hovered && !isArtist) {
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))))
                    Box(
                        Modifier.align(Alignment.BottomStart).padding(10.dp).size(34.dp).clip(CircleShape).background(Cx.Accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        SfIcon(if (entry is CatalogEntry.Track) "play.fill" else "chevron.right", 14.dp, Color.White, SfWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            CxText(entry.title, size = 13.sp, weight = FontWeight.Medium, lineHeight = 18.sp, maxLines = if (isArtist) 1 else 2)
            val subtitle = entry.subtitleText()
            if (subtitle.isNotBlank()) CxText(subtitle, size = 13.sp, color = Cx.SecondaryLabel, lineHeight = 18.sp)
        }
    }
    if (entry is CatalogEntry.Track) TrackContextMenu(entry, actions, onClick, card)
    else ContextMenuArea(items = { entryMenuItems(entry, actions, onClick) }, content = card)
}

private val BrowseColors = listOf(
    Color(0xFFE5484D), Color(0xFFF76B15), Color(0xFFFFB224), Color(0xFF46A758), Color(0xFF12A594),
    Color(0xFF0090FF), Color(0xFF3E63DD), Color(0xFF8E4EC6), Color(0xFFD6409F), Color(0xFF978365),
)

/** Moods & genres: colored tiles, two rows tall, scrolled sideways. */
@Composable
private fun BrowseShelf(entries: List<CatalogEntry.Browse>, actions: BrowserActions) {
    val columns = remember(entries) { entries.chunked(2) }
    CxCarousel(
        contentPadding = PaddingValues(horizontal = ContentGutter),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(bottom = 18.dp),
    ) {
        itemsIndexed(columns) { columnIndex, column ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                column.forEachIndexed { rowIndex, entry ->
                    val color = BrowseColors[(columnIndex * 2 + rowIndex + entry.title.length) % BrowseColors.size]
                    val shape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier.width(200.dp).height(64.dp).clip(shape)
                            .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.65f))))
                            .cxClickable(shape = shape, hoverColor = Color.White.copy(alpha = 0.12f)) { actions.openEntry(entry) }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        CxText(entry.title, size = 15.sp, weight = FontWeight.Bold, color = Color.White, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingSkeleton() {
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(0.04f, 0.10f, infiniteRepeatable(tween(900), RepeatMode.Reverse))
    val fill = Color.White.copy(alpha = alpha)
    Column(Modifier.fillMaxWidth().padding(horizontal = ContentGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(2) {
            Box(Modifier.width(220.dp).height(22.dp).clip(RoundedCornerShape(6.dp)).background(fill))
            Row(horizontalArrangement = Arrangement.spacedBy(CardGap)) {
                repeat(6) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(CardWidth).clip(RoundedCornerShape(8.dp)).background(fill))
                        Box(Modifier.width(130.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(fill))
                        Box(Modifier.width(90.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(fill))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun MessageState(message: String, onRetry: (() -> Unit)?, actionLabel: String = "Reintentar", icon: String = "exclamationmark.triangle") {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = ContentGutter, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SfIcon(icon, 34.dp, Cx.SecondaryLabel)
        CxText(message, size = 15.sp, color = Cx.SecondaryLabel, maxLines = 3)
        if (onRetry != null) PillButton(actionLabel, null, onRetry, filled = true)
    }
}
