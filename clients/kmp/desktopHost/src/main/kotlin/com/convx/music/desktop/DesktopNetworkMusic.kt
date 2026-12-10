package com.convx.music.desktop

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.request.Options
import com.convx.music.playback.AudioStreamResolver
import com.convx.music.utils.NetworkArtworkFetcher
import com.convx.storage.data.NetworkMediaHttpServer
import com.convx.storage.data.RemoteNetworkLibraryRepository
import com.convx.storage.data.SmbFileSource
import com.convx.storage.data.StoredNetworkServerStore
import com.convx.storage.data.WebDavFileSource
import com.convx.storage.domain.NetworkFileSource
import com.convx.storage.domain.NetworkMediaUri
import com.convx.storage.domain.NetworkSnapshotStore
import com.convx.storage.presentation.NetworkAudioStreamResolver
import com.convx.storage.presentation.NetworkPlaybackEndpoint
import kotlinx.coroutines.Dispatchers
import java.nio.file.Path

/**
 * Music on the user's own servers: SMB shares and WebDAV folders, saved with their passwords encrypted
 * for this Windows user (DPAPI). Files reach FFmpeg through a local HTTP bridge on 127.0.0.1 that reads
 * the remote file in ranges, so seeking works and credentials never appear in a URL.
 */
class DesktopNetworkMusic internal constructor(
    sourcesFile: Path = DesktopPaths.dataDirectory.resolve("network-sources.bin"),
    webDav: NetworkFileSource = WebDavFileSource(),
    smb: NetworkFileSource = SmbFileSource(),
) : AutoCloseable {
    val repository = RemoteNetworkLibraryRepository(
        store = StoredNetworkServerStore(DpapiSnapshotStore(sourcesFile)),
        webDav = webDav,
        smb = smb,
        io = Dispatchers.IO,
    )
    private val bridge = NetworkMediaHttpServer(repository)

    /** Plays `network_music` tracks through the bridge and hands everything else to [fallback]. */
    fun resolver(fallback: AudioStreamResolver): AudioStreamResolver =
        NetworkAudioStreamResolver(repository, NetworkPlaybackEndpoint { id, mime -> bridge.createMediaSource(id, mime) }, fallback)

    /**
     * Cover art at `convx-network://` addresses. Coil maps text to a [Uri] before picking a fetcher, so the
     * shared String factory never matches; this one takes the Uri and reads through the same repository.
     */
    fun artworkFetcher(): Fetcher.Factory<Uri> = object : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == NetworkMediaUri.Scheme) NetworkArtworkFetcher(data.toString(), options, repository) else null
    }

    override fun close() {
        runCatching { bridge.close() }
        runCatching { repository.close() }
    }
}

/**
 * The saved sources (with their passwords) as one DPAPI-encrypted file, written atomically. A file that
 * exists but can't be decrypted is reported, not read as "no sources", so saving can't wipe it.
 */
private class DpapiSnapshotStore(private val path: Path) : NetworkSnapshotStore {
    private val writer = DesktopSecureSessionStore(path)
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    override suspend fun read(): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (!java.nio.file.Files.exists(path)) return@withContext null
        try {
            val bytes = java.nio.file.Files.readAllBytes(path)
            val plain = if (isWindows) com.sun.jna.platform.win32.Crypt32Util.cryptUnprotectData(bytes) else bytes
            plain.toString(Charsets.UTF_8)
        } catch (error: Exception) {
            throw com.convx.storage.domain.StorageException(com.convx.storage.domain.StorageError.CREDENTIALS_UNAVAILABLE, error)
        }
    }

    override suspend fun write(snapshot: String) = writer.write(snapshot)
}
