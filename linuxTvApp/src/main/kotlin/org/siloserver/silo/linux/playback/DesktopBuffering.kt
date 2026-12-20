package org.siloserver.silo.linux.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.siloserver.silo.domain.player.BufferingPlanSummary
import org.siloserver.silo.domain.player.BufferingQualityController
import org.siloserver.silo.domain.player.BufferingQualityKey
import org.siloserver.silo.domain.player.BufferingQualityNotice
import org.siloserver.silo.domain.player.BufferingQualityPlan
import org.siloserver.silo.domain.player.BufferingQualityReplan
import org.siloserver.silo.domain.player.BufferingQualityRung
import org.siloserver.silo.domain.player.BufferingWaitCause
import org.siloserver.silo.domain.player.VideoFrameDrops
import org.siloserver.silo.domain.player.isViewerChangeTo
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.model.playback.CONNECTION_RECOVERY_V1_FEATURE
import org.siloserver.silo.model.playback.CONNECTION_SPEED_V1_FEATURE
import org.siloserver.silo.model.playback.PLAYBACK_PLAN_SUMMARY_V1_FEATURE
import org.siloserver.silo.model.playback.PLAYBACK_QUALITY_AUTO
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackRouteEventV3
import org.siloserver.silo.model.playback.QUALITY_REDUCTION_UNAVAILABLE_WARNING
import org.siloserver.silo.network.ApiResult
import uk.co.caprica.vlcj.player.base.State
import java.util.UUID

/** A title owns the controller across decoder replacements; each relay measures just one plan. */
internal class DesktopBuffering(private val app: SiloAppState, scope: CoroutineScope) {
    private var session: DesktopPlaybackSession? = null
    private var transfers: MediaTransfers? = null
    private var summaryJob: Job? = null
    private var previous by mutableStateOf<State?>(null)
    // Both players can still report PLAYING while the media clock is stuck.
    val waiting get() = previous == State.BUFFERING
    private var outage = false
    private var seeking = false
    private var lastTime = -1L
    private val drops = VideoFrameDrops()
    private var nextSample = 0L
    private var lowerHeights = emptyList<Int>()
    var adapting = false
    var replan: (BufferingQualityReplan) -> Unit = {}
    var notice: (BufferingQualityNotice) -> Unit = {}
    val controller = BufferingQualityController(
        scope, ::elapsedMs, { replan(it) }, { notice(it) }, ::report, ::throughput,
        onCleanWindowReset = { transfers?.resetRecovery() },
    )

    fun throughput() = transfers?.kbps()

    private fun DesktopPlaybackSession.key() =
        BufferingQualityKey(request.qualityPreference, request.bandwidthCapKbps, request.fileId)

    fun adopt(next: DesktopPlaybackSession, proxy: StreamProxy, party: Boolean) {
        if (next.audio != null) return
        val plan = next.plan
        val height = plan.effectiveRecipe.height ?: plan.source.height
        lowerHeights = if (party || next.request.qualityPreference != PLAYBACK_QUALITY_AUTO ||
            next.decoderMaxHeight != null || next.delivery == PlaybackDelivery.SERVER_TRANSCODE_HLS) emptyList()
        else plan.availableQualities.filter { !it.preservesSource && it.height in 1 until height }.map { it.height }
        drops.reset()
        nextSample = 0
        controller.setSuspended(party)
        controller.setMode(app.viewing.bufferingMode)
        if (session?.key().isViewerChangeTo(next.key(), adapting)) controller.onViewerQualityChange()
        // Adoption also reports the previous plan, so swap the relay only afterwards.
        controller.onPlanAdopted(BufferingQualityPlan(
            planId = UUID.randomUUID().toString(),
            serverPlanId = plan.planId,
            deliveredKbps = plan.effectiveRecipe.bitrateKbps?.takeIf { it > 0 } ?: plan.source.bitrateKbps.takeIf { it > 0 },
            quality = next.request.qualityPreference,
            videoHeight = height,
            availableQualities = plan.availableQualities.map { BufferingQualityRung(it.label, it.bitrateKbps) },
            qualityReductionUnavailable = plan.degradationWarnings.any { it.code == QUALITY_REDUCTION_UNAVAILABLE_WARNING },
            activeQuality = plan.activeQuality.takeIf { plan.activeQualityReported },
        ), controllerInitiated = adapting)
        adapting = false
        session = next
        transfers = proxy.transfers
        previous = null
        lastTime = -1L
        seeking = false
        outage = false
    }

