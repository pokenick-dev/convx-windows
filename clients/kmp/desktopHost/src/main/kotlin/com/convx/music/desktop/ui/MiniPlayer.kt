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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.input.key.key
import androidx.compose.ui.window.DialogWindow
import com.composables.sfsymbols.SfWeight
import com.convx.music.catalog.presentation.RemoteArtwork
import com.convx.music.desktop.DesktopBackground
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.presentation.PlaybackSettingsStateHolder
import java.awt.Dialog
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

private const val PANEL_WIDTH = 340
private const val PANEL_HEIGHT = 196

/**
 * Convx in the notification area while it plays in the background: a click on the icon opens a small player
 * above the clock (song, previous / play / next, volume, open, quit); a double click brings the window back.
 */
@Composable
internal fun BackgroundTray(
    background: DesktopBackground,
    controller: PlaybackController,
    settings: PlaybackSettingsStateHolder,
    onOpen: () -> Unit,
    onQuit: () -> Unit,
) {
    if (!background.trayAvailable) return
    val playback by controller.playbackSnapshot.collectAsState()
    val volume = settings.state.collectAsState().value.volume
    var panelOpen by remember { mutableStateOf(false) }
    // The click on the icon that closes the panel (by taking the focus) must not reopen it right away.
    var closedAt by remember { mutableLongStateOf(0L) }
    val currentOnOpen by rememberUpdatedState(onOpen)

    val tray = remember {
        val image = Thread.currentThread().contextClassLoader.getResourceAsStream("convx.png")?.use { javax.imageio.ImageIO.read(it) }
            ?: java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        TrayIcon(image, "Convx").apply { isImageAutoSize = true }
    }
    DisposableEffect(tray) {
        val listener = object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                java.awt.EventQueue.invokeLater {
                    if (event.button == MouseEvent.BUTTON1 && event.clickCount >= 2) {
                        panelOpen = false
                        currentOnOpen()
                    } else if (System.currentTimeMillis() - closedAt > 400) {
                        panelOpen = !panelOpen
                    }
                }
            }
        }
        tray.addMouseListener(listener)
        runCatching { SystemTray.getSystemTray().add(tray) }.onFailure { System.err.println("[background] no tray icon: $it") }
        onDispose {
            tray.removeMouseListener(listener)
            runCatching { SystemTray.getSystemTray().remove(tray) }
        }
    }
    LaunchedEffect(playback.track?.title, playback.track?.artists) {
        val track = playback.track
        // Windows cuts tooltips at 127 characters.
        tray.toolTip = (if (track == null) "Convx" else "${track.title} · ${track.artists.joinToString(", ")}").take(120)
    }
    LaunchedEffect(background) {
        background.hidden.collect {
            if (background.takeHint()) {
                tray.displayMessage(
                    "Convx sigue sonando",
                    "Lo tienes junto al reloj: haz clic en el icono para controlar la música o salir.",
                    TrayIcon.MessageType.NONE,
                )
            }
        }
    }

    DialogWindow(
        visible = panelOpen,
        onPreviewKeyEvent = { event ->
            if (event.key == androidx.compose.ui.input.key.Key.Escape) { panelOpen = false; true } else false
        },
        create = {
            ComposeDialog(null as java.awt.Window?, Dialog.ModalityType.MODELESS).apply {
                title = "Convx"
                isUndecorated = true
                isResizable = false
                isAlwaysOnTop = true
                // No taskbar button for the panel.
                type = java.awt.Window.Type.UTILITY
                this.background = java.awt.Color(0x1C, 0x1C, 0x1E)
                setSize(PANEL_WIDTH, PANEL_HEIGHT)
                addWindowFocusListener(object : WindowAdapter() {
                    override fun windowLostFocus(e: WindowEvent) {
                        closedAt = System.currentTimeMillis()
                        panelOpen = false
                    }
                })
            }
        },
        dispose = { it.dispose() },
    ) {
        LaunchedEffect(panelOpen) {
            if (!panelOpen) return@LaunchedEffect
            // Above the clock: bottom right of the work area (the screen minus the taskbar).
            val area = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            window.setLocation(area.x + area.width - PANEL_WIDTH - 12, area.y + area.height - PANEL_HEIGHT - 12)
            applyPanelChrome(window)
            window.toFront()
            window.requestFocus()
        }
        ConvxDesktopTheme {
            MiniPlayerPanel(
                playback = playback,
                volume = volume,
                onPrevious = { controller.requestSkip(forward = false) },
                onPlayPause = controller::togglePlayPause,
                onNext = { controller.requestSkip(forward = true) },
                onVolumeChange = settings::setVolume,
                onOpen = { panelOpen = false; onOpen() },
                onQuit = { panelOpen = false; onQuit() },
            )
        }
    }
}

/** The mini player itself (also rendered by tests). */
@Composable
internal fun MiniPlayerPanel(
    playback: PlaybackSnapshot,
    volume: Float,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onOpen: () -> Unit,
    onQuit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = playback.track
    Column(
        modifier.fillMaxSize().background(Color(0xFF1C1C1E)).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Cx.Fill), contentAlignment = Alignment.Center) {
                if (track?.artworkUrl != null) RemoteArtwork(track.artworkUrl, Modifier.fillMaxSize())
                else SfIcon("music.note", 20.dp, Cx.SecondaryLabel)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                CxText(track?.title ?: "Nada sonando", size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.testTag("mini:title"))
                CxText(
                    track?.artists?.joinToString(", ") ?: "Elige algo en Convx",
                    size = 12.sp, color = Cx.SecondaryLabel, maxLines = 1,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton("backward.fill", onPrevious, size = 36.dp, iconSize = 17.dp, enabled = track != null)
            Spacer(Modifier.width(14.dp))
            val buffering = playback.phase == PlaybackPhase.BUFFERING && playback.playWhenReady
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(if (track != null) Color.White else Cx.Fill)
                    .cxClickable(enabled = track != null, shape = CircleShape, hoverColor = Color.Black.copy(alpha = 0.08f), onClick = onPlayPause)
                    .testTag("mini:playpause"),
                contentAlignment = Alignment.Center,
            ) {
                SfIcon(if (playback.isPlaying || buffering) "pause.fill" else "play.fill", 17.dp, Color(0xFF17171B), SfWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            IconButton("forward.fill", onNext, size = 36.dp, iconSize = 17.dp, enabled = track != null)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            var lastVolume by remember { mutableFloatStateOf(1f) }
            IconButton(
                when {
                    volume <= 0.001f -> "speaker.slash.fill"
                    volume < 0.34f -> "speaker.fill"
                    volume < 0.67f -> "speaker.wave.1.fill"
                    else -> "speaker.wave.2.fill"
                },
                { if (volume > 0.001f) { lastVolume = volume; onVolumeChange(0f) } else onVolumeChange(lastVolume.coerceAtLeast(0.1f)) },
                size = 28.dp, iconSize = 13.dp, tint = Cx.SecondaryLabel,
            )
            ThinSlider(volume, onVolumeChange, {}, Modifier.weight(1f).height(20.dp).testTag("mini:volume"))
            Spacer(Modifier.width(6.dp))
            CxText("${(volume * 100).toInt()}%", size = 11.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(34.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelButton("Abrir Convx", "macwindow", onOpen, Modifier.weight(1f))
            PanelButton("Salir", "power", onQuit, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PanelButton(label: String, icon: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).background(Cx.Fill).cxClickable(onClick = onClick).testTag("mini:$label"),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(icon, 13.dp, Cx.SecondaryLabel)
        Spacer(Modifier.width(6.dp))
        CxText(label, size = 12.sp)
    }
}
