package com.convx.music.desktop

import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackCheckpoint
import com.convx.music.playback.PlaybackCheckpointRepository
import com.convx.music.playback.PlaybackCheckpointWriter
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackQueueEntry
import com.convx.music.playback.PlaybackQueueNavigator
import com.convx.music.playback.PlaybackQueueSnapshot
import com.convx.music.playback.PlaybackRepeatMode
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackSettings
import com.convx.music.playback.PlaybackSettingsRepository
import com.convx.music.playback.PlaybackSleepTimer
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.PlaybackTrackSnapshot
import com.convx.music.playback.analysisIdentity
import com.convx.music.playback.moveQueueIndices
import com.convx.music.playback.shouldPauseOnToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing

/** Windows playback adapter: shared queue/checkpoint/sleep-timer rules on top of an FFmpeg deck. */
internal class DesktopPlaybackController(
    private val streamResolver: AudioStreamResolver,
    private val playbackSettingsRepository: PlaybackSettingsRepository,
    private val playbackCheckpointRepository: PlaybackCheckpointRepository,
    private val listenHistory: DesktopListenHistory? = null,
    /** Saved AutoMix analysis (tempo, beats, energy) per track; null disables analysis. */
    private val trackAnalysisRepository: com.convx.music.playback.PlaybackTrackAnalysisRepository? = null,
) : PlaybackController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    private val checkpointWriter = PlaybackCheckpointWriter(scope, playbackCheckpointRepository)
    private var deck = FfmpegAudioDeck()
    // Crossfade / AutoMix: the next track waits in [prepared] (loaded, paused, silent) until the planned
    // window starts; then it becomes [deck] and the previous one fades out as [fadingDeck].
    private var prepared: PreparedTransition? = null
    private var preparing: Job? = null
    private var preparingFor: String? = null
    private var plannedWindow: Pair<String, com.convx.music.playback.PlaybackTransitionWindow?>? = null
    private var fadingDeck: FfmpegAudioDeck? = null
    private var fadingLoudnessDb: Double? = null
    private var fadeJob: Job? = null
    private val analysisCache = trackAnalysisRepository?.let { com.convx.music.playback.PlaybackTrackAnalysisCache(it, scope) }

    private val mutablePlaybackSnapshot = MutableStateFlow(PlaybackSnapshot.EMPTY)
    override val playbackSnapshot: StateFlow<PlaybackSnapshot> = mutablePlaybackSnapshot.asStateFlow()
    override val sleepTimer = PlaybackSleepTimer(
        scope = scope,
        nowMillis = { System.currentTimeMillis() },
        pausePlayback = ::pause,
    )
    private val mutableQueueSnapshot = MutableStateFlow(PlaybackQueueSnapshot.EMPTY)
    override val queueSnapshot: StateFlow<PlaybackQueueSnapshot> = mutableQueueSnapshot.asStateFlow()

    private var queue: List<PlaybackRequestTrack> = emptyList()
    private val queueNavigator = PlaybackQueueNavigator()
    private var currentIndex = -1
    private var currentRequest: PlaybackRequestTrack? = null
    private var resolveJob: Job? = null
    // Time the current track has actually been heard (pauses excluded), for the YouTube listen history.
    private var listenedMs = 0L
    private var currentLoudnessDb: Double? = null
    private var historyReportedGeneration = -1L
    // Tracks YouTube refused to stream recently: skipped again without asking YouTube. "Needs an account"
    // is not remembered (signing in changes it) and entries expire, in case the refusal was temporary.
    private val unavailableTracks = mutableMapOf<String, Pair<com.music.innertube.AudioStreamUnavailableException, Long>>()
    // Unavailable tracks skipped in a row; stops auto-skipping once the whole queue has been tried.
    private var consecutiveUnavailable = 0
    private var playbackMonitor: Job? = null
    private var generation = 0L
    private var playbackSettings = PlaybackSettings()
    private var repeatMode = PlaybackRepeatMode.OFF
    private var shuffleEnabled = false
    // Original order while shuffle is on, to restore it when shuffle is turned off.
    private var unshuffledQueue: List<PlaybackRequestTrack>? = null
    private var phase = PlaybackPhase.IDLE
    private var shouldPlayAfterResolve = false
    private var isPlaying = false
    private var positionMs = 0L
    private var durationMs: Long? = null
    private var errorMessage: String? = null
    private var hasUserPlaybackChanges = false
    private var restoredPositionPendingMs: Long? = null
    private var released = false

    init {
        scope.launch {
            playbackSettingsRepository.observeSettings().collect { settings ->
                playbackSettings = settings.normalized()
                applyVolume()
                val graph = equalizerGraph()
                listOfNotNull(deck, prepared?.deck, fadingDeck).forEach {
                    it.skipSilence = playbackSettings.skipSilence
                    it.filterGraph = graph
                }
                if (playbackSettings.transitionMode == com.convx.music.playback.PlaybackTransitionMode.OFF) dropPrepared()
                // Applies to the next stream that is resolved.
                com.music.innertube.InnertubeStreamPreferences.quality = when (playbackSettings.audioQuality) {
                    com.convx.music.playback.PlaybackAudioQuality.AUTO -> com.music.innertube.InnertubeAudioQuality.AUTO
                    com.convx.music.playback.PlaybackAudioQuality.HIGH -> com.music.innertube.InnertubeAudioQuality.HIGH
                    com.convx.music.playback.PlaybackAudioQuality.LOW -> com.music.innertube.InnertubeAudioQuality.LOW
                }
            }
        }
        scope.launch {
            val checkpoint = try {
                playbackCheckpointRepository.getCheckpoint()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                return@launch
            }
            if (hasUserPlaybackChanges) return@launch
            queue = checkpoint.queue
            currentIndex = checkpoint.currentIndex
            currentRequest = queue.getOrNull(currentIndex)
            repeatMode = checkpoint.repeatMode
            shuffleEnabled = checkpoint.shuffleEnabled
            unshuffledQueue = checkpoint.unshuffledOrder?.takeIf { shuffleEnabled }?.mapNotNull(queue::getOrNull)
            positionMs = checkpoint.positionMs
            // Show the restored track's length before it is played again, when the queue item knows it.
            durationMs = currentRequest?.durationMs
            restoredPositionPendingMs = checkpoint.positionMs.takeIf { currentRequest != null && it > 0L }
            queueNavigator.replaceQueue(queue.size, currentIndex, false)
            publishQueueSnapshot()
            publish()
        }
    }

    private fun applyVolume() {
        deck.gain = gainFor(currentLoudnessDb)
        prepared?.let { it.deck.gain = gainFor(it.loudnessDb) }
        fadingDeck?.gain = gainFor(fadingLoudnessDb)
    }

    private fun gainFor(loudnessDb: Double?): Double =
        if (playbackSettings.bitPerfectEnabled) 1.0 else playbackSettings.volume.toDouble() * normalizationGain(loudnessDb)

    /**
     * Linear gain that brings the track to YouTube's reference loudness, like the Android app:
     * -loudnessDb dB, limited to -15 dB … +3 dB. 1 when disabled or when YouTube sent no loudness.
     */
    private fun normalizationGain(loudnessDb: Double?): Double {
        val loudness = loudnessDb ?: return 1.0
        if (!playbackSettings.normalizeVolume) return 1.0
        val db = (-loudness).coerceIn(-15.0, 3.0)
        return Math.pow(10.0, db / 20.0)
    }

    override fun updateQueue(tracks: List<PlaybackRequestTrack>) {
        if (queue == tracks) return
        hasUserPlaybackChanges = true
        val current = currentRequest
        queue = tracks.toList()
        currentIndex = current?.let { currentTrack -> queue.indexOfFirst { it.sameTrack(currentTrack) } } ?: -1
        queueNavigator.replaceQueue(queue.size, currentIndex, false)
        publishQueueSnapshot()
        publish()
    }

    override fun appendQueue(tracks: List<PlaybackRequestTrack>) {
        val existing = queue.mapTo(mutableSetOf()) { it.providerId to it.id }
        val additions = tracks.filter { (it.providerId to it.id) !in existing }
        if (additions.isEmpty()) return
        hasUserPlaybackChanges = true
        val previousCount = queue.size
        queue = queue + additions
        queueNavigator.append(previousCount, additions.size, false)
        publishQueueSnapshot()
        publish()
    }

    override fun playTrack(track: PlaybackRequestTrack) {
        hasUserPlaybackChanges = true
        restoredPositionPendingMs = null
        if (queue.none { it.sameTrack(track) }) {
            queue = queue + track
            queueNavigator.append(queue.size - 1, 1, false)
        }
        playTrackAt(track, queue.indexOfFirst { it.sameTrack(track) })
    }

    override fun playQueueItem(index: Int) {
        val track = queue.getOrNull(index) ?: return
        hasUserPlaybackChanges = true
        restoredPositionPendingMs = null
        playTrackAt(track, index)
    }

    override fun playQueue(tracks: List<PlaybackRequestTrack>, startIndex: Int) {
        hasUserPlaybackChanges = true
        // With shuffle on, the new list is played in a visible random order starting at the picked track.
        val ordered = if (shuffleEnabled) shuffledKeepingCurrent(tracks, startIndex) else tracks
        val start = if (shuffleEnabled) 0 else startIndex
        unshuffledQueue = if (shuffleEnabled) tracks else null
        updateQueue(ordered)
        queueNavigator.replaceQueue(queue.size, start, false)
        playQueueItem(start)
    }

    private fun playTrackAt(track: PlaybackRequestTrack, queueIndex: Int) {
        val previousIndex = currentIndex
        resolveJob?.cancel()
        playbackMonitor?.cancel()
        generation += 1L
        listenedMs = 0L
        val requestGeneration = generation
        currentRequest = track
        currentIndex = queueIndex.takeIf { queue.getOrNull(it)?.sameTrack(track) == true }
            ?: queue.indexOfFirst { it.sameTrack(track) }
        queueNavigator.trackSelected(currentIndex, previousIndex, queue.size, false)
        val startPosition = restoredPositionPendingMs ?: 0L
        restoredPositionPendingMs = null
        positionMs = startPosition
        durationMs = track.durationMs
        phase = PlaybackPhase.BUFFERING
        shouldPlayAfterResolve = true
        isPlaying = false
        errorMessage = null
        cancelTransition()
        deck.stop()
        deck.fade = 1.0
        analysisCache?.preload(track.analysisIdentity)
        publishQueueSnapshot()
        publish()

        resolveJob = scope.launch {
            try {
                unavailableTracks[track.id]?.let { (known, at) ->
                    if (System.currentTimeMillis() - at < UNAVAILABLE_MEMORY_MS) throw known
                    unavailableTracks.remove(track.id)
                }
                System.err.println("[playback] resolving ${track.id} (${track.title})")
                val stream = streamResolver.resolve(track).getOrElse { throw it }
                if (generation != requestGeneration) return@launch
                System.err.println("[playback] stream ${stream.mimeType} ${stream.bitrate}bps")
                currentLoudnessDb = stream.loudnessDb
                applyVolume()
                val analysis = analysisFor(track, startPosition, durationMs ?: stream.durationMs)
                if (generation != requestGeneration) return@launch
                deck.load(stream.url, startPosition, playWhenReady = shouldPlayAfterResolve, analysis = analysis)
                consecutiveUnavailable = 0
                if (durationMs == null) durationMs = stream.durationMs
                monitorPlayback(requestGeneration)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                System.err.println("[playback] resolve/play failed for ${track.id} (${track.title})")
                error.printStackTrace()
                if (generation == requestGeneration) {
                    fail(playbackErrorText(error))
                    if (error is com.music.innertube.AudioStreamUnavailableException) {
                        val known = unavailableTracks.containsKey(track.id)
                        if (error.reason != com.music.innertube.AudioStreamUnavailableException.Reason.SIGN_IN_REQUIRED) {
                            unavailableTracks[track.id] = error to (if (known) unavailableTracks.getValue(track.id).second else System.currentTimeMillis())
                        }
                        skipUnavailable(requestGeneration, if (known) KNOWN_UNAVAILABLE_SKIP_MS else UNAVAILABLE_SKIP_MS)
                    }
                }
            }
        }
    }

    override fun togglePlayPause() {
        if (playbackSnapshot.value.shouldPauseOnToggle()) pause() else play()
    }

    override fun play() {
        val current = currentRequest ?: return
        hasUserPlaybackChanges = true
        if (phase == PlaybackPhase.IDLE || phase == PlaybackPhase.ENDED || errorMessage != null) {
            if (phase == PlaybackPhase.IDLE && positionMs > 0L) restoredPositionPendingMs = positionMs
            playTrackAt(current, currentIndex)
        } else {
            shouldPlayAfterResolve = true
            deck.play()
            fadingDeck?.play()
            isPlaying = phase == PlaybackPhase.READY
            errorMessage = null
            publish()
        }
    }

    override fun pause() {
        hasUserPlaybackChanges = true
        shouldPlayAfterResolve = false
        deck.pause()
        fadingDeck?.pause()
        isPlaying = false
        publish()
        persistCheckpoint(force = true)
    }

    override fun seekTo(positionMs: Long) {
        hasUserPlaybackChanges = true
        val position = durationMs?.let { positionMs.coerceIn(0L, it) } ?: positionMs.coerceAtLeast(0L)
        if (phase == PlaybackPhase.IDLE && currentRequest != null && deck.status == FfmpegAudioDeck.Status.IDLE) {
            this.positionMs = position
            publish()
            return
        }
        // A jump during a crossfade ends it: the outgoing track stops, the new one plays at full volume.
        fadeJob?.cancel()
        deck.seekTo(position)
        this.positionMs = position
        if (phase == PlaybackPhase.ENDED) phase = PlaybackPhase.READY
        publish()
        persistCheckpoint(force = true)
    }

    /**
     * The equalizer as an FFmpeg filter chain (null when off or flat). Boosts get automatic headroom
     * (the highest band gain is taken off the input) so raised bands do not clip.
     */
    private fun equalizerGraph(): String? {
        if (!playbackSettings.equalizerEnabled || playbackSettings.bitPerfectEnabled) return null
        val profile = playbackSettings.equalizerProfile
        val bands = profile.bands.filter { it.enabled && kotlin.math.abs(it.gain) >= 0.05 }
        val headroom = bands.maxOfOrNull { it.gain.coerceAtLeast(0.0) } ?: 0.0
        val preamp = profile.preamp - headroom
        if (bands.isEmpty() && kotlin.math.abs(preamp) < 0.05) return null
        fun n(value: Double) = String.format(java.util.Locale.ROOT, "%.2f", value)
        val stages = buildList {
            if (kotlin.math.abs(preamp) >= 0.05) add("volume=${n(preamp)}dB")
            bands.forEach { band ->
                add(
                    when (band.filterType) {
                        com.convx.music.playback.EqualizerFilterType.PK -> "equalizer=f=${n(band.frequency)}:t=q:w=${n(band.q)}:g=${n(band.gain)}"
                        com.convx.music.playback.EqualizerFilterType.LSC -> "lowshelf=f=${n(band.frequency)}:g=${n(band.gain)}"
                        com.convx.music.playback.EqualizerFilterType.HSC -> "highshelf=f=${n(band.frequency)}:g=${n(band.gain)}"
                        com.convx.music.playback.EqualizerFilterType.LPQ -> "lowpass=f=${n(band.frequency)}"
                        com.convx.music.playback.EqualizerFilterType.HPQ -> "highpass=f=${n(band.frequency)}"
                    },
                )
            }
        }
        // Some filters (volume) switch to float samples; the deck writes 16-bit stereo.
        return (stages + "aformat=sample_fmts=s16:channel_layouts=stereo").joinToString(",")
    }

    /** Starts the current track again from where it was, forgetting a remembered refusal. */
    fun retryCurrent() {
        val track = currentRequest ?: return
        unavailableTracks.remove(track.id)
        consecutiveUnavailable = 0
        restoredPositionPendingMs = positionMs.takeIf { it > 0L }
        hasUserPlaybackChanges = true
        playTrackAt(track, currentIndex)
    }

    /** Reports the track to the YouTube history once it has been heard long enough, once per play. */
    private fun recordListening(requestGeneration: Long) {
        listenedMs += PLAYBACK_POLL_MS
        val history = listenHistory ?: return
        val track = currentRequest ?: return
        if (listenedMs < DesktopListenHistory.THRESHOLD_MS || historyReportedGeneration == requestGeneration) return
        if (track.providerId != "youtube_music") return
        historyReportedGeneration = requestGeneration
        scope.launch(Dispatchers.IO) { runCatching { history.report(track.id) } }
    }

    /** Shows why the track cannot play for a moment, then moves on, unless every queued track failed. */
    private fun skipUnavailable(requestGeneration: Long, delayMs: Long) {
        consecutiveUnavailable++
        if (consecutiveUnavailable >= queue.size) {
            consecutiveUnavailable = 0
            return
        }
        scope.launch {
            delay(delayMs)
            if (generation != requestGeneration) return@launch
            val nextIndex = queueNavigator.nextIndex(
                currentIndex = currentIndex,
                itemCount = queue.size,
                forward = true,
                repeatMode = repeatMode,
                shuffleEnabled = false,
            ) ?: return@launch
            playQueueItem(nextIndex)
        }
    }

    override fun requestSkip(forward: Boolean) {
        if (!forward && positionMs > RESTART_THRESHOLD_MS && currentRequest != null) {
            seekTo(0L)
            return
        }
        val nextIndex = queueNavigator.nextIndex(
            currentIndex = currentIndex,
            itemCount = queue.size,
            forward = forward,
            repeatMode = repeatMode,
            shuffleEnabled = false,
        ) ?: return
        playQueueItem(nextIndex)
    }

    override fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val order = moveQueueIndices(queue.indices.toList(), fromIndex, toIndex)
        if (order == queue.indices.toList()) return
        hasUserPlaybackChanges = true
        val oldCurrentIndex = currentIndex
        queue = order.map(queue::get)
        currentIndex = order.indexOf(oldCurrentIndex).takeIf { oldCurrentIndex >= 0 } ?: -1
        queueNavigator.move(fromIndex, toIndex, queue.size, false)
        publishQueueSnapshot()
        publish()
    }

    override fun removeQueueItem(index: Int) {
        if (index !in queue.indices) return
        hasUserPlaybackChanges = true
        val removedCurrent = index == currentIndex
        queue = queue.toMutableList().apply { removeAt(index) }
        queueNavigator.remove(index, queue.size, false)
        if (!removedCurrent) {
            if (index < currentIndex) currentIndex -= 1
            publishQueueSnapshot()
            publish()
            return
        }
        if (queue.isEmpty()) {
            resolveJob?.cancel()
            playbackMonitor?.cancel()
            generation += 1L
            cancelTransition()
            deck.stop()
            currentRequest = null
            currentIndex = -1
            phase = PlaybackPhase.IDLE
            shouldPlayAfterResolve = false
            isPlaying = false
            positionMs = 0L
            durationMs = null
            errorMessage = null
            publishQueueSnapshot()
            publish()
        } else {
            playQueueItem(index.coerceAtMost(queue.lastIndex))
        }
    }

    override fun removeQueueItemsAfterCurrent() {
        val retainedCount = (currentIndex + 1).coerceAtLeast(0)
        if (retainedCount >= queue.size) return
        hasUserPlaybackChanges = true
        queue = queue.take(retainedCount)
        queueNavigator.truncate(retainedCount, false)
        publishQueueSnapshot()
        publish()
    }

    override fun setRepeatMode(mode: PlaybackRepeatMode) {
        hasUserPlaybackChanges = true
        repeatMode = mode
        publish()
    }

    /**
     * Spotify-style shuffle: the queue itself is reordered (current track first, the rest mixed), so the
     * "A continuación" panel shows the real play order; turning it off restores the original order.
     */
    override fun setShuffleEnabled(enabled: Boolean) {
        if (shuffleEnabled == enabled) return
        hasUserPlaybackChanges = true
        shuffleEnabled = enabled
        if (enabled) {
            unshuffledQueue = queue
            queue = shuffledKeepingCurrent(queue, currentIndex)
            currentIndex = if (currentIndex >= 0) 0 else -1
        } else {
            val original = unshuffledQueue
            unshuffledQueue = null
            if (original != null) {
                val present = queue.toSet()
                val restored = original.filter { it in present }
                queue = restored + queue.filter { it !in restored.toSet() }
                currentIndex = currentRequest?.let { current -> queue.indexOfFirst { it.sameTrack(current) } } ?: -1
            }
        }
        queueNavigator.replaceQueue(queue.size, currentIndex, false)
        publishQueueSnapshot()
        publish()
    }

    /** [tracks] with the item at [keep] first and every other item in random order. */
    private fun shuffledKeepingCurrent(tracks: List<PlaybackRequestTrack>, keep: Int): List<PlaybackRequestTrack> {
        val first = tracks.getOrNull(keep)
        val rest = tracks.filterIndexed { index, _ -> index != keep }.shuffled()
        return listOfNotNull(first) + rest
    }

    override fun release() {
        if (released) return
        released = true
        val finalCheckpoint = currentCheckpoint()
        resolveJob?.cancel()
        playbackMonitor?.cancel()
        sleepTimer.release()
        cancelTransition()
        deck.stop()
        scope.launch {
            try {
                checkpointWriter.flush(finalCheckpoint)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Nothing to report during shutdown.
            } finally {
                scope.cancel()
            }
        }
    }

    private fun fail(message: String) {
        cancelTransition()
        deck.pause()
        shouldPlayAfterResolve = false
        isPlaying = false
        phase = PlaybackPhase.IDLE
        errorMessage = message
        publish()
    }

    private fun monitorPlayback(requestGeneration: Long) {
        playbackMonitor?.cancel()
        playbackMonitor = scope.launch {
            val startedAt = System.currentTimeMillis()
            while (isActive && generation == requestGeneration) {
                delay(if (phase == PlaybackPhase.BUFFERING) BUFFERING_POLL_MS else PLAYBACK_POLL_MS)
                if (generation != requestGeneration) break
                when (deck.status) {
                    FfmpegAudioDeck.Status.FAILED -> {
                        fail(deck.errorMessage?.let { "No se pudo reproducir el audio: $it" }
                            ?: "No se pudo reproducir el audio.")
                        break
                    }
                    FfmpegAudioDeck.Status.LOADING -> {
                        if (System.currentTimeMillis() - startedAt > STARTUP_TIMEOUT_MS) {
                            deck.stop()
                            fail("Se agotó el tiempo al abrir el audio.")
                            break
                        }
                        continue
                    }
                    FfmpegAudioDeck.Status.READY -> {
                        if (phase == PlaybackPhase.BUFFERING) phase = PlaybackPhase.READY
                        isPlaying = shouldPlayAfterResolve
                        if (isPlaying) recordListening(requestGeneration)
                        positionMs = deck.positionMs
                        deck.durationMs?.let { durationMs = it }
                        publish()
                        if (maybeStartTransition(requestGeneration)) break
                    }
                    FfmpegAudioDeck.Status.ENDED -> {
                        positionMs = durationMs ?: deck.positionMs
                        if (sleepTimer.onTrackEnded()) {
                            phase = PlaybackPhase.ENDED
                            shouldPlayAfterResolve = false
                            isPlaying = false
                            publish()
                            break
                        }
                        if (repeatMode == PlaybackRepeatMode.ONE) {
                            playTrackAt(currentRequest ?: break, currentIndex)
                        } else {
                            phase = PlaybackPhase.ENDED
                            shouldPlayAfterResolve = false
                            isPlaying = false
                            publish()
                            requestSkip(forward = true)
                        }
                        break
                    }
                    FfmpegAudioDeck.Status.IDLE -> Unit
                }
            }
        }
    }

    /**
     * Crossfade / AutoMix. Near the end of the track the shared planner picks the window (AutoMix uses
     * the tracks' saved analysis when there is one); the next track is resolved and loaded paused about
     * [PRELOAD_LEAD_MS] before it, and at its start the two decks overlap with equal-power curves.
     * Returns true when the next track took over (the caller's monitor stops; a new one runs).
     */
    private fun maybeStartTransition(requestGeneration: Long): Boolean {
        if (playbackSettings.transitionMode == com.convx.music.playback.PlaybackTransitionMode.OFF) return false
        if (repeatMode == PlaybackRepeatMode.ONE || sleepTimer.state.value.pauseWhenTrackEnds) return false
        if (!isPlaying || fadingDeck != null) return false
        val current = currentRequest ?: return false
        val duration = durationMs?.takeIf { it > 0L } ?: return false
        if (positionMs < duration - PLANNING_HORIZON_MS) return false
        val nextIndex = queueNavigator.nextIndex(
            currentIndex = currentIndex,
            itemCount = queue.size,
            forward = true,
            repeatMode = repeatMode,
            shuffleEnabled = false,
        ) ?: return false
        val next = queue[nextIndex]
        if (next.sameTrack(current)) return false
        val key = "$requestGeneration|${next.analysisIdentity}"
        prepared?.let { if (it.key != key) dropPrepared() }
        val window = plannedWindow?.takeIf { it.first == key }?.second ?: run {
            if (plannedWindow?.first == key) return false // planned already: no window for this pair
            analysisCache?.preload(next.analysisIdentity)
            com.convx.music.playback.planPlaybackTransitionWindow(
                settings = playbackSettings,
                outgoing = current,
                incoming = next,
                currentPositionMs = positionMs,
                outgoingDurationMs = duration,
                outgoingAnalysis = analysisCache?.analysisFor(current.analysisIdentity),
                incomingAnalysis = analysisCache?.analysisFor(next.analysisIdentity),
            ).also { plannedWindow = key to it } ?: return false
        }
        val ready = prepared
        if (ready == null) {
            if (preparingFor != key && positionMs >= window.startAtMs - PRELOAD_LEAD_MS) {
                preparingFor = key
                prepare(key, requestGeneration, nextIndex, next, window)
            }
            return false
        }
        // Not loaded in time (slow network): the track simply ends and the next one starts as usual.
        if (positionMs < window.startAtMs || ready.deck.status != FfmpegAudioDeck.Status.READY) return false
        startTransition(ready)
        return true
    }

    private fun prepare(
        key: String,
        requestGeneration: Long,
        index: Int,
        track: PlaybackRequestTrack,
        window: com.convx.music.playback.PlaybackTransitionWindow,
    ) {
        preparing?.cancel()
        preparing = scope.launch {
            try {
                unavailableTracks[track.id]?.let { (_, at) ->
                    if (System.currentTimeMillis() - at < UNAVAILABLE_MEMORY_MS) return@launch
                }
                val stream = streamResolver.resolve(track).getOrElse { throw it }
                if (generation != requestGeneration) return@launch
                val incoming = FfmpegAudioDeck().apply {
                    skipSilence = playbackSettings.skipSilence
                    filterGraph = equalizerGraph()
                    gain = gainFor(stream.loudnessDb)
                    fade = 0.0
                }
                val analysis = analysisFor(track, window.incomingCuePositionMs, track.durationMs ?: stream.durationMs)
                if (generation != requestGeneration) return@launch
                incoming.load(stream.url, window.incomingCuePositionMs, playWhenReady = false, analysis = analysis)
                prepared = PreparedTransition(key, index, track, window, incoming, stream.loudnessDb, stream.durationMs)
                System.err.println("[playback] next track ready for a ${window.durationMs} ms ${window.style} transition")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                System.err.println("[playback] could not prepare the transition into ${track.id}: $error")
            }
        }
    }

    private fun startTransition(ready: PreparedTransition) {
        val outgoing = deck
        prepared = null
        preparing = null
        preparingFor = null
        plannedWindow = null
        fadingDeck = outgoing
        fadingLoudnessDb = currentLoudnessDb
        deck = ready.deck
        deck.play()

        val previousIndex = currentIndex
        generation += 1L
        val newGeneration = generation
        listenedMs = 0L
        currentRequest = ready.track
        currentIndex = ready.index
        queueNavigator.trackSelected(currentIndex, previousIndex, queue.size, false)
        positionMs = deck.positionMs
        durationMs = ready.track.durationMs ?: ready.streamDurationMs
        currentLoudnessDb = ready.loudnessDb
        phase = PlaybackPhase.READY
        shouldPlayAfterResolve = true
        isPlaying = true
        errorMessage = null
        consecutiveUnavailable = 0
        System.err.println("[playback] ${ready.window.style} transition into ${ready.track.id} (${ready.window.durationMs} ms)")
        publishQueueSnapshot()
        publish()
        runFade(outgoing, deck, ready.window.durationMs)
        monitorPlayback(newGeneration)
    }

    /** Equal-power fade; time only runs while playing, so a pause holds the mix where it is. */
    private fun runFade(outgoing: FfmpegAudioDeck, incoming: FfmpegAudioDeck, fadeMs: Long) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            var elapsed = 0L
            var last = System.currentTimeMillis()
            try {
                while (isActive) {
                    val now = System.currentTimeMillis()
                    if (isPlaying) elapsed += now - last
                    last = now
                    val progress = com.convx.music.playback.CrossfadeEnvelope.progress(elapsed, fadeMs)
                    incoming.fade = com.convx.music.playback.CrossfadeEnvelope.incomingGain(progress).toDouble()
                    outgoing.fade = com.convx.music.playback.CrossfadeEnvelope.outgoingGain(progress).toDouble()
                    if (progress >= 1f) break
                    delay(FADE_STEP_MS)
                }
                // Silent now; let it decode its last moments so its analysis (AutoMix) is complete.
                kotlinx.coroutines.withTimeoutOrNull(OUTGOING_TAIL_MS) {
                    while (outgoing.status == FfmpegAudioDeck.Status.READY) delay(FADE_STEP_MS)
                }
            } finally {
                incoming.fade = 1.0
                outgoing.stop()
                if (fadingDeck === outgoing) {
                    fadingDeck = null
                    fadingLoudnessDb = null
                }
            }
        }
    }

    /** Ends a running fade at once and forgets a prepared next track (manual skip, seek, error...). */
    private fun cancelTransition() {
        fadeJob?.cancel()
        fadeJob = null
        fadingDeck?.stop()
        fadingDeck = null
        fadingLoudnessDb = null
        dropPrepared()
    }

    private fun dropPrepared() {
        preparing?.cancel()
        preparing = null
        preparingFor = null
        plannedWindow = null
        prepared?.deck?.stop()
        prepared = null
    }

    /** Analysis for this play when AutoMix is on and the track has none saved yet (only from the start). */
    private suspend fun analysisFor(track: PlaybackRequestTrack, startPositionMs: Long, expectedDurationMs: Long?): DeckAnalysis? {
        val cache = analysisCache ?: return null
        if (playbackSettings.transitionMode != com.convx.music.playback.PlaybackTransitionMode.AUTO_MIX) return null
        if (startPositionMs > 0L) return null
        val identity = track.analysisIdentity
        if (cache.analysisFor(identity) != null) return null
        // Saved by an earlier session: read it here rather than racing the cache's own preload.
        val saved = runCatching {
            kotlinx.coroutines.withContext(Dispatchers.IO) { trackAnalysisRepository?.get(identity) }
        }.getOrNull()
        if (saved != null) {
            cache.update(identity, saved)
            return null
        }
        return DeckAnalysis(identity, expectedDurationMs) { analysis ->
            scope.launch {
                cache.update(identity, analysis)
                System.err.println("[playback] analysed $identity: ${"%.1f".format(analysis.bpm)} bpm")
                runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { trackAnalysisRepository?.save(identity, analysis) } }
            }
        }
    }

    /** Test hook: the crossfade gains of the current deck and of the one fading out (null when none). */
    internal fun transitionGains(): Pair<Double, Double?> = deck.fade to fadingDeck?.fade

    private class PreparedTransition(
        val key: String,
        val index: Int,
        val track: PlaybackRequestTrack,
        val window: com.convx.music.playback.PlaybackTransitionWindow,
        val deck: FfmpegAudioDeck,
        val loudnessDb: Double?,
        val streamDurationMs: Long?,
    )

    private fun publish() {
        val track = currentRequest
        mutablePlaybackSnapshot.value = if (track == null) PlaybackSnapshot.EMPTY else PlaybackSnapshot(
            track = PlaybackTrackSnapshot(
                id = track.id,
                title = track.title,
                artists = track.artists,
                providerId = track.providerId,
                artworkUrl = track.artworkUrl,
            ),
            phase = phase,
            playWhenReady = shouldPlayAfterResolve,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            mediaItemIndex = currentIndex,
            mediaItemCount = queue.size,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            canSkipPrevious = currentIndex > 0 || repeatMode == PlaybackRepeatMode.ALL,
            canSkipNext = currentIndex in queue.indices &&
                (currentIndex < queue.lastIndex || repeatMode == PlaybackRepeatMode.ALL),
            errorMessage = errorMessage,
        )
        persistCheckpoint()
    }

    private fun persistCheckpoint(force: Boolean = false) {
        if (released) return
        checkpointWriter.save(currentCheckpoint(), force = force)
    }

    private fun currentCheckpoint() = PlaybackCheckpoint(
        // Store the stream's length on the current item when the catalog did not provide one,
        // so a restored session shows the progress bar in place before playback resumes.
        queue = queue.mapIndexed { index, track ->
            if (index == currentIndex && track.durationMs == null && durationMs != null) track.copy(durationMs = durationMs) else track
        },
        currentIndex = currentIndex,
        positionMs = positionMs,
        repeatMode = repeatMode,
        shuffleEnabled = shuffleEnabled,
        unshuffledOrder = unshuffledQueue?.takeIf { shuffleEnabled }?.let { original ->
            original.mapNotNull { track -> queue.indexOfFirst { it.sameTrack(track) }.takeIf { it >= 0 } }
        },
    )

    private fun publishQueueSnapshot() {
        mutableQueueSnapshot.value = PlaybackQueueSnapshot(
            entries = queue.map { track ->
                PlaybackQueueEntry(
                    id = track.id,
                    title = track.title,
                    artists = track.artists,
                    artworkUrl = track.artworkUrl,
                    providerId = track.providerId,
                    durationMs = track.durationMs,
                    origin = track.queueOrigin,
                )
            },
            currentIndex = currentIndex,
        )
    }

    private fun PlaybackRequestTrack.sameTrack(other: PlaybackRequestTrack): Boolean =
        providerId == other.providerId && id == other.id

    private companion object {
        const val STARTUP_TIMEOUT_MS = 45_000L
        const val BUFFERING_POLL_MS = 100L
        const val PLAYBACK_POLL_MS = 250L
        const val UNAVAILABLE_SKIP_MS = 2_500L
        const val KNOWN_UNAVAILABLE_SKIP_MS = 900L
        const val UNAVAILABLE_MEMORY_MS = 30 * 60_000L
        const val RESTART_THRESHOLD_MS = 3_000L
        /** The next track is resolved and loaded this long before its transition starts. */
        const val PRELOAD_LEAD_MS = 20_000L
        /** Transitions are planned once the track is this close to its end. */
        const val PLANNING_HORIZON_MS = 60_000L
        const val FADE_STEP_MS = 40L
        const val OUTGOING_TAIL_MS = 2_000L
    }
}

/** Spanish, user-facing explanation of why a track could not start. */
private fun playbackErrorText(error: Throwable): String = when (error) {
    is com.music.innertube.AudioStreamUnavailableException -> when (error.reason) {
        com.music.innertube.AudioStreamUnavailableException.Reason.SIGN_IN_REQUIRED ->
            "Esta canción requiere iniciar sesión en YouTube Music."
        com.music.innertube.AudioStreamUnavailableException.Reason.RESTRICTED_FOR_ACCOUNT ->
            "YouTube no permite reproducir esta canción con tu cuenta (restricción de edad o de región)."
        com.music.innertube.AudioStreamUnavailableException.Reason.NO_STREAM ->
            "No se pudo obtener el audio de esta canción desde YouTube."
    }
    else -> if (error.message?.contains("previews shorter", ignoreCase = true) == true) {
        "YouTube solo ofrece una vista previa de esta canción."
    } else {
        "No se pudo iniciar la reproducción."
    }
}
