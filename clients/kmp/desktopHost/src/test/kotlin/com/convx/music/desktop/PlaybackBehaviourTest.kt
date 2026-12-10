package com.convx.music.desktop

import com.convx.music.playback.PlaybackAudioQuality
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackRepeatMode
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackSettings
import com.music.innertube.InnertubeAudioQuality
import com.music.innertube.InnertubeStreamPreferences
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The real desktop controller and FFmpeg deck playing short generated WAV files (at volume 0): repeat
 * modes, shuffle, what survives a restart, skip silence, audio quality and "Reintentar audio".
 */
class PlaybackBehaviourTest {
    private val dir: File = Files.createTempDirectory("convx-playback").toFile()
    private val controllers = mutableListOf<DesktopPlaybackController>()

    @AfterTest
    fun tearDown() {
        controllers.forEach { onEdt { it.release() } }
        dir.deleteRecursively()
    }

    private fun tone(id: String, ms: Long) = writeWav(File(dir, "$id.wav"), ms to true)

    private fun controller(
        resolver: FileResolver,
        settings: MemorySettings = MemorySettings(),
        checkpoints: MemoryCheckpoints = MemoryCheckpoints(),
    ) = onEdt { DesktopPlaybackController(resolver, settings, checkpoints) }.also { controllers += it }

    private fun DesktopPlaybackController.ids() = queueSnapshot.value.entries.map { it.id }

    @Test
    fun repeatOffPlaysTheQueueOnceAndStops() {
        val resolver = FileResolver(listOf("a", "b", "c").associateWith { tone(it, 600) })
        val player = controller(resolver)
        onEdt { player.playQueue(listOf(request("a"), request("b"), request("c")), 0) }
        waitFor("queue finished") { player.playbackSnapshot.value.let { it.mediaItemIndex == 2 && it.phase == PlaybackPhase.ENDED } }
        Thread.sleep(1_200)
        assertEquals(listOf("a", "b", "c"), resolver.starts.toList())
        assertTrue(!player.playbackSnapshot.value.isPlaying)
    }

    @Test
    fun repeatAllStartsOverAfterTheLastTrack() {
        val resolver = FileResolver(listOf("a", "b").associateWith { tone(it, 500) })
        val player = controller(resolver)
        onEdt {
            player.setRepeatMode(PlaybackRepeatMode.ALL)
            player.playQueue(listOf(request("a"), request("b")), 0)
        }
        waitFor("wrapped around") { resolver.starts.size >= 4 }
        assertEquals(listOf("a", "b", "a", "b"), resolver.starts.take(4))
        assertTrue(player.playbackSnapshot.value.canSkipNext, "repeat all can always skip forward")
    }

    @Test
    fun repeatOneReplaysTheSameTrack() {
        val resolver = FileResolver(listOf("a", "b").associateWith { tone(it, 500) })
        val player = controller(resolver)
        onEdt {
            player.setRepeatMode(PlaybackRepeatMode.ONE)
            player.playQueue(listOf(request("a"), request("b")), 0)
        }
        waitFor("replayed twice") { resolver.starts.size >= 3 }
        assertEquals(listOf("a", "a", "a"), resolver.starts.take(3))
        // Skipping by hand still moves on.
        onEdt { player.requestSkip(forward = true) }
        waitFor("skipped to b") { player.playbackSnapshot.value.track?.id == "b" }
    }

    @Test
    fun shuffleKeepsTheCurrentTrackAndOffRestoresTheOrder() {
        val ids = (1..12).map { "t$it" }
        val resolver = FileResolver(ids.associateWith { tone(it, 4_000) }.filterKeys { it == "t4" })
        val player = controller(resolver)
        onEdt { player.playQueue(ids.map { request(it) }, 3) }
        waitFor("t4 playing") { player.playbackSnapshot.value.isPlaying }

        onEdt { player.setShuffleEnabled(true) }
        val shuffled = player.ids()
        assertEquals("t4", shuffled.first(), "the playing track stays first")
        assertEquals(ids.toSet(), shuffled.toSet())
        assertNotEquals(ids, shuffled)
        assertEquals(0, player.queueSnapshot.value.currentIndex)
        assertEquals("t4", player.playbackSnapshot.value.track?.id, "playback is not interrupted")
        assertEquals(1, resolver.starts.size)

        onEdt { player.setShuffleEnabled(false) }
        assertEquals(ids, player.ids())
        assertEquals(3, player.queueSnapshot.value.currentIndex)
        assertEquals(1, resolver.starts.size)
    }

    @Test
    fun startingAListWithShuffleOnMixesItAndStartsAtThePickedTrack() {
        val ids = (1..10).map { "s$it" }
        val resolver = FileResolver(mapOf("s7" to tone("s7", 3_000)))
        val player = controller(resolver)
        onEdt { player.setShuffleEnabled(true) }
        onEdt { player.playQueue(ids.map { request(it) }, 6) }
        assertEquals("s7", player.ids().first())
        assertEquals(ids.toSet(), player.ids().toSet())
        waitFor("s7 plays") { player.playbackSnapshot.value.track?.id == "s7" && player.playbackSnapshot.value.isPlaying }
        onEdt { player.setShuffleEnabled(false) }
        assertEquals(ids, player.ids())
    }

