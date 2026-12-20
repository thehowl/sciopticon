package org.siloserver.silo.linux.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.siloserver.silo.domain.player.BufferingQualityNotice
import org.siloserver.silo.domain.player.BufferingQualityPill
import org.siloserver.silo.domain.player.BufferingQualityReplan
import org.siloserver.silo.domain.player.MarkerKind
import org.siloserver.silo.domain.player.NextUpPrompt
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.ViewingSettings
import org.siloserver.silo.linux.cast.RemotePlayer
import org.siloserver.silo.linux.cast.VideoRemote
import org.siloserver.silo.linux.input.RegisterTimedTvInput
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.platform.keepScreenAwake
import org.siloserver.silo.linux.playback.DesktopBuffering
import org.siloserver.silo.linux.playback.DesktopPlaybackResult
import org.siloserver.silo.linux.playback.DesktopPlaybackSession
import org.siloserver.silo.linux.playback.DesktopVideoEngine
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.playback.MpvVideoEngine
import org.siloserver.silo.linux.playback.PartyPlayer
import org.siloserver.silo.watchtogether.RoomPlaybackNotice
import org.siloserver.silo.watchtogether.RoomPlayerState
import org.siloserver.silo.watchtogether.RoomTransportIntent
import org.siloserver.silo.linux.playback.StreamProxy
import org.siloserver.silo.linux.playback.VideoChoices
import org.siloserver.silo.linux.playback.VideoEngine
import org.siloserver.silo.linux.playback.VideoFileChange
import org.siloserver.silo.linux.playback.VideoSizing
import org.siloserver.silo.linux.playback.VlcFrame
import org.siloserver.silo.linux.playback.atBrightness
import org.siloserver.silo.linux.playback.absoluteUrl
import org.siloserver.silo.linux.playback.downloadedSubtitle
import org.siloserver.silo.linux.playback.elapsedMs
import org.siloserver.silo.linux.playback.listenForPlaybackCommands
import org.siloserver.silo.linux.playback.localAudioSelection
import org.siloserver.silo.linux.playback.lowerPartyQuality
import org.siloserver.silo.linux.playback.mountAudio
import org.siloserver.silo.linux.playback.nextEpisode
import org.siloserver.silo.linux.playback.replan
import org.siloserver.silo.linux.playback.missingPlaybackSession
import org.siloserver.silo.linux.playback.renewVideo
import org.siloserver.silo.linux.playback.serverEnd
import org.siloserver.silo.linux.playback.startDesktopPlayback
import org.siloserver.silo.linux.playback.subtitleInfo
import org.siloserver.silo.linux.playback.toneMapsOriginal
import org.siloserver.silo.linux.playback.withoutToneMapping
import org.siloserver.silo.linux.playback.withPlayingAudio
import org.siloserver.silo.linux.playback.withServerEvent
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.ControllerIcon
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.MediaIcon
import org.siloserver.silo.linux.ui.PreviewBackdrop
import org.siloserver.silo.linux.ui.TvActionButton
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.api.DownloadProgressReceipt
import org.siloserver.silo.playback.PlaybackAction
import org.siloserver.silo.playback.ShufflePlayback
import org.siloserver.silo.playback.captureEpisodeSubtitleIntent
import org.siloserver.silo.playback.firstPlaybackPart
import org.siloserver.silo.watchtogether.RoomTransportResult
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.SelectedPlaybackTracksV3
import org.siloserver.silo.model.playback.SUBTITLE_EMBEDDED_FAILED_CLASSIFICATION
import org.siloserver.silo.model.catalog.ArtworkRef
import org.siloserver.silo.model.catalog.EpisodeCodeStyle
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.isAudiobookItemType
import org.siloserver.silo.model.catalog.seriesHeroBackdrop
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.settings.EpisodeSpoilers
import org.siloserver.silo.model.settings.SeekIntervalPair
import org.siloserver.silo.model.settings.SeekMedia
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import org.siloserver.silo.overlays.OverlayDataExtractor
import uk.co.caprica.vlcj.player.base.State
import java.awt.Dialog
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

// Use elapsed time, not input repeat counts. The linear part keeps short
// holds precise; the cubic part covers a whole title in at most 8.5 seconds.
private class SeekGesture(val action: TvAction, val origin: Long, val duration: Long) {
    val start = System.nanoTime()
    val sign = if (action == TvAction.Left || action == TvAction.SeekBack) -1 else 1
    var resume = false
    var preview by mutableStateOf<Long?>(null)

