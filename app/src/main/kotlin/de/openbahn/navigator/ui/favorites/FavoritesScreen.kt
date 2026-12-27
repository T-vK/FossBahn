package de.openbahn.navigator.ui.favorites

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowOutward
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.openbahn.model.Location
import de.openbahn.navigator.R
import de.openbahn.navigator.data.ExternalMapProvider
import de.openbahn.navigator.data.FavoriteRoute
import de.openbahn.navigator.data.UserPreferencesRepository
import de.openbahn.navigator.ui.components.ActionSheet
import de.openbahn.navigator.ui.components.ActionSheetGroup
import de.openbahn.navigator.ui.components.ActionSheetItem
import de.openbahn.navigator.ui.util.rememberOpenExternalMap
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
    onBack: () -> Unit,
    onSearchRoute: () -> Unit,
    onSetFrom: (Location) -> Unit,
    onSetDestination: (Location) -> Unit,
    onPlanTrip: (Location) -> Unit,
    viewModel: FavoritesViewModel = koinViewModel(),
) {
    val routes by viewModel.routes.collectAsState()
    val stations by viewModel.favoriteLocations.collectAsState()
    var editMode by remember { mutableStateOf(false) }
    var selectedStation by remember { mutableStateOf<Location?>(null) }

    selectedStation?.let { station ->
        val lat = station.latitude
        val lon = station.longitude
        val coordinates = if (lat != null && lon != null) lat to lon else null
        val openMap = rememberOpenExternalMap(station.name, station.id, coordinates)
        val preferences: UserPreferencesRepository = koinInject()
        val provider by preferences.externalMapProvider.collectAsState(ExternalMapProvider.GOOGLE_MAPS)
        ActionSheet(station.name, Icons.Default.Place, { selectedStation = null }) {
            ActionSheetGroup {
                ActionSheetItem(
                    title = stringResource(R.string.favorite_plan_trip),
                    icon = Icons.Default.Route,
                    summary = stringResource(R.string.favorite_plan_trip_summary),
                    onClick = {
                        selectedStation = null
                        onPlanTrip(station)
                    },
                )
                HorizontalDivider()
                ActionSheetItem(
                    title = stringResource(R.string.favorite_set_destination),
                    icon = Icons.Default.Flag,
                    onClick = {
                        selectedStation = null
                        onSetDestination(station)
                    },
                )
                ActionSheetItem(
                    title = stringResource(R.string.favorite_set_from),
                    icon = Icons.Default.MyLocation,
                    onClick = {
                        selectedStation = null
                        onSetFrom(station)
                    },
                )
            }
            ActionSheetGroup {
                ActionSheetItem(
                    title = stringResource(R.string.navigate_external),
                    icon = Icons.Default.ArrowOutward,
                    summary = provider.displayName,
                    onClick = {
                        openMap(true)
                        selectedStation = null
                    },
                )
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.favorites_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    if (routes.isNotEmpty() || stations.isNotEmpty()) {
                        IconButton(onClick = { editMode = !editMode }) {
                            Icon(
                                imageVector = if (editMode) Icons.Default.Check else Icons.Default.Edit,
                                contentDescription = stringResource(
                                    if (editMode) R.string.favorites_done else R.string.favorites_edit,
                                ),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(stringResource(R.string.favorites_routes_section))
            }
            if (routes.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.favorites_routes_empty),
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            } else {
                items(routes, key = { it.id }) { route ->
                    FavoriteRouteRow(
                        route = route,
                        editMode = editMode,
                        onSearch = {
                            viewModel.searchRoute(route)
                            onSearchRoute()
                        },
                        onDelete = { viewModel.deleteRoute(route.id) },
                    )
                }
            }
            item {
                Text(
                    stringResource(R.string.favorites_stations_section),
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
            }
            if (stations.isEmpty()) {
                item {
                    Text(stringResource(R.string.favorites_stations_empty))
                }
            } else {
                items(stations, key = { it.evaNumber ?: it.id }) { location ->
                    Card(
                        Modifier.fillMaxWidth().clickable(enabled = !editMode) { selectedStation = location },
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(location.name)
                            if (editMode) {
                                TextButton(onClick = { viewModel.removeFavoriteLocation(location) }) {
                                    Text(stringResource(R.string.delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoriteRouteRow(
    route: FavoriteRoute,
    editMode: Boolean,
    onSearch: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSearch, enabled = !editMode),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(route.label ?: "${route.from.name} → ${route.to.name}")
            if (editMode) {
                TextButton(onClick = onDelete) {
                    Text(stringResource(R.string.delete))
                }
            }
        }
    }
}
