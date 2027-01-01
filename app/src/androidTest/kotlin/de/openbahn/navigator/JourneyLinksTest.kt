package de.openbahn.navigator

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.openbahn.model.Journey
import de.openbahn.model.Leg
import de.openbahn.model.Location
import de.openbahn.model.StopEvent
import de.openbahn.navigator.data.ExternalMapProvider
import de.openbahn.navigator.ui.util.bahnBrowserIntent
import de.openbahn.navigator.ui.util.bahnSearchUri
import de.openbahn.navigator.ui.util.externalMapUri
import de.openbahn.navigator.ui.util.journeyBookingUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class)
class JourneyLinksTest {
    @Test
    fun oversizedBookingTokenFallsBackToTimetable() {
        val departure = "2026-12-27T10:38:00"
        val arrival = "2026-12-27T10:45:00"
        val journey = Journey(
            id = "test",
            legs = listOf(
                Leg(
                    origin = StopEvent("Hamburg Hbf", "8002549", scheduledTime = departure),
                    destination = StopEvent("Reeperbahn (S), Hamburg", "692764", scheduledTime = arrival),
                ),
            ),
            durationMinutes = 7,
            transfers = 0,
            departure = departure,
            arrival = arrival,
            refreshToken = "A=%&=".repeat(2_000),
        )

        val link = requireNotNull(journeyBookingUri(journey))
        assertEquals("/buchung/fahrplan/suche", link.path)
        assertNull(link.encodedQuery)
        val timetable = Uri.parse("https://www.bahn.de/?${link.encodedFragment}")
        assertEquals("A=1@L=8002549@", timetable.getQueryParameter("soid"))
        assertEquals("A=1@L=692764@", timetable.getQueryParameter("zoid"))
        assertEquals(departure, timetable.getQueryParameter("hd"))
    }

    @Test
    fun blockedSearchBrowserLinkKeepsRouteTimeAndDirection() {
        val from = Location(id = "8000199", name = "Kiel Hbf")
        val to = Location(id = "8002549", name = "Hamburg Hbf")
        val whenTime = LocalDateTime.of(2026, 12, 27, 12, 33)
        val link = bahnSearchUri(from, to, whenTime, arrivalSearch = true)
        val timetable = Uri.parse("https://www.bahn.de/?${link.encodedFragment}")

        val browserIntent = bahnBrowserIntent(link)
        assertEquals(Intent.ACTION_VIEW, browserIntent.action)
        assertEquals(link, browserIntent.data)
        assertEquals(Uri.parse("https:"), browserIntent.selector?.data)
        assertEquals(true, browserIntent.selector?.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("www.bahn.de", link.host)
        assertEquals("A=1@L=8000199@", timetable.getQueryParameter("soid"))
        assertEquals("A=1@L=8002549@", timetable.getQueryParameter("zoid"))
        assertEquals("2026-12-27T12:33:00", timetable.getQueryParameter("hd"))
        assertEquals("A", timetable.getQueryParameter("hza"))
    }

    @Test
    fun mapAndNavigationActionsUseDistinctProviderLinks() {
        val destination = 53.55 to 10.01
        fun link(provider: ExternalMapProvider, navigate: Boolean) =
            externalMapUri(provider, "Hamburg Hbf", destination, origin = null, navigate = navigate)

        val googlePin = link(ExternalMapProvider.GOOGLE_MAPS, false)
        val googleDirections = link(ExternalMapProvider.GOOGLE_MAPS, true)
        assertEquals("53.55,10.01", googlePin.getQueryParameter("query"))
        assertNull(googlePin.getQueryParameter("dir_action"))
        assertEquals("navigate", googleDirections.getQueryParameter("dir_action"))
        assertEquals("walking", googleDirections.getQueryParameter("travelmode"))

        val osmand = link(ExternalMapProvider.OSMAND, true)
        assertEquals("osmand.net", osmand.host)
        assertEquals("53.55,10.01", osmand.getQueryParameter("finish"))
        assertEquals("53.55,10.01", osmand.getQueryParameter("end"))
        assertNotNull(link(ExternalMapProvider.OSMAND, false).getQueryParameter("pin"))

        val organicMaps = link(ExternalMapProvider.ORGANIC_MAPS, true)
        assertEquals("omaps.app", organicMaps.host)
        assertEquals("currentLocation", organicMaps.getQueryParameter("origin"))
        assertEquals("/map", link(ExternalMapProvider.ORGANIC_MAPS, false).path)
    }
}