    fun position(seconds: Double): Long {
        val t = (seconds / 8.5).coerceIn(0.0, 1.0)
        val speed = if (duration > 0) min(25_000.0, duration / 16.0) else 25_000.0
        val distance = speed * seconds + duration * t * t * t
        return (origin + sign * distance.toLong()).coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

private class TapFeedback(val deltaMs: Long, val targetMs: Long)

private data class SubtitleDelay(val ms: Long, val fromPhone: Boolean)

// Keep the viewer's decision across decoder replacements. A late episode
// lookup can still open a due prompt, but never one the viewer dismissed.
private enum class NextPrompt(val visible: Boolean = false) {
    Waiting, Due, Early(true), Manual(true), Browsing(true), Dismissed
}

private class SpeedHold {
    var active by mutableStateOf(false)
}

@Composable
internal fun PlayerScreen(
    appState: SiloAppState,
    route: AppRoute.Player,
    playerWindow: Window?,
    remote: VideoRemote? = null,
    listening: ListeningState = remember { ListeningState(appState) },
) {
    var request by remember { mutableStateOf(route) }
    var attempt by remember { mutableStateOf(0) }
    var replacement by remember { mutableStateOf(route.phoneLaunch?.prepared) }
    var paused by remember { mutableStateOf(false) }
    val starts = remember { mutableIntStateOf(route.automaticStarts) }
    val finishedEpisode = remember { mutableStateOf(false) }
    val prompt = remember { mutableStateOf(NextPrompt.Waiting) }
    val canRenew = remember(request) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val buffering = remember { DesktopBuffering(appState, scope) }
    val sync = remember { PlayerSubtitleSync(appState, scope) }
    val sizing = remember { mutableStateOf(appState.viewing.videoSizing) }
    val subtitleDelay = remember { mutableStateOf<SubtitleDelay?>(null) }
    // Keep the last VLC frame on screen across a paused track/quality change.
    val frame = remember { VlcFrame() }
    DisposableEffect(frame) { onDispose { frame.bitmap.close() } }
    var useNative by remember { mutableStateOf(playerWindow != null) }
    // The replacement decoder opens during the same wait. Keep both
    // spinner deadlines outside the decoder's composition.
    val loading = remember(attempt) { mutableStateOf(true) }
    val changing = remember(attempt) { mutableStateOf(false) }
    val spinner = rememberPlayerSpinner(loading.value || changing.value || buffering.waiting)
    // A replacement plan keeps its session; Replay starts a new one.
    key(attempt) {
        PlayerAttempt(
            appState, request, replacement, paused, playerWindow.takeIf { useNative }, listening, starts, canRenew, frame, remote,
            buffering, sizing, subtitleDelay, sync, finishedEpisode, prompt, loading, changing, spinner,
            fallback = { session ->
                useNative = false
                replacement = session
                attempt++
            },
            remount = { session, startPaused, next ->
                request = next
                replacement = session
                paused = startPaused
                attempt++
            },
            restart = { next, hold ->
                finishedEpisode.value = false
                prompt.value = NextPrompt.Waiting
                starts.intValue = next.automaticStarts
                request = next
                replacement = null
                paused = hold
                attempt++
            },
        )
    }
}

private data class Upcoming(
    val contentId: String,
    val label: String,
    val title: String,
    val runtime: Int,
    val overview: String?,
    val image: ArtworkRef?,
    val unwatched: Boolean,
    val episodeStill: Boolean?,
    val episode: EpisodeLocation? = null,
)

private fun ShufflePlayback.upcoming(contentId: String) = nextPickAfter(contentId)?.let {
    val label = if (it.isEpisode) {
        val code = EpisodeLabel.englishText(it.seasonNumber, it.episodeNumber, it.episodeLabels, it.airDate, EpisodeCodeStyle.Spaced)
        "${it.seriesTitle.orEmpty()}   $code   ${it.title}"
    } else it.title
    Upcoming(it.contentId, label, it.title, it.runtimeMinutes,
        it.overview?.trim()?.takeIf(String::isNotEmpty)?.markTranslation(it.machineTranslatedFields),
        it.stillUrl.artworkRef(it.stillThumbhash),
        it.isUnwatched, it.stillIsEpisodeStill)
}

@Composable
private fun PlayerAttempt(
    appState: SiloAppState,
    route: AppRoute.Player,
    replacement: DesktopPlaybackSession?,
    startPaused: Boolean,
    playerWindow: Window?,
    listening: ListeningState,
    starts: MutableIntState,
    canRenew: MutableState<Boolean>,
    frame: VlcFrame,
    remote: VideoRemote?,
    buffering: DesktopBuffering,
    sizing: MutableState<VideoSizing>,
    subtitleDelay: MutableState<SubtitleDelay?>,
    sync: PlayerSubtitleSync,
    finishedEpisode: MutableState<Boolean>,
    prompt: MutableState<NextPrompt>,
    loadingState: MutableState<Boolean>,
    changingState: MutableState<Boolean>,
    spinner: Boolean,
    fallback: (DesktopPlaybackSession) -> Unit,
    remount: (DesktopPlaybackSession, Boolean, AppRoute.Player) -> Unit,
    restart: (AppRoute.Player, Boolean) -> Unit,
) {
    val engine = remember {
        val style = appState.viewing.appearance.atBrightness(appState.viewing.brightness.sdr)
        val native = playerWindow?.let { runCatching { MpvVideoEngine(it, style) }.getOrNull() }
        native ?: runCatching {
            DesktopVideoEngine(hasRetainedFrame = replacement != null && frame.bitmap.width > 0, style = style)
        }.getOrNull()
    }
    var activeSession by remember { mutableStateOf(replacement) }
    var proxy by remember { mutableStateOf<StreamProxy?>(null) }
    var loading by loadingState
    LaunchedEffect(loading, sizing.value) {
        if (!loading) (engine as? MpvVideoEngine)?.setSizing(sizing.value)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var stopped by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0L) }
    // A paused decoder can land on an adjacent keyframe. Keep the requested
    // time for the HUD and the next tap until the decoder starts moving again.
    var pausedSeek by remember { mutableStateOf(startPaused && route.party == null) }
    fun subtitleDelayMs() = subtitleDelay.value?.ms ?: appState.viewing.subtitleDelayMs
    var subtitleOrigin by remember { mutableStateOf(0L) }
    var subtitleUrl by remember { mutableStateOf<String?>(null) }
    var durationMs by remember { mutableStateOf(0L) }
    var bufferedMs by remember { mutableStateOf<LongRange?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    val shuffle = route.shuffle
    var automaticStarts by starts
    var sleepExpired by remember { mutableStateOf(false) }
    fun viewerActive() {
        automaticStarts = 0
        sleepExpired = false
    }
    var shuffling by remember { mutableStateOf(false) }
    var next by remember { mutableStateOf<Upcoming?>(null) }
    var upNext by prompt
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsTick by remember { mutableStateOf(0) }
    var gesture by remember { mutableStateOf<SeekGesture?>(null) }
    var speedHold by remember { mutableStateOf<SpeedHold?>(null) }
    fun videoSpeed() = if (speedHold?.active == true) 2.0 else remote?.speed ?: 1.0
    var tapFeedback by remember { mutableStateOf<TapFeedback?>(null) }
    LaunchedEffect(tapFeedback) {
        val current = tapFeedback ?: return@LaunchedEffect
        delay(1_200)
        if (tapFeedback === current) tapFeedback = null
    }

    val scope = rememberCoroutineScope()
    var partyMenu by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var subtitleNotice by remember { mutableStateOf<String?>(null) }
    val recovery = buffering.controller
    val pill by recovery.pill.collectAsState()

    fun seekSource(targetMs: Long): Long {
        val timeline = activeSession?.timeline ?: return positionMs
        val offsetMs = (timeline.timelineOffsetSeconds * 1000).toLong()
        val low = maxOf(0L, offsetMs, ((timeline.seekWindowStartSeconds ?: 0.0) * 1000).toLong())
        val high = timeline.seekWindowEndSeconds?.let { (it * 1000).toLong() }
            ?: durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = targetMs.coerceIn(low, high.coerceAtLeast(low))
        buffering.seek()
        bufferedMs = null
        engine?.seekTo(target - offsetMs)
        pausedSeek = !isPlaying && route.party == null
        appState.trace("player-seek:position_ms=$target")
        return target
    }

    val party = remember {
        if (route.party != null && engine != null) PartyPlayer(appState, route.party, engine, scope) { seekSource(it) }
        else null
    }
    val binding = party?.binding
    val soloVideo = party == null && activeSession?.audio == null
    val offered = binding?.offerLowerQuality?.collectAsState()?.value == true
    var declined by remember(offered) { mutableStateOf(false) }
    val lower = remember(offered, declined, activeSession) {
        if (offered && !declined) activeSession?.lowerPartyQuality() else null
    }
    LaunchedEffect(binding) {
        binding?.notices?.collect {
            notice = when (it) {
                is RoomPlaybackNotice.Denied -> "Only the host can do this now."
                RoomPlaybackNotice.Reconnecting -> "Reconnecting to Watch Party…"
                RoomPlaybackNotice.ClockUnavailable -> "Waiting for the server clock…"
                RoomPlaybackNotice.Undelivered -> "Couldn't send playback request."
            }
        }
    }
    LaunchedEffect(notice) {
        if (notice != null) { delay(3_500); notice = null }
    }
    LaunchedEffect(subtitleNotice) {
        if (subtitleNotice != null) { delay(10_000); subtitleNotice = null }
    }

    // Session samples always use decoder time. For a multipart title Silo
    // leaves resume persistence to the client that knows all the offsets.
    fun saveItemPosition(): Job? {
        val session = activeSession ?: return null
        val duration = session.audio?.timeline?.totalSeconds ?: session.videoParts?.durationMs?.div(1000.0) ?: return null
        val part = session.videoParts?.current
        val global = if (part != null) {
            (if (ended) part.endMs else (positionMs + part.offsetMs).coerceAtMost(part.endMs)) / 1000.0
        } else {
            val audio = session.audio ?: return null
            audio.timeline.globalTimeFor(positionMs / 1000.0, audio.track)
        }
        if (global <= 0 || duration <= 0) return null
        val at = Instant.now()
        return appState.scope.launch {
            val result = appState.personalApi.syncDownloadProgress(
                session.owner, session.contentId, global, duration, at.toString(),
            )
            val saved = result is ApiResult.Success && result.data == DownloadProgressReceipt.ACCEPTED
            val kind = if (part == null) "book" else "video"
            appState.trace("$kind-position:global_ms=${(global * 1000).toLong()}:saved=$saved")
        }
    }

    fun stopSession() {
        val session = activeSession ?: return
        if (stopped) return
        stopped = true
        val finalPosition = if (loading || party?.preparing == true) null else positionMs / 1000.0
        appState.stopPlayback(session.sessionId, finalPosition, if (loading) null else saveItemPosition(), buffering.stop())
    }

    fun fail(message: String) {
        remote?.available = false
        engine?.pause()
        stopSession()
        error = message
        loading = false
        appState.trace("player-failed:$message")
    }

    fun showControls() {
        tapFeedback = null
        controlsVisible = true
        controlsTick++
    }

    val playerRoute = remember { appState.route }
    // The series selection survives decoder changes. Only sequential Up Next
    // supplies a successor; a shuffle pick never changes where we return.
    fun rememberEpisode(finished: Boolean = false) {
        val current = activeSession ?: return
        val episode = current.episode ?: return
        if (party != null || appState.route !== playerRoute) return
        if (finished && current.nextPartId == null) finishedEpisode.value = true
        appState.rememberPlayingEpisode(episode, next?.episode?.takeIf { finishedEpisode.value })
    }

    fun leavePlayback(message: String?) {
        // A sample may finish after Back, a remount or an automatic episode change.
        if (stopped || appState.route !== playerRoute) return
        remote?.available = false
        engine?.pause()
        stopSession()
        if (party != null) appState.parties.session.depart()
        appState.back()
        appState.playbackNotice = message
    }

    fun serverEnded(end: DesktopPlaybackResult.Ended) {
        appState.trace("player-server-end:${end.code}")
        leavePlayback(end.notice)
    }

    var changing by changingState
    var options by remember { mutableStateOf(false) }
    var resumeAfterMenu by remember { mutableStateOf(false) }
    var pauseAfterRestart by remember { mutableStateOf<Boolean?>(null) }
    var seekingPart by remember { mutableStateOf(false) }

    fun changeFile(current: DesktopPlaybackSession, fileId: Int, localMs: Long, betweenParts: Boolean): AppRoute.Player {
        // A temporary decoder reduction belongs to the old file.
        val cap = if (current.decoderMaxHeight != null) appState.viewing.bitrate else current.request.bandwidthCapKbps
        val change = VideoFileChange(current.sourceFileId, betweenParts, current.request.qualityPreference, cap)
        return route.copy(contentId = current.contentId, typeHint = null, fileId = fileId, startPosition = localMs / 1000.0,
            automaticStarts = automaticStarts, versionTracks = null, selections = current.selections, fileChange = change,
            phoneLaunch = null)
    }

    // Keep the mounted decoder until the new session has a playable plan.
    fun replaceSession(current: DesktopPlaybackSession, video: VideoEngine, fileId: Int? = null, partMs: Long? = null) {
        if (changing || stopped || !soloVideo) return
        val start = partMs ?: positionMs
        val pick = fileId?.let {
            if (it == current.sourceFileId || partMs == null && current.versionChoices.none { file -> file.fileId == it }) return
            recovery.onQualityPickSent()
            changeFile(current, it, start, betweenParts = partMs != null)
        }
        changing = true
        seekingPart = partMs != null
        pauseAfterRestart = !isPlaying && !resumeAfterMenu
        resumeAfterMenu = false
        if (isPlaying) video.pause()
        if (pick == null) appState.trace("player-renew:position_ms=$start")
        else if (partMs != null) appState.trace("player-seek-part:file=$fileId:position_ms=$start")
        else appState.trace("player-version:file=$fileId:position_ms=$start")
        // A start may finish after Back. Keep ownership of its reply so we
        // can stop the new session without reopening the player.
        appState.scope.launch {
            val next = if (pick == null) current.renewVideo(appState, video, start / 1000.0)
                else startDesktopPlayback(appState, pick, video is MpvVideoEngine)
            if (stopped || appState.route !== playerRoute) {
                if (next is DesktopPlaybackResult.Ready) appState.stopPlayback(next.session.sessionId, null)
                return@launch
            }
            val hold = pauseAfterRestart == true
            pauseAfterRestart = null
            when (next) {
                is DesktopPlaybackResult.Ready -> {
                    stopSession()
                    if (pick != null) recovery.onViewerQualityChange()
                    remount(next.session, hold, pick ?: route)
                }
                is DesktopPlaybackResult.Ended -> serverEnded(next)
                is DesktopPlaybackResult.Failed -> {
                    changing = false
                    seekingPart = false
                    options = false
                    if (!hold) video.resume()
                    if (pick != null) {
                        recovery.onQualityPickRefused()
                        notice = if (partMs == null) "Couldn't switch versions. Keeping the current video."
                            else "Couldn't seek to that part. Keeping the current video."
                    } else notice = "Couldn't reconnect. Progress may not be saved."
                }
            }
        }
    }

    suspend fun report(session: DesktopPlaybackSession, seconds: Double, paused: Boolean) {
        val result = appState.playbackRepository.updateProgress(session.sessionId, seconds, paused)
        val current = activeSession ?: return
        if (stopped || appState.route !== playerRoute || current.sessionId != session.sessionId) return
        result.serverEnd()?.let { return serverEnded(it) }
        if (result is ApiResult.Success && pauseAfterRestart == null) canRenew.value = true
        if (!result.missingPlaybackSession() || !canRenew.value || !soloVideo || engine == null ||
            changing || options || gesture != null || ended || loading || shuffling || upNext.visible
        ) return
        // Renew once until a sample succeeds, even if the new session also gets 404s.
        canRenew.value = false
        replaceSession(current, engine)
    }

    fun sendSample() {
        val session = activeSession ?: return
        val seconds = positionMs / 1000.0
        val paused = !isPlaying
        saveItemPosition()
        appState.scope.launch { report(session, seconds, paused) }
    }

    fun togglePlayback() {
        val video = engine ?: return
        showControls()
        if (binding != null) {
            party.toggle()
            return
        }
        if (isPlaying) {
            video.pause()
            isPlaying = false
            appState.trace("player-pause:position_ms=$positionMs")
        } else {
            video.resume()
            isPlaying = true
            appState.trace("player-play:position_ms=$positionMs")
        }
        sendSample()
    }

    val viewing = appState.viewing
    val profileTiming = viewing.profileSubtitles && viewing.profileTimingSupported
    LaunchedEffect(profileTiming) {
        // Opting in removes the device delay only after Silo confirms the
        // change. An approved phone's temporary adjustment stays in effect.
        if (profileTiming && !loading && !stopped && subtitleDelay.value?.fromPhone != true) {
            subtitleDelay.value = null
            engine?.setSubtitleDelay(subtitleOrigin + viewing.subtitleDelayMs)
        }
    }
    val autoplay = viewing.autoplay
    fun automaticNextUp() = shuffle != null || viewing.showNextUp

    fun openOptions() {
        resumeAfterMenu = isPlaying && party == null
        if (resumeAfterMenu) togglePlayback()
        options = true
    }

    fun closeOptions() {
        options = false
        if (resumeAfterMenu && !isPlaying) togglePlayback() else showControls()
        resumeAfterMenu = false
    }

    fun subtitleUnavailable() {
        appState.trace("player-subtitle:kept")
        notice = "Couldn't load those subtitles."
    }

    // Keep a working decoder until Silo has found a fallback. A refused
    // caption mustn't stop the movie or resume a paused frame.
    suspend fun retryEmbedded(next: DesktopPlaybackSession, paused: Boolean): Boolean {
        appState.trace("player-subtitle:selection-failed")
        val retry = next.replan(appState, positionMs / 1000.0, failure = SUBTITLE_EMBEDDED_FAILED_CLASSIFICATION)
        if (stopped) return true
        when (retry) {
            is DesktopPlaybackResult.Ended -> serverEnded(retry)
            is DesktopPlaybackResult.Ready -> {
                stopped = true
                remount(retry.session, paused, route)
            }
            is DesktopPlaybackResult.Failed -> return false
        }
        return true
    }

    fun replacePlan(
        session: DesktopPlaybackSession,
        quality: String,
        tracks: SelectedPlaybackTracksV3,
        failure: String? = null,
        refresh: Boolean = false,
        adjustment: BufferingQualityReplan? = null,
        roomOffer: Boolean = false,
        seekMs: Long? = null,
        serverCommand: Boolean = false,
    ) {
        if (changing || stopped) return
        val pick = session.request.qualityPreference != quality && adjustment == null
        if (seekMs == null && !refresh && failure == null && adjustment == null && !pick && tracks == session.plan.selectedTracks) {
            closeOptions()
            return
        }
        if (pick) recovery.onQualityPickSent()
        options = false
        changing = true
        val selected = if (loading || engine == null) tracks else session.withPlayingAudio(tracks, engine)
        val subtitleChange = !loading && engine != null && party == null && !pick && !refresh &&
            failure == null && adjustment == null && seekMs == null && tracks.audio == session.plan.selectedTracks.audio &&
            selected.subtitle != session.plan.selectedTracks.subtitle
        scope.launch {
            val result = session.replan(appState, (seekMs ?: positionMs) / 1000.0, quality, selected, failure, adjustment,
                buffering.throughput(), roomOffer, reanchor = seekMs != null)
            if (stopped) return@launch
            when (result) {
                is DesktopPlaybackResult.Ended -> serverEnded(result)
                is DesktopPlaybackResult.Ready -> {
                    val next = result.session
                    val paused = !loading && failure == null && !resumeAfterMenu && !isPlaying
                    if (subtitleChange && !serverCommand) {
                        session.selections?.subtitle = captureEpisodeSubtitleIntent(
                            selected.subtitle?.index ?: -1, session.plan.subtitle.inventory.map { it.subtitleInfo() },
                        )
                    }
                    val adopted = if (subtitleChange && engine is MpvVideoEngine) session.withSubtitleChange(next, selected.audio) else null
                    if (adopted != null && engine is MpvVideoEngine) {
                        val applied = engine.selectEmbedded(adopted.plan.subtitle.embedded, subtitleDelayMs())
                        if (stopped) return@launch
                        if (applied) {
                            // This is still the same decoder, relay and buffering measurement.
                            activeSession = adopted
                            val tracks = adopted.plan.selectedTracks
                            appState.trace("selected-tracks:audio=${tracks.audio?.index}:subtitle=${tracks.subtitle?.index}")
                            appState.trace("player-subtitle-switched:index=${tracks.subtitle?.index}" +
                                ":decoder=${engine.subtitleTrack()}:position_ms=$positionMs")
                        } else {
                            if (retryEmbedded(next, paused)) return@launch
                            val restored = engine.selectEmbedded(session.plan.subtitle.embedded, subtitleDelayMs())
                            if (!restored) engine.selectSubtitle(-1)
                            activeSession = adopted.restoreSubtitles(if (restored) session else null)
                            subtitleUnavailable()
                        }
                        changing = false
                        closeOptions()
                        return@launch
                    }
                    buffering.adapting = adjustment != null
                    stopped = true // The replacement owns the session from here.
                    remount(next, paused, route)
                }
                is DesktopPlaybackResult.Failed -> {
                    changing = false
                    if (subtitleChange || refresh) {
                        subtitleUnavailable()
                        closeOptions()
                    } else if (seekMs != null) {
                        notice = "Couldn't seek there. Keeping the current stream."
                        closeOptions()
                    } else if (adjustment != null || roomOffer) {
                        if (roomOffer) appState.trace("party-quality:kept")
                        if (adjustment != null) recovery.onReplanFailed()
                        notice = "Couldn't change quality. Keeping the current stream."
                    } else fail(result.message)
                }
            }
        }
    }

    fun seekBy(deltaMs: Long, tap: Boolean = false) {
        val active = activeSession ?: return
        val shortSkip = tap && soloVideo
        val previous = tapFeedback?.deltaMs ?: 0L
        if (!shortSkip || controlsVisible) showControls()
        if (binding != null) {
            val origin = binding.relativeSeekOrigin(positionMs / 1000.0)
            val target = (origin + deltaMs / 1000.0).coerceIn(0.0, durationMs / 1000.0)
            appState.trace("party-seek:${binding.requestSeek(target)}")
            return
        }
        val audio = active.audio
        if (audio != null) {
            val global = (audio.offsetMs + positionMs + deltaMs).coerceIn(0, audio.durationMs)
            if (audio.timeline.trackIndexAt(global / 1000.0) != audio.track.index) {
                restart(route.copy(fileId = null, startPosition = global / 1000.0), !isPlaying && !resumeAfterMenu)
                return
            }
        }
        val target = active.videoParts?.let { parts ->
            val global = (active.itemOffsetMs + positionMs + deltaMs).coerceIn(0, parts.durationMs - 1)
            val part = parts.at(global)
            val local = part.localMs(global)
            if (part != parts.current) {
                if (engine != null) replaceSession(active, engine, part.file.fileId, local)
                return
            }
            local
        } ?: (positionMs + deltaMs).coerceIn(0L, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (active.needsNewPlaylist(target / 1000.0, engine)) {
            if (!controlsVisible) showControls()
            if (!active.canReanchor) {
                closeOptions()
                notice = "This server can't seek outside the current stream."
                return
            }
            replacePlan(active, active.request.qualityPreference, active.plan.selectedTracks, seekMs = target)
            return
        }
        val from = positionMs
        positionMs = seekSource(target)
        if (shortSkip) {
            val moved = positionMs - from
            val prior = if ((previous < 0) == (deltaMs < 0)) previous else 0L
            tapFeedback = TapFeedback(prior + moved, positionMs + active.itemOffsetMs)
        }
        sendSample()
    }

    LaunchedEffect(activeSession?.sessionId, loading, stopped) {
        val current = activeSession ?: return@LaunchedEffect
        if (loading || stopped || current.audio != null || engine == null) return@LaunchedEffect
        fun command(action: PlaybackAction): Boolean {
            if (stopped || appState.route !== playerRoute) return false
            if (action is PlaybackAction.ShowMessage) {
                notice = action.message
                appState.trace("playback-control:message")
                return true
            }
            if (changing || gesture != null || shuffling) return false
            when (action) {
                PlaybackAction.Pause, PlaybackAction.Unpause, PlaybackAction.TogglePlayPause -> {
                    val pause = if (action == PlaybackAction.TogglePlayPause) isPlaying else action == PlaybackAction.Pause
                    if (binding != null) return binding.requestPlayPause(pause) == RoomTransportResult.Sent
                    if (options && !pause) return false
                    resumeAfterMenu = false
                    if (pause == isPlaying) togglePlayback()
                }
                is PlaybackAction.SeekTo -> {
                    if (action.positionSeconds < 0) return false
                    if (binding != null) return binding.requestSeek(action.positionSeconds) == RoomTransportResult.Sent
                    seekBy((action.positionSeconds * 1000).toLong() - positionMs)
                }
                is PlaybackAction.SetAudioTrack, is PlaybackAction.SetSubtitleTrack -> {
                    val session = activeSession ?: return false
                    // A server command changes only the active stream.
                    val choices = VideoChoices(session, engine, selections = null)
                    val selection = if (action is PlaybackAction.SetAudioTrack) {
                        choices.selectAudio(choices.audio.getOrNull(action.index) ?: return false)
                    } else {
                        val index = (action as PlaybackAction.SetSubtitleTrack).index
                        val track = when {
                            index == -1 -> null
                            choices.inventory.isEmpty() -> choices.subtitles.getOrNull(index) ?: return false
                            else -> choices.subtitles.firstOrNull { it.source?.index == index } ?: return false
                        }
                        choices.selectSubtitle(track)
                    }
                    if (selection != null && selection != choices.tracks) {
                        replacePlan(session, choices.quality, selection, serverCommand = true)
                    }
                }
                PlaybackAction.Ignore -> Unit
                else -> return false
            }
            return true
        }
        listenForPlaybackCommands(appState, current.sessionId, ::leavePlayback, ::command) { event ->
            val session = activeSession ?: return@listenForPlaybackCommands
            if (!stopped && !changing) activeSession = session.withServerEvent(event, sync.controller.takeIf { soloVideo }) {
                replacePlan(session, session.request.qualityPreference, session.plan.selectedTracks, refresh = true)
            }
        }
    }

    val marker = skipPrompt(
        appState, activeSession, party != null, positionMs,
        running = isPlaying && !loading && !changing && !options && !upNext.visible && gesture == null,
        controlsVisible = controlsVisible && gesture == null,
    ) { seekBy((it * 1000).toLong() - positionMs) }

    val obscured = marker != null || options || upNext.visible || gesture != null || loading || changing
    val focused by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    val offer = lower?.takeUnless { !focused || obscured || controlsVisible || partyMenu || ended || error != null }
    LaunchedEffect(offer) { if (offer != null) appState.trace("party-quality-offer:${offer.id}") }
    LaunchedEffect(obscured, focused, viewing.bufferingMode) {
        recovery.setMode(viewing.bufferingMode)
        recovery.setOtherPillVisible(obscured)
        recovery.setViewHidden(!focused)
    }
    LaunchedEffect(pill::class) {
        if (pill.isVisible) appState.trace("buffering-offer:${pill::class.simpleName}")
    }
    // Loading, replacing a stream or briefly pausing to seek still counts
    // as watching. A genuine pause while hidden starts the profile timer.
    val usingProfile = isPlaying || resumeAfterMenu || gesture?.resume == true || (loading && !startPaused) || changing
    LaunchedEffect(usingProfile) { appState.startup.playback(usingProfile) }
    DisposableEffect(Unit) {
        buffering.replan = { change ->
            val session = activeSession
            if (session == null || stopped || changing) recovery.onReplanFailed()
            else replacePlan(session, change.qualityPreference, session.plan.selectedTracks, adjustment = change)
        }
        buffering.notice = {
            notice = when (it) {
                BufferingQualityNotice.LOWERED -> "Quality lowered"
                BufferingQualityNotice.CANT_LOWER -> "No lower quality is available"
            }
        }
        onDispose {
            appState.startup.playback(false)
            binding?.dispose()
            stopSession()
            proxy?.close()
            engine?.close()
        }
    }

    LaunchedEffect(Unit) {
        val video = engine
        if (video == null) {
            fail("No video player could start. Use the full Sciopticon bundle in fullscreen on Gaming Mode or a composited desktop.")
            return@LaunchedEffect
        }
        appState.awaitPlaybackStop()
        val result = when {
            replacement == null -> startDesktopPlayback(appState, route, video is MpvVideoEngine)
            video is MpvVideoEngine -> DesktopPlaybackResult.Ready(replacement)
            else -> replacement.withoutToneMapping(appState)
        }
        val session = when (result) {
            is DesktopPlaybackResult.Ended -> return@LaunchedEffect serverEnded(result)
            is DesktopPlaybackResult.Failed -> return@LaunchedEffect fail(result.message)
            is DesktopPlaybackResult.Ready -> result.session
        }
        activeSession = session
        val relay = runCatching {
            StreamProxy(session.streamUrl, session.headers,
                originalVideo = session.audio == null && session.delivery == PlaybackDelivery.ORIGINAL_HTTP)
        }.getOrNull()
        if (relay == null) {
            fail("Couldn't open the local stream relay.")
            return@LaunchedEffect
        }
        proxy = relay
        buffering.adopt(session, relay, party != null)
        val timeline = session.timeline
        val offsetMs = (timeline.timelineOffsetSeconds * 1000).toLong()
        val startMs = (timeline.playerStartSeconds * 1000).toLong()
        positionMs = (startMs + offsetMs).coerceAtLeast(0)
        durationMs = ((session.durationSeconds ?: 0.0) * 1000).toLong()
        // A compositor can be present without working EGL. Try VLC once,
        // keeping the server session, its timeline and the initial pause state.
        fun failedToStart(message: String) {
            if (video is MpvVideoEngine) {
                stopped = true
                appState.trace("video-fallback:vlc")
                fallback(session)
            } else fail(message)
        }
        val confirmTracks = session.localAudioSelection || session.plan.subtitle.embedded != null
        if (video is DesktopVideoEngine && session.audio == null) {
            // The retained picture may have the wrong server-rendered caption.
            video.refreshBurnedSubtitles = startPaused && (session.burnedIn || frame.burnedIn)
            frame.burnedIn = session.burnedIn
        }
        if (!video.play(relay.streamUrl, timeline.playerStartSeconds, audioOnly = session.audio != null, hls = session.hls,
                startPaused = startPaused || party != null || confirmTracks)) {
            failedToStart("Couldn't open the stream.")
            return@LaunchedEffect
        }
        val startedAt = System.nanoTime()
        var previous: State? = null
        var previousAudio: Int? = null
        while (isActive) {
            val state = video.state()
            if (error != null) return@LaunchedEffect
            if (changing) { delay(100); continue }
            if (state == State.ERROR || (!loading && state == State.STOPPED && previous == State.STOPPED)) {
                if (loading && video is MpvVideoEngine) {
                    failedToStart("Couldn't initialize mpv.")
                } else {
                    val current = activeSession ?: return@LaunchedEffect
                    replacePlan(current, current.request.qualityPreference, current.plan.selectedTracks, "decoder_failed")
                }
                return@LaunchedEffect
            }
            if (state != State.ENDED) {
                buffering.sample(state, video, monitorFrames = focused && videoSpeed() == 1.0)
            }
            if (changing) continue
            if (loading && System.nanoTime() - startedAt > 30_000_000_000L) {
                val timeout = { failedToStart("Timed out waiting for video.") }
                if (!recovery.onStartDeadlineMissed(timeout)) timeout()
                return@LaunchedEffect
            }
            if (state == State.ENDED && loading) {
                failedToStart("Playback ended before any video was shown.")
                return@LaunchedEffect
            }
            if (state == State.ENDED) {
                isPlaying = false
                ended = true
                loading = false
                if (durationMs > 0) positionMs = durationMs
                party?.sample(session.sessionId, positionMs, durationMs, false, RoomPlayerState.Ended)
                stopSession()
                session.audio?.next?.let { track ->
                    restart(route.copy(fileId = null, startPosition = track.startOffsetSeconds), false)
                    return@LaunchedEffect
                }
                session.nextPartId?.let { file ->
                    restart(changeFile(session, file, 0, betweenParts = true), false)
                    return@LaunchedEffect
                }
                remote?.available = false
                rememberEpisode(finished = true)
                appState.trace("player-ended:session=${session.sessionId}:position_ms=$positionMs")
                if (party == null && session.episode != null && !automaticNextUp()) appState.back()
                return@LaunchedEffect
            }
            if (state == State.PLAYING || state == State.PAUSED) {
                if (loading && video.ready) {
                    if (session.localAudioSelection && !session.mountAudio(video)) {
                        appState.trace("player-audio:selection-failed")
                        replacePlan(session, session.request.qualityPreference, session.plan.selectedTracks,
                            failure = "audio_track_selection_failed")
                        return@LaunchedEffect
                    }
                    val embedded = session.plan.subtitle.embedded
                    if (embedded != null && (video !is MpvVideoEngine || !video.selectEmbedded(embedded, subtitleDelayMs()))) {
                        if (stopped || retryEmbedded(session, startPaused)) return@LaunchedEffect
                        activeSession = session.restoreSubtitles(null)
                        subtitleUnavailable()
                    }
                    val mounted = activeSession ?: return@LaunchedEffect
                    val subtitle = mounted.plan.subtitle
                    appState.trace("video-engine:${video.name}:decoder=${video.decoder()}")
                    if (session.toneMapsOriginal) appState.trace("tone-map:mpv:${session.plan.source.dynamicRange}")
                    loading = false
                    if (session.audio == null) {
                        appState.lastVideoDecoder = listOf(video.name, video.decoder()).distinct().joinToString(" · ")
                        remote?.restore(video)
                        remote?.available = true
                    }
                    if (session.localAudioSelection) {
                        appState.trace("player-audio:confirmed=${session.plan.selectedTracks.audio?.index}")
                    } else if (session.delivery == PlaybackDelivery.ORIGINAL_HTTP) {
                        session.plan.selectedTracks.audio?.index?.let { index ->
                            video.audioTracks().getOrNull(index)?.let { video.selectAudio(it.id) }
                        }
                    }
                    if (session.selections?.audioOff == true) video.selectAudio(-1)
                    val tracks = mounted.plan.selectedTracks
                    appState.trace("selected-tracks:audio=${tracks.audio?.index}:subtitle=${tracks.subtitle?.index}")
                    when {
                        subtitle.artifact != null -> {
                            val artifact = requireNotNull(subtitle.artifact)
                            val source = session.absoluteUrl(artifact.url).toHttpUrl()
                            val shift = artifact.timingOriginSeconds - timeline.timelineOffsetSeconds
                            // VLC reads WebVTT against playlist time but draws it against
                            // the original packet timestamps retained by Silo's HLS remux.
                            // Give the demuxer local cues and restore the origin at display.
                            val originalSrt = source.encodedPath.endsWith(".srt") && source.queryParameter("original") == "1"
                            val vlcHls = video is DesktopVideoEngine && session.hls &&
                                (source.encodedPath.endsWith(".vtt") || originalSrt)
                            val shifted = vlcHls && shift != 0.0
                            val url = if (shifted) source.newBuilder().apply {
                                // Only Silo's WebVTT representation accepts timestamp_offset.
                                // Preserve the file and track pins when requesting it.
                                if (originalSrt) {
                                    encodedPath(source.encodedPath.removeSuffix(".srt") + ".vtt")
                                    removeAllQueryParameters("original")
                                }
                                setQueryParameter("timestamp_offset", shift.toString())
                            }.build() else source
                            subtitleOrigin = if (vlcHls) offsetMs else (shift * 1000).toLong()
                            val format = if (shifted) "vtt" else artifact.format
                            appState.trace("subtitle-artifact:format=$format:shifted=$shifted")
                            val localUrl = relay.subtitleUrl(url.toString())
                            subtitleUrl = localUrl
                            if (!video.addSubtitle(localUrl, subtitleOrigin + subtitleDelayMs())) {
                                appState.trace("subtitle-mount-failed")
                            }
                        }
                        subtitle.embedded != null -> Unit // Confirmed before exposing the player.
                        subtitle.hlsRendition != null -> {
                            val index = session.plan.selectedTracks.subtitle?.index ?: 0
                            val embedded = subtitle.inventory.filter { it.source == "embedded" }
                            val ordinal = embedded.indexOfFirst { it.combinedIndex == index }.coerceAtLeast(0)
                            video.subtitleTracks().getOrNull(ordinal)?.let { video.selectSubtitle(it.id) }
                            video.setSubtitleDelay(subtitleDelayMs())
                        }
                        else -> video.selectSubtitle(-1)
                    }
                    session.audio?.let { audio ->
                        appState.trace("audio-ready:part=${audio.track.index + 1}:chapters=${audio.timeline.chapters.size}:offset_ms=${audio.offsetMs}")
                    }
                    session.videoParts?.let { parts ->
                        appState.trace("video-part:${parts.current.file.presentationPartIndex}/${parts.parts.size}:" +
                            "file=${session.sourceFileId}:offset_ms=${parts.current.offsetMs}")
                        if (route.fileChange?.betweenParts == true && replacement != null) saveItemPosition()
                    }
                    if (startPaused || party != null) video.pause()
                    else if (confirmTracks) video.resume()
                    binding?.start()
                    appState.trace("player-plan:quality=${session.request.qualityPreference}:audio=${video.audioTracks().size}" +
                        ":subtitles=${subtitle.inventory.size}:qualities=${session.plan.availableQualities.size}" +
                        ":cap_kbps=${session.request.bandwidthCapKbps}")
                    rememberEpisode()
                    appState.trace("player-started:session=${session.sessionId}:title=${session.title}" +
                        ":start_ms=$positionMs:episode=${session.episode?.code}:hls=${session.hls}:delivery=${session.delivery.name}")
                }
                isPlaying = state == State.PLAYING
                val audioId = video.audioTrack()
                if (session.audio == null && audioId >= 0 && previousAudio != audioId && viewing.audioDelayMs != 0) {
                    video.setAudioDelay(viewing.audioDelayMs)
                }
                if (previousAudio != null && previousAudio != audioId) appState.trace("player-audio:id=$audioId")
                previousAudio = audioId
                val time = video.timeMs()
                if (isPlaying) pausedSeek = false
                val before = positionMs
                if (time >= 0 && !loading && !pausedSeek) positionMs = (time + offsetMs).coerceAtLeast(0)
                val length = video.lengthMs()
                if (length > 0 && (durationMs <= 0 || !session.hls)) durationMs = length + offsetMs
                // Cache belongs to the mounted file, even while previewing another part.
                bufferedMs = if (video is MpvVideoEngine && time >= 0 && (controlsVisible || options)) {
                    video.bufferedAheadSeconds()?.let { seconds ->
                        val from = session.itemOffsetMs + time + offsetMs
                        val end = session.videoParts?.current?.endMs ?: durationMs
                        from..minOf(end, from + (seconds * 1000).toLong())
                    }
                } else null
                val advanced = isPlaying && !loading && gesture == null && positionMs - before in 1L..1_500L
                val credits = activeSession?.finalEpisodeCreditsMs
                if (advanced && credits != null && before < credits && positionMs >= credits &&
                    shuffle == null && !finishedEpisode.value) {
                    rememberEpisode(finished = true)
                }
                if (advanced && !resumeAfterMenu && upNext == NextPrompt.Waiting && automaticNextUp() &&
                    party == null && (session.episode != null || shuffle != null) && session.nextPartId == null &&
                    NextUpPrompt.crossesPromptPoint(
                        before / 1000.0, positionMs / 1000.0, durationMs / 1000.0, viewing.nextPrompt,
                    )
                ) {
                    upNext = NextPrompt.Due
                }
                if (state != previous) appState.trace("video-state:$state:position_ms=$positionMs")
                if (party != null && !loading && time >= 0) {
                    // Both engines can report PLAYING while waiting for more bytes.
                    val stalled = isPlaying && video.buffering && positionMs <= before
                    party.sample(session.sessionId, positionMs, durationMs, isPlaying && !stalled,
                        if (stalled) RoomPlayerState.Buffering else RoomPlayerState.Ready)
                }
            } else if (!loading) {
                party?.sample(session.sessionId, positionMs, durationMs, false, RoomPlayerState.Buffering)
            }
            previous = state
            delay(150)
        }
    }

    LaunchedEffect(activeSession?.sessionId) {
        if (party != null) return@LaunchedEffect
        val current = activeSession ?: return@LaunchedEffect
        if (current.nextPartId != null) return@LaunchedEffect
        if (shuffle != null) {
            next = shuffle.upcoming(current.contentId)
            appState.trace("shuffle-ready:next=${next != null}")
        } else if (current.episode != null) {
            next = appState.catalogRepository.nextEpisode(current.episode, route.libraryId)?.let {
                appState.trace("next-ready:season=${it.seasonNumber}:episode=${it.episodeNumber}")
                val code = it.label(current.episodeLabels)
                Upcoming(it.contentId, "$code   ${it.title.orEmpty()}", it.title ?: code, it.runtime,
                    it.description(), it.stillUrl.artworkRef(it.stillThumbhash),
                    EpisodeSpoilers.isUnwatched(it.userData), it.stillIsEpisodeStill,
                    EpisodeLocation(current.episode.seriesId, it.seasonNumber, it.episodeNumber, it.contentId))
            }
            if (finishedEpisode.value && !loading) rememberEpisode()
        }
    }

    LaunchedEffect(upNext, next, ended, options, isPlaying) {
        // A late successor shouldn't displace a paused menu. If playback
        // resumes in Media info, let the prompt take over as usual.
        if (upNext == NextPrompt.Due && next != null && !ended && (!options || isPlaying)) {
            options = false
            upNext = NextPrompt.Early
            appState.trace("up-next:early")
        }
    }

    var onDeck by remember { mutableStateOf(emptyList<SectionItem>()) }
    LaunchedEffect(activeSession?.contentId, loading) {
        val current = activeSession ?: return@LaunchedEffect
        if (loading || party != null || shuffle != null || current.audio != null) return@LaunchedEffect
        val repository = appState.sectionRepository
        val owner = repository.captureHomeAuthority() ?: return@LaunchedEffect
        val screen = appState.route
        repository.loadScopedHomeSections(owner, { appState.route === screen }) { rows ->
            val audio = appState.viewing.showAudio
            onDeck = rows.asSequence()
                .filter { it.sectionType in listOf("continue_watching", "in_progress", "next_up") }
                .flatMap { it.items }
                .filter { it.contentId.isNotBlank() && (it.type == "movie" || it.type == "episode" ||
                    (audio && isAudiobookItemType(it.type))) }
                .filter { it.contentId != current.contentId && (current.seriesId == null || it.seriesId != current.seriesId) }
                .distinctBy { it.contentId }.take(12).toList()
            appState.trace("on-deck:count=${onDeck.size}")
        }
    }

    LaunchedEffect(activeSession?.sessionId, stopped) {
        val current = activeSession ?: return@LaunchedEffect
        while (isActive && !stopped) {
            delay(5_000)
            if (!loading && !stopped && !changing && (positionMs > 0 || !isPlaying) && party?.preparing != true) {
                report(current, positionMs / 1000.0, !isPlaying)
                if (!stopped && isPlaying) saveItemPosition()
            }
        }
    }

    LaunchedEffect(listening.rate, loading) {
        if (!loading && activeSession?.audio != null) {
            engine?.setRate(listening.rate)
            appState.trace("audio-rate:${listening.rate}")
        }
    }
    LaunchedEffect(listening.sleepAt, loading, changing) {
        val deadline = listening.sleepAt ?: return@LaunchedEffect
        if (loading || changing) return@LaunchedEffect
        delay(((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(0))
        listening.sleepIn(0)
        sleepExpired = true
        resumeAfterMenu = false
        gesture?.resume = false
        if (!stopped && isPlaying) togglePlayback()
        notice = "Sleep timer ended"
        appState.trace("sleep-timer:expired")
    }

    if (isPlaying && !loading && !stopped && !changing) {
        LaunchedEffect(Unit) { keepScreenAwake() }
    }

    val subtitleSource = activeSession?.plan?.source
    LaunchedEffect(controlsVisible || options, subtitleSource) {
        if (engine is MpvVideoEngine && subtitleSource != null) {
            engine.positionSubtitles(controlsVisible || options, subtitleSource)
        }
    }

    LaunchedEffect(isPlaying, controlsTick, loading, upNext.visible, options, gesture) {
        if (controlsVisible && isPlaying && !loading && !upNext.visible && !options && gesture == null && activeSession?.audio == null) {
            delay(4_200)
            controlsVisible = false
            appState.trace("hud-hidden")
        }
    }

    fun back() {
        if (route.party != null) partyMenu = true else appState.back()
    }

    LaunchedEffect(gesture) {
        val hold = gesture ?: return@LaunchedEffect
        delay(300)
        if (gesture !== hold || stopped || changing || ended) return@LaunchedEffect
        showControls()
        hold.resume = isPlaying && soloVideo
        if (hold.resume) engine?.pause()
        var frames = 0
        while (isActive) {
            withFrameNanos { }
            // Release can precede Compose cancelling this frame callback.
            if (gesture !== hold) return@LaunchedEffect
            val elapsed = (System.nanoTime() - hold.start) / 1_000_000L
            val target = hold.position(elapsed / 1000.0)
            hold.preview = target
            if (frames++ % 10 == 0) appState.trace("seek-preview:ms=$target:held=$elapsed")
            if (target == 0L || target == hold.duration) {
                appState.trace("seek-limit:ms=$target:held=$elapsed")
                break
            }
        }
    }

    val taps = viewing.taps(if (activeSession?.audio != null) SeekMedia.Audiobook else SeekMedia.Video)
    fun finishSeek(action: TvAction, cancelled: Boolean) {
        val hold = gesture?.takeIf { it.action == action } ?: return
        gesture = null
        if (stopped || changing || ended) return
        // Report the intended state with the seek. VLC may queue a paused
        // frame step until the seek completes, so resume the decoder last.
        if (hold.resume) isPlaying = true
        if (!cancelled) {
            val offset = activeSession?.itemOffsetMs ?: 0L
            val delta = hold.preview?.let { it - positionMs - offset }
                ?: if (hold.sign < 0) -taps.backMs else taps.forwardMs
            seekBy(delta, tap = hold.preview == null)
        }
        if (hold.resume && !seekingPart) engine?.resume()
    }

    // Only defer pause during running solo video. The temporary rate belongs
    // to this decoder, never to the saved preference or the next episode.
    val canHoldSpeed = soloVideo && isPlaying && !stopped && !changing && !options && !upNext.visible && remote?.pending == null
    fun finishSpeedHold(cancelled: Boolean) {
        val hold = speedHold ?: return
        speedHold = null
        if (hold.active) engine?.setRate(videoSpeed().toFloat())
        else if (!cancelled && canHoldSpeed) togglePlayback()
    }
    LaunchedEffect(speedHold, canHoldSpeed) {
        val hold = speedHold ?: return@LaunchedEffect
        if (!canHoldSpeed) return@LaunchedEffect finishSpeedHold(true)
        delay(500)
        if (speedHold !== hold) return@LaunchedEffect
        hold.active = true
        controlsVisible = false
        tapFeedback = null
        engine?.setRate(2f)
    }

    // References to the local function compare equal even after its captured
    // intervals change. Give the input handler the current taps on release.
    RegisterTimedTvInput(onRelease = { action, cancelled ->
        if (action == TvAction.PlayPause) finishSpeedHold(cancelled) else finishSeek(action, cancelled)
    }) { action, heldMs ->
        if (heldMs != 0L) return@RegisterTimedTvInput
        viewerActive()
        finishSpeedHold(true)
        gesture?.let { hold ->
            finishSeek(hold.action, true)
            if (action == TvAction.Back && soloVideo && hold.preview != null) return@RegisterTimedTvInput
        }
        if (offer != null && (action == TvAction.Select || action == TvAction.Back)) {
            declined = true
            if (action == TvAction.Back) appState.trace("party-quality:dismissed")
            else activeSession?.let {
                replacePlan(it, offer.id, it.plan.selectedTracks, roomOffer = true)
            }
            return@RegisterTimedTvInput
        }
        if (!obscured && pill.isVisible) {
            if (action == TvAction.Select && recovery.selectPrimary()) return@RegisterTimedTvInput
            if (action == TvAction.Back && recovery.back()) return@RegisterTimedTvInput
        }
        when {
            action == TvAction.Back -> {
                if (!ended && error == null && marker?.controller?.dismiss() == true) return@RegisterTimedTvInput
                appState.trace("player-back")
                back()
            }
            error != null -> if (action == TvAction.Select) restart(route, false)
            pauseAfterRestart != null && (action == TvAction.PlayPause || action == TvAction.Select && controlsVisible) ->
                pauseAfterRestart = pauseAfterRestart != true
            loading || ended || changing -> Unit
            else -> when (action) {
                TvAction.Select -> if (controlsVisible) togglePlayback() else showControls()
                TvAction.PlayPause -> if (canHoldSpeed) speedHold = SpeedHold() else togglePlayback()
                TvAction.Left, TvAction.SeekBack, TvAction.Right, TvAction.SeekForward -> {
                    val active = activeSession ?: return@RegisterTimedTvInput
                    if (!soloVideo) showControls()
                    gesture = SeekGesture(action, positionMs + active.itemOffsetMs, active.itemDurationMs ?: durationMs)
                }
                TvAction.Up, TvAction.Menu -> openOptions()
                TvAction.Options, TvAction.Down -> {
                    if (action != TvAction.Down && marker != null) {
                        val target = marker.controller.select() ?: return@RegisterTimedTvInput
                        if (binding == null) seekBy((target * 1000).toLong() - positionMs)
                        else binding.requestSeek(target, when (marker.kind) {
                            MarkerKind.Intro -> RoomTransportIntent.SkipIntro
                            MarkerKind.Recap -> RoomTransportIntent.SkipRecap
                            else -> RoomTransportIntent.Seek
                        })
                        return@RegisterTimedTvInput
                    }
                    showControls()
                    if (party != null) partyMenu = true
                    else if (next != null || onDeck.isNotEmpty()) {
                        upNext = if (upNext == NextPrompt.Dismissed) NextPrompt.Browsing else NextPrompt.Manual
                    }
                }
                TvAction.Back -> Unit // handled before loading and playback states
            }
        }
    }

    val session = activeSession
    val syncNotice = sync.follow(session?.takeIf { soloVideo && !ended && error == null }, engine, subtitleUrl) {
        subtitleOrigin + subtitleDelayMs()
    }
    // Keep one poll and one delivery timeout across menu changes. A decoder
    // replacement can resume the same job, but a new session or file cannot.
    val selections = session?.selections
    val job = selections?.subtitleJob
    if (session != null && job != null && !loading && !stopped && !ended && error == null) {
        LaunchedEffect(job, session.sessionId, session.sourceFileId) {
            if (!job.belongsTo(session)) {
                selections.subtitleJob = null
                return@LaunchedEffect
            }
            val id = job.awaitDownload(appState.subtitles, session.owner) { activeSession?.downloadedSubtitle(it) != null }
            // Never interrupt a gesture, approval, or another menu. A viewer
            // following this result in AI jobs can use it there immediately.
            snapshotFlow {
                !changing && !upNext.visible && gesture == null && speedHold == null && remote?.pending == null &&
                    (!options || (job.focused && job.message == null))
            }.first { it }
            val current = activeSession ?: return@LaunchedEffect
            if (stopped || ended || selections.subtitleJob !== job || !job.belongsTo(current) ||
                appState.route !== playerRoute) return@LaunchedEffect
            selections.subtitleJob = null
            subtitleNotice = job.message
            if (id == null) return@LaunchedEffect
            val track = current.downloadedSubtitle(id) ?: return@LaunchedEffect
            if (track != current.plan.selectedTracks.subtitle) {
                replacePlan(current, current.request.qualityPreference, current.plan.selectedTracks.copy(subtitle = track))
            }
        }
    }
    fun updateShuffle(advance: Boolean, starts: Int = 0) {
        if (shuffle == null || session == null || shuffling) return
        shuffling = true
        scope.launch {
            val result = if (advance) shuffle.advance(session.contentId) else shuffle.pickAnother()
            shuffling = false
            when {
                result !is ApiResult.Success -> {
                    if (shuffle.exhausted) next = null
                    notice = if (shuffle.exhausted) "Nothing else can play." else "Couldn't update shuffle. Try again."
                }
                advance -> {
                    val pick = result.data.current
                    appState.trace("shuffle-advanced")
                    appState.replace(AppRoute.Player(pick.contentId, route.libraryId, startPosition = 0.0,
                        titleHint = pick.title, shuffle = shuffle, automaticStarts = starts, selections = session.selections))
                }
                else -> {
                    next = shuffle.upcoming(session.contentId)
                    appState.trace("shuffle-picked")
                }
            }
        }
    }
    fun playNext(automatic: Boolean) {
        val pick = next ?: return
        val starts = if (automatic) automaticStarts + 1 else 0
        if (shuffle != null) updateShuffle(true, starts)
        else appState.replace(AppRoute.Player(pick.contentId, route.libraryId, startPosition = 0.0,
            titleHint = session?.title, automaticStarts = starts, selections = session?.selections))
    }
    fun setDelay(delta: Long, fromPhone: Boolean) {
        if (session == null || engine == null) return
        subtitleDelay.value = SubtitleDelay(delta, fromPhone)
        engine.setSubtitleDelay(subtitleOrigin + delta)
        if (!fromPhone) viewing.rememberSubtitleDelay(delta)
        appState.trace("subtitle-delay:ms=$delta")
    }
    if (remote != null && remote.enabled && session != null && session.audio == null &&
        engine != null && !ended && error == null
    ) {
        DisposableEffect(remote, session, loading) {
            remote.player = RemotePlayer(
                remote, engine, session, loading, sizing,
                isPlaying = { isPlaying }, isBuffering = { buffering.waiting },
                busy = { options || stopped || shuffling || gesture != null }, changing = { changing },
                positionMs = { positionMs + session.itemOffsetMs }, durationMs = { session.itemDurationMs ?: durationMs },
                delayMs = ::subtitleDelayMs,
                nextTitle = { next?.title }, toggle = ::togglePlayback, speed = ::videoSpeed,
                onControl = { finishSpeedHold(true); viewerActive() },
                seek = { seekBy(it - positionMs - session.itemOffsetMs) }, stop = ::back,
                playNext = { playNext(false) }, delay = { setDelay(it, fromPhone = true) },
                replan = { quality, tracks -> replacePlan(session, quality, tracks) },
            )
            onDispose { remote.player = null }
        }
    }
    PlayerLayer(playerWindow?.takeIf { engine is MpvVideoEngine }) {
        val audio = session?.audio
        val globalMs = gesture?.preview ?: (positionMs + (session?.itemOffsetMs ?: 0L))
        val showAudio = audio != null && !loading && !ended
        val book = if (showAudio) rememberAudioDetail(appState, session.contentId, route.libraryId) else null
        if (showAudio) {
            AudioArtwork(session, book, globalMs, listening)
        } else if (session != null && audio == null && engine is DesktopVideoEngine && error == null && !upNext.visible && !ended) {
            VideoFrame(engine, frame, sizing.value, Modifier.fillMaxSize())
        }
        if (route.party != null && (partyMenu || ended)) {
            PartyControls(appState, ended) { partyMenu = false }
            return@PlayerLayer
        }
        if (route.party != null && error == null) {
            val countdown = partyCountdown(appState, route.party, isPlaying)
            if (countdown != null) {
                val title = session?.takeIf { it.contentId == countdown.selectedContentId }?.let {
                    listOfNotNull(it.title, it.episode?.code).joinToString("  ·  ")
                }
                PartyCountdown(appState, countdown, title, ::back)
                return@PlayerLayer
            }
        }
        if (loading) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.86f))) {
                if (spinner) PlayerSpinner("Preparing playback…")
            }
        }
        if (error != null) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text("Playback unavailable", color = TvColors.OnSurface, style = MaterialTheme.typography.headlineMedium)
                    Text(error!!, color = TvColors.SecondaryText, style = MaterialTheme.typography.bodyLarge)
                    TvActionButton("Try again", focused = true, primary = true, onClick = { restart(route, false) })
                    PromptText("{Select} Retry  ·  {Back} Back", color = TvColors.TertiaryText, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (session != null && !loading && error == null) {
            val preview = gesture?.preview
            val previewPart = preview?.let { session.videoParts?.at(it) }
            val previews = rememberPreviews(appState, session, previewPart?.file ?: session.sourceVersion)
            if (changing) {
                if (spinner) PlayerSpinner(when {
                    pauseAfterRestart == null -> "Changing playback…"
                    seekingPart -> "Opening another part…"
                    options -> "Switching versions…"
                    else -> "Reconnecting to Silo…"
                })
            } else if (options && audio != null && !ended) {
                AudioOptions(appState, session, book, globalMs, listening, { seekBy(it - globalMs) }, ::closeOptions)
            } else if (options && engine != null && !ended) {
                PlaybackOptions(
                    appState, session, engine, remote, listening, autoplay, positionMs, subtitleDelayMs(),
                    sync = sync.controller,
                    durationMs = durationMs,
                    bufferedMs = bufferedMs,
                    previews = previews,
                    throughput = buffering::throughput,
                    infoPlaying = isPlaying.takeIf { soloVideo },
                    onInfoToggle = {
                        resumeAfterMenu = false
                        togglePlayback()
                    },
                    onPauseForMenu = ::openOptions,
                    sizing = sizing.value,
                    onSizing = { sizing.value = it },
                    onSeek = { seekBy(it - positionMs) },
                    onDelay = { setDelay(it, fromPhone = false) },
                    onRefresh = {
                        replacePlan(session, session.request.qualityPreference, session.plan.selectedTracks, refresh = true)
                    },
                    onAutoplay = viewing::setAutoplay,
                    onVersion = { fileId -> replaceSession(session, engine, fileId) },
                    onChange = { quality, tracks -> replacePlan(session, quality, tracks) },
                    onDismiss = ::closeOptions,
                )
            } else if (ended || upNext.visible) {
                PlaybackChoices(
                    session = session,
                    engine = engine,
                    frame = frame,
                    spinner = spinner,
                    ended = ended,
                    prompt = prompt,
                    remainingMs = durationMs - positionMs,
                    autoplaySettings = viewing.takeUnless { sleepExpired },
                    next = next,
                    onNext = ::playNext,
                    onDeck = onDeck,
                    onChooseTitle = { item ->
                        // Approval follows the next episode, never an unrelated title.
                        remote?.revoke()
                        remote?.available = false
                        appState.replace(AppRoute.Player(item.contentId, null, titleHint = item.title))
                    },
                    gated = viewing.autoplayLimit > 0 && automaticStarts >= viewing.autoplayLimit,
                    shuffle = shuffle?.scopeLabel?.text(::seasonLabel),
                    shuffling = shuffling,
                    onPick = { updateShuffle(false) },
                    onStop = { appState.back() },
                    onReplay = {
                        val file = session.sourceVersion?.let { firstPlaybackPart(session.versions, it) }
                        val replay = if (file != null && file.fileId != session.sourceFileId) file.fileId else route.fileId
                        restart(AppRoute.Player(session.contentId, route.libraryId, replay, 0.0, session.title,
                            shuffle = shuffle, selections = session.selections), false)
                    },
                    onDismiss = {
                        if (ended) appState.back() else {
                            viewerActive()
                            upNext = NextPrompt.Dismissed
                            showControls()
                        }
                    },
                )
            } else if (speedHold?.active == true && notice == null) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = 34.dp)) { HudChip("2×") }
            } else if (controlsVisible) {
                val down = when {
                    party != null -> "Watch Party"
                    next != null || onDeck.isNotEmpty() -> "Up next"
                    else -> null
                }
                val holdDelta = if (soloVideo) gesture?.let { it.preview?.minus(it.origin) } else null
                PlayerHud(session, engine, globalMs, session.itemDurationMs ?: durationMs, bufferedMs, videoSpeed(), isPlaying,
                    canHoldSpeed, down, taps, holdDelta, ::togglePlayback) { seekBy(it, tap = true) }
            }
            if (spinner && !options && !upNext.visible && !ended && !changing && audio == null) PlayerSpinner()
            if (!options && !upNext.visible && !ended && !changing && !pill.isVisible &&
                remote?.pending == null && notice == null
            ) {
                tapFeedback?.let { feedback ->
                    // Keep the text clear of captions without moving them on every tap.
                    val captionsBelow = session.plan.selectedTracks.subtitle != null &&
                        (engine as? MpvVideoEngine)?.subtitlePosition != SubtitlePositionPreset.Top
                    val placement = when {
                        controlsVisible -> Modifier.align(Alignment.BottomCenter).padding(bottom = 39.dp)
                        captionsBelow -> Modifier.align(Alignment.TopCenter).padding(top = 30.dp)
                        else -> Modifier.align(Alignment.BottomCenter).padding(bottom = 106.dp)
                    }
                    TapIndicator(feedback, session.itemDurationMs ?: durationMs, !controlsVisible, placement)
                }
            }
            if (previews != null) key(previews) {
                SeekPreview(appState, previews, previewPart, preview, session.itemDurationMs ?: durationMs,
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 48.dp).padding(bottom = 174.dp))
            }
            val status = binding?.let { partyStatus(appState, it) }
            val message = notice ?: subtitleNotice ?: status
            if (message != null && !options && !upNext.visible && !ended && !changing) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = if (controlsVisible) 94.dp else 40.dp)) {
                    PlaybackNotice(message)
                }
            } else if (syncNotice != null && !options && !upNext.visible && !ended && !changing && remote?.pending == null) {
                SubtitleSyncCard(syncNotice, Modifier.align(Alignment.TopEnd)
                    .padding(top = if (controlsVisible) 100.dp else 34.dp, end = 48.dp))
            } else if (audio == null && !controlsVisible && !upNext.visible && !ended && !changing && !options) {
                listening.countdown()?.let { remaining ->
                    Row(Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = 48.dp)
                        .background(TvColors.Scrim, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MediaIcon(MediaGlyph.Moon, TvColors.OnSurface, Modifier.size(18.dp), "Sleep timer")
                        Text(remaining, color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (offer != null) {
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)) {
                    HudChip("Playback keeps buffering    {Select} Try ${offer.name}    {Back} Dismiss")
                }
            }
            if (!obscured && pill.isVisible) {
                val text = when (val offer = pill) {
                    is BufferingQualityPill.Prompt -> {
                        val reason = if (offer.frameDrops) "Video is dropping frames" else "Playback keeps buffering"
                        "$reason    {Select} Lower quality    {Back} Keep quality"
                    }
                    is BufferingQualityPill.Undo -> "Quality lowered    {Select} Restore quality    {Back} Dismiss"
                    BufferingQualityPill.Hidden -> ""
                }
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = if (controlsVisible) 160.dp else 48.dp)) {
                    HudChip("$text    ·    ${pill.secondsRemainingOrNull}s")
                }
            }
            if (marker != null && gesture == null && !ended && !changing && !upNext.visible && !options) {
                // Leave room for the timeline and transport controls when they're visible.
                val bottom = if (controlsVisible) 160.dp else 48.dp
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = bottom)) {
                    HudChip("{Options} ${marker.label}", marker)
                }
            }
        }
        remote?.pending?.let { phone ->
            RemoteApproval(phone) { allow ->
                remote.answer(phone, allow)
                if (allow && options) closeOptions()
            }
        }
    }
}

