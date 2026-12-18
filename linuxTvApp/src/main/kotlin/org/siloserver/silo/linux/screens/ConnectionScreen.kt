package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.domain.player.SpeedTestMeter
import org.siloserver.silo.domain.player.SpeedTestMode
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.playback.CONNECTION_SPEED_V1_FEATURE
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.apiv2.BandwidthProbeResponseV2
import org.siloserver.silo.network.apiv2.PlaybackBandwidthProbeResultV2
import org.siloserver.silo.network.isSameHttpOrigin
import org.siloserver.silo.repository.PlaybackConnectionRepository
import org.siloserver.silo.repository.PlaybackConnectionSettings

private enum class ConnectionAction { Refresh, Test, Reset }

@Composable
internal fun ConnectionScreen(app: SiloAppState) {
    val repository = remember { PlaybackConnectionRepository(app.playbackApi, app.tokenManager) }
    var status by remember { mutableStateOf<PlaybackConnectionSettings?>(null) }
    var action by remember { mutableStateOf<ConnectionAction?>(ConnectionAction.Refresh) }
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(action) {
        val operation = action ?: return@LaunchedEffect
        result = when (operation) {
            ConnectionAction.Refresh -> null
            ConnectionAction.Test -> try {
                withContext(Dispatchers.IO) { measure(app) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "The speed test failed. Check your connection."
            }
            ConnectionAction.Reset -> {
                val reset = repository.resetLearnedLimit()
                if (reset is ApiResult.Success) "Learned limit cleared." else reset.displayError("Couldn't clear the limit.")
            }
        }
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
        result?.let { add(it) }
        if (isEmpty()) add("Test the connection to your server to help Silo choose video quality.")
    }.joinToString("\n")
    val options = buildList {
        if (canTest) add(TvOption("Test speed    ·    Up to 1 GB") { action = ConnectionAction.Test })
        if (connection?.learnedLimit != null) add(TvOption("Clear learned limit") { confirm = true })
        add(TvOption("Refresh") { action = ConnectionAction.Refresh })
        add(TvOption("Back") { app.back() })
    }
    TvOptionList("Connection speed", options, { app.back() }, hint)
}

private suspend fun measure(app: SiloAppState): String {
    val scope = app.tokenManager.snapshotCurrentScope()?.takeIf { !it.profileId.isNullOrBlank() }
        ?: return "Choose a profile first."
    val api = app.playbackApi
    val response = api.capabilities(scope)
    if (response !is ApiResult.Success) return response.displayError()
    val caps = response.data
    val advertised = caps.bandwidthProbeUrl
    if (!caps.allowed || CONNECTION_SPEED_V1_FEATURE !in caps.features || advertised.isNullOrBlank()) {
        return "This server doesn't support connection testing."
    }
    val mode = SpeedTestMode.ACCURATE
    val url = URLBuilder(scope.serverUrl).apply {
        takeFrom(advertised)
        parameters["size"] = mode.requestBytes.toString()
    }.buildString()
    if (!isSameHttpOrigin(scope.serverUrl, url)) return "The test address doesn't match this server."
    val meter = SpeedTestMeter(mode, caps.bandwidthProbeTargetKbps)
    val started = System.nanoTime()
    val failure = withTimeoutOrNull(SpeedTestMeter.FIRST_BYTE_DEADLINE_MS + mode.maxMs) {
        api.bandwidthProbe(scope, url) { download ->
            when (download) {
                is BandwidthProbeResponseV2.RateLimited -> "Try again in ${download.retryAfterSeconds} seconds."
                is BandwidthProbeResponseV2.Unavailable -> "The server couldn't provide a test stream."
                is BandwidthProbeResponseV2.Body -> {
                    val buffer = ByteArray(64 * 1024)
                    val remaining = SpeedTestMeter.FIRST_BYTE_DEADLINE_MS - (System.nanoTime() - started) / 1_000_000
                    val first = withTimeoutOrNull(remaining) {
                        var count: Int
                        do { count = download.read(buffer) } while (count == 0)
                        count
                    } ?: return@bandwidthProbe "Timed out waiting for data."
                    if (first < 0) return@bandwidthProbe "The server sent no data."
                    val origin = System.nanoTime()
                    meter.onBytes(0, first.toLong())
                    withTimeoutOrNull(mode.maxMs) {
                        while (!meter.stopped) {
                            currentCoroutineContext().ensureActive()
                            val count = download.read(buffer)
                            val now = (System.nanoTime() - origin) / 1_000_000
                            if (count < 0) meter.onEnd(now) else meter.onBytes(now, count.toLong())
                        }
                    }
                    meter.advanceTo(mode.maxMs)
                    ""
                }
            }
        }
    } ?: return "The server took too long to respond."
    if (failure.isNotBlank()) return failure
    val sample = meter.result() ?: return "Not enough data for a reliable result."
    val report = PlaybackBandwidthProbeResultV2(sample.kbps, sample.bytes, sample.durationMs,
        transport = "other", lowerBound = true.takeIf { sample.lowerBound }, manual = true)
    val saved = api.reportBandwidthProbe(scope, report) is ApiResult.Success
    app.trace("connection-test:kbps=${sample.kbps}:saved=$saved")
    val speed = "%.1f Mbps".format(sample.kbps / 1000.0)
    return (if (sample.lowerBound) "At least $speed" else speed) +
        if (saved) "    ·    Saved for automatic quality" else "    ·    Couldn't save the result"
}
