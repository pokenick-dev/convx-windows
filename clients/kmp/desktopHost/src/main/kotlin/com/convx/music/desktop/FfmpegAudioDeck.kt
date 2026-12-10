package com.convx.music.desktop

import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameFilter
import org.bytedeco.javacv.FFmpegFrameGrabber
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * One playback deck: FFmpeg decodes the stream (MP4/AAC, WebM/Opus, ...) to 16-bit stereo PCM,
 * which is written to a Java Sound line. All state is read by the controller through polling.
 */
internal class FfmpegAudioDeck {
    enum class Status { IDLE, LOADING, READY, ENDED, FAILED }

    @Volatile var status: Status = Status.IDLE
        private set
    @Volatile var positionMs: Long = 0L
        private set
    @Volatile var durationMs: Long? = null
        private set
    @Volatile var errorMessage: String? = null
        private set
    @Volatile var gain: Double = 1.0
    /** Crossfade curve on top of [gain] (1 = full); the controller moves it while two decks overlap. */
    @Volatile var fade: Double = 1.0
    /** Beat/energy analysis fed with this play's decoded audio (AutoMix), or null. Set before [load]. */
    @Volatile var analysis: DeckAnalysis? = null
    /** Drops near-silent stretches longer than [KEPT_SILENCE_MS] (the start of each one is kept). */
    @Volatile var skipSilence: Boolean = false

    /**
     * FFmpeg audio filter chain for the equalizer ("equalizer=…,…"), or null for none. Applied on the
     * decode thread; changing it rebuilds the filter on the next frame.
     */
    @Volatile var filterGraph: String? = null
    @Volatile private var playing = false

    private val seekRequestMs = AtomicLong(-1L)
    private var worker: Thread? = null
    @Volatile private var session = 0L

    fun load(url: String, startPositionMs: Long, playWhenReady: Boolean, analysis: DeckAnalysis? = null) {
        stop()
        this.analysis = analysis
        val mySession = ++session
        status = Status.LOADING
        positionMs = startPositionMs.coerceAtLeast(0L)
        durationMs = null
        errorMessage = null
        playing = playWhenReady
        seekRequestMs.set(-1L)
        // Large stack: FFmpeg decoders run on this thread and can use deep native stacks.
        worker = Thread(null, { run(url, startPositionMs, mySession) }, "convx-audio-$mySession", 64L * 1024 * 1024).apply {
            isDaemon = true
            start()
        }
    }

    fun play() { playing = true }

