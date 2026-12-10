package com.convx.music.desktop

import com.music.innertube.InnertubeRepository
import com.music.innertube.models.YouTubeClient

/**
 * Tells YouTube a track was listened to, which is what fills "Recientes" and "Historial": like the Android
 * app, once a track has played [THRESHOLD_MS] it fetches the WEB_REMIX player response (ANDROID_VR's does
 * not count for history) and calls its playback-tracking URL. Guests have no history, so nothing is sent.
 */
internal class DesktopListenHistory(private val innertube: InnertubeRepository) {
    suspend fun report(videoId: String) {
        if (innertube.cookie.isNullOrBlank()) return
        val tracking = innertube.player(videoId, client = YouTubeClient.WEB_REMIX).getOrNull()
            ?.playbackTracking?.videostatsPlaybackUrl?.baseUrl
        if (tracking == null) {
            System.err.println("[history] no playback tracking URL for $videoId")
            return
        }
        innertube.registerPlayback(playbackTracking = tracking).fold(
            onSuccess = { System.err.println("[history] registered $videoId") },
            onFailure = { System.err.println("[history] register failed for $videoId: $it") },
        )
    }

    companion object {
        /** Same default as the Android app's "history duration" setting. */
        const val THRESHOLD_MS = 30_000L
    }
}
