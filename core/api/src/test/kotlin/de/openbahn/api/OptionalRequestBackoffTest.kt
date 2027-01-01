package de.openbahn.api

import de.openbahn.api.mapper.JourneyResponseParser
import de.openbahn.model.Journey
import de.openbahn.model.Location
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OptionalRequestBackoffTest {
    private val fixtureJson = checkNotNull(javaClass.getResource("/dbweb-journey-hamburg-berlin.json")).readText()
    private val fixture: Journey = JourneyResponseParser.parse(fixtureJson).journeys.single()

    @Test
    fun `throttling blocks queued optional work until retry after and resets after recovery`() = runTest {
        var clock = 0L
        val backoff = OptionalRequestBackoff("Test", "Test service") { clock }
        val error = DbApiException("HTTP_429", retryAfter = "180")
        assertEquals(error, runCatching { backoff.run<String> { throw error } }.exceptionOrNull())
        assertTrue(backoff.isPaused.value)

        clock = TimeUnit.SECONDS.toNanos(179)
        assertNull(backoff.run { error("Called before Retry-After elapsed") })

        clock = TimeUnit.SECONDS.toNanos(180)
        assertEquals("recovered", backoff.run { "recovered" })
        assertFalse(backoff.isPaused.value)

        val cancellation = CancellationException("Test cancellation")
        assertEquals(cancellation, runCatching { backoff.run<String> { throw cancellation } }.exceptionOrNull())
        assertFalse(backoff.isPaused.value)
    }

    @Test
    fun `one failing board request pauses enrichment without stopping timetable search`() = runTest {
        var boardRequests = 0
        var timetableRequests = 0
        val http = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/angebote/fahrplan")) {
                timetableRequests++
                respond(fixtureJson)
            } else {
                boardRequests++
                respond("<html>Temporarily unavailable</html>", HttpStatusCode.InternalServerError)
            }
        })
        http.use {
            val client = DbVendoClient(httpClient = http)
            val from = Location("8002549", "Hamburg Hbf")
            val to = Location("8011160", "Berlin Hbf")
            val journeys = List(6) { fixture.copy(id = "result-$it") }
            assertEquals(journeys, client.enrichJourneysWithRealtime(journeys, from, to, refreshJourneyDetails = false))
            assertTrue(client.liveDataPaused.value)
            assertEquals(1, boardRequests)
            assertEquals(1, client.searchJourneys(from, to).journeys.size)
            assertEquals(1, timetableRequests)
        }
    }

    @Test
    fun `HTTP 500 pauses concurrent predictions and returns scheduled estimates`() = runTest {
        var requests = 0
        val http = HttpClient(MockEngine {
            requests++
            respond("{}", HttpStatusCode.InternalServerError)
        }) { install(ContentNegotiation) { json() } }
        http.use {
            val client = BahnVorhersageClient(httpClient = http)
            val ratings = List(8) { index ->
                async { client.rateJourney(fixture.copy(id = "journey-$index")) }
            }.awaitAll()
            assertEquals(8, ratings.size)
            assertTrue(ratings.all { it.punctualityIsEstimate })
            assertEquals(1, requests)
            assertTrue(client.requestsPaused.value)
        }
    }
}
