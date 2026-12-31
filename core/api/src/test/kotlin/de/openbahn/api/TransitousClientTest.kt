package de.openbahn.api

import de.openbahn.model.JourneySource
import de.openbahn.model.TransportProduct
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TransitousClientTest {
    @Test
    fun `requests arrival search and maps bus stop data to Berlin time`() = runTest {
        val engine = MockEngine { request ->
            assertEquals("api.transitous.org", request.url.host)
            assertEquals("/api/v6/plan", request.url.encodedPath)
            assertEquals("OpenBahnNavigator/test (+https://github.com/T-vK/FossBahn)", request.headers[HttpHeaders.UserAgent])
            assertEquals("53.25,10.42", request.url.parameters["fromPlace"])
            assertEquals("53.55,10.01", request.url.parameters["toPlace"])
            assertEquals("2026-07-12T08:30:00Z", request.url.parameters["time"])
            assertEquals("true", request.url.parameters["arriveBy"])
            assertEquals("0", request.url.parameters["maxTransfers"])
            assertEquals("5", request.url.parameters["minTransferTime"])
            assertNull(request.headers[HttpHeaders.Cookie])
            respond(
                """
                {
                  "itineraries": [{
                    "id": "test-trip",
                    "duration": 1200,
                    "transfers": 0,
                    "startTime": "2026-07-12T08:02:00Z",
                    "endTime": "2026-07-12T08:22:00Z",
                    "legs": [{
                      "mode": "BUS",
                      "duration": 1200,
                      "routeShortName": "6",
                      "scheduledStartTime": "2026-07-12T08:00:00Z",
                      "scheduledEndTime": "2026-07-12T08:20:00Z",
                      "startTime": "2026-07-12T08:02:00Z",
                      "endTime": "2026-07-12T08:22:00Z",
                      "from": {"name": "Origin", "lat": 53.25, "lon": 10.42, "track": "B"},
                      "to": {"name": "Destination", "lat": 53.55, "lon": 10.01}
                    }]
                  }]
                }
                """.trimIndent(),
            )
        }

        HttpClient(engine).use { http ->
            val journey = TransitousClient("test", http).search(
                from = 53.25 to 10.42,
                to = 53.55 to 10.01,
                fromName = "Origin",
                toName = "Destination",
                time = LocalDateTime.parse("2026-07-12T10:30:00"),
                arriveBy = true,
                maxTransfers = 0,
                minTransferMinutes = 5,
            ).single()
            val leg = journey.legs.single()

            assertEquals(JourneySource.TRANSITOUS, journey.source)
            assertEquals("2026-07-12T10:02", journey.departure)
            assertEquals(20, journey.durationMinutes)
            assertNull(journey.refreshToken)
            assertEquals(TransportProduct.BUS, leg.product)
            assertEquals("6", leg.lineName)
            assertEquals("B", leg.origin.platform)
            assertEquals(2, leg.origin.delayMinutes)
            assertEquals("2026-07-12T10:20", leg.destination.scheduledTime)
            assertEquals(53.55 to 10.01, coordinatesFromHaltId(leg.destination.id))
        }
    }
}
