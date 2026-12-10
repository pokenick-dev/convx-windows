package com.convx.music.desktop

import com.convx.music.account.SecureSessionStore
import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal object DesktopPaths {
    val dataDirectory: Path by lazy {
        // -Dconvx.dataDir=<path> isolates a test instance's databases and session from the real one.
        System.getProperty("convx.dataDir")?.takeIf(String::isNotBlank)?.let { custom ->
            return@lazy Path.of(custom).also { Files.createDirectories(it) }
        }
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").orEmpty()
        val directory = when {
            os.startsWith("Windows") -> Path.of(System.getenv("APPDATA") ?: home, "Convx")
            os.startsWith("Mac") -> Path.of(home, "Library", "Application Support", "Convx")
            else -> Path.of(System.getenv("XDG_CONFIG_HOME") ?: Path.of(home, ".config").toString(), "convx")
        }
        Files.createDirectories(directory)
        directory
    }

    fun file(name: String): String = dataDirectory.resolve(name).toAbsolutePath().toString()
}

/** Stores the account session encrypted with Windows DPAPI (bound to the current Windows user). */
internal class DesktopSecureSessionStore(
    private val path: Path = DesktopPaths.dataDirectory.resolve("session.bin"),
) : SecureSessionStore {
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        if (!Files.exists(path)) return@withContext null
        try {
            val bytes = Files.readAllBytes(path)
            val plain = if (isWindows) Crypt32Util.cryptUnprotectData(bytes) else bytes
            plain.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun write(value: String) = withContext(Dispatchers.IO) {
        val plain = value.toByteArray(Charsets.UTF_8)
        val data = if (isWindows) Crypt32Util.cryptProtectData(plain) else plain
        Files.createDirectories(path.parent)
        val temporary = Files.createTempFile(path.parent, "session-", ".tmp")
        try {
            Files.write(temporary, data)
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        Unit
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        Files.deleteIfExists(path)
        Unit
    }
}
