package com.fourkhd

sealed class FourKhdResult<out T> {
    data class Success<out T>(val data: T, val httpCode: Int = 200) : FourKhdResult<T>()
    data class Failure(
        val httpCode: Int?,
        val message: String? = null,
        val rawBody: String? = null,
        val cause: Throwable? = null,
        val requestUrl: String? = null,
        val retryAfter: String? = null,
    ) : FourKhdResult<Nothing>()

    val isSuccess: Boolean get() = this is Success

    fun getOrThrow(): T = when (this) {
        is Success -> data
        is Failure -> throw (cause as? FourKhdRateLimitException ?: IllegalStateException(message ?: "4KHD request failed", cause))
    }

    fun getOrNull(): T? = (this as? Success)?.data

    inline fun <R> map(transform: (T) -> R): FourKhdResult<R> = when (this) {
        is Success -> try {
            Success(transform(data), httpCode)
        } catch (error: Exception) {
            Failure(httpCode, error.message, cause = error)
        }
        is Failure -> this
    }
}
