package org.siloserver.silo.linux.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.domain.player.MarkerTimeline
import org.siloserver.silo.audiobook.buildAudiobookTimeline
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.ViewingSettings
import org.siloserver.silo.linux.platform.SCIOPTICON_VERSION
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.EpisodeListItem
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.LeafItemUserData
import org.siloserver.silo.model.catalog.PlaybackEdition
import org.siloserver.silo.model.catalog.PlaybackVariant
import org.siloserver.silo.model.catalog.WatchDetail
import org.siloserver.silo.model.catalog.initialSeasonForDisplay
import org.siloserver.silo.model.playback.AudioPassthroughCapabilities
import org.siloserver.silo.model.playback.CAPABILITY_EVIDENCE_DECLARED
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import org.siloserver.silo.model.playback.AutoSubtitleCandidate
import org.siloserver.silo.model.playback.AutoSubtitleContext
import org.siloserver.silo.model.playback.AutoSubtitleResolution
import org.siloserver.silo.model.playback.AutoSubtitleSource
import org.siloserver.silo.model.playback.ClientPlaybackContext
import org.siloserver.silo.model.playback.CLIENT_MANAGED_DYNAMIC_RANGE_V1_CLAIM
import org.siloserver.silo.model.playback.CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.DELIVERY_CLASS_HLS
import org.siloserver.silo.model.playback.DELIVERY_CLASS_ORIGINAL_HTTP
import org.siloserver.silo.model.playback.DELIVERY_CLASS_PROGRESSIVE
import org.siloserver.silo.model.playback.DeliveryCapability
import org.siloserver.silo.model.playback.DeliverySubtitleCapabilities
import org.siloserver.silo.model.playback.HdrCapabilities
import org.siloserver.silo.model.playback.NativeEmbeddedSubtitleCapability
import org.siloserver.silo.model.playback.PlaybackDeviceContext
import org.siloserver.silo.model.playback.PlaybackOutputContext
import org.siloserver.silo.model.playback.PLAYBACK_QUALITY_AUTO
import org.siloserver.silo.model.playback.PlaybackStartRequestV3
import org.siloserver.silo.model.playback.PlaybackStreamProtocol
import org.siloserver.silo.model.playback.PlaybackFailureV3
import org.siloserver.silo.domain.player.BufferingQualityMode
import org.siloserver.silo.domain.player.BufferingQualityReplan
import org.siloserver.silo.model.playback.BANDWIDTH_ESTIMATE_SOURCE_PROBE
import org.siloserver.silo.model.playback.LEARNED_LIMIT_IGNORE
import org.siloserver.silo.model.playback.PlaybackPlanV3
import org.siloserver.silo.model.playback.PlaybackReplanRequestV3
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.playbackEditions
import org.siloserver.silo.model.playback.buildPlaybackSubtitleChoices
import org.siloserver.silo.model.navigation.MediaMode
import org.siloserver.silo.model.navigation.tvMediaModeForLibraryType
import org.siloserver.silo.model.playback.QUALITY_CHANGE_V3_OPERATION
import org.siloserver.silo.model.playback.QUALITY_ORIGINAL_V3
import org.siloserver.silo.model.playback.PlaybackSubtitleDecisionV3
import org.siloserver.silo.model.playback.PlaybackSubtitleModeV3
import org.siloserver.silo.model.playback.PlaybackTrackIdentityV3
import org.siloserver.silo.model.playback.SEEK_REANCHOR_V3_FEATURE
import org.siloserver.silo.model.playback.SUBRIP_SIDECAR_V1_FEATURE
import org.siloserver.silo.model.playback.SEEK_REANCHOR_V3_OPERATION
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.playback.TRACK_CHANGE_V3_OPERATION
import org.siloserver.silo.model.playback.PlaybackV3Validation
import org.siloserver.silo.model.playback.ProgressPersistenceV3
import org.siloserver.silo.model.playback.SubtitleFidelityPreference
import org.siloserver.silo.model.playback.appliesInPlaceOver
import org.siloserver.silo.model.playback.isUnplayableSubtitle
import org.siloserver.silo.model.playback.resolveAutoSubtitle
import org.siloserver.silo.model.playback.withPlayerSwitchedAudio
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.settings.LanguageOptions
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.model.playback.playbackClientFeaturesV3
import org.siloserver.silo.model.playback.validateForMedia3
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.network.isSameHttpOrigin
import org.siloserver.silo.playback.ADMIN_ENDED_PLAYBACK_NOTICE
import org.siloserver.silo.playback.AutoVideoQuality
import org.siloserver.silo.playback.EpisodeAudioIntent
import org.siloserver.silo.playback.EpisodeSubtitleIntent
import org.siloserver.silo.playback.EpisodeSubtitleMode
import org.siloserver.silo.playback.autoVersion
import org.siloserver.silo.playback.canToneMapToSdr
import org.siloserver.silo.playback.captureEpisodeSourceIntent
import org.siloserver.silo.playback.captureEpisodeSubtitleIntent
import org.siloserver.silo.playback.episodeAudioIntent
import org.siloserver.silo.playback.firstPlaybackPart
import org.siloserver.silo.playback.lastPlayedEdition
import org.siloserver.silo.playback.nextEpisodeAfter
import org.siloserver.silo.playback.nextPlaybackPartFileId
import org.siloserver.silo.playback.resolveEpisodeSourceIntent
import org.siloserver.silo.playback.resolveEpisodeSubtitleIntent
import org.siloserver.silo.playback.resolveOn
import org.siloserver.silo.playback.resolvePreferredAudioTrackOrdinal
import org.siloserver.silo.playback.selectPlaybackVersion
import org.siloserver.silo.playback.switchablePlaybackVersions
import org.siloserver.silo.playback.videoTimeline
import org.siloserver.silo.repository.CatalogRepository
import java.util.UUID
import kotlin.math.roundToLong

private fun PlaybackPlanV3.sourceFileId(requested: Int) = effectiveMediaFileId ?: source.mediaFileId ?: requested

