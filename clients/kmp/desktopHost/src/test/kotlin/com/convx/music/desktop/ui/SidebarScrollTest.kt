package com.convx.music.desktop.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** The sidebar's scrolling list stays inside its own area: scrolled items never draw over the top tabs. */
@OptIn(ExperimentalTestApi::class)
class SidebarScrollTest {
    @Test
    fun scrolledLinksAreClippedBelowTheTabs() = runComposeUiTest {
        setContent {
            ConvxDesktopTheme {
                DesktopSidebar(
                    selected = Destination.HOME, selectedPlaylistId = null, onSelect = {}, query = "", onQueryChange = {},
                    onQuerySubmit = {}, searchFocus = FocusRequester(), playlists = emptyList(), onOpenPlaylist = {},
                    accountName = null, accountStatus = "Sin sesión", accountActionLabel = "Iniciar sesión",
                    accountActionEnabled = true, onAccountAction = {}, modifier = Modifier.width(264.dp).height(640.dp),
                )
            }
        }
        val radio = onNodeWithText("Radio").fetchSemanticsNode().boundsInRoot
        onNodeWithText("Canciones").performMouseInput { moveTo(Offset(50f, 10f)); scroll(400f) }
        waitForIdle()
        val songs = onNodeWithText("Canciones").fetchSemanticsNode().boundsInRoot
        val image = onRoot().captureToImage().toAwtImage()
        File("build-unit/shots").apply { mkdirs() }.let { ImageIO.write(image, "png", File(it, "sidebar-scrolled.png")) }

        // Nothing of the list is painted in the band between "Radio" and the top of the list area.
        val listTop = radio.bottom.toInt() + 2
        assertTrue(songs.top < listTop, "the list did scroll under the tabs (Canciones at ${songs.top})")
        var bright = 0
        for (y in listTop until (listTop + 10).coerceAtMost(image.height)) for (x in 40 until 220) {
            val rgb = image.getRGB(x, y)
            val luminance = ((rgb shr 16 and 0xff) + (rgb shr 8 and 0xff) + (rgb and 0xff)) / 3
            if (luminance > 140) bright++
        }
        assertTrue(bright < 5, "text under the tabs fades out ($bright bright pixels)")
    }
}
