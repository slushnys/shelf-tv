package dev.shelf.tv.net

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * One OkHttp stack for the whole app (Plex API, images, playback): one connection pool, so
 * keep-alive and TLS sessions to the server are reused everywhere. Derive per-use settings with
 * `Http.client.newBuilder()...build()`, which keeps the shared pool.
 */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
