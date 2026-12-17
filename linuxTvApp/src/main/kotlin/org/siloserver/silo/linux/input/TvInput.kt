package org.siloserver.silo.linux.input

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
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

enum class TvAction {
    Up, Down, Left, Right, Select, Back, PlayPause, SeekBack, SeekForward, Menu
}

/**
 * A tiny priority stack of input handlers. Screens register while composed;
 * overlays (text entry, dialogs) register at a higher priority so they
 * consume D-pad/Select/Back before the screen underneath sees them.
 */
class TvInputRegistry {
    private data class Entry(
        val id: Int,
        val priority: Int,
        val textEntry: Boolean,
        val handler: (TvAction) -> Unit,
    )

    private val lock = Any()
    private var nextId = 0
    private val entries = mutableListOf<Entry>()

    fun push(priority: Int, textEntry: Boolean, handler: (TvAction) -> Unit): Int = synchronized(lock) {
        val id = ++nextId
        entries += Entry(id, priority, textEntry, handler)
        id
    }

    fun remove(id: Int) {
        synchronized(lock) { entries.removeAll { it.id == id } }
    }

    private fun active() = synchronized(lock) {
        entries.maxWithOrNull(compareBy<Entry> { it.priority }.thenBy { it.id })
    }

    val editingText: Boolean get() = active()?.textEntry == true

    fun dispatch(action: TvAction): Boolean {
        val entry = active() ?: return false
        entry.handler(action)
        return true
    }
}

val LocalTvInputRegistry = compositionLocalOf<TvInputRegistry> { error("TvInputRegistry missing") }

@Composable
fun RegisterTvInput(priority: Int = 0, textEntry: Boolean = false, handler: (TvAction) -> Unit) {
    val registry = LocalTvInputRegistry.current
    val current by rememberUpdatedState(handler)
    DisposableEffect(registry, priority, textEntry) {
        val id = registry.push(priority, textEntry) { action -> current(action) }
        onDispose { registry.remove(id) }
    }
}

internal fun direction(horizontal: Boolean, value: Int, threshold: Int = 16384): TvAction? = when {
    value <= -threshold -> if (horizontal) TvAction.Left else TvAction.Up
    value >= threshold -> if (horizontal) TvAction.Right else TvAction.Down
    else -> null
}

class GamepadReader(
    private val onAction: (TvAction) -> Unit,
    private val deviceOverride: String? = System.getenv("SILO_GAMEPAD")?.takeIf { it.isNotBlank() },
) {
    private val running = AtomicBoolean(false)
    private val gamescope = GamescopeFocus.connect()
    @Volatile private var enabled = true

    private var readerThread: Thread? = null
    private var repeatThread: Thread? = null

    private val heldBySource = ConcurrentHashMap<String, TvAction>()
    private val pressTimes = ConcurrentHashMap<TvAction, Long>()

    fun setForeground(active: Boolean, previous: Window?) {
        gamescope?.recoverFocus(if (active) null else previous)
        enabled = active
        if (!active) pressTimes.clear()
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
        if (deviceOverride == null) {
            val handled = readControllers(running::get, ::updateSource) { prefix ->
                heldBySource.keys.filter { it.startsWith(prefix) }.forEach(::releaseSource)
            }
            if (handled) return
        }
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
                heldBySource.clear()
                pressTimes.clear()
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
            3 -> TvAction.Menu         // Y (search / menu shortcut)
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
        pressTimes[action] = System.nanoTime() / 1_000_000L
        emit(action)
    }

    private fun releaseSource(source: String) {
        val removed = heldBySource.remove(source) ?: return
        if (removed !in heldBySource.values) pressTimes.remove(removed)
    }

    private fun emit(action: TvAction) {
        SwingUtilities.invokeLater {
            if (!enabled || !running.get()) return@invokeLater
            if (gamescope?.overlayHasInput() == true) {
                pressTimes.clear()
                return@invokeLater
            }
            onAction(action)
        }
    }

    private fun repeatLoop() {
        val repeatable = setOf(TvAction.Up, TvAction.Down, TvAction.Left, TvAction.Right)
        var lastTick = System.nanoTime() / 1_000_000L
        while (running.get()) {
            runCatching { Thread.sleep(40) }
            val now = System.nanoTime() / 1_000_000L
            if (now - lastTick < 80) continue
            lastTick = now
            val actions = heldBySource.values.filter { it in repeatable }.distinct()
            for (action in actions) {
                val pressedAt = pressTimes[action] ?: continue
                val elapsed = now - pressedAt
                if (elapsed >= 420) {
                    pressTimes[action] = now - 300 // repeat every ~120ms
                    emit(action)
                }
            }
        }
    }
}
