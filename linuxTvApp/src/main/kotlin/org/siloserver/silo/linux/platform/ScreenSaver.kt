package org.siloserver.silo.linux.platform

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

private const val SCREEN_SAVER = "org.freedesktop.ScreenSaver"

private interface SessionBus : Library {
    fun sd_bus_open_user(bus: PointerByReference): Int
    fun sd_bus_set_method_call_timeout(bus: Pointer, microseconds: Long): Int
    fun sd_bus_call_method(
        bus: Pointer, destination: String, path: String, iface: String, method: String,
        error: Pointer?, reply: PointerByReference?, signature: String, vararg args: Any,
    ): Int
    fun sd_bus_message_read(message: Pointer, signature: String, vararg args: Any): Int
    fun sd_bus_message_unref(message: Pointer): Pointer?
    fun sd_bus_close_unref(bus: Pointer): Pointer?
}

// The inhibitor belongs to its D-Bus connection. Keep a private connection
// open for the entire playing interval, even when the HUD has disappeared.
private suspend fun inhibitSessionIdle() {
    val api = Native.load("libsystemd.so.0", SessionBus::class.java)
    val connection = PointerByReference()
    if (api.sd_bus_open_user(connection) < 0) return
    val bus = connection.value
    try {
        api.sd_bus_set_method_call_timeout(bus, 1_000_000L)
        // Steam Gaming Mode uses the short path. Desktops expose the standard path.
        for (path in listOf("/ScreenSaver", "/org/freedesktop/ScreenSaver")) {
            val reply = PointerByReference()
            val result = api.sd_bus_call_method(
                bus, SCREEN_SAVER, path, SCREEN_SAVER, "Inhibit", null, reply, "ss", "Sciopticon", "Playing media",
            )
            if (result < 0) continue
            val cookie = IntByReference()
            try {
                if (api.sd_bus_message_read(reply.value, "u", cookie) <= 0) return
            } finally {
                api.sd_bus_message_unref(reply.value)
            }
            try {
                awaitCancellation()
            } finally {
                api.sd_bus_call_method(
                    bus, SCREEN_SAVER, path, SCREEN_SAVER, "UnInhibit", null, null, "u", cookie.value,
                )
            }
        }
    } finally {
        api.sd_bus_close_unref(bus)
    }
}

private interface XScreenSaver : Library {
    fun XOpenDisplay(name: String?): Pointer?
    fun XScreenSaverSuspend(display: Pointer, enabled: Int)
    fun XFlush(display: Pointer): Int
    fun XCloseDisplay(display: Pointer): Int
}

internal suspend fun keepScreenAwake() = withContext(Dispatchers.IO) {
    try {
        inhibitSessionIdle()
    } catch (_: LinkageError) {
        // libsystemd is optional outside SteamOS.
    }

    // Without a session service, suspend just the X server's idle blanker.
    // Closing this client releases the suspension without changing the timeout.
    try {
        val x = Native.load("Xss", XScreenSaver::class.java)
        val display = x.XOpenDisplay(null) ?: return@withContext
        try {
            x.XScreenSaverSuspend(display, 1)
            x.XFlush(display)
            awaitCancellation()
        } finally {
            x.XCloseDisplay(display)
        }
    } catch (_: LinkageError) {
        // Playback still works on minimal systems without the XScreenSaver extension.
    }
}
