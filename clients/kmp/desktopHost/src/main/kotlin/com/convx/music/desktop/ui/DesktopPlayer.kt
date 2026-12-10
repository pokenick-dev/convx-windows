package com.convx.music.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.catalog.presentation.RemoteArtwork
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackQueueSnapshot
import com.convx.music.playback.PlaybackRepeatMode
import com.convx.music.playback.PlaybackSnapshot
import kotlin.math.roundToLong

val PlayerBarHeight = 76.dp

/**
 * The Android client's floating mini player, widened into a desktop transport bar:
 * track on the left, transport + scrubber in the middle, queue/volume/timer on the right.
 */
@Composable
fun DesktopPlayerBar(
    playback: PlaybackSnapshot,
    controller: PlaybackController,
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    queueOpen: Boolean,
    onToggleQueue: () -> Unit,
    sleepTimerActive: Boolean,
    onSleepTimer: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shows the shared "Me gusta" heart for the current track. */
    showLike: Boolean = false,
    /** The current track's artists as links; plain names when null. */
    artistNames: List<NameLink>? = null,
    /** Right-click menu of the current track (artwork and title); none when null. */
    trackMenu: (() -> List<androidx.compose.foundation.ContextMenuItem>)? = null,
) {
    val track = playback.track ?: return
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .height(PlayerBarHeight)
            .shadow(18.dp, shape)
            .clip(shape)
            .background(Color(0xFA1C1C1E), shape)
            .border(0.5.dp, Color.White.copy(alpha = 0.12f), shape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track
        Box(Modifier.weight(1f).fillMaxHeight()) {
        androidx.compose.foundation.ContextMenuArea(items = { trackMenu?.invoke().orEmpty() }, enabled = trackMenu != null) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Cx.CardSecondary)
                    .cxClickable(shape = RoundedCornerShape(8.dp), hoverColor = Color.Transparent, onClick = onExpand),
            ) {
                RemoteArtwork(track.artworkUrl, Modifier.fillMaxSize())
            }
            // The title opens the full player; each artist is its own link (so they don't share one target).
            Column(
                Modifier.padding(start = 12.dp).weight(1f, fill = false).padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                CxText(
                    track.title,
                    size = 14.sp,
                    weight = FontWeight.SemiBold,
                    modifier = Modifier.cxClickable(shape = RoundedCornerShape(4.dp), hoverColor = Color.Transparent, onClick = onExpand),
                )
                when {
                    playback.errorMessage != null -> CxText(playback.errorMessage.orEmpty(), size = 12.sp, color = Cx.Accent)
                    artistNames != null -> LinkedNames(artistNames, size = 12.sp)
                    else -> CxText(track.artists.joinToString(), size = 12.sp, color = Cx.SecondaryLabel)
                }
            }
            if (showLike) {
                LikeHeart(
                    com.convx.music.catalog.CatalogId(track.providerId, track.id),
                    modifier = Modifier.padding(start = 6.dp),
                    size = 32.dp,
                    iconSize = 15.dp,
                    idleTint = Cx.SecondaryLabel,
                )
            }
        }
        }
        }

        // Transport
        Column(
            Modifier.weight(1.25f).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconButton(
                    "shuffle", controller::toggleShuffle, size = 32.dp, iconSize = 14.dp,
                    tint = if (playback.shuffleEnabled) Cx.Accent else Cx.SecondaryLabel,
                )
                IconButton("backward.fill", { controller.requestSkip(forward = false) }, size = 36.dp, iconSize = 18.dp)
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(Color.White)
                        .cxClickable(shape = CircleShape, hoverColor = Color.Black.copy(alpha = 0.08f), onClick = controller::togglePlayPause),
                    contentAlignment = Alignment.Center,
                ) {
                    val buffering = playback.phase == PlaybackPhase.BUFFERING && playback.playWhenReady
                    SfIcon(
                        if (playback.isPlaying || buffering) "pause.fill" else "play.fill",
                        17.dp, Color(0xFF17171B), SfWeight.Bold,
                    )
                }
                IconButton("forward.fill", { controller.requestSkip(forward = true) }, size = 36.dp, iconSize = 18.dp, enabled = playback.canSkipNext || playback.mediaItemCount > 0)
                IconButton(
                    if (playback.repeatMode == PlaybackRepeatMode.ONE) "repeat.1" else "repeat",
                    controller::cycleRepeatMode, size = 32.dp, iconSize = 14.dp,
                    tint = if (playback.repeatMode != PlaybackRepeatMode.OFF) Cx.Accent else Cx.SecondaryLabel,
                )
            }
            SeekRow(playback, controller)
        }

        // Extras
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton("moon.fill", onSleepTimer, size = 32.dp, iconSize = 14.dp, tint = if (sleepTimerActive) Cx.Accent else Cx.SecondaryLabel)
            IconButton("list.bullet", onToggleQueue, size = 32.dp, iconSize = 15.dp, tint = if (queueOpen) Cx.Accent else Cx.SecondaryLabel)
            Spacer(Modifier.width(6.dp))
            var lastVolume by remember { mutableFloatStateOf(1f) }
            IconButton(
                when {
                    volume <= 0.001f -> "speaker.slash.fill"
                    volume < 0.34f -> "speaker.fill"
                    volume < 0.67f -> "speaker.wave.1.fill"
                    else -> "speaker.wave.2.fill"
                },
                {
                    if (volume > 0.001f) { lastVolume = volume; onVolumeChange(0f) } else onVolumeChange(lastVolume.coerceAtLeast(0.1f))
                },
                size = 30.dp, iconSize = 14.dp, tint = Cx.SecondaryLabel,
            )
            ThinSlider(
                value = volume,
                onValueChange = onVolumeChange,
                onValueChangeFinished = {},
                modifier = Modifier.width(96.dp).height(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            IconButton("arrow.up.left.and.arrow.down.right", onExpand, size = 30.dp, iconSize = 13.dp, tint = Cx.SecondaryLabel)
        }
    }
}

