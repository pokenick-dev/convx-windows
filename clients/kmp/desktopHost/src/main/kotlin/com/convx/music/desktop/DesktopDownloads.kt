package com.convx.music.desktop

import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.YOUTUBE_MUSIC_PROVIDER
import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackAudioStream
import com.convx.music.playback.PlaybackRequestTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration

/** A YouTube Music track saved on this PC, with what is needed to show and play it without a connection. */
@Serializable
data class DownloadedTrack(
    val id: String,
    val title: String,
    val artists: List<String>,
    val artistIds: List<String?> = emptyList(),
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Long? = null,
    val isExplicit: Boolean = false,
    /** Audio file name inside the downloads folder. */
    val file: String,
    val mimeType: String,
    val bitrate: Int = 0,
    val loudnessDb: Double? = null,
    /** Cover file name inside the downloads folder; null when it could not be saved. */
    val artwork: String? = null,
    val size: Long = 0,
    val downloadedAt: Long = 0,
    /** When it was asked for (one value per menu action) and its place in that album or playlist. */
    val batch: Long = 0,
    val position: Int = 0,
)

/** Latest request first; inside one album or playlist, its own order (downloads finish out of order). */
internal fun List<DownloadedTrack>.ordered(): List<DownloadedTrack> = sortedWith(
    compareByDescending<DownloadedTrack> { if (it.batch > 0) it.batch else it.downloadedAt }.thenBy { it.position },
)

sealed interface DownloadStatus {
    data object Queued : DownloadStatus
    /** [progress] in 0..1, or null while the size is not known yet. */
    data class Downloading(val progress: Float?) : DownloadStatus
    data class Failed(val message: String) : DownloadStatus
}

data class DownloadsState(
    /** Finished downloads, latest request first, each album/playlist in its own order. */
    val tracks: List<DownloadedTrack> = emptyList(),
    /** Downloads waiting, running or failed, by track id. */
    val active: Map<String, DownloadStatus> = emptyMap(),
    /** Catalog data of the active downloads, in the order they were asked for. */
    val pending: List<CatalogEntry.Track> = emptyList(),
) {
    val downloadedIds: Set<String> by lazy { tracks.mapTo(HashSet()) { it.id } }
    val totalBytes: Long get() = tracks.sumOf { it.size }
}

/**
 * Downloads for offline listening. Each track is resolved like for playback (same clients, PO tokens and
 * cipher fallback), fetched in ranged chunks (googlevideo throttles long single requests) and saved with
 * its cover and tags. [OfflineAudioStreamResolver] then plays the saved file instead of the network.
 */
