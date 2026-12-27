package de.openbahn.api

import de.openbahn.api.mapper.JourneyResponseParser
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.Location
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * End-to-end API parsing test without network: Hamburg Hbf → Berlin Hbf journey fixture.
 */
class DbVendoJourneyIntegrationTest {
  private val journeyJson =
        checkNotNull(javaClass.getResource("/dbweb-journey-hamburg-berlin.json")).readText()

    private val hamburg = Location(id = "8002549", name = "Hamburg Hbf", evaNumber = "8002549")
    private val berlin = Location(id = "8011160", name = "Berlin Hbf", evaNumber = "8011160")

    private fun clientWithFixture(): DbVendoClient {
        val engine = MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/angebote/fahrplan") -> respond(
                    content = journeyJson,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val http = HttpClient(engine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
            defaultRequest {
                headers.append("Accept", "application/json")
            }
        }
        return DbVendoClient(httpClient = http)
    }

    @Test
    fun searchJourneys_parsesHamburgToBerlinFixture() = runTest {
        val client = clientWithFixture()
        val journeys = client.searchJourneys(
            hamburg,
            berlin,
            JourneySearchOptions(),
            LocalDateTime.of(2026, 5, 30, 8, 0),
        ).journeys
        assertEquals(1, journeys.size)
        val j = journeys.first()
        assertEquals("Hamburg Hbf", j.legs.first().origin.name)
        assertEquals("Berlin Hbf", j.legs.first().destination.name)
        assertEquals("7", j.legs.first().origin.platform)
        assertEquals("ICE 701", j.legs.first().lineName)
    }

