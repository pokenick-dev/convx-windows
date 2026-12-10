package com.convx.music.desktop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.convx.music.catalog.CatalogEntry
import com.convx.music.desktop.DesktopPlayStats
import com.convx.music.desktop.Listen
import com.convx.music.desktop.StatsPeriod
import com.convx.music.desktop.summarize
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.PlaybackTrackSnapshot
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StatsUiTest {
    private val dir: File = Files.createTempDirectory("convx-stats").toFile()
    private val file = dir.toPath().resolve("stats.jsonl")

    @AfterTest
    fun tearDown() { dir.deleteRecursively() }

    private fun snapshot(id: String, position: Long, playing: Boolean = true, artists: List<String> = listOf("Artista $id"), index: Int = 0) =
        PlaybackSnapshot.EMPTY.copy(
            track = PlaybackTrackSnapshot(id, "Canción $id", artists), phase = PlaybackPhase.READY,
            playWhenReady = playing, isPlaying = playing, positionMs = position, durationMs = 200_000, mediaItemIndex = index, mediaItemCount = 3,
        )

    /** Plays [id] from 0 to [seconds], a snapshot per second. */
    private fun DesktopPlayStats.listen(id: String, seconds: Int, index: Int = 0, artists: List<String> = listOf("Artista $id")) {
        for (s in 0..seconds) onPlayback(snapshot(id, s * 1_000L, artists = artists, index = index))
    }

    @Test
    fun songsCountAfterThirtySecondsOfRealListeningAndAreKept() {
        var clock = 1_000_000_000_000L
        val stats = DesktopPlayStats(file) { clock }
        stats.listen("a", 45)
        stats.listen("b", 20, index = 1) // too short: skipped
        assertEquals(listOf("a"), stats.listens.value.map { it.id }, "a is saved when b starts")
        assertEquals(45_000, stats.listens.value.single().ms)

        // Seeking ahead or sitting paused isn't listening.
        stats.onPlayback(snapshot("c", 0, index = 2))
        stats.onPlayback(snapshot("c", 150_000, index = 2))
        for (s in 0..100) stats.onPlayback(snapshot("c", 150_000, playing = false, index = 2))
        stats.flush()
        assertEquals(listOf("a"), stats.listens.value.map { it.id })

        // Repeat one: the same song played again counts again.
        clock += 1_000
        stats.listen("a", 40)
        stats.listen("a", 40)
        stats.flush()
        assertEquals(3, stats.listens.value.count { it.id == "a" })

        // Saved on disk, one line per listen, and read back by a new instance.
        assertEquals(3, Files.readAllLines(file).size)
        assertEquals(stats.listens.value, DesktopPlayStats(file).listens.value)

        stats.clear()
        assertTrue(stats.listens.value.isEmpty())
        assertTrue(DesktopPlayStats(file).listens.value.isEmpty())
    }

    @Test
    fun summariesRankByPlaysAndRespectThePeriod() {
        val day = 86_400_000L
        val now = 100 * day
        fun l(id: String, daysAgo: Long, ms: Long = 60_000, artists: List<String> = listOf("Ana")) =
            Listen(now - daysAgo * day, "youtube_music", id, "T$id", artists, null, ms)
        val listens = listOf(
            l("x", 1), l("x", 2), l("x", 3), l("y", 1, artists = listOf("Ana", "Beto")), l("y", 2, artists = listOf("ana")),
            l("z", 1, ms = 600_000, artists = listOf("Beto")), l("old", 40, artists = listOf("Carla")),
        )
        val week = summarize(listens, StatsPeriod.WEEK, now)
        assertEquals(6, week.plays)
        assertEquals(listOf("x", "y", "z"), week.songs.map { it.listen.id })
        assertEquals(listOf(3, 2, 1), week.songs.map { it.plays })
        assertEquals(listOf("Ana" to 5, "Beto" to 2), week.artists.map { it.name to it.plays }, "same artist whatever the case")
        assertEquals(3, week.days)
        assertEquals(60_000L * 5 + 600_000, week.totalMs)

        val all = summarize(listens, StatsPeriod.ALL, now)
        assertEquals(7, all.plays)
        assertTrue(all.artists.any { it.name == "Carla" })
        assertEquals("3 h 05 min", listeningTime(185 * 60_000L))
        assertEquals("12 min", listeningTime(12 * 60_000L + 30_000))
        assertEquals("45 s", listeningTime(45_000))
    }

    @Test
    fun thePageShowsTotalsRankingsAndPlaysTheTopSongs() = runComposeUiTest {
        val stats = DesktopPlayStats(file)
        stats.listen("a", 40, index = 0); stats.listen("b", 40, index = 1); stats.listen("a", 40, index = 2); stats.flush()
        var played: List<CatalogEntry.Track> = emptyList()
        var artist: String? = null
        val actions = BrowserActions(
            openEntry = {}, playTracks = { t, _, _ -> played = t }, enqueue = {}, isSaved = { false },
            isPending = { false }, setSaved = { _, _ -> }, addToPlaylist = {}, loadMore = {}, goBack = {},
            selectHomeFilter = {}, selectSearchFilter = {}, retry = {},
        )
        setContent { ConvxDesktopTheme { StatsPage(stats, actions, { artist = it }, playingTrackId = null, bottomInset = 0.dp) } }
        waitForIdle()
        onNodeWithText("2 min").assertExists() // 3 × 40 s
        onNodeWithText("Reproducciones").assertExists()
        onNodeWithText("Canciones más escuchadas").assertExists()
        onNodeWithText("2 reproducciones").assertExists() // a's row
        onNodeWithText("Reproducir las más escuchadas").performClick()
        assertEquals(listOf("Canción a", "Canción b"), played.map { it.title })

        onAllNodesWithText("Artista a")[0].performClick() // the artists list comes before the songs
        assertEquals("Artista a", artist)

        onNodeWithText("Borrar estadísticas").performClick()
        onNodeWithText("Borrar").performClick()
        waitForIdle()
        onNodeWithText("Todavía no hay escuchas", substring = true).assertExists()
        onAllNodesWithText("Reproducciones").assertCountEquals(0)
    }
}