@Composable
private fun SeekRow(playback: PlaybackSnapshot, controller: PlaybackController) {
    val duration = (playback.durationMs ?: 0L).coerceAtLeast(0L)
    var scrubbing by remember(playback.track?.id) { mutableStateOf(false) }
    var scrubFraction by remember(playback.track?.id) { mutableFloatStateOf(0f) }
    val fraction = if (scrubbing) scrubFraction
        else if (duration > 0) (playback.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
        CxText(formatDuration((fraction * duration).toLong()).ifEmpty { "0:00" }, size = 11.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(44.dp))
        ThinSlider(
            value = fraction,
            enabled = duration > 0,
            onValueChange = { scrubbing = true; scrubFraction = it },
            onValueChangeFinished = {
                if (scrubbing) controller.seekTo((scrubFraction * duration).roundToLong())
                scrubbing = false
            },
            modifier = Modifier.weight(1f).height(18.dp),
        )
        CxText(
            if (duration > 0) "-" + formatDuration((duration - (fraction * duration).toLong()).coerceAtLeast(0L)).ifEmpty { "0:00" } else "",
            size = 11.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(44.dp).padding(start = 8.dp),
        )
    }
}

/** Desktop-style thin slider: 3dp track, the knob only shows while hovered or dragged. */
@Composable
fun ThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = Color.White.copy(alpha = 0.85f),
    trackColor: Color = Color.White.copy(alpha = 0.18f),
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val emit: (Float) -> Unit = { x -> if (size.width > 0) onValueChange((x / size.width).coerceIn(0f, 1f)) }
    Canvas(
        modifier
            .onSizeChanged { size = it }
            .hoverable(interaction, enabled)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .pointerInput(enabled, size) {
                if (enabled) detectTapGestures { emit(it.x); onValueChangeFinished() }
            }
            .pointerInput(enabled, size) {
                if (enabled) detectDragGestures(
                    onDragStart = { dragging = true; emit(it.x) },
                    onDrag = { change, _ -> change.consume(); emit(change.position.x) },
                    onDragEnd = { dragging = false; onValueChangeFinished() },
                    onDragCancel = { dragging = false; onValueChangeFinished() },
                )
            },
    ) {
        val y = center.y
        val active = hovered || dragging
        val stroke = (if (active) 4.dp else 3.dp).toPx()
        val x = this.size.width * value.coerceIn(0f, 1f)
        drawLine(trackColor, Offset(0f, y), Offset(this.size.width, y), stroke, StrokeCap.Round)
        drawLine(if (active) Cx.Accent else activeColor, Offset(0f, y), Offset(x, y), stroke, StrokeCap.Round)
        if (active && enabled) drawCircle(Color.White, 6.dp.toPx(), Offset(x, y))
    }
}

