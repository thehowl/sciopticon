package org.siloserver.silo.linux.input

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Path

/** SDL2 maps Steam Input and physical controllers to the same button names. */
private interface Sdl : Library {
    fun SDL_InitSubSystem(flags: Int): Int
    fun SDL_QuitSubSystem(flags: Int)
    fun SDL_NumJoysticks(): Int
    fun SDL_IsGameController(index: Int): Int
    fun SDL_GameControllerOpen(index: Int): Pointer?
    fun SDL_GameControllerGetJoystick(controller: Pointer): Pointer
    fun SDL_JoystickInstanceID(joystick: Pointer): Int
    fun SDL_GameControllerClose(controller: Pointer)
    fun SDL_WaitEventTimeout(event: Pointer, timeoutMs: Int): Int
}

private const val GAME_CONTROLLER = 0x2000
private const val AXIS = 0x650
private const val DOWN = 0x651
private const val UP = 0x652
private const val ADDED = 0x653
private const val REMOVED = 0x654

private val buttons = mapOf(
    0 to TvAction.Select, 1 to TvAction.Back, 2 to TvAction.PlayPause, 3 to TvAction.Options,
    4 to TvAction.Back, 6 to TvAction.Menu, 9 to TvAction.SeekBack, 10 to TvAction.SeekForward,
    11 to TvAction.Up, 12 to TvAction.Down, 13 to TvAction.Left, 14 to TvAction.Right,
)

/**
 * Own only the controller subsystem, on one thread. SDL queues ADDED for
 * controllers already present at initialization. Only ADDED uses a device
 * index; all other controller events use the stable joystick instance ID.
 */
internal fun readControllers(
    running: () -> Boolean,
    input: (String, TvAction?) -> Unit,
    disconnected: (String) -> Unit,
): Boolean {
    val sdl = try {
        Native.load("SDL2-2.0", Sdl::class.java)
    } catch (_: UnsatisfiedLinkError) {
        return false
    }
    if (sdl.SDL_InitSubSystem(GAME_CONTROLLER) != 0) return false
    val controllers = mutableMapOf<Int, Pointer>()
    try {
        val count = sdl.SDL_NumJoysticks()
        if ((0 until count).none { sdl.SDL_IsGameController(it) != 0 } &&
            (0..8).any { Files.isReadable(Path.of("/dev/input/js$it")) }
        ) return false
        // SDL2's public 56-byte SDL_Event union. type, timestamp and which
        // precede the axis/button at byte 12 and signed axis value at 16.
        Memory(56).use { event ->
            while (running()) {
                if (sdl.SDL_WaitEventTimeout(event, 100) == 0) continue
                val which = event.getInt(8)
                when (val type = event.getInt(0)) {
                    ADDED -> {
                        val pad = sdl.SDL_GameControllerOpen(which) ?: continue
                        val id = sdl.SDL_JoystickInstanceID(sdl.SDL_GameControllerGetJoystick(pad))
                        controllers.put(id, pad)?.let(sdl::SDL_GameControllerClose)
                        System.err.println("[input] opening gamepad SDL:$id")
                    }
                    REMOVED -> {
                        controllers.remove(which)?.let(sdl::SDL_GameControllerClose)
                        disconnected("$which:")
                        System.err.println("[input] disconnected gamepad SDL:$which")
                    }
                    DOWN, UP -> {
                        val button = event.getByte(12).toInt()
                        val action = buttons[button] ?: continue
                        input("$which:button:$button", action.takeIf { type == DOWN })
                    }
                    AXIS -> {
                        val axis = event.getByte(12).toInt()
                        if (axis !in 0..3) continue
                        input("$which:axis:$axis", direction(axis % 2 == 0, event.getShort(16).toInt()))
                    }
                }
            }
        }
        return true
    } finally {
        controllers.values.forEach(sdl::SDL_GameControllerClose)
        sdl.SDL_QuitSubSystem(GAME_CONTROLLER)
    }
}