    fun seek() {
        controller.onSeek()
        drops.reset()
        nextSample = 0
        seeking = true
        previous = null
        lastTime = -1L
    }

    fun sample(state: State, video: VideoEngine, monitorFrames: Boolean) {
        val active = session ?: return
        val time = video.timeMs()
        val advancing = lastTime >= 0 && time > lastTime
        lastTime = time
        val signal = when {
            state == State.PAUSED -> State.PAUSED
            state != State.PLAYING || !video.ready -> State.BUFFERING
            video.buffering && !advancing -> State.BUFFERING
            seeking && !advancing -> State.BUFFERING
            else -> State.PLAYING
        }
        val limit = if (active.hls) BufferingQualityController.OUTAGE_NO_DATA_SEGMENTED_MS
            else BufferingQualityController.OUTAGE_NO_DATA_MS
        val silent = signal == State.BUFFERING && transfers?.silent(limit) == true
        if (outage != silent) {
            outage = silent
            if (outage) controller.onTransportErrorStart() else controller.onTransportErrorEnd()
        }
        if (lowerHeights.isNotEmpty()) {
            if (signal != State.PLAYING || !monitorFrames || time < 0 || seeking) {
                drops.reset()
                nextSample = 0
            } else if (time >= nextSample) {
                nextSample = time + 1_000
                val stats = video.stats()
                if (drops.sample(time, stats.fps, stats.droppedFrames)) {
                    active.decoderHeight(app, lowerHeights)?.let { lower ->
                        app.trace("video-frame-drops:height=$lower")
                        controller.onSlowDecoder(lower)
                    }
                }
            }
        }
        if (signal == previous) return
        previous = signal
        when (signal) {
            State.PLAYING -> {
                seeking = false
                controller.onPlaying()
            }
            State.PAUSED -> controller.onPause()
            else -> controller.onWaiting(if (seeking) BufferingWaitCause.SEEK else BufferingWaitCause.NETWORK)
        }
        app.trace("buffering:$signal:seek=$seeking:outage=$silent")
    }

    fun stop(): Job? {
        controller.onPlaybackStopped()
        previous = null
        session = null
        transfers = null
        return summaryJob
    }

    private fun report(summary: BufferingPlanSummary) {
        val active = session ?: return
        val attempt = active.request.playbackAttemptId
        val supported = app.playbackRepository.playbackServerFeatures(attempt)
        if (PLAYBACK_PLAN_SUMMARY_V1_FEATURE !in supported) return
        val recovery = CONNECTION_RECOVERY_V1_FEATURE in supported
        val headroom = if (recovery) transfers?.headroomKbps(summary.cleanPlayedMs) else null
        if (headroom != null) {
            app.connectionTests.noteRecovery(active.owner, transfers?.address, headroom, summary.cleanPlayedMs)
        }
        val event = PlaybackRouteEventV3(
            playbackAttemptId = attempt, sessionId = active.sessionId,
            planId = summary.planId, planAttemptId = summary.adoptionId, planAttemptKey = active.plan.planAttemptKey,
            event = "plan_summary", outputContextId = active.request.clientPlaybackContext.output.outputContextId,
            diagnostics = buildMap {
                put("played_ms", summary.playedMs.toString())
                put("stall_count", summary.stallCount.toString())
                put("stall_total_ms", summary.stallTotalMs.toString())
                put("stall_longest_ms", summary.stallLongestMs.toString())
                put("buffering_mode", summary.mode.wireValue)
                put("buffering_action", summary.action.wireValue)
                summary.deliveredKbps?.let { put("delivered_kbps", it.toString()) }
                active.request.bandwidthEstimateKbps?.let { put("bandwidth_estimate_kbps", it.toString()) }
                if (CONNECTION_SPEED_V1_FEATURE in supported) throughput()?.let { put("throughput_kbps", it.toString()) }
                if (recovery) put("clean_played_ms", summary.cleanPlayedMs.toString())
                headroom?.let { put("headroom_kbps", it.toString()) }
            },
        )
        summaryJob = app.scope.launch {
            val result = app.playbackRepository.reportRouteEventV3(event, summary.adoptionId)
            app.trace("plan-summary:${summary.action.wireValue}:stalls=${summary.stallCount}:ok=${result is ApiResult.Success}")
        }
    }
}
