package com.convx.music.desktop

import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSettings
import com.convx.music.playback.PlaybackTrackAnalysisRepository
import com.convx.music.playback.smart.TrackAnalysis
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Crossfade and AutoMix with the real controller and FFmpeg decks (volume 0): the next track starts
 * before the current one ends, both overlap with equal-power gains, and the analysis AutoMix needs is
 * built from a track that was played through and saved.
 */
class CrossfadeTest {
    private val dir: File = Files.createTempDirectory("convx-crossfade").toFile()
    private val controllers = mutableListOf<DesktopPlaybackController>()

    @AfterTest
    fun tearDown() {
        controllers.forEach { onEdt { it.release() } }
        dir.deleteRecursively()
    }

    private fun tone(id: String, ms: Long) = writeWav(File(dir, "$id.wav"), ms to true)

    private fun crossfade(fadeMs: Long = 2_000L, autoMix: Boolean = false) = MemorySettings(
        PlaybackSettings(volume = 0f, crossfadeEnabled = true, crossfadeDurationMs = fadeMs, autoMixEnabled = autoMix),
    )

    private fun controller(
        resolver: FileResolver,
        settings: MemorySettings,
        analysis: PlaybackTrackAnalysisRepository? = null,
    ) = onEdt { DesktopPlaybackController(resolver, settings, MemoryCheckpoints(), trackAnalysisRepository = analysis) }
        .also { controllers += it }

    @Test
    fun theNextTrackFadesInBeforeTheCurrentOneEnds() {
        val resolver = FileResolver(mapOf("a" to tone("a", 12_000), "b" to tone("b", 12_000)))
        val player = controller(resolver, crossfade(fadeMs = 2_000L))
        val started = System.currentTimeMillis()
        onEdt { player.playQueue(listOf(request("a"), request("b")), 0) }

        // Both decks are heard together during the fade, one going down while the other comes up.
        var overlap: Pair<Double, Double?>? = null
        waitFor("overlap", timeoutMs = 20_000) {
            player.transitionGains().takeIf { it.second != null && it.first in 0.2..0.9 }?.also { overlap = it } != null
        }
        val switchedAfter = System.currentTimeMillis() - started
        val (incoming, outgoing) = overlap!!
        assertTrue(outgoing!! in 0.2..0.99, "outgoing $outgoing")
        assertTrue(incoming * incoming + outgoing * outgoing in 0.85..1.15, "equal power: $incoming / $outgoing")
        assertEquals("b", player.playbackSnapshot.value.track?.id, "b is the current track as soon as it starts")
        assertEquals(1, player.playbackSnapshot.value.mediaItemIndex)
        assertTrue(switchedAfter < 11_800, "b started before a ended (${switchedAfter} ms)")

        waitFor("fade over", timeoutMs = 8_000) { player.transitionGains().let { it.first == 1.0 && it.second == null } }
        assertEquals(listOf("a", "b"), resolver.starts.toList(), "b was resolved once, ahead of time")
        assertTrue(player.playbackSnapshot.value.isPlaying)
    }

    @Test
    fun withoutCrossfadeTheTrackPlaysToItsEnd() {
        val resolver = FileResolver(mapOf("a" to tone("a", 3_000), "b" to tone("b", 3_000)))
        val player = controller(resolver, MemorySettings())
        val started = System.currentTimeMillis()
        onEdt { player.playQueue(listOf(request("a"), request("b")), 0) }
        var sawOverlap = false
        waitFor("b playing") {
            if (player.transitionGains().second != null) sawOverlap = true
            player.playbackSnapshot.value.track?.id == "b"
        }
        assertTrue(System.currentTimeMillis() - started >= 2_700, "a played to its end")
        assertTrue(!sawOverlap)
    }

    @Test
    fun skippingDuringTheFadeStopsTheOutgoingTrack() {
        val resolver = FileResolver(listOf("a", "b", "c").associateWith { tone(it, 12_000) })
        val player = controller(resolver, crossfade(fadeMs = 3_000L))
        onEdt { player.playQueue(listOf(request("a"), request("b"), request("c")), 0) }
        waitFor("fading", timeoutMs = 20_000) { player.transitionGains().second != null }
        onEdt { player.requestSkip(forward = true) }
        assertNull(player.transitionGains().second, "the outgoing deck is gone at once")
        waitFor("c playing") { player.playbackSnapshot.value.let { it.track?.id == "c" && it.isPlaying } }
        assertEquals(1.0, player.transitionGains().first)
    }

    @Test
    fun pausingHoldsTheMixWhereItIs() {
        val resolver = FileResolver(mapOf("a" to tone("a", 12_000), "b" to tone("b", 12_000)))
        val player = controller(resolver, crossfade(fadeMs = 4_000L))
        onEdt { player.playQueue(listOf(request("a"), request("b")), 0) }
        waitFor("mid fade", timeoutMs = 20_000) { player.transitionGains().let { it.second != null && it.first > 0.3 } }
        onEdt { player.pause() }
        Thread.sleep(150)
        val held = player.transitionGains()
        Thread.sleep(1_000)
        assertEquals(held, player.transitionGains(), "no progress while paused")
        assertTrue(held.second != null)
        onEdt { player.play() }
        waitFor("fade over") { player.transitionGains().second == null }
        assertTrue(player.playbackSnapshot.value.isPlaying)
    }

