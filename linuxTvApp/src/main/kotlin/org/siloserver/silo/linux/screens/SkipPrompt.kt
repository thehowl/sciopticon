package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.siloserver.silo.domain.player.IntroAutoSkipController
import org.siloserver.silo.domain.player.IntroAutoSkipState
import org.siloserver.silo.domain.player.IntroSkipMode
import org.siloserver.silo.domain.player.MarkerKind
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.DesktopPlaybackSession

internal class SkipPrompt(
    val kind: MarkerKind,
    val controller: IntroAutoSkipController,
    val state: IntroAutoSkipState,
) {
    val skipped = state is IntroAutoSkipState.Skipped
    val label = if (skipped) "Watch ${kind.wire}" else "Skip ${kind.wire}"
}

// Follow the controller's clock. Pausing freezes the countdown, and a
// returning offer has no time limit. Only the background needs each frame.
@Composable
internal fun Modifier.skipCountdown(prompt: SkipPrompt?): Modifier {
    val seconds = prompt?.state?.secondsRemainingOrNull ?: return this
    val controller = prompt.controller
    val run by controller.countdownRun.collectAsState()
    val running by controller.timerRunning.collectAsState()
    val fill = remember(controller) { mutableFloatStateOf(0f) }
    LaunchedEffect(controller, run, running) {
        val total = controller.totalCountdownSeconds.toFloat()
        val from = 1f - seconds / total
        fill.floatValue = from
        if (!running) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (fill.floatValue < 1f) {
            val elapsed = withFrameMillis { it - start }
            fill.floatValue = (from + elapsed / (total * 1_000)).coerceAtMost(1f)
        }
    }
    return drawBehind {
        drawRect(Color.White.copy(alpha = .14f), size = size.copy(width = size.width * fill.floatValue))
    }
}

@Composable
internal fun skipPrompt(
    app: SiloAppState,
    session: DesktopPlaybackSession?,
    inRoom: Boolean,
    positionMs: Long,
    running: Boolean,
    controlsVisible: Boolean,
    seek: (Double) -> Unit,
): SkipPrompt? {
    if (session == null || session.audio != null) return null
    val position by rememberUpdatedState(positionMs / 1000.0)
    val controls by rememberUpdatedState(controlsVisible)
    val onSeek by rememberUpdatedState(seek)
    val scope = rememberCoroutineScope()
    var prompt: SkipPrompt? = null
    // Each marker kind retains its own decisions and undo timer. A room never auto-seeks.
    for (kind in MarkerKind.entries) {
        val ranges = session.markers.ranges(kind)
        if (ranges.isEmpty()) continue
        val mode = when {
            inRoom -> IntroSkipMode.ASK
            kind == MarkerKind.Intro -> app.viewing.intro
            kind == MarkerKind.Recap && app.viewing.skipRecap -> IntroSkipMode.ALWAYS
            kind == MarkerKind.Credits && app.viewing.skipCredits -> IntroSkipMode.ALWAYS
            else -> IntroSkipMode.ASK
        }
        // A mode change re-evaluates an active offer but preserves an earlier undo or dismissal.
        val controller = remember(session.sessionId, session.sourceFileId, kind, ranges) { IntroAutoSkipController(scope) }
        val active by rememberUpdatedState(running && prompt == null)
        val effectiveMode by rememberUpdatedState(mode)
        DisposableEffect(controller) {
            val time = snapshotFlow { position }
            val job = controller.observe(
                position = time,
                introRange = time.map { session.markers.occurrenceAt(kind, it) },
                mode = snapshotFlow { effectiveMode },
                introKey = flowOf(session.sessionId),
                onSeek = {
                    // Like Android TV, resolve an automatic recap immediately so rewinding can play it.
                    if (kind == MarkerKind.Recap) controller.dismiss()
                    onSeek(it)
                },
                playbackActive = snapshotFlow { active },
                controlsVisible = snapshotFlow { controls },
            )
            onDispose {
                job.cancel()
                controller.reset()
            }
        }
        val state by controller.state.collectAsState()
        LaunchedEffect(kind, state::class) {
            if (state.isVisible) app.trace("skip-prompt:${kind.wire}:${state::class.simpleName}")
        }
        if (prompt == null && state.isVisible) prompt = SkipPrompt(kind, controller, state)
    }
    return prompt
}
