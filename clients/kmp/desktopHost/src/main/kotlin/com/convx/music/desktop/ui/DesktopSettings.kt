package com.convx.music.desktop.ui

import kotlin.math.roundToLong
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Desktop
import java.io.File

/** Settings page: account, playback and app files, in the same cards and pills as the rest of the app. */
@Composable
fun DesktopSettingsPage(
    accountName: String?,
    accountStatus: String,
    accountActionLabel: String,
    accountActionEnabled: Boolean,
    onAccountAction: () -> Unit,
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    normalizeVolume: Boolean,
    onNormalizeVolumeChange: (Boolean) -> Unit,
    playbackSettings: com.convx.music.playback.PlaybackSettings,
    settingsHolder: com.convx.music.playback.presentation.PlaybackSettingsStateHolder,
    onOpenEqualizer: () -> Unit,
    sleepTimerActive: Boolean,
    onSleepTimer: () -> Unit,
    dataDirectory: File,
    logFile: File?,
    version: String,
    modifier: Modifier = Modifier,
    integrations: com.convx.music.desktop.DesktopIntegrations? = null,
    background: com.convx.music.desktop.DesktopBackground? = null,
    updater: com.convx.music.desktop.DesktopUpdater? = null,
    onShowUpdate: () -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        CxText("Ajustes", size = 28.sp, weight = FontWeight.Bold)

        SettingsSection("Cuenta") {
            SettingsRow(
                icon = "person.crop.circle.fill",
                title = accountName ?: "Invitado",
                subtitle = accountStatus,
            ) {
                PillButton(accountActionLabel, null, onAccountAction, filled = accountName == null, enabled = accountActionEnabled)
            }
            if (accountName == null) {
                SettingsNote("Sin sesión puedes escuchar casi todo; algunas canciones exigen una cuenta de YouTube Music.")
            }
        }

        SettingsSection("Reproducción") {
            SettingsRow(icon = "speaker.wave.2.fill", title = "Volumen", subtitle = "${(volume * 100).toInt()} %") {
                ThinSlider(
                    value = volume,
                    onValueChange = onVolumeChange,
                    onValueChangeFinished = {},
                    modifier = Modifier.width(220.dp).height(24.dp),
                    activeColor = Cx.Accent,
                )
            }
            SettingsDivider()
            SettingsRow(
                icon = "waveform",
                title = "Normalizar volumen",
                subtitle = "Iguala el volumen entre canciones",
            ) {
                CxSwitch(normalizeVolume, onNormalizeVolumeChange, tag = "Normalizar volumen")
            }
            SettingsDivider()
            SettingsRow(icon = "dial.high.fill", title = "Calidad de audio", subtitle = "Se aplica a la siguiente canción") {
                CxSelect(
                    options = listOf(
                        com.convx.music.playback.PlaybackAudioQuality.AUTO to "Automática",
                        com.convx.music.playback.PlaybackAudioQuality.HIGH to "Alta",
                        com.convx.music.playback.PlaybackAudioQuality.LOW to "Baja (ahorra datos)",
                    ),
                    selected = playbackSettings.audioQuality,
                    onSelect = settingsHolder::setAudioQuality,
                )
            }
            SettingsDivider()
            SettingsRow(
                icon = "slider.vertical.3",
                title = "Ecualizador",
                subtitle = if (playbackSettings.equalizerEnabled) "Activado" else "Desactivado",
            ) {
                PillButton("Abrir", null, onOpenEqualizer, filled = false)
            }
            SettingsDivider()
            SettingsRow(icon = "forward.end.fill", title = "Saltar silencios", subtitle = "Acorta las pausas largas en silencio") {
                CxSwitch(playbackSettings.skipSilence, settingsHolder::setSkipSilence, tag = "Saltar silencios")
            }
            SettingsDivider()
            SettingsRow(
                icon = "shuffle",
                title = "Fundido entre canciones",
                subtitle = "La siguiente canción entra mientras termina la actual",
            ) {
                CxSwitch(playbackSettings.crossfadeEnabled, settingsHolder::setCrossfadeEnabled, tag = "Fundido entre canciones")
            }
            if (playbackSettings.crossfadeEnabled) {
                // The slider moves locally and is saved once released (not one write per pixel).
                val min = com.convx.music.playback.PlaybackSettings.MIN_CROSSFADE_DURATION_MS
                val max = com.convx.music.playback.PlaybackSettings.MAX_CROSSFADE_DURATION_MS
                var fadeMs by remember(playbackSettings.crossfadeDurationMs) { mutableStateOf(playbackSettings.crossfadeDurationMs) }
                SettingsDivider()
                SettingsRow(icon = "timer", title = "Duración del fundido", subtitle = "${fadeMs / 1_000} s") {
                    ThinSlider(
                        value = (fadeMs - min).toFloat() / (max - min),
                        onValueChange = { fraction -> fadeMs = (min + (max - min) * fraction).let { (it / 1_000f).roundToLong() * 1_000L } },
                        onValueChangeFinished = { settingsHolder.setCrossfadeDuration(fadeMs) },
                        modifier = Modifier.width(220.dp).height(24.dp),
                        activeColor = Cx.Accent,
                    )
                }
                SettingsDivider()
                SettingsRow(
                    icon = "sparkles",
                    title = "AutoMix",
                    subtitle = "Mezcla al ritmo; aprende cada canción al sonar entera",
                ) {
                    CxSwitch(playbackSettings.autoMixEnabled, settingsHolder::setAutoMixEnabled, tag = "AutoMix")
                }
            }
            SettingsDivider()
            SettingsRow(
                icon = "moon.fill",
                title = "Temporizador",
                subtitle = if (sleepTimerActive) "Activo" else "Pausa la música automáticamente",
            ) {
                PillButton(if (sleepTimerActive) "Ver" else "Configurar", null, onSleepTimer, filled = false)
            }
        }

        SettingsSection("Contenido") {
            SettingsRow(icon = "e.square.fill", title = "Ocultar contenido explícito", subtitle = null) {
                CxSwitch(playbackSettings.hideExplicit, settingsHolder::setHideExplicit, tag = "Ocultar contenido explícito")
            }
            SettingsDivider()
            SettingsRow(icon = "play.rectangle.fill", title = "Ocultar vídeos musicales", subtitle = "Muestra solo las versiones de audio") {
                CxSwitch(playbackSettings.hideVideoSongs, settingsHolder::setHideVideoSongs, tag = "Ocultar vídeos musicales")
            }
            SettingsDivider()
            SettingsRow(icon = "globe", title = "Idioma del contenido", subtitle = "Títulos y recomendaciones de YouTube Music") {
                CxSelect(
                    options = ContentLanguages,
                    selected = playbackSettings.contentLanguage,
                    onSelect = { language -> settingsHolder.setContentLocale(language, playbackSettings.contentCountry) },
                )
            }
            SettingsDivider()
            SettingsRow(icon = "mappin.and.ellipse", title = "País del contenido", subtitle = "Listas y novedades de ese país") {
                CxSelect(
                    options = ContentCountries,
                    selected = playbackSettings.contentCountry,
                    onSelect = { country -> settingsHolder.setContentLocale(playbackSettings.contentLanguage, country) },
                )
            }
        }

        if (updater != null) UpdatesSection(updater, onShowUpdate)
        if (background != null && background.trayAvailable) {
            val backgroundSettings by background.settings.collectAsState()
            SettingsSection("Ventana") {
                SettingsRow(
                    icon = "xmark.circle",
                    title = "Seguir sonando al cerrar",
                    subtitle = if (backgroundSettings.closeToTray) "Al cerrar la ventana, Convx queda junto al reloj; desde su icono puedes controlar la música o salir"
                    else "Cerrar la ventana sale de Convx",
                ) {
                    CxSwitch(backgroundSettings.closeToTray, background::setCloseToTray, tag = "Seguir sonando al cerrar")
                }
            }
        }
        if (integrations != null) IntegrationsSection(integrations)

        SettingsSection("Archivos de la app") {
            SettingsRow(icon = "folder.fill", title = "Carpeta de datos", subtitle = dataDirectory.absolutePath) {
                PillButton("Abrir", null, { open(dataDirectory) }, filled = false)
            }
            if (logFile != null) {
                SettingsDivider()
                SettingsRow(icon = "doc.text.fill", title = "Registro", subtitle = "Útil para informar de un problema") {
                    PillButton("Abrir", null, { open(logFile) }, filled = false, enabled = logFile.exists())
                }
            }
        }

        SettingsSection("Acerca de") {
            SettingsRow(icon = "info.circle.fill", title = "Convx para Windows", subtitle = "Versión $version") {}
        }
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CxText(title.uppercase(), size = 12.sp, weight = FontWeight.SemiBold, color = Cx.SecondaryLabel, letterSpacing = 0.6.sp)
        val shape = RoundedCornerShape(14.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(Cx.Card, shape).padding(horizontal = 16.dp, vertical = 6.dp)) {
            content()
        }
    }
}

