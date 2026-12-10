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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.desktop.DesktopListenTogether
import com.convx.music.desktop.ListenTogetherPhase
import com.convx.music.listentogether.ListenTogetherServers
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** "Escuchar juntos": a room shared with friends on Convx for Android or Windows. */
@Composable
internal fun ListenTogetherPage(together: DesktopListenTogether, bottomInset: Dp, modifier: Modifier = Modifier) {
    val state by together.state.collectAsState()
    var name by remember { mutableStateOf(DesktopListenTogether.defaultName()) }
    var code by remember { mutableStateOf("") }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 28.dp).padding(bottom = bottomInset),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        CxText("Escuchar juntos", size = 28.sp, weight = FontWeight.Bold)
        CxText(
            "Escuchad la misma música a la vez, con Convx en Windows o Android. Quien crea la sala elige qué suena.",
            size = 13.sp, color = Cx.SecondaryLabel, maxLines = 2,
        )
        state.message?.let {
            CxText(it, size = 13.sp, color = if (state.phase == ListenTogetherPhase.IDLE) Cx.Accent else Cx.Success, maxLines = 2)
        }

        when (state.phase) {
            ListenTogetherPhase.IDLE -> {
                Card {
                    Field("Tu nombre", name, { name = it.take(32) }, "Cómo te verán los demás")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton("Crear sala", "plus", { together.create(name) }, filled = true, enabled = name.isNotBlank())
                        CxText("o", size = 13.sp, color = Cx.SecondaryLabel)
                        Box(Modifier.width(150.dp)) {
                            Field(null, code, { code = it.uppercase().filter(Char::isLetterOrDigit).take(12) }, "Código")
                        }
                        PillButton("Unirse", "person.badge.plus", { together.join(code, name) }, filled = false, enabled = code.length >= 4 && name.isNotBlank())
                    }
                }
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CxText("Servidor", size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(90.dp))
                        val known = ListenTogetherServers.servers.map { it.url to "${it.name} (${it.location})" }
                        CxSelect(
                            options = if (known.any { it.first == state.serverUrl }) known else known + (state.serverUrl to state.serverUrl),
                            selected = state.serverUrl,
                            onSelect = together::setServer,
                        )
                    }
                    CxText("Todos tenéis que usar el mismo servidor.", size = 12.sp, color = Cx.SecondaryLabel)
                }
            }
            ListenTogetherPhase.CONNECTING, ListenTogetherPhase.WAITING_APPROVAL, ListenTogetherPhase.RECONNECTING -> Card {
                CxText(
                    when (state.phase) {
                        ListenTogetherPhase.WAITING_APPROVAL -> "Sala ${state.roomCode}: esperando a que el anfitrión te acepte…"
                        ListenTogetherPhase.RECONNECTING -> "Reconectando con la sala ${state.roomCode}…"
                        else -> "Conectando…"
                    },
                    size = 15.sp, weight = FontWeight.SemiBold,
                )
                PillButton("Cancelar", null, { together.leave() }, filled = false)
            }
            ListenTogetherPhase.IN_ROOM -> {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            CxText("Código de la sala", size = 12.sp, color = Cx.SecondaryLabel)
                            CxText(state.roomCode.orEmpty(), size = 34.sp, weight = FontWeight.Bold, letterSpacing = 4.sp, modifier = Modifier.testTag("room-code"))
                            CxText(if (state.isHost) "Eres el anfitrión: lo que pongas suena para todos" else "Sigues al anfitrión", size = 12.sp, color = Cx.SecondaryLabel)
                        }
                        PillButton("Copiar", "doc.on.doc", {
                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(state.roomCode.orEmpty()), null)
                        }, filled = false)
                        Spacer(Modifier.width(10.dp))
                        PillButton("Salir", "rectangle.portrait.and.arrow.right", { together.leave() }, filled = false)
                    }
                }
                if (state.requests.isNotEmpty()) {
                    CxText("Quieren unirse", size = 18.sp, weight = FontWeight.Bold)
                    Card {
                        state.requests.forEach { request ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(request.username)
                                CxText(request.username, size = 14.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 12.dp))
                                PillButton("Rechazar", null, { together.reject(request.userId) }, filled = false)
                                Spacer(Modifier.width(8.dp))
                                PillButton("Aceptar", null, { together.approve(request.userId) }, filled = true)
                            }
                        }
                    }
                }
                CxText("En la sala (${state.users.size})", size = 18.sp, weight = FontWeight.Bold)
                Card {
                    state.users.forEach { user ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(user.username)
                            CxText(
                                user.username + if (user.userId == state.userId) " (tú)" else "",
                                size = 14.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 12.dp),
                            )
                            CxText(
                                when {
                                    user.isHost -> "Anfitrión"
                                    !user.isConnected -> "Desconectado"
                                    else -> "Escuchando"
                                },
                                size = 12.sp, color = if (user.isHost) Cx.Accent else Cx.SecondaryLabel,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(shape).background(Cx.Card, shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun Avatar(name: String) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(Cx.Fill), contentAlignment = Alignment.Center) {
        CxText(name.trim().take(1).uppercase().ifBlank { "?" }, size = 14.sp, weight = FontWeight.Bold)
    }
}

@Composable
private fun Field(label: String?, value: String, onChange: (String) -> Unit, placeholder: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        label?.let { CxText(it, size = 13.sp, color = Cx.SecondaryLabel) }
        val shape = RoundedCornerShape(10.dp)
        Box(
            Modifier.widthIn(max = 360.dp).fillMaxWidth().height(38.dp).clip(shape).background(Cx.Fill, shape).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) CxText(placeholder, size = 13.sp, color = Cx.TertiaryLabel)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true, textStyle = cxStyle(14.sp),
                cursorBrush = SolidColor(Cx.Accent), modifier = Modifier.fillMaxWidth().testTag("field:${label ?: placeholder}"),
            )
        }
    }
}
