package com.convx.music.desktop.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.convx.music.desktop.DesktopBackground
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.PlaybackTrackSnapshot
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MiniPlayerUiTest {
    private val playing = PlaybackSnapshot.EMPTY.copy(
        track = PlaybackTrackSnapshot("abc", "Get Lucky", listOf("Daft Punk", "Pharrell Williams")),
        phase = PlaybackPhase.READY,
        playWhenReady = true,
        isPlaying = true,
        mediaItemIndex = 0,
        mediaItemCount = 3,
        canSkipNext = true,
    )

    @Test
    fun panelControlsThePlayer() = runComposeUiTest {
        val calls = mutableListOf<String>()
        var volume by mutableFloatStateOf(0.5f)
        var snapshot by mutableStateOf(playing)
        setContent {
            ConvxDesktopTheme {
                MiniPlayerPanel(
                    playback = snapshot,
                    volume = volume,
                    onPrevious = { calls += "previous" },
                    onPlayPause = { calls += "playpause"; snapshot = snapshot.copy(isPlaying = !snapshot.isPlaying) },
                    onNext = { calls += "next" },
                    onVolumeChange = { volume = it },
                    onOpen = { calls += "open" },
                    onQuit = { calls += "quit" },
                    modifier = Modifier.size(340.dp, 196.dp),
                )
            }
        }
        onNodeWithText("Get Lucky").assertExists()
        onNodeWithText("Daft Punk, Pharrell Williams").assertExists()
        onNodeWithText("50%").assertExists()
        File("build-unit/shots").apply { mkdirs() }.let { ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(it, "mini-player.png")) }

        onNodeWithTag("icon:backward.fill").performClick()
        onNodeWithTag("mini:playpause").performClick()
        onNodeWithTag("icon:forward.fill").performClick()
        onNodeWithTag("mini:Abrir Convx").performClick()
        onNodeWithTag("mini:Salir").performClick()
        assertEquals(listOf("previous", "playpause", "next", "open", "quit"), calls)
        assertFalse(snapshot.isPlaying)

        // Volume: click at the far right of the slider, then mute with the speaker icon.
        onNodeWithTag("mini:volume").performTouchInput { click(centerRight.copy(x = right - 1f)) }
        waitForIdle()
        assertTrue(volume > 0.95f, "volume $volume")
        onNodeWithTag("icon:speaker.wave.2.fill").performClick()
        assertEquals(0f, volume)
        onNodeWithText("0%").assertExists()
    }

    @Test
    fun emptyPanelHasNothingToControl() = runComposeUiTest {
        var played = false
        setContent {
            ConvxDesktopTheme {
                MiniPlayerPanel(PlaybackSnapshot.EMPTY, 1f, {}, { played = true }, {}, {}, {}, {}, Modifier.size(340.dp, 196.dp))
            }
        }
        onNodeWithText("Nada sonando").assertExists()
        onNodeWithTag("mini:playpause").performClick()
        assertFalse(played)
    }

    @Test
    fun closeToTraySettingIsKept() {
        val dir = Files.createTempDirectory("convx-background")
        try {
            val file = dir.resolve("window.json")
            val first = DesktopBackground(file)
            assertTrue(first.settings.value.closeToTray, "on by default")
            assertTrue(first.takeHint(), "notice shown the first time")
            assertFalse(first.takeHint(), "and only once")
            first.setCloseToTray(false)
            val again = DesktopBackground(file)
            assertFalse(again.settings.value.closeToTray)
            assertFalse(again.closesToTray())
            assertFalse(again.takeHint())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    /** A fake clock and timer queue for the click router. */
    private class Clock {
        var time = 0L
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        fun schedule(delay: Long, action: () -> Unit): () -> Unit {
            val entry = (time + delay) to action
            timers += entry
            return { timers.remove(entry) }
        }
        fun advance(ms: Long) {
            time += ms
            timers.filter { it.first <= time }.forEach { timers.remove(it); it.second() }
        }
    }

    @Test
    fun aSingleClickWaitsAndADoubleClickNeverShowsThePanel() {
        val clock = Clock()
        val events = mutableListOf<String>()
        val router = TrayClickRouter(500, { clock.time }, clock::schedule, { events += "panel" }, { events += "window" })

        router.click(1)
        clock.advance(499)
        assertEquals(emptyList(), events, "a single click waits for the double-click time")
        clock.advance(1)
        assertEquals(listOf("panel"), events)

        // Double click: Windows sends click(1), click(2) and an action event; only the window opens, once.
        events.clear()
        clock.advance(2_000)
        router.click(1)
        clock.advance(150)
        router.click(2)
        router.doubleClick()
        clock.advance(1_000)
        assertEquals(listOf("window"), events)

        // A double click reported only as an action event (no clickCount 2) works too.
        events.clear()
        clock.advance(2_000)
        router.click(1)
        clock.advance(100)
        router.doubleClick()
        clock.advance(1_000)
        assertEquals(listOf("window"), events)

        // Two separate single clicks are two singles.
        events.clear()
        clock.advance(2_000)
        router.click(1); clock.advance(600)
        router.click(1); clock.advance(600)
        assertEquals(listOf("panel", "panel"), events)
    }

    @Test
    fun rightClickMenuFollowsPlayback() {
        val calls = mutableListOf<String>()
        val menu = TrayMenu({ calls += "playpause" }, { calls += "next" }, { calls += "previous" }, { calls += "open" }, { calls += "quit" })
        menu.update(hasTrack = false, playing = false)
        assertEquals(
            listOf("Abrir Convx" to true, "Reproducir" to false, "Siguiente" to false, "Anterior" to false, "Salir" to true),
            menu.items(),
        )
        menu.update(hasTrack = true, playing = true)
        assertEquals(listOf("Abrir Convx" to true, "Pausar" to true, "Siguiente" to true, "Anterior" to true, "Salir" to true), menu.items())
        listOf("Abrir Convx", "Pausar", "Siguiente", "Anterior", "Salir").forEach(menu::choose)
        assertEquals(listOf("open", "playpause", "next", "previous", "quit"), calls)
    }
}
