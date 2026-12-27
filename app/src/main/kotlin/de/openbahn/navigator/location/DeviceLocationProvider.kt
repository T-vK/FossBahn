package de.openbahn.navigator.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import de.openbahn.api.haltIdForCoordinates
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class LastKnownGpsPosition(
    val location: Location,
    val timestampMillis: Long,
    val accuracyMeters: Int,
)

class DeviceLocationProvider(private val context: Context) {
    private val manager get() = context.getSystemService(LocationManager::class.java)

    fun isGpsEnabled(): Boolean = manager.isProviderEnabled(LocationManager.GPS_PROVIDER)

    fun hasPrecisePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun findFreshGpsFix(): Location? {
        if (!hasPrecisePermission() || !isGpsEnabled()) return null
        val gps = manager
        val startedAt = SystemClock.elapsedRealtimeNanos()
        return withTimeoutOrNull(20_000L) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : LocationListenerCompat {
                    override fun onLocationChanged(fix: android.location.Location) {
                        if (fix.elapsedRealtimeNanos < startedAt || !fix.hasAccuracy() ||
                            fix.accuracy !in 0f..75f || !continuation.isActive
                        ) return
                        gps.removeUpdates(this)
                        continuation.resume(fix.toSearchLocation())
                    }

                    override fun onProviderDisabled(provider: String) {
                        gps.removeUpdates(this)
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                try {
                    gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper())
                    continuation.invokeOnCancellation { gps.removeUpdates(listener) }
                } catch (_: IllegalArgumentException) {
                    continuation.resume(null)
                } catch (_: SecurityException) {
                    continuation.resume(null)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun lastKnownGpsPosition(): LastKnownGpsPosition? {
        if (!hasPrecisePermission()) return null
        val fix = runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
            ?: return null
        val age = SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos
        if (age !in 0..TimeUnit.HOURS.toNanos(24) || !fix.hasAccuracy() ||
            fix.accuracy !in 0f..Int.MAX_VALUE.toFloat()
        ) return null
        return LastKnownGpsPosition(
            location = fix.toSearchLocation(),
            timestampMillis = fix.time,
            accuracyMeters = ceil(fix.accuracy.toDouble()).toInt(),
        )
    }

    private fun android.location.Location.toSearchLocation(): Location {
        val label = String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude)
        return Location(
            id = haltIdForCoordinates(latitude, longitude, label),
            name = label,
            type = LocationType.ADDRESS,
            latitude = latitude,
            longitude = longitude,
        )
    }
}
