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
}
