package com.convx.music.desktop

import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.playback.PlaybackRequestTrack
import com.music.innertube.InnertubeAudioStreamResolver
import com.music.innertube.YouTubeRepository
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

/**
 * Headless download check: downloads one track into a scratch folder, then plays it back from disk
 * through [OfflineAudioStreamResolver]. `gradlew -p clients/kmp :desktopHost:diagDownload [-PvideoId=<id>] [-Pdir=<folder>]`.
 */
fun main(args: Array<String>) {
    val videoId = args.getOrNull(0) ?: "JrQAIqetNEk"
    val folder = Path.of(args.getOrNull(1) ?: "build/download-diag")
    com.music.innertube.innertubeStreamTrace = { System.err.println("[stream] $it") }
    com.music.innertube.DesktopStreamChallenges.solver = DesktopSignatureSolver()
    val downloads = DesktopDownloads(folder)
    val offline = OfflineAudioStreamResolver(downloads, InnertubeAudioStreamResolver(YouTubeRepository()))
    downloads.remove(videoId)
    Thread.sleep(300)
    val track = CatalogEntry.Track(
        id = CatalogId(YOUTUBE_MUSIC_PROVIDER, videoId), title = "diag", artworkUrls = emptyList(),
        artists = listOf(CatalogArtist(null, "diag")), album = null, durationMillis = null,
        isExplicit = false, isVideo = false, isPlayable = true,
    )
    val started = System.currentTimeMillis()
    System.err.println("[diag] queued=${downloads.download(listOf(track))}")
    var last: Any? = null
    while (true) {
        val state = downloads.state.value
        val status = state.active[videoId]
        if (status != last) { System.err.println("[diag] status $status"); last = status }
        if (downloads.isDownloaded(videoId) || status is DownloadStatus.Failed) break
        if (System.currentTimeMillis() - started > 180_000) { System.err.println("[diag] timeout"); kotlin.system.exitProcess(4) }
        Thread.sleep(250)
    }
    val saved = downloads.downloaded(videoId) ?: run { System.err.println("[diag] download FAILED"); kotlin.system.exitProcess(2) }
    System.err.println("[diag] saved ${saved.second} ${saved.second.length()} bytes in ${System.currentTimeMillis() - started}ms (${saved.first.mimeType})")
    val stream = runBlocking { offline.resolve(PlaybackRequestTrack("youtube_music", videoId, "diag", listOf("diag"))) }.getOrThrow()
    System.err.println("[diag] offline url=${stream.url}")
    val deck = FfmpegAudioDeck()
    deck.gain = 0.0
    deck.load(stream.url, 0L, playWhenReady = true)
    val deadline = System.currentTimeMillis() + 15_000
    while (System.currentTimeMillis() < deadline && deck.positionMs < 3_000 &&
        deck.status != FfmpegAudioDeck.Status.FAILED && deck.status != FfmpegAudioDeck.Status.ENDED
    ) Thread.sleep(200)
    System.err.println("[diag] deck status=${deck.status} position=${deck.positionMs}ms error=${deck.errorMessage}")
    val played = deck.positionMs
    deck.stop()
    kotlin.system.exitProcess(if (played >= 3_000) 0 else 3)
}
