package com.convx.music.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.desktop.ui.Cx
import com.convx.music.desktop.ui.CxText
import com.convx.music.desktop.ui.IconButton
import com.convx.music.desktop.ui.PillButton
import com.convx.music.desktop.ui.SfIcon
import com.convx.music.desktop.ui.cxClickable
import com.convx.music.playback.PlaybackSleepTimer
import com.convx.music.playback.PlaybackSnapshot
import kotlinx.coroutines.delay

private val Presets = listOf(15, 30, 45, 60, 90, 120)

/** Windows-style sleep timer: a centred card like the app's other dialogs, one click per duration. */
@Composable
fun DesktopSleepTimerDialog(
    timer: PlaybackSleepTimer,
    playback: PlaybackSnapshot,
    onDismiss: () -> Unit,
) {
    val state by timer.state.collectAsState()
    var remainingMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state) {
        while (state.isActive && !state.pauseWhenTrackEnds) {
            remainingMs = timer.remainingMillis() ?: 0L
            delay(1_000L)
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .focusRequester(focus)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { onDismiss(); true } else false
            }
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.width(400.dp)
                .shadow(24.dp, shape).clip(shape).background(Cx.Card, shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Cx.Accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    SfIcon("moon.fill", 16.dp, Cx.Accent, SfWeight.Bold)
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    CxText("Temporizador", size = 18.sp, weight = FontWeight.Bold)
                    CxText("Pausa la música automáticamente", size = 13.sp, color = Cx.SecondaryLabel)
                }
                IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
            }

            if (state.isActive) {
                val cardShape = RoundedCornerShape(12.dp)
                Row(
                    Modifier.fillMaxWidth().clip(cardShape).background(Cx.Fill, cardShape).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        CxText("Activo", size = 12.sp, weight = FontWeight.SemiBold, color = Cx.Accent)
                        CxText(
                            if (state.pauseWhenTrackEnds) "Al terminar esta canción" else "Se pausará en ${formatRemaining(remainingMs)}",
                            size = 15.sp,
                            weight = FontWeight.SemiBold,
                        )
                    }
                    PillButton("Cancelar", null, { timer.clear() }, filled = false)
                }
            }

            CxText("Pausar después de", size = 13.sp, weight = FontWeight.SemiBold, color = Cx.SecondaryLabel)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Presets.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { minutes ->
                            DurationOption(
                                label = if (minutes < 60) "$minutes min" else if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60} min",
                                modifier = Modifier.weight(1f),
                            ) {
                                timer.start(minutes)
                                onDismiss()
                            }
                        }
                    }
                }
            }

            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Cx.Separator))
            Row(
                Modifier.fillMaxWidth()
                    .cxClickable(enabled = playback.track != null) {
                        timer.start(-1)
                        onDismiss()
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SfIcon("music.note", 16.dp, if (playback.track != null) Cx.Label else Cx.TertiaryLabel)
                Spacer(Modifier.width(12.dp))
                CxText(
                    "Al terminar esta canción",
                    size = 14.sp,
                    color = if (playback.track != null) Cx.Label else Cx.TertiaryLabel,
                    modifier = Modifier.weight(1f),
                )
                SfIcon("chevron.right", 12.dp, Cx.TertiaryLabel)
            }
        }
    }
}

@Composable
private fun DurationOption(label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.height(40.dp)
            .clip(shape)
            .background(Cx.CardSecondary, shape)
            .cxClickable(shape = shape, hoverColor = Cx.Accent.copy(alpha = 0.22f), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CxText(label, size = 14.sp, weight = FontWeight.SemiBold)
    }
}

private fun formatRemaining(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    else "$minutes:${seconds.toString().padStart(2, '0')}"
}
