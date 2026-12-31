package de.openbahn.api.debug

import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Logs client-visible metadata at the transport boundary. The transport may add its own headers.
 * Never include query strings, bodies, or sensitive header values in the exportable log.
 */
internal class BahnHttpDiagnostics(
    private val transport: String,
    private val network: () -> String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host !in bahnHosts) return chain.proceed(request)

        val id = nextId.incrementAndGet()
        val path = "${request.url.host}${request.url.encodedPath}"
        val start = System.nanoTime()
        OpenBahnDebugLog.d(
            TAG,
            "#$id ${request.method} $path transport=$transport network=${network()} " +
                "clientHeaders={${formatBahnRequestHeaders(request)}}",
        )
        return try {
            chain.proceed(request).also { response ->
                val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                val tls = response.handshake?.tlsVersion?.javaName?.let { " tls=$it" }.orEmpty()
                OpenBahnDebugLog.d(
                    TAG,
                    "#$id HTTP ${response.code} protocol=${response.protocol}$tls elapsedMs=$elapsed " +
                        "responseHeaders={${formatBahnResponseHeaders(response.headers)}}",
                )
            }
        } catch (e: IOException) {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            OpenBahnDebugLog.w(TAG, "#$id transport failure=${e.javaClass.simpleName} elapsedMs=$elapsed")
            throw e
        }
    }

    private companion object {
        const val TAG = "BahnHttp"
        val nextId = AtomicLong(0)
        val bahnHosts = setOf("app.services-bahn.de", "int.bahn.de", "www.bahn.de")
    }
}

internal fun formatBahnRequestHeaders(request: Request): String = buildList {
    addHeaderValues(request.headers, listOf("User-Agent", "Accept", "Accept-Language", "Accept-Encoding"))
    val contentType = request.body?.contentType()?.toString() ?: request.header("Content-Type")
    contentType?.let { add("Content-Type=${safeValue(it)}") }
    for (name in listOf("Origin", "Referer")) {
        request.header(name)?.let { add("$name=${httpOrigin(it)}") }
    }
    addHeaderPresence(request.headers, listOf("Cookie", "Authorization", "X-Correlation-ID"))
}.joinToString(", ")

internal fun formatBahnResponseHeaders(headers: Headers): String = buildList {
    addHeaderValues(headers, listOf("Content-Type", "Content-Encoding", "Content-Length", "Server", "Date", "Retry-After"))
    addHeaderPresence(headers, listOf("Set-Cookie", "X-Request-ID", "X-Correlation-ID"))
}.joinToString(", ")

private fun MutableList<String>.addHeaderValues(headers: Headers, names: List<String>) {
    for (name in names) {
        val values = headers.values(name)
        if (values.isNotEmpty()) add("$name=${safeValue(values.joinToString(", "))}")
    }
}

private fun MutableList<String>.addHeaderPresence(headers: Headers, names: List<String>) {
    for (name in names) add("$name=${if (headers[name] == null) "absent" else "present"}")
}

private fun httpOrigin(value: String): String {
    val url = value.toHttpUrlOrNull() ?: return "present"
    return url.newBuilder().username("").password("").encodedPath("/").query(null).fragment(null).build().toString()
}

private fun safeValue(value: String): String = value.take(256).replace(Regex("[\\p{Cntrl}]"), " ")
