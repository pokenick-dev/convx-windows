package com.convx.music.desktop.ui

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Window

private interface Dwmapi : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: IntByReference, size: Int): Int
}

private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
private const val DWMWA_BORDER_COLOR = 34
private const val DWMWA_CAPTION_COLOR = 35
private const val DWMWA_TEXT_COLOR = 36

/**
 * Windows 10/11 draws the native title bar light by default; ask DWM for the dark variant and
 * tint the caption with the app background so the chrome blends into the Convx window.
 * Best effort: older Windows builds just ignore the attributes.
 */
fun applyDarkTitleBar(window: Window) {
    if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
    runCatching {
        val dwm = Native.load("dwmapi", Dwmapi::class.java)
        val hwnd = WinDef.HWND(Native.getWindowPointer(window) ?: return)
        fun set(attribute: Int, value: Int) = dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4)
        set(DWMWA_USE_IMMERSIVE_DARK_MODE, 1)
        // COLORREF is 0x00BBGGRR.
        set(DWMWA_CAPTION_COLOR, 0x00121212)
        set(DWMWA_BORDER_COLOR, 0x00262626)
        set(DWMWA_TEXT_COLOR, 0x00F2F2F2)
    }.onFailure { System.err.println("[ui] dark title bar unavailable: ${it.message}") }
}

private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
private const val DWMWCP_ROUND = 2

/** A borderless popup (the mini player): dark, with Windows 11's rounded corners and a thin border. */
fun applyPanelChrome(window: Window) {
    if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
    runCatching {
        val dwm = Native.load("dwmapi", Dwmapi::class.java)
        val hwnd = WinDef.HWND(Native.getWindowPointer(window) ?: return)
        fun set(attribute: Int, value: Int) = dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4)
        set(DWMWA_USE_IMMERSIVE_DARK_MODE, 1)
        set(DWMWA_WINDOW_CORNER_PREFERENCE, DWMWCP_ROUND)
        set(DWMWA_BORDER_COLOR, 0x003A3A3C)
    }
}
