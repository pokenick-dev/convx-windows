package com.convx.music.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Java2DFrameConverter
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import javax.imageio.ImageIO

/** One audio file of the user's music folders, with the tags read from it. */
@Serializable
data class LocalTrack(
    val path: String,
    val title: String,
    val artist: String,
    val album: String,
    val trackNumber: Int? = null,
    val durationMs: Long? = null,
    val modified: Long,
    val size: Long,
    /** Cached cover image (embedded art or the folder's cover.jpg); null when there is none. */
    val coverPath: String? = null,
)

data class LocalLibraryState(
    val folders: List<String> = emptyList(),
    val tracks: List<LocalTrack> = emptyList(),
    val isScanning: Boolean = false,
    /** Files read so far in the current scan, for progress. */
    val scanned: Int = 0,
)

/**
 * The music on this PC: folders chosen by the user, scanned in the background. Tags and covers come from
 * FFmpeg (already used for playback); the index is cached so a rescan only reads new or changed files.
 */
internal class LocalLibrary(private val directory: Path = DesktopPaths.dataDirectory) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val foldersFile = directory.resolve("local-folders.json")
    private val indexFile = directory.resolve("local-index.json")
    private val coverDirectory = directory.resolve("local-covers")
    private val mutableState = MutableStateFlow(LocalLibraryState())
    private var scan: Job? = null
    val state: StateFlow<LocalLibraryState> = mutableState.asStateFlow()

    init {
        // Read synchronously (two small files) so a folder added right away is never overwritten.
        val folders = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), Files.readString(foldersFile))
        }.getOrDefault(emptyList())
        val cached = runCatching {
            json.decodeFromString(ListSerializer(LocalTrack.serializer()), Files.readString(indexFile))
        }.getOrDefault(emptyList())
        mutableState.value = LocalLibraryState(folders = folders, tracks = cached.inFolders(folders).sorted())
        if (folders.isNotEmpty()) rescan()
    }

    fun addFolder(folder: File) {
        val path = folder.absolutePath
        val folders = mutableState.value.folders
        if (folders.any { path.startsWith(it) }) return
        saveFolders(folders.filterNot { it.startsWith(path) } + path)
        rescan()
    }

    fun removeFolder(path: String) {
        val folders = mutableState.value.folders - path
        saveFolders(folders)
        mutableState.value = mutableState.value.copy(tracks = mutableState.value.tracks.inFolders(folders))
        persistIndex(mutableState.value.tracks)
    }

    /** Re-reads the folders: unchanged files keep their cached tags; new or modified ones are read again. */
    fun rescan() {
        scan?.cancel()
        scan = scope.launch {
            val folders = mutableState.value.folders
            val previous = mutableState.value.tracks.associateBy { it.path }
            mutableState.value = mutableState.value.copy(isScanning = true, scanned = 0)
            val found = mutableListOf<LocalTrack>()
            val foundPaths = HashSet<String>()
            var scanned = 0
            for (folder in folders) {
                val root = File(folder)
                if (!root.isDirectory) continue
                for (file in root.walkTopDown().onEnter { !it.isHidden }) {
                    if (!isActive) return@launch
                    if (!file.isFile || file.extension.lowercase() !in AUDIO_EXTENSIONS) continue
                    val cached = previous[file.absolutePath]
                    val track = if (cached != null && cached.modified == file.lastModified() && cached.size == file.length()) {
                        // A cover image can be added (or deleted) next to an unchanged file: look again when needed.
                        if (cached.coverPath?.let { File(it).isFile } == true) cached else cached.copy(coverPath = folderCover(file))
                    } else readTrack(file) ?: continue
                    found += track
                    foundPaths += track.path
                    scanned++
                    if (scanned % PUBLISH_EVERY == 0) {
                        // Keep showing not-yet-rescanned tracks so the list does not shrink mid-scan.
                        val pending = previous.values.filter { it.path !in foundPaths }
                        mutableState.value = mutableState.value.copy(tracks = (found + pending).inFolders(folders).sorted(), scanned = scanned)
                    }
                }
            }
            val tracks = found.sorted()
            mutableState.value = mutableState.value.copy(tracks = tracks, isScanning = false, scanned = scanned)
            persistIndex(tracks)
        }
    }

    fun close() = scope.cancel()

    private fun readTrack(file: File): LocalTrack? = try {
        val grabber = FFmpegFrameGrabber(file)
        try {
            grabber.start()
            val tags = grabber.metadata.mapKeys { it.key.lowercase() }
            val trackNumber = tags["track"]?.substringBefore('/')?.trim()?.toIntOrNull()
            LocalTrack(
                path = file.absolutePath,
                title = tags["title"]?.takeIf(String::isNotBlank) ?: file.nameWithoutExtension,
                artist = (tags["artist"] ?: tags["album_artist"])?.takeIf(String::isNotBlank) ?: "Artista desconocido",
                album = tags["album"]?.takeIf(String::isNotBlank) ?: file.parentFile?.name.orEmpty(),
                trackNumber = trackNumber,
                durationMs = grabber.lengthInTime.takeIf { it > 0L }?.div(1_000L),
                modified = file.lastModified(),
                size = file.length(),
                coverPath = embeddedCover(grabber, file) ?: folderCover(file),
            )
        } finally {
            runCatching { grabber.stop() }
            runCatching { grabber.release() }
        }
    } catch (error: Throwable) {
        System.err.println("[local] could not read ${file.name}: $error")
        null
    }

    /** The picture attached to the file (ID3 APIC, MP4 covr, FLAC picture), cached as JPEG once per album. */
    private fun embeddedCover(grabber: FFmpegFrameGrabber, file: File): String? = runCatching {
        if (grabber.videoStream < 0 && grabber.imageWidth <= 0) return null
        val key = sha1((file.parentFile?.absolutePath.orEmpty()) + "|" + (grabber.metadata["album"] ?: file.nameWithoutExtension))
        val target = coverDirectory.resolve("$key.jpg").toFile()
        if (target.isFile) return target.absolutePath
        val frame = grabber.grabImage() ?: return null
        val image = Java2DFrameConverter().convert(frame) ?: return null
        Files.createDirectories(coverDirectory)
        ImageIO.write(image, "jpg", target)
        target.absolutePath
    }.getOrNull()

    /**
     * The album's picture next to the file: a usual name first (cover, folder, front, album art; any image
     * extension, in any case), then Windows Media Player's AlbumArt_…_Large.jpg, then the only or largest image.
     */
    private fun folderCover(file: File): String? {
        val images = file.parentFile?.listFiles()?.filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }.orEmpty()
        if (images.isEmpty()) return null
        return (
            FOLDER_COVER_NAMES.firstNotNullOfOrNull { name -> images.firstOrNull { it.nameWithoutExtension.equals(name, ignoreCase = true) } }
                ?: images.firstOrNull { it.name.startsWith("AlbumArt_", ignoreCase = true) && it.nameWithoutExtension.endsWith("_Large", ignoreCase = true) }
                ?: images.maxByOrNull { it.length() }
            )?.absolutePath
    }

    private fun saveFolders(folders: List<String>) {
        mutableState.value = mutableState.value.copy(folders = folders)
        runCatching {
            Files.createDirectories(directory)
            Files.writeString(foldersFile, json.encodeToString(ListSerializer(String.serializer()), folders))
        }
    }

    private fun persistIndex(tracks: List<LocalTrack>) {
        runCatching {
            Files.createDirectories(directory)
            Files.writeString(indexFile, json.encodeToString(ListSerializer(LocalTrack.serializer()), tracks))
        }
    }

    private fun List<LocalTrack>.inFolders(folders: List<String>) = filter { track -> folders.any { track.path.startsWith(it) } }

    private fun List<LocalTrack>.sorted() = sortedWith(
        compareBy<LocalTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.album }
            .thenBy { it.trackNumber ?: Int.MAX_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
    )

    private fun sha1(value: String) = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        const val PROVIDER = "local"
        private const val PUBLISH_EVERY = 50
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "alac", "aiff", "aif")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
        private val FOLDER_COVER_NAMES = listOf("cover", "folder", "front", "albumart", "album", "albumartsmall", "artwork", "portada")
    }
}