data class DesktopPlaybackSession(
    val sessionId: String,
    val owner: AuthScopeSnapshot,
    val seriesId: String?,
    val contentId: String,
    val episode: EpisodeLocation?,
    val selections: VideoSelections?,
    val episodeLabels: String?,
    val audio: AudioPart?,
    val streamUrl: String,
    val headers: Map<String, String>,
    val serverUrl: String,
    val title: String,
    val subtitle: String?,
    val preferredSubtitleLanguage: String?,
    val versions: List<FileVersion>,
    val variants: List<PlaybackVariant>,
    val markersByFile: Map<Int, MarkerTimeline>,
    val plan: PlaybackPlanV3,
    val request: PlaybackStartRequestV3,
    val attemptedKeys: List<String>,
    val canReanchor: Boolean,
    val planAttemptId: String = UUID.randomUUID().toString(),
    val decoderMaxHeight: Int? = null,
) {
    // The request stays tied to the original file. A new plan can play a different
    // encode, and an unlisted encode must not inherit the original's timeline.
    val sourceFileId = plan.sourceFileId(request.fileId)
    val sourceVersion = versions.firstOrNull { it.fileId == sourceFileId }
    val versionChoices get() = if (selections == null) emptyList()
        else switchablePlaybackVersions(versions, variants, sourceFileId)
    val videoParts = if (selections != null) videoTimeline(versions, sourceVersion) else null
    val nextPartId = if (selections != null) nextPlaybackPartFileId(versions, sourceFileId) else null
    val itemOffsetMs = audio?.offsetMs ?: videoParts?.current?.offsetMs ?: 0L
    val itemDurationMs = audio?.durationMs ?: videoParts?.durationMs
    val chapters get() = sourceVersion?.chapters.orEmpty()
    val markers = markersByFile[sourceFileId] ?: sourceVersion?.run {
        MarkerTimeline.resolve(markerSegments, intro, credits, recap, preview)
    } ?: MarkerTimeline.EMPTY
    val finalEpisodeCreditsMs = if (episode != null && nextPartId == null) markers.finalCreditsStart()?.times(1000) else null
    val timeline get() = plan.timeline
    val durationSeconds get() = plan.source.durationSeconds ?: sourceVersion?.duration?.takeIf { it > 0.0 }
    val delivery get() = plan.delivery
    val hls get() = plan.stream.protocol == PlaybackStreamProtocol.HLS
    val burnedIn get() = plan.subtitle.mode == PlaybackSubtitleModeV3.BURN_IN

    // Bounds are in source time. An open-ended, growing playlist cannot
    // promise that a segment near the end of the movie exists yet.
    fun needsNewPlaylist(target: Double, engine: VideoEngine?): Boolean {
        if (!hls || audio != null) return false
        val start = timeline.seekWindowStartSeconds
        val end = timeline.seekWindowEndSeconds
        if (timeline.seekRestoration != "player_position" && timeline.seekRestoration != "source_position") return true
        if (target < timeline.timelineOffsetSeconds || (start != null && target < start) || (end != null && target > end)) return true
        if (timeline.canSeekAnywhere || (start != null && end != null)) return false
        return engine == null || !engine.seekable() || target >= timeline.timelineOffsetSeconds + engine.lengthMs() / 1000.0
    }

    // Keep the mounted URL, its actual expiry and its timeline. The response
    // supplies the next plan identity, selected track and available choices.
    internal fun withSubtitleChange(
        next: DesktopPlaybackSession,
        playingAudio: PlaybackTrackIdentityV3?,
    ): DesktopPlaybackSession? {
        val current = plan.withPlayerSwitchedAudio(playingAudio, next.plan)
        if (delivery != PlaybackDelivery.ORIGINAL_HTTP || next.sourceFileId != sourceFileId ||
            next.headers != headers || next.attemptedKeys.isNotEmpty() ||
            plan.subtitle.artifact != null || (plan.subtitle.embedded == null && next.plan.subtitle.embedded == null) ||
            next.plan.selectedTracks.audio?.index != playingAudio?.index ||
            !next.plan.appliesInPlaceOver(current, next.sessionId, sessionId, System.currentTimeMillis())
        ) return null
        return next.copy(streamUrl = streamUrl, plan = next.plan.copy(
            stream = next.plan.stream.copy(url = plan.stream.url), expiresAt = plan.expiresAt, timeline = timeline,
        ))
    }

    // A failed native pick may have advanced the server's plan IDs. Keep
    // them for the next replan while reporting what the decoder actually shows.
    internal fun restoreSubtitles(previous: DesktopPlaybackSession?): DesktopPlaybackSession = copy(
        plan = plan.copy(
            selectedTracks = plan.selectedTracks.copy(subtitle = previous?.plan?.selectedTracks?.subtitle),
            subtitle = previous?.plan?.subtitle ?: PlaybackSubtitleDecisionV3(inventory = plan.subtitle.inventory),
        ),
    )

    // A reanchor can rotate signed URLs and move the time origin. It cannot
    // silently change the file, the selected streams or the server's recipe.
    internal fun acceptsSeek(candidate: PlaybackPlanV3): Boolean {
        val requested = plan.requestedMediaFileId ?: request.fileId
        val nextRequested = candidate.requestedMediaFileId ?: requested
        return (candidate.sessionId == null || candidate.sessionId == sessionId) &&
            candidate.planId == plan.planId && candidate.planAttemptKey == plan.planAttemptKey &&
            nextRequested == requested &&
            candidate.sourceFileId(nextRequested) == sourceFileId &&
            candidate.selectedTracks == plan.selectedTracks && candidate.delivery == plan.delivery &&
            candidate.stream.protocol == plan.stream.protocol && candidate.stream.mimeType == plan.stream.mimeType &&
            candidate.stream.headerRefresh == plan.stream.headerRefresh &&
            candidate.effectiveRecipe == plan.effectiveRecipe && candidate.claims == plan.claims &&
            candidate.subtitle.mode == plan.subtitle.mode && candidate.subtitle.trackId == plan.subtitle.trackId &&
            candidate.subtitle.artifact?.mimeType == plan.subtitle.artifact?.mimeType &&
            candidate.subtitle.artifact?.format == plan.subtitle.artifact?.format &&
            candidate.subtitle.hlsRendition == plan.subtitle.hlsRendition &&
            candidate.subtitleFidelityPolicy == plan.subtitleFidelityPolicy &&
            candidate.transformations.toSet() == plan.transformations.toSet() &&
            candidate.appliedQuirks.toSet() == plan.appliedQuirks.toSet() &&
            candidate.runtimeCorrections.toSet() == plan.runtimeCorrections.toSet()
    }
}

sealed interface DesktopPlaybackResult {
    data class Ready(val session: DesktopPlaybackSession) : DesktopPlaybackResult
    data class Failed(val message: String) : DesktopPlaybackResult
    data class Ended(val code: String, val notice: String) : DesktopPlaybackResult
}

// Only these 410s revoke the session. A transient progress failure can be retried.
internal fun ApiResult<*>.serverEnd(): DesktopPlaybackResult.Ended? {
    if (this !is ApiResult.Error || code != 410) return null
    val notice = when (error) {
        "playback_session_ended" -> ADMIN_ENDED_PLAYBACK_NOTICE
        "playback_session_paused_timeout" -> "Playback stopped because it was paused for too long."
        else -> return null
    }
    return DesktopPlaybackResult.Ended(error, notice)
}

private val desktopCodecs = ClientCodecCapabilities(
    videoEvidence = CAPABILITY_EVIDENCE_DECLARED,
    audioEvidence = CAPABILITY_EVIDENCE_DECLARED,
    codecsVideo = listOf("h264", "hevc", "vp8", "vp9", "av1", "mpeg4", "mpeg2video", "vc1"),
    codecsAudio = listOf("aac", "ac3", "eac3", "truehd", "dts", "flac", "mp3", "opus", "vorbis", "pcm_s16le"),
    containers = listOf("mp4", "mkv", "webm", "mov", "ts", "m2ts", "avi", "mp3", "m4a", "m4b", "flac", "ogg", "wav"),
    hdr = false,
    hdrDetails = HdrCapabilities(),
    audioPassthrough = AudioPassthroughCapabilities(),
)

