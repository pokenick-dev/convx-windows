package com.convx.music.desktop

import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files

/**
 * Keeps one Convx per data directory. The first instance holds a file lock and listens on a loopback
 * port; a second launch tells it to come to the front and exits instead of opening another window
 * (and another audio engine on the same databases).
 */
internal object SingleInstance {
    @Volatile
    var onActivate: (() -> Unit)? = null

    // Held for the life of the process: releasing them would let another instance start.
    private var channel: FileChannel? = null
    private var lock: FileLock? = null
    private var server: ServerSocket? = null

    /** True when this process is the only instance; otherwise the running one was activated. */
    fun acquire(): Boolean {
        val directory = DesktopPaths.dataDirectory
        val portFile = directory.resolve("instance.port")
        val file = RandomAccessFile(directory.resolve("instance.lock").toFile(), "rw")
        val acquired = runCatching { file.channel.tryLock() }.getOrNull()
        if (acquired == null) {
            file.close()
            runCatching {
                val port = Files.readString(portFile).trim().toInt()
                Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                    socket.getOutputStream().write("activate\n".toByteArray())
                }
            }
            return false
        }
        channel = file.channel
        lock = acquired
        val listener = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        server = listener
        Files.writeString(portFile, listener.localPort.toString())
        Thread({
            while (!listener.isClosed) {
                val client = runCatching { listener.accept() }.getOrNull() ?: continue
                client.use { socket ->
                    val message = runCatching { socket.getInputStream().bufferedReader().readLine() }.getOrNull()
                    if (message == "activate") onActivate?.invoke()
                }
            }
        }, "convx-single-instance").apply { isDaemon = true }.start()
        return true
    }
}
