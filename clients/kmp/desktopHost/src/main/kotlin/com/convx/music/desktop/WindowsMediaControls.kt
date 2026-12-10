package com.convx.music.desktop

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Windows System Media Transport Controls for the app window: the media flyout (volume keys, lock
 * screen) shows the current track, and the hardware media keys reach the app even when it is not focused.
 *
 * WinRT is called through raw COM vtables with JNA, on one MTA thread. Any failure only disables the
 * integration (logged); the in-window shortcuts keep working.
 */
internal class WindowsMediaControls private constructor(
    private val executor: java.util.concurrent.ExecutorService,
    private val controls: Pointer,
    private val updater: Pointer,
    private val music: Pointer,
    @Suppress("unused") private val handler: ButtonHandler, // must stay reachable while registered
) {
    enum class Button { PLAY, PAUSE, NEXT, PREVIOUS, STOP }
    enum class Status(val value: Int) { STOPPED(2), PLAYING(3), PAUSED(4) }

    private var lastTitle: String? = null
    private var lastArtist: String? = null
    private var lastArtwork: String? = null
    private var lastStatus: Status? = null
    private var lastHasPrevious: Boolean? = null
    private var lastHasNext: Boolean? = null

    /** Publishes the current track; unchanged values are not sent again. */
    fun update(title: String?, artist: String?, artworkUrl: String?, status: Status, hasPrevious: Boolean, hasNext: Boolean) {
        executor.execute {
            runCatching {
                if (status != lastStatus) {
                    call(controls, PUT_PLAYBACK_STATUS, status.value)
                    lastStatus = status
                }
                if (hasPrevious != lastHasPrevious) {
                    call(controls, PUT_IS_PREVIOUS_ENABLED, if (hasPrevious) 1 else 0)
                    lastHasPrevious = hasPrevious
                }
                if (hasNext != lastHasNext) {
                    call(controls, PUT_IS_NEXT_ENABLED, if (hasNext) 1 else 0)
                    lastHasNext = hasNext
                }
                if (title != lastTitle || artist != lastArtist || artworkUrl != lastArtwork) {
                    call(updater, UPDATER_PUT_TYPE, MEDIA_TYPE_MUSIC)
                    withHString(title.orEmpty()) { call(music, MUSIC_PUT_TITLE, it) }
                    withHString(artist.orEmpty()) { call(music, MUSIC_PUT_ARTIST, it) }
                    if (artworkUrl != lastArtwork) setThumbnail(artworkUrl)
                    call(updater, UPDATER_UPDATE)
                    lastTitle = title
                    lastArtist = artist
                    lastArtwork = artworkUrl
                }
            }.onFailure { System.err.println("[smtc] update failed: $it") }
        }
    }

    private fun setThumbnail(url: String?) {
        if (url.isNullOrBlank()) {
            call(updater, UPDATER_PUT_THUMBNAIL, Pointer.NULL)
            return
        }
        val uriFactory = activationFactory("Windows.Foundation.Uri", IID_URI_FACTORY)
        val uri = PointerByReference()
        try {
            withHString(url) { call(uriFactory, URI_CREATE, it, uri) }
        } finally {
            release(uriFactory)
        }
        val statics = activationFactory("Windows.Storage.Streams.RandomAccessStreamReference", IID_STREAM_REFERENCE_STATICS)
        val reference = PointerByReference()
        try {
            call(statics, STREAM_REFERENCE_CREATE_FROM_URI, uri.value, reference)
            call(updater, UPDATER_PUT_THUMBNAIL, reference.value)
        } finally {
            release(reference.value)
            release(uri.value)
            release(statics)
        }
    }

    /** COM delegate object for TypedEventHandler<SystemMediaTransportControls, ButtonPressedEventArgs>. */
    class ButtonHandler(private val onButton: (Button) -> Unit) {
        private val queryInterface = object : QueryInterfaceCallback {
            override fun invoke(self: Pointer, riid: Pointer, out: Pointer): Int {
                val iid = readGuid(riid)
                return if (iid == IID_IUNKNOWN || iid == IID_IAGILE || iid == IID_BUTTON_HANDLER) {
                    out.setPointer(0, self)
                    S_OK
                } else {
                    out.setPointer(0, Pointer.NULL)
                    E_NOINTERFACE
                }
            }
        }
        private val addRef = object : RefCountCallback { override fun invoke(self: Pointer): Int = 1 }
        private val release = object : RefCountCallback { override fun invoke(self: Pointer): Int = 1 }
        private val invoke = object : InvokeCallback {
            override fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int {
                if (args == null) return S_OK
                val button = IntByReference()
                if (vtableCall(args, ARGS_GET_BUTTON, button) == S_OK) {
                    when (button.value) {
                        0 -> Button.PLAY
                        1 -> Button.PAUSE
                        2 -> Button.STOP
                        6 -> Button.NEXT
                        7 -> Button.PREVIOUS
                        else -> null
                    }?.let { runCatching { onButton(it) } }
                }
                return S_OK
            }
        }
        private val vtable = Memory(4L * Native.POINTER_SIZE).apply {
            setPointer(0L, CallbackReference.getFunctionPointer(queryInterface))
            setPointer(1L * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(addRef))
            setPointer(2L * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(release))
            setPointer(3L * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(invoke))
        }
        val pointer: Pointer = Memory(Native.POINTER_SIZE.toLong()).apply { setPointer(0, vtable) }
    }

    private interface QueryInterfaceCallback : Callback { fun invoke(self: Pointer, riid: Pointer, out: Pointer): Int }
    private interface RefCountCallback : Callback { fun invoke(self: Pointer): Int }
    private interface InvokeCallback : Callback { fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int }

    companion object {
        private val combase by lazy { NativeLibrary.getInstance("combase") }

        /** Attaches to [windowHandle] (HWND). Null when SMTC is unavailable; the reason is logged. */
        fun attach(windowHandle: Long, onButton: (Button) -> Unit): WindowsMediaControls? {
            if (!System.getProperty("os.name").orEmpty().startsWith("Windows") || windowHandle == 0L) return null
            val executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "convx-smtc").apply { isDaemon = true }
            }
            return try {
                executor.submit<WindowsMediaControls> {
                    check(combase.getFunction("RoInitialize").invokeInt(arrayOf(1)).let { it == S_OK || it == S_FALSE || it == RPC_E_CHANGED_MODE }) {
                        "RoInitialize failed"
                    }
                    val interop = activationFactory("Windows.Media.SystemMediaTransportControls", IID_SMTC_INTEROP)
                    val controlsRef = PointerByReference()
                    try {
                        call(interop, INTEROP_GET_FOR_WINDOW, Pointer(windowHandle), guidMemory(IID_SMTC), controlsRef)
                    } finally {
                        release(interop)
                    }
                    val controls = controlsRef.value
                    call(controls, PUT_IS_ENABLED, 1)
                    call(controls, PUT_IS_PLAY_ENABLED, 1)
                    call(controls, PUT_IS_PAUSE_ENABLED, 1)
                    call(controls, PUT_IS_STOP_ENABLED, 0)
                    val updaterRef = PointerByReference()
                    call(controls, GET_DISPLAY_UPDATER, updaterRef)
                    // Music properties exist only once the updater's type is Music (else ERROR_NOT_SUPPORTED).
                    call(updaterRef.value, UPDATER_PUT_TYPE, MEDIA_TYPE_MUSIC)
                    val musicRef = PointerByReference()
                    call(updaterRef.value, UPDATER_GET_MUSIC_PROPERTIES, musicRef)
                    val handler = ButtonHandler(onButton)
                    val token = LongByReference()
                    call(controls, ADD_BUTTON_PRESSED, handler.pointer, token)
                    System.err.println("[smtc] attached")
                    WindowsMediaControls(executor, controls, updaterRef.value, musicRef.value, handler)
                }.get(10, TimeUnit.SECONDS)
            } catch (error: Throwable) {
                System.err.println("[smtc] unavailable: ${error.cause ?: error}")
                executor.shutdownNow()
                null
            }
        }

        private fun activationFactory(className: String, iid: UUID): Pointer {
            val factory = PointerByReference()
            withHString(className) { name ->
                checkHr(combase.getFunction("RoGetActivationFactory").invokeInt(arrayOf(name, guidMemory(iid), factory)), "RoGetActivationFactory($className)")
            }
            return factory.value
        }

        private fun <T> withHString(value: String, block: (Pointer) -> T): T {
            val handle = PointerByReference()
            checkHr(
                combase.getFunction("WindowsCreateString").invokeInt(arrayOf(WString(value), value.length, handle)),
                "WindowsCreateString",
            )
            return try {
                block(handle.value ?: Pointer.NULL)
            } finally {
                combase.getFunction("WindowsDeleteString").invokeInt(arrayOf(handle.value))
            }
        }

        private fun call(self: Pointer, index: Int, vararg args: Any?) {
            checkHr(vtableCall(self, index, *args), "vtable[$index]")
        }

        private fun vtableCall(self: Pointer, index: Int, vararg args: Any?): Int {
            val vtable = self.getPointer(0)
            val function = Function.getFunction(vtable.getPointer(index.toLong() * Native.POINTER_SIZE))
            return function.invokeInt(arrayOf(self, *args))
        }

        private fun release(self: Pointer?) {
            if (self != null && self != Pointer.NULL) runCatching { vtableCall(self, 2) }
        }

        private fun checkHr(hr: Int, what: String) {
            check(hr >= 0) { "$what failed: HRESULT 0x${Integer.toHexString(hr)}" }
        }

        private fun guidMemory(uuid: UUID): Memory = Memory(16).apply {
            val msb = uuid.mostSignificantBits
            val lsb = uuid.leastSignificantBits
            setInt(0, (msb ushr 32).toInt())
            setShort(4, (msb ushr 16).toShort())
            setShort(6, msb.toShort())
            for (i in 0 until 8) setByte(8L + i, (lsb ushr (56 - 8 * i)).toByte())
        }

        private fun readGuid(pointer: Pointer): UUID {
            val data1 = pointer.getInt(0).toLong() and 0xffffffffL
            val data2 = pointer.getShort(4).toLong() and 0xffffL
            val data3 = pointer.getShort(6).toLong() and 0xffffL
            var lsb = 0L
            for (i in 0 until 8) lsb = (lsb shl 8) or (pointer.getByte(8L + i).toLong() and 0xffL)
            return UUID((data1 shl 32) or (data2 shl 16) or data3, lsb)
        }

        private const val S_OK = 0
        private const val S_FALSE = 1
        private const val E_NOINTERFACE = 0x80004002.toInt()
        private const val RPC_E_CHANGED_MODE = 0x80010106.toInt()
        private const val MEDIA_TYPE_MUSIC = 1

        // ISystemMediaTransportControlsInterop (IInspectable-based)
        private const val INTEROP_GET_FOR_WINDOW = 6
        // ISystemMediaTransportControls
        private const val PUT_PLAYBACK_STATUS = 7
        private const val GET_DISPLAY_UPDATER = 8
        private const val PUT_IS_ENABLED = 11
        private const val PUT_IS_PLAY_ENABLED = 13
        private const val PUT_IS_STOP_ENABLED = 15
        private const val PUT_IS_PAUSE_ENABLED = 17
        private const val PUT_IS_PREVIOUS_ENABLED = 25
        private const val PUT_IS_NEXT_ENABLED = 27
        private const val ADD_BUTTON_PRESSED = 32
        // ISystemMediaTransportControlsDisplayUpdater
        private const val UPDATER_PUT_TYPE = 7
        private const val UPDATER_PUT_THUMBNAIL = 11
        private const val UPDATER_GET_MUSIC_PROPERTIES = 12
        private const val UPDATER_UPDATE = 17
        // IMusicDisplayProperties
        private const val MUSIC_PUT_TITLE = 7
        private const val MUSIC_PUT_ARTIST = 11
        // ISystemMediaTransportControlsButtonPressedEventArgs
        private const val ARGS_GET_BUTTON = 6
        // IUriRuntimeClassFactory / IRandomAccessStreamReferenceStatics
        private const val URI_CREATE = 6
        private const val STREAM_REFERENCE_CREATE_FROM_URI = 7

        private val IID_SMTC_INTEROP = UUID.fromString("ddb0472d-c911-4a1f-86d9-dc3d71a95f5a")
        private val IID_SMTC = UUID.fromString("99fa3ff4-1742-42a6-902e-087d41f965ec")
        private val IID_BUTTON_HANDLER = UUID.fromString("0557e996-7b23-5bae-aa81-ea0d671143a4")
        private val IID_URI_FACTORY = UUID.fromString("44a9796f-723e-4fdf-a218-033e75b0c084")
        private val IID_STREAM_REFERENCE_STATICS = UUID.fromString("857309dc-3fbf-4e7d-986f-ef3b1a07a964")
        private val IID_IUNKNOWN = UUID.fromString("00000000-0000-0000-c000-000000000046")
        private val IID_IAGILE = UUID.fromString("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90")
    }
}
