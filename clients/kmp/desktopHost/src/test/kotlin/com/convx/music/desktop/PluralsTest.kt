package com.convx.music.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class PluralsTest {
    @Test
    fun singularOnlyForOne() {
        assertEquals("0 canciones", songs(0))
        assertEquals("1 canción", songs(1))
        assertEquals("2 canciones", songs(2))
        assertEquals("1 carpeta", count(1, "carpeta", "carpetas"))
        assertEquals("12 archivos", count(12, "archivo", "archivos"))
    }
}
