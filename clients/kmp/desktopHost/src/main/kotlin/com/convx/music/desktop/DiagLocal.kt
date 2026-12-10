package com.convx.music.desktop

import kotlinx.coroutines.runBlocking
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.javacv.FFmpegFrameRecorder
import java.io.File
import java.nio.ShortBuffer
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin

/**
 * Local-music check without the UI: writes a few tagged test tones, scans them with [LocalLibrary] and
 * plays one with the real deck. `gradlew -p clients/kmp :desktopHost:diagLocal -Pdir=<folder>`.
 */
fun main(args: Array<String>) {
    val folder = File(args.firstOrNull() ?: error("folder argument required")).apply { mkdirs() }
    listOf(
        Triple("tono-a.mp3", avcodec.AV_CODEC_ID_MP3, Triple("Tono A", "Convx Pruebas", "Álbum de prueba")),
        Triple("tono-b.m4a", avcodec.AV_CODEC_ID_AAC, Triple("Tono B", "Convx Pruebas", "Álbum de prueba")),
        Triple("tono-c.flac", avcodec.AV_CODEC_ID_FLAC, Triple("Tono C", "Otro Artista", "Otro álbum")),
    ).forEachIndexed { index, (name, codec, tags) ->
        val file = File(folder, name)
        if (!file.exists()) writeTone(file, codec, 330.0 + index * 110, tags.first, tags.second, tags.third, index + 1)
    }
    val dataDir = Files.createTempDirectory("convx-local-diag")
    val library = LocalLibrary(dataDir)
    library.addFolder(folder)
    val deadline = System.currentTimeMillis() + 30_000
    while (System.currentTimeMillis() < deadline) {
        val state = library.state.value
        if (!state.isScanning && state.tracks.isNotEmpty()) break
        Thread.sleep(200)
    }
    val tracks = library.state.value.tracks
    System.err.println("[diag] scanned ${tracks.size} tracks")
    tracks.forEach { System.err.println("    ${it.title} | ${it.artist} | ${it.album} | #${it.trackNumber} | ${it.durationMs}ms | ${File(it.path).name}") }
    System.err.println("[diag] album first char U+%04X (Á is U+00C1)".format(tracks.first().album.codePointAt(0)))
    val first = tracks.firstOrNull() ?: kotlin.system.exitProcess(2)
    val stream = runBlocking {
        LocalAudioStreamResolver(object : com.convx.music.playback.AudioStreamResolver {
            override suspend fun resolve(track: com.convx.music.playback.PlaybackRequestTrack) = error("not local")
        }).resolve(com.convx.music.playback.PlaybackRequestTrack(LocalLibrary.PROVIDER, first.path, first.title, listOf(first.artist)))
    }.getOrThrow()
    val deck = FfmpegAudioDeck().apply { gain = 0.0 }
    deck.load(stream.url, 0L, playWhenReady = true)
    Thread.sleep(2_500)
    System.err.println("[diag] deck status=${deck.status} position=${deck.positionMs}ms")
    deck.stop()
    library.close()
    kotlin.system.exitProcess(0)
}

private fun writeTone(file: File, codec: Int, frequency: Double, title: String, artist: String, album: String, track: Int) {
    val sampleRate = 44_100
    FFmpegFrameRecorder(file, 2).apply {
        audioCodec = codec
        this.sampleRate = sampleRate
        if (codec != avcodec.AV_CODEC_ID_FLAC) audioBitrate = 128_000
        setMetadata("title", title)
        setMetadata("artist", artist)
        setMetadata("album", album)
        setMetadata("track", track.toString())
        start()
        val seconds = 4
        val samples = ShortArray(sampleRate * 2 * seconds)
        for (i in 0 until sampleRate * seconds) {
            val value = (sin(2 * PI * frequency * i / sampleRate) * 8_000).toInt().toShort()
            samples[i * 2] = value
            samples[i * 2 + 1] = value
        }
        recordSamples(sampleRate, 2, ShortBuffer.wrap(samples))
        stop()
        release()
    }
}
