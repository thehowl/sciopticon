package org.siloserver.silo.linux.input

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Window
import javax.swing.Timer

private interface XProperties : Library {
    fun XOpenDisplay(name: String?): Pointer?
    fun XDefaultRootWindow(display: Pointer): NativeLong
    fun XGetInputFocus(display: Pointer, focused: NativeLongByReference, revert: IntByReference): Int
    fun XInternAtom(display: Pointer, name: String, onlyIfExists: Int): NativeLong
    fun XGetWindowProperty(
        display: Pointer, window: NativeLong, property: NativeLong, offset: NativeLong, length: NativeLong,
        delete: Int, type: NativeLong, actualType: NativeLongByReference, format: IntByReference,
        count: NativeLongByReference, remaining: NativeLongByReference, data: PointerByReference,
    ): Int
    fun XFree(data: Pointer): Int
    fun XCloseDisplay(display: Pointer): Int
}

/**
 * Steam's overlay can take controller focus while the game stays visible and
 * its AWT window stays active. In Steam mode Gamescope publishes the app IDs
 * for input and for the base image separately.
 */
internal class GamescopeFocus private constructor(
    private val x: XProperties,
    private val display: Pointer,
) : AutoCloseable {
    private val root = x.XDefaultRootWindow(display)
    private val input = x.XInternAtom(display, "GAMESCOPE_FOCUSED_APP", 1)
    private val image = x.XInternAtom(display, "GAMESCOPE_FOCUSED_APP_GFX", 1)
    private val steamGame = x.XInternAtom(display, "STEAM_GAME", 1)

    private val focusedWindow = x.XInternAtom(display, "GAMESCOPE_FOCUSED_WINDOW", 1)
    private var recovery: Timer? = null

    // Gamescope can focus the X11 frame instead of AWT's focus proxy when
    // switching the base layer or overlay. Restore the text component only
    // when both the compositor and X11 already have our frame focused.
    fun recoverFocus(window: Window?, onHidden: () -> Unit) {
        recovery?.stop()
        if (window == null || !window.isShowing) return
        val id = Native.getWindowID(window)
        val game = read(steamGame, NativeLong(id))?.takeIf { it > 0 }
        var hidden = false
        recovery = Timer(200) {
            if (!window.isShowing) return@Timer
            // Steam's keyboard and overlay can own input while our game
            // remains the base image. Only another known game counts as away.
            if (!hidden && game != null) {
                val base = read(image)
                if (base != null && base > 0 && base != game) {
                    hidden = true
                    onHidden()
                }
            }
            if (read(focusedWindow) != id) return@Timer
            val focused = NativeLongByReference()
            x.XGetInputFocus(display, focused, IntByReference())
            if (focused.value.toLong() == id) window.mostRecentFocusOwner?.requestFocus()
        }.apply { start() }
    }

    fun overlayHasInput(): Boolean {
        val base = read(image) ?: return false
        val focused = read(input) ?: return false
        return focused != base
    }

    private fun read(atom: NativeLong, window: NativeLong = root): Long? {
        if (atom.toLong() == 0L) return null
        val format = IntByReference()
        val count = NativeLongByReference()
        val data = PointerByReference()
        val result = x.XGetWindowProperty(
            display, window, atom, NativeLong(0), NativeLong(1), 0, NativeLong(6), // XA_CARDINAL
            NativeLongByReference(), format, count, NativeLongByReference(), data,
        )
        val bytes = data.value ?: return null
        return try {
            if (result == 0 && format.value == 32 && count.value.toLong() == 1L) bytes.getNativeLong(0).toLong() else null
        } finally {
            x.XFree(bytes)
        }
    }

    override fun close() {
        recovery?.stop()
        x.XCloseDisplay(display)
    }

    companion object {
        fun connect(): GamescopeFocus? {
            if (System.getenv("GAMESCOPE_WAYLAND_DISPLAY").isNullOrEmpty()) return null
            return runCatching {
                val x = Native.load("X11", XProperties::class.java)
                x.XOpenDisplay(null)?.let { GamescopeFocus(x, it) }
            }.getOrNull()
        }
    }
}
