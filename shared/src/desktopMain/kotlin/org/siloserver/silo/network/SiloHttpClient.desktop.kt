package org.siloserver.silo.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

actual fun createPlatformHttpClient(
    retryOnConnectionFailure: Boolean,
    http1Only: Boolean,
): HttpClient = HttpClient(OkHttp) {
    engine {
        config {
            dispatcher(SiloOkHttp.newDispatcher())
            if (http1Only) protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            else connectionPool(SiloOkHttp.connectionPool)
            retryOnConnectionFailure(retryOnConnectionFailure)
        }
    }
    install(SiloUserAgentPlugin)
}
