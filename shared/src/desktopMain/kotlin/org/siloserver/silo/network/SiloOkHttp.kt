package org.siloserver.silo.network

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Desktop OkHttp foundation shared by Ktor API clients and artwork fetches. */
object SiloOkHttp {
    val connectionPool = ConnectionPool(32, 5, TimeUnit.MINUTES)

    fun newDispatcher(): Dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    val imageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(newDispatcher())
            .connectionPool(connectionPool)
            .siloUserAgent()
            .build()
    }
}
