package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.AudioTrack
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.playback.PlayerSubtitleInfo
import org.siloserver.silo.player.DolbyVisionDetection

// Android TV's EpisodeSelectionHandoff, using catalog audio instead of Media3
// entries. Only metadata travels between episodes. A tie means use Auto.
private fun <T> List<T>.uniqueBest(order: Comparator<T>): T? {
    val best = maxWithOrNull(order) ?: return null
    return singleOrNull { order.compare(it, best) == 0 }
}

private fun String?.token() = this?.filter(Char::isLetterOrDigit)?.lowercase()?.ifEmpty { null }

data class EpisodeAudioIntent(
    val language: String?,
    val title: String?,
    val codec: String?,
    val channels: Int?,
)

fun AudioTrack.episodeAudioIntent() = EpisodeAudioIntent(
    canonicalSubtitleLanguage(language),
    (embeddedTitle?.takeIf { it.isNotBlank() } ?: title).token(),
    codec?.substringAfterLast('/').token(),
    channels?.takeIf { it > 0 },
)

fun EpisodeAudioIntent.resolveOn(tracks: List<AudioTrack>): Int? {
    // All catalog AudioTrack.index values can be zero. The list position
    // addresses the track, including on a file whose order has changed.
    val candidates = tracks.map { it.episodeAudioIntent() }.withIndex()
        .filter { language == null || it.value.language == language }
    return candidates.uniqueBest(compareBy(
        // Commentary and the main mix can have identical language and sound.
        { title != null && it.value.title == title },
        { codec != null && it.value.codec == codec },
        { channels != null && it.value.channels == channels },
    ))?.index
}

data class EpisodeSourceIntent(
    val resolution: Int,
    val codec: String?,
    val range: EpisodeDynamicRange,
    val container: String?,
)

enum class EpisodeDynamicRange { SDR, HDR, DOLBY_VISION }

fun captureEpisodeSourceIntent(version: FileVersion): EpisodeSourceIntent? {
    val video = version.videoTracks.orEmpty()
    val height = playbackResolutionRank(version.resolution ?: video.firstOrNull()?.resolution)
    if (height <= 0 || (version.presentationPartIndex ?: 1) > 1) return null
    val codec = version.codecVideo ?: video.firstOrNull()?.codec
    val range = when {
        DolbyVisionDetection.isDolbyVision(videoCodec = codec) || video.any {
            !it.dolbyVision.isNullOrBlank() || DolbyVisionDetection.isDolbyVision(it.dolbyVisionProfile, it.hdrFormat, it.codec)
        } -> EpisodeDynamicRange.DOLBY_VISION
        version.hdr || video.any { it.hdr || !it.hdrFormat.isNullOrBlank() } -> EpisodeDynamicRange.HDR
        else -> EpisodeDynamicRange.SDR
    }
    return EpisodeSourceIntent(height, codec.token(), range, version.container.token())
}

fun resolveEpisodeSourceIntent(intent: EpisodeSourceIntent?, targetVersions: List<FileVersion>): Int? {
    intent ?: return null
    val candidates = targetVersions.mapNotNull { file ->
        val source = captureEpisodeSourceIntent(file) ?: return@mapNotNull null
        if (source.resolution == intent.resolution) file.fileId to source else null
    }
    return candidates.uniqueBest(compareBy(
        { intent.codec != null && it.second.codec == intent.codec },
        { it.second.range == intent.range },
        { intent.container != null && it.second.container == intent.container },
    ))?.first
}

enum class EpisodeSubtitleMode { AUTO, OFF, TRACK }

data class EpisodeSubtitleIntent(
    val mode: EpisodeSubtitleMode,
    val language: String? = null,
    val codecFamily: String? = null,
    val forced: Boolean? = null,
    val hearingImpaired: Boolean? = null,
    val external: Boolean? = null,
) {
    companion object {
        fun auto() = EpisodeSubtitleIntent(EpisodeSubtitleMode.AUTO)
        fun off() = EpisodeSubtitleIntent(EpisodeSubtitleMode.OFF)
    }
}

