package de.openbahn.api

import de.openbahn.model.Journey
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.JourneySearchResult
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import de.openbahn.model.ViaStop
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private const val MAX_ADDRESS_VIA_CONNECTIONS = 4

/**
 * DB can ignore address IDs in a via list. Use each address as the destination of one
 * timetable search and the origin of the next, so the route actually reaches it.
 */
internal suspend fun searchViaAddresses(
    from: Location,
    to: Location,
    options: JourneySearchOptions,
    whenTime: LocalDateTime,
    searchPage: suspend (Location, Location, JourneySearchOptions, LocalDateTime) -> JourneySearchResult,
): JourneySearchResult {
    val segments = splitAtAddresses(from, to, options.viaStops)
    val backwards = options.arrivalSearch
    val inSearchOrder = if (backwards) segments.asReversed() else segments
    val maxTransfers = if (options.directOnly) 0 else options.maxTransfers
    var candidates = listOf(PartialJourney(emptyList(), whenTime))

    for (segment in inSearchOrder) {
        val pagesByTime = mutableMapOf<LocalDateTime, JourneySearchResult>()
        val segmentOptions = options.copy(viaStops = segment.stationVias)
        val next = mutableListOf<PartialJourney>()
        for (partial in candidates) {
            val page = pagesByTime.getOrPut(partial.time) {
                searchPage(segment.from, segment.to, segmentOptions, partial.time)
            }
            for (journey in page.journeys) {
                val departure = parseAddressViaTime(journey.departure) ?: continue
                val arrival = parseAddressViaTime(journey.arrival) ?: continue
                if (journey.legs.isEmpty() || arrival.isBefore(departure)) continue
                if (backwards && arrival > partial.time || !backwards && departure < partial.time) continue

                val parts = if (backwards) listOf(journey) + partial.parts else partial.parts + journey
                if (maxTransfers != null && transferCount(parts) > maxTransfers) continue
                val requestedStay = if (backwards) segment.stayBefore else segment.stayAfter
                val stay = maxOf(requestedStay, options.minTransferMinutes ?: 0).toLong()
                val connectingTime = if (backwards) departure.minusMinutes(stay) else arrival.plusMinutes(stay)
                next += PartialJourney(parts, connectingTime)
            }
        }
        val ordered = if (backwards) next.sortedByDescending { it.time } else next.sortedBy { it.time }
        candidates = ordered.distinctBy { partial -> partial.parts.map { it.id } }
            .take(MAX_ADDRESS_VIA_CONNECTIONS)
        if (candidates.isEmpty()) break
    }

    return JourneySearchResult(journeys = candidates.mapNotNull { joinAddressViaParts(it.parts) })
}

private fun splitAtAddresses(from: Location, to: Location, viaStops: List<ViaStop>): List<AddressViaSegment> {
    val segments = mutableListOf<AddressViaSegment>()
    var origin = from
    var stayBefore = 0
    var stationVias = mutableListOf<ViaStop>()
    for (via in viaStops) {
        val id = via.locationId
        if (locationTypeFromHaltId(id) == LocationType.ADDRESS) {
            val (lat, lon) = coordinatesFromHaltId(id) ?: throw DbApiException("Address via point is missing coordinates")
            val address = Location(
                id = id,
                name = nameFromHaltId(id) ?: "$lat, $lon",
                type = LocationType.ADDRESS,
            )
            val stayAfter = via.stayMinutes ?: 0
            segments += AddressViaSegment(origin, address, stationVias, stayBefore, stayAfter)
            origin = address
            stayBefore = stayAfter
            stationVias = mutableListOf()
        } else {
            stationVias += via
        }
    }
    segments += AddressViaSegment(origin, to, stationVias, stayBefore, stayAfter = 0)
    return segments
}

private fun joinAddressViaParts(parts: List<Journey>): Journey? {
    val first = parts.firstOrNull() ?: return null
    val last = parts.last()
    val departure = parseAddressViaTime(first.departure) ?: return null
    val arrival = parseAddressViaTime(last.arrival) ?: return null
    return Journey(
        id = parts.joinToString(separator = "|", prefix = "address-via:") { it.id },
        legs = parts.flatMap { it.legs },
        durationMinutes = Duration.between(departure, arrival).toMinutes().toInt(),
        transfers = transferCount(parts),
        departure = first.departure,
        arrival = last.arrival,
        deutschlandTicketValid = when {
            parts.any { it.deutschlandTicketValid == false } -> false
            parts.all { it.deutschlandTicketValid == true } -> true
            else -> null
        },
        remarks = parts.flatMap { it.remarks }.distinct(),
    )
}

private fun transferCount(parts: List<Journey>): Int =
    (parts.sumOf { journey -> journey.legs.count { !it.isWalking } } - 1).coerceAtLeast(0)

private fun parseAddressViaTime(value: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(value, DateTimeFormatter.ISO_DATE_TIME) }.getOrNull()

private data class AddressViaSegment(
    val from: Location,
    val to: Location,
    val stationVias: List<ViaStop>,
    val stayBefore: Int,
    val stayAfter: Int,
)

private data class PartialJourney(val parts: List<Journey>, val time: LocalDateTime)
