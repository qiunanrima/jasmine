package com.fourkhd

import java.time.Duration

data class FourKhdConfig(
    val baseUrl: String = FourKhdConstants.DEFAULT_BASE_URL,
    val connectTimeout: Duration = Duration.ofSeconds(20),
    val readTimeout: Duration = Duration.ofSeconds(30),
    val writeTimeout: Duration = Duration.ofSeconds(30),
    val userAgent: String = FourKhdConstants.DEFAULT_USER_AGENT,
    val enableLogging: Boolean = false,
) {
    fun normalizedBaseUrl(): String = baseUrl.trim().trimEnd('/')
}
