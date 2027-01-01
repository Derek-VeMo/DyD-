package com.example.data.remote

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp clients with warm DNS/TLS pools:
 * - [forApi] uses HTTP/2 multiplexing for ultra-fast InnerTube /player, /browse, and rules JSON calls.
 * - [forStreaming] uses HTTP/1.1 with dedicated parallel TCP sockets so multiple Range workers
 *   do not collapse onto a single throttled HTTP/2 connection on media CDNs.
 */
object SharedHttpClient {

    private val connectionPool = ConnectionPool(
        maxIdleConnections = 24,
        keepAliveDuration = 5,
        timeUnit = TimeUnit.MINUTES
    )

    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 48
        maxRequestsPerHost = 24
    }

    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            .dispatcher(sharedDispatcher)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun forStreaming(socketTimeoutSeconds: Int): OkHttpClient {
        val timeout = socketTimeoutSeconds.coerceIn(5, 30).toLong()
        return base.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout * 2, TimeUnit.SECONDS)
            .writeTimeout(timeout, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    fun forApi(timeoutSeconds: Long = 8L): OkHttpClient {
        val timeout = timeoutSeconds.coerceIn(4L, 20L)
        return base.newBuilder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
            .writeTimeout(timeout, TimeUnit.SECONDS)
            .callTimeout(timeout + 4L, TimeUnit.SECONDS)
            .build()
    }
}