@Composable
private fun SettingsRow(icon: String, title: String, subtitle: String?, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Cx.Fill),
            contentAlignment = Alignment.Center,
        ) {
            SfIcon(icon, 15.dp, Cx.Label)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            CxText(title, size = 14.sp, weight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) CxText(subtitle, size = 12.sp, color = Cx.SecondaryLabel)
        }
        trailing()
    }
}

@Composable
private fun SettingsDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(0.5.dp).background(Cx.Separator))
}

@Composable
private fun SettingsNote(text: String) {
    CxText(text, size = 12.sp, color = Cx.SecondaryLabel, maxLines = 3, modifier = Modifier.padding(start = 44.dp, bottom = 10.dp))
    Spacer(Modifier.height(0.dp))
}

/** A pill showing the selected option; clicking opens the list of options (same look as context menus). */
@Composable
fun <T> CxSelect(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val state = remember { androidx.compose.foundation.ContextMenuState() }
    val label = options.firstOrNull { it.first == selected }?.second ?: options.first().second
    androidx.compose.foundation.ContextMenuArea(
        items = { options.map { (value, text) -> androidx.compose.foundation.ContextMenuItem((if (value == selected) "✓ " else "") + text) { onSelect(value) } } },
        state = state,
    ) {
        val shape = RoundedCornerShape(10.dp)
        Row(
            Modifier.clip(shape).background(Cx.CardSecondary, shape)
                .cxClickable(shape = shape) {
                    state.status = androidx.compose.foundation.ContextMenuState.Status.Open(
                        androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset(0f, 0f), 0f),
                    )
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CxText(label, size = 13.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            SfIcon("chevron.up.chevron.down", 11.dp, Cx.SecondaryLabel)
        }
    }
}

private val ContentLanguages: List<Pair<String?, String>> = listOf(
    null to "Sistema",
    "es" to "Español",
    "en" to "English",
    "pt" to "Português",
    "fr" to "Français",
    "de" to "Deutsch",
    "it" to "Italiano",
    "ja" to "日本語",
    "ko" to "한국어",
)

private val ContentCountries: List<Pair<String?, String>> = listOf(
    null to "Sistema",
    "CL" to "Chile",
    "AR" to "Argentina",
    "MX" to "México",
    "CO" to "Colombia",
    "PE" to "Perú",
    "UY" to "Uruguay",
    "VE" to "Venezuela",
    "EC" to "Ecuador",
    "ES" to "España",
    "US" to "Estados Unidos",
    "BR" to "Brasil",
    "GB" to "Reino Unido",
    "JP" to "Japón",
    "KR" to "Corea del Sur",
)

/** On/off switch in the app's accent, with an animated knob. */
@Composable
fun CxSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, tag: String? = null) {
    val offset by androidx.compose.animation.core.animateDpAsState(if (checked) 18.dp else 0.dp)
    val track by androidx.compose.animation.animateColorAsState(if (checked) Cx.Accent else Cx.Fill)
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.size(width = 42.dp, height = 24.dp).clip(shape).background(track, shape)
            .cxClickable(shape = shape, hoverColor = androidx.compose.ui.graphics.Color.Transparent) { onCheckedChange(!checked) }
            .then(if (tag != null) Modifier.testTag("switch:$tag") else Modifier)
            .padding(3.dp),
    ) {
        Box(
            Modifier.padding(start = offset).size(18.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(androidx.compose.ui.graphics.Color.White),
        )
    }
}

