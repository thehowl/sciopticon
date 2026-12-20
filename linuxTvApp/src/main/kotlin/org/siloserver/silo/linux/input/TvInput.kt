package org.siloserver.silo.linux.input

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import java.awt.Window
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

private fun nowMs() = System.nanoTime() / 1_000_000L

enum class TvAction {
    Up, Down, Left, Right, Select, Back, PlayPause, SeekBack, SeekForward, Options, Menu
}

/**
 * A tiny priority stack of input handlers. Screens register while composed;
 * overlays (text entry, dialogs) register at a higher priority so they
 * consume D-pad/Select/Back before the screen underneath sees them.
 */
class TvInputRegistry {
    internal var controller by mutableStateOf<ControllerArt?>(null)
        private set

    internal fun useController(art: ControllerArt?) {
        if (controller === art) return
        controller = art
        if (System.getenv("SCIOPTICON_RIG_TRACE") == "1") {
            System.err.println("[rig] prompts:${art?.type ?: "keyboard"}")
        }
    }

    private data class Entry(
        val id: Int,
        val priority: Int,
        val textEntry: Boolean,
        val release: (TvAction, Boolean) -> Unit,
        val handler: (TvAction, Long) -> Unit,
    )

    private val lock = Any()
    private var nextId = 0
    private val entries = mutableListOf<Entry>()

    fun push(
        priority: Int,
        textEntry: Boolean,
        release: (TvAction, Boolean) -> Unit,
        handler: (TvAction, Long) -> Unit,
    ): Int = synchronized(lock) {
        val id = ++nextId
        entries += Entry(id, priority, textEntry, release, handler)
        id
    }

    fun remove(id: Int) {
        synchronized(lock) { entries.removeAll { it.id == id } }
        held.values.removeIf { it.id == id }
    }

    private fun active() = synchronized(lock) {
        entries.maxWithOrNull(compareBy<Entry> { it.priority }.thenBy { it.id })
    }

    val editingText: Boolean get() = active()?.textEntry == true

    // Native key auto-repeat sends more downs until the matching key-up.
    private val keysDown = mutableMapOf<TvAction, Long>()

    private val held = mutableMapOf<TvAction, Entry>()

    fun releaseKeys() {
        keysDown.clear()
        held.keys.toList().forEach { release(it, true) }
    }

    fun release(action: TvAction, cancelled: Boolean) {
        val owner = held.remove(action) ?: return
        owner.release(action, cancelled || active() !== owner)
    }

    fun dispatchKey(action: TvAction, down: Boolean) {
        if (!down) {
            if (keysDown.remove(action) != null) release(action, false)
            return
        }
        useController(null)
        val now = nowMs()
        val start = keysDown.getOrPut(action) { now }
        dispatch(action, now - start)
    }

    fun dispatch(action: TvAction, heldMs: Long) {
        val owner = active() ?: return
        if (heldMs == 0L) held[action] = owner
        else if (held[action] !== owner) return
        owner.handler(action, heldMs)
    }
}

val LocalTvInputRegistry = compositionLocalOf<TvInputRegistry> { error("TvInputRegistry missing") }

@Composable
fun RegisterTvInput(priority: Int = 0, textEntry: Boolean = false, handler: (TvAction) -> Unit) {
    RegisterTimedTvInput(priority, textEntry) { action, heldMs ->
        // Bumpers switch tabs and pages once per press outside the player.
        if (heldMs == 0L || (action != TvAction.SeekBack && action != TvAction.SeekForward)) handler(action)
    }
}

@Composable
fun RegisterTimedTvInput(
    priority: Int = 0,
    textEntry: Boolean = false,
    onRelease: (TvAction, Boolean) -> Unit = { _, _ -> },
    handler: (TvAction, Long) -> Unit,
) {
    val registry = LocalTvInputRegistry.current
    val current by rememberUpdatedState(handler)
    val release by rememberUpdatedState(onRelease)
    DisposableEffect(registry, priority, textEntry) {
        val id = registry.push(priority, textEntry, { action, cancelled -> release(action, cancelled) }) { action, heldMs ->
            current(action, heldMs)
        }
        onDispose { registry.remove(id) }
    }
}

