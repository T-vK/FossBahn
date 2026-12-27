package de.openbahn.navigator.ui.util

import android.net.Uri
import de.openbahn.api.haltIdForJourney
import de.openbahn.api.locationTypeFromHaltId
import de.openbahn.model.Journey
import de.openbahn.model.LocationType
import de.openbahn.model.StopEvent
import java.time.format.DateTimeFormatter

private const val MAX_BOOKING_URL_LENGTH = 1800

/** Use the exact connection when the reconstruction token fits in a browser request. */
fun journeyBookingUri(journey: Journey): Uri? {
    val token = journey.refreshToken?.takeIf { it.isNotBlank() } ?: return null
    val uri = Uri.parse("https://www.bahn.de/buchung/start").buildUpon()
        .appendQueryParameter("lang", "de")
        .appendQueryParameter("country", "DE")
        .appendQueryParameter("sbm", "true")
        .appendQueryParameter("ctxRecon", token)
        .build()
    return if (uri.toString().length <= MAX_BOOKING_URL_LENGTH) uri else journeyTimetableUri(journey)
}

/** The bahn.de timetable consumes search parameters from the fragment, outside the HTTP request. */
internal fun journeyTimetableUri(journey: Journey): Uri? {
    val from = journey.legs.firstOrNull()?.origin ?: return null
    val to = journey.legs.last().destination
    val departure = parseJourneyDateTime(from.scheduledTime)
        ?: parseJourneyDateTime(journey.departure)
        ?: return null
    val parameters = Uri.Builder()
        .appendQueryParameter("sts", "true")
        .appendQueryParameter("so", from.name)
        .appendQueryParameter("zo", to.name)
        .appendQueryParameter("soid", from.timetableHaltId())
        .appendQueryParameter("zoid", to.timetableHaltId())
        .appendQueryParameter("sot", from.timetableLocationType())
        .appendQueryParameter("zot", to.timetableLocationType())
        .appendQueryParameter("kl", "2")
        .appendQueryParameter("r", "13:16:KLASSENLOS:1")
        .appendQueryParameter("hd", departure.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
        .appendQueryParameter("hza", "D")
        .appendQueryParameter("ar", "false")
        .appendQueryParameter("s", "true")
        .appendQueryParameter("d", "false")
        .appendQueryParameter("fm", "false")
        .appendQueryParameter("bp", "false")
        .build()
        .encodedQuery
    return Uri.parse("https://www.bahn.de/buchung/fahrplan/suche")
        .buildUpon()
        .encodedFragment(parameters)
        .build()
}

private fun StopEvent.timetableHaltId(): String =
    id?.let { haltIdForJourney(locationId = it, label = name) } ?: "O=$name"

private fun StopEvent.timetableLocationType(): String = when {
    id?.startsWith("A=4@") == true -> "PO"
    locationTypeFromHaltId(id) == LocationType.ADDRESS -> "ADR"
    else -> "ST"
}
