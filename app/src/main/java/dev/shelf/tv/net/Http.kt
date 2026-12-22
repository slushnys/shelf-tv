package dev.shelf.tv.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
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

/**
 * Blocking OkHttp call on the IO pool that is cancelled together with the calling coroutine (a plain execute() would keep
 * running after its caller was cancelled). The same as PlexClient's own, for the clients that came after it.
 */
suspend fun <T> OkHttpClient.await(req: Request, read: (Response) -> T): T = coroutineScope {
    val call = newCall(req)
    val work = async(Dispatchers.IO) { call.execute().use(read) }
    try {
        work.await()
    } catch (e: CancellationException) {
        call.cancel()
        throw e
    }
}
