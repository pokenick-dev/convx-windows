package com.convx.music.desktop

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

@Serializable
data class BackgroundSettings(
    /** Closing the window hides it and the music keeps playing; Convx stays next to the clock. */
    val closeToTray: Boolean = true,
    /** The "Convx sigue sonando" notice was shown once already. */
    val hintShown: Boolean = false,
)

/**
 * What closing the window does. With [BackgroundSettings.closeToTray] (the default) the window hides, playback
 * goes on, and the notification-area icon opens a mini player; "Salir" there (or turning the option off) quits.
 */
class DesktopBackground internal constructor(
    private val file: Path = DesktopPaths.dataDirectory.resolve("window.json"),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableSettings = MutableStateFlow(
        runCatching { json.decodeFromString(BackgroundSettings.serializer(), Files.readString(file)) }.getOrDefault(BackgroundSettings()),
    )
    val settings: StateFlow<BackgroundSettings> = mutableSettings.asStateFlow()

    private val mutableHidden = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Emits each time the window is closed into the background. */
    val hidden: SharedFlow<Unit> = mutableHidden.asSharedFlow()

    /** Whether the system has a notification area (without one, closing must quit). */
    val trayAvailable: Boolean by lazy { runCatching { java.awt.SystemTray.isSupported() }.getOrDefault(false) }

    /** True when the close button should only hide the window. */
    fun closesToTray(): Boolean = trayAvailable && settings.value.closeToTray

    fun setCloseToTray(enabled: Boolean) = update { it.copy(closeToTray = enabled) }

    internal fun onWindowHidden() {
        mutableHidden.tryEmit(Unit)
    }

    /** True the first time only: the caller then shows the notice. */
    internal fun takeHint(): Boolean {
        if (settings.value.hintShown) return false
        update { it.copy(hintShown = true) }
        return true
    }

    private fun update(change: (BackgroundSettings) -> BackgroundSettings) {
        val next = change(mutableSettings.value)
        mutableSettings.value = next
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, json.encodeToString(BackgroundSettings.serializer(), next))
        }.onFailure { System.err.println("[background] could not save settings: $it") }
    }
}