    @Test
    fun aSingleTrackHasNothingToFadeIntoAndSimplyEnds() {
        // A one-track queue has nothing to fade into: it simply ends.
        val resolver = FileResolver(mapOf("solo" to tone("solo", 2_500)))
        val player = controller(resolver, crossfade())
        onEdt { player.playQueue(listOf(request("solo")), 0) }
        waitFor("ended") { player.playbackSnapshot.value.phase == PlaybackPhase.ENDED }
        assertNull(player.transitionGains().second)
    }

    @Test
    fun autoMixLearnsTheTempoOfATrackPlayedThroughAndUsesItNextTime() {
        val repository = MemoryAnalysis()
        val beats = writeBeats(File(dir, "beats.wav"), bpm = 120, seconds = 16)
        val resolver = FileResolver(mapOf("beats" to beats, "next" to tone("next", 16_000)))
        val player = controller(resolver, crossfade(fadeMs = 2_000L, autoMix = true), repository)
        onEdt { player.playQueue(listOf(request("beats"), request("next")), 0) }

        waitFor("analysis saved", timeoutMs = 30_000) { repository.saved.containsKey("youtube_music:beats") }
        val analysis = repository.saved.getValue("youtube_music:beats")
        assertEquals(TrackAnalysis.STATUS_READY, analysis.status)
        assertTrue(analysis.bpm in 115.0..125.0 || analysis.bpm in 57.5..62.5 || analysis.bpm in 230.0..250.0, "tempo ${analysis.bpm}")
        assertTrue(analysis.energyCurve.isNotEmpty())
        waitFor("next playing") { player.playbackSnapshot.value.track?.id == "next" }

        // A second controller (another session) reads it back instead of analysing again.
        val again = controller(FileResolver(mapOf("beats" to beats)), crossfade(autoMix = true), repository)
        val savesBefore = repository.saves("youtube_music:beats")
        onEdt { again.playQueue(listOf(request("beats")), 0) }
        waitFor("ended", timeoutMs = 30_000) { again.playbackSnapshot.value.phase == PlaybackPhase.ENDED }
        Thread.sleep(500)
        assertEquals(1, savesBefore)
        assertEquals(savesBefore, repository.saves("youtube_music:beats"), "not analysed twice")
    }

    @Test
    fun seekingDuringAPlayLeavesNoHalfAnalysis() {
        val repository = MemoryAnalysis()
        val beats = writeBeats(File(dir, "beats2.wav"), bpm = 120, seconds = 16)
        val player = controller(FileResolver(mapOf("b2" to beats)), crossfade(autoMix = true), repository)
        onEdt { player.playQueue(listOf(request("b2")), 0) }
        waitFor("playing") { player.playbackSnapshot.value.isPlaying && player.playbackSnapshot.value.positionMs > 1_000 }
        onEdt { player.seekTo(9_000) }
        waitFor("ended", timeoutMs = 30_000) { player.playbackSnapshot.value.phase == PlaybackPhase.ENDED }
        Thread.sleep(800)
        assertTrue(repository.saved.isEmpty(), "a play with a jump is not analysed")
    }

    /** Short noise bursts on every beat (what a beat tracker needs), silence in between. */
    private fun writeBeats(file: File, bpm: Int, seconds: Int): File {
        val rate = 48_000
        val frames = rate * seconds
        val beatFrames = rate * 60 / bpm
        val random = java.util.Random(7)
        val data = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            val sinceBeat = frame % beatFrames
            val value = if (sinceBeat < rate / 25) {
                val decay = 1.0 - sinceBeat.toDouble() / (rate / 25)
                ((random.nextDouble() * 2 - 1) * 20_000 * decay + Math.sin(2 * Math.PI * 60.0 * frame / rate) * 8_000 * decay).toInt().toShort()
            } else 0
            data.putShort(value); data.putShort(value)
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + frames * 4); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2); putInt(rate); putInt(rate * 4); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(frames * 4)
        }
        file.outputStream().use { it.write(header.array()); it.write(data.array()) }
        return file
    }

    private class MemoryAnalysis : PlaybackTrackAnalysisRepository {
        val saved = ConcurrentHashMap<String, TrackAnalysis>()
        private val log = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun saves(identity: String) = log.count { it == identity }
        override suspend fun get(trackIdentity: String): TrackAnalysis? = saved[trackIdentity]
        override suspend fun save(trackIdentity: String, analysis: TrackAnalysis) {
            log += trackIdentity
            saved[trackIdentity] = analysis
        }
        override suspend fun remove(trackIdentity: String) { saved.remove(trackIdentity) }
    }
}
