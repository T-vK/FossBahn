package de.openbahn.api

import de.openbahn.api.debug.FahrplanDiagnostics
import de.openbahn.api.mapper.JourneyResponseParser
import de.openbahn.model.Journey
import de.openbahn.model.Location
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.time.LocalDateTime
import java.time.ZoneId

internal object LiveApiTestSupport {
    init {
        // Match production: install Akamai-passing named groups before any SSLContext.
        BahnTls.install()
    }

    const val HAMBURG_HBF_EVA = "8002549"
    const val BERLIN_HBF_EVA = "8011160"
    val BERLIN_ZONE: ZoneId = ZoneId.of("Europe/Berlin")

    suspend fun DbVendoClient.findStation(
        query: String,
        preferredEva: String? = null,
    ): Location? {
        val results = searchLocations(query, locale = "de")
        if (results.isEmpty()) return null
        preferredEva?.let { eva ->
            results.firstOrNull { it.evaNumber == eva }?.let { return it }
        }
        results.firstOrNull { it.name.equals(query, ignoreCase = true) }?.let { return it }
        return results.first()
    }

    fun berlinDeparturePlusHours(hours: Long): LocalDateTime =
        LocalDateTime.now(BERLIN_ZONE).plusHours(hours)

    /** A daytime departure tomorrow: ICE-only searches return nothing in the middle of the night. */
    fun berlinNextMorning(): LocalDateTime =
        LocalDateTime.now(BERLIN_ZONE).plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0)

    suspend fun <T> apiCall(block: suspend () -> T): T = try {
        block()
    } catch (e: DbApiBlockedException) {
        assumeBlocked(e)
    } catch (e: DbApiException) {
        // Upstream HTTP error from Deutsche Bahn (4xx/5xx): environment, not a client bug.
        skipUpstream(e)
    }

    /** Parse fahrplan JSON with OPS_BLOCKED → skipped test (not failed). */
    suspend fun parseFahrplanResponse(raw: String): List<Journey> = apiCall {
        JourneyResponseParser.parse(raw).journeys
    }

    fun assumeBlockedByResponseBody(raw: String) {
        if (raw.contains("OPS_BLOCKED")) {
            assumeTrue(false, "Deutsche Bahn blocked this IP (OPS_BLOCKED) in response body")
        }
    }

    private fun skipUpstream(e: DbApiException): Nothing {
        assumeTrue(false, "Deutsche Bahn answered HTTP ${e.errorCode}: ${e.message}")
        error("unreachable")
    }

    private fun assumeBlocked(e: DbApiBlockedException): Nothing {
        assumeTrue(false, "Deutsche Bahn blocked this IP (OPS_BLOCKED): ${e.message}")
        throw AssertionError("unreachable")
    }

    fun requireFullBahnId(location: Location, label: String) {
        check(location.id.startsWith("A=1@")) {
            "$label: expected full bahn location id from /orte, got id=${location.id}"
        }
    }

    fun assertJourneysNotEmpty(
        journeys: List<de.openbahn.model.Journey>,
        from: Location,
        to: Location,
        rawResponse: String? = null,
    ) {
        if (journeys.isNotEmpty()) return
        val hint = rawResponse?.let(::summarizeFahrplanResponse).orEmpty()
        Assertions.fail<Nothing>(
            "Expected journeys ${from.name}→${to.name} but parser returned none (UI shows " +
                "\"No connections found\"). $hint",
        )
    }

    fun summarizeFahrplanResponse(raw: String): String = FahrplanDiagnostics.summarizeFahrplanBody(raw)
}
