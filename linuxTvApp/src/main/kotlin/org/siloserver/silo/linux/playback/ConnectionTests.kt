package org.siloserver.silo.linux.playback

import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.domain.player.SpeedTestMeter
import org.siloserver.silo.domain.player.SpeedTestMode
import org.siloserver.silo.domain.player.SpeedTestResult
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.model.playback.BUFFERING_QUALITY_V1_FEATURE
import org.siloserver.silo.model.playback.CONNECTION_SPEED_V1_FEATURE
import org.siloserver.silo.model.playback.PARALLEL_BANDWIDTH_PROBE_V1_FEATURE
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.apiv2.BandwidthProbeResponseV2
import org.siloserver.silo.network.apiv2.ParallelProbeDownload
import org.siloserver.silo.network.apiv2.PlaybackBandwidthProbeResultV2
import org.siloserver.silo.network.isSameHttpOrigin
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** NetworkManager reports metering for the interface used to reach this server. */
private data class Link(val address: InetAddress, val id: String, val transport: String, val metered: Boolean?)

private suspend fun link(url: String): Link? = runInterruptible(Dispatchers.IO) {
    try {
        val host = InetAddress.getByName(URI(url).host ?: return@runInterruptible null)
        // Selecting a route on a UDP socket sends no traffic.
        val local = DatagramSocket().use { it.connect(host, 443); it.localAddress }
        if (local.isLoopbackAddress) return@runInterruptible Link(local, "", "other", false)
        val device = NetworkInterface.getByInetAddress(local)?.name ?: return@runInterruptible null
        val process = ProcessBuilder("/usr/bin/nmcli", "-g", "GENERAL.TYPE,GENERAL.METERED,GENERAL.CON-UUID",
            "device", "show", device).apply {
            environment()["LC_ALL"] = "C"
            redirectError(ProcessBuilder.Redirect.DISCARD)
        }.start()
        val fields = try {
            if (!process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) return@runInterruptible null
            process.inputStream.bufferedReader().use { it.readLines() }
        } finally {
            process.destroy()
        }
        if (fields.size != 3) return@runInterruptible null
        val (type, cost, id) = fields
        val metered = when {
            type in listOf("gsm", "cdma") || cost.startsWith("yes") -> true
            type in listOf("wifi", "ethernet") && cost.startsWith("no") -> false
            else -> null
        }
        Link(local, id, type.takeIf { it == "wifi" || it == "ethernet" } ?: "other", metered)
    } catch (_: java.io.IOException) {
        null
    }
}

/** Observe NetworkManager events only while a connection check is active.
 * Re-read the route on changes; unrelated devices must not restart a test. */
private fun links(url: String) = channelFlow {
    val first = link(url)
    send(first)
    if (first?.address?.isLoopbackAddress == true) return@channelFlow
    val monitor = try {
        ProcessBuilder("/usr/bin/nmcli", "monitor").redirectError(ProcessBuilder.Redirect.DISCARD).start()
    } catch (_: java.io.IOException) {
        return@channelFlow
    }
    try {
        // Process pipes don't respond to thread interruption. Destroy the
        // process on cancellation so the blocking reader can finish.
        launch(Dispatchers.IO) {
            try {
                monitor.inputStream.bufferedReader().use { lines ->
                    while (lines.readLine() != null) send(link(url))
                }
            } catch (_: java.io.IOException) {
                // NetworkManager stopped or the monitor was cancelled.
            }
        }.join()
    } finally {
        monitor.destroy()
    }
}.distinctUntilChanged()

private data class Reading(
    val kbps: Int, val measured: Long, val settled: Boolean = false, val unsent: Boolean = false,
)

private fun timestamp(iso: String?) = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

/** Shell-owned automatic tests are cancelled by focus loss, navigation or a profile change. */
internal class ConnectionTests(private val app: SiloAppState) {
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var quietUntil = 0L
    private var owner: AuthScopeSnapshot? = null
    private var network: Link? = null
    private var lifetime = 0L
    private var targetKbps: Int? = null
    private var probe: Reading? = null
    private var playback: Reading? = null

    suspend fun metered() = app.tokenManager.snapshotCurrentScope()?.let { link(it.serverUrl)?.metered == true } == true

    fun clear() {
        owner = null
        network = null
        probe = null
        playback = null
    }

    private fun currentReadings() = listOfNotNull(probe, playback).filter {
        it.kbps in SpeedTestMeter.MIN_KBPS..SpeedTestMeter.MAX_KBPS && System.currentTimeMillis() - it.measured < lifetime
    }

    // Mirror Silo's recovery rule until the next connection read replaces this lower bound.
    fun noteRecovery(scope: AuthScopeSnapshot, address: InetAddress?, headroomKbps: Int, cleanPlayedMs: Long) {
        val reading = probe?.takeIf { it.settled } ?: return
        if (scope != owner || network?.metered != false || network?.address != address) return
        val now = System.currentTimeMillis()
        if (reading.measured > now - cleanPlayedMs || reading.kbps >= (targetKbps ?: Int.MAX_VALUE)) return
        if (headroomKbps * 4L >= reading.kbps * 5L) probe = Reading(headroomKbps, now)
    }

