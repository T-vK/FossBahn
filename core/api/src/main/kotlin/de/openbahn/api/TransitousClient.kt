package de.openbahn.api

import de.openbahn.model.Journey
import de.openbahn.model.JourneySource
import de.openbahn.model.Leg
import de.openbahn.model.StopEvent
import de.openbahn.model.TransportProduct
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

class TransitousHttpException(val status: Int) : IOException("Transitous HTTP $status")

/** Independent journey search using the public MOTIS API. */
class TransitousClient(
    private val version: String,
    private val httpClient: HttpClient = HttpClient(OkHttp) {
        install(HttpTimeout) { requestTimeoutMillis = 15_000 }
    },
) {
    suspend fun search(
        from: Pair<Double, Double>,
        to: Pair<Double, Double>,
        fromName: String,
        toName: String,
        time: LocalDateTime,
        arriveBy: Boolean,
        maxTransfers: Int?,
        minTransferMinutes: Int?,
    ): List<Journey> {
        val response = httpClient.get("https://api.transitous.org/api/v6/plan") {
            header(HttpHeaders.UserAgent, "OpenBahnNavigator/$version (+https://github.com/T-vK/FossBahn)")
            parameter("fromPlace", "${from.first},${from.second}")
            parameter("toPlace", "${to.first},${to.second}")
            parameter("time", time.atZone(JourneySearchTime.BERLIN).toInstant().toString())
            parameter("arriveBy", arriveBy)
            parameter("transitModes", "RAIL,BUS,TRAM,FERRY,ODM,FUNICULAR,AERIAL_LIFT")
            parameter("directModes", "")
            maxTransfers?.let { parameter("maxTransfers", it) }
            minTransferMinutes?.let { parameter("minTransferTime", it) }
        }
        if (!response.status.isSuccess()) throw TransitousHttpException(response.status.value)
        return json.decodeFromString<Plan>(response.bodyAsText()).itineraries.map { itinerary ->
            val legs = itinerary.legs.mapIndexed { index, leg ->
                leg.toJourneyLeg(
                    originName = fromName.takeIf { index == 0 },
                    destinationName = toName.takeIf { index == itinerary.legs.lastIndex },
                )
            }
            Journey(
                id = itinerary.id,
                legs = legs,
                durationMinutes = (itinerary.duration / 60.0).roundToInt(),
                transfers = itinerary.transfers,
                departure = berlinTime(itinerary.startTime),
                arrival = berlinTime(itinerary.endTime),
                source = JourneySource.TRANSITOUS,
            )
        }.distinctBy { it.id }.sortedBy { it.departure }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
private data class Plan(val itineraries: List<Itinerary>)

@Serializable
private data class Itinerary(
    val id: String,
    val legs: List<Section>,
    val duration: Int,
    val transfers: Int,
    val startTime: String,
    val endTime: String,
)

@Serializable
private data class Section(
    val mode: String,
    val from: Place,
    val to: Place,
    val duration: Int,
    val scheduledStartTime: String,
    val scheduledEndTime: String,
    val startTime: String,
    val endTime: String,
    val intermediateStops: List<Place>? = null,
    val routeShortName: String? = null,
    val displayName: String? = null,
    val tripShortName: String? = null,
    val headsign: String? = null,
    val agencyName: String? = null,
    val cancelled: Boolean = false,
    val distance: Double? = null,
) {
    fun toJourneyLeg(originName: String?, destinationName: String?): Leg = Leg(
        origin = from.event(
            from.scheduledDeparture ?: scheduledStartTime, from.departure ?: startTime,
            originName, cancelled,
        ),
        destination = to.event(
            to.scheduledArrival ?: scheduledEndTime, to.arrival ?: endTime,
            destinationName, cancelled,
        ),
        intermediateStops = intermediateStops.orEmpty().mapNotNull { stop ->
            val scheduled = stop.scheduledArrival ?: stop.scheduledDeparture ?: return@mapNotNull null
            stop.event(scheduled, stop.arrival ?: stop.departure, null, cancelled)
        },
        lineName = routeShortName?.takeIf { it.isNotBlank() } ?: displayName,
        lineDetail = tripShortName,
        direction = headsign,
        operator = agencyName,
        product = when (mode) {
            "HIGHSPEED_RAIL" -> TransportProduct.ICE
            "LONG_DISTANCE", "NIGHT_RAIL" -> TransportProduct.IC_EC
            "REGIONAL_RAIL" -> TransportProduct.REGIONAL
            "SUBURBAN" -> TransportProduct.SBAHN
            "SUBWAY" -> TransportProduct.UBAHN
            "TRAM" -> TransportProduct.TRAM
            "BUS", "COACH" -> TransportProduct.BUS
            "FERRY" -> TransportProduct.FERRY
            "FLEX", "ODM" -> TransportProduct.ON_DEMAND
            else -> null
        },
        isWalking = mode == "WALK",
        durationMinutes = (duration / 60.0).roundToInt(),
        distanceMeters = distance?.roundToInt(),
    )
}

@Serializable
private data class Place(
    val name: String,
    val lat: Double,
    val lon: Double,
    val vertexType: String? = null,
    val arrival: String? = null,
    val departure: String? = null,
    val scheduledArrival: String? = null,
    val scheduledDeparture: String? = null,
    val track: String? = null,
    val scheduledTrack: String? = null,
    val cancelled: Boolean = false,
) {
    fun event(scheduled: String, actual: String?, endpointName: String?, legCancelled: Boolean): StopEvent {
        val updatedTime = actual?.takeUnless { it == scheduled }
        val displayName = if (vertexType == "NORMAL") endpointName ?: name else name
        return StopEvent(
            name = displayName,
            id = haltIdForCoordinates(lat, lon, displayName),
            platform = track ?: scheduledTrack,
            scheduledTime = berlinTime(scheduled),
            prognosedTime = updatedTime?.let(::berlinTime),
            delayMinutes = updatedTime?.let { Duration.between(Instant.parse(scheduled), Instant.parse(it)).toMinutes().toInt() },
            cancelled = cancelled || legCancelled,
        )
    }
}

private fun berlinTime(timestamp: String): String =
    Instant.parse(timestamp).atZone(JourneySearchTime.BERLIN).toLocalDateTime().toString()
