package com.convx.music.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** The updater against a local imitation of GitHub's releases API and download server. */
class UpdaterTest {
    private val installer = Random(7).nextBytes(3_000_000)
    private val installerSha = MessageDigest.getInstance("SHA-256").digest(installer).joinToString("") { "%02x".format(it) }
    private var release: String? = null
    private var releaseStatus = 200
    private var assetBytes = installer
    private val requests = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/repos/pokenick-dev/convx-windows/releases/latest") { exchange ->
            synchronized(requests) { requests += exchange.requestHeaders.getFirst("User-Agent").orEmpty() }
            val body = (release ?: "{}").toByteArray()
            exchange.sendResponseHeaders(if (release == null) 404 else releaseStatus, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        createContext("/download/Convx-2.1.0.exe") { exchange ->
            exchange.sendResponseHeaders(200, assetBytes.size.toLong())
            exchange.responseBody.use { out -> assetBytes.toList().chunked(100_000).forEach { out.write(it.toByteArray()); out.flush() } }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val dir: Path = Files.createTempDirectory("convx-updater")

    @AfterTest
    fun tearDown() {
        server.stop(0)
        dir.toFile().deleteRecursively()
    }

    private fun releaseJson(tag: String, sha: String? = installerSha, prerelease: Boolean = false, assetName: String = "Convx-2.1.0.exe") = """
        {"tag_name":"$tag","draft":false,"prerelease":$prerelease,"html_url":"https://github.com/pokenick-dev/convx-windows/releases/tag/$tag",
         "body":"**Novedades**\n- Algo mejor","assets":[
           {"name":"notas.txt","size":10,"browser_download_url":"$base/download/notas.txt"},
           {"name":"$assetName","size":${installer.size},"browser_download_url":"$base/download/Convx-2.1.0.exe"${if (sha != null) ",\"digest\":\"sha256:$sha\"" else ""}}]}
    """.trimIndent()

    private fun updater(
        version: String? = "2.0.5",
        app: File? = null,
        launched: MutableList<File> = mutableListOf(),
    ) = DesktopUpdater(
        currentVersion = version,
        appExecutable = app,
        apiBase = base,
        settingsFile = dir.resolve("updates.json"),
        downloadDirectory = dir.resolve("download"),
        launchScript = { launched += it },
    )

    private fun waitFor(updater: DesktopUpdater, what: String, condition: (UpdateState) -> Boolean): UpdateState {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val state = updater.state.value
            if (condition(state)) return state
            Thread.sleep(20)
        }
        fail("timed out waiting for $what; state ${updater.state.value}")
    }

    @Test
    fun offersANewerReleaseAndDownloadsIt() {
        release = releaseJson("v2.1.0")
        val updater = updater()
        runBlocking { updater.check(manual = true) }
        val available = assertIs<UpdateState.Available>(updater.state.value)
        assertEquals("2.1.0", available.info.version)
        assertEquals("Convx-2.1.0.exe", available.info.assetName)
        assertEquals(installer.size.toLong(), available.info.size)
        assertEquals(installerSha, available.info.sha256)
        assertTrue(available.info.notes.contains("Algo mejor"))
        assertEquals("Convx-Windows-Updater", requests.single())

        val seen = mutableListOf<UpdateState>()
        updater.download(available.info)
        val ready = waitFor(updater, "download") { seen += it; it is UpdateState.ReadyToInstall || it is UpdateState.Failed }
        assertIs<UpdateState.ReadyToInstall>(ready, "$ready")
        assertContentEquals(installer, ready.installer.readBytes())
        assertTrue(seen.any { it is UpdateState.Downloading }, "progress was reported")
        assertFalse(File(ready.installer.path + ".part").exists())
        updater.close()
    }

    @Test
    fun nothingToOfferWhenUpToDateOrNotARealRelease() {
        val cases = listOf(
            releaseJson("v2.0.5") to "same version",
            releaseJson("v2.0.4") to "older version",
            releaseJson("v2.1.0", prerelease = true) to "pre-release",
            releaseJson("v2.1.0", assetName = "Convx-2.1.0.msi") to "no .exe",
            null to "no release yet (404)",
        )
        for ((json, case) in cases) {
            release = json
            val updater = updater()
            runBlocking { updater.check(manual = true) }
            assertIs<UpdateState.UpToDate>(updater.state.value, case)
            updater.close()
        }
        // 2.0.10 is newer than 2.0.9 (numbers, not text).
        release = releaseJson("v2.0.10")
        val updater = updater(version = "2.0.9")
        runBlocking { updater.check(manual = true) }
        assertIs<UpdateState.Available>(updater.state.value)
        updater.close()
    }

    @Test
    fun aTamperedDownloadIsRejected() {
        release = releaseJson("v2.1.0")
        assetBytes = installer.copyOf().also { it[1234] = (it[1234] + 1).toByte() }
        val updater = updater()
        runBlocking { updater.check(manual = true) }
        updater.download((updater.state.value as UpdateState.Available).info)
        val failed = waitFor(updater, "rejection") { it is UpdateState.Failed || it is UpdateState.ReadyToInstall }
        assertIs<UpdateState.Failed>(failed)
        assertTrue(failed.message.contains("SHA-256"), failed.message)
        assertEquals("2.1.0", failed.info?.version, "the update can be retried")
        assertTrue(dir.resolve("download").toFile().listFiles().orEmpty().isEmpty(), "nothing left on disk")
        updater.close()
    }

    @Test
    fun aMissingServerIsReportedOnlyWhenAsked() {
        val updater = DesktopUpdater(
            currentVersion = "2.0.5", appExecutable = null, apiBase = "http://127.0.0.1:9",
            settingsFile = dir.resolve("updates.json"), downloadDirectory = dir.resolve("download"),
        )
        runBlocking { updater.check(manual = false) }
        assertIs<UpdateState.Idle>(updater.state.value, "an automatic check fails quietly")
        runBlocking { updater.check(manual = true) }
        val failed = assertIs<UpdateState.Failed>(updater.state.value)
        assertEquals("sin conexión con GitHub", failed.message)
        updater.close()
    }

    @Test
    fun installHandsOffToTheScriptAndQuits() {
        release = releaseJson("v2.1.0")
        val appFolder = dir.resolve("Program's Convx").toFile().apply { mkdirs() }
        val app = File(appFolder, "Convx.exe").apply { writeText("launcher") }
        val launched = mutableListOf<File>()
        val updater = updater(app = app, launched = launched)
        assertTrue(updater.canInstall)
        assertFalse(updater.install {}, "nothing downloaded yet")
        runBlocking { updater.check(manual = true) }
        updater.download((updater.state.value as UpdateState.Available).info)
        val ready = waitFor(updater, "download") { it is UpdateState.ReadyToInstall } as UpdateState.ReadyToInstall
        var quit = false
        assertTrue(updater.install { quit = true })
        assertTrue(quit)
        assertIs<UpdateState.Installing>(updater.state.value)
        val script = launched.single().readText()
        assertTrue("Wait-Process -Id ${ProcessHandle.current().pid()}" in script, script)
        assertTrue("'${ready.installer.absolutePath}'" in script, script)
        // The apostrophe in the folder name is doubled inside the single-quoted PowerShell strings.
        assertTrue("INSTALLDIR=\"' + '${appFolder.absolutePath.replace("'", "''")}'" in script, script)
        assertTrue("'/passive'" in script)
        assertTrue(script.trimEnd().endsWith("Start-Process -FilePath '${app.absolutePath.replace("'", "''")}'"), script)
        updater.close()
    }

    @Test
    fun devRunsCannotInstallAndAutoCheckIsRemembered() {
        val updater = updater(app = null)
        assertFalse(updater.canInstall)
        assertTrue(updater.settings.value.autoCheck, "on by default")
        updater.setAutoCheck(false)
        updater.close()
        val again = updater()
        assertFalse(again.settings.value.autoCheck)
        again.close()
        // No version (a build without one): never offers anything.
        release = releaseJson("v9.9.9")
        val unversioned = updater(version = null)
        runBlocking { unversioned.check(manual = true) }
        assertNull(unversioned.state.value.let { it as? UpdateState.Available })
        unversioned.close()
    }
}