    fun pause() { playing = false }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        // The analysis needs the whole track in order; a jump breaks it for this play.
        analysis?.abandon()
        this.positionMs = target
        seekRequestMs.set(target)
        if (status == Status.ENDED) status = Status.READY
    }

    fun stop() {
        analysis?.abandon()
        analysis = null
        session++
        playing = false
        worker?.interrupt()
        worker = null
        status = Status.IDLE
        positionMs = 0L
        durationMs = null
    }

    private fun isCurrent(mySession: Long) = session == mySession && !Thread.currentThread().isInterrupted

    private fun run(url: String, startPositionMs: Long, mySession: Long) {
        var grabber: FFmpegFrameGrabber? = null
        var line: SourceDataLine? = null
        var filter: FFmpegFrameFilter? = null
        try {
            System.err.println("[audio] opening stream")
            grabber = FFmpegFrameGrabber(url).apply {
                setOption("user_agent", USER_AGENT)
                setOption("headers", "Origin: https://music.youtube.com\r\nReferer: https://music.youtube.com/\r\n")
                setOption("reconnect", "1")
                setOption("reconnect_streamed", "1")
                setOption("reconnect_on_network_error", "1")
                setOption("reconnect_delay_max", "5")
                setOption("rw_timeout", "20000000")
                // Decode on this (large-stack) Java thread only; no FFmpeg-internal worker threads.
                setOption("threads", "1")
                audioChannels = CHANNELS
                sampleRate = SAMPLE_RATE
                sampleFormat = avutil.AV_SAMPLE_FMT_S16
                start()
            }
            if (!isCurrent(mySession)) return
            durationMs = grabber.lengthInTime.takeIf { it > 0L }?.div(1_000L)
            if (startPositionMs > 0L) {
                analysis?.abandon()
                grabber.setAudioTimestamp(startPositionMs * 1_000L)
            }
            val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, CHANNELS, true, false)
            line = AudioSystem.getSourceDataLine(format).apply {
                open(format, SAMPLE_RATE * CHANNELS * 2 / 4)
            }
            System.err.println("[audio] ready: codec=${grabber.audioCodecName} duration=${durationMs}ms")
            status = Status.READY
            var bytes = ByteArray(0)
            var silentMs = 0L
            var activeGraph: String? = null
            while (isCurrent(mySession)) {
                val seek = seekRequestMs.getAndSet(-1L)
                if (seek >= 0L) {
                    line.flush()
                    grabber.setAudioTimestamp(seek * 1_000L)
                    positionMs = seek
                }
                if (!playing) {
                    if (line.isRunning) line.stop()
                    Thread.sleep(15)
                    continue
                }
                if (!line.isRunning) line.start()
                val frame = grabber.grabSamples()
                if (frame == null) {
                    analysis?.finish()
                    line.drain()
                    if (isCurrent(mySession)) {
                        durationMs?.let { positionMs = it }
                        status = Status.ENDED
                    }
                    return
                }
                val samples = frame.samples?.firstOrNull() as? ShortBuffer ?: continue
                val count = samples.remaining()
                analysis?.accept(samples, count)
                if (skipSilence) {
                    var peak = 0
                    for (index in 0 until count) {
                        val value = kotlin.math.abs(samples.get(samples.position() + index).toInt())
                        if (value > peak) peak = value
                    }
                    if (peak < SILENCE_PEAK) {
                        silentMs += count * 1_000L / (SAMPLE_RATE * CHANNELS)
                        if (silentMs > KEPT_SILENCE_MS) {
                            // The analysis already has these frames; only the output skips them.
                            if (frame.timestamp >= 0L) positionMs = frame.timestamp / 1_000L
                            continue
                        }
                    } else {
                        silentMs = 0L
                    }
                }
                // Equalizer: rebuild the FFmpeg filter when the chain changed, then pass the frame through it.
                val wantedGraph = filterGraph
                if (wantedGraph != activeGraph) {
                    runCatching { filter?.stop(); filter?.release() }
                    filter = wantedGraph?.let { graph ->
                        runCatching {
                            FFmpegFrameFilter(graph, CHANNELS).apply {
                                sampleRate = SAMPLE_RATE
                                sampleFormat = avutil.AV_SAMPLE_FMT_S16
                                start()
                            }
                        }.onFailure { System.err.println("[audio] equalizer filter rejected: $it") }.getOrNull()
                    }
                    activeGraph = wantedGraph
                }
                val activeFilter = filter
                if (activeFilter == null) {
                    bytes = writeSamples(line, samples, count, bytes)
                } else {
                    activeFilter.push(frame)
                    while (true) {
                        val filtered = activeFilter.pullSamples() ?: break
                        val out = filtered.samples?.firstOrNull() as? ShortBuffer ?: continue
                        bytes = writeSamples(line, out, out.remaining(), bytes)
                    }
                }
                if (seekRequestMs.get() < 0L && frame.timestamp >= 0L) {
                    positionMs = frame.timestamp / 1_000L
                }
            }
        } catch (_: InterruptedException) {
            // Replaced or stopped by the controller.
        } catch (error: Throwable) {
            System.err.println("[audio] FFmpeg deck failed")
            error.printStackTrace()
            if (isCurrent(mySession)) {
                errorMessage = error.message ?: error.javaClass.simpleName
                status = Status.FAILED
            }
        } finally {
            runCatching { line?.stop(); line?.close() }
            runCatching { filter?.stop(); filter?.release() }
            runCatching { grabber?.stop(); grabber?.release() }
        }
    }

    /** Applies the volume gain to 16-bit samples and writes them to the sound card; returns the buffer. */
    private fun writeSamples(line: SourceDataLine, samples: ShortBuffer, count: Int, buffer: ByteArray): ByteArray {
        val bytes = if (buffer.size < count * 2) ByteArray(count * 2) else buffer
        // Up to +3 dB so volume normalization can lift quiet tracks (samples are clamped below).
        val currentGain = gain.coerceIn(0.0, MAX_GAIN) * fade.coerceIn(0.0, 1.0)
        for (index in 0 until count) {
            val sample = (samples.get(samples.position() + index) * currentGain).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            bytes[index * 2] = (sample and 0xFF).toByte()
            bytes[index * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        line.write(bytes, 0, count * 2)
        return bytes
    }

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS = 2
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        init {
            // No FFmpegLogCallback: it calls into Java from FFmpeg-native threads with tiny stacks,
            // which crashes the JVM on Windows (STATUS_STACK_OVERFLOW).
            runCatching { avutil.av_log_set_level(avutil.AV_LOG_QUIET) }
        }
    }
}

private const val MAX_GAIN = 1.4125 // +3 dB
private const val SILENCE_PEAK = 300 // about -40 dBFS
private const val KEPT_SILENCE_MS = 250L
