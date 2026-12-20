package org.siloserver.silo.linux.playback

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray
import uk.co.caprica.vlcj.player.base.State
import org.siloserver.silo.linux.platform.packageRoot
import org.siloserver.silo.model.playback.PlaybackEmbeddedSubtitleV3
import org.siloserver.silo.model.playback.PlaybackSourceDescriptorV3
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import java.awt.Window
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.roundToInt

private interface X11 : Library {
    fun XOpenDisplay(name: String?): Pointer?
    fun XDefaultScreen(display: Pointer): Int
    fun XInternAtom(display: Pointer, name: String, onlyIfExists: Int): NativeLong
    fun XGetSelectionOwner(display: Pointer, atom: NativeLong): NativeLong
    fun XQueryExtension(display: Pointer, name: String, opcode: IntByReference, event: IntByReference, error: IntByReference): Int
    fun XCloseDisplay(display: Pointer): Int
}

// On software X servers (including Xvfb) EGL can report successful swaps while
// leaving the embedded window black. Use XImage presentation on those displays;
// mpv can still copy decoded frames from an available hardware decoder.
private val directRendering by lazy {
    runCatching {
        val x = Native.load("X11", X11::class.java)
        val dpy = x.XOpenDisplay(null) ?: return@runCatching false
        try {
            x.XQueryExtension(dpy, "DRI3", IntByReference(), IntByReference(), IntByReference()) != 0
        } finally {
            x.XCloseDisplay(dpy)
        }
    }.getOrDefault(false)
}

// A Deck install can keep the player in the user's home on a read-only OS.
// Only launch explicit absolute paths, never search the working directory.
private val mpvExecutable by lazy {
    val configured = System.getenv("SCIOPTICON_MPV")?.takeIf { it.isNotBlank() }
    val paths = if (configured != null) listOf(Path.of(configured)) else listOfNotNull(
        packageRoot?.resolve("resources/player/mpv"),
        Path.of("/usr/bin/mpv"), Path.of("/usr/local/bin/mpv"),
        Path.of(System.getProperty("user.home"), ".local", "bin", "mpv"),
    )
    paths.firstOrNull { it.isAbsolute && Files.isRegularFile(it) && Files.isExecutable(it) }
}

// The separate transparent HUD needs a compositing manager, even on Xvfb.
fun nativePlaybackAvailable(): Boolean = runCatching {
    if (System.getenv("SCIOPTICON_VIDEO_BACKEND") == "vlc" || mpvExecutable == null) return false
    if (!System.getenv("GAMESCOPE_WAYLAND_DISPLAY").isNullOrEmpty()) return true
    val x = Native.load("X11", X11::class.java)
    val dpy = x.XOpenDisplay(null) ?: return false
    try {
        val atom = x.XInternAtom(dpy, "_NET_WM_CM_S${x.XDefaultScreen(dpy)}", 1)
        atom.toLong() != 0L && x.XGetSelectionOwner(dpy, atom).toLong() != 0L
    } finally {
        x.XCloseDisplay(dpy)
    }
}.getOrDefault(false)

// The bundled GPU renderer maps tagged PQ and HLG video to its SDR target.
// XImage output and arbitrary external executables have no such guarantee.
internal val mpvCanToneMap get() = directRendering && mpvExecutable == packageRoot?.resolve("resources/player/mpv")

/**
 * mpv embeds a video surface in the main window. Keep mpv in a child process:
 * libmpv and AWT both replace the process-wide X11 error handler. The IPC
 * socket is private and the only media URL mpv receives is the local relay.
 */
class MpvVideoEngine(window: Window, private var style: SubtitleAppearance) : VideoEngine {
    private var controlsVisible = true
    private var subtitleSource: PlaybackSourceDescriptorV3? = null
    override val name = "mpv"
    private val windowId = Native.getWindowID(window)
    // Both bundled mpv and Java 21 reject 107-byte socket paths, even
    // though the kernel can fit that many bytes plus a terminator.
    private val dir = Files.createTempDirectory("silo-video-").let { tmp ->
        if (tmp.resolve("ipc").toString().toByteArray().size < 107) tmp else {
            Files.delete(tmp)
            Files.createTempDirectory(Path.of("/tmp"), "silo-video-")
        }
    }
    private val endpoint = dir.resolve("ipc")
    private val properties = ConcurrentHashMap<String, JsonElement>()
    private var process: Process? = null
    @Volatile private var channel: SocketChannel? = null
    @Volatile private var terminal: State? = null
    @Volatile private var playing = false
    @Volatile private var closed = false

