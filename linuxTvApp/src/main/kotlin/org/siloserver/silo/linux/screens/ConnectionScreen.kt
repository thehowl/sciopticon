package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.PlaybackConnectionRepository
import org.siloserver.silo.repository.PlaybackConnectionSettings

private enum class ConnectionAction { Refresh, Test, Reset }

@Composable
internal fun ConnectionScreen(app: SiloAppState) {
    val repository = remember {
        PlaybackConnectionRepository(app.playbackApi, app.tokenManager) {
            withTimeoutOrNull(1_000) { app.awaitPlaybackStop() }
        }
    }
    var status by remember { mutableStateOf<PlaybackConnectionSettings?>(null) }
    var action by remember { mutableStateOf<ConnectionAction?>(ConnectionAction.Refresh) }
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var metered by remember { mutableStateOf(false) }
    val interrupted = action == ConnectionAction.Test && !LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(action, interrupted) {
        val operation = action ?: return@LaunchedEffect
        if (interrupted) {
            result = "Test stopped while Sciopticon was in the background."
            action = null
            return@LaunchedEffect
        }
        result = when (operation) {
            ConnectionAction.Refresh -> null
            ConnectionAction.Test -> app.connectionTests.run(manual = true)
            ConnectionAction.Reset -> {
                val reset = repository.resetLearnedLimit()
                if (reset is ApiResult.Success) "Learned limit cleared." else reset.displayError("Couldn't clear the limit.")
            }
        }
        metered = app.connectionTests.metered()
        status = repository.settingsState()
        action = null
        app.trace("connection-settings:speed=${status?.connectionSpeed}:limit=${status?.connection?.learnedLimit != null}")
    }
    if (action != null) {
        RegisterTvInput { if (it == TvAction.Back) app.back() }
        LoadingView(if (action == ConnectionAction.Test) "Measuring connection speed…    {Back} Cancel" else "Checking connection…")
        return
    }
    if (confirm) {
        TvOptionList("Clear learned limit?", listOf(
            TvOption("Cancel") { confirm = false },
            TvOption("Clear limit") { confirm = false; action = ConnectionAction.Reset },
        ), { confirm = false }, "Silo will relearn the speed of this connection. Your saved bitrate preference stays the same.")
        return
    }
    val connection = status?.connection
    val canTest = status?.connectionSpeed == true
    val hint = buildList {
        if (status == null) add("Couldn’t load connection details.")
        else if (!canTest && connection == null) add("This server doesn’t support connection testing.")
        connection?.probe?.let {
            val prefix = if (it.lowerBound) "at least " else ""
            add("Last test: $prefix${formatPlaybackQualityBitrate(it.kbps) ?: "Unknown"}")
        }
        connection?.playbackSample?.let { add("Playback sample: ${formatPlaybackQualityBitrate(it.kbps) ?: "Unknown"}") }
        connection?.autoBudgetKbps?.let { add("Auto quality: ${formatPlaybackQualityBitrate(it) ?: "Unknown"}") }
        connection?.learnedLimit?.let { add("Learned limit: ${formatPlaybackQualityBitrate(it.kbps) ?: "Unknown"}") }
        if (metered) add("Speed tests are paused on metered networks.")
        result?.let { add(it) }
        if (isEmpty()) add("Test the connection to your server to help Silo choose video quality.")
    }.joinToString("\n")
    val options = buildList {
        if (canTest && !metered) add(TvOption("Test speed    ·    Up to 1 GB") { action = ConnectionAction.Test })
        if (connection?.learnedLimit != null) add(TvOption("Clear learned limit") { confirm = true })
        if (canTest) {
            val mode = if (app.viewing.autoTest) "On" else "Off"
            add(TvOption("Automatic speed tests    ·    $mode · Up to 100 MB") { app.viewing.toggleAutoTest() })
        }
        add(TvOption("Refresh") { action = ConnectionAction.Refresh })
        add(TvOption("Back") { app.back() })
    }
    TvOptionList("Connection speed", options, { app.back() }, hint)
}
