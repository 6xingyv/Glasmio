// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class WindowsMediaStatus { Idle, Buffering, Playing, Paused }
enum class WindowsMediaAction { Play, Pause, Next, Previous, Seek, Stop }

internal interface WindowsMediaNotify : StdCallLibrary.StdCallCallback {
    fun invoke(token: Long, revision: Long, command: Int, positionMs: Long)
}

internal interface WindowsMediaAbi : StdCallLibrary {
    fun glasmio_appwindow_smtc_identify(): Int
    fun glasmio_appwindow_smtc_open(
        owner: Pointer, token: Long, callback: WindowsMediaNotify, result: PointerByReference,
    ): Int
    fun glasmio_appwindow_smtc_update(
        handle: Pointer, revision: Long, status: Int, positionMs: Long, durationMs: Long, canSeek: Int,
        title: WString, artist: WString, album: WString,
    ): Int
    fun glasmio_appwindow_smtc_artwork(handle: Pointer, revision: Long, bytes: ByteArray, size: Int): Int
    fun glasmio_appwindow_smtc_close(handle: Pointer): Int
}

private val windowsMediaAbi: WindowsMediaAbi? by lazy {
    if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return@lazy null
    try {
        val explicit = System.getProperty("glasmio.windows.appWindowCaptionDll")
            ?: System.getenv("GLASMIO_WINDOWS_APPWINDOW_CAPTION_DLL")
        val path = if (explicit != null) Path.of(explicit).takeIf { it.isAbsolute && Files.isRegularFile(it) }
            else packagedWindowsAppWindowCaption()
        path?.let { Native.load(it.toString(), WindowsMediaAbi::class.java) }
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }
}

private val mediaTokens = AtomicLong(1L)
private val mediaCommands = ConcurrentHashMap<Long, (WindowsMediaAction, Long, Long) -> Unit>()

// Root the callback for the process lifetime. A revocation can race a callback
// already marshalled to this process; removing the token safely discards it.
private val mediaNotify = object : WindowsMediaNotify {
    override fun invoke(token: Long, revision: Long, command: Int, positionMs: Long) {
        val action = WindowsMediaAction.entries.getOrNull(command - 1) ?: return
        mediaCommands[token]?.invoke(action, revision, positionMs)
    }
}

/** Set the fallback Bell AppUserModelId before the first window; no registration or install. */
fun identifyWindowsMediaSessionApp() {
    try {
        windowsMediaAbi?.glasmio_appwindow_smtc_identify()
    } catch (_: LinkageError) {
        // The caption bridge is also used by older package builds.
    }
}

/** Capture the real Win32 handle on the AWT EDT before making the worker-side lease. */
fun prepareWindowsSystemMediaSession(owner: Window): WindowsMediaSessionHost? {
    if (!EventQueue.isDispatchThread() || !owner.isDisplayable) return null
    val abi = windowsMediaAbi ?: return null
    val hwnd = try {
        Native.getWindowPointer(owner)
    } catch (_: RuntimeException) {
        return null
    } catch (_: LinkageError) {
        return null
    }
    return WindowsMediaSessionHost(hwnd, abi)
}

class WindowsMediaSessionHost internal constructor(
    private val owner: Pointer,
    private val abi: WindowsMediaAbi,
) {
    /** Open, mutate and close on the same dedicated worker (WinRT apartment). */
    fun open(onCommand: (WindowsMediaAction, Long, Long) -> Unit): WindowsSystemMediaSession? {
        val token = mediaTokens.getAndIncrement()
        mediaCommands[token] = onCommand
        val reference = PointerByReference()
        return try {
            val result = abi.glasmio_appwindow_smtc_open(owner, token, mediaNotify, reference)
            if (result < 0 || reference.value == null) {
                mediaCommands.remove(token)
                if (result < 0) throw IllegalStateException("Windows SMTC open: 0x" + result.toUInt().toString(16))
                null
            } else WindowsSystemMediaSession(abi, reference.value, token)
        } catch (error: RuntimeException) {
            mediaCommands.remove(token)
            throw error
        } catch (_: LinkageError) {
            mediaCommands.remove(token)
            null
        }
    }
}

class WindowsSystemMediaSession internal constructor(
    private val abi: WindowsMediaAbi,
    private val handle: Pointer,
    private val token: Long,
) : AutoCloseable {
    private var closed = false

    fun update(
        revision: Long, status: WindowsMediaStatus, title: String, artist: String, album: String,
        positionMs: Long, durationMs: Long, canSeek: Boolean,
    ) {
        if (closed) return
        val code = abi.glasmio_appwindow_smtc_update(
            handle, revision, status.ordinal, positionMs, durationMs, if (canSeek) 1 else 0,
            metadata(title), metadata(artist), metadata(album),
        )
        check(code >= 0) { "Windows SMTC update: 0x" + code.toUInt().toString(16) }
    }

    fun updateArtwork(revision: Long, bytes: ByteArray) {
        if (!closed)
            abi.glasmio_appwindow_smtc_artwork(handle, revision, bytes, bytes.size)
    }

    override fun close() {
        if (closed) return
        closed = true
        mediaCommands.remove(token)
        abi.glasmio_appwindow_smtc_close(handle)
    }
}

private fun metadata(text: String): WString = WString(text.replace('\u0000', ' ').take(2048))
