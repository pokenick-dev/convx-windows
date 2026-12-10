package com.convx.music.desktop

import com.convx.music.playback.PlaybackRequestTrack
import com.music.innertube.InnertubeAudioStreamResolver
import com.music.innertube.YouTubeRepository
import com.music.innertube.innertubeStreamTrace
import kotlinx.coroutines.runBlocking

/**
 * Headless diagnostic: resolves a YouTube Music track and decodes a few seconds of it,
 * without the UI. Run with `gradlew -p clients/kmp :desktopHost:diagResolve -PvideoId=<id>`.
 */
fun main(args: Array<String>) {
    val videoId = args.firstOrNull() ?: "JrQAIqetNEk"
    System.err.println("[diag] java=${System.getProperty("java.version")} thread=${Thread.currentThread().name}")
    innertubeStreamTrace = { System.err.println("[stream] $it") }
    com.music.innertube.DesktopStreamChallenges.solver = DesktopSignatureSolver()
    System.getProperty("convx.diag.quality")?.let {
        com.music.innertube.InnertubeStreamPreferences.quality = com.music.innertube.InnertubeAudioQuality.valueOf(it)
    }
    val repository = YouTubeRepository()
    if (System.getProperty("convx.diag.session") == "true") {
        val stored = runBlocking { DesktopSecureSessionStore().read() }
        if (stored == null) {
            System.err.println("[diag] no stored session")
        } else {
            val session = kotlinx.serialization.json.Json.parseToJsonElement(stored) as kotlinx.serialization.json.JsonObject
            fun field(name: String) = (session[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
            repository.cookie = field("cookie")
            repository.visitorData = field("visitorData")
            repository.dataSyncId = field("dataSyncId")?.takeIf(String::isNotBlank)
            System.err.println("[diag] using stored session (cookie ${repository.cookie?.length ?: 0} chars)")
        }
    }
    if (System.getProperty("convx.diag.radio") == "true") {
        repository.locale = desktopContentLocale()
        System.err.println("[diag] locale ${repository.locale}")
        val next = runBlocking {
            repository.next(com.music.innertube.models.WatchEndpoint(videoId = videoId, playlistId = "RDAMVM$videoId"))
        }
        next.onSuccess { r ->
            System.err.println("[diag] radio: ${r.items.size} items, continuation=${r.continuation != null}")
            r.items.take(5).forEach { System.err.println("    ${it.title} - ${it.artists.joinToString { a -> a.name }}") }
        }.onFailure { System.err.println("[diag] radio FAILED $it") }
        val single = runBlocking { repository.next(com.music.innertube.models.WatchEndpoint(videoId = videoId, playlistId = "RDAMVM$videoId")) }.getOrNull()
        val match = single?.items?.firstOrNull { it.id == videoId }
        System.err.println("[diag] next(videoId): ${single?.items?.size} items, match=${match != null}")
        single?.items?.take(2)?.forEach { item ->
            System.err.println("    ${item.id} ${item.title} artists=${item.artists.map { it.name to it.id }} album=${item.album?.name to item.album?.id}")
        }
        val queued = runBlocking { repository.queue(videoIds = listOf(videoId)) }
        queued.onSuccess { items ->
            items.forEach { item ->
                System.err.println("[diag] queue(): ${item.id} ${item.title} artists=${item.artists.map { it.name to it.id }} album=${item.album?.name to item.album?.id}")
            }
        }.onFailure { System.err.println("[diag] queue() FAILED $it") }
        val home = runBlocking { repository.home() }
        System.err.println("[diag] home sections: " + home.getOrNull()?.sections?.take(4)?.joinToString { it.title.orEmpty() })
        kotlin.system.exitProcess(0)
    }
    if (System.getProperty("convx.diag.history") == "true") {
        fun latest() = runBlocking { repository.musicHistory() }.getOrNull()?.sections?.firstOrNull()?.songs
            ?.take(3)?.joinToString { "${it.title} (${it.id})" }
        System.err.println("[diag] history before: ${latest()}")
        runBlocking { DesktopListenHistory(repository).report(videoId) }
        Thread.sleep(4_000)
        System.err.println("[diag] history after:  ${latest()}")
        kotlin.system.exitProcess(0)
    }
    System.getProperty("convx.diag.library")?.takeIf(String::isNotBlank)?.let { browseId ->
        val page = runBlocking { repository.library(browseId) }
        System.err.println("[diag] library $browseId: " + page.fold(
            onSuccess = { "${it.items.size} items, first=${it.items.firstOrNull()?.title}" },
            onFailure = { "FAILED $it" },
        ))
        kotlin.system.exitProcess(0)
    }
    val search = runBlocking {
        com.music.innertube.catalog.InnertubeMusicCatalogRepository(repository)
            .search("bad bunny", com.convx.music.catalog.CatalogSearchFilter.ALL, null)
    }
    System.err.println("[diag] search: $search".take(400))
    if (System.getProperty("convx.diag.lyrics") == "true") {
        val query = com.convx.music.lyrics.LyricsQuery(
            videoId,
            System.getProperty("convx.diag.title") ?: "KING",
            System.getProperty("convx.diag.artist") ?: "Bad Bunny",
            System.getProperty("convx.diag.durationMs")?.toLongOrNull() ?: 181_663L,
        )
        for (source in com.convx.music.lyrics.data.desktopLyricsSources(repository)) {
            val started = System.currentTimeMillis()
            val lines = runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(15_000) { runCatching { source.lyrics(query) }.getOrElse { e -> System.err.println("[lyrics] ${source.id} error $e"); null } }
            }
            lines?.take(4)?.forEach { System.err.println("    @${it.timeMs} len=${it.text.length} words=${it.words.size} \"${it.text.take(50)}\"") }
            System.err.println(
                "[lyrics] ${source.id}: ${lines?.size ?: 0} lines in ${System.currentTimeMillis() - started}ms" +
                    (lines?.firstOrNull { it.text.isNotBlank() }?.let { " first=\"${it.text.take(40)}\" @${it.timeMs}" } ?: ""),
            )
        }
        kotlin.system.exitProcess(0)
    }
    if (System.getProperty("convx.diag.potoken") == "true" && repository.cookie.isNullOrBlank()) {
        val visitor = runBlocking { repository.refreshVisitorData() }
        System.err.println("[diag] visitorData: ${visitor.getOrNull()?.take(12)} error=${visitor.exceptionOrNull()}")
        visitor.getOrNull()?.let { visitorData ->
            val provider = DesktopWebPoTokenProvider()
            val started = System.currentTimeMillis()
            val tokens = runBlocking { provider.generate(videoId, visitorData) }
            System.err.println(
                "[diag] po tokens in ${System.currentTimeMillis() - started}ms: " +
                    "player=${tokens?.playerRequest?.length} streaming=${tokens?.streamingData?.length}",
            )
            val again = System.currentTimeMillis()
            runBlocking { provider.generate(videoId, visitorData) }
            System.err.println("[diag] second token (warm session) in ${System.currentTimeMillis() - again}ms")
            provider.close()
        }
    }
    val poTokens = if (System.getProperty("convx.diag.potoken") == "true") DesktopWebPoTokenProvider() else null
    val resolver = if (poTokens != null) InnertubeAudioStreamResolver(repository, poTokens) else InnertubeAudioStreamResolver(repository)
    val track = PlaybackRequestTrack(providerId = "youtube_music", id = videoId, title = "diag", artists = listOf("diag"))
    System.err.println("[diag] resolving $videoId")
    val stream = runBlocking { resolver.resolve(track) }.getOrElse {
        System.err.println("[diag] resolve FAILED: ${(it as? com.music.innertube.AudioStreamUnavailableException)?.reason}")
        it.printStackTrace()
        kotlin.system.exitProcess(2)
    }
    System.err.println("[diag] resolved ${stream.mimeType} ${stream.bitrate}bps duration=${stream.durationMs}")
    val deck = FfmpegAudioDeck()
    deck.gain = 0.0
    deck.load(stream.url, 0L, playWhenReady = true)
    val deadline = System.currentTimeMillis() + 15_000
    while (System.currentTimeMillis() < deadline && deck.positionMs < 3_000 &&
        deck.status != FfmpegAudioDeck.Status.FAILED && deck.status != FfmpegAudioDeck.Status.ENDED
    ) {
        Thread.sleep(200)
    }
    System.err.println("[diag] deck status=${deck.status} position=${deck.positionMs}ms error=${deck.errorMessage}")
    deck.stop()
    kotlin.system.exitProcess(if (deck.positionMs >= 3_000) 0 else 3)
}
