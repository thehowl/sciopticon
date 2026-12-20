package org.siloserver.silo.linux.cast

import androidx.compose.runtime.MutableState
import org.siloserver.silo.cast.SiloCastControlCommand as Command
import org.siloserver.silo.cast.SiloCastPlaybackState
import org.siloserver.silo.cast.SiloCastQualityOption
import org.siloserver.silo.cast.SiloCastTrack
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.TrackOption
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.VideoSizing
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.settings.PlaybackSpeedRange
import org.siloserver.silo.model.settings.SubtitlePositionPreset

private fun TrackOption.wire(kind: String) = SiloCastTrack(kind, id.toLong(), title, detail)

// Android TV also accepts legacy fractions and percentages from older remotes.
private fun String.remotePosition(): SubtitlePositionPreset? {
    val raw = trim().lowercase()
    SubtitlePositionPreset.entries.firstOrNull { it.wire == raw }?.let { return it }
    if (raw == "lower_third" || raw == "lowerthird") return SubtitlePositionPreset.LowerThird
    val value = raw.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return null
    val fraction = value <= 1.0
    return when {
        value <= (if (fraction) .33 else 33.0) -> SubtitlePositionPreset.Top
        value <= (if (fraction) .75 else 80.0) -> SubtitlePositionPreset.LowerThird
        else -> SubtitlePositionPreset.Bottom
    }
}

/** Access to the active decoder is confined to the Compose UI thread. */
internal class RemotePlayer(
    private val remote: VideoRemote,
    private val video: VideoEngine,
    private val session: DesktopPlaybackSession,
    private val loading: Boolean,
    private val sizing: MutableState<VideoSizing>,
    private val onControl: () -> Unit,
    private val isPlaying: () -> Boolean,
    private val isBuffering: () -> Boolean,
    private val speed: () -> Double,
    private val busy: () -> Boolean,
    private val changing: () -> Boolean,
    private val positionMs: () -> Long,
    private val durationMs: () -> Long,
    private val delayMs: () -> Long,
    private val nextTitle: () -> String?,
    private val toggle: () -> Unit,
    private val seek: (Long) -> Unit,
    private val stop: () -> Unit,
    private val playNext: () -> Unit,
    private val delay: (Long) -> Unit,
    private val replan: (String, SelectedPlaybackTracksV3) -> Unit,
) {
    // Keep an approved phone on the new episode's clock while the decoder opens.
    // Track IDs and transport controls belong to the ready decoder only.
    private val choices = if (loading) null else VideoChoices(session, video)
    private val positionPlayer = if (choices?.burnedIn == false) video as? MpvVideoEngine else null

    fun state() =
        SiloCastPlaybackState(
            contentId = session.contentId, sessionId = session.sessionId, title = session.title, subtitle = session.subtitle,
            isPlaying = !loading && !changing() && isPlaying(), isLoading = loading || changing(),
            isBuffering = !loading && !changing() && isBuffering(),
            currentTime = positionMs() / 1000.0, duration = durationMs() / 1000.0,
            audioTracks = choices?.audio.orEmpty().map { it.wire("audio") },
            subtitleTracks = choices?.subtitles.orEmpty().map { it.wire("subtitle") },
            selectedAudioTrackId = choices?.audioId?.toLong(), selectedSubtitleTrackId = choices?.subtitleId?.toLong(),
            qualityOptions = choices?.qualities.orEmpty().map { SiloCastQualityOption(it.id, it.name, it.bitrateLabel) },
            activeQualityId = choices?.activeQuality ?: session.request.qualityPreference, isQualitySwitching = changing(),
            videoGravity = sizing.value.wire, supportsVideoGravity = true, hdrEnabled = false, supportsHDRToggle = false,
            supportsSubtitleDelay = choices?.canDelay == true, subtitleSyncMs = delayMs().toInt(),
            supportsSubtitlePosition = positionPlayer != null, subtitlePosition = positionPlayer?.subtitlePosition?.wire,
            playbackSpeed = speed(), volume = remote.volume, isMuted = remote.muted,
            hasNextEpisode = nextTitle() != null, nextEpisodeTitle = nextTitle(),
        )

    val ready get() = !loading && !busy() && !changing()

    fun control(command: Command): Boolean {
        if (choices == null || !ready) return false
        when (command.name) {
            Command.Play -> if (!isPlaying()) toggle()
            Command.Pause -> if (isPlaying()) toggle()
            Command.PlayPause -> toggle()
            Command.Stop -> stop()
            Command.Seek -> {
                val seconds = command.seconds?.takeIf { it.isFinite() } ?: return false
                seek((seconds * 1000).toLong().coerceAtLeast(0))
            }
            Command.PlayNext -> if (nextTitle() != null) playNext() else return false
            Command.SetVolume -> {
                remote.volume = command.volume?.takeIf { it in 0.0..1.0 } ?: return false
                remote.muted = false
                video.setVolume(remote.volume)
            }
            Command.SetMuted -> {
                remote.muted = command.enabled ?: return false
                video.setVolume(if (remote.muted) 0.0 else remote.volume)
            }
            Command.SetVideoGravity -> {
                sizing.value = VideoSizing.entries.find { it.wire == command.value } ?: return false
            }
            Command.SetPlaybackSpeed -> {
                val rate = command.speed?.takeIf { it in PlaybackSpeedRange.MIN..PlaybackSpeedRange.MAX } ?: return false
                remote.changeSpeed(video, PlaybackSpeedRange.normalize(rate))
            }
            Command.SelectAudioTrack -> {
                val track = choices.audio.find { it.id.toLong() == command.trackId } ?: return false
                choices.selectAudio(track)?.let { replan(choices.quality, it) }
            }
            Command.SelectSubtitleTrack -> {
                val track = command.trackId?.let { id ->
                    choices.subtitles.find { it.id.toLong() == id } ?: return false
                }
                choices.selectSubtitle(track)?.let { replan(choices.quality, it) }
            }
            Command.SetSubtitlePosition -> {
                val player = positionPlayer ?: return false
                val position = command.value?.remotePosition() ?: return false
                player.subtitlePosition = position
                remote.positionOverride.value = position
            }
            Command.SetSubtitleSyncMs -> {
                if (!choices.canDelay) return false
                delay(command.milliseconds?.takeIf { it in -60_000..60_000 }?.toLong() ?: return false)
            }
            Command.SetQuality -> {
                val option = choices.qualities.find { it.id == command.value } ?: return false
                replan(option.id, choices.tracks)
            }
            else -> return false
        }
        onControl()
        remote.trace("control:${command.name}")
        return true
    }
}
