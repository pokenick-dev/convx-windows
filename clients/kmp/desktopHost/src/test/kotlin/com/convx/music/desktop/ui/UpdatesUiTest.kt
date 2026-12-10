package com.convx.music.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.convx.music.desktop.UpdateInfo
import com.convx.music.desktop.UpdateState
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class UpdatesUiTest {
    private val info = UpdateInfo(
        version = "2.1.0",
        notes = "**Novedades**\n- Mini reproductor\n- [Más](https://example.com)\n\n```\nhash\n```",
        pageUrl = "https://github.com/pokenick-dev/convx-windows/releases/tag/v2.1.0",
        assetName = "Convx-2.1.0.exe",
        assetUrl = "https://example.com/Convx-2.1.0.exe",
        size = 200L * 1_048_576,
        sha256 = "ab",
    )

    @Test
    fun pillAndDialogFollowTheUpdate() = runComposeUiTest {
        var state by mutableStateOf<UpdateState>(UpdateState.UpToDate(0))
        var dialog by mutableStateOf(false)
        val calls = mutableListOf<String>()
        setContent {
            ConvxDesktopTheme {
                Box(Modifier.size(900.dp, 600.dp)) {
                    Row { CxText("Convx"); UpdatePill(state) { dialog = true } }
                    if (dialog) {
                        UpdateDialog(
                            state = state, currentVersion = "2.0.5", canInstall = true,
                            onDownload = { calls += "download ${it.version}" }, onCancelDownload = { calls += "cancel" },
                            onInstall = { calls += "install" }, onOpenPage = { calls += "page" }, onDismiss = { dialog = false },
                        )
                    }
                }
            }
        }
        onNodeWithTag("update-pill").assertDoesNotExist()

        state = UpdateState.Available(info)
        onNodeWithText("Actualizar").performClick()
        onNodeWithText("Convx 2.1.0 está disponible").assertExists()
        onNodeWithText("Tienes la 2.0.5. Tus datos, tu sesión y tus descargas se mantienen.").assertExists()
        onNodeWithText("Novedades\n- Mini reproductor\n- Más").assertExists()
        File("build-unit/shots").apply { mkdirs() }.let { ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(it, "update-dialog.png")) }
        onNodeWithText("Descargar e instalar").performClick()

        state = UpdateState.Downloading(info, 50L * 1_048_576)
        onNodeWithText("25%").assertExists()
        onNodeWithText("50,0 MB de 200,0 MB").assertExists()
        onNodeWithText("Cancelar").performClick()

        state = UpdateState.ReadyToInstall(info, File("x.exe"))
        onNodeWithText("Reiniciar").assertExists()
        onNodeWithText("Reiniciar e instalar").performClick()
        onNodeWithText("Ver en GitHub").performClick()

        state = UpdateState.Failed("No se pudo descargar la actualización: la huella SHA-256 no coincide", info)
        onNodeWithText("Reintentar").performClick()
        assertEquals(listOf("download 2.1.0", "cancel", "install", "page", "download 2.1.0"), calls)
    }

    @Test
    fun aDevCopyOnlyPointsToTheReleasePage() = runComposeUiTest {
        setContent {
            ConvxDesktopTheme {
                Box(Modifier.size(900.dp, 600.dp)) {
                    UpdateDialog(UpdateState.Available(info), null, canInstall = false, {}, {}, {}, {}, {})
                }
            }
        }
        onNodeWithText("Descargar e instalar").assertDoesNotExist()
        onNodeWithText("Ver en GitHub").assertExists()
        onNodeWithText("Cerrar").assertExists()
    }
}
