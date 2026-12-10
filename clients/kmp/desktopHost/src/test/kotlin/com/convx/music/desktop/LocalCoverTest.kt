package com.convx.music.desktop

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.convx.music.desktop.ui.toCatalogTrack
import kotlinx.coroutines.runBlocking
import org.bytedeco.javacpp.Loader
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Covers of local music, end to end: real files with embedded art (MP3/M4A/FLAC) and folder images, in folders
 * with spaces and accents like real libraries, read by [LocalLibrary] and loaded by Coil as the app does.
 */
class LocalCoverTest {
    private val ffmpeg: String = Loader.load(org.bytedeco.ffmpeg.ffmpeg::class.java)

    private fun image(file: File, color: Color, format: String = "jpg") {
        val picture = BufferedImage(300, 300, BufferedImage.TYPE_INT_RGB)
        picture.createGraphics().apply { this.color = color; fillRect(0, 0, 300, 300); dispose() }
        file.parentFile.mkdirs()
        check(ImageIO.write(picture, format, file)) { "no writer for $format" }
    }

    private fun run(vararg args: String) {
        val process = ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "ffmpeg failed: $output" }
    }

    /** One second of tone with [cover] attached as the file's picture, tagged with [album]. */
    private fun withArt(target: File, cover: File, album: String) {
        target.parentFile.mkdirs()
        val codec = when (target.extension) {
            "mp3" -> listOf("-c:a", "libmp3lame", "-id3v2_version", "3")
            "m4a" -> listOf("-c:a", "aac")
            else -> listOf("-c:a", "flac")
        }
        run(
            "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-i", cover.absolutePath,
            "-map", "0:a", "-map", "1:v", *codec.toTypedArray(), "-c:v", "mjpeg",
            "-disposition:v", "attached_pic", "-metadata", "album=$album", "-metadata", "title=${target.nameWithoutExtension}",
            target.absolutePath,
        )
    }

    private fun plain(target: File, album: String) {
        target.parentFile.mkdirs()
        run("-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-c:a", "libmp3lame", "-metadata", "album=$album", target.absolutePath)
    }

    @Test
    fun coversOfLocalFilesLoadInTheApp() {
        val root = Files.createTempDirectory("convx-local").toFile()
        try {
            val music = root.resolve("Mi música/Álbumes favoritos")
            val art = root.resolve("art").apply { mkdirs() }
            image(art.resolve("red.jpg"), Color.RED)
            withArt(music.resolve("Con carátula/01 Canción.mp3"), art.resolve("red.jpg"), "Rojo")
            withArt(music.resolve("Con carátula M4A/01 Tema.m4a"), art.resolve("red.jpg"), "Rojo M4A")
            withArt(music.resolve("Con carátula FLAC/01 Pista.flac"), art.resolve("red.jpg"), "Rojo FLAC")
            plain(music.resolve("Cover jpg/01 Uno.mp3"), "Cover jpg")
            image(music.resolve("Cover jpg/Cover.jpg"), Color.BLUE)
            plain(music.resolve("Folder jpeg/01 Dos.mp3"), "Folder jpeg")
            image(music.resolve("Folder jpeg/folder.jpeg"), Color.GREEN)
            plain(music.resolve("Otra imagen/01 Tres.mp3"), "Otra imagen")
            image(music.resolve("Otra imagen/Portada del disco.png"), Color.YELLOW, "png")

            val data = root.resolve("data").toPath()
            val library = LocalLibrary(data)
            library.addFolder(root.resolve("Mi música"))
            val deadline = System.currentTimeMillis() + 30_000
            while ((library.state.value.isScanning || library.state.value.tracks.size < 6) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val tracks = library.state.value.tracks
            assertEquals(6, tracks.size, "tracks: ${tracks.map { it.path }}")

            val loader = ImageLoader(PlatformContext.INSTANCE)
            val failures = tracks.mapNotNull { track ->
                val url = track.toCatalogTrack().artworkUrls.firstOrNull() ?: return@mapNotNull "${track.title}: no cover found"
                when (val result = runBlocking { loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build()) }) {
                    is SuccessResult -> null
                    is ErrorResult -> "${track.title}: $url did not load (${result.throwable})"
                }
            }
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
            library.close()

            // A rescan with the cached index keeps the covers.
            val again = LocalLibrary(data)
            val until = System.currentTimeMillis() + 30_000
            while (again.state.value.isScanning || again.state.value.tracks.size < 6) {
                if (System.currentTimeMillis() > until) fail("rescan did not finish")
                Thread.sleep(50)
            }
            again.state.value.tracks.forEach { assertNotNull(it.coverPath, "${it.title} lost its cover after a rescan") }
            again.close()
        } finally {
            root.deleteRecursively()
        }
    }
}
