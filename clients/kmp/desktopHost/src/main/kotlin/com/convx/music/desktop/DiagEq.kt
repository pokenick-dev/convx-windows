package com.convx.music.desktop

import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameFilter
import org.bytedeco.javacv.Frame
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

/** Equalizer filter check: a 1 kHz tone through the same FFmpeg chain the deck uses. `:desktopHost:diagEq`. */
fun main() {
    val rate = 48_000
    fun peakThrough(graph: String, frequency: Double): Double {
        val filter = FFmpegFrameFilter(graph, 2).apply {
            sampleRate = rate
            sampleFormat = avutil.AV_SAMPLE_FMT_S16
            start()
        }
        var peak = 0
        repeat(20) { block ->
            val samples = ShortArray(1_024 * 2)
            for (i in 0 until 1_024) {
                val t = (block * 1_024 + i).toDouble() / rate
                val value = (sin(2 * PI * frequency * t) * 16_000).toInt().toShort()
                samples[i * 2] = value
                samples[i * 2 + 1] = value
            }
            val frame = Frame().apply {
                sampleRate = rate
                audioChannels = 2
                this.samples = arrayOf(ShortBuffer.wrap(samples))
            }
            filter.push(frame)
            while (true) {
                val out = filter.pullSamples() ?: break
                val buffer = out.samples?.firstOrNull() as? ShortBuffer ?: continue
                if (block > 5) for (i in 0 until buffer.remaining()) peak = maxOf(peak, abs(buffer.get(buffer.position() + i).toInt()))
            }
        }
        filter.stop()
        filter.release()
        return peak.toDouble()
    }
    val tail = ",aformat=sample_fmts=s16:channel_layouts=stereo"
    val flat = peakThrough("anull$tail", 1_000.0)
    val cut = peakThrough("equalizer=f=1000.00:t=q:w=1.41:g=-12.00$tail", 1_000.0)
    val boostWithHeadroom = peakThrough("volume=-6.00dB,equalizer=f=1000.00:t=q:w=1.41:g=6.00$tail", 1_000.0)
    fun db(value: Double) = 20 * log10(value / flat)
    System.err.println("[diag] flat peak=$flat")
    System.err.println("[diag] 1 kHz -12 dB band: %.1f dB".format(db(cut)))
    System.err.println("[diag] 1 kHz +6 dB band with -6 dB headroom: %.1f dB".format(db(boostWithHeadroom)))
}
