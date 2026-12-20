package org.siloserver.silo.linux.playback

import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import org.siloserver.silo.model.settings.SubtitleAppearance
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.VideoOrientation
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.lang.ref.Reference
import java.nio.ByteBuffer

enum class VideoSizing(val wire: String) { Fit("fit"), Zoom("fill"), Stretch("stretch") }

/** Used by Media info and Auto. Omit measurements the decoder doesn't expose. */
data class VideoStats(
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    val videoCodec: String?,
    val audioCodec: String?,
    val droppedFrames: Int?,
    val lostAudioBuffers: Int? = null,
)

interface VideoEngine : AutoCloseable {
    val name: String
    val ready: Boolean
    val buffering: Boolean
    fun decoder(): String
    fun stats(): VideoStats
    fun play(url: String, startSeconds: Double, audioOnly: Boolean = false, startPaused: Boolean = false, hls: Boolean = false): Boolean
    fun setRate(rate: Float)
    fun setVolume(volume: Double)
    fun setLooping(loop: Boolean)
    fun setAudioDelay(ms: Int)
    fun audioDelayMs(): Int?
    fun state(): State
    fun timeMs(): Long
    fun lengthMs(): Long
    fun seekable(): Boolean
    fun seekTo(ms: Long)
    fun pause()
    fun resume()
    fun audioTracks(): List<VideoTrackChoice>
    fun subtitleTracks(): List<VideoTrackChoice>
    fun audioTrack(): Int
    fun subtitleTrack(): Int
    fun selectAudio(id: Int)
    fun selectSubtitle(id: Int)
    fun addSubtitle(url: String, delayMs: Long): Boolean
    fun setSubtitleDelay(ms: Long)
    fun subtitleDelayMs(): Long?
}

data class VideoTrackChoice(val id: Int, val label: String)

// Keep the geometry with the pixels when a paused replan retains the old frame.
class VlcFrame {
    val bitmap = Bitmap()
    var aspectRatio: Float? = null
    var burnedIn = false
}

/**
 * Embedded libvlc player for the Linux TV app.
 *
 * Video is decoded through VLC's memory callback surface (`RV32` frames) rather
 * than an AWT video window. Compose draws the latest frame itself, which lets
 * TV playback chrome overlay the full-screen video and auto-hide without
 * fighting heavyweight Swing/AWT interop windows.
 */
class DesktopVideoEngine(private val hasRetainedFrame: Boolean, style: SubtitleAppearance) : VideoEngine {
    override val name = "vlc"
    private var audioOnly = false
    var refreshBurnedSubtitles = false
    private var posterAttempts = 0
    private var initialTimeMs = 0L
    private var seekTargetMs: Long? = null
    private var seekStartNs = 0L
    // At a paused mid-GOP start VLC may withhold the first decoded frame
    // until resume. The selected track is enough to enable the controls.
    override val ready get() = when {
        audioOnly -> audioTrack() >= 0
        frameGeneration.value > 0 -> true
        else -> (hasRetainedFrame || initialTimeMs > 0) &&
            player.status().state() == State.PAUSED && player.video().track() >= 0
    }
    override fun decoder() = "vlc"
    override fun stats(): VideoStats {
        val info = player.media().info()
        val id = player.video().track()
        val video = info.videoTracks().firstOrNull { it.id() == id }
        val aid = audioTrack()
        val audio = info.audioTracks().firstOrNull { it.id() == aid }
        val counters = info.statistics()
        return VideoStats(
            video?.width(), video?.height(),
            video?.takeIf { it.frameRateBase() > 0 }?.let { it.frameRate().toDouble() / it.frameRateBase() },
            video?.codecName(), audio?.codecName(), counters?.picturesLost(), counters?.audioBuffersLost(),
        )
    }

    val frameGeneration = MutableStateFlow(0L)

    private val frameLock = Any()
    private var frameBytes = ByteArray(0)
    private var frameWidth = 0
    private var frameHeight = 0
    private var installedFrame = 0L

    private val args: List<String> = buildList {
        add("--no-video-title-show")
        addAll(style.vlcOptions())
        add("--quiet")
        if (System.getenv("SCIOPTICON_MUTE_AUDIO") == "1") add("--aout=dummy")
        if (System.getenv("SCIOPTICON_SOFTWARE_DECODE") != "0") add("--avcodec-hw=none")
    }
    private val factory = MediaPlayerFactory(*args.toTypedArray())
    private val player: EmbeddedMediaPlayer = factory.mediaPlayers().newEmbeddedMediaPlayer()
    private var released = false

