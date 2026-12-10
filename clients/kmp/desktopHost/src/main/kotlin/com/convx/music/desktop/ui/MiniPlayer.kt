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
import com.convx.music.desktop.DesktopSmoke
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
/** Right after opening, a lost focus is Windows moving it around (not the user leaving): keep the panel. */
private const val FOCUS_GRACE_MS = 1_000L

/**
 * Tells the clicks on the notification-area icon apart: a single click waits for the double-click time before
 * acting (so a double click never flashes the panel first), a double click acts at once. Windows can report one
 * double click twice (mouse event and action event); the second report is ignored.
 */
internal class TrayClickRouter(
    private val doubleClickMs: Long,
    private val now: () -> Long,
    private val schedule: (delayMs: Long, action: () -> Unit) -> (() -> Unit),
    private val onSingle: () -> Unit,
    private val onDouble: () -> Unit,
) {
    private var cancelPending: (() -> Unit)? = null
    private var lastDoubleAt = Long.MIN_VALUE / 2

    fun click(count: Int) {
        if (count >= 2) return doubleClick()
        cancelPending?.invoke()
        cancelPending = schedule(doubleClickMs) {
            cancelPending = null
            onSingle()
        }
    }

    fun doubleClick() {
        cancelPending?.invoke()
        cancelPending = null
        val time = now()
        if (time - lastDoubleAt < doubleClickMs) return
        lastDoubleAt = time
        onDouble()
    }
}

