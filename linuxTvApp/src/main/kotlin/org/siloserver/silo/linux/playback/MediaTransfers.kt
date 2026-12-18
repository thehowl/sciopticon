package org.siloserver.silo.linux.playback

import org.siloserver.silo.domain.player.SpeedTestMeter
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress

internal fun elapsedMs() = System.nanoTime() / 1_000_000L

/** One plan's upstream media reads. Decoder-side blocking is not link speed. */
internal class MediaTransfers {
    private class Span(val start: Long, var end: Long, var bytes: Long = 0, var blockedMs: Long = 0) {
        // Discard bursts and responses paced by the local decoder's read-ahead limit.
        val measurable get() = end - start >= 1_000 && blockedMs <= (end - start) / 10
    }
    private val spans = mutableListOf<Span>()
    private var address: InetAddress? = null
    private var changedNetwork = false
    @Volatile private var lastData = elapsedMs()
    @Volatile private var failure = false

    fun failed() { failure = true }
    // Parallel reads prove the link is alive, but cannot estimate a single stream's speed.
    fun activity() {
        lastData = elapsedMs()
        failure = false
    }
    fun silent(limitMs: Long) = failure || elapsedMs() - lastData >= limitMs

    @Synchronized
    fun connected(local: InetAddress) {
        if (address != null && address != local) changedNetwork = true
        address = local
    }

    fun relay(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(32 * 1024)
        var span: Span? = null
        try {
            while (true) {
                val n = try { input.read(buffer) } catch (e: IOException) {
                    failed()
                    throw e
                }
                if (n < 0) break
                val now = elapsedMs()
                lastData = now
                failure = false
                val current = span ?: Span(now, now).also { span = it; synchronized(this) { spans.add(it) } }
                synchronized(this) {
                    current.end = now
                    current.bytes += n
                }
                output.write(buffer, 0, n)
                synchronized(this) { current.blockedMs += elapsedMs() - now }
            }
        } finally {
            synchronized(this) {
                span?.let { if (!it.measurable) spans.remove(it) }
            }
        }
    }

    /** Count overlapping HLS reads once in time, retaining both bodies' bytes. */
    @Synchronized
    fun kbps(): Int? {
        if (changedNetwork) return null
        var end = Long.MIN_VALUE
        var ms = 0L
        var bytes = 0L
        for (span in spans.sortedBy { it.start }) {
            if (!span.measurable) continue
            ms += (span.end - maxOf(end, span.start)).coerceAtLeast(0)
            end = maxOf(end, span.end)
            bytes += span.bytes
        }
        if (ms == 0L) return null
        return (bytes * 8 / ms).takeIf { it >= SpeedTestMeter.MIN_KBPS }
            ?.coerceAtMost(SpeedTestMeter.MAX_KBPS.toLong())?.toInt()
    }
}
