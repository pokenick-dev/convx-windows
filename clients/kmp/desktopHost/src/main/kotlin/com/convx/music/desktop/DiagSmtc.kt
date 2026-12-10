package com.convx.music.desktop

import com.sun.jna.Native
import javax.swing.JFrame
import javax.swing.SwingUtilities

/**
 * Isolated check of [WindowsMediaControls] (a mistake in raw COM calls would crash the JVM, so it is
 * exercised here before the app uses it): `gradlew -p clients/kmp :desktopHost:diagSmtc`.
 */
fun main() {
    var frame: JFrame? = null
    SwingUtilities.invokeAndWait {
        frame = JFrame("Convx SMTC diag").apply {
            setSize(360, 120)
            defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
            isVisible = true
        }
    }
    val hwnd = Native.getComponentID(frame)
    System.err.println("[diag] hwnd=$hwnd")
    val controls = WindowsMediaControls.attach(hwnd) { button -> System.err.println("[diag] button $button") }
    if (controls == null) {
        System.err.println("[diag] SMTC not available")
        kotlin.system.exitProcess(2)
    }
    controls.update(
        title = "Prueba de Convx",
        artist = "Controles de Windows",
        artworkUrl = "https://i.ytimg.com/vi/JrQAIqetNEk/hqdefault.jpg",
        status = WindowsMediaControls.Status.PLAYING,
        hasPrevious = true,
        hasNext = true,
    )
    Thread.sleep(2_000)
    System.err.println("[diag] metadata published; press media keys within 25 s")
    Thread.sleep(25_000)
    System.err.println("[diag] done")
    kotlin.system.exitProcess(0)
}
