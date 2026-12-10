package com.convx.music.desktop

import androidx.room.Room
import com.convx.music.playback.PlaybackAudioQuality
import com.convx.music.playback.PlaybackCheckpoint
import com.convx.music.playback.PlaybackRepeatMode
import com.convx.music.playback.data.PlaybackSettingsDatabase
import com.convx.music.playback.data.RoomPlaybackCheckpointRepository
import com.convx.music.playback.data.RoomPlaybackSettingsRepository
import com.convx.music.playback.data.buildPlaybackSettingsDatabase
import com.convx.music.playback.presentation.PlaybackSettingsStateHolder
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Bloque 4 settings and the shuffle/repeat state written to the same SQLite file the app uses, then read back. */
class SettingsPersistenceTest {
    private val dir: File = Files.createTempDirectory("convx-settings").toFile()
    private val dbFile = File(dir, "client-playback-settings.db")

    @AfterTest
    fun tearDown() { dir.deleteRecursively() }

    private fun <T> withDatabase(block: (PlaybackSettingsDatabase) -> T): T {
        val db = buildPlaybackSettingsDatabase(Room.databaseBuilder<PlaybackSettingsDatabase>(dbFile.absolutePath))
        return try { block(db) } finally { db.close() }
    }

    @Test
    fun everySettingSurvivesARestart() {
        withDatabase { db ->
            val repository = RoomPlaybackSettingsRepository(db.playbackSettingsDao())
            val holder = PlaybackSettingsStateHolder(repository)
            holder.setAudioQuality(PlaybackAudioQuality.LOW)
            holder.setSkipSilence(true)
            holder.setHideExplicit(true)
            holder.setHideVideoSongs(true)
            holder.setLyricsOffset(750)
            holder.setNormalizeVolume(false)
            holder.setVolume(0.4f)
            holder.setContentLocale("en", "US")
            waitFor("all written") {
                runBlocking { repository.getSettings() }.let { it.contentCountry == "US" && it.lyricsOffsetMs == 750L && it.volume == 0.4f }
            }
        }
        withDatabase { db ->
            val restored = runBlocking { RoomPlaybackSettingsRepository(db.playbackSettingsDao()).getSettings() }
            assertEquals(PlaybackAudioQuality.LOW, restored.audioQuality)
            assertTrue(restored.skipSilence && restored.hideExplicit && restored.hideVideoSongs)
            assertEquals(750L, restored.lyricsOffsetMs)
            assertTrue(!restored.normalizeVolume)
            assertEquals(0.4f, restored.volume)
            assertEquals("en" to "US", restored.contentLanguage to restored.contentCountry)
        }
    }

    @Test
    fun lyricsOffsetStaysWithinFiveSeconds() {
        withDatabase { db ->
            val repository = RoomPlaybackSettingsRepository(db.playbackSettingsDao())
            val holder = PlaybackSettingsStateHolder(repository)
            holder.setLyricsOffset(99_000)
            waitFor("clamped up") { runBlocking { repository.getSettings() }.lyricsOffsetMs == 5_000L }
            holder.setLyricsOffset(-99_000)
            waitFor("clamped down") { runBlocking { repository.getSettings() }.lyricsOffsetMs == -5_000L }
            holder.setLyricsOffset(-250)
            waitFor("small step") { runBlocking { repository.getSettings() }.lyricsOffsetMs == -250L }
        }
    }

    @Test
    fun shuffleRepeatAndTheOriginalOrderSurviveARestart() {
        val queue = (1..6).map { request("q$it") }
        val shuffled = listOf(2, 0, 5, 1, 4, 3).map(queue::get)
        withDatabase { db ->
            runBlocking {
                RoomPlaybackCheckpointRepository(db.playbackCheckpointDao()).saveCheckpoint(
                    PlaybackCheckpoint(shuffled, 0, 12_000, PlaybackRepeatMode.ONE, true, unshuffledOrder = listOf(1, 3, 0, 5, 4, 2)),
                )
            }
        }
        withDatabase { db ->
            val restored = runBlocking { RoomPlaybackCheckpointRepository(db.playbackCheckpointDao()).getCheckpoint() }
            assertEquals(shuffled, restored.queue)
            assertEquals(PlaybackRepeatMode.ONE, restored.repeatMode)
            assertTrue(restored.shuffleEnabled)
            assertEquals(12_000, restored.positionMs)
            assertEquals(queue, restored.unshuffledOrder!!.map(restored.queue::get))
        }
    }

    @Test
    fun anOldCheckpointWithoutTheOriginalOrderStillLoads() {
        val old = PlaybackCheckpoint(listOf(request("a"), request("b")), 1, 0, PlaybackRepeatMode.ALL, true)
        withDatabase { db -> runBlocking { RoomPlaybackCheckpointRepository(db.playbackCheckpointDao()).saveCheckpoint(old) } }
        withDatabase { db ->
            val restored = runBlocking { RoomPlaybackCheckpointRepository(db.playbackCheckpointDao()).getCheckpoint() }
            assertEquals(old.queue, restored.queue)
            assertNull(restored.unshuffledOrder)
        }
        // Out-of-range or shuffle-off orders are dropped.
        assertNull(PlaybackCheckpoint(listOf(request("a")), 0, unshuffledOrder = listOf(0), shuffleEnabled = false).normalized().unshuffledOrder)
        assertEquals(listOf(0), PlaybackCheckpoint(listOf(request("a")), 0, shuffleEnabled = true, unshuffledOrder = listOf(7, 0, 0)).normalized().unshuffledOrder)
    }
}