/** Native mpv sits above the main Compose surface. Its HUD needs its own transparent layer. */
@Composable
private fun PlayerLayer(owner: Window?, content: @Composable BoxScope.() -> Unit) {
    if (owner == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), content = content)
        return
    }
    val density = LocalDensity.current
    // Keep focus on the main window: on X11 without a window manager,
    // closing a focused dialog can leave the controller permanently inactive.
    // Gamescope composites a popup over the game but replaces it with a dialog.
    DialogWindow(
        create = {
            ComposeDialog(owner, Dialog.ModalityType.MODELESS).apply {
                if (!System.getenv("GAMESCOPE_WAYLAND_DISPLAY").isNullOrEmpty()) type = Window.Type.POPUP
                title = "Sciopticon playback"
                isUndecorated = true
                isTransparent = true
                isResizable = false
                focusableWindowState = false
                bounds = owner.bounds
            }
        },
        dispose = ComposeDialog::dispose,
    ) {
        // The transparent controls are a separate top-level window. Follow
        // the video even when moving between displays doesn't change density.
        DisposableEffect(owner, window) {
            fun align() {
                val bounds = owner.bounds
                if (window.bounds != bounds) window.bounds = bounds
            }
            val listener = object : ComponentAdapter() {
                override fun componentMoved(event: ComponentEvent) = align()
                override fun componentResized(event: ComponentEvent) = align()
            }
            owner.addComponentListener(listener)
            align()
            onDispose { owner.removeComponentListener(listener) }
        }
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize(), content = content)
        }
    }
}

