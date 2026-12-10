package com.convx.music.desktop

import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackAudioStream
import com.convx.music.playback.PlaybackCheckpoint
import com.convx.music.playback.PlaybackCheckpointRepository
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackSettings
import com.convx.music.playback.PlaybackSettingsRepository
import com.music.innertube.InnertubeRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.swing.SwingUtilities
import kotlin.test.fail

/** Runs [block] on the Swing thread (where the app drives the controller) and returns its result. */
internal fun <T> onEdt(block: () -> T): T {
    if (SwingUtilities.isEventDispatchThread()) return block()
    var result: Result<T>? = null
    SwingUtilities.invokeAndWait { result = runCatching(block) }
    return result!!.getOrThrow()
}

/** Polls [condition] (on the Swing thread) until it holds, failing with [message] after [timeoutMs]. */
internal fun waitFor(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (onEdt(condition)) return
        Thread.sleep(20)
    }
    fail("timed out: $message")
}

/**
 * 16-bit stereo 48 kHz WAV made of [segments] (milliseconds, loud tone or digital silence), so tests can
 * play real audio through the FFmpeg deck in a few seconds.
 */
internal fun writeWav(file: File, vararg segments: Pair<Long, Boolean>): File {
    val rate = 48_000
    val frames = segments.sumOf { (ms, _) -> ms * rate / 1_000 }.toInt()
    val data = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
    var frame = 0
    for ((ms, tone) in segments) {
        repeat((ms * rate / 1_000).toInt()) {
            val value = if (tone) (Math.sin(2 * Math.PI * 440.0 * frame / rate) * 12_000).toInt().toShort() else 0
            data.putShort(value); data.putShort(value)
            frame++
        }
    }
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + frames * 4); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2); putInt(rate); putInt(rate * 4); putShort(4); putShort(16)
        put("data".toByteArray()); putInt(frames * 4)
    }
    file.writeBytes(header.array() + data.array())
    return file
}

internal fun request(id: String, durationMs: Long? = null) = PlaybackRequestTrack(
    providerId = "youtube_music", id = id, title = "Canción $id", artists = listOf("Artista $id"), durationMs = durationMs,
)

/** Plays every track from a local file; counts how often each one was resolved (= started). */
internal class FileResolver(private val files: Map<String, File>) : AudioStreamResolver {
    val starts = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream> {
        starts += track.id
        val file = files[track.id] ?: return Result.failure(IllegalStateException("no file for ${track.id}"))
        return Result.success(PlaybackAudioStream(url = file.absolutePath, mimeType = "audio/wav", durationMs = null, bitrate = 1_536_000))
    }
}

internal class MemorySettings(initial: PlaybackSettings = PlaybackSettings(volume = 0f)) : PlaybackSettingsRepository {
    val flow = MutableStateFlow(initial)
    override fun observeSettings(): Flow<PlaybackSettings> = flow
    override suspend fun getSettings() = flow.value
    override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings): PlaybackSettings =
        transform(flow.value).normalized().also { flow.value = it }
}

internal class MemoryCheckpoints(initial: PlaybackCheckpoint = PlaybackCheckpoint()) : PlaybackCheckpointRepository {
    val flow = MutableStateFlow(initial)
    override fun observeCheckpoint(): Flow<PlaybackCheckpoint> = flow
    override suspend fun getCheckpoint() = flow.value
    override suspend fun saveCheckpoint(checkpoint: PlaybackCheckpoint) { flow.value = checkpoint }
}

/**
 * An [InnertubeRepository] whose calls fail unless a test overrides them: Kotlin delegation to a proxy
 * that throws, so fakes only spell out the calls they expect.
 */
internal fun unusedInnertube(): InnertubeRepository = java.lang.reflect.Proxy.newProxyInstance(
    InnertubeRepository::class.java.classLoader, arrayOf(InnertubeRepository::class.java),
) { _, method, _ -> throw UnsupportedOperationException("unexpected Innertube call ${method.name}") } as InnertubeRepository

/** A successful HTTP result for fakes; the app only checks isSuccess on these. */
@Suppress("UNCHECKED_CAST")
internal fun httpOk(): Result<io.ktor.client.statement.HttpResponse> = Result.success(null) as Result<io.ktor.client.statement.HttpResponse>

internal fun httpFailed(): Result<io.ktor.client.statement.HttpResponse> = Result.failure(java.io.IOException("HTTP 500"))
