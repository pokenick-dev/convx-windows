package com.convx.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.music.desktop.LocalLibrary
import com.convx.music.desktop.LocalTrack
import java.io.File
import javax.swing.JFileChooser
import javax.swing.UIManager

/**
 * "Música local": the user's music folders, played with the same rows, menus and player as everything
 * else (tracks become catalog tracks with the "local" provider).
 */
@Composable
internal fun LocalMusicPage(
    library: LocalLibrary,
    actions: BrowserActions,
    playingTrackId: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val state by library.state.collectAsState()
    var filter by remember { mutableStateOf("") }
    val entries = remember(state.tracks, filter) {
        state.tracks
            .filter { filter.isBlank() || listOf(it.title, it.artist, it.album).any { text -> text.contains(filter, ignoreCase = true) } }
            .map { it.toCatalogTrack() }
    }
    val page = CatalogScreenState(
        sections = if (entries.isEmpty()) emptyList() else listOf(CatalogSection("local-tracks", "", entries)),
        pageTitle = "Música local",
    )
    CatalogPage(
        state = page,
        mode = PageMode.LIBRARY,
        title = "Música local",
        actions = actions,
        playingTrackId = playingTrackId,
        bottomInset = bottomInset,
        modifier = modifier,
        headerExtra = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val summary = when {
                    state.isScanning -> "Buscando música… ${com.convx.music.desktop.count(state.scanned, "archivo", "archivos")}"
                    state.folders.isEmpty() -> "Añade una carpeta con tu música"
                    else -> "${com.convx.music.desktop.songs(state.tracks.size)} en ${com.convx.music.desktop.count(state.folders.size, "carpeta", "carpetas")}"
                }
                CxText(summary, size = 13.sp, color = Cx.SecondaryLabel)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton("Reproducir", "play.fill", { actions.playTracks(entries, 0, false) }, filled = true, enabled = entries.isNotEmpty())
                    PillButton("Aleatorio", "shuffle", { actions.playTracks(entries, entries.indices.random(), true) }, filled = false, enabled = entries.isNotEmpty())
                    PillButton("Añadir carpeta", "folder.badge.plus", { chooseFolder()?.let(library::addFolder) }, filled = false)
                    if (state.folders.isNotEmpty()) {
                        PillButton("Volver a escanear", "arrow.clockwise", library::rescan, filled = false, enabled = !state.isScanning)
                    }
                }
                if (state.folders.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.folders.forEach { folder -> FolderChip(folder) { library.removeFolder(folder) } }
                    }
                    SearchField(filter, onChange = { filter = it })
                }
            }
        },
        emptyContent = {
            Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                CxText(
                    when {
                        state.isScanning -> "Buscando música…"
                        state.folders.isEmpty() -> "Todavía no hay carpetas. Pulsa «Añadir carpeta»."
                        filter.isNotBlank() -> "Nada coincide con «$filter»."
                        else -> "No se encontraron archivos de audio en tus carpetas."
                    },
                    size = 14.sp,
                    color = Cx.SecondaryLabel,
                )
            }
        },
    )
}

@Composable
private fun FolderChip(path: String, onRemove: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape).background(Cx.CardSecondary, shape).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon("folder.fill", 12.dp, Cx.SecondaryLabel)
        Spacer(Modifier.width(6.dp))
        CxText(File(path).name.ifBlank { path }, size = 12.sp, modifier = Modifier.widthIn(max = 220.dp))
        IconButton("xmark", onRemove, size = 26.dp, iconSize = 9.dp, tint = Cx.SecondaryLabel)
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.widthIn(max = 360.dp).fillMaxWidth().height(36.dp).clip(shape).background(Cx.Fill, shape).padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) CxText("Filtrar por título, artista o álbum", size = 13.sp, color = Cx.SecondaryLabel)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = cxStyle(13.sp),
            cursorBrush = SolidColor(Cx.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A local file as a catalog track (provider "local", id = path), so rows, menus and the player just work. */
internal fun LocalTrack.toCatalogTrack() = CatalogEntry.Track(
    id = CatalogId(LocalLibrary.PROVIDER, path),
    title = title,
    // Path.toUri gives file:///C:/… (File.toURI gives file:/C:/…, which Coil has no fetcher for); ASCII form
    // so accented folder names reach Coil as UTF-8 escapes it decodes correctly.
    artworkUrls = listOfNotNull(coverPath?.let { File(it).toPath().toUri().toASCIIString() }),
    artists = listOf(CatalogArtist(null, artist)),
    album = CatalogAlbumReference(null, album),
    durationMillis = durationMs,
    isExplicit = false,
    isVideo = false,
    isPlayable = true,
)

/** Windows-looking folder picker (Swing's system look and feel); null when cancelled. */
private fun chooseFolder(): File? {
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    val chooser = JFileChooser().apply {
        dialogTitle = "Elegir carpeta de música"
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isAcceptAllFileFilterUsed = false
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}