    @Test
    fun repeatAndShuffleAreRememberedAfterARestart() {
        val ids = (1..8).map { "r$it" }
        val checkpoints = MemoryCheckpoints()
        val resolver = FileResolver(mapOf("r2" to tone("r2", 3_000)))
        val first = controller(resolver, checkpoints = checkpoints)
        onEdt {
            first.playQueue(ids.map { request(it) }, 1)
            first.setRepeatMode(PlaybackRepeatMode.ALL)
            first.setShuffleEnabled(true)
        }
        val shuffled = first.ids()
        onEdt { first.pause() }
        onEdt { first.release() }
        waitFor("checkpoint saved") { checkpoints.flow.value.shuffleEnabled && checkpoints.flow.value.repeatMode == PlaybackRepeatMode.ALL }

        val second = controller(FileResolver(emptyMap()), checkpoints = checkpoints)
        waitFor("restored") { second.queueSnapshot.value.entries.size == ids.size }
        val restored = second.playbackSnapshot.value
        assertEquals(PlaybackRepeatMode.ALL, restored.repeatMode)
        assertTrue(restored.shuffleEnabled)
        assertEquals(shuffled, second.ids())
        assertEquals("r2", restored.track?.id)
        assertTrue(!restored.isPlaying, "a restart never starts audio by itself")

        // Turning shuffle off after the restart brings back the order the list was started in.
        onEdt { second.setShuffleEnabled(false) }
        assertEquals(ids, second.ids())
        assertEquals("r2", second.playbackSnapshot.value.track?.id)
        assertEquals(1, second.queueSnapshot.value.currentIndex)
    }

    @Test
    fun skipSilenceDropsLongSilentStretches() {
        fun timeToEnd(skip: Boolean): Long {
            val file = writeWav(File(dir, "gap-$skip.wav"), 400L to true, 4_000L to false, 400L to true)
            val resolver = FileResolver(mapOf("g" to file))
            val settings = MemorySettings(PlaybackSettings(volume = 0f, skipSilence = skip))
            val player = controller(resolver, settings)
            Thread.sleep(200) // settings collected
            onEdt { player.playQueue(listOf(request("g")), 0) }
            waitFor("ready") { player.playbackSnapshot.value.isPlaying }
            val started = System.currentTimeMillis()
            waitFor("ended", timeoutMs = 20_000) { player.playbackSnapshot.value.phase == PlaybackPhase.ENDED }
            return System.currentTimeMillis() - started
        }
        val normal = timeToEnd(skip = false)
        val skipped = timeToEnd(skip = true)
        assertTrue(normal > 4_300, "without skip silence the 4.8 s file takes its length (took $normal ms)")
        assertTrue(skipped < 2_000, "skip silence leaves 0.8 s of tone + 0.25 s of pause (took $skipped ms)")
    }

    @Test
    fun skipSilenceCanBeSwitchedWhilePlaying() {
        val file = writeWav(File(dir, "long-gap.wav"), 300L to true, 8_000L to false, 300L to true)
        val settings = MemorySettings()
        val player = controller(FileResolver(mapOf("g" to file)), settings)
        onEdt { player.playQueue(listOf(request("g")), 0) }
        waitFor("in the silence") { player.playbackSnapshot.value.positionMs > 1_000 }
        val switchedAt = System.currentTimeMillis()
        settings.flow.value = settings.flow.value.copy(skipSilence = true)
        waitFor("ended", timeoutMs = 10_000) { player.playbackSnapshot.value.phase == PlaybackPhase.ENDED }
        assertTrue(System.currentTimeMillis() - switchedAt < 2_500, "the rest of the gap is skipped")
    }

    @Test
    fun audioQualityReachesTheStreamResolver() {
        val settings = MemorySettings()
        controller(FileResolver(emptyMap()), settings)
        for ((quality, expected) in listOf(
            PlaybackAudioQuality.LOW to InnertubeAudioQuality.LOW,
            PlaybackAudioQuality.HIGH to InnertubeAudioQuality.HIGH,
            PlaybackAudioQuality.AUTO to InnertubeAudioQuality.AUTO,
        )) {
            settings.flow.value = settings.flow.value.copy(audioQuality = quality)
            waitFor("quality $quality applied") { InnertubeStreamPreferences.quality == expected }
        }
    }

    @Test
    fun retryAudioResumesWhereTheTrackWas() {
        val resolver = FileResolver(mapOf("a" to tone("a", 6_000)))
        val player = controller(resolver)
        onEdt { player.playQueue(listOf(request("a")), 0) }
        waitFor("past 1.5 s") { player.playbackSnapshot.value.positionMs > 1_500 }
        val before = player.playbackSnapshot.value.positionMs
        onEdt { player.retryCurrent() }
        waitFor("playing again") { resolver.starts.size == 2 && player.playbackSnapshot.value.isPlaying }
        val after = player.playbackSnapshot.value.positionMs
        assertTrue(after >= before - 300, "resumed at $after ms, was at $before ms")
    }

    @Test
    fun aTrackThatCannotPlayShowsWhyAndRetryWorksOnceItCan() {
        val files = mutableMapOf<String, File>()
        val resolver = object : com.convx.music.playback.AudioStreamResolver {
            var attempts = 0
            override suspend fun resolve(track: PlaybackRequestTrack) = run {
                attempts++
                files[track.id]?.let { Result.success(com.convx.music.playback.PlaybackAudioStream(it.absolutePath, "audio/wav", null, 0)) }
                    ?: Result.failure(java.io.IOException("offline"))
            }
        }
        val player = onEdt { DesktopPlaybackController(resolver, MemorySettings(), MemoryCheckpoints()) }.also { controllers += it }
        onEdt { player.playQueue(listOf(request("x")), 0) }
        waitFor("error shown") { player.playbackSnapshot.value.errorMessage != null }
        assertEquals("No se pudo iniciar la reproducción.", player.playbackSnapshot.value.errorMessage)
        files["x"] = tone("x", 2_000)
        onEdt { player.retryCurrent() }
        waitFor("plays after retry") { player.playbackSnapshot.value.isPlaying && player.playbackSnapshot.value.errorMessage == null }
        assertEquals(2, resolver.attempts)
    }
}