// Ignore brief waits. Once visible, give the indicator half a second on
// screen so a stream that recovers just after it appears doesn't flash.
@Composable
private fun rememberPlayerSpinner(waiting: Boolean): Boolean {
    var shownAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(waiting) {
        val start = shownAt
        if (waiting && start == null) {
            delay(500)
            shownAt = elapsedMs()
        } else if (!waiting && start != null) {
            delay(start + 500 - elapsedMs())
            shownAt = null
        }
    }
    return shownAt != null
}

@Composable
private fun BoxScope.PlayerSpinner(label: String? = null) {
    CircularProgressIndicator(color = Color.White, strokeWidth = 4.dp,
        modifier = Modifier.align(Alignment.Center).size(64.dp)
            .background(Color.Black.copy(alpha = .55f), CircleShape).padding(10.dp)
            .semantics { contentDescription = label ?: "Buffering" })
    if (label != null) {
        Text(label, Modifier.align(Alignment.Center).offset(y = 58.dp), color = TvColors.SecondaryText,
            style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PlaybackChoices(
    session: DesktopPlaybackSession,
    engine: VideoEngine?,
    frame: VlcFrame,
    spinner: Boolean,
    ended: Boolean,
    prompt: MutableState<NextPrompt>,
    remainingMs: Long,
    autoplaySettings: ViewingSettings?,
    next: Upcoming?,
    onNext: (Boolean) -> Unit,
    onDeck: List<SectionItem>,
    onChooseTitle: (SectionItem) -> Unit,
    gated: Boolean,
    shuffle: String?,
    shuffling: Boolean,
    onPick: () -> Unit,
    onStop: () -> Unit,
    onReplay: () -> Unit,
    onDismiss: () -> Unit,
) {
    val toggle = next != null && autoplaySettings != null
    var index by remember(next != null, toggle) { mutableIntStateOf(0) }
    var card by remember { mutableIntStateOf(-1) }
    val single = !ended && next == null
    val autoplay = autoplaySettings?.autoplay == true
    var upNext by prompt
    val early = upNext == NextPrompt.Early
    val automatic = autoplay && next != null && !gated && upNext != NextPrompt.Browsing && upNext != NextPrompt.Dismissed
    // An early countdown follows the media clock. Only the decoder knows
    // when the final frame has played. A first prompt at EOF gets five seconds.
    var wallSeconds by remember { mutableIntStateOf(5) }
    val countdown = when {
        !automatic -> 0
        early -> ((remainingMs.coerceAtLeast(0) + 999) / 1000).toInt()
        ended -> wallSeconds
        else -> 0
    }
    LaunchedEffect(ended, automatic) {
        if (!ended || !automatic) return@LaunchedEffect
        if (!early) {
            while (wallSeconds > 0) {
                delay(1_000)
                if (upNext == NextPrompt.Browsing) return@LaunchedEffect
                wallSeconds--
            }
        }
        upNext = NextPrompt.Browsing
        onNext(true)
    }
    val first = when {
        single -> "Keep watching"
        next != null -> "Play next"
        else -> "Replay"
    }
    val second = when {
        !ended -> "Keep watching"
        next != null -> "Replay"
        else -> "Back"
    }
    val canShuffle = shuffle != null && next != null
    val lastAction = if (canShuffle) 3 else if (single) 0 else 1
    var requestedAutoplay by remember { mutableStateOf<Boolean?>(null) }
    val lastButton = if (toggle) lastAction + 1 else lastAction
    fun choose(i: Int) {
        if (shuffling) return
        upNext = NextPrompt.Browsing
        when {
            i == 0 && next != null -> onNext(false)
            i == 2 && canShuffle -> onPick()
            i == 3 && canShuffle -> onStop()
            toggle && i == lastButton -> if (!autoplaySettings.busy) {
                requestedAutoplay = !autoplay
                autoplaySettings.setAutoplay(!autoplay)
            }
            ended && (i == 0 || next != null) -> onReplay()
            else -> onDismiss()
        }
    }
    fun pick(item: SectionItem) {
        upNext = NextPrompt.Browsing
        onChooseTitle(item)
    }
    RegisterTvInput(priority = 10) { action ->
        upNext = NextPrompt.Browsing
        when (action) {
            TvAction.Left -> if (card >= 0) card = (card - 1).coerceAtLeast(0) else index = (index - 1).coerceAtLeast(0)
            TvAction.Right -> if (card >= 0) card = (card + 1).coerceAtMost(onDeck.lastIndex) else index = (index + 1).coerceAtMost(lastButton)
            TvAction.Up -> when {
                card >= 0 -> card = -1
                !ended -> onDismiss()
                else -> index = (index - 1).coerceAtLeast(0)
            }
            TvAction.Down -> if (onDeck.isNotEmpty()) card = card.coerceAtLeast(0) else index = (index + 1).coerceAtMost(lastButton)
            TvAction.Select -> if (card >= 0) onDeck.getOrNull(card)?.let(::pick) else choose(index)
            TvAction.Back, TvAction.Options, TvAction.Menu -> onDismiss()
            else -> Unit
        }
    }
    val heading = when {
        shuffling -> "Updating shuffle…"
        gated && autoplay && next != null -> "Still watching?"
        shuffle != null -> "Shuffling   /   $shuffle"
        next != null -> "Up next   /   ${session.title}"
        single -> "Now playing"
        else -> "Finished"
    }
    val spoilers = LocalSpoilers.current
    val image = next?.image?.takeUnless { spoilers.hidesImage(next.unwatched, next.episodeStill) }
    val backdrop = image ?: onDeck.firstNotNullOfOrNull { it.seriesHeroBackdrop() ?: it.artwork(wide = true) }
    BoxWithConstraints(Modifier.fillMaxSize().background(TvColors.Surface)) {
        if (backdrop != null) {
            PreviewBackdrop(backdrop, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                .45f to Color.Black.copy(alpha = .60f), 1f to Color.Black.copy(alpha = .90f))))
        }
        // Align the video with the first two of five cards. Leave the shelf
        // room to enlarge the focused card without clipping its border.
        val inset = 64.dp
        val gutter = 20.dp
        val focusPadding = 10.dp
        val cardWidth = minOf((maxWidth - inset * 2 - gutter * 4) / 5, 240.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = inset - focusPadding, vertical = 26.dp)) {
            Column(Modifier.weight(1f).padding(horizontal = focusPadding),
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    if (!ended && engine != null) {
                        Box(Modifier.width(cardWidth * 2 + gutter).aspectRatio(16f / 9f)) {
                            VideoPreview(engine, frame, Modifier.matchParentSize())
                            if (spinner) PlayerSpinner()
                        }
                    }
                    PlaybackPreview(heading, next?.label ?: session.subtitle ?: session.title, next, image, ended)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    fun focused(i: Int) = card < 0 && index == i
                    TvActionButton(first, focused(0), icon = if (countdown <= 0) null else { color ->
                        NextCountdown(countdown, color)
                    }) { choose(0) }
                    if (!single) TvActionButton(second, focused(1)) { choose(1) }
                    if (canShuffle) {
                        TvActionButton("Pick another", focused(2)) { choose(2) }
                        TvActionButton("Stop shuffling", focused(3)) { choose(3) }
                    }
                    if (toggle) {
                        val state = when {
                            autoplaySettings.busy -> "Saving…"
                            requestedAutoplay == !autoplay && autoplaySettings.error != null -> "Retry"
                            autoplay -> "On"
                            else -> "Off"
                        }
                        TvActionButton("Autoplay: $state", focused(lastButton)) { choose(lastButton) }
                    }
                }
            }
            if (onDeck.isNotEmpty()) {
                val scroll = rememberLazyListState()
                LaunchedEffect(card) { if (card >= 0) scroll.animateScrollToItem((card - 1).coerceAtLeast(0)) }
                PromptText(if (card < 0) "{Down} On deck" else "On deck    ·    {Select} Play     {Up} Return",
                    Modifier.padding(start = focusPadding, bottom = 4.dp), color = TvColors.OnSurface, style = MaterialTheme.typography.titleMedium)
                LazyRow(state = scroll, contentPadding = PaddingValues(focusPadding), horizontalArrangement = Arrangement.spacedBy(gutter)) {
                    itemsIndexed(onDeck, key = { _, item -> item.contentId }) { i, item ->
                        BackdropCard(item.cardTitle(),
                            item.artwork(wide = true), focused = card == i,
                            caption = item.caption(), progress = item.progressFraction(),
                            watched = item.userState?.played == true,
                            overlays = remember(item) { OverlayDataExtractor.fromSectionItem(item) },
                            width = cardWidth, onClick = { pick(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun NextCountdown(seconds: Int, color: Color) {
    // A delayed lookup can start partway through the credits. A rewind can
    // extend the countdown beyond the original prompt duration.
    var total by remember { mutableIntStateOf(seconds) }
    LaunchedEffect(seconds) { total = maxOf(total, seconds) }
    if (seconds > 999) {
        Text(formatPlayerTime(seconds * 1000L), color = color, style = MaterialTheme.typography.labelMedium)
        return
    }
    Box(Modifier.size(26.dp).drawBehind {
        val stroke = Stroke(width = 2.dp.toPx())
        drawCircle(color.copy(alpha = .2f), style = stroke)
        drawArc(color, -90f, 360f * seconds / maxOf(total, seconds), false, style = stroke)
    }, contentAlignment = Alignment.Center) {
        Text(seconds.toString(), color = color, style = MaterialTheme.typography.labelSmall,
            fontSize = if (seconds < 100) 14.sp else 11.sp, maxLines = 1)
    }
}

@Composable
private fun VideoPreview(engine: VideoEngine, frame: VlcFrame, modifier: Modifier) {
    val pane = modifier.border(1.dp, TvColors.Outline, TvCardShape)
    if (engine is DesktopVideoEngine) {
        VideoFrame(engine, frame, VideoSizing.Fit, pane.clip(TvCardShape))
    } else if (engine is MpvVideoEngine) {
        // Keep both X windows fullscreen. Move the picture within mpv and
        // clear only its rectangle in the transparent playback window.
        var rect by remember { mutableStateOf(Rect.Zero) }
        LaunchedEffect(engine, rect) {
            if (!rect.isEmpty) engine.setVideoMargins(rect.left, rect.top, 1f - rect.right, 1f - rect.bottom)
        }
        DisposableEffect(engine) {
            onDispose { engine.setVideoMargins(0f, 0f, 0f, 0f) }
        }
        Box(pane.onGloballyPositioned {
            val size = it.findRootCoordinates().size
            val bounds = it.boundsInRoot()
            if (size.width > 0 && size.height > 0) {
                rect = Rect(bounds.left / size.width, bounds.top / size.height,
                    bounds.right / size.width, bounds.bottom / size.height)
            }
        }.drawBehind {
            drawRoundRect(Color.Transparent, cornerRadius = CornerRadius(10.dp.toPx()), blendMode = BlendMode.Clear)
        })
    }
}

@Composable
private fun PlaybackPreview(heading: String, title: String, next: Upcoming?, image: ArtworkRef?, ended: Boolean) {
    val spoilers = LocalSpoilers.current
    val overview = next?.overview?.takeUnless { spoilers.hidesOverview(next.unwatched) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(heading, Modifier.weight(1f, fill = false), color = TvColors.SecondaryText,
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (next != null && next.runtime > 0) {
                    Text("·   ${formatRuntime(next.runtime)}", color = TvColors.SecondaryText, style = MaterialTheme.typography.titleMedium)
                }
            }
            Text(title, color = Color.White, style = MaterialTheme.typography.displayMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (overview != null) {
                Text(overview, color = TvColors.OnSurface, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (image != null) {
            RemoteImage(image.url, Modifier.width(if (ended) 352.dp else 164.dp).aspectRatio(16f / 9f)
                .clip(TvCardShape), thumbhash = image.thumbhash)
        }
    }
}

@Composable
private fun VideoFrame(engine: DesktopVideoEngine, frame: VlcFrame, sizing: VideoSizing, modifier: Modifier = Modifier) {
    val imageBitmap: ImageBitmap = remember(frame) { frame.bitmap.asComposeImageBitmap() }
    val version by engine.frameGeneration.collectAsState()
    Canvas(modifier.background(Color.Black)) {
        if (version != 0L) engine.updateFrame(frame)
        val sourceWidth = frame.bitmap.width
        val sourceHeight = frame.bitmap.height
        if (sourceWidth <= 0 || sourceHeight <= 0) return@Canvas
        val displayWidth = frame.aspectRatio?.times(sourceHeight) ?: sourceWidth.toFloat()
        val width = size.width
        val height = size.height
        val scale = if (sizing == VideoSizing.Zoom) maxOf(width / displayWidth, height / sourceHeight)
            else min(width / displayWidth, height / sourceHeight)
        val targetWidth = (if (sizing == VideoSizing.Stretch) width else displayWidth * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (if (sizing == VideoSizing.Stretch) height else sourceHeight * scale).roundToInt().coerceAtLeast(1)
        val left = ((width - targetWidth) / 2f).roundToInt()
        val top = ((height - targetHeight) / 2f).roundToInt()
        drawImage(
            image = imageBitmap,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(sourceWidth, sourceHeight),
            dstOffset = IntOffset(left, top),
            dstSize = IntSize(targetWidth, targetHeight),
            filterQuality = FilterQuality.Low,
        )
    }
}

internal fun DesktopPlaybackSession.deliveryLabel() = when (delivery) {
    PlaybackDelivery.ORIGINAL_HTTP -> "Direct stream"
    PlaybackDelivery.SERVER_REMUX_HLS -> "Remuxed HLS"
    PlaybackDelivery.SERVER_REMUX_PROGRESSIVE -> "Progressive remux"
    PlaybackDelivery.SERVER_TRANSCODE_HLS -> "Transcoded HLS"
    PlaybackDelivery.CLIENT_LOCAL_NORMALIZATION -> "Converted locally"
}

@Composable
private fun remainingLabel(remainingMs: Long, speed: Double): String {
    if (remainingMs <= 0) return "0:00"
    val clock = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()) }
    // The projected finish still moves while the picture is paused.
    val now by produceState(Instant.now()) {
        while (isActive) {
            delay(1_000)
            value = Instant.now()
        }
    }
    val finish = now.plusMillis((remainingMs / speed).toLong())
    return "−${formatPlayerTime(remainingMs)}   ·   Ends ${clock.format(finish)}"
}

internal val PlayheadRadius = 7.dp

@Composable
internal fun PlayerTimeline(
    session: DesktopPlaybackSession, positionMs: Long, durationMs: Long, speed: Double, bufferedMs: LongRange?,
) {
    val duration = if (durationMs > 0) durationMs else ((session.durationSeconds ?: 0.0) * 1000.0).toLong()
    val progress = if (duration > 0) (positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
    val video = session.audio == null && duration > 0
    val elapsed = formatPlayerTime(positionMs)
    val total = if (duration > 0) formatPlayerTime(duration) else "--:--"
    val parts = session.videoParts
    val part = parts?.at(positionMs)
    val offset = parts?.current?.offsetMs ?: 0L
    val edges = remember(session, duration) {
        if (duration <= 0) return@remember listOf(0f, 1f)
        val starts = session.audio?.timeline?.chapters?.drop(1)?.map { it.startSeconds }
            ?: parts?.parts?.flatMap { p ->
                val start = p.offsetMs / 1000.0
                listOf(start) + p.file.chapters.orEmpty().map { start + it.startSeconds }
            } ?: session.chapters.map { it.startSeconds }
        val cuts = starts.map { (it * 1000 / duration).toFloat() }.filter { it > 0f && it < 1f }
        listOf(0f) + cuts.distinct().sorted() + 1f
    }
    val narrowest = remember(edges) { edges.zipWithNext { a, b -> b - a }.min() }
    val track = remember { Path() }
    // Keep distinct occurrences so a scene between two credit sequences stays visible.
    val bands = remember(session.markers) {
        MarkerKind.entries.flatMap { kind ->
            val color = when (kind) {
                MarkerKind.Intro -> Color(0xFF51A2FF)
                MarkerKind.Recap -> Color(0xFFFF8904)
                MarkerKind.Credits -> Color(0xFFC27AFF)
                MarkerKind.Preview -> Color(0xFF00D3F2)
            }
            session.markers.ranges(kind).map { it to color.copy(alpha = .65f) }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (video) "$elapsed / $total" else elapsed,
                color = TvColors.OnSurface,
                style = MaterialTheme.typography.labelLarge,
            )
            if (session.audio == null) {
                val chapters = if (part != null) part.file.chapters.orEmpty() else session.chapters
                val current = chapters.indexOfLast { it.startSeconds * 1000 <= positionMs - (part?.offsetMs ?: 0L) }
                val chapter = chapters.getOrNull(current)?.title?.ifBlank { "Chapter ${current + 1}" }
                val label = if (parts != null && part != null) "Part ${part.file.presentationPartIndex} of ${parts.parts.size}" else null
                if (label != null || chapter != null) {
                    Text(listOfNotNull(label, chapter).joinToString("  ·  "), Modifier.weight(1f, fill = false).padding(horizontal = 24.dp),
                        color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(
                text = if (video) remainingLabel(duration - positionMs, speed) else total,
                color = TvColors.OnSurface,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Spacer(Modifier.height(3.dp))
        Canvas(Modifier.fillMaxWidth().height(16.dp)) {
            val radius = PlayheadRadius.toPx()
            val start = Offset(radius, center.y)
            val end = Offset(size.width - radius, center.y)
            fun at(fraction: Float) = Offset(start.x + (end.x - start.x) * fraction, center.y)
            val point = at(progress)
            // Merge coincident chapter and part boundaries. Keep ticks for books
            // and for chapters too close together to make readable segments.
            val half = 3.dp.toPx()
            val gap = 1.dp.toPx()
            val split = video && edges.size > 2 && narrowest * (end.x - start.x) >= 4 * half + 2 * gap
            track.reset()
            fun segment(left: Float, right: Float) {
                track.addRoundRect(RoundRect(Rect(left, center.y - half, right, center.y + half), CornerRadius(half)))
            }
            if (split) {
                var left = start.x - half
                for (i in 1 until edges.lastIndex) {
                    val x = at(edges[i]).x
                    segment(left, x - gap)
                    left = x + gap
                }
                segment(left, end.x + half)
            } else segment(start.x - half, end.x + half)
            fun fill(from: Float, to: Float, color: Color) {
                if (to > from) clipRect(left = from, right = to) { drawPath(track, color) }
            }
            drawPath(track, Color.White.copy(alpha = .34f))
            if (video && bufferedMs != null && bufferedMs.last > bufferedMs.first) {
                val from = at((bufferedMs.first.toFloat() / duration).coerceIn(0f, 1f))
                val to = at((bufferedMs.last.toFloat() / duration).coerceIn(0f, 1f))
                fill(from.x, to.x, Color.White.copy(alpha = .35f))
            }
            fill(0f, point.x, Color.White)
            if (video) {
                for ((range, color) in bands) {
                    val from = ((offset + range.start * 1000) / duration).toFloat().coerceIn(0f, 1f)
                    val to = ((offset + range.end * 1000) / duration).toFloat().coerceIn(0f, 1f)
                    fill(at(from).x, at(to).x, color)
                }
            }
            if (!split) for (i in 1 until edges.lastIndex) {
                val x = at(edges[i]).x
                drawLine(TvColors.Scrim, Offset(x, center.y - half), Offset(x, center.y + half), 2.dp.toPx())
            }
            drawCircle(TvColors.Scrim, radius + 1.dp.toPx(), point)
            drawCircle(Color.White, radius, point)
        }
    }
}

@Composable
private fun TapIndicator(feedback: TapFeedback, durationMs: Long, compact: Boolean, modifier: Modifier) {
    val seconds = (feedback.deltaMs / 1000.0).roundToInt()
    val label = when {
        seconds > 0 -> "+${seconds}s"
        seconds < 0 -> "−${-seconds}s"
        else -> "0s"
    }
    Column(modifier.padding(horizontal = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.background(TvColors.Scrim, RoundedCornerShape(50)).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
            if (compact) {
                Text(formatPlayerTime(feedback.targetMs), color = TvColors.SecondaryText, style = MaterialTheme.typography.titleSmall)
            }
        }
        if (compact && durationMs > 0) {
            Spacer(Modifier.height(8.dp))
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val progress = (feedback.targetMs.toFloat() / durationMs).coerceIn(0f, 1f)
                val start = Offset(0f, center.y)
                drawLine(Color.Black.copy(alpha = .5f), start, Offset(size.width, center.y), size.height + 2.dp.toPx(), StrokeCap.Round)
                drawLine(Color.White.copy(alpha = .32f), start, Offset(size.width, center.y), size.height, StrokeCap.Round)
                drawLine(Color.White, start, Offset(size.width * progress, center.y), size.height, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun PlayerHud(
    session: DesktopPlaybackSession,
    engine: VideoEngine?,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: LongRange?,
    speed: Double,
    isPlaying: Boolean,
    canHoldSpeed: Boolean,
    down: String?,
    taps: SeekIntervalPair,
    holdDelta: Long?,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(190.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = .94f), .46f to Color.Black.copy(alpha = .88f),
                        1f to Color.Transparent,
                    )
                )
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(270.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent, .46f to Color.Black.copy(alpha = .78f),
                        1f to Color.Black.copy(alpha = .96f),
                    )
                )
        )
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 30.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (session.audio == null) session.title else if (isPlaying) "Now listening" else "Paused",
                    color = TvColors.OnSurface,
                    style = MaterialTheme.typography.headlineMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!session.subtitle.isNullOrBlank()) {
                    Text(
                        text = session.subtitle,
                        color = TvColors.OnSurface,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(24.dp))
            if (session.audio == null && engine != null) {
                StreamInfo(session, engine)
            } else {
                Text(session.deliveryLabel(), color = TvColors.SecondaryText, style = MaterialTheme.typography.labelMedium)
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 48.dp, vertical = 30.dp),
        ) {
            PlayerTimeline(session, positionMs, durationMs, speed, bufferedMs)
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().height(58.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (holdDelta != null) {
                    val sign = if (holdDelta < 0) "−" else "+"
                    Text("$sign${formatPlayerTime(abs(holdDelta))}",
                        color = TvColors.OnSurface, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.weight(1f))
                    PromptText("Release to seek   ·   {Back} ${LocalStrings.current["common_cancel"]}",
                        color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge)
                    return@Row
                }
                val strings = LocalStrings.current
                TransportButton(MediaGlyph.SeekBack, "Back ${taps.backSeconds} seconds", TvAction.Left, taps.backSeconds) {
                    onSeek(-taps.backMs)
                }
                TransportButton(
                    if (isPlaying) MediaGlyph.Pause else MediaGlyph.Play,
                    strings[if (isPlaying) "player_controls_pause" else "common_play"],
                    TvAction.Select,
                    onClick = onToggle,
                )
                TransportButton(MediaGlyph.SeekForward, "Forward ${taps.forwardSeconds} seconds", TvAction.Right, taps.forwardSeconds) {
                    onSeek(taps.forwardMs)
                }
                Spacer(Modifier.weight(1f))
                PromptText(
                    text = (if (canHoldSpeed) "Hold {PlayPause} for 2×  ·  " else "") + "{Up}{Menu} ${strings["player_hud_options"]}  ·  " +
                        (if (down != null) "{Down} $down  ·  " else "") + "{Back} ${strings["common_back"]}",
                    color = TvColors.OnSurface,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun TransportButton(icon: MediaGlyph, description: String, action: TvAction, seconds: Int? = null, onClick: () -> Unit) {
    val primary = action == TvAction.Select
    val shape = RoundedCornerShape(50)
    Box(Modifier.size(if (primary) 58.dp else 52.dp).clickable(onClick = onClick)
        .background(if (primary) TvColors.FocusedContainer else TvColors.SelectedContainer, shape),
        contentAlignment = Alignment.Center) {
        MediaIcon(icon, if (primary) TvColors.FocusedContent else TvColors.OnSurface, Modifier.size(30.dp), description)
        if (seconds != null) Text("$seconds", Modifier.padding(top = 2.dp), color = TvColors.OnSurface,
            style = MaterialTheme.typography.labelSmall, fontSize = 11.sp, lineHeight = 12.sp)
        ControllerIcon(action, Modifier.align(Alignment.BottomEnd).offset(7.dp, 6.dp)
            .size(27.dp).background(TvColors.Background, shape))
    }
}

@Composable
internal fun PlaybackNotice(message: String) {
    // Messages from the server are plain text. Never interpret them as button prompts.
    Text(message, Modifier.background(TvColors.SurfaceElevated, RoundedCornerShape(14.dp))
        .padding(horizontal = 24.dp, vertical = 13.dp),
        style = MaterialTheme.typography.bodyLarge, color = TvColors.OnSurface,
        maxLines = 4, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun HudChip(label: String, marker: SkipPrompt? = null) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(TvColors.Scrim)
            .skipCountdown(marker)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (marker?.skipped == true) {
            Text("${marker.kind.name} skipped", color = TvColors.SecondaryText, style = MaterialTheme.typography.labelSmall)
        }
        PromptText(label, color = TvColors.OnSurface, style = MaterialTheme.typography.labelLarge)
    }
}

internal fun formatPlayerTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
    }
}