// Read the current pixel size when planning. A resize alone never replaces a playing stream.
private fun SiloAppState.autoVideo(quality: String, cap: Int?, estimate: Int?, toneMapHdr: Boolean): AutoVideoQuality? {
    if (quality != PLAYBACK_QUALITY_AUTO) return null
    val viewport = viewing.viewport
    return AutoVideoQuality(viewport.width, viewport.height, desktopCodecs, cap, estimate, toneMapHdr)
}

internal suspend fun SiloAppState.previewQuality(owner: AuthScopeSnapshot, useMpv: Boolean): AutoVideoQuality? {
    val estimate = connectionTests.currentEstimate(owner)
    return autoVideo(viewing.resolution, viewing.bitrate, estimate, useMpv && mpvCanToneMap)
}

private fun desktopPlaybackContext(
    caps: ClientCodecCapabilities,
    selectAudio: Boolean,
    embeddedSubtitles: Boolean,
    toneMapHdr: Boolean,
): ClientPlaybackContext {
    val subs = DeliverySubtitleCapabilities(
        embeddedText = true,
        sidecarText = true,
        assStyling = false,
        embeddedBitmap = true,
        sidecarBitmap = false,
    )
    val original = DeliveryCapability(
        enabled = true,
        supportedOnDevice = true,
        containers = caps.containers,
        videoCodecs = caps.codecsVideo,
        audioDecodeCodecs = caps.codecsAudio,
        subtitles = if (embeddedSubtitles) subs.copy(nativeEmbedded = listOf(
            // libass reads styles and attached fonts from the original Matroska stream.
            NativeEmbeddedSubtitleCapability("mkv", listOf("subrip", "ass"), "container_track_id",
                assStyling = true, fontAttachments = true),
            NativeEmbeddedSubtitleCapability("mp4", listOf("mov_text"), "container_track_id"),
        )) else subs,
        features = listOf("track_switching", "buffer_reporting"),
        validatedClaims = buildList {
            if (selectAudio) add(CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM)
            if (toneMapHdr) add(CLIENT_MANAGED_DYNAMIC_RANGE_V1_CLAIM)
        },
        authHeaderRefresh = false,
    )
    val progressive = DeliveryCapability(
        enabled = false,
        supportedOnDevice = false,
        failureReason = "disabled_pending_seekable_transport",
        containers = listOf("mp4", "m4v", "webm", "mkv"),
        videoCodecs = caps.codecsVideo,
        audioDecodeCodecs = caps.codecsAudio,
        subtitles = subs,
    )
    val hls = DeliveryCapability(
        enabled = true,
        supportedOnDevice = true,
        containers = listOf("m3u8", "hls"),
        videoCodecs = caps.codecsVideo,
        audioDecodeCodecs = caps.codecsAudio,
        subtitles = subs,
        features = listOf("hls", "track_switching", "buffer_reporting"),
        authHeaderRefresh = false,
    )
    return ClientPlaybackContext(
        formFactor = "tv",
        appVersion = SCIOPTICON_VERSION,
        appBuild = null,
        appChannel = "dev",
        device = PlaybackDeviceContext(
            platform = "linux",
            osVersion = (System.getProperty("os.name") ?: "Linux") + " " + (System.getProperty("os.version") ?: ""),
            manufacturer = "Sciopticon",
            model = "Linux TV",
            platformDetails = buildMap {
                put("arch", System.getProperty("os.arch") ?: "unknown")
                put("desktop", "compose")
            },
        ),
        output = PlaybackOutputContext(
            hdrDetails = HdrCapabilities(),
            audioPassthrough = AudioPassthroughCapabilities(),
            currentSink = "local_output",
            sinkType = "linux_audio",
        ),
        deliveries = mapOf(
            DELIVERY_CLASS_ORIGINAL_HTTP to original,
            DELIVERY_CLASS_PROGRESSIVE to progressive,
            DELIVERY_CLASS_HLS to hls,
        ),
    )
}

data class EpisodeLocation(val seriesId: String, val season: Int, val episode: Int, val contentId: String) {
    val code: String get() = "S%02dE%02d".format(season, episode)
}

private suspend fun CatalogRepository.episodeLocation(watch: WatchDetail, libraryId: Int?): EpisodeLocation? {
    val series = watch.seriesId?.takeIf { it.isNotBlank() } ?: return null
    val number = watch.episodeNumber ?: return null
    // Some servers omit zero on /watch. Confirm the season against this episode
    // before enabling Up Next; a missing number alone doesn't mean Specials.
    val season = watch.seasonNumber ?: withTimeoutOrNull(1_500) {
        getItemDetail(watch.contentId, libraryId, fresh = true).getOrNull()?.takeIf {
            it.contentId == watch.contentId && it.type == "episode" &&
                it.seriesId == series && it.episodeNumber == number
        }?.seasonNumber
    }
    return EpisodeLocation(series, season ?: return null, number, watch.contentId)
}

// A completed title can also have an in-progress rewatch. Use the same
// decision for the detail button, episode shelf and direct play shortcut.
fun LeafItemUserData?.resumeSeconds(): Double {
    val position = this?.positionSeconds ?: return 0.0
    if (isInProgress == false || (played && isInProgress != true)) return 0.0
    val duration = durationSeconds ?: 0.0
    return if (position >= 1.0 && (duration <= 0 || position < duration - 0.5)) position else 0.0
}

// Older bookmarks have no file or cut. Never transfer a missing or
// contradictory file's position to a different cut.
internal fun List<PlaybackEdition>.resumeEdition(progress: LeafItemUserData?): PlaybackEdition? {
    val file = progress?.lastFileId
    val key = progress?.lastEditionKey
    if (file == null && key == null) return firstOrNull()
    return lastPlayedEdition(this, file, key)?.takeIf { file == null || file in it.fileIds }
}

fun List<EpisodeListItem>.playTarget(): EpisodeListItem? =
    firstOrNull { it.userData.resumeSeconds() > 0 }
        ?: firstOrNull { it.userData?.played != true }
        ?: firstOrNull()

suspend fun CatalogRepository.nextEpisode(current: EpisodeLocation, libraryId: Int?): EpisodeListItem? {
    suspend fun episodes(season: Int) =
        (getEpisodes(current.seriesId, season, libraryId) as? ApiResult.Success)?.data?.episodes

    // A failed read of the current season must never skip to the next one.
    val here = episodes(current.season) ?: return null
    nextEpisodeAfter(here, current.season, current.episode)?.let { return it }
    val seasons = (getSeasons(current.seriesId, libraryId) as? ApiResult.Success)?.data?.seasons
    val next = seasons?.filter { !it.isSpecials && it.seasonNumber > current.season }
        ?.minByOrNull { it.seasonNumber } ?: return null
    return nextEpisodeAfter(episodes(next.seasonNumber).orEmpty(), current.season, current.episode)
}

