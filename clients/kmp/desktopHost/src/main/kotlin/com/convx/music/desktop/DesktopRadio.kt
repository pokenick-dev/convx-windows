package com.convx.music.desktop

import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackRepeatMode
import com.music.innertube.InnertubeRepository
import com.music.innertube.models.SongItem
import com.music.innertube.models.WatchEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext

/**
 * YouTube Music radio for the desktop player, as the Android app's YouTubeQueue does:
 * - [start] plays a single track right away and fills the queue with its radio in the background;
 * - while a radio is active, the next page is appended when the queue is about to run out;
 * - when a list (album, playlist, library) ends, playback continues with similar tracks.
 * The controller itself is untouched: this only calls its public queue operations.
 */
internal class DesktopRadio(
    private val innertube: InnertubeRepository,
    private val controller: PlaybackController,
    /** Content filter (hide explicit / videos) applied to radio tracks before they are queued. */
    private val allow: (SongItem) -> Boolean = { true },
    /** Every song the radio queues, so the app can keep what YouTube reported about it (library state, ids). */
    private val onSongs: (List<SongItem>) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    private var endpoint: WatchEndpoint? = null
    private var continuation: String? = null
    private var loading: Job? = null

    init {
        // Refill near the end of a radio queue; continue with similar tracks when a list ends.
        scope.launch {
            combine(controller.queueSnapshot, controller.playbackSnapshot) { queue, playback ->
                Triple(queue.currentIndex, queue.entries.size, playback.phase)
            }.distinctUntilChanged().collect { (index, size, phase) ->
                if (size == 0 || index < 0) return@collect
                val remaining = size - 1 - index
                when {
                    endpoint != null && continuation != null && remaining < TARGET_AHEAD -> loadMore()
                    phase == PlaybackPhase.ENDED && remaining == 0 &&
                        controller.playbackSnapshot.value.repeatMode == PlaybackRepeatMode.OFF -> continueWithSimilar()
                }
            }
        }
    }

    /** Plays [seed] now and queues its radio after it. */
    fun start(seed: PlaybackRequestTrack) {
        stop()
        controller.playQueue(listOf(seed), 0)
        if (seed.providerId != YOUTUBE_MUSIC) return
        loading = scope.launch {
            val first = fetch(WatchEndpoint(videoId = seed.id, playlistId = "RDAMVM${seed.id}"), null) ?: return@launch
            appendNew(first)
            fillAhead()
        }
    }

    /**
     * Plays the radio YouTube offers for an artist ([endpoint] from its page) and keeps it going.
     * Returns false when nothing could be loaded (the current queue is then left alone).
     */
    suspend fun startFromEndpoint(endpoint: WatchEndpoint): Boolean {
        stop()
        val first = fetch(endpoint, null)?.takeIf { it.isNotEmpty() } ?: return false
        controller.playQueue(first, 0)
        loading = scope.launch { fillAhead() }
        return true
    }

    /** A list started by the user replaces any running radio. */
    fun stop() {
        loading?.cancel()
        loading = null
        endpoint = null
        continuation = null
    }

    fun close() {
        stop()
        scope.cancel()
    }

    private fun loadMore() {
        if (loading?.isActive == true) return
        loading = scope.launch { fillAhead() }
    }

    /**
     * Keeps [TARGET_AHEAD] tracks queued after the current one. Signed-in radios come in pages of only a
     * few tracks, so one page is rarely enough; stops after [MAX_PAGES_PER_FILL] pages per call.
     */
    private suspend fun fillAhead() {
        repeat(MAX_PAGES_PER_FILL) {
            val queue = controller.queueSnapshot.value
            if (queue.entries.size - 1 - queue.currentIndex >= TARGET_AHEAD) return
            val current = endpoint ?: return
            val token = continuation ?: return
            val page = fetch(current, token) ?: return
            appendNew(page)
        }
    }

    /** The list finished: start a radio from its last track and move on to the first new song. */
    private fun continueWithSimilar() {
        if (loading?.isActive == true) return
        val queue = controller.queueSnapshot.value
        val last = queue.entries.getOrNull(queue.currentIndex) ?: return
        if (last.providerId != YOUTUBE_MUSIC) return
        loading = scope.launch {
            val tracks = fetch(WatchEndpoint(videoId = last.id, playlistId = "RDAMVM${last.id}"), null) ?: return@launch
            val firstNew = controller.queueSnapshot.value.entries.size
            if (appendNew(tracks) > 0) controller.playQueueItem(firstNew)
            fillAhead()
        }
    }

    /** Appends the tracks not already queued; returns how many were added. */
    private fun appendNew(tracks: List<PlaybackRequestTrack>): Int {
        val queued = controller.queueSnapshot.value.entries.map { it.id }.toSet()
        val fresh = tracks.filter { it.id !in queued }.distinctBy { it.id }
        if (fresh.isNotEmpty()) controller.appendQueue(fresh)
        return fresh.size
    }

    private suspend fun fetch(from: WatchEndpoint, token: String?): List<PlaybackRequestTrack>? = try {
        val result = withContext(Dispatchers.IO) { innertube.next(from, token) }.getOrThrow()
        endpoint = result.endpoint
        continuation = result.continuation
        result.items.filter(allow).also(onSongs).map { it.toRequest() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        System.err.println("[radio] could not load: $error")
        null
    }

    private fun SongItem.toRequest() = PlaybackRequestTrack(
        providerId = YOUTUBE_MUSIC,
        id = id,
        title = title,
        artists = artists.map { it.name },
        durationMs = duration?.toLong()?.times(1_000L),
        artworkUrl = thumbnail,
    )

    private companion object {
        const val YOUTUBE_MUSIC = "youtube_music"
        const val TARGET_AHEAD = 15
        const val MAX_PAGES_PER_FILL = 8
    }
}