    suspend fun playbackStarting(scope: AuthScopeSnapshot): Int? {
        quietUntil = elapsedMs() + 60_000
        return currentEstimate(scope)
    }

    suspend fun currentEstimate(scope: AuthScopeSnapshot): Int? {
        if (owner != scope || network?.metered != false) return null
        val best = currentReadings().maxOfOrNull { it.kbps } ?: return null
        return best.takeIf { withTimeoutOrNull(350) { link(scope.serverUrl) } == network }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun run(manual: Boolean): String {
        val scope = app.tokenManager.snapshotCurrentScope()?.takeIf { !it.profileId.isNullOrBlank() && it.credentialGenerationId == null }
            ?: return "Choose a profile first."
        if (!manual) withTimeoutOrNull(1_000) { app.awaitPlaybackStop() }
        var initial = true
        // A network change cancels all readers. Only automatic checks restart.
        val checks = links(scope.serverUrl).mapLatest { route ->
            if (manual && !initial) return@mapLatest "The connection changed. Try again."
            initial = false
            if (route != network || scope != owner) clear()
            if (route?.metered == true) return@mapLatest "Tests are paused on metered networks."
            if (!manual && route?.metered != false) return@mapLatest ""
            try {
                checkConnection(scope, route, manual)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "The speed test failed. Check your connection."
            }
        }
        if (manual) return checks.first()
        checks.collect()
        return ""
    }

    private suspend fun checkConnection(scope: AuthScopeSnapshot, route: Link?, manual: Boolean): String {
        val api = app.playbackApi
        val response = api.capabilities(scope)
        if (response !is ApiResult.Success) return response.displayError()
        val caps = response.data
        val advertised = caps.bandwidthProbeUrl
        if (!caps.allowed || CONNECTION_SPEED_V1_FEATURE !in caps.features || advertised.isNullOrBlank()) {
            return "This server doesn't support connection testing."
        }
        lifetime = TimeUnit.SECONDS.toMillis(caps.bandwidthProbeMaxAgeSeconds?.takeIf { it > 0 } ?: 604_800)
        val target = caps.bandwidthProbeTargetKbps?.takeIf { it > 0 }
        if (!manual) {
            if (BUFFERING_QUALITY_V1_FEATURE !in caps.features) return ""
            val result = api.connection(scope)
            if (result !is ApiResult.Success) return ""
            val stored = result.data
            val now = System.currentTimeMillis()
            fun reading(kbps: Int, date: String?, settled: Boolean = false): Reading? {
                val measured = timestamp(date)?.coerceAtMost(now) ?: return null
                return Reading(kbps, measured, settled)
            }
            owner = scope
            network = route
            targetKbps = target
            val storedProbe = stored.probe?.let { reading(it.kbps, it.measuredAt, !it.lowerBound) }
            // Only a newer result without a server response survives a fresh read.
            probe = probe?.takeIf { it.unsent && it.measured > (storedProbe?.measured ?: 0L) } ?: storedProbe
            playback = stored.playbackSample?.let { reading(it.kbps, it.measuredAt) }
            if (!caps.bandwidthProbeAutomatic) return ""
            val retest = timestamp(stored.retestAfter)
            if (retest != null && retest > now) {
                delay(retest - now)
                return checkConnection(scope, route, false)
            }
            if (retest == null && currentReadings().any { it.settled || target == null || it.kbps >= target }) return ""
            // A fresh start can already use the reading; only the download waits.
            delay(maxOf(5_000, quietUntil - elapsedMs()))
            if ((retryAt[scope.serverId] ?: 0L) > elapsedMs()) return ""
        }
        if (link(scope.serverUrl) != route || app.tokenManager.snapshotCurrentScope() != scope) {
            return "The connection changed. Try again."
        }
        val mode = when {
            !manual -> SpeedTestMode.QUICK
            PARALLEL_BANDWIDTH_PROBE_V1_FEATURE in caps.features -> SpeedTestMode.BASELINE
            else -> SpeedTestMode.ACCURATE
        }
        val url = URLBuilder(scope.serverUrl).apply {
            takeFrom(advertised)
            parameters["size"] = mode.requestBytes.toString()
        }.buildString()
        if (!isSameHttpOrigin(scope.serverUrl, url)) return "The test address doesn't match this server."
        return measure(scope, route, mode, target, url)
    }

    private suspend fun measure(
        scope: AuthScopeSnapshot, route: Link?, mode: SpeedTestMode, target: Int?, url: String,
    ): String = coroutineScope {
        val manual = mode != SpeedTestMode.QUICK
        val api = app.playbackApi
        val meter = SpeedTestMeter(mode, target)
        var parallel: ParallelProbeDownload? = null
        // The deadline includes response headers and redirects. A refusal
        // completes the wait too, so its status reaches the viewer immediately.
        val started = CompletableDeferred<Unit>()
        val transfer = async(Dispatchers.IO) {
            api.bandwidthProbe(scope, url) { response ->
                when (response) {
                    is BandwidthProbeResponseV2.RateLimited -> {
                        retryAt[scope.serverId] = elapsedMs() + response.retryAfterSeconds * 1_000L
                        "Try again in ${response.retryAfterSeconds} seconds."
                    }
                    is BandwidthProbeResponseV2.Unavailable -> "The server couldn't provide a test stream."
                    is BandwidthProbeResponseV2.Body -> {
                        if (mode == SpeedTestMode.BASELINE) parallel = response.parallel
                        val buffer = ByteArray(64 * 1024)
                        var count: Int
                        do {
                            ensureActive()
                            count = response.read(buffer)
                        } while (count == 0)
                        if (count < 0) return@bandwidthProbe "The server sent no data."
                        val origin = elapsedMs()
                        started.complete(Unit)
                        meter.onBytes(0, count.toLong())
                        var remaining = mode.requestBytes - count
                        withTimeoutOrNull(mode.maxMs) {
                            while (!meter.stopped && remaining > 0) {
                                ensureActive()
                                count = response.read(buffer)
                                val now = elapsedMs() - origin
                                if (count < 0) meter.onEnd(now) else {
                                    meter.onBytes(now, minOf(remaining, count.toLong()))
                                    remaining -= count
                                }
                            }
                            if (remaining <= 0) meter.onEnd(elapsedMs() - origin)
                        }
                        meter.advanceTo(mode.maxMs)
                        ""
                    }
                }
            }.also { started.complete(Unit) }
        }
        if (withTimeoutOrNull(SpeedTestMeter.FIRST_BYTE_DEADLINE_MS) { started.await() } == null) {
            transfer.cancel()
            return@coroutineScope "Timed out waiting for data."
        }
        val failure = transfer.await()
        if (failure.isNotBlank()) return@coroutineScope failure
        val sample = meter.result() ?: return@coroutineScope "Not enough data for a reliable result."
        if (link(scope.serverUrl) != route || app.tokenManager.snapshotCurrentScope() != scope) {
            return@coroutineScope "The connection changed. Try again."
        }
        val report = PlaybackBandwidthProbeResultV2(sample.kbps, sample.bytes, sample.durationMs,
            transport = route?.transport ?: "other", lowerBound = true.takeIf { sample.lowerBound }, manual = true.takeIf { manual })
        val result = api.reportBandwidthProbe(scope, report)
        val saved = result is ApiResult.Success
        if (saved || result is ApiResult.NetworkError) {
            owner = scope
            network = route
            targetKbps = target
            probe = Reading(sample.kbps, System.currentTimeMillis(), !sample.lowerBound, unsent = !saved)
            if (manual) playback = null
        }
        app.trace("connection-test:kbps=${sample.kbps}:saved=$saved:mode=$mode")
        // The parallel result is a local comparison only. Preserve the baseline even on failure.
        val extra = parallel?.takeIf { link(scope.serverUrl) == route }?.let { compare(it, scope.serverId) }
        val speed = "%.1f Mbps".format(sample.kbps / 1000.0)
        (if (sample.lowerBound) "At least $speed" else speed) +
            (if (saved) "    ·    Saved for automatic quality" else "    ·    Couldn't save the result") +
            (extra?.let { "\nFour connections: %.1f Mbps".format(it.kbps / 1000.0) } ?: "")
    }

    /** All four readers share one clock and one dispatcher, including connection setup. */
    private suspend fun compare(download: ParallelProbeDownload, serverId: String): SpeedTestResult? = try {
        withContext(Dispatchers.IO.limitedParallelism(1)) {
            val mode = SpeedTestMode.PARALLEL
            val meter = SpeedTestMeter(mode, null)
            val group = UUID.randomUUID().toString()
            val received = LongArray(4)
            val origin = elapsedMs()
            val complete = withTimeoutOrNull(mode.maxMs) {
                received.indices.map { index ->
                    async {
                        download.download(group) { body ->
                            if (body is BandwidthProbeResponseV2.RateLimited) {
                                retryAt[serverId] = elapsedMs() + body.retryAfterSeconds * 1_000L
                            }
                            require(body is BandwidthProbeResponseV2.Body)
                            val buffer = ByteArray(64 * 1024)
                            while (!meter.stopped && received[index] < SpeedTestMode.BASELINE.requestBytes) {
                                currentCoroutineContext().ensureActive()
                                val count = body.read(buffer)
                                require(count >= 0)
                                received[index] += count
                                meter.onBytes(elapsedMs() - origin, count.toLong())
                            }
                        }
                    }
                }.awaitAll()
            }
            if (complete == null) meter.advanceTo(mode.maxMs) else meter.onEnd(elapsedMs() - origin)
            meter.result()?.takeIf { received.all { it > 0 } }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