    private var audioOnly = false
    private var sizing = VideoSizing.Fit
    private var inPreview = false

    // The command-line "set" verb rejects numeric IPC arguments. Use typed properties.
    fun setSizing(sizing: VideoSizing) {
        this.sizing = sizing
        // Stretch ignores mpv's video margins. Fit the full picture in the
        // preview and restore the viewer's latest choice on dismissal.
        command("set", "keepaspect", if (!inPreview && sizing == VideoSizing.Stretch) "no" else "yes")
        command("set_property", "panscan", if (!inPreview && sizing == VideoSizing.Zoom) 1.0 else 0.0)
    }

    @Synchronized
    fun setVideoMargins(left: Float, top: Float, right: Float, bottom: Float) {
        val wasInPreview = inPreview
        inPreview = left > 0f || top > 0f || right > 0f || bottom > 0f
        setSizing(sizing)
        command("set_property", "video-margin-ratio-left", left)
        command("set_property", "video-margin-ratio-right", right)
        command("set_property", "video-margin-ratio-top", top)
        command("set_property", "video-margin-ratio-bottom", bottom)
        if (inPreview != wasInPreview) applySubtitleStyle(style)
    }

    override fun setRate(rate: Float) { command("set_property", "speed", rate) }
    override fun setVolume(volume: Double) { command("set_property", "volume", volume * 100) }
    override fun setLooping(loop: Boolean) { command("set", "loop-file", if (loop) "inf" else "no") }
    override fun setAudioDelay(ms: Int) { command("set_property", "audio-delay", ms / 1000.0) }
    override fun audioDelayMs() = value("audio-delay")?.toDoubleOrNull()?.let { (it * 1000).roundToInt() }

