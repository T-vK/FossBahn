package de.openbahn.navigator.ui.util

import android.content.Intent
import android.net.Uri
import de.openbahn.api.haltIdForJourney
import de.openbahn.api.locationTypeFromHaltId
import de.openbahn.model.Journey
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import de.openbahn.model.StopEvent
import java.time.LocalDateTime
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
    return timetableUri(
        from.name, from.timetableHaltId(), to.name, to.timetableHaltId(), departure, arrivalSearch = false,
    )
}

internal fun bahnSearchUri(
    from: Location?,
    to: Location?,
    whenTime: LocalDateTime,
    arrivalSearch: Boolean,
): Uri {
    if (from == null || to == null) return Uri.parse("https://www.bahn.de/")
    return timetableUri(from.name, from.haltIdForJourney(), to.name, to.haltIdForJourney(), whenTime, arrivalSearch)
}

/** Resolve a general HTTPS browser, even when a native app handles bahn.de links. */
internal fun bahnBrowserIntent(uri: Uri): Intent =
    Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).apply {
        selector = Intent(Intent.ACTION_VIEW, Uri.parse("https:")).addCategory(Intent.CATEGORY_BROWSABLE)
    }

private fun timetableUri(
    fromName: String,
    fromId: String,
    toName: String,
    toId: String,
    whenTime: LocalDateTime,
    arrivalSearch: Boolean,
): Uri {
    val parameters = Uri.Builder()
        .appendQueryParameter("sts", "true")
        .appendQueryParameter("so", fromName)
        .appendQueryParameter("zo", toName)
        .appendQueryParameter("soid", fromId)
        .appendQueryParameter("zoid", toId)
        .appendQueryParameter("sot", timetableLocationType(fromId))
        .appendQueryParameter("zot", timetableLocationType(toId))
        .appendQueryParameter("kl", "2")
        .appendQueryParameter("r", "13:16:KLASSENLOS:1")
        .appendQueryParameter("hd", whenTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
        .appendQueryParameter("hza", if (arrivalSearch) "A" else "D")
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

private fun timetableLocationType(id: String): String = when {
    id.startsWith("A=4@") -> "PO"
    locationTypeFromHaltId(id) == LocationType.ADDRESS -> "ADR"
    else -> "ST"
}
