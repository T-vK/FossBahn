package de.openbahn.navigator.data

import android.content.Context
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import java.util.PriorityQueue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Offline directory of railway stations and local public transit stops.
 * Used for instant autocomplete; live `/orte` remains a fallback for POIs / newer stops.
 */
class StationIndex private constructor(
    private val loader: () -> List<StationRecord>,
) {
    constructor(
        context: Context,
        assetPath: String = DEFAULT_ASSET_PATH,
    ) : this(assetLoader(context, assetPath))

    /** Test / preview constructor with an in-memory station list. */
    internal constructor(stations: List<StationRecord>) : this({ stations })

    @Volatile
    private var cached: List<StationRecord>? = null

    fun search(
        query: String,
        limit: Int = 8,
        nearLatitude: Double? = null,
        nearLongitude: Double? = null,
    ): List<Location> = rankStations(
        stations = ensureLoaded(),
        query = query,
        limit = limit,
        nearLatitude = nearLatitude,
        nearLongitude = nearLongitude,
    )

    fun preload() {
        ensureLoaded()
    }

    fun coordinatesForEva(eva: String?): Pair<Double, Double>? {
        if (eva == null) return null
        return ensureLoaded().firstOrNull { it.eva == eva }?.let { it.latitude to it.longitude }
    }

    /** Exact / best local match for resolving a typed station name without waiting on `/orte`. */
    fun resolveExact(query: String): Location? {
        val q = query.trim()
        if (q.length < 2) return null
        val stations = ensureLoaded()
        stations.firstOrNull { it.name.equals(q, ignoreCase = true) }?.let { return it.toLocation() }
        if (q.length < 4) return null
        val needle = q.lowercase()
        var match: StationRecord? = null
        for (station in stations) {
            if (!station.searchName.startsWith(needle)) continue
            if (match != null) return null
            match = station
        }
        return match?.toLocation()
    }

    private fun ensureLoaded(): List<StationRecord> {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = loader()
            cached = loaded
            return loaded
        }
    }

    companion object {
        const val DEFAULT_ASSET_PATH = "openbahn/stations.tsv"

        // AAPT expands the source .gz asset and removes its suffix during packaging.
        private const val TRANSIT_ASSET_PATH = "openbahn/transit-stops.tsv"

        private fun assetLoader(context: Context, assetPath: String): () -> List<StationRecord> = {
            fun read(path: String): List<StationRecord> = runCatching {
                context.assets.open(path).bufferedReader().useLines { lines ->
                    lines.filterNot { it.startsWith("#") }.mapNotNull(::parseLine).toList()
                }
            }.getOrDefault(emptyList())

            val rail = read(assetPath)
            if (assetPath == DEFAULT_ASSET_PATH) rail + read(TRANSIT_ASSET_PATH) else rail
        }

        internal fun parseLine(line: String): StationRecord? {
            val parts = line.split('\t')
            if (parts.size < 5) return null
            val eva = parts[0].trim()
            val name = parts[1].trim()
            val lat = parts[2].toDoubleOrNull() ?: return null
            val lon = parts[3].toDoubleOrNull() ?: return null
            val importance = parts[4].toIntOrNull() ?: 2
            if (eva.isEmpty() || !eva.all(Char::isDigit) || name.isEmpty()) return null
            return StationRecord(
                eva = eva,
                name = name,
                latitude = lat,
                longitude = lon,
                importance = importance.coerceIn(0, 3),
            )
        }

        internal fun rankStations(
            stations: List<StationRecord>,
            query: String,
            limit: Int = 8,
            nearLatitude: Double? = null,
            nearLongitude: Double? = null,
        ): List<Location> {
            val q = query.trim().lowercase()
            if (q.length < 2 || limit <= 0) return emptyList()
            val terms = q.split(Regex("[,\\s]+")).filter(String::isNotEmpty)
            val hubPrefix = "$q hbf"
            val order = compareBy<ScoredStation> { it.matchRank }
                .thenBy { it.hubRank }
                .thenBy { it.station.importance }
                .thenBy { it.distanceKm }
                .thenBy { it.station.searchName }
                .thenBy { it.station.eva }
            val best = PriorityQueue(limit, order.reversed())
            for (station in stations) {
                val name = station.searchName
                val index = name.indexOf(q)
                val rank = when {
                    name == q -> -1
                    index == 0 -> 0
                    index > 0 && name[index - 1].isWhitespace() -> 1
                    index > 0 || (terms.size > 1 && terms.all { it in name }) -> 2
                    else -> continue
                }
                val hubRank = when {
                    name.startsWith(hubPrefix) -> 0
                    " hbf" in name || " hauptbahnhof" in name -> 1
                    else -> 2
                }
                val distanceKm = if (nearLatitude != null && nearLongitude != null) {
                    haversineKm(nearLatitude, nearLongitude, station.latitude, station.longitude)
                } else {
                    Double.POSITIVE_INFINITY
                }
                val candidate = ScoredStation(station, rank, hubRank, distanceKm)
                if (best.size < limit) {
                    best.add(candidate)
                } else if (order.compare(candidate, best.peek()) < 0) {
                    best.poll()
                    best.add(candidate)
                }
            }
            return best.sortedWith(order).map { it.station.toLocation() }
        }

        internal fun haversineKm(
            lat1: Double,
            lon1: Double,
            lat2: Double,
            lon2: Double,
        ): Double {
            val earthRadiusKm = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return earthRadiusKm * c
        }
    }
}

internal data class StationRecord(
    val eva: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /** 0 = long-distance, 1–2 = regional rail, 3 = other stops. */
    val importance: Int,
) {
    val searchName = name.lowercase()

    fun toLocation(): Location = Location(
        id = eva,
        name = name,
        type = LocationType.STATION,
        latitude = latitude,
        longitude = longitude,
        evaNumber = eva,
    )
}

private data class ScoredStation(
    val station: StationRecord,
    val matchRank: Int,
    val hubRank: Int,
    val distanceKm: Double,
)
