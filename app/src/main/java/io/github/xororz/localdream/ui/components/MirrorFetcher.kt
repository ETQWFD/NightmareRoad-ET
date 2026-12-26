package io.github.xororz.localdream.ui.components

import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/**
 * A Coil image request that carries several mirror URLs for the same bytes.
 *
 * et.269: the old FallbackImage tried URLs one after another. With a 10 s
 * connect timeout, one dead gh-proxy/raw host could delay a tile for 10–20 s
 * before the next mirror was even attempted. This fetcher starts the first
 * mirror immediately and only hedges the next one after a short delay, so a
 * healthy mirror costs exactly one request while a dead one fails over in
 * ~250 ms instead of 10 s. Successful hosts are remembered for the session;
 * later tiles try the fastest host first ("nearest node" by real latency).
 *
 * Coil still owns the memory/disk cache, so a tile loaded once is reused.
 */
data class MirrorRequest(val urls: List<String>) {
    override fun toString(): String = "mirror:" + urls.joinToString("|")
}

class MirrorFetcherFactory : Fetcher.Factory<MirrorRequest> {
    override fun create(data: MirrorRequest, options: Options, imageLoader: ImageLoader): Fetcher =
        MirrorFetcher(data.urls, options)
}

private class MirrorFetcher(
    private val urls: List<String>,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val candidates = urls.asSequence()
            .map(String::trim)
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .distinct()
            .toList()
        if (candidates.isEmpty()) return null
        // Prefer hosts that already answered this session. Unknown hosts keep
        // the configured order (gh-proxy, ghfast, jsDelivr, raw).
        val ordered = candidates.sortedByDescending { MirrorHealth.score(it) }

        return supervisorScope {
            val winner = CompletableDeferred<Attempt?>()
            val remaining = AtomicInteger(ordered.size)
            val jobs = mutableListOf<Job>()

            for ((index, url) in ordered.withIndex()) {
                if (index > 0) {
                    // Wait for the previous attempt; only start a hedge when it
                    // is still not done. This avoids six connections per tile.
                    val done = withTimeoutOrNull(HEDGE_DELAY_MS) { winner.await() }
                    if (done != null || winner.isCompleted) break
                }
                jobs += launch(Dispatchers.IO) {
                    val result = runCatching { fetchOne(url) }.getOrNull()
                    if (result != null) {
                        winner.complete(result)
                    } else if (remaining.decrementAndGet() == 0) {
                        winner.complete(null)
                    }
                }
            }

            val result = withTimeoutOrNull(RACE_TIMEOUT_MS) { winner.await() }
            jobs.forEach { it.cancel() }
            result?.let { attempt ->
                SourceResult(
                    source = ImageSource(Buffer().write(attempt.bytes), options.context),
                    mimeType = attempt.mime.takeIf { it.startsWith("image/") },
                    dataSource = DataSource.NETWORK,
                )
            }
        }
    }

    private suspend fun fetchOne(url: String): Attempt? =
        suspendCancellableCoroutine { cont ->
            val started = System.nanoTime()
            val call = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", "image/*")
                    .header("User-Agent", "NightmareRoad-ET/image")
                    .build(),
            )
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // A cancellation is not a host failure; do not poison the
                    // ranking with the losing side of a hedge.
                    if (cont.isActive) {
                        MirrorHealth.record(url, System.nanoTime() - started, false)
                        cont.resume(null)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!response.isSuccessful) {
                            if (cont.isActive) {
                                MirrorHealth.record(url, System.nanoTime() - started, false)
                                cont.resume(null)
                            }
                            return
                        }
                        val bytes = response.body?.bytes()
                        if (cont.isActive) {
                            if (bytes != null && bytes.size >= 64) {
                                MirrorHealth.record(url, System.nanoTime() - started, true)
                                cont.resume(
                                    Attempt(
                                        bytes,
                                        response.header("Content-Type") ?: "image/jpeg",
                                    ),
                                )
                            } else {
                                MirrorHealth.record(url, System.nanoTime() - started, false)
                                cont.resume(null)
                            }
                        }
                    }
                }
            })
        }

    private data class Attempt(val bytes: ByteArray, val mime: String)

    private companion object {
        // et.279: 3G 下 250ms 就对冲会同时拉起所有镜像，把带宽摊薄后反而
        // 全部超时；放宽到 900ms，并把单镜像与整体预算都延长。
        const val HEDGE_DELAY_MS = 900L
        const val RACE_TIMEOUT_MS = 26_000L
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/**
 * Per-session host latency ranking. A successful 16 KB thumb on ghfast in
 * 180 ms should make ghfast the first choice for the next 20 tiles; a dead
 * host gets a negative score and is no longer tried first.
 */
private object MirrorHealth {
    private val scores = ConcurrentHashMap<String, Long>()

    private fun host(url: String): String =
        runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { url }

    fun score(url: String): Long = scores[host(url)] ?: 0L

    fun record(url: String, elapsedNs: Long, ok: Boolean) {
        val ms = (elapsedNs / 1_000_000L).coerceAtLeast(0L)
        val delta = if (ok) (1_500L - ms.coerceAtMost(1_500L)).coerceAtLeast(1L) else -400L
        scores.merge(host(url), delta) { old, add -> old + add }
    }
}