private suspend fun CatalogRepository.seriesTarget(seriesId: String, libraryId: Int?): EpisodeListItem? {
    val seasons = (getSeasons(seriesId, libraryId) as? ApiResult.Success)?.data?.seasons
    val season = seasons?.initialSeasonForDisplay(null) ?: return null
    val result = getEpisodes(seriesId, season.seasonNumber, libraryId)
    return (result as? ApiResult.Success)?.data?.episodes?.playTarget()
}

// The ordinals belong to this exact inventory. Null follows viewer settings;
// -1 means subtitles were explicitly switched off and stays off the wire.
data class VersionTracks(val version: FileVersion, val audioIndex: Int?, val subtitleIndex: Int?) {
    internal fun matches(file: FileVersion) = version.fileId == file.fileId &&
        (audioIndex == null || version.audioTracks == file.audioTracks) &&
        ((subtitleIndex ?: -1) < 0 || version.subtitleTracks == file.subtitleTracks)
}

// A new launch of the same title still replaces the player. The first mount
// uses the accepted plan; a local retry reads the tracks again for this owner.
class PhoneLaunch(val owner: AuthScopeSnapshot, val pinsVersion: Boolean) {
    internal var prepared: DesktopPlaybackSession? = null
}

// File changes carry an exact file-local time, including on retry. Only a
// normal resume translates a whole-title position and applies skip-back.
data class VideoFileChange(val fromId: Int, val betweenParts: Boolean, val quality: String, val bitrate: Int?)

// Shared by encodes of one movie or consecutive solo episodes. A
// fallback on one file must not overwrite what the viewer originally chose.
class VideoSelections internal constructor(
    internal val owner: AuthScopeSnapshot,
    private val titleId: String,
    version: FileVersion?,
    picks: VersionTracks?,
    previous: VideoSelections?,
) {
    internal val source = version?.let(::captureEpisodeSourceIntent)
    internal var audio: EpisodeAudioIntent? = previous?.audio
        ?: picks?.audioIndex?.let { picks.version.audioTracks?.getOrNull(it)?.episodeAudioIntent() }
    internal var audioOff: Boolean = previous?.audioOff == true
    internal var subtitle: EpisodeSubtitleIntent = previous?.subtitle
        ?: captureEpisodeSubtitleIntent(picks?.subtitleIndex, picks?.version?.episodeSubtitles().orEmpty())
    internal var subtitleJob by mutableStateOf<PendingSubtitleJob?>(null)

    internal fun appliesTo(current: AuthScopeSnapshot, title: String) =
        title == titleId && owner.profileId == current.profileId && owner.isSameIdentityAs(current)
}

private fun FileVersion.episodeSubtitles() = buildPlaybackSubtitleChoices(subtitleTracks.orEmpty(), emptyList())

// The version picker previews catalog tracks. Playback resolves again against
// the server's final inventory and the audio track that actually started.
internal fun WatchDetail.subtitleContext(settings: ViewingSettings, profile: Profile?) =
    AutoSubtitleContext(
        preferredLanguage = (effectiveSubtitleLanguage ?: settings.value(SettingKeys.PLAYBACK_SUBTITLE_LANGUAGE)
            ?: profile?.subtitleLanguage)?.takeIf { it.isNotBlank() },
        mode = effectiveSubtitleMode ?: settings.value(SettingKeys.PLAYBACK_SUBTITLE_MODE) ?: profile?.subtitleMode,
        showForced = effectiveShowForcedSubtitles ?: settings.value(SettingKeys.PLAYBACK_SHOW_FORCED_SUBTITLES)
            ?.toBooleanStrictOrNull() ?: profile?.showForcedSubtitles ?: true,
        trackSignature = effectiveSubtitleTrackSignature,
    )