    @Test
    fun deniedTimetableSearchReportsBlockAfterBothEndpoints() = runTest {
        val hosts = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            hosts += request.url.host
            if (request.url.host == "app.services-bahn.de") {
                respond("""{"code":"OPS_BLOCKED"}""", HttpStatusCode(452, "Blocked"))
            } else {
                respond("""{"code":"OPS_BLOCKED"}""", HttpStatusCode.Forbidden)
            }
        })
        try {
            val client = DbVendoClient(httpClient = http)
            val failure = runCatching { client.searchJourneys(hamburg, berlin) }.exceptionOrNull()
            assertTrue(failure is DbApiBlockedException)
            assertEquals(listOf("app.services-bahn.de", "int.bahn.de"), hosts)
        } finally {
            http.close()
        }
    }

    @Test
    fun journeyRefreshBacksOffAfterAnUpstreamDenial() = runTest {
        var requests = 0
        val http = HttpClient(MockEngine {
            requests++
            respond("""{"message":"Forbidden"}""", HttpStatusCode.Forbidden)
        }) { install(ContentNegotiation) { json() } }
        try {
            val client = DbVendoClient(httpClient = http)
            val failure = runCatching { client.refreshJourney("first") }.exceptionOrNull()
            assertTrue(failure is DbApiBlockedException)
            assertNull(client.refreshJourney("second"))
            assertEquals(1, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun boardEnrichmentCanSkipAnAlreadyRefreshedJourney() = runTest {
        var requests = 0
        val http = HttpClient(MockEngine {
            requests++
            respond("{}", HttpStatusCode.OK)
        }) { install(ContentNegotiation) { json() } }
        try {
            val client = DbVendoClient(httpClient = http)
            val fixture = JourneyResponseParser.parse(journeyJson).journeys.single()
            val journey = fixture.copy(legs = fixture.legs.map { it.copy(isWalking = true) }, refreshToken = "existing")
            assertEquals(
                listOf(journey),
                client.enrichJourneysWithRealtime(listOf(journey), refreshJourneyDetails = false),
            )
            assertEquals(0, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun journeyResponseParser_readsHamburgBerlinFixture() {
        val text = journeyJson
        val journeys = JourneyResponseParser.parse(text).journeys
        assertEquals(1, journeys.size)
        assertEquals("Hamburg Hbf", journeys.first().legs.first().origin.name)
        assertEquals("Berlin Hbf", journeys.first().legs.last().destination.name)
    }

    private fun capturingClient(response: String, sentTimes: MutableList<String>): DbVendoClient {
        val engine = MockEngine { request ->
            val body = when (val content = request.body) {
                is TextContent -> content.text
                is ByteArrayContent -> content.bytes().decodeToString()
                else -> error("Unexpected body ${content::class.simpleName}")
            }
            // Mobile uses reiseDatum; web uses anfrageZeitpunkt.
            val sent = Regex("\"reiseDatum\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                ?: Regex("\"anfrageZeitpunkt\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            sent?.let { sentTimes += it }
            respond(
                content = response,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val http = HttpClient(engine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        return DbVendoClient(httpClient = http)
    }

    @Test
    fun searchJourneys_emptyResponse_doesNotOverrideChosenFutureDeparture() = runTest {
        val sentTimes = mutableListOf<String>()
        val client = capturingClient("{}", sentTimes)
        val future = JourneySearchTime.nowBerlin().plusHours(6).withSecond(0).withNano(0)

        client.searchJourneys(hamburg, berlin, JourneySearchOptions(), future)

        val expected = future.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        // Regression: a future departure that yields no connections must not be silently
        // re-queried at "now + 3 min" (which surfaced current-time results instead).
        assertEquals(listOf(expected), sentTimes)
    }

    @Test
    fun searchJourneys_emptyResponse_doesNotOverrideChosenArrivalTime() = runTest {
        val sentTimes = mutableListOf<String>()
        val client = capturingClient("{}", sentTimes)
        val arrival = JourneySearchTime.nowBerlin().plusHours(6).withSecond(0).withNano(0)

        client.searchJourneys(hamburg, berlin, JourneySearchOptions(arrivalSearch = true), arrival)

        val expected = arrival.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        // Arrival "arrive by T" must stay T, never be shifted to the current time.
        assertEquals(listOf(expected), sentTimes)
    }

    @Test
    fun searchJourneys_emptyResponse_stillRetriesBumpedPastDeparture() = runTest {
        val sentTimes = mutableListOf<String>()
        val client = capturingClient("{}", sentTimes)
        val past = JourneySearchTime.nowBerlin().minusHours(2)

        client.searchJourneys(hamburg, berlin, JourneySearchOptions(), past)

        // A past departure is nudged to the future; if that is still empty we retry once more.
        assertEquals(2, sentTimes.size)
    }

    @Test
    fun searchJourneys_mapsOpsBlockedFromErrorBody() = runTest {
        val engine = MockEngine {
            respond(
                """{"status":"ERROR","code":"OPS_BLOCKED"}""",
                HttpStatusCode.Forbidden,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val http = HttpClient(engine) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        val client = DbVendoClient(httpClient = http)
        try {
            client.searchJourneys(hamburg, berlin)
            error("Expected DbApiBlockedException")
        } catch (e: DbApiBlockedException) {
            assertTrue(e.message!!.contains("blocked", ignoreCase = true))
        }
    }

    @Test
    fun searchJourneys_usesMobileApiFirst() = runTest {
        val engine = MockEngine { request ->
            when {
                request.url.host.contains("app.services-bahn.de") -> respond(
                    content = journeyJson,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                request.url.host.contains("int.bahn.de") -> error("web API should not be called when mobile succeeds")
                else -> error("Unexpected host: ${request.url.host}")
            }
        }
        val http = HttpClient(engine) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        val journeys = DbVendoClient(httpClient = http).searchJourneys(hamburg, berlin).journeys
        assertTrue(journeys.isNotEmpty(), "expected mobile API to return journeys")
    }

    @Test
    fun searchJourneys_fallsBackToWebWhenMobileBlocked() = runTest {
        val engine = MockEngine { request ->
            when {
                request.url.host.contains("app.services-bahn.de") -> respond(
                    content = """{"status":"ERROR","code":"OPS_BLOCKED"}""",
                    status = HttpStatusCode.Forbidden,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                request.url.host.contains("int.bahn.de") -> respond(
                    content = journeyJson,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> error("Unexpected host: ${request.url.host}")
            }
        }
        val http = HttpClient(engine) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        val journeys = DbVendoClient(httpClient = http).searchJourneys(hamburg, berlin).journeys
        assertTrue(journeys.isNotEmpty(), "expected web fallback to return journeys")
    }
}