internal fun direction(horizontal: Boolean, value: Int, threshold: Int = 16384): TvAction? = when {
    value <= -threshold -> if (horizontal) TvAction.Left else TvAction.Up
    value >= threshold -> if (horizontal) TvAction.Right else TvAction.Down
    else -> null
}

internal class GamepadReader(
    private val registry: TvInputRegistry,
    private val deviceOverride: String? = System.getenv("SCIOPTICON_GAMEPAD")?.takeIf { it.isNotBlank() },
) {
    private val running = AtomicBoolean(false)
    private val gamescope = GamescopeFocus.connect()
    @Volatile private var enabled = true

    private var readerThread: Thread? = null
    private var repeatThread: Thread? = null
    // SDL reports the active pad on each press. Joydev supplies its
    // artwork only at startup; keep it when the keyboard takes over.
    private var padArt: ControllerArt? = null

    private val heldBySource = ConcurrentHashMap<String, TvAction>()
    private class Press {
        val start = nowMs()
        var nextRepeat = start + 420
    }

    private val presses = ConcurrentHashMap<TvAction, Press>()

    fun setForeground(active: Boolean, previous: Window?, onHidden: () -> Unit) {
        gamescope?.recoverFocus(if (active) null else previous, onHidden)
        enabled = active
        if (!active) presses.clear()
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        System.err.println("[input] gamepad reader starting")
        readerThread = thread(name = "silo-gamepad", isDaemon = true) { readLoop() }
        repeatThread = thread(name = "silo-gamepad-repeat", isDaemon = true) { repeatLoop() }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        gamescope?.close()
        readerThread?.interrupt()
        repeatThread?.interrupt()
    }

    private fun findDevice(): String? {
        deviceOverride?.let { return it.takeIf { Files.isReadable(Paths.get(it)) } }
        for (i in 0..8) {
            val candidate = "/dev/input/js$i"
            if (Files.isReadable(Paths.get(candidate))) return candidate
        }
        return null
    }

    private fun readLoop() {
        val handled = readControllers(
            running::get, ::updateSource,
            disconnected = { prefix ->
                heldBySource.keys.filter { it.startsWith(prefix) }.forEach { releaseSource(it, true) }
            },
            display = { art -> SwingUtilities.invokeLater {
                padArt = art
                if (enabled) registry.useController(art)
            } },
            rawDevice = deviceOverride != null,
        )
        if (handled) return
        // Explicit device selection and machines without SDL use joydev.
        while (running.get()) {
            val path = findDevice()
            if (path == null) {
                runCatching { Thread.sleep(500) }
                continue
            }
            System.err.println("[input] opening gamepad $path")
            try {
                FileInputStream(path).use { input ->
                    val buffer = ByteArray(8)
                    while (running.get()) {
                        var read = 0
                        while (read < 8) {
                            val n = input.read(buffer, read, 8 - read)
                            if (n < 0) return@use
                            read += n
                        }
                        val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                        bb.int // timestamp
                        val value = bb.short.toInt()
                        val type = bb.get().toInt() and 0xFF
                        val number = bb.get().toInt() and 0xFF
                        if ((type and 0x80) != 0) continue // initial state packet
                        handleEvent(type, number, value)
                    }
                }
            } catch (e: Exception) {
                if (running.get()) System.err.println("[input] gamepad read error: " + e.message)
            } finally {
                heldBySource.keys.toList().forEach { releaseSource(it, true) }
            }
            if (running.get()) runCatching { Thread.sleep(500) }
        }
    }

    private fun handleEvent(type: Int, number: Int, value: Int) {
        when (type and 0x7F) {
            0x01 -> handleButton(number, value)
            0x02 -> handleAxis(number, value)
        }
    }

    private fun handleButton(number: Int, value: Int) {
        val source = "button:$number"
        val pressed = value != 0
        if (!pressed) {
            releaseSource(source)
            return
        }
        val action = when (number) {
            0 -> TvAction.Select       // A
            1 -> TvAction.Back         // B
            2 -> TvAction.PlayPause    // X
            3 -> TvAction.Options      // Y
            4 -> TvAction.SeekBack     // LB
            5 -> TvAction.SeekForward  // RB
            8 -> TvAction.Back         // Back
            9 -> TvAction.Menu         // Start
            13 -> TvAction.Up          // D-pad up
            14 -> TvAction.Down
            15 -> TvAction.Left
            16 -> TvAction.Right
            else -> return
        }
        pressSource(source, action)
    }

    private fun handleAxis(number: Int, value: Int) {
        // Treat each physical axis as one source, even on a direct reversal
        // where joydev never reports a neutral sample in between.
        val threshold = when (number) {
            0, 1, 3, 4 -> 16384 // sticks
            6, 7 -> 1000  // D-pad hat
            else -> return
        }
        updateSource("axis:$number", direction(number == 0 || number == 3 || number == 6, value, threshold))
    }

    private fun updateSource(source: String, action: TvAction?) {
        if (heldBySource[source] == action) return
        releaseSource(source)
        if (action != null) pressSource(source, action)
    }

    private fun pressSource(source: String, action: TvAction) {
        // D-pad buttons and the hat axis are emitted together by joydev on the
        // same physical press. Treat a second source for an already-held action
        // as the same gesture rather than firing twice.
        if (heldBySource.containsKey(source)) return
        val actionAlreadyHeld = action in heldBySource.values
        heldBySource[source] = action
        if (actionAlreadyHeld || !enabled) return
        presses[action] = Press()
        emit(action)
    }

    private fun releaseSource(source: String, cancelled: Boolean = false) {
        val removed = heldBySource.remove(source) ?: return
        if (removed !in heldBySource.values && presses.remove(removed) != null) {
            SwingUtilities.invokeLater {
                // A release can still be queued when stop() closes the Gamescope X11 display.
                if (!running.get()) return@invokeLater
                registry.release(removed, cancelled || !enabled || gamescope?.overlayHasInput() == true)
            }
        }
    }

    private fun cancelForOverlay(): Boolean {
        if (!running.get() || gamescope?.overlayHasInput() != true) return false
        presses.keys.toList().forEach {
            if (presses.remove(it) != null) registry.release(it, true)
        }
        return true
    }

    private fun emit(action: TvAction, repeat: Press? = null) {
        SwingUtilities.invokeLater {
            if (!enabled || !running.get() || cancelForOverlay()) return@invokeLater
            // A queued repeat may outlive its press, even across a quick re-press.
            if (repeat != null && presses[action] !== repeat) return@invokeLater
            val heldMs = if (repeat == null) 0L else nowMs() - repeat.start
            if (repeat == null) registry.useController(padArt)
            registry.dispatch(action, heldMs)
        }
    }

    private fun repeatLoop() {
        val repeatable = setOf(
            TvAction.Up, TvAction.Down, TvAction.Left, TvAction.Right, TvAction.SeekBack, TvAction.SeekForward,
        )
        while (running.get()) {
            runCatching { Thread.sleep(80) }
            // Steam can take the pad without changing keyboard focus. A hold
            // such as 2× playback sends no more events until release.
            if (gamescope != null && presses.keys.any { it !in repeatable }) {
                SwingUtilities.invokeLater { cancelForOverlay() }
            }
            val now = nowMs()
            for ((action, press) in presses) {
                if (action !in repeatable || now < press.nextRepeat) continue
                press.nextRepeat = now + 160
                emit(action, press)
            }
        }
    }
}