suspend fun startDesktopPlayback(
    appState: SiloAppState,
    route: AppRoute.Player,
    useMpv: Boolean,
    verifiedDetail: WatchDetail? = null,
): DesktopPlaybackResult {
    val profile = appState.activeProfile
        ?: return DesktopPlaybackResult.Failed("No active profile. Choose a profile and try again.")
    val playableId = when (route.typeHint?.trim()?.lowercase()) {
        "series" -> appState.catalogRepository.seriesTarget(route.contentId, route.libraryId)?.contentId
            ?: return DesktopPlaybackResult.Failed("Couldn't find a playable episode for this series.")
        // A season shortcut must never fall through to another season's resume point.
        "season" -> appState.catalogRepository.getItemEpisodes(route.contentId, route.libraryId)
            .getOrNull()?.episodes?.playTarget()?.contentId
            ?: return DesktopPlaybackResult.Failed("Couldn't find a playable episode for this season.")
        else -> route.contentId
    }

    val change = route.fileChange
    val launch = route.phoneLaunch
    val owner = when {
        launch != null -> launch.owner
        change != null -> route.selections?.owner
        else -> appState.catalogRepository.captureWatchAuthority()
    } ?: return DesktopPlaybackResult.Failed("Your session is not ready. Sign in again.")
    val watchDetail = verifiedDetail ?: when (
        val watch = appState.catalogRepository.getWatchDetail(playableId, owner, route.libraryId, route.fileId)
    ) {
        is ApiResult.Success -> watch.data
        is ApiResult.Error -> return DesktopPlaybackResult.Failed(watch.message.ifBlank { watch.error })
        is ApiResult.NetworkError -> return DesktopPlaybackResult.Failed("Couldn't reach the server.")
    }
    if (watchDetail.versions.isEmpty()) {
        return DesktopPlaybackResult.Failed("No playable file is available for this title.")
    }
    val preferred = route.fileId ?: watchDetail.userData?.lastFileId
    // Home, the library and box sets can start a movie without visiting its title page.
    val shortcut = watchDetail.type == "movie" && route.editionId == null && route.fileId == null && launch == null
    val editions = if (shortcut || route.editionId != null) {
        playbackEditions(watchDetail.versions, watchDetail.playbackVariants)
    } else emptyList()
    val bookmark = if (shortcut) editions.resumeEdition(watchDetail.userData) else null
    val position = if (shortcut && bookmark == null) 0.0 else route.startPosition ?: watchDetail.userData.resumeSeconds()
    val audioOnly = isAudiobookItemType(watchDetail.type) || tvMediaModeForLibraryType(watchDetail.type) == MediaMode.Audio ||
        watchDetail.type in setOf("track", "song")
    val audio = if (audioOnly) {
        val book = buildAudiobookTimeline(watchDetail.versions, watchDetail.userData?.durationSeconds, preferred)
            ?: return DesktopPlaybackResult.Failed("Couldn't read the audio timeline.")
        AudioPart(book, book.tracks[book.trackIndexAt(position)], watchDetail.posterUrl)
    } else null
    val settings = appState.viewing
    val episode = appState.catalogRepository.episodeLocation(watchDetail, route.libraryId)
    val titleId = episode?.seriesId ?: playableId
    val carried = if (route.party == null && audio == null) {
        route.selections?.takeIf { it.appliesTo(owner, titleId) }
    } else null
    val preferredSource = carried?.source?.takeIf { route.fileId == null }?.let { source ->
        val versions = playbackEditions(watchDetail.versions, watchDetail.playbackVariants).flatMap { it.versions }
        resolveEpisodeSourceIntent(source, versions)
    }
    val estimate = appState.connectionTests.playbackStarting(owner).takeIf { audio == null && route.party == null }
    val quality = if (audio != null) QUALITY_ORIGINAL_V3 else change?.quality ?: settings.resolution
    val cap = when {
        audio != null -> null
        change != null -> change.bitrate
        else -> settings.bitrate
    }
    val native = useMpv && audio == null && route.party == null
    val toneMapHdr = native && mpvCanToneMap
    val auto = appState.autoVideo(quality, cap, estimate, toneMapHdr)
    val selected = audio?.track?.fileId ?: route.fileId
    // An edition constrains Auto without pinning a specific encode. The empty ID is the unnamed cut.
    val edition = route.editionId?.let { id ->
        editions.firstOrNull { it.id == id }
            ?: return DesktopPlaybackResult.Failed("This edition is no longer available. Choose another edition.")
    } ?: bookmark?.takeIf { preferred == null && watchDetail.userData?.lastEditionKey != null }
    val versions = if (edition == null) watchDetail.versions else watchDetail.versions.filter { it.fileId in edition.fileIds }
    val choice = when {
        selected != null -> versions.firstOrNull { it.fileId == selected }
            ?: return DesktopPlaybackResult.Failed("This version is no longer available. Choose another version.")
        edition != null -> edition.autoVersion(quality, auto, versions.firstOrNull { position > 0 && it.fileId == preferred })
        else -> {
            val file = selectPlaybackVersion(versions, preferredSource ?: preferred, quality, watchDetail.playbackVariants, auto)
            if (position == 0.0) firstPlaybackPart(versions, file) else file
        }
    }
    if (route.party != null && (choice.fileId != route.party.fileId || audio != null)) {
        return DesktopPlaybackResult.Failed("The party's video file is unavailable.")
    }
    val parts = if (audio == null && route.party == null) videoTimeline(versions, choice) else null
    if (change != null) {
        val available = if (change.betweenParts) {
            val from = versions.firstOrNull { it.fileId == change.fromId }
            videoTimeline(versions, from)?.parts?.any { it.file == choice } == true ||
                nextPlaybackPartFileId(versions, change.fromId) == choice.fileId
        } else choice in switchablePlaybackVersions(versions, watchDetail.playbackVariants, change.fromId)
        if (carried == null || !available || choice.duration > 0 && position >= choice.duration) {
            return DesktopPlaybackResult.Failed("This version isn't available at the current position.")
        }
    }
    val start = org.siloserver.silo.model.playback.applyResumeRewind(
        position, isExplicitOverride = change != null || route.party != null || route.startPosition == 0.0,
        rewindSeconds = settings.rewind.toDouble(),
    )
    val resume = change == null && route.party == null && audio == null && position > 0
    val startMs = (start * 1000).roundToLong()
    val resumePart = if (resume) parts?.at(startMs) else null
    val version = resumePart?.file ?: choice
    val resolutionStart = when {
        audio != null -> audio.timeline.localTimeFor(position, audio.track)
        resumePart != null -> resumePart.localMs(startMs) / 1000.0
        // A whole-title resume point cannot be used on an incomplete file list.
        resume && (choice.presentationPartTotal ?: 1) > 1 -> 0.0
        else -> start
    }
    val caps = desktopCodecs.copy(maxResolution = auto?.maxResolution(version))
    val audioTracks = version.audioTracks.orEmpty()
    // Auto may change encodes after the viewer docks. Only the original file
    // can use the menu's ordinals; other files resolve the saved track intent.
    val picks = route.versionTracks
    val changedAutoFile = selected == null && launch == null && picks?.version?.fileId != choice.fileId
    if (picks != null && !changedAutoFile && !picks.matches(choice)) {
        return DesktopPlaybackResult.Failed("The tracks for this version changed. Choose them again.")
    }
    val pinned = route.fileId != null && launch?.pinsVersion != false
    val selections = if (route.party == null && audio == null) {
        if (carried != null && (route.fileId == null || change?.betweenParts == true)) carried
        else VideoSelections(owner, titleId, choice.takeIf { pinned }, picks, carried)
    } else null
    // A resume can land on a different disc than the one the picker showed.
    val localPicks = picks?.takeIf { !changedAutoFile && choice.fileId == version.fileId }
    val subtitleChoice = localPicks?.subtitleIndex ?: selections?.subtitle?.takeUnless { it.mode == EpisodeSubtitleMode.AUTO }
        ?.let { resolveEpisodeSubtitleIntent(it, version.episodeSubtitles()).trackIndex }
    val subtitleIndex = subtitleChoice?.takeIf { it >= 0 }
    val selectedAudio = selections?.audio?.resolveOn(audioTracks)
        ?: version.effectiveAudioTrackIndex?.takeIf { it in audioTracks.indices }
    val audioIndex = when {
        audio != null || route.party != null || audioTracks.size < 2 -> null
        localPicks?.audioIndex != null -> localPicks.audioIndex
        selectedAudio != null -> selectedAudio
        else -> {
            val language = settings.value(SettingKeys.PLAYBACK_AUDIO_LANGUAGE)?.takeIf { it.isNotBlank() } ?: profile.language
            val preferred = if (language.isNullOrBlank() || LanguageOptions.isOriginalLanguage(language)) {
                // Older servers omit the resolved ordinal. Library reads bypass the content-only cache.
                val id = watchDetail.seriesId ?: playableId
                val catalog = appState.catalogRepository
                val detail = catalog.getCachedItemDetail(id, route.libraryId)
                    ?: withTimeoutOrNull(1_500) { catalog.getItemDetail(id, route.libraryId).getOrNull() }
                when (val original = detail?.originalLanguage?.trim()?.lowercase()) {
                    "cn" -> "yue"
                    "", "xx", "und", "zxx" -> null
                    else -> original
                }
            } else language
            resolvePreferredAudioTrackOrdinal(audioTracks, preferred)
        }
    }
    // Both Linux players expose Matroska audio in file order. A non-default
    // language alone needn't force an otherwise playable file through HLS.
    val context = desktopPlaybackContext(
        caps,
        selectAudio = audioIndex != null && version.container?.lowercase() in setOf("mkv", "matroska", "matroska,webm"),
        embeddedSubtitles = native,
        toneMapHdr = toneMapHdr && version.canToneMapToSdr(),
    )
    val request = PlaybackStartRequestV3(
        fileId = version.fileId,
        profileId = profile.id,
        playbackAttemptId = UUID.randomUUID().toString(),
        qualityPreference = quality,
        bandwidthCapKbps = cap,
        learnedLimit = LEARNED_LIMIT_IGNORE.takeIf { audio == null && settings.bufferingMode == BufferingQualityMode.NEVER },
        subtitleFidelityPreference = SubtitleFidelityPreference.PRESERVE,
        audioTrackId = audioIndex?.let { "file:${version.fileId}:audio:$it" },
        audioTrackIndex = audioIndex,
        subtitleTrackId = subtitleIndex?.let { "file:${version.fileId}:subtitle:$it" },
        subtitleTrackIndex = subtitleIndex,
        startPosition = resolutionStart,
        allowAlternateVersions = if (pinned) false else null,
        watchPartyPreparation = route.party?.preparation,
        progressPersistence = if (audio != null || parts != null) ProgressPersistenceV3.CLIENT else ProgressPersistenceV3.SERVER,
        clientFeatures = playbackClientFeaturesV3(context, pausedTimeout = audio == null) +
            if (audio == null) listOf(SUBRIP_SIDECAR_V1_FEATURE) else emptyList(),
        capabilities = caps,
        clientPlaybackContext = context,
    )
    // A speed test is a hint for the initial plan only. Replans may carry a
    // separate, lower estimate from the buffering controller.
    val initial = if (estimate == null) request else request.copy(
        bandwidthEstimateKbps = estimate, bandwidthEstimateSource = BANDWIDTH_ESTIMATE_SOURCE_PROBE,
    )
    val subtitleContext = watchDetail.subtitleContext(settings, profile)
    val started = startSession(appState, owner, initial, resolutionStart) { id, plan, reanchor ->
        val title = watchDetail.title.ifBlank { route.titleHint ?: "Playback" }
        // Top-level markers may describe the first part even on a later-part resume.
        val fallback = watchDetail.takeIf { parts == null }
        val markers = MarkerTimeline.resolve(
            version.markerSegments, version.intro ?: fallback?.intro, version.credits ?: fallback?.credits,
            version.recap ?: fallback?.recap, version.preview ?: fallback?.preview,
        )
        DesktopPlaybackSession(
            sessionId = id,
            owner = owner,
            seriesId = watchDetail.seriesId?.takeIf { it.isNotBlank() },
            contentId = playableId,
            episode = episode,
            selections = selections,
            audio = audio,
            streamUrl = "",
            headers = emptyMap(),
            serverUrl = owner.serverUrl.trimEnd('/'),
            title = if (episode != null) watchDetail.seriesTitle ?: route.titleHint ?: title else title,
            episodeLabels = watchDetail.episodeLabels,
            subtitle = episode?.let {
                val label = EpisodeLabel.englishText(it.season, it.episode, watchDetail.episodeLabels, watchDetail.airDate)
                "$label  ·  $title"
            },
            preferredSubtitleLanguage = subtitleContext.preferredLanguage,
            versions = versions,
            variants = watchDetail.playbackVariants,
            markersByFile = mapOf(version.fileId to markers),
            plan = plan,
            request = request,
            attemptedKeys = emptyList(),
            canReanchor = reanchor,
        )
    }
    if (started !is DesktopPlaybackResult.Ready) return started
    if (audio != null || route.party != null || subtitleChoice != null) return started

    // The server inventory includes external tracks the decoder cannot see until mounted.
    // Resolve only at launch: an explicit switch or later quality change must keep its choice.
    val current = started.session
    val tracks = current.plan.selectedTracks
    val inventory = current.plan.subtitle.inventory
    val candidates = inventory.map { row ->
        AutoSubtitleCandidate(
            selectionIndex = row.combinedIndex, language = row.language, codec = row.codec, label = row.label,
            forced = row.forced, hearingImpaired = row.hearingImpaired, unplayable = row.isUnplayableSubtitle(),
            needsBurnIn = row.delivery == "burn_in_only",
            source = when (row.source) {
                "embedded" -> AutoSubtitleSource.EMBEDDED
                "downloaded" -> AutoSubtitleSource.DOWNLOADED
                else -> AutoSubtitleSource.EXTERNAL
            },
        )
    }
    val audioLanguage = audioTracks.getOrNull(tracks.audio?.index ?: audioIndex ?: 0)?.language
    val automatic = resolveAutoSubtitle(candidates, subtitleContext.copy(audioLanguage = audioLanguage))
    val subtitle = when (automatic) {
        AutoSubtitleResolution.NoChange -> return started
        AutoSubtitleResolution.Disable -> null
        is AutoSubtitleResolution.Select -> inventory.first { it.combinedIndex == automatic.candidate.selectionIndex }
            .let { PlaybackTrackIdentityV3(it.trackId, it.combinedIndex) }
    }
    if (subtitle == tracks.subtitle) return started
    appState.trace("auto-subtitle:index=${subtitle?.index}")
    val changed = current.replan(appState, resolutionStart, tracks = tracks.copy(subtitle = subtitle))
    if (changed is DesktopPlaybackResult.Ended) appState.stopPlayback(current.sessionId, null)
    return if (changed is DesktopPlaybackResult.Failed) started else changed
}

