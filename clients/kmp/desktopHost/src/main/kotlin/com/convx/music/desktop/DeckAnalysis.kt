package com.convx.music.desktop

import com.convx.music.playback.TrackAnalysisGenerator
import com.convx.music.playback.smart.TrackAnalysis
import java.nio.ShortBuffer
import java.util.concurrent.Executors

/**
 * Builds the AutoMix analysis (tempo, beats, energy, key) of one play from the deck's decoded 16-bit
 * stereo samples, like the Android app's audio processor. The DSP runs on its own thread so the audio
 * thread only copies samples; [onReady] gets the result once the track was decoded from start to end
 * without a jump (a seek or a start mid-track abandons it, since the analysis would be wrong).
 */
internal class DeckAnalysis(
    identity: String,
    private val expectedDurationMs: Long?,
    private val onReady: (TrackAnalysis) -> Unit,
) {
    private val generator = TrackAnalysisGenerator(identity, SAMPLE_RATE)
    @Volatile private var abandoned = false
    @Volatile private var finished = false

    fun accept(samples: ShortBuffer, count: Int) {
        if (abandoned || finished) return
        val frames = count / 2
        val mono = FloatArray(frames)
        val start = samples.position()
        for (frame in 0 until frames) {
            val left = samples.get(start + frame * 2).toInt()
            val right = samples.get(start + frame * 2 + 1).toInt()
            mono[frame] = (left + right) / 65_536f
        }
        worker.execute { if (!abandoned) runCatching { generator.acceptMonoSamples(mono) }.onFailure { abandoned = true } }
    }

    fun finish() {
        if (abandoned || finished) return
        finished = true
        worker.execute {
            if (abandoned) return@execute
            val analysis = runCatching { generator.finish(expectedDurationMs?.takeIf { it > 0L }?.div(1_000.0)) }.getOrNull()
            if (analysis != null) onReady(analysis)
        }
    }

    /** Drops this play's analysis, unless the track already reached its end (stopping it then is fine). */
    fun abandon() {
        if (!finished) abandoned = true
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        val worker = Executors.newSingleThreadExecutor { Thread(it, "convx-analysis").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    }
}