    override fun play(url: String, startSeconds: Double, audioOnly: Boolean, startPaused: Boolean, hls: Boolean): Boolean {
        this.audioOnly = audioOnly
        val mute = System.getenv("SCIOPTICON_MUTE_AUDIO") == "1"
        val hw = when {
            System.getenv("SCIOPTICON_SOFTWARE_DECODE") == "1" -> "no"
            directRendering -> "auto-safe"
            else -> "auto-copy-safe"
        }
        val executable = mpvExecutable ?: return false
        val trace = System.getenv("SCIOPTICON_RIG_TRACE") == "1"
        if (trace) {
            System.err.println("[rig] mpv-source:" + if (executable == packageRoot?.resolve("resources/player/mpv")) "bundle" else "external")
        }
        val builder = ProcessBuilder(
            executable.toString(), "--no-config", "--no-terminal", "--no-osc", "--no-ytdl", "--load-scripts=no",
            "--no-input-default-bindings", "--input-vo-keyboard=no", "--sub-auto=no", "--audio-file-auto=no",
            "--osd-level=0", "--idle=once", "--input-ipc-server=$endpoint", "--wid=$windowId",
            "--x11-bypass-compositor=never",
            "--hwdec=$hw",
        )
        // Silo exposes a growing playlist while it packages a video. FFmpeg
        // otherwise treats the third-last segment as the origin of --start.
        if (hls) builder.command().add("--demuxer-lavf-o=live_start_index=0")
        // A sign can span several keyframes. Only read further back when
        // Matroska's cue index identifies an overlapping subtitle.
        if (!hls && !audioOnly) builder.command().add("--demuxer-mkv-subtitle-preroll-secs-index=30")
        // A part boundary can leave a sub-millisecond offset. mpv rejects exponent notation here.
        if (startSeconds > 0) builder.command().add("--start=${startSeconds.toBigDecimal().toPlainString()}")
        if (audioOnly) {
            builder.command().add("--vid=no")
        } else if (directRendering) {
            builder.command().addAll(listOf("--vo=gpu", "--gpu-context=x11egl"))
        } else {
            builder.command().add("--vo=x11")
        }
        if (startPaused) builder.command().add("--pause")
        if (!audioOnly) style.mpvOptions().forEach { (key, value) -> builder.command().add("--$key=$value") }
        if (mute) builder.command().add("--ao=null")
        builder.environment().remove("WAYLAND_DISPLAY")
        builder.environment()["XDG_SESSION_TYPE"] = "x11"
        val child = try {
            builder.redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        } catch (_: IOException) { return false }
        process = child
        thread(name = "silo-mpv", isDaemon = true) {
            try {
                val deadline = System.nanoTime() + 5_000_000_000L
                while (!Files.exists(endpoint) && child.isAlive && !closed && System.nanoTime() < deadline) Thread.sleep(15)
                if (closed) return@thread
                SocketChannel.open(StandardProtocolFamily.UNIX).use { socket ->
                    socket.connect(UnixDomainSocketAddress.of(endpoint))
                    channel = socket
                    val keys = mutableListOf("hwdec-current", "video-out-params/w", "track-list", "aid", "sid",
                        "pause", "paused-for-cache", "time-pos", "duration", "seekable", "audio-delay", "sub-delay")
                    if (!audioOnly) keys.addAll(listOf("video-out-params/h", "osd-dimensions", "container-fps", "video-format",
                        "audio-codec-name", "frame-drop-count", "decoder-frame-drop-count", "demuxer-cache-duration"))
                    if (trace) keys.addAll(listOf("speed", "volume"))
                    keys.forEachIndexed { index, key -> command("observe_property", index, key) }
                    command("loadfile", url)
                    Channels.newInputStream(socket).bufferedReader().useLines { events ->
                        events.forEach { line ->
                            val msg = Json.parseToJsonElement(line).jsonObject
                            when (msg["event"]?.jsonPrimitive?.content) {
                                "property-change" -> {
                                    val key = msg.getValue("name").jsonPrimitive.content
                                    val data = msg["data"]
                                    if (data == null) properties.remove(key) else properties[key] = data
                                    if (key == "osd-dimensions") updateSubtitleMargin()
                                    if (trace && (key == "speed" || key == "volume")) {
                                        System.err.println("[rig] mpv-$key:${value(key)?.toDoubleOrNull()}")
                                    }
                                }
                                "playback-restart" -> playing = true
                                "end-file" -> terminal = if (msg["reason"]?.jsonPrimitive?.content == "eof") State.ENDED else State.ERROR
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                // Both the child and the UI can close the socket.
            } finally {
                if (!closed && terminal == null) terminal = State.ERROR
            }
        }
        return true
    }

    @Synchronized
    private fun command(vararg args: Any): Boolean {
        val socket = channel ?: return false
        val message = buildJsonObject {
            putJsonArray("command") {
                args.forEach { add(if (it is Number) JsonPrimitive(it) else JsonPrimitive(it.toString())) }
            }
        }
        val bytes = ByteBuffer.wrap((message.toString() + "\n").toByteArray())
        return try {
            while (bytes.hasRemaining()) socket.write(bytes)
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun value(key: String) = properties[key]?.jsonPrimitive?.content
    override val ready get() = playing && if (audioOnly) audioTrack() >= 0 else value("video-out-params/w")?.toIntOrNull() != null
    override fun decoder() = value("hwdec-current") ?: "software"
    override fun stats() = VideoStats(
        value("video-out-params/w")?.toIntOrNull(), value("video-out-params/h")?.toIntOrNull(),
        value("container-fps")?.toDoubleOrNull(), value("video-format"), value("audio-codec-name"),
        listOfNotNull(value("frame-drop-count")?.toIntOrNull(), value("decoder-frame-drop-count")?.toIntOrNull())
            .takeIf { it.isNotEmpty() }?.sum(),
    )
    override val buffering get() = value("paused-for-cache") == "true"
    fun bufferedAheadSeconds() = value("demuxer-cache-duration")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
    override fun state() = terminal ?: when {
        !ready -> State.OPENING
        value("pause") == "true" -> State.PAUSED
        else -> State.PLAYING
    }
    override fun pause() { command("set", "pause", "yes") }
    override fun resume() { command("set", "pause", "no") }
    override fun seekTo(ms: Long) { command("seek", ms / 1000.0, "absolute+exact") }
    override fun timeMs() = value("time-pos")?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: -1L
    override fun lengthMs() = value("duration")?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
    override fun seekable() = value("seekable") == "true"

    private fun tracks(type: String) = properties["track-list"]?.jsonArray.orEmpty().mapNotNull { item ->
        val track = item.jsonObject
        fun field(key: String) = track[key]?.jsonPrimitive?.content
        if (field("type") != type) return@mapNotNull null
        val id = field("id")?.toIntOrNull() ?: return@mapNotNull null
        val label = listOfNotNull(field("title"), field("lang"), field("codec")).joinToString(" · ")
        VideoTrackChoice(id, label.ifBlank { "Track $id" })
    }

    override fun audioTracks() = tracks("audio")
    override fun subtitleTracks() = tracks("sub")
    override fun audioTrack() = value("aid")?.toIntOrNull() ?: -1
    override fun subtitleTrack() = value("sid")?.toIntOrNull() ?: -1
    override fun selectAudio(id: Int) { command("set", "aid", if (id < 0) "no" else id.toString()) }
    override fun selectSubtitle(id: Int) { command("set", "sid", if (id < 0) "no" else id.toString()) }

    // Silo identifies the container track, while mpv selects by its own sid.
    // An extracted sidecar can also appear in track-list with the same index.
    internal suspend fun selectEmbedded(track: PlaybackEmbeddedSubtitleV3?, delayMs: Long): Boolean {
        val id = if (track == null) -1 else {
            val matching = properties["track-list"]?.jsonArray?.singleOrNull { item ->
                val row = item.jsonObject
                row["type"]?.jsonPrimitive?.content == "sub" &&
                    row["external"]?.jsonPrimitive?.content != "true" &&
                    row["src-id"]?.jsonPrimitive?.content == track.containerTrackId &&
                    row["ff-index"]?.jsonPrimitive?.content?.toIntOrNull() == track.streamIndex
            } ?: return false
            matching.jsonObject["id"]?.jsonPrimitive?.content?.toIntOrNull() ?: return false
        }
        if (!command("set", "sid", if (id < 0) "no" else id.toString())) return false
        setSubtitleDelay(delayMs)
        return withTimeoutOrNull(3_000) {
            val expected = if (id < 0) "false" else id.toString()
            while (value("sid") != expected) delay(50)
            true
        } == true
    }

    override fun addSubtitle(url: String, delayMs: Long): Boolean {
        setSubtitleDelay(delayMs)
        return command("sub-add", url, "select")
    }

    // A previous sub-add can finish after the caller stopped waiting. A
    // different sid alone doesn't identify the revision that just loaded.
    internal fun selectedSubtitleIs(url: String): Boolean {
        val selected = value("sid") ?: return false
        return properties["track-list"]?.jsonArray?.any { item ->
            val row = item.jsonObject
            row["type"]?.jsonPrimitive?.content == "sub" &&
                row["id"]?.jsonPrimitive?.content == selected &&
                row["external-filename"]?.jsonPrimitive?.content == url
        } == true
    }

    internal fun removeSubtitle(id: Int) {
        command("sub-remove", id)
    }

    var subtitlePosition: SubtitlePositionPreset
        get() = style.position
        set(value) { applySubtitleStyle(style.copy(position = value)) }

    @Synchronized
    fun positionSubtitles(visible: Boolean, source: PlaybackSourceDescriptorV3) {
        controlsVisible = visible
        subtitleSource = source
        updateSubtitleMargin()
    }

    // Either the UI or mpv can change the layout, even on a paused frame.
    @Synchronized
    private fun updateSubtitleMargin() {
        val source = subtitleSource ?: return
        val osd = properties["osd-dimensions"] as? JsonObject ?: return
        fun pixels(key: String) = osd[key]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        val height = pixels("h")
        if (height <= 0) return
        val margin = if (inPreview) 12 else style.position.mpvMargin(source, controlsVisible, height, pixels("mt"), pixels("mb"))
        command("set", "sub-margin-y", margin.toString())
    }

    // Keep the track selected so even a paused ASS cue returns without a seek.
    fun setSubtitlesVisible(visible: Boolean) {
        command("set", "sub-visibility", if (visible) "yes" else "no")
    }

    @Synchronized
    fun applySubtitleStyle(appearance: SubtitleAppearance) {
        style = appearance
        appearance.mpvOptions(preview = inPreview).forEach { (key, value) -> command("set", key, value) }
        updateSubtitleMargin()
    }

    override fun setSubtitleDelay(ms: Long) { command("set_property", "sub-delay", ms / 1000.0) }
    override fun subtitleDelayMs() = value("sub-delay")?.toDoubleOrNull()?.let { (it * 1000).roundToInt().toLong() }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { channel?.close() }
        process?.let {
            it.destroy()
            if (!it.waitFor(500, TimeUnit.MILLISECONDS)) it.destroyForcibly().waitFor(500, TimeUnit.MILLISECONDS)
        }
        runCatching {
            Files.deleteIfExists(endpoint)
            Files.deleteIfExists(dir)
        }
    }
}