/** A mapped 404 from sequenced progress means Silo lost the session. A
 * proxy's generic 404 must not interrupt a working decoder. */
internal fun ApiResult<*>.missingPlaybackSession() = this is ApiResult.Error && code == 404 &&
    (error == "playback_session_not_found" || error == "not_found" || detail == "Playback session not found")

// Keep the playing version and tracks. A renewal must not apply resume
// rewind or run automatic language selection a second time.
internal suspend fun DesktopPlaybackSession.renewVideo(
    app: SiloAppState,
    video: VideoEngine,
    position: Double,
): DesktopPlaybackResult {
    val tracks = withPlayingAudio(plan.selectedTracks, video)
    val auto = app.autoVideo(request.qualityPreference, request.bandwidthCapKbps, request.bandwidthEstimateKbps, managesRange)
    val start = request.copy(
        capabilities = request.capabilities.copy(maxResolution = decoderMaxHeight?.let { "${it}p" }
            ?: auto?.maxResolution(sourceVersion)),
        playbackAttemptId = UUID.randomUUID().toString(),
        fileId = sourceFileId, allowAlternateVersions = false, startPosition = position,
        audioTrackId = tracks.audio?.id, audioTrackIndex = tracks.audio?.index,
        subtitleTrackId = tracks.subtitle?.id, subtitleTrackIndex = tracks.subtitle?.index,
    )
    return startSession(app, owner, start, position) { id, replacement, reanchor ->
        copy(sessionId = id, plan = replacement, request = start, attemptedKeys = emptyList(),
            planAttemptId = UUID.randomUUID().toString(), canReanchor = reanchor)
    }
}