    // VLC owns this buffer until display returns. Copy RV32 directly into a
    // reusable byte array; only the UI thread touches Skia's mutable bitmap.
    private val renderCallback = object : RenderCallback {
        override fun lock(mediaPlayer: MediaPlayer) = Unit
        override fun unlock(mediaPlayer: MediaPlayer) = Unit

        override fun display(
            mediaPlayer: MediaPlayer,
            nativeBuffers: Array<out ByteBuffer>,
            bufferFormat: BufferFormat,
            displayWidth: Int,
            displayHeight: Int,
        ) {
            synchronized(frameLock) {
                val size = displayWidth * displayHeight * 4
                if (frameBytes.size != size) frameBytes = ByteArray(size)
                nativeBuffers[0].get(0, frameBytes)
                frameWidth = displayWidth
                frameHeight = displayHeight
                frameGeneration.value++
            }
        }
    }

    fun updateFrame(target: VlcFrame) {
        val bitmap = target.bitmap
        val refreshAspect = synchronized(frameLock) {
            val frame = frameGeneration.value
            if (released || frame == installedFrame) return
            val first = installedFrame == 0L
            val resized = bitmap.width != frameWidth || bitmap.height != frameHeight
            if (resized) bitmap.allocN32Pixels(frameWidth, frameHeight, true)
            bitmap.installPixels(frameBytes)
            bitmap.notifyPixelsChanged()
            installedFrame = frame
            first || resized || target.aspectRatio == null
        }
        // Never call back into libvlc while holding its render callback's lock.
        if (refreshAspect) target.aspectRatio = displayAspectRatio()
    }

    // VLC scales the complete picture into an aligned RV32 buffer. Its size can
    // differ from the visible track size even for square pixels (640x386 vs 640x360).
    private fun displayAspectRatio(): Float? {
        val id = player.video().track()
        val track = player.media().info().videoTracks().firstOrNull { it.id() == id } ?: return null
        if (track.width() <= 0 || track.height() <= 0) return null
        val sar = if (track.sampleAspectRatio() > 0 && track.sampleAspectRatioBase() > 0) {
            track.sampleAspectRatio().toFloat() / track.sampleAspectRatioBase()
        } else 1f
        val ratio = track.width() * sar / track.height()
        return when (track.orientation()) {
            VideoOrientation.LEFT_TOP, VideoOrientation.LEFT_BOTTOM,
            VideoOrientation.RIGHT_TOP, VideoOrientation.RIGHT_BOTTOM -> 1f / ratio
            else -> ratio
        }
    }

    private val formatCallback = object : BufferFormatCallback {
        override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat =
            RV32BufferFormat(sourceWidth, sourceHeight)

        override fun newFormatSize(bufferWidth: Int, bufferHeight: Int, displayWidth: Int, displayHeight: Int) = Unit
        override fun allocatedBuffers(buffers: Array<out ByteBuffer>?) = Unit
    }

    private val surface = factory.videoSurfaces().newVideoSurface(formatCallback, renderCallback, false)

    // vlcj can advance from ENDED to STOPPED between two HUD samples.
    @Volatile private var terminalState: State? = null

    @Volatile override var buffering = false
        private set

