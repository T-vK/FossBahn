package de.openbahn.navigator.ui.util

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import de.openbahn.api.coordinatesFromHaltId
import de.openbahn.model.StopEvent
import de.openbahn.navigator.R
import de.openbahn.navigator.data.ExternalMapProvider
import de.openbahn.navigator.data.StationIndex
import de.openbahn.navigator.data.UserPreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private val evaInHaltId = Regex("""(?:^|@)L=(\d+)(?:@|$)""")

@Composable
fun rememberOpenExternalMap(
    label: String,
    id: String?,
    coordinates: Pair<Double, Double>? = null,
    walkingOrigin: StopEvent? = null,
): (Boolean) -> Unit {
    val context = LocalContext.current
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val preferences: UserPreferencesRepository = koinInject()
    val directory: StationIndex = koinInject()
    return { navigate ->
        scope.launch {
            val provider = preferences.externalMapProvider.first()
            val (destination, origin) = withContext(Dispatchers.Default) {
                val point = coordinates ?: directory.coordinatesForNavigation(id)
                val start = if (navigate && provider == ExternalMapProvider.OSMAND) {
                    directory.coordinatesForNavigation(walkingOrigin?.id)
                } else {
                    null
                }
                point to start
            }
            val uri = externalMapUri(provider, label, destination, origin, navigate)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.error_no_map_handler, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private fun StationIndex.coordinatesForNavigation(id: String?): Pair<Double, Double>? {
    val eva = id?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        ?: id?.let { evaInHaltId.find(it)?.groupValues?.get(1) }
    return coordinatesFromHaltId(id) ?: coordinatesForEva(eva)
}

internal fun externalMapUri(
    provider: ExternalMapProvider,
    label: String,
    destination: Pair<Double, Double>?,
    origin: Pair<Double, Double>?,
    navigate: Boolean,
): Uri {
    val point = destination?.let { (lat, lon) -> "$lat,$lon" }
    return when (provider) {
        ExternalMapProvider.GOOGLE_MAPS -> {
            Uri.parse(if (navigate) "https://www.google.com/maps/dir/" else "https://www.google.com/maps/search/")
                .buildUpon()
                .appendQueryParameter("api", "1")
                .apply {
                    if (navigate) {
                        appendQueryParameter("destination", point ?: label)
                        appendQueryParameter("travelmode", "walking")
                        appendQueryParameter("dir_action", "navigate")
                    } else {
                        appendQueryParameter("query", point ?: label)
                    }
                }
                .build()
        }
        ExternalMapProvider.OSMAND -> {
            val path = when {
                point == null -> "search"
                navigate -> "navigate/"
                else -> ""
            }
            Uri.parse("https://osmand.net/map/$path").buildUpon().apply {
                when {
                    destination == null -> appendQueryParameter("q", label)
                    navigate -> {
                        origin?.let { (lat, lon) -> appendQueryParameter("start", "$lat,$lon") }
                        // OsmAnd mobile reads "end"; its web route planner reads "finish".
                        appendQueryParameter("end", point)
                        appendQueryParameter("finish", point)
                        appendQueryParameter("type", "osmand")
                        appendQueryParameter("profile", "pedestrian")
                    }
                    else -> appendQueryParameter("pin", point)
                }
                destination?.let { (lat, lon) -> fragment("17/$lat/$lon") }
            }.build()
        }
        ExternalMapProvider.ORGANIC_MAPS -> {
            when {
                point == null -> Uri.parse("https://omaps.app/search").buildUpon()
                    .appendQueryParameter("query", label).build()
                navigate -> Uri.parse("https://omaps.app/v2/nav").buildUpon()
                    .appendQueryParameter("origin", "currentLocation")
                    .appendQueryParameter("destination", point)
                    .appendQueryParameter("destination_name", label)
                    .appendQueryParameter("mode", "walk")
                    .build()
                else -> Uri.parse("https://omaps.app/map").buildUpon()
                    .appendQueryParameter("v", "1")
                    .appendQueryParameter("ll", point)
                    .appendQueryParameter("n", label)
                    .build()
            }
        }
    }
}

@Composable
fun NavigateToStopIconButton(
    onClick: () -> Unit,
    testTag: String = "navigate_to_stop",
) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(testTag)) {
        Icon(
            Icons.Default.Navigation,
            contentDescription = stringResource(R.string.map_actions),
        )
    }
}

@Composable
fun StopMapActionsDialog(
    stop: StopEvent,
    onDismiss: () -> Unit,
    walkingOrigin: StopEvent? = null,
) {
    val open = rememberOpenExternalMap(stop.name, stop.id, walkingOrigin = walkingOrigin)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stop.name) },
        text = {
            Column {
                TextButton(onClick = {
                    open(false)
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.navigate_to_stop))
                }
                TextButton(onClick = {
                    open(true)
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.navigate_here))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
