package com.convx.music.desktop

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import kotlinx.coroutines.CancellationException

private val Surface = Color(0xFF1C1C1E)
private val ButtonBackground = Color(0xFF2C2C2E)
private val Accent = Color(0xFFFA2D48)
private val Secondary = Color(0xFFAEAEB2)

private sealed interface SignInStep {
    data class Waiting(val message: String) : SignInStep
    data object Connecting : SignInStep
    data class Failed(val message: String) : SignInStep
}

/**
 * Opens a browser window on Google's sign-in page and completes the Convx sign-in automatically
 * once the user has logged in there. The dialog only shows progress.
 */
@Composable
internal fun DesktopSignInDialog(
    accountIsWorking: Boolean,
    onComplete: (cookie: String, visitorData: String, dataSyncId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val browser = remember { BrowserSignIn() }
    var attempt by remember { mutableIntStateOf(0) }
    var step by remember { mutableStateOf<SignInStep>(SignInStep.Waiting("Abriendo el navegador…")) }

    DisposableEffect(browser) { onDispose { browser.close() } }

    LaunchedEffect(attempt) {
        step = SignInStep.Waiting("Abriendo el navegador…")
        try {
            val credentials = browser.signIn { status -> step = SignInStep.Waiting(status) }
            step = SignInStep.Connecting
            onComplete(credentials.cookie, credentials.visitorData, credentials.dataSyncId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: SignInWindowClosedException) {
            step = SignInStep.Failed("Cerraste la ventana antes de terminar de iniciar sesión.")
        } catch (error: Exception) {
            step = SignInStep.Failed(error.message ?: "No se pudo iniciar sesión.")
        }
    }

    DialogWindow(
        onCloseRequest = onDismiss,
        title = "Iniciar sesión",
        resizable = false,
        state = rememberDialogState(size = DpSize(440.dp, 300.dp)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().background(Surface).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (val current = step) {
                is SignInStep.Failed -> {
                    Title("No se completó el inicio de sesión")
                    Spacer(Modifier.height(10.dp))
                    Body(current.message)
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DialogButton("Cancelar", primary = false, onClick = onDismiss)
                        DialogButton("Reintentar", primary = true) { attempt++ }
                    }
                }
                SignInStep.Connecting -> {
                    PulsingDot()
                    Spacer(Modifier.height(18.dp))
                    Title(if (accountIsWorking) "Conectando tu cuenta…" else "Listo")
                }
                is SignInStep.Waiting -> {
                    PulsingDot()
                    Spacer(Modifier.height(18.dp))
                    Title("Inicia sesión con Google")
                    Spacer(Modifier.height(10.dp))
                    Body("${current.message}\nConvx se conectará automáticamente al terminar.")
                    Spacer(Modifier.height(24.dp))
                    DialogButton("Cancelar", primary = false, onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) {
    BasicText(
        text,
        style = TextStyle(color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
    )
}

@Composable
private fun Body(text: String) {
    BasicText(text, style = TextStyle(color = Secondary, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp))
}

@Composable
private fun PulsingDot() {
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
    )
    Box(Modifier.size(14.dp).alpha(alpha).background(Accent, CircleShape))
}

@Composable
private fun DialogButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(if (primary) Accent else ButtonBackground, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        BasicText(label, style = TextStyle(color = Color.White, fontSize = 14.sp))
    }
}