/** "Up Next" as a docked side panel: the desktop counterpart of the phone queue sheet. */
@Composable
fun QueuePanel(
    queue: PlaybackQueueSnapshot,
    controller: PlaybackController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Artist links of a queued track; plain names when null or when it returns null. */
    artistLinksFor: ((com.convx.music.playback.PlaybackQueueEntry) -> List<NameLink>?)? = null,
    /** Right-click menu of a queued track (index, entry); none when null. */
    entryMenu: ((Int, com.convx.music.playback.PlaybackQueueEntry) -> List<androidx.compose.foundation.ContextMenuItem>)? = null,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(queue.currentIndex) {
        if (queue.currentIndex in queue.entries.indices) listState.animateScrollToItem(queue.currentIndex)
    }
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .shadow(10.dp, shape)
            .clip(shape)
            .background(Cx.SidePanel, shape)
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), shape),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CxText("A continuación", size = 20.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (queue.entries.size > queue.currentIndex + 1) {
                CxText(
                    "Borrar",
                    size = 13.sp,
                    weight = FontWeight.SemiBold,
                    color = Cx.Accent,
                    modifier = Modifier.cxClickable(onClick = controller::removeQueueItemsAfterCurrent).padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            IconButton("xmark", onClose, size = 32.dp, iconSize = 13.dp, tint = Cx.SecondaryLabel)
        }
        if (queue.entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CxText("La cola está vacía", size = 14.sp, color = Cx.SecondaryLabel)
            }
        } else {
            LazyColumn(state = listState, contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
                itemsIndexed(queue.entries, key = { index, entry -> "${entry.id}:$index" }) { index, entry ->
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val current = index == queue.currentIndex
                    val past = queue.currentIndex >= 0 && index < queue.currentIndex
                    androidx.compose.foundation.ContextMenuArea(
                        items = { entryMenu?.invoke(index, entry).orEmpty() },
                        enabled = entryMenu != null,
                    ) {
                    Row(
                        Modifier.fillMaxWidth().height(58.dp)
                            .hoverable(interaction)
                            .cxClickable(onClick = { controller.playQueueItem(index) })
                            .background(if (current) Color.White.copy(alpha = 0.07f) else Color.Transparent, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(5.dp)).background(Cx.CardSecondary)) {
                            RemoteArtwork(entry.artworkUrl, Modifier.fillMaxSize())
                            if (current) {
                                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                    SfIcon("speaker.wave.2.fill", 13.dp, Color.White)
                                }
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            CxText(
                                entry.title,
                                size = 13.sp,
                                weight = FontWeight.Medium,
                                color = when { current -> Cx.Accent; past -> Cx.SecondaryLabel; else -> Cx.Label },
                            )
                            val links = artistLinksFor?.invoke(entry)
                            if (links != null) LinkedNames(links, size = 12.sp)
                            else CxText(entry.artists.joinToString(), size = 12.sp, color = Cx.SecondaryLabel)
                        }
                        if (hovered) {
                            IconButton("chevron.up", { controller.moveQueueItem(index, index - 1) }, size = 26.dp, iconSize = 11.dp, tint = Cx.SecondaryLabel, enabled = index > 0)
                            IconButton("chevron.down", { controller.moveQueueItem(index, index + 1) }, size = 26.dp, iconSize = 11.dp, tint = Cx.SecondaryLabel, enabled = index < queue.entries.lastIndex)
                            IconButton("minus.circle", { controller.removeQueueItem(index) }, size = 26.dp, iconSize = 13.dp, tint = Cx.Accent, enabled = !current)
                        } else {
                            CxText(formatDuration(entry.durationMs), size = 12.sp, color = Cx.SecondaryLabel)
                        }
                    }
                    }
                }
            }
        }
    }
}
