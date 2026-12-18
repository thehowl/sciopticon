package org.siloserver.silo.linux.playback

import com.sun.net.httpserver.HttpExchange
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.siloserver.silo.network.localroute.LocalRoute
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

// Match Android's ParallelRange: the piece being written plus four queued pieces.
private const val CHUNK = 4 * 1024 * 1024
private const val CONNECTIONS = 4
private val openRange = Regex("bytes=([0-9]+)-")
private val strongTag = Regex("\"[^\"\\s]*\"")

internal fun HttpUrl.remoteVideoOrigin(): Boolean {
    val name = host.trimEnd('.')
    if (':' in name) {
        val prefix = name.substringBefore(':').toIntOrNull(16) ?: return false
        return prefix !in 0xfc00..0xfdff && prefix !in 0xfe80..0xfebf
    }
    return '.' in name && !name.endsWith(".local") && !name.endsWith(".localhost") &&
        !name.startsWith("127.") && !name.startsWith("169.254.") && !LocalRoute.isPrivateIPv4(name)
}

/** The local decoder sees one continuous response, even when a read-ahead request has to be retried. */
internal class ParallelRanges(base: OkHttpClient, private val transfers: MediaTransfers) {
    private val client = base.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).followRedirects(false).build()
    private val busy = AtomicBoolean()
    private val readers = Executors.newFixedThreadPool(CONNECTIONS) { task ->
        Thread(task, "silo-direct-read").apply { isDaemon = true }
    }

    @Volatile private var closed = false

    fun close() {
        closed = true
        readers.shutdownNow()
    }

    fun serve(request: Request, exchange: HttpExchange): Boolean {
        val range = request.header("Range")
        val start = if (range == null) 0L else openRange.matchEntire(range)?.groupValues?.get(1)?.toLongOrNull() ?: return false
        if (start > Long.MAX_VALUE - CHUNK || request.header("If-Range") != null || !busy.compareAndSet(false, true)) return false
        try {
            val probe = request.newBuilder().header("Range", "bytes=$start-${start + CHUNK - 1}").build()
            val first = try { client.newCall(probe).execute() } catch (e: IOException) {
                if (closed) throw e
                return false
            }
            first.use {
                val tag = first.header("ETag")?.takeIf(strongTag::matches) ?: return false
                val size = first.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: return false
                val end = minOf(start + CHUNK, size)
                if (size <= start || !first.matches(start, end, size, tag)) return false
                for (name in listOf("Content-Type", "ETag", "Last-Modified")) {
                    first.header(name)?.let { exchange.responseHeaders.add(name, it) }
                }
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                if (range != null) exchange.responseHeaders.set("Content-Range", "bytes $start-${size - 1}/$size")
                exchange.sendResponseHeaders(if (range == null) 200 else 206, size - start)
                // StreamProxy closes the exchange first. Closing just the body on a short
                // fixed-length response can leave the decoder waiting on a live socket.
                relay(request, first.body!!.byteStream(), exchange.responseBody, start, end, size, tag)
                return true
            }
        } finally {
            busy.set(false)
        }
    }

    private fun Response.matches(start: Long, end: Long, size: Long, tag: String) =
        code == 206 && header("ETag") == tag && body?.contentLength() == end - start &&
            header("Content-Range") == "bytes $start-${end - 1}/$size" && header("Content-Encoding", "identity") == "identity"

    private class ChangedFile : IOException("Direct Play file changed")

    private fun relay(request: Request, first: InputStream, output: OutputStream, start: Long, firstEnd: Long, size: Long, tag: String) {
        val queue = ArrayDeque<Pair<Call, FutureTask<ByteArray>>>()
        var next = firstEnd
        var position = start
        fun open(from: Long, last: String): Call {
            if (closed) throw InterruptedIOException("Playback stopped")
            return client.newCall(request.newBuilder()
                .header("Range", "bytes=$from-$last").header("If-Range", tag).build())
        }
        fun fill(limit: Int) {
            while (queue.size < limit && next < size) {
                val from = next
                val end = from + minOf(size - from, CHUNK.toLong())
                val call = open(from, (end - 1).toString())
                val task = FutureTask {
                    if (closed) throw InterruptedIOException("Playback stopped")
                    call.execute().use { response ->
                        if (!response.matches(from, end, size, tag)) {
                            val received = response.header("ETag")
                            if ((response.code == 200 || response.code == 206) && received != null && received != tag) throw ChangedFile()
                            throw IOException("Invalid media range")
                        }
                        val bytes = ByteArray((end - from).toInt())
                        val input = response.body!!.byteStream()
                        var offset = 0
                        while (offset < bytes.size) {
                            val n = input.read(bytes, offset, bytes.size - offset)
                            if (n < 0) throw EOFException()
                            transfers.activity()
                            offset += n
                        }
                        bytes
                    }
                }
                queue.addLast(call to task)
                readers.execute(task)
                next = end
            }
        }
        fun cancel() {
            queue.forEach { it.first.cancel() }
            queue.clear()
        }
        fun recover() {
            cancel()
            open(position, "").execute().use { response ->
                if (!response.matches(position, size, size, tag)) throw IOException("Cannot resume Direct Play")
                transfers.relay(response.body!!.byteStream(), output)
            }
        }
        try {
            // Small probes for metadata at the head and tail need no speculative reads.
            val buffer = ByteArray(32 * 1024)
            while (position < firstEnd) {
                val n = try { first.read(buffer) } catch (_: IOException) { -1 }
                if (n < 0) {
                    first.close()
                    return recover()
                }
                transfers.activity()
                output.write(buffer, 0, n)
                position += n
                if (position - start >= 64 * 1024) fill(CONNECTIONS - 1)
            }
            fill(CONNECTIONS)
            while (queue.isNotEmpty()) {
                val data = try {
                    queue.first().second.get()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Playback stopped")
                } catch (e: ExecutionException) {
                    val cause = e.cause
                    if (cause !is IOException || cause is ChangedFile) throw cause ?: e
                    return recover()
                }
                queue.removeFirst()
                fill(CONNECTIONS)
                output.write(data)
                position += data.size
            }
        } finally {
            cancel()
        }
    }
}