data class ResolvedEpisodeSubtitle(
    val trackIndex: Int?,
    val intentSpecified: Boolean,
)

fun captureEpisodeSubtitleIntent(
    selectedTrackIndex: Int?,
    subtitles: List<PlayerSubtitleInfo>,
): EpisodeSubtitleIntent = when (selectedTrackIndex) {
    null -> EpisodeSubtitleIntent.auto()
    -1 -> EpisodeSubtitleIntent.off()
    else -> subtitles
        .singleOrNull { it.index == selectedTrackIndex }
        ?.toEpisodeSubtitleIntent()
        ?: EpisodeSubtitleIntent.auto()
}

fun resolveEpisodeSubtitleIntent(
    intent: EpisodeSubtitleIntent,
    targetSubtitles: List<PlayerSubtitleInfo>,
): ResolvedEpisodeSubtitle = when (intent.mode) {
    EpisodeSubtitleMode.AUTO -> ResolvedEpisodeSubtitle(
        trackIndex = null,
        intentSpecified = false,
    )
    EpisodeSubtitleMode.OFF -> ResolvedEpisodeSubtitle(
        trackIndex = -1,
        intentSpecified = true,
    )
    EpisodeSubtitleMode.TRACK -> ResolvedEpisodeSubtitle(
        trackIndex = targetSubtitles
            .filterNot { it.unplayable }
            .map { track -> EpisodeSubtitleMatch(track, track.episodeSubtitleMatchScore(intent)) }
            .filter { it.score.isMeaningfulFor(intent) }
            .uniqueBest(episodeSubtitleMatchComparator)?.track?.index,
        intentSpecified = true,
    )
}

private fun PlayerSubtitleInfo.toEpisodeSubtitleIntent(): EpisodeSubtitleIntent = EpisodeSubtitleIntent(
    mode = EpisodeSubtitleMode.TRACK,
    language = canonicalSubtitleLanguage(language),
    codecFamily = canonicalSubtitleCodecFamily(codec),
    forced = forced,
    hearingImpaired = episodeSubtitleHearingImpaired(),
    external = episodeSubtitleExternal(),
)

private data class EpisodeSubtitleMatch(
    val track: PlayerSubtitleInfo,
    val score: EpisodeSubtitleMatchScore,
)

private data class EpisodeSubtitleMatchScore(
    val language: Boolean,
    val forced: Boolean,
    val hearingImpaired: Boolean,
    val external: Boolean,
    val codecFamily: Boolean,
) {
    fun isMeaningfulFor(intent: EpisodeSubtitleIntent): Boolean = when {
        intent.language != null -> language
        intent.forced == true -> forced
        intent.hearingImpaired == true -> hearingImpaired
        else -> external || codecFamily
    }
}

private val episodeSubtitleMatchComparator = compareBy<EpisodeSubtitleMatch>(
    { it.score.language },
    { it.score.forced },
    { it.score.hearingImpaired },
    { it.score.external },
    { it.score.codecFamily },
)

private fun PlayerSubtitleInfo.episodeSubtitleMatchScore(
    intent: EpisodeSubtitleIntent,
): EpisodeSubtitleMatchScore = EpisodeSubtitleMatchScore(
    language = intent.language != null && canonicalSubtitleLanguage(language) == intent.language,
    forced = intent.forced != null && forced == intent.forced,
    hearingImpaired = intent.hearingImpaired != null &&
        episodeSubtitleHearingImpaired() == intent.hearingImpaired,
    external = intent.external != null && episodeSubtitleExternal() == intent.external,
    codecFamily = intent.codecFamily != null && canonicalSubtitleCodecFamily(codec) == intent.codecFamily,
)

private fun PlayerSubtitleInfo.episodeSubtitleHearingImpaired(): Boolean =
    hearingImpaired == true || subtitleLabelIndicatesHearingImpaired(catalogLabel ?: label)

private fun PlayerSubtitleInfo.episodeSubtitleExternal(): Boolean? = when (
    (catalogSource ?: source)?.trim()?.lowercase()
) {
    "embedded" -> false
    "external", "downloaded" -> true
    else -> null
}