private suspend fun startSession(
    app: SiloAppState,
    owner: AuthScopeSnapshot,
    request: PlaybackStartRequestV3,
    position: Double,
    sessionFor: (String, PlaybackPlanV3, Boolean) -> DesktopPlaybackSession,
): DesktopPlaybackResult {
    val result = app.playbackRepository.startPlaybackV3(request, expectedMetadataOwner = owner, allowsLocalRoute = true)
    val decision = when (result) {
        is ApiResult.Success -> result.data
        is ApiResult.Error -> return result.serverEnd() ?: DesktopPlaybackResult.Failed(result.message.ifBlank { result.error })
        is ApiResult.NetworkError -> return DesktopPlaybackResult.Failed("Couldn't reach the server to start playback.")
    }
    val validation = decision.validateForMedia3()
    val plan = when (validation) {
        is PlaybackV3Validation.Playable -> validation.plan
        is PlaybackV3Validation.ReplanRequired -> validation.plan
        else -> {
            decision.sessionId?.let { app.stopPlayback(it, null) }
            return validation.failure()
        }
    }
    val session = sessionFor(requireNotNull(plan.sessionId ?: decision.sessionId), plan,
        SEEK_REANCHOR_V3_FEATURE in decision.serverFeatures)
    val started = session.resolvePlan(app, validation, position)
    if (started !is DesktopPlaybackResult.Ready) app.stopPlayback(session.sessionId, null)
    return started
}

private fun PlaybackV3Validation.failure() = DesktopPlaybackResult.Failed(
    when (this) {
        is PlaybackV3Validation.Terminal -> message.ifBlank { "Playback was refused by the server ($reason)." }
        is PlaybackV3Validation.Incompatible -> "This Silo server needs an update for playback protocol v3."
        else -> "No compatible playback plan was found."
    }
)

private suspend fun DesktopPlaybackSession.resolvePlan(
    app: SiloAppState,
    validation: PlaybackV3Validation,
    position: Double,
): DesktopPlaybackResult {
    if (sourceFileId != request.fileId && (request.allowAlternateVersions == false ||
            selections != null && versionChoices.none { it.fileId == request.fileId })) {
        return DesktopPlaybackResult.Failed("The server couldn't play the selected version.")
    }
    if (validation is PlaybackV3Validation.ReplanRequired) {
        return replan(app, position, failure = validation.reason)
    }
    if (validation !is PlaybackV3Validation.Playable) return validation.failure()
    // Silo may select another encode. The original-file claim covers every
    // range, so check the actual file again before giving it to the player.
    if (toneMapsOriginal && (sourceVersion?.canToneMapToSdr() != true ||
            plan.source.dynamicRange !in setOf("hdr10", "hdr10_plus", "hlg"))) {
        return withoutToneMapping(app, position)
    }
    val owner = app.playbackRepository.controlOwner(sessionId)?.first
        ?: return DesktopPlaybackResult.Failed("The playback session is no longer active.")
    val url = absoluteUrl(plan.stream.url)
    val headers = LinkedHashMap(plan.stream.effectiveRequestHeaders)
    if (isSameHttpOrigin(serverUrl, url)) {
        fun add(name: String, value: String?) {
            if (!value.isNullOrBlank() && headers.keys.none { it.equals(name, ignoreCase = true) }) headers[name] = value
        }
        add("Authorization", app.tokenManager.getAccessTokenForScope(owner)?.takeIf { it.isNotBlank() }?.let { "Bearer $it" })
        add("X-Profile-Id", owner.profileId)
        add("X-Profile-Token", owner.profileToken)
    }
    return DesktopPlaybackResult.Ready(copy(streamUrl = url, headers = headers))
}

private val DesktopPlaybackSession.managesRange get() =
    CLIENT_MANAGED_DYNAMIC_RANGE_V1_CLAIM in
        request.clientPlaybackContext.deliveries[DELIVERY_CLASS_ORIGINAL_HTTP]?.validatedClaims.orEmpty()

internal fun DesktopPlaybackSession.decoderHeight(app: SiloAppState, lowerHeights: List<Int>): Int? {
    val auto = app.autoVideo(request.qualityPreference, request.bandwidthCapKbps, request.bandwidthEstimateKbps, managesRange)
    val source = sourceVersion.takeUnless { request.allowAlternateVersions == false }
    return auto?.decoderHeight(source, plan.source.bitrateKbps, lowerHeights, versions)
}

internal val DesktopPlaybackSession.toneMapsOriginal get() =
    managesRange && delivery == PlaybackDelivery.ORIGINAL_HTTP && plan.source.dynamicRange != "sdr"

// An EGL startup failure must not hand VLC an original that requires the
// GPU renderer. Withdraw the claim for future quality and track changes too.
internal suspend fun DesktopPlaybackSession.withoutToneMapping(
    app: SiloAppState,
    position: Double = timeline.sourceStartSeconds,
): DesktopPlaybackResult {
    if (!managesRange) return DesktopPlaybackResult.Ready(this)
    val context = request.clientPlaybackContext
    val original = context.deliveries.getValue(DELIVERY_CLASS_ORIGINAL_HTTP)
    val sdr = original.copy(validatedClaims = original.validatedClaims - CLIENT_MANAGED_DYNAMIC_RANGE_V1_CLAIM)
    val fallback = context.copy(deliveries = context.deliveries + (DELIVERY_CLASS_ORIGINAL_HTTP to sdr))
    val next = copy(request = request.copy(clientPlaybackContext = fallback))
    return if (toneMapsOriginal) next.replan(app, position, failure = "decoder_failed") else DesktopPlaybackResult.Ready(next)
}

internal val DesktopPlaybackSession.localAudioSelection: Boolean
    get() = delivery == PlaybackDelivery.ORIGINAL_HTTP &&
        plan.selectedTracks.audio != null && CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM in
        request.clientPlaybackContext.deliveries[DELIVERY_CLASS_ORIGINAL_HTTP]?.validatedClaims.orEmpty()

// A source ordinal isn't a player track ID. Wait for the complete inventory
// and confirmation from the decoder before letting the viewer hear it.
internal suspend fun DesktopPlaybackSession.mountAudio(video: VideoEngine): Boolean {
    val index = plan.selectedTracks.audio?.index ?: return false
    val catalog = sourceVersion?.audioTracks.orEmpty()
    if (index !in catalog.indices) return false
    return withTimeoutOrNull(3_000) {
        var mounted = video.audioTracks()
        while (mounted.size < catalog.size) {
            delay(50)
            mounted = video.audioTracks()
        }
        if (mounted.size != catalog.size) return@withTimeoutOrNull false
        val id = mounted[index].id
        if (video.audioTrack() != id) video.selectAudio(id)
        while (video.audioTrack() != id) delay(50)
        true
    } == true
}

// A local language switch doesn't ask the server for a new plan. Carry the
// decoder's current choice into a later subtitle, quality or recovery request.
internal fun DesktopPlaybackSession.withPlayingAudio(
    tracks: SelectedPlaybackTracksV3,
    video: VideoEngine,
): SelectedPlaybackTracksV3 {
    if (!localAudioSelection || tracks.audio != plan.selectedTracks.audio) return tracks
    val mounted = video.audioTracks()
    if (mounted.size != sourceVersion?.audioTracks?.size) return tracks
    val selected = video.audioTrack()
    val ordinal = mounted.indexOfFirst { it.id == selected }
    if (ordinal < 0 || ordinal == tracks.audio?.index) return tracks
    return tracks.copy(audio = PlaybackTrackIdentityV3("file:$sourceFileId:audio:$ordinal", ordinal))
}

