package com.convx.music.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogEntry

/**
 * "⋯" button that opens the same context menu as a right click (same look and items), for places
 * where a right click is not discoverable, like the full player.
 */
@Composable
fun MoreMenuButton(
    items: () -> List<ContextMenuItem>,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    tint: Color = Color.White,
) {
    val state = remember { ContextMenuState() }
    val heightPx = with(LocalDensity.current) { size.toPx() }
    ContextMenuArea(items = items, state = state) {
        IconButton(
            "ellipsis",
            { state.status = ContextMenuState.Status.Open(Rect(Offset(0f, heightPx), 0f)) },
            modifier = modifier,
            size = size,
            iconSize = iconSize,
            tint = tint,
        )
    }
}

/** Track details, in the same card as the app's other dialogs. */
@Composable
fun TrackDetailsDialog(track: CatalogEntry.Track, onCopyLink: () -> Unit, onDismiss: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.width(440.dp)
                .shadow(24.dp, shape).clip(shape).background(Cx.Card, shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(Cx.CardSecondary)) {
                    com.convx.music.catalog.presentation.RemoteArtwork(track.artworkUrls.firstOrNull(), Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    CxText(track.title, size = 17.sp, weight = FontWeight.Bold, maxLines = 2)
                    CxText(track.artists.joinToString { it.name }, size = 13.sp, color = Cx.SecondaryLabel)
                }
                IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).size(0.dp))
            DetailRow("Álbum", track.album?.title)
            DetailRow("Duración", formatDuration(track.durationMillis).ifEmpty { null })
            DetailRow("Contenido explícito", if (track.isExplicit) "Sí" else "No")
            DetailRow("Tipo", if (track.isVideo) "Vídeo musical" else "Canción")
            DetailRow("ID", track.id.value)
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton("Copiar enlace", "link", onCopyLink, filled = false)
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth()) {
        CxText(label, size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(150.dp))
        CxText(value, size = 13.sp, maxLines = 2, modifier = Modifier.weight(1f))
    }
}

/** Card dialog shell shared by the small dialogs below (scrim click and Esc-free close via the ✕). */
@Composable
internal fun DialogCard(onDismiss: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.width(400.dp)
                .shadow(24.dp, shape).clip(shape).background(Cx.Card, shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/** Asks for a short text (e.g. a playlist name). Enter confirms. */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    DialogCard(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CxText(title, size = 18.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
        }
        val fieldShape = RoundedCornerShape(10.dp)
        Box(
            Modifier.fillMaxWidth().clip(fieldShape).background(Cx.Fill, fieldShape).padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = cxStyle(15.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Cx.Accent),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                    if (text.text.isNotBlank()) onConfirm(text.text)
                }),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            PillButton("Cancelar", null, onDismiss, filled = false)
            PillButton(confirmLabel, null, { onConfirm(text.text) }, filled = true, enabled = text.text.isNotBlank())
        }
    }
}

/** Yes/no confirmation; [destructive] tints the confirm action as a warning. */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogCard(onDismiss) {
        CxText(title, size = 18.sp, weight = FontWeight.Bold)
        CxText(message, size = 14.sp, color = Cx.SecondaryLabel, maxLines = 4, lineHeight = 20.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            PillButton("Cancelar", null, onDismiss, filled = false)
            PillButton(confirmLabel, null, onConfirm, filled = true)
        }
    }
}
