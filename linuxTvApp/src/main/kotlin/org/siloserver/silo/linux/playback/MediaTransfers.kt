package org.siloserver.silo.linux.playback

import org.siloserver.silo.domain.player.SpeedTestMeter
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress

internal fun elapsedMs() = System.nanoTime() / 1_000_000L

/** One plan's upstream media reads. Decoder-side blocking is not link speed. */
internal class MediaTransfers(private val clock: () -> Long = ::elapsedMs) {
    private class Span(val start: Long, var end: Long = start, var bytes: Long = 0, var blockedMs: Long = 0) {
        // Discard bursts and responses paced by the local decoder's read-ahead limit.
        val measurable get() = end - start >= 1_000 && blockedMs <= (end - start) / 10

        fun read(now: Long, count: Int) {
            end = now
            bytes += count
        }
    }

    private class Transfer(start: Long) {
        val full = Span(start)
        var clean: Span? = null
    }

    private val transfers = mutableListOf<Transfer>()
    private val segments = mutableListOf<Span>()
    private var cleanSince = Long.MIN_VALUE
    @Volatile var address: InetAddress? = null
        private set
    private var changedNetwork = false
    @Volatile private var lastData = clock()
    @Volatile private var failure = false

    fun failed() { failure = true }
    // Parallel reads prove the link is alive, but cannot estimate a single stream's speed.
    fun activity() {
        lastData = clock()
        failure = false
    }
    fun silent(limitMs: Long) = failure || clock() - lastData >= limitMs

    @Synchronized
    fun connected(local: InetAddress) {
        if (address != null && address != local) changedNetwork = true
        address = local
    }

    // The controller restarts its clean clock after a stall, pause or outage.
    // Keep full-plan throughput for stall detection, including open requests.
    @Synchronized
    fun resetRecovery() {
        cleanSince = clock()
        segments.clear()
        for (transfer in transfers) transfer.clean = null
    }

    fun relay(input: InputStream, output: OutputStream, segmentStart: Long? = null) {
        val buffer = ByteArray(32 * 1024)
        var transfer: Transfer? = null
        try {
            while (true) {
                val n = try { input.read(buffer) } catch (e: IOException) {
                    failed()
                    throw e
                }
                if (n < 0) break
                val now = clock()
                lastData = now
                failure = false
                val current = synchronized(this) {
                    val request = transfer ?: Transfer(now).also { transfer = it; transfers.add(it) }
                    request.full.read(now, n)
                    // The first read after a reset anchors the clock; those bytes arrived before it.
                    val clean = request.clean
                    if (clean == null) request.clean = Span(now) else clean.read(now, n)
                    request
                }
                output.write(buffer, 0, n)
                synchronized(this) {
                    val blocked = clock() - now
                    current.full.blockedMs += blocked
                    current.clean?.let { it.blockedMs += blocked }
                }
            }
            // Only a completed HLS media segment can contribute a short sample.
            if (segmentStart != null) synchronized(this) {
                val full = transfer?.full ?: return
                val end = clock()
                if (segmentStart >= cleanSince && full.bytes >= 262_144 && end - segmentStart >= 10 &&
                    full.blockedMs <= (end - segmentStart) / 10) {
                    segments.add(Span(segmentStart, end, full.bytes))
                }
            }
        } finally {
            synchronized(this) {
                transfer?.let { if (!it.full.measurable && it.clean?.measurable != true) transfers.remove(it) }
            }
        }
    }

    @Synchronized
    fun kbps(): Int? = rate(transfers.map { it.full })

    /** Silo's connection_recovery_v1 requires two clean minutes before crediting a faster link. */
    @Synchronized
    fun headroomKbps(cleanPlayedMs: Long): Int? {
        if (cleanPlayedMs < 120_000 || changedNetwork) return null
        val sustained = rate(transfers.mapNotNull { it.clean })
        val burst = if (segments.size >= 8) rate(segments, segmented = true) else null
        return listOfNotNull(sustained, burst).maxOrNull()
    }

    /** Count overlapping HLS reads once in time, retaining both bodies' bytes. */
    private fun rate(spans: List<Span>, segmented: Boolean = false): Int? {
        if (changedNetwork) return null
        var end = Long.MIN_VALUE
        var ms = 0L
        var bytes = 0L
        for (span in spans.sortedBy { it.start }) {
            if (!segmented && !span.measurable) continue
            ms += (span.end - maxOf(end, span.start)).coerceAtLeast(0)
            end = maxOf(end, span.end)
            bytes += span.bytes
        }
        if (ms == 0L || segmented && ms < 100) return null
        // Short segments can arrive at burst speed. Match Android TV's 40% lower bound.
        val kbps = if (segmented) bytes * 8 * 4 / (ms * 10) else bytes * 8 / ms
        return kbps.takeIf { it >= SpeedTestMeter.MIN_KBPS }
            ?.coerceAtMost(SpeedTestMeter.MAX_KBPS.toLong())?.toInt()
    }
}
