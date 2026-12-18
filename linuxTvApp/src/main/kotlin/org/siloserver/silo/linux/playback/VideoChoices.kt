package org.siloserver.silo.linux.playback

import org.siloserver.silo.model.playback.PlaybackTrackIdentityV3
import org.siloserver.silo.model.playback.PlaybackQualityOption
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.playback.activePlaybackQualityId
import org.siloserver.silo.model.playback.isUnplayableSubtitle
import org.siloserver.silo.model.playback.playbackQualityMenu
import org.siloserver.silo.model.playback.reportedQuality

internal fun subtitleCodecLabel(codec: String?): String? = when (codec) {
    "mov_text" -> "MP4 text"
    "hdmv_pgs_subtitle" -> "PGS"
    "dvd_subtitle" -> "VobSub"
    else -> codec?.uppercase()
}

internal data class TrackOption(
    val id: Int,
    val title: String,
    val detail: String? = null,
    val source: PlaybackTrackIdentityV3? = null,
)

/** A room can suggest one lower resolution on the same file, without changing its bitrate ceiling. */
internal fun DesktopPlaybackSession.lowerPartyQuality(): PlaybackQualityOption? {
    val options = playbackQualityMenu(plan.availableQualities)
    val active = activePlaybackQualityId(options, request.qualityPreference, plan.effectiveRecipe, plan.source, plan.reportedQuality)
    val height = options.firstOrNull { it.id == active }?.height?.takeIf { it > 0 }
        ?: plan.effectiveRecipe.height?.takeIf { it > 0 } ?: plan.source.height.takeIf { it > 0 }
    return options.filter { it.height > 0 && (height == null || it.height < height) && it.id != request.qualityPreference }
        .maxByOrNull { it.height }
}

// The local menu and phone must offer the same tracks. An engine ID only
// selects a decoded stream; a source identity requires a new server plan.
internal class VideoChoices(val session: DesktopPlaybackSession, private val engine: VideoEngine) {
    val tracks = session.plan.selectedTracks
    val quality = session.request.qualityPreference
    val qualities = playbackQualityMenu(session.plan.availableQualities)
    val activeQuality = with(session.plan) {
        activePlaybackQualityId(qualities, quality, effectiveRecipe, source, reportedQuality)
    }
    val decodedAudio = engine.audioTracks()
    private val sourceAudio = session.version.audioTracks.orEmpty()
    private val replanAudio = sourceAudio.size > decodedAudio.size && sourceAudio.size > 1

    val audio = if (replanAudio) {
        val file = session.plan.effectiveMediaFileId ?: session.version.fileId
        sourceAudio.mapIndexed { i, track ->
            val label = listOfNotNull(track.title, track.language, track.codec, track.channelLayout).joinToString(" · ")
            TrackOption(i, label.ifBlank { "Track ${i + 1}" }, source = PlaybackTrackIdentityV3("file:$file:audio:$i", i))
        }
    } else decodedAudio.map { TrackOption(it.id, it.label) }

    val inventory = session.plan.subtitle.inventory.filterNot { it.isUnplayableSubtitle() }
    val subtitles = if (inventory.isEmpty()) {
        engine.subtitleTracks().map { TrackOption(it.id, it.label) }
    } else inventory.map { item ->
        val title = item.label?.takeIf { it.isNotBlank() } ?: item.language?.takeIf { it.isNotBlank() }
            ?: "Track ${item.combinedIndex + 1}"
        val codec = subtitleCodecLabel(item.codec)
        val detail = listOfNotNull(item.language, codec, "Forced".takeIf { item.forced })
            .filter { it.isNotBlank() && it != title }.joinToString(" · ")
        TrackOption(item.combinedIndex, title, detail, PlaybackTrackIdentityV3(item.trackId, item.combinedIndex))
    }

    val audioId: Int? get() = engine.audioTrack().takeIf { it >= 0 }?.let { if (replanAudio) tracks.audio?.index else it }
    val subtitleId: Int? get() = if (inventory.isEmpty()) engine.subtitleTrack().takeIf { it >= 0 } else tracks.subtitle?.index
    val canDelay get() = engine.subtitleTrack() >= 0 || tracks.subtitle != null && session.plan.subtitle.artifact != null

    /** Returns the new selection only when the server must change the plan. */
    fun selectAudio(option: TrackOption?): SelectedPlaybackTracksV3? {
        if (option?.source != null) return tracks.copy(audio = option.source)
        engine.selectAudio(option?.id ?: -1)
        return null
    }

    fun selectSubtitle(option: TrackOption?): SelectedPlaybackTracksV3? {
        if (option?.source != null || option == null && tracks.subtitle != null) return tracks.copy(subtitle = option?.source)
        engine.selectSubtitle(option?.id ?: -1)
        return null
    }
}
