package de.openbahn.navigator.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Settings as SettingsGlyph
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.openbahn.api.BahnVorhersageClient
import de.openbahn.api.DbVendoClient
import de.openbahn.api.JourneySearchTime
import de.openbahn.api.debug.OpenBahnDebugLog
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.JourneySource
import de.openbahn.model.Location
import de.openbahn.model.RatedJourney
import de.openbahn.navigator.R
import de.openbahn.navigator.navigation.JourneyNavigation
import de.openbahn.navigator.ui.components.ActionSheet
import de.openbahn.navigator.ui.components.ActionSheetGroup
import de.openbahn.navigator.ui.components.ActionSheetItem
import de.openbahn.navigator.ui.components.ErrorBanner
import de.openbahn.navigator.ui.components.JourneyCard
import de.openbahn.navigator.ui.components.LoadingIndicator
import de.openbahn.navigator.data.stableKey
import de.openbahn.navigator.ui.util.bahnBrowserIntent
import de.openbahn.navigator.ui.util.bahnSearchUri
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onOpenDrawer: () -> Unit,
    onOpenFilters: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenJourneyDetail: () -> Unit,
    viewModel: SearchViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val dbLiveDataPaused by koinInject<DbVendoClient>().liveDataPaused.collectAsState()
    val predictionsPaused by koinInject<BahnVorhersageClient>().requestsPaused.collectAsState()
    val showLiveDataPause = state.journeys.isNotEmpty() && !state.usingTransitous && dbLiveDataPaused
    val showPredictionPause = state.journeys.isNotEmpty() && !state.usingTransitous &&
        state.showPredictions && predictionsPaused

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val dismissKeyboard = rememberDismissSearchKeyboard()
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            viewModel.search()
        } else {
            viewModel.reportLocationPermissionDenied()
        }
    }

    fun submitSearch() {
        dismissKeyboard()
        if (state.needsGps && ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_FINE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        } else {
            viewModel.search()
        }
    }

    fun submitBrowserSearch() {
        dismissKeyboard()
        val request = state
        val whenTime = if (request.useNow) JourneySearchTime.nowBerlin() else request.departureTime
        scope.launch {
            val stops = viewModel.resolveBrowserStops(request)
            if (stops == null) {
                Toast.makeText(context, R.string.search_browser_choose_stops, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (from, to) = stops
            val uri = bahnSearchUri(from, to, whenTime, request.options.arrivalSearch)
            try {
                context.startActivity(bahnBrowserIntent(uri))
                OpenBahnDebugLog.d("Search", "Opened bahn.de in the browser (arriveBy=${request.options.arrivalSearch})")
            } catch (_: ActivityNotFoundException) {
                OpenBahnDebugLog.w("Search", "Could not open bahn.de: no HTTPS browser")
                Toast.makeText(context, R.string.error_no_browser, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(state.returnToForm, state.searchFromFavorite) {
        if (state.returnToForm) {
            dismissKeyboard()
            listState.scrollToItem(0)
            viewModel.consumeReturnToForm()
        }
        if (state.searchFromFavorite) {
            viewModel.consumeFavoriteSearch()
            submitSearch()
        }
    }

    val locationError = state.locationStatus?.takeUnless { it == "location_waiting" }
    if (locationError != null) {
        ActionSheet(
            title = stringResource(errorStringRes(locationError)),
            icon = Icons.Default.GpsOff,
            onDismiss = viewModel::dismissLocationStatus,
        ) {
            ActionSheetGroup {
                when (locationError) {
                    "error_location_disabled" -> ActionSheetItem(
                        title = stringResource(R.string.open_location_settings),
                        icon = Icons.Default.SettingsGlyph,
                        onClick = {
                            viewModel.dismissLocationStatus()
                            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        },
                    )
                    "error_location_permission" -> ActionSheetItem(
                        title = stringResource(R.string.open_app_location_settings),
                        icon = Icons.Default.SettingsGlyph,
                        onClick = {
                            viewModel.dismissLocationStatus()
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                            )
                        },
                    )
                    else -> ActionSheetItem(
                        title = stringResource(R.string.wait_for_gps),
                        icon = Icons.Default.MyLocation,
                        onClick = { submitSearch() },
                    )
                }
                state.gpsFallback?.let { fallback ->
                    ActionSheetItem(
                        title = stringResource(R.string.use_last_known_position),
                        icon = Icons.Default.History,
                        summary = stringResource(
                            R.string.last_known_position_details,
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(fallback.timestampMillis)),
                            fallback.accuracyMeters,
                        ),
                        onClick = viewModel::searchWithLastKnownPosition,
                    )
                }
            }
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.useNow, lifecycle) {
        if (!state.useNow) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewModel.refreshNowTime()
                delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
            }
        }
    }

    LaunchedEffect(state.scrollToResultsToken) {
        if (state.scrollToResultsToken == 0L) return@LaunchedEffect
        val index = firstResultListIndex(state, showLiveDataPause || showPredictionPause) ?: return@LaunchedEffect
        listState.animateScrollToItem(index)
    }

    LaunchedEffect(state.isLoading) {
        if (state.isLoading) dismissKeyboard()
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    modifier = Modifier.testTag("search_screen_title"),
                    title = { Text(stringResource(R.string.search_title)) },
                    navigationIcon = {
                        IconButton(onClick = {
                            dismissKeyboard()
                            onOpenDrawer()
                        }) {
                            Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.menu_open))
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            dismissKeyboard()
                            onOpenFavorites()
                        }) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = stringResource(R.string.search_open_favorites),
                            )
                        }
                        IconButton(onClick = {
                            dismissKeyboard()
                            onOpenFilters()
                        }) {
                            Icon(Icons.Default.FilterList, contentDescription = stringResource(R.string.filters))
                        }
                    },
                )
                if (state.locationStatus == "location_waiting") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.location_waiting),
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                        )
                        IconButton(onClick = viewModel::dismissLocationStatus) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel))
                        }
                    }
                }
                if (state.usingLastKnownPosition) {
                    Text(
                        stringResource(R.string.using_last_known_position),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .dismissKeyboardOnTap(dismissKeyboard)
                .testTag("search_results"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "from_field") {
                SearchLocationField(
                    value = state.fromQuery,
                    usesGps = state.fromUsesGps,
                    onValueChange = viewModel::setFromQuery,
                    label = stringResource(R.string.from),
                    onFocusChanged = viewModel::onFromFocusChanged,
                    onUseCurrentLocation = {
                        dismissKeyboard()
                        viewModel.useCurrentLocationForFrom()
                    },
                    onImeDone = dismissKeyboard,
                    testTag = "search_from",
                    leadingTrailing = {
                        IconButton(onClick = {
                            dismissKeyboard()
                            viewModel.swapLocations()
                        }) {
                            Icon(Icons.Default.SwapVert, contentDescription = stringResource(R.string.swap_stations))
                        }
                    },
                )
            }
            if (state.activeLocationField == ActiveLocationField.FROM && state.fromSuggestions.isNotEmpty()) {
                item(key = "from_suggestions") {
                    SuggestionList(
                        suggestions = state.fromSuggestions,
                        favoriteKeys = state.favoriteLocationKeys,
                        showSectionHeaders = state.fromQuery.isBlank(),
                        onSelect = { loc ->
                            dismissKeyboard()
                            viewModel.selectFrom(loc)
                        },
                        onToggleFavorite = viewModel::toggleFavoriteLocation,
                    )
                }
                if (state.cachedRecent.isNotEmpty()) {
                    item(key = "clear_recent_from") {
                        TextButton(onClick = {
                            dismissKeyboard()
                            viewModel.clearRecentLocations()
                        }) {
                            Text(stringResource(R.string.clear_recent_locations))
                        }
                    }
                }
            }
            if (state.showViaStopsEditor) {
                state.viaStops.forEachIndexed { index, via ->
                    item(key = "via_field_$index") {
                        SearchLocationField(
                            value = via.query,
                            usesGps = via.usesGps,
                            onValueChange = { viewModel.setViaQuery(index, it) },
                            label = via.stayMinutes?.let { stay ->
                                stringResource(R.string.search_via_stop_with_stay, index + 1, stay)
                            } ?: stringResource(R.string.search_via_stop, index + 1),
                            onFocusChanged = { focused -> viewModel.onViaFocusChanged(index, focused) },
                            onUseCurrentLocation = {
                                dismissKeyboard()
                                viewModel.useCurrentLocationForVia(index)
                            },
                            onImeDone = dismissKeyboard,
                            testTag = "search_via_$index",
                            leadingTrailing = {
                                IconButton(onClick = {
                                    dismissKeyboard()
                                    viewModel.removeViaStop(index)
                                }) {
                                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.remove))
                                }
                            },
                        )
                    }
                }
                val activeVia = state.activeViaIndex
                if (activeVia != null && state.viaSuggestions.isNotEmpty()) {
                    item(key = "via_suggestions") {
                        SuggestionList(
                            suggestions = state.viaSuggestions,
                            favoriteKeys = state.favoriteLocationKeys,
                            showSectionHeaders = false,
                            onSelect = { loc ->
                                dismissKeyboard()
                                viewModel.selectVia(activeVia, loc)
                            },
                            onToggleFavorite = viewModel::toggleFavoriteLocation,
                        )
                    }
                }
            }
            item(key = "to_field") {
                SearchLocationField(
                    value = state.toQuery,
                    usesGps = state.toUsesGps,
                    onValueChange = viewModel::setToQuery,
                    label = stringResource(R.string.to),
                    onFocusChanged = viewModel::onToFocusChanged,
                    onUseCurrentLocation = {
                        dismissKeyboard()
                        viewModel.useCurrentLocationForTo()
                    },
                    onImeDone = dismissKeyboard,
                    testTag = "search_to",
                )
            }
            if (state.activeLocationField == ActiveLocationField.TO && state.toSuggestions.isNotEmpty()) {
                item(key = "to_suggestions") {
                    SuggestionList(
                        suggestions = state.toSuggestions,
                        favoriteKeys = state.favoriteLocationKeys,
                        showSectionHeaders = state.toQuery.isBlank(),
                        onSelect = { loc ->
                            dismissKeyboard()
                            viewModel.selectTo(loc)
                        },
                        onToggleFavorite = viewModel::toggleFavoriteLocation,
                    )
                }
                if (state.cachedRecent.isNotEmpty()) {
                    item(key = "clear_recent_to") {
                        TextButton(onClick = {
                            dismissKeyboard()
                            viewModel.clearRecentLocations()
                        }) {
                            Text(stringResource(R.string.clear_recent_locations))
                        }
                    }
                }
            }
            if (state.showViaStopsEditor) {
                item(key = "via_add") {
                    TextButton(
                        onClick = {
                            dismissKeyboard()
                            viewModel.addViaStop()
                        },
                        modifier = Modifier.testTag("search_add_another_via"),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text(stringResource(R.string.search_add_another_via))
                        }
                    }
                }
                item(key = "via_toggle") {
                    TextButton(onClick = {
                        dismissKeyboard()
                        viewModel.toggleViaStopsEditor()
                    }) {
                        Text(stringResource(R.string.search_hide_via_stops))
                    }
                }
            } else {
                item(key = "via_toggle") {
                    TextButton(
                        onClick = {
                            dismissKeyboard()
                            viewModel.toggleViaStopsEditor()
                        },
                        modifier = Modifier.testTag("search_add_via_stop"),
                    ) {
                        Text(stringResource(R.string.search_add_via_stop))
                    }
                }
            }
            item(key = "when_section") {
                SearchWhenSection(
                    departureTime = state.departureTime,
                    arrivalSearch = state.options.arrivalSearch,
                    isNow = state.useNow,
                    onNow = viewModel::selectNow,
                    onDepartureTimeChange = viewModel::setDepartureTime,
                    onArrivalSearchChange = { arrival ->
                        viewModel.updateOptions(state.options.copy(arrivalSearch = arrival))
                    },
                    onDismissKeyboard = dismissKeyboard,
                    modifier = Modifier.testTag("search_when_section"),
                )
            }
            item(key = "search_button") {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .testTag("search_automatic_transitous")
                            .toggleable(
                                value = state.automaticTransitousFallback,
                                enabled = !state.isLoading,
                                role = Role.Switch,
                                onValueChange = viewModel::setAutomaticTransitousFallback,
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                stringResource(R.string.search_automatic_transitous),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (state.automaticTransitousFallback) {
                                Text(
                                    stringResource(R.string.search_automatic_transitous_disclosure),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Switch(
                            checked = state.automaticTransitousFallback,
                            onCheckedChange = null,
                            enabled = !state.isLoading,
                        )
                    }
                    Button(
                        onClick = ::submitSearch,
                        modifier = Modifier.fillMaxWidth().testTag("search_button"),
                        enabled = !state.isLoading && state.locationStatus != "location_waiting",
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null)
                        Text(
                            stringResource(R.string.search_connections),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = ::submitBrowserSearch,
                        modifier = Modifier.fillMaxWidth().testTag("search_bahn_direct"),
                        enabled = !state.isLoading && state.locationStatus != "location_waiting",
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                        Text(
                            stringResource(R.string.search_open_bahn),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    val neutralOptions = JourneySearchOptions(locale = state.options.locale)
                    if (state.options.copy(arrivalSearch = false, departureTime = null) != neutralOptions ||
                        state.viaStops.any { it.query.isNotBlank() || it.usesGps }
                    ) {
                        Text(
                            stringResource(R.string.search_browser_review_filters),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (state.from != null && state.to != null && state.hasSearched) {
                item(key = "save_favorite_route") {
                    TextButton(onClick = {
                        dismissKeyboard()
                        viewModel.saveCurrentRouteAsFavorite()
                    }) {
                        Text(stringResource(R.string.save_favorite_route))
                    }
                }
            }
            state.error?.let { key ->
                item(key = "error") {
                    Column {
                        ErrorBanner(stringResource(errorStringRes(key)))
                        if (state.transitousAvailable && !state.isLoading && viewModel.canSearchWithTransitous(state)) {
                            Text(
                                stringResource(R.string.search_transitous_privacy),
                                modifier = Modifier.padding(top = 8.dp),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            OutlinedButton(
                                onClick = {
                                    dismissKeyboard()
                                    viewModel.searchWithTransitous()
                                },
                                modifier = Modifier.fillMaxWidth().testTag("search_transitous"),
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null)
                                Text(stringResource(R.string.search_transitous), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        if (key == "error_api_blocked" || key == "error_transitous") {
                            OutlinedButton(
                                onClick = ::submitBrowserSearch,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("search_open_bahn"),
                            ) {
                                Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                                Text(stringResource(R.string.search_open_bahn), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }
            state.info?.let { key ->
                item(key = "info") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Text(
                            stringResource(infoStringRes(key)),
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            if (state.usingTransitous) {
                if (state.isLoading) {
                    item(key = "transitous_loading") {
                        Text(
                            stringResource(R.string.search_transitous_loading),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                } else if (state.error == null) {
                    item(key = "transitous_source") { TransitousAttribution() }
                }
            }
            if (showLiveDataPause || showPredictionPause) {
                item(key = "optional_requests_paused") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (showLiveDataPause) ErrorBanner(stringResource(R.string.tracking_live_data_paused))
                        if (showPredictionPause) ErrorBanner(stringResource(R.string.search_predictions_paused))
                    }
                }
            }
            if (state.isLoading) {
                item(key = "loading") {
                    LoadingIndicator()
                }
            }
            if (state.isRefiningArrivalResults && state.journeys.isNotEmpty()) {
                item(key = "refining_arrival_results") {
                    ArrivalRefinementIndicator(
                        modifier = Modifier.testTag("search_refining_arrival_results"),
                    )
                }
            }
            if (state.hasSearched && state.journeys.isNotEmpty()) {
                if (state.pagingEarlier != null || state.hiddenArrivalJourneys.isNotEmpty()) {
                    item(key = "load_earlier") {
                        PagingConnectionsButton(
                            label = stringResource(R.string.load_earlier_connections),
                            onClick = {
                                dismissKeyboard()
                                viewModel.loadEarlierConnections()
                            },
                            enabled = !state.isLoading && !state.isLoadingEarlier,
                            isLoading = state.isLoadingEarlier,
                            testTag = "load_earlier_connections",
                        )
                    }
                }
            }
            val ratedById = state.ratedJourneys.associateBy { it.journey.id }
            val predictionsRequested = state.showPredictions && state.hasSearched && !state.usingTransitous
            val minTransferMinutes = state.options.minTransferMinutes
            items(state.journeys, key = { it.id }) { journey ->
                val rated = ratedById[journey.id]
                if (rated != null) {
                    JourneyResultItem(
                        ratedJourney = rated,
                        predictionsRequested = predictionsRequested,
                        minTransferMinutes = minTransferMinutes,
                        onOpenDetail = onOpenJourneyDetail,
                        onTrack = { viewModel.trackJourney(rated.journey) },
                        onExtendTransferTime = viewModel::extendTransferTimeAt,
                        currentTransferStayMinutes = viewModel::currentStayMinutesAt,
                        dismissKeyboard = dismissKeyboard,
                    )
                } else {
                    val isDbJourney = journey.source == JourneySource.DB
                    JourneyCard(
                        journey = journey,
                        predictionsRequested = predictionsRequested,
                        onExtendTransferTime = if (isDbJourney) viewModel::extendTransferTimeAt else null,
                        currentTransferStayMinutes = viewModel::currentStayMinutesAt,
                        onOpenFullscreen = {
                            dismissKeyboard()
                            JourneyNavigation.set(
                                journey,
                                predictionsRequested = predictionsRequested,
                                minTransferMinutes = minTransferMinutes,
                            )
                            onOpenJourneyDetail()
                        },
                        onTrack = if (isDbJourney) {
                            {
                                dismissKeyboard()
                                viewModel.trackJourney(journey)
                            }
                        } else null,
                    )
                }
            }
            if (state.hasSearched && state.journeys.isNotEmpty() && state.pagingLater != null) {
                item(key = "load_later") {
                    PagingConnectionsButton(
                        label = stringResource(R.string.load_later_connections),
                        onClick = {
                            dismissKeyboard()
                            viewModel.loadLaterConnections()
                        },
                        enabled = !state.isLoading && !state.isLoadingLater,
                        isLoading = state.isLoadingLater,
                        testTag = "load_later_connections",
                    )
                }
            }
            item(key = "list_bottom_spacer") {
                Spacer(Modifier.padding(bottom = 8.dp))
            }
        }
    }

    if (state.showOnboarding) {
        DeutschlandTicketOnboardingDialog(
            onDismissOnly = viewModel::dismissOnboarding,
            onEnableFilter = { viewModel.completeOnboarding(deutschlandTicketOnly = true) },
        )
    }
}

@Composable
private fun ArrivalRefinementIndicator(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource(R.string.search_refining_arrival_results),
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PagingConnectionsButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    isLoading: Boolean,
    testTag: String,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .testTag(testTag),
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    ) {
        if (isLoading) {
            androidx.compose.material3.CircularProgressIndicator(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(16.dp),
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** List index of the first connection card, matching [SearchScreen] item order. */
private fun firstResultListIndex(state: SearchUiState, showPause: Boolean): Int? {
    if (!state.hasSearched || state.isLoading) return null
    if (state.journeys.isEmpty() && state.ratedJourneys.isEmpty()) return null

    var index = 0
    index++ // from_field
    if (state.activeLocationField == ActiveLocationField.FROM && state.fromSuggestions.isNotEmpty()) {
        index++
        if (state.cachedRecent.isNotEmpty()) index++
    }
    if (state.showViaStopsEditor) {
        index += state.viaStops.size
        if (state.activeViaIndex != null && state.viaSuggestions.isNotEmpty()) index++
    }
    index++ // to_field
    if (state.activeLocationField == ActiveLocationField.TO && state.toSuggestions.isNotEmpty()) {
        index++
        if (state.cachedRecent.isNotEmpty()) index++
    }
    if (state.showViaStopsEditor) {
        index++ // add another via
        index++ // hide via stops
    } else {
        index++ // add via stop
    }
    index++ // when_section
    index++ // search_button
    if (state.from != null && state.to != null && state.hasSearched) index++
    if (state.error != null) index++
    if (state.info != null) index++
    if (state.usingTransitous || showPause) return index
    if (state.isLoading) index++
    if (state.isRefiningArrivalResults && state.journeys.isNotEmpty()) index++
    if (state.hasSearched && state.journeys.isNotEmpty() &&
        (state.pagingEarlier != null || state.hiddenArrivalJourneys.isNotEmpty())
    ) index++
    return index
}

@Composable
private fun JourneyResultItem(
    ratedJourney: RatedJourney,
    predictionsRequested: Boolean,
    minTransferMinutes: Int?,
    onOpenDetail: () -> Unit,
    onTrack: () -> Unit,
    onExtendTransferTime: (de.openbahn.model.Location, Int?) -> Unit,
    currentTransferStayMinutes: (de.openbahn.model.Location) -> Int?,
    dismissKeyboard: () -> Unit,
) {
    JourneyCard(
        journey = ratedJourney.journey,
        prediction = ratedJourney,
        predictionsRequested = predictionsRequested,
        onExtendTransferTime = onExtendTransferTime,
        currentTransferStayMinutes = currentTransferStayMinutes,
        onOpenFullscreen = {
            dismissKeyboard()
            JourneyNavigation.set(
                ratedJourney.journey,
                prediction = ratedJourney,
                predictionsRequested = predictionsRequested,
                minTransferMinutes = minTransferMinutes,
            )
            onOpenDetail()
        },
        onTrack = {
            dismissKeyboard()
            onTrack()
        },
    )
}

@Composable
private fun SuggestionList(
    suggestions: List<Location>,
    favoriteKeys: Set<String>,
    showSectionHeaders: Boolean,
    onSelect: (Location) -> Unit,
    onToggleFavorite: (Location) -> Unit,
) {
    val limited = suggestions.take(8)
    val favorites = limited.filter { it.stableKey() in favoriteKeys }
    val others = limited.filter { it.stableKey() !in favoriteKeys }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (showSectionHeaders && favorites.isNotEmpty()) {
            Text(
                stringResource(R.string.suggestions_favorites),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
            favorites.forEach { loc ->
                SuggestionRow(loc, favoriteKeys, onSelect, onToggleFavorite)
            }
        }
        if (showSectionHeaders && others.isNotEmpty()) {
            Text(
                stringResource(R.string.suggestions_recent),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = if (favorites.isNotEmpty()) 8.dp else 4.dp),
            )
            others.forEach { loc ->
                SuggestionRow(loc, favoriteKeys, onSelect, onToggleFavorite)
            }
        }
        if (!showSectionHeaders) {
            limited.forEach { loc ->
                SuggestionRow(loc, favoriteKeys, onSelect, onToggleFavorite)
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    loc: Location,
    favoriteKeys: Set<String>,
    onSelect: (Location) -> Unit,
    onToggleFavorite: (Location) -> Unit,
) {
    val key = loc.stableKey()
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("location_suggestion_${loc.evaNumber ?: loc.id}")
            .clickable { onSelect(loc) }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            loc.name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        IconButton(onClick = { onToggleFavorite(loc) }) {
            val isFav = key in favoriteKeys
            Icon(
                if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = stringResource(
                    if (isFav) R.string.remove_favorite_station else R.string.add_favorite_station,
                ),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun errorStringRes(key: String): Int = when (key) {
    "error_select_stations" -> R.string.error_select_stations
    "error_select_via_stop" -> R.string.error_select_via_stop
    "error_api_blocked" -> R.string.error_api_blocked
    "error_transitous" -> R.string.error_transitous
    "error_network" -> R.string.error_network
    "error_parse" -> R.string.error_parse
    "error_location_permission" -> R.string.error_location_permission
    "error_location_disabled" -> R.string.error_location_disabled
    "error_location_unavailable" -> R.string.error_location_unavailable
    "track_missing_stations" -> R.string.track_missing_stations
    else -> R.string.error_search_failed
}

private fun infoStringRes(key: String): Int = when (key) {
    "info_no_connections" -> R.string.info_no_connections
    "info_no_connections_dticket" -> R.string.info_no_connections_dticket
    "info_no_connections_filters" -> R.string.info_no_connections_filters
    "track_started" -> R.string.track_started
    "track_already_arrived" -> R.string.track_already_arrived
    else -> R.string.info_no_connections
}

@Composable
internal fun TransitousAttribution() {
    val uriHandler = LocalUriHandler.current
    Column(modifier = Modifier.fillMaxWidth().testTag("transitous_source")) {
        Text(
            text = stringResource(R.string.search_transitous_results),
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = { uriHandler.openUri("https://transitous.org/sources/") }) {
            Text(stringResource(R.string.search_transitous_sources))
        }
        TextButton(onClick = { uriHandler.openUri("https://www.openstreetmap.org/copyright") }) {
            Text(stringResource(R.string.search_openstreetmap_attribution))
        }
    }
}
