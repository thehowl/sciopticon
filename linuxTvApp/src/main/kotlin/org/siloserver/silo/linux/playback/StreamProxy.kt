package org.siloserver.silo.linux.playback

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.siloserver.silo.network.ANONYMOUS_USER_AGENT
import org.siloserver.silo.network.SiloUserAgent
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * VLC can't send arbitrary Silo headers. Give VLC opaque loopback paths for
 * the selected stream and its playlist entries. Only the original stream
 * origin may receive the session headers, including on HTTP redirects.
 */
class StreamProxy(source: String, headers: Map<String, String>, originalVideo: Boolean = false) : AutoCloseable {
    private val origin = source.toHttpUrl()
    private val targets = ConcurrentHashMap<String, HttpUrl>()
    private val paths = ConcurrentHashMap<HttpUrl, String>()
    private val subtitles = ConcurrentHashMap.newKeySet<HttpUrl>()
    internal val transfers = MediaTransfers()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val target = request.url
            if (target !in subtitles) chain.connection()?.socket()?.localAddress?.let(transfers::connected)
            val trusted = target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port
            val outgoing = request.newBuilder().header("User-Agent", SiloUserAgent.value)
            headers.forEach { (name, value) ->
                if (!name.equals("Host", ignoreCase = true) && value.isNotBlank()) {
                    if (trusted) outgoing.header(name, value) else outgoing.removeHeader(name)
                }
            }
            // Subtitles and HLS segments can also point directly to a different host.
            if (!trusted) outgoing.header("User-Agent", ANONYMOUS_USER_AGENT)
            chain.proceed(outgoing.build())
        }
        .build()

    private val ranges = if (originalVideo && origin.remoteVideoOrigin()) ParallelRanges(client, transfers) else null
    private val executor = Executors.newFixedThreadPool(8) { runnable ->
        Thread(runnable, "silo-stream-proxy").apply { isDaemon = true }
    }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 32).also { http ->
        http.executor = executor
        http.createContext("/s/") { exchange -> handle(exchange) }
        http.start()
    }
    val streamUrl = urlFor(origin)

    fun subtitleUrl(url: String): String = urlFor(url.toHttpUrl().also(subtitles::add))

    private fun urlFor(url: HttpUrl): String = paths.computeIfAbsent(url) {
        val path = "/s/${UUID.randomUUID()}"
        targets[path] = it
        "http://127.0.0.1:${server.address.port}$path"
    }

    private fun handle(exchange: HttpExchange) {
        var media = false
        try {
            val target = targets[exchange.requestURI.rawPath]
            if (target == null) {
                exchange.respondText(404, "unknown stream path")
                return
            }
            val method = exchange.requestMethod
            if (method != "GET" && method != "HEAD") {
                exchange.respondText(405, "unsupported method")
                return
            }
            val builder = Request.Builder().url(target).method(method, null)
                .header("Accept-Encoding", "identity")
            media = method == "GET" && target !in subtitles
            for (name in listOf("Range", "If-Range")) {
                exchange.requestHeaders.getFirst(name)?.let { builder.header(name, it) }
            }
            val request = builder.build()
            if (media && target == origin && ranges?.serve(request, exchange) == true) return
            val segmentStart = if (media && target != origin) elapsedMs() else null
            client.newCall(request).execute().use { response ->
                val body = response.body
                val url = response.request.url
                if (media && !response.isSuccessful) transfers.failed()
                if (method == "GET" && response.isSuccessful && body != null &&
                    isPlaylist(url.encodedPath, response.header("Content-Type"))
                ) {
                    val bytes = rewritePlaylist(body.string(), url).toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.responseHeaders.add("Cache-Control", "no-store")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                    return
                }
                for (name in listOf("Content-Type", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag")) {
                    response.header(name)?.let { exchange.responseHeaders.add(name, it) }
                }
                if (method == "HEAD" || body == null || body.contentLength() == 0L) {
                    response.header("Content-Length")?.let { exchange.responseHeaders.add("Content-Length", it) }
                    exchange.sendResponseHeaders(response.code, -1)
                } else {
                    exchange.sendResponseHeaders(response.code, body.contentLength().coerceAtLeast(0))
                    val output = exchange.responseBody
                    if (media && response.isSuccessful) {
                        val type = body.contentType()?.type
                        transfers.relay(body.byteStream(), output, segmentStart?.takeIf { type == "video" || type == "audio" })
                    } else body.byteStream().copyTo(output)
                }
            }
        } catch (_: IOException) {
            // VLC also closes the old connection here on a seek.
            if (exchange.responseCode < 0) {
                if (media) transfers.failed()
                runCatching { exchange.respondText(502, "stream relay error") }
            }
        } finally {
            exchange.close()
        }
    }

    private fun isPlaylist(path: String, contentType: String?): Boolean =
        contentType?.contains("mpegurl", ignoreCase = true) == true ||
            path.endsWith(".m3u8", ignoreCase = true) || path.endsWith(".m3u", ignoreCase = true)

    private fun rewritePlaylist(text: String, base: HttpUrl): String {
        fun resolve(reference: String) = base.resolve(reference)?.let(::urlFor) ?: reference
        val uriAttr = Regex("URI=\"([^\"]+)\"")
        return text.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> uriAttr.replace(line) { "URI=\"${resolve(it.groupValues[1])}\"" }
                else -> resolve(trimmed)
            }
        }
    }

    private fun HttpExchange.respondText(code: Int, message: String) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    override fun close() {
        ranges?.close()
        client.dispatcher.cancelAll()
        runCatching { server.stop(0) }
        client.connectionPool.evictAll()
        runCatching { executor.shutdownNow() }
    }
}
