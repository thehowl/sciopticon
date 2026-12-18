package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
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
    val label: String
        get() {
            val action = if (state is IntroAutoSkipState.Skipped) "Watch" else "Skip"
            val timer = state.secondsRemainingOrNull?.let { "   ${it}s" }.orEmpty()
            return "$action ${kind.wire}$timer"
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
        if (session.markers.ranges(kind).isEmpty()) continue
        val mode = when {
            inRoom -> IntroSkipMode.ASK
            kind == MarkerKind.Intro -> app.viewing.intro
            kind == MarkerKind.Recap && app.viewing.skipRecap -> IntroSkipMode.ALWAYS
            kind == MarkerKind.Credits && app.viewing.skipCredits -> IntroSkipMode.ALWAYS
            else -> IntroSkipMode.ASK
        }
        val controller = remember(session, kind) { IntroAutoSkipController(scope) }
        val active by rememberUpdatedState(running && prompt == null)
        DisposableEffect(controller, mode) {
            val time = snapshotFlow { position }
            val job = controller.observe(
                position = time,
                introRange = time.map { session.markers.occurrenceAt(kind, it) },
                mode = flowOf(mode),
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
