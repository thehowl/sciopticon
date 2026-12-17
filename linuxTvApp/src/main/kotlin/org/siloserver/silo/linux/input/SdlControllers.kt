package org.siloserver.silo.linux.input

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Path

private interface Sdl : Library {
    fun SDL_InitSubSystem(flags: Int): Byte
    fun SDL_QuitSubSystem(flags: Int)
    fun SDL_HasGamepad(): Byte
    fun SDL_OpenGamepad(instance: Int): Pointer?
    fun SDL_CloseGamepad(controller: Pointer)
    fun SDL_WaitEventTimeout(event: Pointer, timeoutMs: Int): Byte
    fun SDL_GetGamepadSteamHandle(controller: Pointer): Long
    fun SDL_GetRealGamepadTypeForID(instance: Int): Int
    fun SDL_GetGamepadStringForType(type: Int): String?
}

private const val GAMEPAD = 0x2000
private const val AXIS = 0x650
private const val DOWN = 0x651
private const val UP = 0x652
private const val ADDED = 0x653
private const val REMOVED = 0x654
private const val REMAPPED = 0x655
private const val STEAM_HANDLE_UPDATED = 0x65b

private val buttons = mapOf(
    0 to TvAction.Select, 1 to TvAction.Back, 2 to TvAction.PlayPause, 3 to TvAction.Options,
    4 to TvAction.Back, 6 to TvAction.Menu, 9 to TvAction.SeekBack, 10 to TvAction.SeekForward,
    11 to TvAction.Up, 12 to TvAction.Down, 13 to TvAction.Left, 14 to TvAction.Right,
)

private interface ControllerImage : Library {
    fun ControllerImage_Init(): Byte
    fun ControllerImage_Quit()
    fun ControllerImage_AddData(data: ByteArray, length: Long): Byte
    fun ControllerImage_CreateGamepadDeviceByInstance(instance: Int): Pointer?
    fun ControllerImage_CreateGamepadDeviceByIdString(type: String): Pointer?
    fun ControllerImage_GetDeviceType(device: Pointer): String
    fun ControllerImage_GetSVGForButton(device: Pointer, button: Int): String?
    fun ControllerImage_GetSVGForAxis(device: Pointer, axis: Int): String?
    fun ControllerImage_DestroyDevice(device: Pointer)
}

internal class ControllerArt(val type: String, val icons: Map<String, String>)

// Resolve through ControllerImage while SDL still owns the gamepad. Copy the
// SVG strings so the UI can safely use them after a hot-unplug or remap.
private fun ControllerImage.artwork(instance: Int?, steamType: String? = null): ControllerArt? {
    val device = steamType?.let(::ControllerImage_CreateGamepadDeviceByIdString)
        ?: instance?.let(::ControllerImage_CreateGamepadDeviceByInstance)
        ?: ControllerImage_CreateGamepadDeviceByIdString("xbox360") ?: return null
    try {
        return ControllerArt(ControllerImage_GetDeviceType(device), buildMap {
            buttons.forEach { (button, action) ->
                // Back is also bound to the secondary menu button. Show the face button.
                if (button != 4) ControllerImage_GetSVGForButton(device, button)?.let { put(action.name, it) }
            }
            ControllerImage_GetSVGForAxis(device, 0)?.let { put("Move", it) }
            ControllerImage_GetSVGForButton(device, 5)?.let { put("Guide", it) }
        })
    } finally {
        ControllerImage_DestroyDevice(device)
    }
}

private data class Pad(val handle: Pointer, var art: ControllerArt?)

/** Only this thread touches SDL, including the initial ADDED events. */
internal fun readControllers(
    running: () -> Boolean,
    input: (String, TvAction?) -> Unit,
    disconnected: (String) -> Unit,
    display: (ControllerArt?) -> Unit,
    rawDevice: Boolean,
): Boolean {
    val sdl = try {
        Native.load("scio-sdl3", Sdl::class.java)
    } catch (e: UnsatisfiedLinkError) {
        System.err.println("[input] SDL unavailable, using joydev: ${e.message}")
        return false
    }
    if (sdl.SDL_InitSubSystem(GAMEPAD).toInt() == 0) return false
    val images = try {
        Native.load("scio-controllerimage", ControllerImage::class.java)
    } catch (e: UnsatisfiedLinkError) {
        System.err.println("[input] ControllerImage unavailable: ${e.message}")
        null
    }
    val pads = mutableMapOf<Int, Pad>()
    var active: Int? = null
    fun artwork(id: Int, pad: Pointer): ControllerArt? {
        // Steam's virtual Xbox mapping may mask the physical type. Prefer
        // SDL's Steam Input metadata when supplied for this particular slot.
        val steamType = if (sdl.SDL_GetGamepadSteamHandle(pad) != 0L) {
            sdl.SDL_GetGamepadStringForType(sdl.SDL_GetRealGamepadTypeForID(id))
        } else null
        return images?.artwork(id, steamType)
    }
    fun activate(id: Int?) {
        active = id
        display(pads[id]?.art)
    }
    try {
        if (images != null && images.ControllerImage_Init().toInt() != 0) {
            for (theme in listOf("standard", "kenney")) {
                val path = "/controllers/controllerimage-$theme.bin"
                val data = ControllerImage::class.java.getResourceAsStream(path)!!.use { it.readBytes() }
                check(images.ControllerImage_AddData(data, data.size.toLong()).toInt() != 0)
            }
        }
        if (rawDevice || sdl.SDL_HasGamepad().toInt() == 0 && (0..8).any { Files.isReadable(Path.of("/dev/input/js$it")) }) {
            display(images?.artwork(null))
            return false
        }
        // SDL3's 128-byte SDL_Event: type, reserved, Uint64 timestamp,
        // joystick instance, axis/button and signed axis value.
        Memory(128).use { event ->
            while (running()) {
                if (sdl.SDL_WaitEventTimeout(event, 100).toInt() == 0) continue
                val id = event.getInt(16)
                when (val type = event.getInt(0)) {
                    ADDED -> {
                        val pad = sdl.SDL_OpenGamepad(id) ?: continue
                        pads.put(id, Pad(pad, artwork(id, pad)))?.let { sdl.SDL_CloseGamepad(it.handle) }
                        if (active == null) activate(id)
                        System.err.println("[input] opening gamepad SDL:$id")
                    }
                    REMAPPED, STEAM_HANDLE_UPDATED -> {
                        val pad = pads[id] ?: continue
                        pad.art = artwork(id, pad.handle)
                        if (active == id) activate(id)
                    }
                    REMOVED -> {
                        pads.remove(id)?.let { sdl.SDL_CloseGamepad(it.handle) }
                        disconnected("$id:")
                        if (active == id) activate(pads.keys.firstOrNull())
                        System.err.println("[input] disconnected gamepad SDL:$id")
                    }
                    DOWN, UP -> {
                        val button = event.getByte(20).toInt()
                        val action = buttons[button] ?: continue
                        if (type == DOWN) activate(id)
                        input("$id:button:$button", action.takeIf { type == DOWN })
                    }
                    AXIS -> {
                        val axis = event.getByte(20).toInt()
                        if (axis !in 0..3) continue
                        val action = direction(axis % 2 == 0, event.getShort(24).toInt())
                        if (action != null) activate(id)
                        input("$id:axis:$axis", action)
                    }
                }
            }
        }
        return true
    } finally {
        pads.values.forEach { sdl.SDL_CloseGamepad(it.handle) }
        images?.ControllerImage_Quit()
        sdl.SDL_QuitSubSystem(GAMEPAD)
    }
}