/**
 * Convx in the notification area while it plays: a click on the icon opens a small player above the clock
 * (song, previous / play / next, volume, open, quit), a double click opens the window, and a right click shows
 * the usual menu. Works the same with the icon on the taskbar or inside its "^" overflow.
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
    // When the panel was shown and last lost the focus (clicking the icon again closes it through the focus).
    var openedAt by remember { mutableLongStateOf(0L) }
    var closedAt by remember { mutableLongStateOf(0L) }
    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentOnQuit by rememberUpdatedState(onQuit)
    val currentController by rememberUpdatedState(controller)

    val tray = remember {
        val image = Thread.currentThread().contextClassLoader.getResourceAsStream("convx.png")?.use { javax.imageio.ImageIO.read(it) }
            ?: java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        TrayIcon(image, "Convx").apply { isImageAutoSize = true }
    }
    // Right-click menu (native Windows menu).
    val menu = remember {
        TrayMenu(
            onPlayPause = { currentController.togglePlayPause() },
            onNext = { currentController.requestSkip(forward = true) },
            onPrevious = { currentController.requestSkip(forward = false) },
            onOpen = { panelOpen = false; currentOnOpen() },
            onQuit = { panelOpen = false; currentOnQuit() },
        )
    }
    LaunchedEffect(playback.track != null, playback.isPlaying || (playback.phase == PlaybackPhase.BUFFERING && playback.playWhenReady)) {
        menu.update(hasTrack = playback.track != null, playing = playback.isPlaying || (playback.phase == PlaybackPhase.BUFFERING && playback.playWhenReady))
    }
    DisposableEffect(tray) {
        val doubleClickMs = ((java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("awt.multiClickInterval") as? Int) ?: 500)
            .toLong().coerceIn(200L, 700L)
        var wasOpenAtClick = false
        val router = TrayClickRouter(
            doubleClickMs = doubleClickMs,
            now = System::currentTimeMillis,
            schedule = { delayMs, action ->
                val timer = javax.swing.Timer(delayMs.toInt()) { action() }.apply { isRepeats = false; start() }
                ({ timer.stop() })
            },
            onSingle = {
                // A click on the icon while the panel is open closes it (it already closed when the icon took the focus).
                if (wasOpenAtClick) panelOpen = false else panelOpen = true
            },
            onDouble = {
                panelOpen = false
                currentOnOpen()
            },
        )
        val mouse = object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.button == MouseEvent.BUTTON1) {
                    java.awt.EventQueue.invokeLater { wasOpenAtClick = panelOpen || System.currentTimeMillis() - closedAt < 300 }
                }
            }

            override fun mouseClicked(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1) return
                java.awt.EventQueue.invokeLater { router.click(event.clickCount) }
            }
        }
        // Windows reports a double click on the icon as an action event.
        val action = java.awt.event.ActionListener { java.awt.EventQueue.invokeLater { router.doubleClick() } }
        tray.addMouseListener(mouse)
        tray.addActionListener(action)
        tray.popupMenu = menu.popup
        val added = runCatching { SystemTray.getSystemTray().add(tray) }.onFailure { System.err.println("[background] no tray icon: $it") }.isSuccess
        // Smoke test: the same events Windows sends for a click, a double click (two clicks + an action event) and
        // a menu choice.
        val smoke = listOf(
            DesktopSmoke.handle("tray-click") {
                wasOpenAtClick = panelOpen || System.currentTimeMillis() - closedAt < 300
                router.click(1)
            },
            DesktopSmoke.handle("tray-double") {
                wasOpenAtClick = panelOpen || System.currentTimeMillis() - closedAt < 300
                router.click(1)
                router.click(2)
                router.doubleClick()
            },
            DesktopSmoke.handle("tray-menu") { label -> menu.choose(label) },
            DesktopSmoke.report("tray") {
                mapOf("added" to added, "panelOpen" to panelOpen, "menu" to menu.items().map { (label, enabled) -> if (enabled) label else "($label)" })
            },
        )
        onDispose {
            smoke.forEach(AutoCloseable::close)
            tray.removeMouseListener(mouse)
            tray.removeActionListener(action)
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
                    "Lo tienes junto al reloj (o en la flecha ^): un clic abre el reproductor, doble clic la ventana y clic derecho más opciones.",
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
                title = "Convx: mini reproductor"
                isUndecorated = true
                isResizable = false
                isAlwaysOnTop = true
                // No taskbar button for the panel.
                type = java.awt.Window.Type.UTILITY
                this.background = java.awt.Color(0x1C, 0x1C, 0x1E)
                setSize(PANEL_WIDTH, PANEL_HEIGHT)
                addWindowFocusListener(object : WindowAdapter() {
                    override fun windowLostFocus(e: WindowEvent) {
                        val dialog = e.window
                        if (System.currentTimeMillis() - openedAt < FOCUS_GRACE_MS) {
                            // Just opened: Windows moved the focus (the "^" overflow closing, the taskbar taking the
                            // click). Take it back instead of closing.
                            javax.swing.Timer(120) { if (panelOpen) { dialog.toFront(); dialog.requestFocus() } }
                                .apply { isRepeats = false; start() }
                            return
                        }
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
            openedAt = System.currentTimeMillis()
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

/** The icon's right-click menu: play / pause, next, previous, open Convx, quit. */
internal class TrayMenu(
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpen: () -> Unit,
    onQuit: () -> Unit,
) {
    private val playPause = java.awt.MenuItem("Reproducir").apply { addActionListener { onPlayPause() } }
    private val next = java.awt.MenuItem("Siguiente").apply { addActionListener { onNext() } }
    private val previous = java.awt.MenuItem("Anterior").apply { addActionListener { onPrevious() } }
    val popup = java.awt.PopupMenu().apply {
        add(java.awt.MenuItem("Abrir Convx").apply { addActionListener { onOpen() } })
        addSeparator()
        add(playPause)
        add(next)
        add(previous)
        addSeparator()
        add(java.awt.MenuItem("Salir").apply { addActionListener { onQuit() } })
    }

    fun update(hasTrack: Boolean, playing: Boolean) {
        playPause.label = if (playing) "Pausar" else "Reproducir"
        playPause.isEnabled = hasTrack
        next.isEnabled = hasTrack
        previous.isEnabled = hasTrack
    }

    /** Labels and enabled state, in menu order (for tests). */
    internal fun items(): List<Pair<String, Boolean>> =
        (0 until popup.itemCount).map { popup.getItem(it) }.filter { it.label != "-" }.map { it.label to it.isEnabled }

    internal fun choose(label: String) {
        val item = (0 until popup.itemCount).map { popup.getItem(it) }.first { it.label == label }
        item.actionListeners.forEach { it.actionPerformed(java.awt.event.ActionEvent(item, java.awt.event.ActionEvent.ACTION_PERFORMED, label)) }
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
