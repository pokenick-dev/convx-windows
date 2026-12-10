package com.convx.music.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.desktop.ui.CxText
import com.convx.music.desktop.ui.IconButton
import com.convx.music.desktop.ui.cxClickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.convx.music.lyrics.LyricsQuery
import com.convx.music.lyrics.data.desktopLyricsSources
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.presentation.LyricsStateHolder
import com.convx.music.playback.presentation.LyricsStrings
import com.convx.music.playback.presentation.PlaybackLyrics
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.swing.Swing
import org.koin.compose.koinInject

/**
 * Lyrics panel for the full player. Lookups start only while the panel is visible,
 * and the holder's cache keeps reopening the same track free.
 */
@Composable
fun rememberDesktopLyricsContent(
    playback: PlaybackSnapshot,
    controller: PlaybackController,
): @Composable (Modifier) -> Unit {
    val innertube: InnertubeRepository = koinInject()
    val holder = remember(innertube) {
        LyricsStateHolder(desktopLyricsSources(innertube), dispatcher = kotlinx.coroutines.Dispatchers.Swing)
    }
    DisposableEffect(holder) { onDispose { holder.close() } }
    val latestPlayback by rememberUpdatedState(playback)
    val settingsHolder: com.convx.music.playback.presentation.PlaybackSettingsStateHolder = koinInject()

    return remember(holder, controller) {
        val content: @Composable (Modifier) -> Unit = { modifier ->
            val track = latestPlayback.track
            // Providers match on duration: look up again once the stream reports it.
            val durationKnown = latestPlayback.durationMs != null
            LaunchedEffect(track?.id, durationKnown) {
                holder.load(
                    track?.let {
                        LyricsQuery(
                            id = it.id,
                            title = it.title,
                            artist = it.artists.firstOrNull().orEmpty(),
                            durationMs = latestPlayback.durationMs ?: 0L,
                        )
                    },
                )
            }
            // Must read Compose state: PlaybackLyrics derives the active line with derivedStateOf,
            // which never re-evaluates for a plain StateFlow.value read.
            val snapshotState = controller.playbackSnapshot.collectAsState()
            // The word sweep is drawn from positionMs(); a per-frame state read makes it redraw every
            // frame instead of only when the controller publishes (every 250 ms), which looked jerky.
            val frameTick = remember { mutableLongStateOf(0L) }
            val playing = snapshotState.value.isPlaying
            LaunchedEffect(playing) {
                while (playing) withFrameMillis { frameTick.longValue = it }
            }
            val clock = remember { SmoothPlaybackClock() }
            // Positive offset = lyrics earlier (for lyrics that lag behind the audio).
            val offsetState = settingsHolder.state.collectAsState()
            val positionMs = remember(snapshotState, clock) {
                {
                    frameTick.longValue
                    clock.position(snapshotState.value) + offsetState.value.lyricsOffsetMs
                }
            }
            val hoverSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            val hovered by hoverSource.collectIsHoveredAsState()
            // The pill gets its own row above the lyrics: on top of them it hid the first line.
            androidx.compose.foundation.layout.Column(modifier.hoverable(hoverSource)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(36.dp)) {
                    LyricsOffsetControl(
                        offsetMs = offsetState.value.lyricsOffsetMs,
                        visible = hovered || offsetState.value.lyricsOffsetMs != 0L,
                        onChange = settingsHolder::setLyricsOffset,
                        modifier = Modifier.align(androidx.compose.ui.Alignment.CenterEnd),
                    )
                }
                PlaybackLyrics(
                    stateHolder = holder,
                    positionMs = positionMs,
                    onSeek = controller::seekTo,
                    offsetMs = offsetState.value.lyricsOffsetMs,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    strings = LyricsStrings(
                        unavailable = "No hay letra disponible para esta canción.",
                        backToCurrentLine = "Volver a la línea actual",
                        refresh = "Buscar la letra de nuevo",
                    ),
                )
            }
        }
        content
    }
}

/**
 * The controller publishes every 250 ms; extrapolate in between with the wall clock, and never step
 * backwards for small corrections (a seek, i.e. a larger jump, still moves back immediately).
 */
private class SmoothPlaybackClock {
    private var lastSnapshot: PlaybackSnapshot? = null
    private var lastSnapshotAtMs = 0L
    private var lastReturned = 0L
    private var lastTrackId: String? = null

    fun position(snapshot: PlaybackSnapshot): Long {
        val now = System.currentTimeMillis()
        if (snapshot !== lastSnapshot) {
            lastSnapshot = snapshot
            lastSnapshotAtMs = now
        }
        val raw = if (!snapshot.isPlaying || snapshot.phase != PlaybackPhase.READY) {
            snapshot.positionMs
        } else {
            val elapsed = (now - lastSnapshotAtMs).coerceIn(0L, MAX_EXTRAPOLATION_MS)
            val position = snapshot.positionMs + elapsed
            snapshot.durationMs?.let { position.coerceAtMost(it) } ?: position
        }
        val trackId = snapshot.track?.id
        val smoothed = if (trackId == lastTrackId && raw < lastReturned && lastReturned - raw < BACKSTEP_TOLERANCE_MS) {
            lastReturned
        } else {
            raw
        }
        lastTrackId = trackId
        lastReturned = smoothed
        return smoothed
    }

    private companion object {
        const val MAX_EXTRAPOLATION_MS = 400L
        const val BACKSTEP_TOLERANCE_MS = 400L
    }
}

/**
 * "− +0,25 s +" pill to shift the lyrics against the audio in 250 ms steps; clicking the value resets it.
 * Stays visible while an offset is set, otherwise only on hover.
 */
@Composable
private fun LyricsOffsetControl(offsetMs: Long, visible: Boolean, onChange: (Long) -> Unit, modifier: Modifier) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
        modifier = modifier,
    ) {
        val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
        androidx.compose.foundation.layout.Row(
            Modifier.background(androidx.compose.ui.graphics.Color(0xE62C2C30), shape).padding(horizontal = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            IconButton("minus", { onChange(offsetMs - OFFSET_STEP_MS) }, size = 30.dp, iconSize = 11.dp)
            val label = (if (offsetMs > 0) "+" else "") +
                String.format(java.util.Locale.forLanguageTag("es"), "%.2f s", offsetMs / 1_000.0)
            CxText(
                label,
                size = 12.sp,
                modifier = Modifier.cxClickable { onChange(0L) }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
            IconButton("plus", { onChange(offsetMs + OFFSET_STEP_MS) }, size = 30.dp, iconSize = 11.dp)
        }
    }
}

private const val OFFSET_STEP_MS = 250L
