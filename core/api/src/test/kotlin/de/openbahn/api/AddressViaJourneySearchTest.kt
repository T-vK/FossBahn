package de.openbahn.api

import de.openbahn.model.Journey
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.JourneySearchResult
import de.openbahn.model.Leg
import de.openbahn.model.Location
import de.openbahn.model.StopEvent
import de.openbahn.model.ViaStop
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AddressViaJourneySearchTest {
    private val from = Location(id = "8002549", name = "Hamburg Hbf")
    private val to = Location(id = "8002553", name = "Hamburg-Altona")
    private val addressId = "A=2@O=Sachsentor+1,+Hamburg@X=10211216@Y=53488666@"
    private val viaAddress = ViaStop(addressId, stayMinutes = 10)
    private val viaStation = ViaStop("A=1@L=692764@")

    @Test
    fun departureReachesAddressAndPreservesStationViaAndStay() = runTest {
        val result = searchViaAddresses(
            from, to, JourneySearchOptions(viaStops = listOf(viaStation, viaAddress)), at("12:00"),
        ) { start, end, options, time ->
            if (start == from) {
                assertEquals(addressId, end.id)
                assertEquals(listOf(viaStation), options.viaStops)
                assertEquals(at("12:00"), time)
                JourneySearchResult(listOf(leg("out", start, end, "12:02", "12:29")))
            } else {
                assertEquals(addressId, start.id)
                assertEquals(to, end)
                assertEquals(emptyList<ViaStop>(), options.viaStops)
                assertEquals(at("12:39"), time)
                JourneySearchResult(
                    listOf(
                        leg("too-early", start, end, "12:35", "13:01"),
                        leg("return", start, end, "12:40", "13:06"),
                    ),
                )
            }
        }

        val connection = result.journeys.single()
        assertEquals(listOf("out", "return"), connection.legs.map { it.tripId })
        assertEquals(addressId, connection.legs[0].destination.id)
        assertEquals(addressId, connection.legs[1].origin.id)
        assertEquals(64, connection.durationMinutes)
        assertEquals(1, connection.transfers)
        assertNull(connection.refreshToken)
    }

    @Test
    fun arrivalSearchWorksBackwardsAndKeepsAddressStay() = runTest {
        val result = searchViaAddresses(
            from, to, JourneySearchOptions(arrivalSearch = true, viaStops = listOf(viaAddress)), at("13:00"),
        ) { start, end, options, time ->
            assertEquals(true, options.arrivalSearch)
            if (end == to) {
                assertEquals(addressId, start.id)
                assertEquals(at("13:00"), time)
                JourneySearchResult(listOf(leg("return", start, end, "12:29", "12:57")))
            } else {
                assertEquals(addressId, end.id)
                assertEquals(at("12:19"), time)
                JourneySearchResult(listOf(leg("out", start, end, "11:49", "12:18")))
            }
        }

        assertEquals(listOf("out", "return"), result.journeys.single().legs.map { it.tripId })
    }

    private fun at(time: String) = LocalDateTime.parse("2026-12-27T$time")

    private fun leg(id: String, origin: Location, destination: Location, dep: String, arr: String): Journey {
        val departure = at(dep).toString()
        val arrival = at(arr).toString()
        return Journey(
            id = id,
            legs = listOf(
                Leg(
                    origin = StopEvent(origin.name, origin.id, scheduledTime = departure),
                    destination = StopEvent(destination.name, destination.id, scheduledTime = arrival),
                    tripId = id,
                ),
            ),
            durationMinutes = 0,
            transfers = 0,
            departure = departure,
            arrival = arrival,
            refreshToken = id,
        )
    }
}
