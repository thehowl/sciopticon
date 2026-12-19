package org.siloserver.silo.network

import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** Desktop counterpart of the Android app's per-install User-Agent. */
object SiloUserAgent {
    @Volatile
    private var installed: String? = null

    val value: String get() = installed ?: ANONYMOUS_USER_AGENT

    fun install(product: String, version: String, build: String?, channel: String?) {
        installValue(
            format(
                product = product,
                version = version,
                build = build,
                channel = channel,
                androidRelease = null,
                device = listOfNotNull(
                    System.getProperty("os.name")?.trim(),
                    System.getProperty("os.arch")?.trim(),
                ).filter { it.isNotEmpty() }.distinct().joinToString(" "),
            ),
        )
    }

    internal fun installValue(agent: String) {
        installed = agent
    }

    internal fun format(
        product: String,
        version: String,
        build: String?,
        channel: String?,
        androidRelease: String?,
        device: String?,
    ): String {
        val comment = listOfNotNull(
            build?.let(::commentPart)?.let { "build $it" },
            channel?.let(::commentPart),
            androidRelease?.let(::commentPart)?.let { "Linux $it" },
            device?.let(::commentPart),
        )
        val agent = "${token(product, ANONYMOUS_USER_AGENT)}/${token(version, "unknown")}"
        return if (comment.isEmpty()) agent else "$agent (${comment.joinToString("; ")})"
    }

    private fun token(raw: String, fallback: String): String =
        raw.replace(NOT_TOKEN, "").ifEmpty { fallback }

    private fun commentPart(raw: String): String? =
        raw.replace(NOT_COMMENT, " ").trim().replace(SPACE_RUN, " ").ifEmpty { null }

    private val NOT_TOKEN = Regex("[^A-Za-z0-9.+_-]")
    private val NOT_COMMENT = Regex("""[^\x20-\x7E]|[();\\]""")
    private val SPACE_RUN = Regex(" {2,}")
}

internal val SiloUserAgentPlugin = createClientPlugin("SiloUserAgent") {
    onRequest { request, _ ->
        if (request.headers[HttpHeaders.UserAgent] == null) {
            request.headers[HttpHeaders.UserAgent] = SiloUserAgent.value
        }
    }
}

internal object SiloUserAgentInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header(HttpHeaders.UserAgent) != null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(HttpHeaders.UserAgent, SiloUserAgent.value).build())
    }
}

// OkHttp applies network interceptors again on each redirect, including port changes.
fun OkHttpClient.Builder.siloUserAgent(): OkHttpClient.Builder =
    addInterceptor(SiloUserAgentInterceptor).addNetworkInterceptor { chain ->
        val origin = chain.call().request().url
        val request = chain.request()
        val target = request.url
        val same = target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port
        chain.proceed(if (same) request else request.newBuilder().header(HttpHeaders.UserAgent, ANONYMOUS_USER_AGENT).build())
    }
