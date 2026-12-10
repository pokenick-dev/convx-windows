package com.convx.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.music.catalog.presentation.RemoteArtwork
import com.convx.music.desktop.DesktopDownloads
import com.convx.music.desktop.DownloadStatus
import java.awt.Desktop

/**
 * "Descargas": tracks saved for offline listening (they play from disk, even without a connection),
 * plus the downloads still running, with their progress, cancel and retry.
 */
@Composable
internal fun DownloadsPage(
    downloads: DesktopDownloads,
    actions: BrowserActions,
    playingTrackId: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val state by downloads.state.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val entries = remember(state.tracks) { with(downloads) { state.tracks.map { it.toCatalogTrack() } } }
    val page = CatalogScreenState(
        sections = if (entries.isEmpty()) emptyList() else listOf(CatalogSection("downloads", "", entries)),
        pageTitle = "Descargas",
    )
    Box(modifier) {
        CatalogPage(
            state = page,
            mode = PageMode.LIBRARY,
            title = "Descargas",
            actions = actions,
            playingTrackId = playingTrackId,
            bottomInset = bottomInset,
            headerExtra = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val running = state.active.values.count { it !is DownloadStatus.Failed }
                    val summary = buildString {
                        append(if (state.tracks.isEmpty()) "Nada descargado todavía" else "${com.convx.music.desktop.songs(state.tracks.size)} · ${formatBytes(state.totalBytes)}")
                        if (running > 0) append(" · descargando $running")
                    }
                    CxText(summary, size = 13.sp, color = Cx.SecondaryLabel)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton("Reproducir", "play.fill", { actions.playTracks(entries, 0, false) }, filled = true, enabled = entries.isNotEmpty())
                        PillButton("Aleatorio", "shuffle", { actions.playTracks(entries, entries.indices.random(), true) }, filled = false, enabled = entries.isNotEmpty())
                        PillButton("Abrir carpeta", "folder", { openFolder(downloads.folder) }, filled = false)
                        if (state.tracks.isNotEmpty() || state.active.isNotEmpty()) {
                            PillButton("Borrar todo", "trash", { confirmClear = true }, filled = false)
                        }
                    }
                    if (state.pending.isNotEmpty()) {
                        Column(Modifier.widthIn(max = 640.dp).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CxText("En curso", size = 15.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                if (state.active.isNotEmpty()) {
                                    CxText(
                                        "Cancelar todas",
                                        size = 12.sp,
                                        weight = FontWeight.SemiBold,
                                        color = Cx.Accent,
                                        modifier = Modifier.cxClickable(onClick = downloads::cancelAll).padding(6.dp),
                                    )
                                }
                            }
                            state.pending.forEach { track ->
                                val status = state.active[track.id.value] ?: return@forEach
                                ActiveDownloadRow(
                                    title = track.title,
                                    artist = track.artists.joinToString { it.name },
                                    artwork = track.artworkUrls.firstOrNull() ?: track.album?.artworkUrls?.firstOrNull(),
                                    status = status,
                                    onCancel = { downloads.cancel(track.id.value) },
                                    onRetry = { downloads.retry(track.id.value) },
                                )
                            }
                        }
                    }
                }
            },
            emptyContent = {
                if (state.pending.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        CxText(
                            "Descarga canciones, álbumes o playlists desde su menú (clic derecho o «⋯») para escucharlas sin conexión.",
                            size = 14.sp,
                            color = Cx.SecondaryLabel,
                            maxLines = 3,
                        )
                    }
                }
            },
        )
        if (confirmClear) {
            ConfirmDialog(
                title = "¿Borrar todas las descargas?",
                message = "Se ${if (state.tracks.size == 1) "eliminará" else "eliminarán"} ${com.convx.music.desktop.songs(state.tracks.size)} (${formatBytes(state.totalBytes)}) de este PC y se cancelarán las descargas en curso.",
                confirmLabel = "Borrar",
                onConfirm = {
                    downloads.removeAll()
                    confirmClear = false
                },
                onDismiss = { confirmClear = false },
            )
        }
    }
}

@Composable
private fun ActiveDownloadRow(
    title: String,
    artist: String,
    artwork: String?,
    status: DownloadStatus,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(5.dp)).background(Cx.CardSecondary)) {
            RemoteArtwork(artwork, Modifier.size(38.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CxText(title, size = 13.sp, weight = FontWeight.Medium)
            when (status) {
                is DownloadStatus.Downloading -> ProgressLine(status.progress)
                DownloadStatus.Queued -> CxText("En espera · $artist", size = 12.sp, color = Cx.SecondaryLabel)
                is DownloadStatus.Failed -> CxText(status.message, size = 12.sp, color = Cx.Accent)
            }
        }
        Spacer(Modifier.width(8.dp))
        if (status is DownloadStatus.Failed) {
            IconButton("arrow.clockwise", onRetry, size = 30.dp, iconSize = 12.dp, tint = Cx.Accent)
        }
        IconButton("xmark", onCancel, size = 30.dp, iconSize = 11.dp, tint = Cx.SecondaryLabel)
    }
}

@Composable
private fun ProgressLine(progress: Float?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val shape = RoundedCornerShape(50)
        Box(Modifier.weight(1f).height(4.dp).clip(shape).background(Cx.Fill, shape)) {
            Box(Modifier.fillMaxWidth(progress ?: 0.02f).height(4.dp).clip(shape).background(Cx.Accent, shape))
        }
        CxText(progress?.let { "${(it * 100).toInt()}%" } ?: "…", size = 11.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(44.dp).padding(start = 8.dp))
    }
}

internal fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) String.format(java.util.Locale.forLanguageTag("es"), "%.1f GB", mb / 1024)
    else String.format(java.util.Locale.forLanguageTag("es"), "%.0f MB", mb)
}

private fun openFolder(folder: java.io.File) {
    runCatching {
        folder.mkdirs()
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(folder)
    }
}