    init {
        player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) { buffering = newCache < 100f }
            override fun finished(mediaPlayer: MediaPlayer) { if (!looping) terminalState = State.ENDED }
            override fun error(mediaPlayer: MediaPlayer) { terminalState = State.ERROR }
        })
        player.videoSurface().set(surface)
    }

    override fun setRate(rate: Float) { player.controls().setRate(rate) }
    override fun setVolume(volume: Double) { player.audio().setVolume((volume * 100).toInt()) }
    @Volatile private var looping = false
    override fun setLooping(loop: Boolean) {
        looping = loop
        player.controls().setRepeat(loop)
    }
    override fun setAudioDelay(ms: Int) { player.audio().setDelay(ms * 1000L) }
    override fun audioDelayMs() = (player.audio().delay() / 1000L).toInt()

    override fun play(url: String, startSeconds: Double, audioOnly: Boolean, startPaused: Boolean, hls: Boolean): Boolean {
        this.audioOnly = audioOnly
        initialTimeMs = (startSeconds * 1000).toLong()
        posterAttempts = when {
            !startPaused || audioOnly -> 0
            // HLS preroll can consume several frame requests before delivering a picture.
            refreshBurnedSubtitles -> 5
            // Stepping past frame zero on a paused track change can drop the first WebVTT cue.
            initialTimeMs == 0L && !hasRetainedFrame -> 1
            else -> 0
        }
        val options = buildList {
            if (audioOnly) add(":no-video")
            if (startPaused) add(":start-paused")
            // VLC's frame threads can hold the new picture until resume. Slice
            // threads work within a single frame, even when playback is paused.
            if (refreshBurnedSubtitles) add(":avcodec-options={thread_type=slice}")
            add(":network-caching=1200")
            add(":file-caching=300")
            // VLC treats zero as "use the live edge" on a growing HLS playlist.
            if (hls || initialTimeMs > 0) {
                add(":start-time=" + String.format(java.util.Locale.US, "%.3f", startSeconds.coerceAtLeast(.001)))
            }
        }
        return runCatching {
            player.media().play(url, *options.toTypedArray())
        }.getOrElse { failure ->
            System.err.println("[vlc] play failed: " + failure.message)
            false
        }
    }

    override fun audioTracks(): List<VideoTrackChoice> =
        player.audio().trackDescriptions().filter { it.id() >= 0 }.map { VideoTrackChoice(it.id(), it.description()) }

    override fun subtitleTracks(): List<VideoTrackChoice> =
        player.subpictures().trackDescriptions().filter { it.id() >= 0 }.map { VideoTrackChoice(it.id(), it.description()) }

    override fun audioTrack(): Int = player.audio().track()
    override fun subtitleTrack(): Int = player.subpictures().track()
    override fun selectAudio(id: Int) { player.audio().setTrack(id) }
    override fun selectSubtitle(id: Int) { player.subpictures().setTrack(id) }

    override fun addSubtitle(url: String, delayMs: Long): Boolean {
        if (!player.subpictures().setSubTitleUri(url)) return false
        setSubtitleDelay(delayMs)
        return true
    }

    override fun setSubtitleDelay(ms: Long) { player.subpictures().setDelay(ms * 1000) }
    override fun subtitleDelayMs() = player.subpictures().delay() / 1000L

    override fun pause() {
        runCatching { player.controls().setPause(true) }
    }

    override fun resume() {
        posterAttempts = 0
        if (seekTargetMs != null) seekStartNs = System.nanoTime()
        runCatching { player.controls().play() }
    }

    override fun state(): State {
        val state = terminalState ?: player.status().state()
        if (posterAttempts > 0 && state == State.PAUSED && frameGeneration.value == 0L &&
            (!refreshBurnedSubtitles || player.video().track() >= 0)) {
            posterAttempts--
            player.controls().nextFrame()
        }
        return state
    }

    override fun timeMs(): Long {
        // The VLC clock can stay at zero until playback actually advances.
        val time = player.status().time()
        // While decoding from the previous keyframe VLC can report its
        // timestamp even after resume. Keep subsequent taps and progress
        // anchored at the seek target until the clock catches up. Bound the
        // wait in case the stream cannot seek to the requested point.
        seekTargetMs?.let { target ->
            if (player.status().state() == State.PAUSED) return target
            if (time !in target..target + 2_000 && System.nanoTime() - seekStartNs < 2_000_000_000L) return target
            seekTargetMs = null
        }
        if (time > 0) initialTimeMs = 0L
        return if (initialTimeMs > 0) initialTimeMs else time
    }

    override fun lengthMs(): Long = runCatching { player.status().length() }.getOrDefault(0L).coerceAtLeast(0L)
    override fun seekable() = player.status().isSeekable

    override fun seekTo(ms: Long) {
        posterAttempts = 0
        initialTimeMs = 0L
        runCatching {
            val target = ms.coerceAtLeast(0L)
            player.controls().setTime(target)
            seekTargetMs = target
            seekStartNs = System.nanoTime()
            if (!audioOnly && player.status().state() == State.PAUSED) player.controls().nextFrame()
        }
    }

    override fun close() {
        if (released) return
        released = true
        // vlcj detaches the surface before libvlc_media_player_release. Stop the
        // decoder first and keep its JNA callbacks alive until native shutdown.
        runCatching { player.controls().stop() }
        runCatching { player.release() }
        runCatching { factory.release() }
        Reference.reachabilityFence(surface)
    }
}