class DesktopDownloads internal constructor(
    private val directory: Path = DesktopPaths.dataDirectory.resolve("downloads"),
    private val chunkBytes: Long = CHUNK_BYTES,
    maxParallel: Int = MAX_PARALLEL,
) {
    /** The resolver used for playback, minus the offline step; set when Koin builds it. */
    @Volatile
    var networkResolver: AudioStreamResolver? = null

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(maxParallel)
    private val jobs = HashMap<String, Job>()
    private val order = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Int>>()
    private val lastBatch = java.util.concurrent.atomic.AtomicLong()
    private val indexFile = directory.resolve("index.json")
    /** Files of removed downloads that Windows would not delete yet (open in the player); retried later. */
    private val trashFile = directory.resolve("pending-deletes.json")
    private val trash = LinkedHashSet<String>()
    private var sweepJob: Job? = null
    private val http = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(15))
        .build()
    private val mutableState = MutableStateFlow(DownloadsState())
    val state: StateFlow<DownloadsState> = mutableState.asStateFlow()

    init {
        val saved = runCatching {
            json.decodeFromString(ListSerializer(DownloadedTrack.serializer()), Files.readString(indexFile))
        }.getOrDefault(emptyList())
        // Drop entries whose file was deleted by hand.
        val present = saved.filter { directory.resolve(it.file).toFile().isFile }
        mutableState.value = DownloadsState(tracks = present.ordered())
        if (present.size != saved.size) persist()
        // Leftovers of downloads interrupted when the app closed.
        directory.toFile().listFiles { file -> file.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
        // Removed while still playing last time: no longer locked now.
        val leftovers = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), Files.readString(trashFile))
        }.getOrDefault(emptyList())
        if (leftovers.isNotEmpty()) deleteLater(leftovers)
    }

    /** The saved audio file of a YouTube track, when it is downloaded. */
    fun downloaded(id: String): Pair<DownloadedTrack, File>? {
        val track = mutableState.value.tracks.firstOrNull { it.id == id } ?: return null
        val file = directory.resolve(track.file).toFile()
        return if (file.isFile) track to file else null
    }

    fun isDownloaded(id: String) = id in mutableState.value.downloadedIds

    /** Queues [tracks] (YouTube ones not already saved or queued); returns how many were added. */
    fun download(tracks: List<CatalogEntry.Track>): Int {
        val current = mutableState.value
        val wanted = tracks
            .filter { it.id.providerId == YOUTUBE_MUSIC_PROVIDER && it.isPlayable }
            .distinctBy { it.id.value }
            .filter { it.id.value !in current.downloadedIds && current.active[it.id.value] !is DownloadStatus.Downloading && current.active[it.id.value] != DownloadStatus.Queued }
        if (wanted.isEmpty()) return 0
        val batch = lastBatch.updateAndGet { previous -> maxOf(previous + 1, System.currentTimeMillis()) }
        wanted.forEachIndexed { index, track -> order[track.id.value] = batch to index }
        mutableState.update { state ->
            state.copy(
                active = state.active + wanted.associate { it.id.value to DownloadStatus.Queued },
                pending = state.pending.filterNot { old -> wanted.any { it.id == old.id } } + wanted,
            )
        }
        wanted.forEach(::start)
        return wanted.size
    }

    fun retry(id: String) {
        val track = mutableState.value.pending.firstOrNull { it.id.value == id } ?: return
        mutableState.update { it.copy(active = it.active + (id to DownloadStatus.Queued)) }
        start(track)
    }

    /** Stops a waiting or running download and forgets it. */
    fun cancel(id: String) {
        synchronized(jobs) { jobs.remove(id) }?.cancel()
        mutableState.update { state -> state.copy(active = state.active - id, pending = state.pending.filterNot { it.id.value == id }) }
    }

    fun cancelAll() = mutableState.value.active.keys.toList().forEach(::cancel)

    /** Deletes a saved track (audio and cover). */
    fun remove(id: String) {
        val track = mutableState.value.tracks.firstOrNull { it.id == id } ?: return
        mutableState.update { state -> state.copy(tracks = state.tracks.filterNot { it.id == id }) }
        persist()
        deleteLater(listOfNotNull(track.file, track.artwork))
    }

    /** Deletes [names] now if possible; files Windows keeps locked are retried until they can go. */
    private fun deleteLater(names: List<String>) {
        synchronized(trash) { trash += names }
        sweep()
    }

    private fun sweep() {
        val inUse = mutableState.value.tracks.flatMapTo(HashSet()) { listOfNotNull(it.file, it.artwork) }
        synchronized(trash) {
            // Never delete what belongs to a current download (the same track downloaded again).
            trash.removeAll(inUse)
            trash.removeAll { name ->
                try {
                    Files.deleteIfExists(directory.resolve(name))
                    true
                } catch (_: java.io.IOException) {
                    false // still open (e.g. playing); try again later
                }
            }
            persistTrash()
            if (trash.isNotEmpty() && sweepJob?.isActive != true) {
                sweepJob = scope.launch {
                    kotlinx.coroutines.delay(SWEEP_RETRY_MS)
                    sweepJob = null
                    sweep()
                }
            }
        }
    }

    private fun persistTrash() {
        runCatching {
            if (trash.isEmpty()) Files.deleteIfExists(trashFile)
            else {
                Files.createDirectories(directory)
                Files.writeString(trashFile, json.encodeToString(ListSerializer(String.serializer()), trash.toList()))
            }
        }
    }

    fun removeAll() {
        cancelAll()
        mutableState.value.tracks.map { it.id }.forEach(::remove)
    }

    val folder: File get() = directory.toFile()

    fun close() = scope.cancel()

    private fun start(track: CatalogEntry.Track) {
        val id = track.id.value
        val job = scope.launch {
            slots.withPermit {
                if (!isActive) return@withPermit
                setStatus(id, DownloadStatus.Downloading(null))
                try {
                    val saved = fetch(track)
                    mutableState.update { state ->
                        state.copy(
                            tracks = (listOf(saved) + state.tracks.filterNot { it.id == id }).ordered(),
                            active = state.active - id,
                            pending = state.pending.filterNot { it.id.value == id },
                        )
                    }
                    persist()
                    System.err.println("[download] saved $id (${track.title}) ${saved.size} bytes")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    System.err.println("[download] failed $id (${track.title}): $error")
                    setStatus(id, DownloadStatus.Failed(failureText(error)))
                }
            }
        }
        synchronized(jobs) { jobs[id] = job }
        job.invokeOnCompletion { synchronized(jobs) { if (jobs[id] === job) jobs.remove(id) } }
    }

    private suspend fun fetch(track: CatalogEntry.Track): DownloadedTrack {
        val id = track.id.value
        val resolver = networkResolver ?: error("El reproductor todavía no está listo")
        val request = PlaybackRequestTrack(
            providerId = track.id.providerId,
            id = id,
            title = track.title,
            artists = track.artists.map { it.name },
            durationMs = track.durationMillis,
            artworkUrl = track.artworkUrls.firstOrNull(),
        )
        Files.createDirectories(directory)
        var stream = resolver.resolve(request).getOrThrow()
        var extension = extensionFor(stream.mimeType)
        var part = directory.resolve("$id.$extension$PART_SUFFIX")
        Files.deleteIfExists(part)
        try {
            var attempt = 0
            while (true) {
                try {
                    copyRanges(stream, part, id)
                    break
                } catch (error: HttpStatusException) {
                    // Stream URLs expire or get refused mid-way: resolve again and resume where it stopped.
                    if (++attempt > MAX_RESOLVE_RETRIES || error.status !in setOf(403, 410)) throw error
                    stream = resolver.resolve(request).getOrThrow()
                    if (extensionFor(stream.mimeType) != extension) {
                        // A different format: start over under the right name.
                        Files.deleteIfExists(part)
                        extension = extensionFor(stream.mimeType)
                        part = directory.resolve("$id.$extension$PART_SUFFIX")
                    }
                }
            }
            val target = directory.resolve("$id.$extension")
            // Downloaded again after a removal still waiting to be deleted: keep the new files.
            synchronized(trash) {
                if (trash.remove(target.fileName.toString()) or trash.remove("$id.jpg")) persistTrash()
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            val artwork = saveArtwork(id, track.artworkUrls.lastOrNull() ?: track.album?.artworkUrls?.lastOrNull())
            return DownloadedTrack(
                id = id,
                title = track.title,
                artists = track.artists.map { it.name },
                artistIds = track.artists.map { it.id?.value },
                album = track.album?.title,
                albumId = track.album?.id?.value,
                durationMs = stream.durationMs ?: track.durationMillis, // the real audio length; listings can be off by seconds
                isExplicit = track.isExplicit,
                file = target.fileName.toString(),
                mimeType = stream.mimeType,
                bitrate = stream.bitrate,
                loudnessDb = stream.loudnessDb,
                artwork = artwork,
                size = Files.size(target),
                downloadedAt = System.currentTimeMillis(),
                batch = order[id]?.first ?: System.currentTimeMillis(),
                position = order[id]?.second ?: 0,
            )
        } finally {
            Files.deleteIfExists(part)
        }
    }

    /** Appends the stream to [part] in [CHUNK_BYTES] ranges, starting from what is already there. */
    private suspend fun copyRanges(stream: PlaybackAudioStream, part: Path, id: String) {
        var offset = if (Files.exists(part)) Files.size(part) else 0L
        var total: Long? = null
        Files.newOutputStream(part, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND).use { out ->
            while (total == null || offset < total!!) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val end = offset + chunkBytes - 1
                val request = HttpRequest.newBuilder(URI(stream.url))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", USER_AGENT)
                    .header("Origin", "https://music.youtube.com")
                    .header("Referer", "https://music.youtube.com/")
                    .header("Range", "bytes=$offset-$end")
                    .GET()
                    .build()
                val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
                val status = response.statusCode()
                if (status != 200 && status != 206) {
                    response.body().close()
                    throw HttpStatusException(status)
                }
                if (status == 200 && offset > 0) {
                    // The server ignored the range: restart from the beginning with the whole body.
                    response.body().close()
                    throw IOException("El servidor no admite reanudar la descarga")
                }
                total = if (status == 206) {
                    response.headers().firstValue("Content-Range").orElse(null)
                        ?.substringAfter('/')?.toLongOrNull()
                } else {
                    response.headers().firstValueAsLong("Content-Length").let { if (it.isPresent) it.asLong else null }
                }
                val buffer = ByteArray(64 * 1024)
                var received = 0L
                response.body().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        offset += read
                        received += read
                        total?.let { size -> setStatus(id, DownloadStatus.Downloading((offset.toFloat() / size).coerceIn(0f, 1f))) }
                    }
                }
                if (status == 200) return // whole file in one response
                if (total == null) total = offset // unknown size: one ranged answer is all there is
                if (received == 0L) throw IOException("La descarga se detuvo sin datos")
            }
        }
    }

    private fun saveArtwork(id: String, url: String?): String? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return null
        return runCatching {
            val response = http.send(
                HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(20)).header("User-Agent", USER_AGENT).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            if (response.statusCode() != 200 || response.body().isEmpty()) return null
            val name = "$id.jpg"
            Files.write(directory.resolve(name), response.body())
            name
        }.getOrNull()
    }

    private fun setStatus(id: String, status: DownloadStatus) {
        mutableState.update { state ->
            // A cancelled download must not come back through a late progress update.
            if (id !in state.active) state else state.copy(active = state.active + (id to status))
        }
    }

    @Synchronized
    private fun persist() {
        runCatching {
            Files.createDirectories(directory)
            val temporary = Files.createTempFile(directory, "index-", ".tmp")
            Files.writeString(temporary, json.encodeToString(ListSerializer(DownloadedTrack.serializer()), mutableState.value.tracks))
            Files.move(temporary, indexFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { System.err.println("[download] could not save the index: $it") }
    }

    /** A downloaded track as a catalog track (provider YouTube Music, so menus, likes and history keep working). */
    fun DownloadedTrack.toCatalogTrack(): CatalogEntry.Track = CatalogEntry.Track(
        id = CatalogId(YOUTUBE_MUSIC_PROVIDER, id),
        title = title,
        artworkUrls = listOfNotNull(artwork?.let { directory.resolve(it).toUri().toString() }),
        artists = artists.mapIndexed { index, name ->
            CatalogArtist(artistIds.getOrNull(index)?.let { CatalogId(YOUTUBE_MUSIC_PROVIDER, it) }, name)
        },
        album = album?.let { CatalogAlbumReference(albumId?.let { CatalogId(YOUTUBE_MUSIC_PROVIDER, it) }, it) },
        durationMillis = durationMs,
        isExplicit = isExplicit,
        isVideo = false,
        isPlayable = true,
    )

    private class HttpStatusException(val status: Int) : IOException("HTTP $status")

    private companion object {
        const val MAX_PARALLEL = 2
        const val MAX_RESOLVE_RETRIES = 2
        const val CHUNK_BYTES = 2L * 1024 * 1024
        const val PART_SUFFIX = ".part"
        const val SWEEP_RETRY_MS = 5_000L
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun extensionFor(mimeType: String): String = when {
            mimeType.contains("webm") -> "webm"
            mimeType.contains("mp4") || mimeType.contains("aac") -> "m4a"
            mimeType.contains("mpeg") -> "mp3"
            else -> "audio"
        }

        fun failureText(error: Throwable): String = when (error) {
            is com.music.innertube.AudioStreamUnavailableException -> when (error.reason) {
                com.music.innertube.AudioStreamUnavailableException.Reason.SIGN_IN_REQUIRED -> "Requiere iniciar sesión"
                else -> "YouTube no permite descargarla"
            }
            is java.net.ConnectException, is java.net.UnknownHostException, is java.net.http.HttpTimeoutException -> "Sin conexión"
            is HttpStatusException -> "Error del servidor (${error.status})"
            is java.nio.file.FileSystemException -> "El archivo está en uso; inténtalo de nuevo"
            else -> error.message?.take(80) ?: "No se pudo descargar"
        }
    }
}

/** Plays a downloaded YouTube track from disk (offline, no resolve); everything else goes to [delegate]. */
internal class OfflineAudioStreamResolver(
    private val downloads: DesktopDownloads,
    private val delegate: AudioStreamResolver,
) : AudioStreamResolver {
    init {
        downloads.networkResolver = delegate
    }

    override suspend fun resolve(track: PlaybackRequestTrack): Result<PlaybackAudioStream> {
        if (track.providerId == YOUTUBE_MUSIC_PROVIDER) {
            downloads.downloaded(track.id)?.let { (saved, file) ->
                System.err.println("[playback] offline file ${file.name}")
                return Result.success(
                    PlaybackAudioStream(
                        url = file.absolutePath,
                        mimeType = saved.mimeType,
                        durationMs = saved.durationMs ?: track.durationMs,
                        bitrate = saved.bitrate,
                        loudnessDb = saved.loudnessDb,
                    ),
                )
            }
        }
        return delegate.resolve(track)
    }
}