private fun open(file: File) {
    runCatching { if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(file) }
}

@Composable
private fun IntegrationsSection(integrations: com.convx.music.desktop.DesktopIntegrations) {
    val state by integrations.state.collectAsState()
    val settings = state.settings
    SettingsSection("Integraciones") {
        SettingsRow(
            icon = "gamecontroller.fill",
            title = "Estado en Discord",
            subtitle = when {
                !settings.discordEnabled -> "Muestra en tu perfil lo que estás escuchando"
                state.discordConnected -> "Conectado a Discord"
                else -> "Se mostrará cuando Discord esté abierto y suene algo"
            },
        ) {
            CxSwitch(settings.discordEnabled, integrations::setDiscordEnabled, tag = "Estado en Discord")
        }
        SettingsDivider()
        val user = settings.lastFmUser
        SettingsRow(
            icon = "dot.radiowaves.left.and.right",
            title = "Last.fm",
            subtitle = when {
                !state.lastFmConfigured -> "Esta versión no incluye clave de Last.fm"
                state.lastFmWaiting -> "Autoriza Convx en el navegador…"
                user != null -> "Conectado como $user" + if (state.scrobbled > 0) " · ${state.scrobbled} enviadas en esta sesión" else ""
                else -> state.lastFmMessage ?: "Registra (scrobblea) lo que escuchas en tu perfil"
            },
        ) {
            when {
                !state.lastFmConfigured -> Unit
                state.lastFmWaiting -> PillButton("Cancelar", null, integrations::cancelLastFm, filled = false)
                user != null -> PillButton("Desconectar", null, { integrations.disconnectLastFm() }, filled = false)
                else -> PillButton("Conectar", null, integrations::connectLastFm, filled = true)
            }
        }
        if (user != null) {
            SettingsDivider()
            SettingsRow(icon = "music.note.list", title = "Enviar lo que escucho", subtitle = "Tras la mitad de la canción o 4 minutos") {
                CxSwitch(settings.scrobbleEnabled, integrations::setScrobbleEnabled, tag = "Enviar lo que escucho")
            }
        }
    }
}

@Composable
private fun UpdatesSection(updater: com.convx.music.desktop.DesktopUpdater, onShowUpdate: () -> Unit) {
    val state by updater.state.collectAsState()
    val updateSettings by updater.settings.collectAsState()
    SettingsSection("Actualizaciones") {
        SettingsRow(
            icon = "arrow.down.circle",
            title = "Convx ${updater.currentVersion ?: "(desarrollo)"}",
            subtitle = updateStatusText(state, updater.currentVersion),
        ) {
            if (state.offered() != null) {
                PillButton("Ver actualización", null, onShowUpdate, filled = true)
            } else {
                PillButton(
                    "Buscar ahora", null, { updater.checkNow() }, filled = false,
                    enabled = updater.currentVersion != null && state != com.convx.music.desktop.UpdateState.Checking,
                )
            }
        }
        SettingsDivider()
        SettingsRow(
            icon = "clock.arrow.circlepath",
            title = "Buscar actualizaciones automáticamente",
            subtitle = "Al abrir Convx y cada 6 horas; si hay una nueva versión aparece «Actualizar» junto al logo",
        ) {
            CxSwitch(updateSettings.autoCheck, updater::setAutoCheck, tag = "Buscar actualizaciones automáticamente")
        }
    }
}
