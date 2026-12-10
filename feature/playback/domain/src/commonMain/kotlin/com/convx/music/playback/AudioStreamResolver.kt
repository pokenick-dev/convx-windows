package com.convx.music.playback

/** Provider-independent playable audio source returned by a playback resolver. */
data class PlaybackAudioStream(
    val url: String,
    val mimeType: String,
    val durationMs: Long?,
    val bitrate: Int,
    /** How much louder (dB) than YouTube's reference level the track is; null when unknown. */
    val loudnessDb: Double? = null,
)

/** Resolves a provider track into a stream that the platform audio engine can play. */
interface AudioStreamResolver {
    suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream>
}
