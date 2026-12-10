package com.convx.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.desktop.UpdateInfo
import com.convx.music.desktop.UpdateState

/** The update offered by [state], if any (available, downloading, ready or failed with a known version). */
internal fun UpdateState.offered(): UpdateInfo? = when (this) {
    is UpdateState.Available -> info
    is UpdateState.Downloading -> info
    is UpdateState.ReadyToInstall -> info
    is UpdateState.Failed -> info
    else -> null
}

/**
 * Small button next to the Convx wordmark while an update is waiting, like the one in VS Code's title bar:
 * "Actualizar", the download progress, or "Reiniciar" once it is ready.
 */
@Composable
internal fun UpdatePill(state: UpdateState, onClick: () -> Unit) {
    if (state.offered() == null) return
    val shape = RoundedCornerShape(50)
    val label = when (state) {
        is UpdateState.Downloading -> "${(state.fraction * 100).toInt()}%"
        is UpdateState.ReadyToInstall -> "Reiniciar"
        else -> "Actualizar"
    }
    Row(
        Modifier.clip(shape).background(Cx.Accent.copy(alpha = 0.18f), shape)
            .cxClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .testTag("update-pill"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(if (state is UpdateState.ReadyToInstall) "arrow.clockwise" else "arrow.down.circle.fill", 12.dp, Cx.Accent, SfWeight.Bold)
        Spacer(Modifier.width(5.dp))
        CxText(label, size = 12.sp, weight = FontWeight.SemiBold, color = Cx.Accent)
    }
}

/** What's new + download / install, opened from the pill or from Settings. */
@Composable
internal fun UpdateDialog(
    state: UpdateState,
    currentVersion: String?,
    canInstall: Boolean,
    onDownload: (UpdateInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenPage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val info = state.offered() ?: return
    DialogCard(onDismiss) {
        CxText("Convx ${info.version} está disponible", size = 17.sp, weight = FontWeight.Bold)
        CxText(
            "Tienes la ${currentVersion ?: "versión de desarrollo"}. " + when (state) {
                is UpdateState.ReadyToInstall -> "La actualización está descargada: Convx se cerrará, se instalará y volverá a abrirse."
                is UpdateState.Downloading -> "Descargando…"
                else -> "Tus datos, tu sesión y tus descargas se mantienen."
            },
            size = 13.sp, color = Cx.SecondaryLabel, maxLines = 3,
        )
        val notes = releaseNotesText(info.notes)
        if (notes.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(RoundedCornerShape(10.dp)).background(Cx.Fill)
                    .verticalScroll(rememberScrollState()).padding(12.dp),
            ) {
                CxText(notes, size = 12.sp, color = Cx.SecondaryLabel, maxLines = 40)
            }
        }
        if (state is UpdateState.Downloading) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Cx.Fill)) {
                Box(Modifier.fillMaxWidth(state.fraction).fillMaxHeight().background(Cx.Accent).testTag("update-progress"))
            }
            CxText(
                "${megabytes(state.downloaded)} de ${megabytes(info.size)}",
                size = 12.sp, color = Cx.SecondaryLabel,
            )
        }
        if (state is UpdateState.Failed) CxText(state.message, size = 12.sp, color = Cx.Accent, maxLines = 3)
        if (!canInstall) {
            CxText(
                "Esta copia no está instalada (modo desarrollo): descarga el instalador desde la página de la versión.",
                size = 12.sp, color = Cx.SecondaryLabel, maxLines = 3,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            if (info.pageUrl.isNotBlank()) PillButton("Ver en GitHub", null, { onOpenPage(info.pageUrl) }, filled = false)
            when {
                !canInstall -> PillButton("Cerrar", null, onDismiss, filled = true)
                state is UpdateState.Downloading -> PillButton("Cancelar", null, onCancelDownload, filled = false)
                state is UpdateState.ReadyToInstall -> PillButton("Reiniciar e instalar", "arrow.clockwise", onInstall, filled = true)
                else -> PillButton(
                    if (state is UpdateState.Failed) "Reintentar" else "Descargar e instalar",
                    "arrow.down.circle.fill", { onDownload(info) }, filled = true,
                )
            }
        }
    }
}

/** Release notes are Markdown: show them as plain text. */
internal fun releaseNotesText(markdown: String): String = markdown
    .replace(Regex("```[\\s\\S]*?```"), "")
    .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
    .replace(Regex("`([^`]*)`"), "$1")
    .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
    .replace(Regex("(?m)^#+\\s*"), "")
    .replace(Regex("\\n{3,}"), "\n\n")
    .trim()

private fun megabytes(bytes: Long) = String.format(java.util.Locale.forLanguageTag("es"), "%.1f MB", bytes / 1_048_576.0)

/** One line for Settings: what the updater is doing. */
internal fun updateStatusText(state: UpdateState, currentVersion: String?): String = when (state) {
    UpdateState.Idle -> "Versión ${currentVersion ?: "de desarrollo"}"
    UpdateState.Checking -> "Buscando actualizaciones…"
    is UpdateState.UpToDate -> "Tienes la última versión (${currentVersion ?: "desarrollo"})"
    is UpdateState.Available -> "Convx ${state.info.version} está disponible"
    is UpdateState.Downloading -> "Descargando ${state.info.version}: ${(state.fraction * 100).toInt()}%"
    is UpdateState.ReadyToInstall -> "Convx ${state.info.version} está lista para instalar"
    UpdateState.Installing -> "Instalando…"
    is UpdateState.Failed -> state.message
}
