package com.convx.music.desktop

import com.convx.music.playback.PlaybackSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** One listen: a song that played for at least [DesktopPlayStats.MIN_LISTEN_MS]. */
@Serializable
internal data class Listen(
    val at: Long,
    val provider: String,
    val id: String,
    val title: String,
    val artists: List<String>,
    val artwork: String? = null,
    val ms: Long,
)

internal data class SongStat(val listen: Listen, val plays: Int, val ms: Long)
internal data class ArtistStat(val name: String, val plays: Int, val ms: Long, val artwork: String?)

internal data class PlayStats(
    val totalMs: Long,
    val plays: Int,
    val songs: List<SongStat>,
    val artists: List<ArtistStat>,
    val days: Int,
)

internal enum class StatsPeriod(val label: String, val days: Int?) {
    WEEK("7 días", 7), MONTH("30 días", 30), QUARTER("3 meses", 91), HALF("6 meses", 182), YEAR("1 año", 365), ALL("Todo", null)
}

/**
 * The listening log behind "Estadísticas": kept on this PC only (one JSON line per listen in
 * stats.jsonl), fed by the same playback snapshots as everything else. Time counts while the position
 * moves forward during playback, so seeking ahead or leaving a song paused doesn't add listening time.
 */
class DesktopPlayStats internal constructor(
    private val file: Path = DesktopPaths.dataDirectory.resolve("stats.jsonl"),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableListens = MutableStateFlow(load())
    internal val listens: StateFlow<List<Listen>> = mutableListens.asStateFlow()

    private var currentKey: String? = null
    private var current: Listen? = null
    private var playedMs = 0L
    private var lastPosition = 0L

    @Synchronized
    fun onPlayback(snapshot: PlaybackSnapshot) {
        val track = snapshot.track
        val key = track?.let { "${it.providerId}|${it.id}|${snapshot.mediaItemIndex}" }
        val restarted = key == currentKey && snapshot.positionMs < 3_000 && lastPosition - snapshot.positionMs > 10_000
        if (key != currentKey || restarted) {
            commit()
            currentKey = key
            current = track?.let { Listen(now(), it.providerId, it.id, it.title, it.artists, it.artworkUrl, 0) }
            playedMs = 0
            lastPosition = snapshot.positionMs
        }
        val delta = snapshot.positionMs - lastPosition
        if (snapshot.isPlaying && delta in 1..3_000) playedMs += delta
        lastPosition = snapshot.positionMs
    }

    /** Saves the song in progress if it already counts (call on exit). */
    @Synchronized
    fun flush() {
        commit()
        currentKey = null
        current = null
    }

    @Synchronized
    fun clear() {
        runCatching { Files.deleteIfExists(file) }
        mutableListens.value = emptyList()
    }

    private fun commit() {
        val listen = current?.copy(ms = playedMs) ?: return
        current = null
        if (listen.ms < MIN_LISTEN_MS) return
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(
                file, json.encodeToString(Listen.serializer(), listen) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND,
            )
        }.onFailure { System.err.println("[stats] could not save a listen: ${it.message}") }
        mutableListens.value = mutableListens.value + listen
    }

    private fun load(): List<Listen> = runCatching {
        if (!Files.exists(file)) return emptyList()
        Files.readAllLines(file, StandardCharsets.UTF_8).mapNotNull { line ->
            line.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(Listen.serializer(), it) }.getOrNull() }
        }
    }.getOrDefault(emptyList())

    companion object {
        const val MIN_LISTEN_MS = 30_000L
    }
}

/** Totals and rankings of [listens] in the last [period]. */
internal fun summarize(listens: List<Listen>, period: StatsPeriod, now: Long = System.currentTimeMillis()): PlayStats {
    val from = period.days?.let { now - it * 86_400_000L } ?: Long.MIN_VALUE
    val inPeriod = listens.filter { it.at >= from }
    val songs = inPeriod.groupBy { it.provider to it.id }.values.map { group ->
        SongStat(group.maxBy { it.at }, group.size, group.sumOf { it.ms })
    }.sortedWith(compareByDescending<SongStat> { it.plays }.thenByDescending { it.ms }.thenByDescending { it.listen.at })
    val artists = inPeriod.flatMap { listen -> listen.artists.filter(String::isNotBlank).distinct().map { it to listen } }
        .groupBy({ it.first.trim().lowercase() }, { it }).values.map { group ->
            ArtistStat(group.first().first.trim(), group.size, group.sumOf { it.second.ms }, group.maxBy { it.second.at }.second.artwork)
        }.sortedWith(compareByDescending<ArtistStat> { it.plays }.thenByDescending { it.ms })
    val days = inPeriod.map { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }.distinct().size
    return PlayStats(inPeriod.sumOf { it.ms }, inPeriod.size, songs, artists, days)
}
