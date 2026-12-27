package de.openbahn.navigator.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import de.openbahn.api.haltIdForCoordinates
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

class DeviceLocationProvider(private val context: Context) {
    private val manager get() = context.getSystemService(LocationManager::class.java)

    fun isLocationEnabled(): Boolean = LocationManagerCompat.isLocationEnabled(manager)

    suspend fun resolveCurrentLocation(): Location? {
        if (!hasLocationPermission() || !isLocationEnabled()) return null
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { manager.isProviderEnabled(it) }
        val fixes = Channel<android.location.Location?>(providers.size)
        val requests = providers.map { provider ->
            CancellationSignal().also { signal ->
                try {
                    LocationManagerCompat.getCurrentLocation(
                        manager, provider, signal, ContextCompat.getMainExecutor(context),
                    ) { fixes.trySend(it) }
                } catch (_: IllegalArgumentException) {
                    fixes.trySend(null)
                } catch (_: SecurityException) {
                    fixes.trySend(null)
                }
            }
        }
        val fix = try {
            withTimeoutOrNull(15_000) {
                repeat(requests.size) { fixes.receive()?.let { return@withTimeoutOrNull it } }
                null
            }
        } finally {
            requests.forEach { it.cancel() }
            fixes.cancel()
        } ?: return null

        val label = String.format(Locale.ROOT, "%.5f, %.5f", fix.latitude, fix.longitude)
        return Location(
            id = haltIdForCoordinates(fix.latitude, fix.longitude, label),
            name = label,
            type = LocationType.ADDRESS,
            latitude = fix.latitude,
            longitude = fix.longitude,
        )
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }
}
