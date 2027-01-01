package de.openbahn.api

import de.openbahn.api.debug.OpenBahnDebugLog
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpHeaders
import java.io.IOException
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes optional calls so a failed probe can stop already queued work. */
internal class OptionalRequestBackoff(
    private val tag: String,
    private val service: String,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val lock = Mutex()
    private val paused = MutableStateFlow(false)
    val isPaused = paused.asStateFlow()
    private var resumeAtNanos = 0L
    private var failures = 0

    suspend fun <T> run(request: suspend () -> T): T? = lock.withLock {
        if (paused.value && nowNanos() - resumeAtNanos < 0) return@withLock null
        try {
            request().also {
                if (paused.value) OpenBahnDebugLog.d(tag, "$service available again")
                failures = 0
                paused.value = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = when (e) {
                is DbApiException -> e.errorCode.removePrefix("HTTP_").toIntOrNull()
                is ResponseException -> e.response.status.value
                else -> null
            }
            if (e is DbApiBlockedException || e is IOException ||
                status == 403 || status == 429 || status == 452 || (status != null && status in 500..599)
            ) {
                failures = (failures + 1).coerceAtMost(4)
                val retryAfter = when (e) {
                    is DbApiException -> e.retryAfter
                    is ResponseException -> e.response.headers[HttpHeaders.RetryAfter]
                    else -> null
                }
                val seconds = maxOf(120L shl (failures - 1), retryAfterSeconds(retryAfter) ?: 0L)
                    .coerceAtMost(TimeUnit.DAYS.toSeconds(1))
                resumeAtNanos = nowNanos() + TimeUnit.SECONDS.toNanos(seconds)
                paused.value = true
                val cause = status?.let { "HTTP $it" } ?: e.javaClass.simpleName
                OpenBahnDebugLog.w(tag, "$service paused for ${seconds}s ($cause)")
            }
            throw e
        }
    }

    private fun retryAfterSeconds(value: String?): Long? {
        if (value == null) return null
        return value.trim().toLongOrNull() ?: runCatching {
            val retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
            Duration.between(java.time.Instant.now(), retryAt.toInstant()).seconds
        }.getOrNull()
    }
}
