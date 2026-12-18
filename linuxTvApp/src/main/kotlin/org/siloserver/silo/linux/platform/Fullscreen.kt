package org.siloserver.silo.linux.platform

import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.platform.unix.X11
import kotlinx.coroutines.delay
import java.awt.GraphicsEnvironment
import java.awt.Window

// Use the window manager's fullscreen state, not AWT exclusive mode. AWT
// restores the launch resolution when the playback dialog opens or the
// application exits, even if the user has since changed displays.
internal fun requestFullscreen(window: Window) {
    val x = X11.INSTANCE
    val display = x.XOpenDisplay(null) ?: return
    try {
        val event = X11.XEvent().apply {
            setType(X11.XClientMessageEvent::class.java)
            xclient.type = X11.ClientMessage
            xclient.display = display
            xclient.window = X11.Window(Native.getWindowID(window))
            xclient.message_type = x.XInternAtom(display, "_NET_WM_STATE", false)
            xclient.format = 32
            xclient.data.setType("l")
            xclient.data.l[0] = NativeLong(1) // _NET_WM_STATE_ADD
            xclient.data.l[1] = x.XInternAtom(display, "_NET_WM_STATE_FULLSCREEN", false)
            xclient.data.l[3] = NativeLong(1) // Request from the application.
        }
        val mask = X11.SubstructureRedirectMask or X11.SubstructureNotifyMask
        x.XSendEvent(display, x.XDefaultRootWindow(display), 0, NativeLong(mask.toLong()), event)
    } finally {
        x.XCloseDisplay(display)
    }
}

// X11 can change modes without sending the frame a resize event. AWT
// still updates its cached screen bounds. Leave ordinary window moves
// and resizes to the compositor between display changes.
internal suspend fun followDisplay(window: Window) {
    val displays = GraphicsEnvironment.getLocalGraphicsEnvironment()
    var previous = window.bounds
    while (true) {
        val current = window.graphicsConfiguration.device
        val screen = if (current in displays.screenDevices) current else displays.defaultScreenDevice
        val bounds = screen.defaultConfiguration.bounds
        if (!bounds.isEmpty && bounds != previous) {
            previous = bounds
            if (window.bounds != bounds) window.bounds = bounds
        }
        delay(400)
    }
}
