package com.convx.music.desktop

import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackAudioStream
import com.convx.music.playback.PlaybackRequestTrack
import java.io.File

/** Local files play straight from disk (FFmpeg opens the path); everything else goes to [delegate]. */
internal class LocalAudioStreamResolver(private val delegate: AudioStreamResolver) : AudioStreamResolver {
    override suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream> {
        if (track.providerId != LocalLibrary.PROVIDER) return delegate.resolve(track)
        val file = File(track.id)
        if (!file.isFile) return Result.failure(IllegalStateException("El archivo ya no existe: ${file.name}"))
        return Result.success(
            PlaybackAudioStream(
                url = file.absolutePath,
                mimeType = "audio/${file.extension.lowercase()}",
                durationMs = track.durationMs,
                bitrate = 0,
            ),
        )
    }
}
