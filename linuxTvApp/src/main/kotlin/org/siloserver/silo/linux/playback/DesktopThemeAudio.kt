package org.siloserver.silo.linux.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.network.apiv2.ThemeAudioFormatV2
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.playback.theme.ThemeAudio
import org.siloserver.silo.playback.theme.ThemeGrant
import org.siloserver.silo.playback.theme.ThemeMusicCoordinator
import org.siloserver.silo.playback.theme.ThemeMusicPlayer
import uk.co.caprica.vlcj.player.base.State
import java.awt.Window

private val formats = listOf(
    ThemeAudioFormatV2("mp3", "mp3"), ThemeAudioFormatV2("mp4", "aac"),
    ThemeAudioFormatV2("m4a", "aac"), ThemeAudioFormatV2("aac", "aac"),
    ThemeAudioFormatV2("flac", "flac"), ThemeAudioFormatV2("wav", "pcm"),
    ThemeAudioFormatV2("ogg", "vorbis"), ThemeAudioFormatV2("ogg", "opus"),
    ThemeAudioFormatV2("opus", "opus"),
)

@Composable
internal fun rememberThemeMusic(app: SiloAppState, window: Window?): ThemeMusicCoordinator {
    val music = remember(app.activeProfile, window) {
        val player = ThemeMusicPlayer(app.scope, grant = { owner, theme ->
            val viewer = app.tokenManager.snapshotCurrentScope()?.takeIf { it.profileId != null }
            viewer?.let { app.themeApi.grant(owner, theme, formats, it).getOrNull() }
                ?.let { ThemeGrant(it.url, it.isConverted) }
        }, createAudio = { url, loop, listener -> DesktopThemeAudio(app, window, url, loop, listener) })
        ThemeMusicCoordinator(app.scope, player, capability = { app.themeApi.capability().getOrNull()?.isAvailable })
    }
    DisposableEffect(music) { onDispose { music.reset() } }
    val enabled = app.viewing.themeMusic
    val loop = app.viewing.loopThemes
    val playing = app.route is AppRoute.Player || app.route is AppRoute.Party
    LaunchedEffect(music, enabled, loop, playing) {
        music.setPreferences(enabled, loop)
        if (playing) music.interrupt()
    }
    return music
}

private class DesktopThemeAudio(
    private val app: SiloAppState,
    private val window: Window?,
    private val url: String,
    private var loop: Boolean,
    private val listener: ThemeAudio.Listener,
) : ThemeAudio {
    private var relay: StreamProxy? = null
    private var engine: VideoEngine? = null
    private var monitor: Job? = null
    private var paused = true
    override var volume = 0f
        set(value) {
            field = value
            engine?.setVolume(value.toDouble())
        }

    override fun setLooping(loop: Boolean) {
        this.loop = loop
        engine?.setLooping(loop)
    }

    override fun play() {
        paused = false
        if (monitor != null) {
            engine?.resume()
            return
        }
        monitor = app.scope.launch {
            // No session headers or grant URLs in decoder requests, argv or logs.
            val video = runCatching {
                val proxy = StreamProxy(url, emptyMap()).also { relay = it }
                val style = SubtitleAppearance()
                val output = window?.let { MpvVideoEngine(it, style) } ?: DesktopVideoEngine(false, style)
                engine = output
                check(output.play(proxy.streamUrl, 0.0, audioOnly = true, startPaused = true))
                output
            }.getOrNull() ?: return@launch listener.onError()
            var started = false
            var announced = false
            var position = 0L
            val trace = System.getenv("SCIOPTICON_RIG_TRACE") == "1"
            val deadline = System.nanoTime() + 15_000_000_000L
            while (isActive) {
                val state = video.state()
                when {
                    state == State.ERROR -> return@launch listener.onError()
                    state == State.ENDED -> {
                        app.trace("theme-ended")
                        return@launch listener.onEnded()
                    }
                    // VLC reapplies start-paused when it repeats the original stream.
                    state == State.PAUSED && !paused -> {
                        video.setLooping(loop)
                        video.setVolume(volume.toDouble())
                        video.resume()
                    }
                    !started && System.nanoTime() >= deadline -> return@launch listener.onError()
                    paused -> announced = false
                    state == State.PLAYING && !announced -> {
                        started = true
                        app.trace("theme-playing:${video.name}:loop=$loop")
                        listener.onPlaying()
                        announced = true
                    }
                }
                if (loop && trace && state == State.PLAYING) {
                    val now = video.timeMs()
                    if (now >= 0 && position - now > 500) app.trace("theme-looped:${video.name}")
                    position = now
                }
                delay(80)
            }
        }
    }

    override fun pause() {
        paused = true
        engine?.pause()
        app.trace("theme-paused")
    }

    override fun release() {
        monitor?.cancel()
        relay?.close()
        engine?.close()
        app.trace("theme-released")
    }
}
