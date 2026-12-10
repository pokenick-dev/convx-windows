package com.convx.music.playback

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class DjReverbType {
    AUTO,
    ROOM,
    PLATE,
    HALL,
}

@Serializable
enum class DjDelayType {
    AUTO,
    STEREO,
    PING_PONG,
    TAPE,
    FILTERED,
    SLAPBACK,
}

/** Which stream to prefer: AUTO keeps the resolver's choice (AAC first), HIGH the highest bitrate, LOW the lowest. */
@Serializable
enum class PlaybackAudioQuality {
    AUTO,
    HIGH,
    LOW,
}

enum class PlaybackTransitionMode {
    OFF,
    CROSSFADE,
    AUTO_MIX,
}

@Serializable
data class PlaybackSettings(
    val crossfadeEnabled: Boolean = false,
    val crossfadeDurationMs: Long = DEFAULT_CROSSFADE_DURATION_MS,
    val crossfadeGapless: Boolean = false,
    val autoMixEnabled: Boolean = false,
    val creativeTransitionsEnabled: Boolean = false,
    val reverbType: DjReverbType = DjReverbType.AUTO,
    val delayType: DjDelayType = DjDelayType.AUTO,
    val bitPerfectEnabled: Boolean = false,
    val audioOutputDeviceId: String? = null,
    val equalizerEnabled: Boolean = false,
    val equalizerProfile: EqualizerProfile = EqualizerProfile(preamp = 0.0, bands = emptyList()),
    val lyricsFontSize: Float = 30f,
    val lyricsOffsetMs: Long = 0L,
    val lyricsProviderId: String? = null,
    val reducedMotion: Boolean = false,
    val darkTheme: Boolean = false,
    val volume: Float = 1f,
    /** Evens out track loudness with YouTube's per-track loudness data (as the Android app's setting). */
    val normalizeVolume: Boolean = true,
    val audioQuality: PlaybackAudioQuality = PlaybackAudioQuality.AUTO,
    /** Drops long silent stretches (intros, gaps between tracks of a live album). */
    val skipSilence: Boolean = false,
    val hideExplicit: Boolean = false,
    val hideVideoSongs: Boolean = false,
    /** YouTube content language and country; null follows the operating system. */
    val contentLanguage: String? = null,
    val contentCountry: String? = null,
    val localMode: Boolean = false,
    val recordSearchHistory: Boolean = true,
    val recentSearches: List<String> = emptyList(),
    val appearance: AppearanceSettings = AppearanceSettings(),
    val playerCustomization: PlayerCustomization = PlayerCustomization(),
) {
    val transitionMode: PlaybackTransitionMode
        get() = when {
            bitPerfectEnabled || !crossfadeEnabled -> PlaybackTransitionMode.OFF
            autoMixEnabled -> PlaybackTransitionMode.AUTO_MIX
            else -> PlaybackTransitionMode.CROSSFADE
        }

    fun normalized(): PlaybackSettings = copy(
        audioOutputDeviceId = audioOutputDeviceId?.trim()?.take(2_048)?.takeIf(String::isNotEmpty),
        recentSearches = recentSearches.map(String::trim).filter(String::isNotEmpty)
            .distinctBy(String::lowercase).take(50),
        crossfadeDurationMs = crossfadeDurationMs.coerceIn(MIN_CROSSFADE_DURATION_MS, MAX_CROSSFADE_DURATION_MS),
        equalizerProfile = equalizerProfile.normalized(),
        lyricsFontSize = lyricsFontSize.takeIf(Float::isFinite)?.coerceIn(18f, 48f) ?: 30f,
        lyricsOffsetMs = lyricsOffsetMs.coerceIn(-5_000L, 5_000L),
        volume = volume.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f,
        appearance = appearance.normalized(),
        playerCustomization = playerCustomization.normalized(),
    )

    companion object {
        const val DEFAULT_CROSSFADE_DURATION_MS = 5_000L
        const val MIN_CROSSFADE_DURATION_MS = 1_000L
        const val MAX_CROSSFADE_DURATION_MS = 12_000L
    }
}

interface PlaybackSettingsRepository {
    fun observeSettings(): Flow<PlaybackSettings>

    suspend fun getSettings(): PlaybackSettings

    suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings): PlaybackSettings
}

private fun EqualizerProfile.normalized(): EqualizerProfile = copy(
    preamp = preamp.takeIf(Double::isFinite)?.coerceIn(-50.0, 50.0) ?: 0.0,
    bands = bands.asSequence()
        .filter { band ->
            band.frequency.isFinite() && band.frequency in 1.0..100_000.0 &&
                band.gain.isFinite() && band.gain in -30.0..30.0 &&
                band.q.isFinite() && band.q > 0.0 && band.q <= 20.0
        }
        .take(EqualizerProfile.MAX_BANDS)
        .toList(),
)
