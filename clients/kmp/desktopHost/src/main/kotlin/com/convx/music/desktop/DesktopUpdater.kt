package com.convx.music.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration

/** A newer Convx published as a GitHub release. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val pageUrl: String,
    val assetName: String,
    val assetUrl: String,
    val size: Long,
    /** Lowercase hex SHA-256 GitHub computed for the file; null on old releases that lack it. */
    val sha256: String?,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedAtMs: Long) : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val downloaded: Long) : UpdateState {
        val fraction: Float get() = if (info.size > 0) (downloaded.toFloat() / info.size).coerceIn(0f, 1f) else 0f
    }
    data class ReadyToInstall(val info: UpdateInfo, val installer: File) : UpdateState
    data object Installing : UpdateState
    data class Failed(val message: String, val info: UpdateInfo? = null) : UpdateState
}

@Serializable
data class UpdateSettings(val autoCheck: Boolean = true)

/**
 * Keeps the installed app up to date from the repository's GitHub releases: checks the latest release (on start
 * and every few hours when automatic checks are on, or on demand), downloads its .exe verifying GitHub's SHA-256,
 * then closes Convx, runs the installer over the current installation and opens the new version.
 */
class DesktopUpdater internal constructor(
    /** The running version, e.g. "2.0.5"; null in a build without one (nothing is offered then). */
    val currentVersion: String? = System.getProperty("jpackage.app-version"),
    /** The installed launcher (Convx.exe); null in dev runs, which can check but not install. */
    private val appExecutable: File? = System.getProperty("jpackage.app-path")?.let(::File)?.takeIf(File::isFile),
    private val apiBase: String = System.getenv("CONVX_UPDATE_API")?.takeIf(String::isNotBlank) ?: "https://api.github.com",
    private val repository: String = REPOSITORY,
    private val settingsFile: Path = DesktopPaths.dataDirectory.resolve("updates.json"),
    private val downloadDirectory: Path = Path.of(System.getProperty("java.io.tmpdir"), "convx-update"),
    private val now: () -> Long = System::currentTimeMillis,
    private val checkIntervalMs: Long = 6 * 60 * 60 * 1000L,
    private val firstCheckDelayMs: Long = 15_000L,
    /** Starts the hand-off script; tests replace it. */
    private val launchScript: (File) -> Unit = { script ->
        ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.absolutePath)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    },
) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var periodic: Job? = null
    private var download: Job? = null

    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    private val mutableSettings = MutableStateFlow(
        runCatching { json.decodeFromString(UpdateSettings.serializer(), Files.readString(settingsFile)) }.getOrDefault(UpdateSettings()),
    )
    val settings: StateFlow<UpdateSettings> = mutableSettings.asStateFlow()

    /** Whether this copy can replace itself (an installed build, not a dev run). */
    val canInstall: Boolean get() = appExecutable != null

    /** Starts the automatic checks (when on). */
    fun start() {
        if (!settings.value.autoCheck || currentVersion == null) return
        periodic?.cancel()
        periodic = scope.launch {
            delay(firstCheckDelayMs)
            while (isActive) {
                check(manual = false)
                delay(checkIntervalMs)
            }
        }
    }

    fun setAutoCheck(enabled: Boolean) {
        val next = mutableSettings.value.copy(autoCheck = enabled)
        mutableSettings.value = next
        runCatching {
            Files.createDirectories(settingsFile.parent)
            Files.writeString(settingsFile, json.encodeToString(UpdateSettings.serializer(), next))
        }
        if (enabled) start() else { periodic?.cancel(); periodic = null }
    }

    /** Asks GitHub for the latest release. A manual check reports failures; an automatic one stays quiet. */
    fun checkNow(): Job = scope.launch { check(manual = true) }

    internal suspend fun check(manual: Boolean) = lock.withLock {
        val current = mutableState.value
        // Never interrupt a download or an update that is ready.
        if (current is UpdateState.Downloading || current is UpdateState.ReadyToInstall || current is UpdateState.Installing) return@withLock
        val version = currentVersion ?: return@withLock
        if (manual) mutableState.value = UpdateState.Checking
        val result = runCatching { latestRelease() }
        mutableState.value = result.fold(
            onSuccess = { info ->
                when {
                    info == null || compareVersions(info.version, version) <= 0 -> UpdateState.UpToDate(now())
                    else -> UpdateState.Available(info)
                }
            },
            onFailure = { error ->
                System.err.println("[update] check failed: $error")
                if (manual) UpdateState.Failed(describe(error)) else current.takeUnless { it is UpdateState.Checking } ?: UpdateState.Idle
            },
        )
    }

    /** Downloads the installer of [info] with progress and checks it before offering to install. */
    fun download(info: UpdateInfo) {
        if (download?.isActive == true) return
        download = scope.launch {
            mutableState.value = UpdateState.Downloading(info, 0)
            val target = downloadDirectory.resolve(info.assetName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            val partial = target.resolveSibling(target.fileName.toString() + ".part")
            try {
                Files.createDirectories(downloadDirectory)
                val request = HttpRequest.newBuilder(URI.create(info.assetUrl))
                    .header("User-Agent", USER_AGENT).header("Accept", "application/octet-stream")
                    .timeout(Duration.ofMinutes(30)).GET().build()
                val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
                check(response.statusCode() == 200) { "HTTP ${response.statusCode()}" }
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                var lastReport = 0L
                response.body().use { input ->
                    Files.newOutputStream(partial).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            received += read
                            if (received - lastReport >= 512 * 1024) {
                                lastReport = received
                                mutableState.value = UpdateState.Downloading(info, received)
                            }
                        }
                    }
                }
                if (info.size > 0 && received != info.size) error("descarga incompleta ($received de ${info.size} bytes)")
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (info.sha256 != null && hash != info.sha256) error("la huella SHA-256 no coincide")
                Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
                mutableState.value = UpdateState.ReadyToInstall(info, target.toFile())
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                Files.deleteIfExists(partial)
                mutableState.value = UpdateState.Available(info)
                throw cancelled
            } catch (error: Throwable) {
                System.err.println("[update] download failed: $error")
                Files.deleteIfExists(partial)
                mutableState.value = UpdateState.Failed("No se pudo descargar la actualización: ${describe(error)}", info)
            }
        }
    }

    fun cancelDownload() {
        download?.cancel()
    }

    /**
     * Hands off to a small script that waits for Convx to close, runs the installer over this installation (same
     * folder, progress bar only) and opens the new version; then [quit] closes Convx. False when not possible.
     */
    fun install(quit: () -> Unit): Boolean {
        val ready = mutableState.value as? UpdateState.ReadyToInstall ?: return false
        val app = appExecutable ?: return false
        val script = downloadDirectory.resolve("install-update.ps1").toFile()
        script.writeText(installScript(ready.installer, app, ProcessHandle.current().pid()), Charsets.UTF_8)
        mutableState.value = UpdateState.Installing
        return runCatching { launchScript(script) }.fold(
            onSuccess = { quit(); true },
            onFailure = { error ->
                mutableState.value = UpdateState.Failed("No se pudo iniciar el instalador: ${describe(error)}", ready.info)
                false
            },
        )
    }

    override fun close() = scope.cancel()

    private fun latestRelease(): UpdateInfo? {
        val request = HttpRequest.newBuilder(URI.create("$apiBase/repos/$repository/releases/latest"))
            .header("Accept", "application/vnd.github+json").header("User-Agent", USER_AGENT)
            .timeout(Duration.ofSeconds(15)).GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 404) return null // no release published yet
        check(response.statusCode() == 200) { "GitHub respondió ${response.statusCode()}" }
        val release = json.parseToJsonElement(response.body()).jsonObject
        if (release.bool("draft") == true || release.bool("prerelease") == true) return null
        val tag = release.string("tag_name") ?: return null
        val asset = (release["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .firstOrNull { it.string("name").orEmpty().endsWith(".exe", ignoreCase = true) } ?: return null
        return UpdateInfo(
            version = tag.removePrefix("v").removePrefix("V"),
            notes = release.string("body").orEmpty(),
            pageUrl = release.string("html_url").orEmpty(),
            assetName = asset.string("name")!!,
            assetUrl = asset.string("browser_download_url") ?: return null,
            size = (asset["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
            sha256 = asset.string("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
        )
    }

    private fun describe(error: Throwable): String = when (error) {
        is java.net.ConnectException, is java.net.UnknownHostException, is java.net.http.HttpConnectTimeoutException ->
            "sin conexión con GitHub"
        is java.net.http.HttpTimeoutException -> "GitHub tardó demasiado en responder"
        else -> error.message ?: error.javaClass.simpleName
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val REPOSITORY = "pokenick-dev/convx-windows"
        private const val USER_AGENT = "Convx-Windows-Updater"

        /** PowerShell that waits for [pid] to exit, installs [installer] into [app]'s folder, then starts [app]. */
        internal fun installScript(installer: File, app: File, pid: Long): String {
            fun quote(value: String) = "'" + value.replace("'", "''") + "'"
            val folder = app.parentFile.absolutePath
            return """
                |${'$'}ErrorActionPreference = 'Continue'
                |Wait-Process -Id $pid -Timeout 60 -ErrorAction SilentlyContinue
                |Start-Sleep -Milliseconds 500
                |${'$'}setup = Start-Process -FilePath ${quote(installer.absolutePath)} -ArgumentList '/passive', ('INSTALLDIR="' + ${quote(folder)} + '"') -Wait -PassThru
                |Remove-Item -LiteralPath ${quote(installer.absolutePath)} -ErrorAction SilentlyContinue
                |Start-Process -FilePath ${quote(app.absolutePath)}
            """.trimMargin() + "\r\n"
        }
    }
}