fun DesktopPlaybackSession.absoluteUrl(path: String): String =
    if (path.startsWith("http://") || path.startsWith("https://")) path else "$serverUrl/${path.trimStart('/')}"

/** Intent changes reset the failed-plan history. Recovery echoes the server's opaque keys. */
suspend fun DesktopPlaybackSession.replan(
    app: SiloAppState,
    position: Double,
    quality: String = request.qualityPreference,
    tracks: SelectedPlaybackTracksV3 = plan.selectedTracks,
    failure: String? = null,
    buffering: BufferingQualityReplan? = null,
    throughputKbps: Int? = null,
    roomOffer: Boolean = false,
    reanchor: Boolean = false,
): DesktopPlaybackResult {
    // The last pick may have reached Silo even though its reply was lost.
    // Retry that exact journal entry before sending another intent. Use the
    // acknowledged IDs for the request, without mounting the superseded pick.
    val repository = app.playbackRepository
    if (repository.hasPendingReplan(sessionId)) {
        when (val settled = repository.settlePendingReplanV3(sessionId)) {
            is ApiResult.Error -> if (settled.code != 501) return settled.serverEnd()
                ?: DesktopPlaybackResult.Failed("Couldn't confirm the previous playback change.")
            is ApiResult.NetworkError -> return DesktopPlaybackResult.Failed("Couldn't reach the server to change playback.")
            is ApiResult.Success, null -> Unit
        }
    }
    val cursor = repository.latestAcknowledgedReplan(sessionId)?.plan ?: plan
    val currentAttempt = cursor.planId == plan.planId && cursor.planAttemptKey == plan.planAttemptKey
    if (failure != null && (attemptedKeys.size >= 2 || cursor.planAttemptKey in attemptedKeys)) {
        return DesktopPlaybackResult.Failed("No compatible playback plan was found.")
    }
    val operation = when {
        reanchor -> SEEK_REANCHOR_V3_OPERATION
        failure != null -> null
        buffering != null || quality != request.qualityPreference -> QUALITY_CHANGE_V3_OPERATION
        else -> TRACK_CHANGE_V3_OPERATION
    }
    val keys = when {
        reanchor -> attemptedKeys
        failure != null -> attemptedKeys + cursor.planAttemptKey
        else -> emptyList()
    }
    // Keep the decoder limit across track changes and network recovery.
    // Dropped frames and their undo give no new evidence about the link.
    val lowerHeight = buffering?.decoderMaxHeight
    val decoderLimit = when {
        quality != PLAYBACK_QUALITY_AUTO || buffering?.restoreDecoder == true -> null
        else -> lowerHeight ?: decoderMaxHeight
    }
    val estimate = when {
        operation != QUALITY_CHANGE_V3_OPERATION || buffering?.restoreDecoder == true || lowerHeight != null ->
            request.bandwidthEstimateKbps
        else -> buffering?.bandwidthEstimateKbps
    }
    // A rung carries its advertised bitrate. Auto and Undo restore the
    // device's cap; retries keep the pair that produced the current plan.
    val baseCap = when {
        operation != QUALITY_CHANGE_V3_OPERATION || roomOffer || decoderLimit != null -> request.bandwidthCapKbps
        quality == PLAYBACK_QUALITY_AUTO -> app.viewing.bitrate
        else -> plan.availableQualities.firstOrNull { it.label == quality }
            ?.takeUnless { it.preservesSource }?.bitrateKbps?.takeIf { it > 0 }
    }
    val auto = app.autoVideo(quality, baseCap, estimate, managesRange)
    val cap = if (auto != null && lowerHeight != null && request.allowAlternateVersions != false && sourceVersion != null) {
        auto.decoderCapKbps(sourceVersion, plan.source.bitrateKbps, lowerHeight, versions)
    } else baseCap
    val file = if (operation == QUALITY_CHANGE_V3_OPERATION) versions.firstOrNull { it.fileId == request.fileId } else sourceVersion
    val caps = if (reanchor) request.capabilities else request.capabilities.copy(
        maxResolution = decoderLimit?.let { "${it}p" } ?: auto?.maxResolution(file),
    )
    val change = PlaybackReplanRequestV3(
        clientFeatures = request.clientFeatures,
        operation = operation,
        playbackAttemptId = request.playbackAttemptId,
        replanRequestId = UUID.randomUUID().toString(),
        failedPlanId = cursor.planId,
        planAttemptId = if (currentAttempt) planAttemptId else UUID.randomUUID().toString(),
        planAttemptKey = cursor.planAttemptKey,
        attemptedPlanKeys = keys,
        attemptCount = keys.size.coerceAtLeast(1),
        qualityPreference = quality,
        bandwidthCapKbps = cap,
        bandwidthEstimateKbps = estimate,
        bandwidthEstimateSource = buffering?.bandwidthEstimateSource,
        observedThroughputKbps = throughputKbps.takeIf { buffering?.bandwidthEstimateSource != null },
        learnedLimit = buffering?.learnedLimit ?: request.learnedLimit,
        positionSeconds = position,
        selectedTracks = tracks,
        failure = failure?.let { PlaybackFailureV3(it) },
        capabilities = caps,
        clientPlaybackContext = request.clientPlaybackContext,
    )
    app.trace("player-replan:session=$sessionId:operation=${operation ?: "recovery"}:quality=$quality")
    val response = repository.replanPlaybackV3(sessionId, change)
    val decision = when (response) {
        is ApiResult.Success -> response.data
        is ApiResult.Error -> return response.serverEnd()
            ?: DesktopPlaybackResult.Failed(response.message.ifBlank { "The server refused this change." })
        is ApiResult.NetworkError -> return DesktopPlaybackResult.Failed("Couldn't reach the server to change playback.")
    }
    val validated = decision.validateForMedia3()
    val replacement = when (validated) {
        is PlaybackV3Validation.Playable -> validated.plan
        is PlaybackV3Validation.ReplanRequired -> validated.plan
        else -> return validated.failure()
    }
    if (reanchor && (decision.sessionId?.let { it != sessionId } == true || !acceptsSeek(replacement))) {
        return DesktopPlaybackResult.Failed("The server changed the playback plan while seeking.")
    }
    val next = copy(plan = replacement, attemptedKeys = keys, decoderMaxHeight = decoderLimit,
        planAttemptId = if (reanchor) planAttemptId else UUID.randomUUID().toString(),
        request = request.copy(qualityPreference = quality, bandwidthCapKbps = cap, bandwidthEstimateKbps = estimate,
            capabilities = caps))
    return next.resolvePlan(app, validated, position)
}
