package de.openbahn.api

import de.openbahn.model.AccessibilityFilter
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import de.openbahn.model.TransportProduct
import de.openbahn.model.ViaStop
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class JourneyRequestBuilderTest {
    private val berlin = Location(id = "8011160", name = "Berlin Hbf")
    private val munich = Location(id = "8000261", name = "München Hbf")

    @Test
    fun `builds request with transport products`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(products = setOf(TransportProduct.ICE, TransportProduct.IC_EC)),
            LocalDateTime.of(2026, 5, 30, 10, 0),
        )
        val products = body["produktgattungen"]!!.toString()
        assertTrue(products.contains("ICE"))
        assertTrue(products.contains("EC_IC"))
    }

    @Test
    fun `builds mobile request with halt ids and time wish`() {
        val body = JourneyRequestBuilder.buildMobile(
            berlin,
            munich,
            JourneySearchOptions(),
            LocalDateTime.of(2026, 5, 30, 10, 0),
        )
        val wunsch = body["reiseHin"]!!.jsonObject["wunsch"]!!.jsonObject
        assertEquals("A=1@L=8011160@", wunsch["abgangsLocationId"]?.toString()?.trim('"'))
        assertEquals("A=1@L=8000261@", wunsch["zielLocationId"]?.toString()?.trim('"'))
        assertEquals("ABFAHRT", wunsch["zeitWunsch"]!!.jsonObject["zeitPunktArt"]?.toString()?.trim('"'))
        assertEquals("2026-05-30T10:00:00", wunsch["zeitWunsch"]!!.jsonObject["reiseDatum"]?.toString()?.trim('"'))
    }

    @Test
    fun `builds deutschland ticket filters`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(
                deutschlandTicketConnectionsOnly = true,
                bikeCarriage = true,
                directOnly = true,
            ),
            LocalDateTime.now(),
        )
        assertEquals(true, body["deutschlandTicketVorhanden"]?.toString()?.toBooleanStrictOrNull())
        assertEquals(true, body["nurDeutschlandTicketVerbindungen"]?.toString()?.toBooleanStrictOrNull())
        assertEquals(true, body["bikeCarriage"]?.toString()?.toBooleanStrictOrNull())
        assertEquals(0, body["maxUmstiege"]?.toString()?.toIntOrNull())
    }

    @Test
    fun `uses stable eva halt id instead of volatile orte params`() {
        val from = Location(
            id = "A=1@O=Hamburg Hbf@X=1@Y=2@L=8002549@p=1779908603@i=Ux@",
            name = "Hamburg Hbf",
            evaNumber = "8002549",
        )
        val to = Location(id = "8000261", name = "München Hbf", evaNumber = "8000261")
        val body = JourneyRequestBuilder.build(from, to, JourneySearchOptions(), LocalDateTime.now())
        assertEquals("A=1@L=8002549@", body["abfahrtsHalt"]?.toString()?.trim('"'))
        assertEquals("A=1@L=8000261@", body["ankunftsHalt"]?.toString()?.trim('"'))
    }

    @Test
    fun `includes travellers and class for dbweb`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(),
            LocalDateTime.now(),
        )
        assertEquals("KLASSE_2", body["klasse"]?.toString()?.trim('"'))
        assertTrue(body["reisende"].toString().contains("ERWACHSENER"))
    }

    @Test
    fun `empty products falls back to all modes`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(products = emptySet()),
            LocalDateTime.now(),
        )
        val products = body["produktgattungen"]!!.toString()
        TransportProduct.ALL.forEach { assertTrue(products.contains(it.vendoCode)) }
    }

    @Test
    fun `web and mobile keep the exact coordinate halt ids for via points`() {
        val address = haltIdForCoordinates(53.55, 10.0, "Reeperbahn 1, Hamburg", typeCode = 2)
        val poi = haltIdForCoordinates(53.56, 10.01, "Museum", typeCode = 4)
        val options = JourneySearchOptions(viaStops = listOf(ViaStop(address), ViaStop(poi, 10)))
        val time = LocalDateTime.of(2026, 12, 27, 12, 0)
        val web = JourneyRequestBuilder.build(berlin, munich, options, time)
        val mobile = JourneyRequestBuilder.buildMobile(berlin, munich, options, time)

        val webVia = web.getValue("zwischenhalte").jsonArray.map { it.jsonObject }
        val mobileVia = mobile.getValue("reiseHin").jsonObject.getValue("wunsch").jsonObject
            .getValue("viaLocations").jsonArray.map { it.jsonObject }
        assertEquals(listOf(address, poi), webVia.map { it.getValue("id").jsonPrimitive.content })
        assertEquals(listOf(address, poi), mobileVia.map { it.getValue("locationId").jsonPrimitive.content })
        assertEquals("10", webVia[1].getValue("aufenthaltsdauer").jsonPrimitive.content)
        assertEquals("10", mobileVia[1].getValue("aufenthaltsdauer").jsonPrimitive.content)
    }

    @Test
    fun `via stop uses bahn halt id`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(
                viaStops = listOf(
                    de.openbahn.model.ViaStop(locationId = "8000152"),
                ),
            ),
            LocalDateTime.now(),
        )
        assertTrue(body.toString().contains("A=1@L=8000152@"))
    }

    @Test
    fun `via stop stay minutes are sent as aufenthaltsdauer`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(
                viaStops = listOf(
                    de.openbahn.model.ViaStop(locationId = "8002549", stayMinutes = 20),
                ),
            ),
            LocalDateTime.now(),
        )
        assertTrue(body.toString().contains("aufenthaltsdauer"))
        assertTrue(body.toString().contains("20"))
        val mobile = JourneyRequestBuilder.buildMobile(
            berlin,
            munich,
            JourneySearchOptions(
                viaStops = listOf(
                    de.openbahn.model.ViaStop(locationId = "8002549", stayMinutes = 20),
                ),
            ),
            LocalDateTime.now(),
        )
        assertTrue(mobile.toString().contains("aufenthaltsdauer"))
        assertTrue(mobile.toString().contains("20"))
    }

    @Test
    fun `coordinate location uses geo halt id`() {
        val from = Location(
            id = haltIdForCoordinates(52.52, 13.405, "Current position"),
            name = "Alexanderplatz, Berlin",
            latitude = 52.52,
            longitude = 13.405,
        )
        val body = JourneyRequestBuilder.build(from, munich, JourneySearchOptions(), LocalDateTime.now())
        val halt = body["abfahrtsHalt"]!!.toString().trim('"')
        assertTrue(halt.contains("@X="))
        assertTrue(halt.contains("@Y="))
    }

    @Test
    fun `haltIdForJourney keeps address lid when called with id only`() {
        val id = haltIdForCoordinates(53.55, 10.0, "Reeperbahn 1, Hamburg", typeCode = 2)
        assertEquals(id, haltIdForJourney(id))
    }

    @Test
    fun `address location prefers coordinates over nearby stop eva`() {
        val from = Location(
            id = haltIdForCoordinates(52.5200, 13.4050, "Musterstraße 1, Berlin", typeCode = 2),
            name = "Musterstraße 1, Berlin",
            type = LocationType.ADDRESS,
            latitude = 52.52,
            longitude = 13.405,
            evaNumber = "8070001",
        )
        val halt = from.haltIdForJourney()
        assertTrue(halt.startsWith("A=2@"), "expected address type code, got $halt")
        assertTrue(halt.contains("@X="), "expected coordinate halt, got $halt")
        assertFalse(halt.contains("@L=8070001@"), "must not snap to bus stop EVA")
    }

    @Test
    fun `address lid A=2 is preserved even when typed as station`() {
        val from = Location(
            id = "A=2@O=Musterstrasse+1@X=13405000@Y=52520000@",
            name = "Musterstraße 1, Berlin",
            type = LocationType.STATION,
            latitude = 52.52,
            longitude = 13.405,
            evaNumber = "8070001",
        )
        val halt = from.haltIdForJourney()
        assertTrue(halt.startsWith("A=2@"), "inferred address lid must stay A=2, got $halt")
        assertFalse(halt.contains("@L=8070001@"))
    }

    @Test
    fun `builds accessibility filter`() {
        val body = JourneyRequestBuilder.build(
            berlin,
            munich,
            JourneySearchOptions(accessibility = AccessibilityFilter.WHEELCHAIR),
            LocalDateTime.now(),
        )
        assertEquals("ROLLSTUHL", body["barrierefrei"]?.toString()?.trim('"'))
    }
}
