package de.openbahn.api.debug

import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BahnHttpDiagnosticsTest {
    @Test
    fun requestMetadataKeepsContentHeadersAndRedactsSecrets() {
        val request = Request.Builder()
            .url("https://int.bahn.de/web/api/angebote/fahrplan")
            .post("private itinerary data".toRequestBody("application/json".toMediaType()))
            .header("User-Agent", "Test Chrome Mobile")
            .header("Accept", "application/json")
            .header("Referer", "https://www.bahn.de/buchung/fahrplan/suche?token=private-referrer")
            .header("Cookie", "session=private-cookie")
            .header("Authorization", "Bearer private-token")
            .header("X-Correlation-ID", "private-request-correlation")
            .header("X-Unlisted", "private-other-header")
            .build()

        val line = formatBahnRequestHeaders(request)

        assertTrue(line.contains("Content-Type=application/json"))
        assertTrue(line.contains("User-Agent=Test Chrome Mobile"))
        assertTrue(line.contains("Referer=https://www.bahn.de/"))
        assertTrue(line.contains("Cookie=present"))
        assertTrue(line.contains("Authorization=present"))
        assertTrue(line.contains("X-Correlation-ID=present"))
        assertFalse(line.contains("private"))
        assertFalse(line.contains("X-Unlisted"))
    }

    @Test
    fun responseMetadataKeepsRateLimitHintsAndRedactsIdentifiers() {
        val headers = Headers.Builder()
            .add("Server", "AkamaiGHost")
            .add("Content-Type", "application/json")
            .add("Retry-After", "90")
            .add("Set-Cookie", "session=private-cookie")
            .add("X-Request-ID", "private-request")
            .build()

        val line = formatBahnResponseHeaders(headers)

        assertTrue(line.contains("Server=AkamaiGHost"))
        assertTrue(line.contains("Retry-After=90"))
        assertTrue(line.contains("Set-Cookie=present"))
        assertTrue(line.contains("X-Request-ID=present"))
        assertFalse(line.contains("private"))
    }
}
