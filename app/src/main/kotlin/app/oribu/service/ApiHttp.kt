package app.oribu.service

import app.oribu.BuildConfig
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The HTTP client of every API service: one queue per server only works if they all share it. */
internal object ApiHttp {
    private val minGapMs =
        mapOf(
            // 4 requests per second, shared by everyone using the bundled key.
            "api.igdb.com" to 260L,
            // 90 per minute.
            "graphql.anilist.co" to 700L,
            // 5 per second.
            "api.mangadex.org" to 210L,
            // 200 per minute.
            "en.wikipedia.org" to 310L,
            "pt.wikipedia.org" to 310L,
            // 1 per second.
            "openlibrary.org" to 1000L,
        )

    /** For the sources that ask apps to say who they are and how to reach them. */
    val userAgent = "Oribu/${BuildConfig.VERSION_NAME} (${AppUpdateChecker.repoUrl})"

    val client: OkHttpClient by lazy { OkHttpClient.Builder().addInterceptor(RequestPacer(minGapMs)).build() }

    /** The body of a successful answer. An error one must never be read as data: it would be saved. */
    fun text(
        provider: String,
        request: Request,
    ): String =
        client.newCall(request).execute().use { response ->
            errorReason(response.code)?.let { throw ApiException(provider, it, response.code) }
            response.body?.string().orEmpty()
        }

    internal fun errorReason(code: Int): ApiErrorReason? =
        when (code) {
            in 200..299 -> null
            401, 403 -> ApiErrorReason.UNAUTHORIZED
            404 -> ApiErrorReason.NOT_FOUND
            429 -> ApiErrorReason.RATE_LIMITED
            else -> ApiErrorReason.HTTP_ERROR
        }
}

/** Spaces out the requests to each server and retries once when it still answers 429. */
internal class RequestPacer(
    private val minGapMs: Map<String, Long>,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) : Interceptor {
    private val nextSlotMs = mutableMapOf<String, Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        waitForSlot(request.url.host)
        val response = chain.proceed(request)
        if (response.code != 429) return response
        val retryMs = (response.header("Retry-After")?.toLongOrNull() ?: 1L) * 1000
        // Someone may be looking at a loading screen: a longer wait is better shown as an error.
        if (retryMs !in 0..MAX_RETRY_WAIT_MS) return response
        response.close()
        sleep(retryMs)
        waitForSlot(request.url.host)
        return chain.proceed(request)
    }

    internal fun waitForSlot(host: String) {
        val gap = minGapMs[host] ?: return
        val wait =
            synchronized(nextSlotMs) {
                val now = nowMs()
                val slot = maxOf(now, nextSlotMs[host] ?: now)
                nextSlotMs[host] = slot + gap
                slot - now
            }
        if (wait > 0) sleep(wait)
    }

    private companion object {
        const val MAX_RETRY_WAIT_MS = 5_000L
    }
}
