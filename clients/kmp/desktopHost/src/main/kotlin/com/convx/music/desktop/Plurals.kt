package com.convx.music.desktop

/** "1 canción", "3 canciones": a count with the noun in singular or plural. */
internal fun count(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"

internal fun songs(n: Int): String = count(n, "canción", "canciones")
