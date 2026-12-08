package com.fourkhd

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** A FourKHD-only cooldown shared by its API, covers and reader/download image requests. */
class FourKhdRateLimitInterceptor internal constructor(
    private val elapsedMillis: () -> Long,
    private val wallClockMillis: () -> Long,
) : Interceptor {
    constructor() : this({ System.nanoTime() / 1_000_000 }, System::currentTimeMillis)

    private data class Cooldown(
        val started: Long,
        val duration: Long,
        val requestUrl: String,
        val retryAfter: String?,
        val contentType: String?,
        val responseChain: List<FourKhdHttpResponse>,
    )

    private val requestLock = ReentrantLock(true)
    private var cooldown: Cooldown? = null

    // Installed after inherited application interceptors: reject 429 before a challenge/replay
    // handler can act on it. The outer interceptor still guards cached/synthetic responses.
    internal val responseInterceptor = Interceptor { chain -> checkResponse(chain.proceed(chain.request())) }

    override fun intercept(chain: Interceptor.Chain): Response {
        // Wait only for another request's headers. Never sleep through a server cooldown.
        // Polling the lock makes pending OkHttp calls cancellable, including image requests.
        try {
            while (true) {
                if (chain.call().isCanceled()) throw InterruptedIOException("Canceled")
                if (requestLock.tryLock(100, TimeUnit.MILLISECONDS)) break
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted waiting for FourKHD request").apply { initCause(error) }
        }
        try {
            if (chain.call().isCanceled()) throw InterruptedIOException("Canceled")
            cooldown?.let { limited ->
                val remaining = limited.duration - (elapsedMillis() - limited.started).coerceAtLeast(0)
                if (remaining > 0) {
                    throw FourKhdRateLimitException(
                        limited.requestUrl,
                        limited.retryAfter,
                        remaining,
                        fromCooldown = true,
                        contentType = limited.contentType,
                        responseChain = limited.responseChain,
                    )
                }
                cooldown = null
            }
            return checkResponse(chain.proceed(chain.request()))
        } finally {
            requestLock.unlock()
        }
    }

    private fun checkResponse(response: Response): Response {
        if (response.code != 429) return response

        val retryAfter = response.header("Retry-After")
        val duration = retryAfterMillis(retryAfter, wallClockMillis())
        val url = response.request.url.toString()
        val contentType = response.header("Content-Type")
        val responseChain = generateSequence(response) { it.priorResponse }
            .map { FourKhdHttpResponse(it.request.url.toString(), it.code) }.toList().asReversed()
        cooldown = Cooldown(elapsedMillis(), duration, url, retryAfter, contentType, responseChain)
        response.close()
        // Throw before the generic image awaitSuccess helper discards response metadata.
        throw FourKhdRateLimitException(
            url,
            retryAfter,
            duration,
            fromCooldown = false,
            contentType = contentType,
            responseChain = responseChain,
        )
    }

    internal companion object {
        private const val DEFAULT_COOLDOWN_MILLIS = 30_000L

        fun retryAfterMillis(value: String?, nowMillis: Long): Long {
            val trimmed = value?.trim().orEmpty()
            val parsed = when {
                trimmed.isNotEmpty() && trimmed.all { it in '0'..'9' } -> {
                    val seconds = trimmed.toLongOrNull() ?: Long.MAX_VALUE
                    if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE else seconds * 1000
                }
                else -> parseHttpDate(trimmed, nowMillis)?.let { date ->
                    if (date <= nowMillis) 0L else Math.subtractExact(date, nowMillis)
                }
            }
            // A missing/invalid/expired/zero header must not cause an immediate retry loop.
            return parsed?.takeIf { it > 0 } ?: DEFAULT_COOLDOWN_MILLIS
        }

        private fun parseHttpDate(value: String, nowMillis: Long): Long? {
            runCatching {
                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }.getOrNull()?.let { return it }
            // HTTP recipients also accept the obsolete RFC 850 and asctime forms.
            val utc = TimeZone.getTimeZone("GMT")
            val windowStart = Calendar.getInstance(utc, Locale.US).apply {
                timeInMillis = nowMillis
                add(Calendar.YEAR, -50)
            }.time
            for (pattern in listOf("EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy")) {
                val format = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = utc
                    set2DigitYearStart(windowStart)
                }
                val position = ParsePosition(0)
                val date = format.parse(value, position)
                if (date != null && position.index == value.length) return date.time
            }
            return null
        }
    }
}

/** Metadata from the actual 429, also retained when a later request is blocked locally. */
class FourKhdRateLimitException(
    val requestUrl: String,
    val retryAfter: String?,
    val retryAfterMillis: Long,
    val fromCooldown: Boolean,
    val contentType: String? = null,
    val responseChain: List<FourKhdHttpResponse> = emptyList(),
) : IOException(
    "4KHD HTTP 429 from ${requestUrl.toHttpUrl().host}; " +
        "Retry-After: ${retryAfter ?: "missing"}; " +
        "retry in ${retryAfterMillis / 1000 + if (retryAfterMillis % 1000 == 0L) 0 else 1}s" +
        if (fromCooldown) " (local cooldown; no request sent)" else "",
)

/** Only URL/status metadata; response bodies, cookies and authorization headers are not retained. */
data class FourKhdHttpResponse(val requestUrl: String, val httpCode: Int)
