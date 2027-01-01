package de.openbahn.navigator.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.openbahn.api.DbApiBlockedException
import de.openbahn.api.JourneyRatingOptions
import de.openbahn.api.DbApiException
import de.openbahn.api.DbParseException
import de.openbahn.api.JourneySearchTime
import de.openbahn.api.debug.OpenBahnDebugLog
import de.openbahn.api.TransitousClient
import de.openbahn.api.TransitousHttpException
import de.openbahn.api.coordinatesFromHaltId
import de.openbahn.api.haltIdForJourney
import de.openbahn.api.locationTypeFromHaltId
import de.openbahn.model.AccessibilityFilter
import de.openbahn.model.RoutingMode
import de.openbahn.model.Journey
import de.openbahn.model.JourneySearchResult
import de.openbahn.model.JourneySearchOptions
import de.openbahn.model.Location
import de.openbahn.model.LocationType
import de.openbahn.model.OnTimeToleranceSettings
import de.openbahn.model.RatedJourney
import de.openbahn.model.TransportProduct
import de.openbahn.model.ViaStop
import de.openbahn.navigator.data.AlternativesSearchRequest
import de.openbahn.navigator.location.DeviceLocationProvider
import de.openbahn.navigator.location.LastKnownGpsPosition
import de.openbahn.navigator.data.FavoriteRoute
import de.openbahn.navigator.data.FavoriteRouteRepository
import de.openbahn.navigator.data.LocationHistoryRepository
import de.openbahn.navigator.data.StationIndex
import de.openbahn.navigator.data.autocompleteMatchRank
import de.openbahn.navigator.data.matchesAutocompleteQuery
import de.openbahn.navigator.data.stableKey
import de.openbahn.navigator.data.PendingSearchRepository
import de.openbahn.navigator.data.TrackedJourneyRepository
import android.content.Context
import de.openbahn.navigator.data.UserPreferencesRepository
import de.openbahn.navigator.locale.AppLanguage
import de.openbahn.navigator.domain.JourneySearchRepository
import de.openbahn.navigator.tracking.DelayTrackingWorker
import java.io.IOException
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ActiveLocationField {
    NONE,
    FROM,
    TO,
}

data class SearchUiState(
    val fromQuery: String = "",
    val toQuery: String = "",
    val from: Location? = null,
    val to: Location? = null,
    val activeLocationField: ActiveLocationField = ActiveLocationField.NONE,
    val fromSuggestions: List<Location> = emptyList(),
    val toSuggestions: List<Location> = emptyList(),
    val cachedRecent: List<Location> = emptyList(),
    val favoriteLocationKeys: Set<String> = emptySet(),
    val options: JourneySearchOptions = JourneySearchOptions(),
    val departureTime: LocalDateTime = JourneySearchTime.nowBerlin().truncatedTo(ChronoUnit.MINUTES),
    val useNow: Boolean = true,
    val locationStatus: String? = null,
    val gpsFallback: LastKnownGpsPosition? = null,
    val usingLastKnownPosition: Boolean = false,
    val fromUsesGps: Boolean = false,
    val toUsesGps: Boolean = false,
    val returnToForm: Boolean = false,
    val searchFromFavorite: Boolean = false,
    val journeys: List<Journey> = emptyList(),
    val ratedJourneys: List<RatedJourney> = emptyList(),
    val pagingEarlier: String? = null,
    val pagingLater: String? = null,
    /** Arrival-search connections hidden until the user taps "Earlier connections". */
    val hiddenArrivalJourneys: List<Journey> = emptyList(),
    val isLoading: Boolean = false,
    /** True while adjacent arrival-search pages are fetched after the first page is shown. */
    val isRefiningArrivalResults: Boolean = false,
    val isLoadingEarlier: Boolean = false,
    val isLoadingLater: Boolean = false,
    /** True while Bahn-Vorhersage ratings are still loading after connections are shown. */
    val predictionsLoading: Boolean = false,
    val error: String? = null,
    val info: String? = null,
    val showPredictions: Boolean = true,
    val transitousAvailable: Boolean = false,
    val automaticTransitousFallback: Boolean = false,
    val usingTransitous: Boolean = false,
    val locale: String = "de",
    val hasSearched: Boolean = false,
    val showOnboarding: Boolean = false,
    val onTimeTolerance: OnTimeToleranceSettings = OnTimeToleranceSettings(),
    /** Incremented when a new search returns results; UI scrolls to the first connection. */
    val scrollToResultsToken: Long = 0L,
    val viaStops: List<ViaStopField> = emptyList(),
    val showViaStopsEditor: Boolean = false,
    val activeViaIndex: Int? = null,
    val viaSuggestions: List<Location> = emptyList(),
) {
    val needsGps: Boolean get() = fromUsesGps || toUsesGps || viaStops.any { it.usesGps }
}

class SearchViewModel(
    private val searchUseCase: JourneySearchRepository,
    private val trackingRepository: TrackedJourneyRepository,
    private val locationHistory: LocationHistoryRepository,
    private val userPreferences: UserPreferencesRepository,
    private val favoriteRoutes: FavoriteRouteRepository,
    private val pendingSearch: PendingSearchRepository,
    private val deviceLocation: DeviceLocationProvider,
    private val appContext: Context,
    private val stationIndex: StationIndex = StationIndex(emptyList()),
    private val transitous: TransitousClient? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private var suggestJob: Job? = null
    private var searchJob: Job? = null
    private var lastSearchTime: LocalDateTime? = null
    private var predictionsJob: Job? = null
    private var searchGeneration: Long = 0L

    init {
        viewModelScope.launch {
            userPreferences.automaticTransitousFallback.collect { enabled ->
                _state.update { it.copy(automaticTransitousFallback = enabled) }
            }
        }
        viewModelScope.launch {
            userPreferences.onboardingCompleted.collect { done ->
                _state.update { it.copy(showOnboarding = !done) }
            }
        }
        viewModelScope.launch {
            locationHistory.observeRecent().collect { recent ->
                _state.update { it.copy(cachedRecent = recent) }
                refreshInstantSuggestions()
            }
        }
        viewModelScope.launch {
            locationHistory.observeFavoriteLocations().collect { favorites ->
                _state.update {
                    it.copy(favoriteLocationKeys = favorites.map { loc -> loc.evaNumber ?: loc.id }.toSet())
                }
            }
        }
        viewModelScope.launch {
            pendingSearch.pendingRoute.collect { route ->
                if (route != null) {
                    pendingSearch.consume()
                    applyFavoriteRoute(route)
                }
            }
        }
        viewModelScope.launch {
            pendingSearch.pendingAlternatives.collect { request ->
                if (request != null) {
                    pendingSearch.consumeAlternatives()
                    applyAlternativesSearch(request)
                }
            }
        }
        viewModelScope.launch {
            userPreferences.appLanguage.collect { language ->
                val apiLocale = language.apiLocale(appContext)
                _state.update {
                    it.copy(
                        locale = apiLocale,
                        options = it.options.copy(locale = apiLocale),
                    )
                }
            }
        }
        viewModelScope.launch {
            userPreferences.onTimeTolerance.collect { tolerance ->
                _state.update { it.copy(onTimeTolerance = tolerance) }
            }
        }
        viewModelScope.launch {
            userPreferences.deutschlandTicketConnectionsOnly.collect { enabled ->
                _state.update {
                    it.copy(options = it.options.copy(deutschlandTicketConnectionsOnly = enabled))
                }
            }
        }
    }

    private fun currentRatingOptions(): JourneyRatingOptions = JourneyRatingOptions(
        minTransferMinutes = _state.value.options.minTransferMinutes,
        onTimeTolerance = _state.value.onTimeTolerance,
    )

    fun completeOnboarding(deutschlandTicketOnly: Boolean) {
        viewModelScope.launch {
            userPreferences.completeOnboarding(deutschlandTicketOnly)
            _state.update {
                it.copy(
                    options = it.options.copy(deutschlandTicketConnectionsOnly = deutschlandTicketOnly),
                    showOnboarding = false,
                )
            }
        }
    }

    fun dismissOnboarding() {
        viewModelScope.launch {
            userPreferences.completeOnboarding(deutschlandTicketOnlyDefault = false)
            _state.update { it.copy(showOnboarding = false) }
        }
    }

    fun onFromFocusChanged(focused: Boolean) {
        if (focused && _state.value.fromUsesGps) return
        if (focused) {
            _state.update {
                it.copy(
                    activeLocationField = ActiveLocationField.FROM,
                    toSuggestions = emptyList(),
                )
            }
            refreshSuggestionsFor(ActiveLocationField.FROM)
        } else if (_state.value.activeLocationField == ActiveLocationField.FROM) {
            _state.update { it.copy(activeLocationField = ActiveLocationField.NONE, fromSuggestions = emptyList()) }
        }
    }

    fun onToFocusChanged(focused: Boolean) {
        if (focused && _state.value.toUsesGps) return
        if (focused) {
            _state.update {
                it.copy(
                    activeLocationField = ActiveLocationField.TO,
                    fromSuggestions = emptyList(),
                )
            }
            refreshSuggestionsFor(ActiveLocationField.TO)
        } else if (_state.value.activeLocationField == ActiveLocationField.TO) {
            _state.update { it.copy(activeLocationField = ActiveLocationField.NONE, toSuggestions = emptyList()) }
        }
    }

    fun setFromQuery(query: String) {
        dismissLocationStatus()
        _state.update { state ->
            val keepSelection = state.from?.name.equals(query, ignoreCase = true)
            state.copy(
                fromQuery = query,
                fromUsesGps = false,
                from = if (keepSelection) state.from else null,
                activeLocationField = ActiveLocationField.FROM,
                toSuggestions = emptyList(),
            )
        }
        loadSuggestions(query, isFrom = true)
    }

    fun setToQuery(query: String) {
        dismissLocationStatus()
        _state.update { state ->
            val keepSelection = state.to?.name.equals(query, ignoreCase = true)
            state.copy(
                toQuery = query,
                toUsesGps = false,
                to = if (keepSelection) state.to else null,
                activeLocationField = ActiveLocationField.TO,
                fromSuggestions = emptyList(),
            )
        }
        loadSuggestions(query, isFrom = false)
    }

    fun selectFrom(location: Location, displayLabel: String? = null) {
        dismissLocationStatus()
        _state.update {
            it.copy(
                from = location,
                fromUsesGps = false,
                fromQuery = displayLabel ?: location.name,
                fromSuggestions = emptyList(),
                activeLocationField = ActiveLocationField.NONE,
            )
        }
        viewModelScope.launch { locationHistory.recordUsed(location) }
    }

    fun selectTo(location: Location, displayLabel: String? = null) {
        dismissLocationStatus()
        _state.update {
            it.copy(
                to = location,
                toUsesGps = false,
                toQuery = displayLabel ?: location.name,
                toSuggestions = emptyList(),
                activeLocationField = ActiveLocationField.NONE,
            )
        }
        viewModelScope.launch { locationHistory.recordUsed(location) }
    }

    fun updateOptions(options: JourneySearchOptions) {
        _state.update { it.copy(options = options) }
    }

    /**
     * Same mechanism as bahn.de "Umstiegszeit verlängern": re-query `/angebote/fahrplan`
     * with this transfer station as `zwischenhalt` + `aufenthaltsdauer`, without raising
     * the global min-transfer filter for every change.
     */
    fun extendTransferTimeAt(transferStation: Location, scheduledTransferMinutes: Int?) {
        val currentStay = currentStayMinutesAt(transferStation)
        val next = nextTransferStayMinutes(
            scheduledTransferMinutes = scheduledTransferMinutes,
            currentStayMinutes = currentStay,
        ) ?: return
        val key = transferStation.stableKey()
        _state.update { state ->
            val vias = state.viaStops.toMutableList()
            val matchIdx = vias.indexOfFirst { field ->
                field.location?.stableKey() == key ||
                    field.location?.name.equals(transferStation.name, ignoreCase = true) == true
            }
            val field = ViaStopField(
                query = transferStation.name,
                location = transferStation,
                stayMinutes = next,
            )
            if (matchIdx >= 0) vias[matchIdx] = field else vias += field
            state.copy(
                viaStops = vias,
                showViaStopsEditor = true,
            )
        }
        search()
    }

    /** Current requested stay at [transferStation], if the user already extended this change. */
    fun currentStayMinutesAt(transferStation: Location): Int? {
        val key = transferStation.stableKey()
        return _state.value.viaStops.firstOrNull { field ->
            field.location?.stableKey() == key ||
                field.location?.name.equals(transferStation.name, ignoreCase = true) == true
        }?.stayMinutes
    }

    fun setDeutschlandTicketConnectionsOnly(enabled: Boolean) {
        viewModelScope.launch {
            userPreferences.setDeutschlandTicketConnectionsOnly(enabled)
        }
    }

    fun setWhen(time: LocalDateTime, arrivalSearch: Boolean) {
        _state.update { it.copy(departureTime = time, useNow = false, options = it.options.copy(arrivalSearch = arrivalSearch)) }
    }

    fun setDepartureTime(time: LocalDateTime) {
        _state.update { it.copy(departureTime = time, useNow = false) }
    }

    fun selectNow() {
        _state.update { it.copy(useNow = true) }
        refreshNowTime()
    }

    fun refreshNowTime() {
        _state.update {
            if (it.useNow) it.copy(departureTime = JourneySearchTime.nowBerlin().truncatedTo(ChronoUnit.MINUTES))
            else it
        }
    }

    fun clearRecentLocations() {
        viewModelScope.launch {
            locationHistory.clearRecent()
            refreshInstantSuggestions()
        }
    }

    fun toggleFavoriteLocation(location: Location) {
        viewModelScope.launch {
            if (locationHistory.isFavoriteLocation(location)) {
                locationHistory.removeFavoriteLocation(location)
            } else {
                locationHistory.addFavoriteLocation(location)
            }
        }
    }

    fun saveCurrentRouteAsFavorite(label: String? = null) {
        val from = _state.value.from ?: return
        val to = _state.value.to ?: return
        viewModelScope.launch {
            favoriteRoutes.save(from, to, _state.value.options, label)
        }
    }

    fun applyFavoriteRoute(route: FavoriteRoute) {
        dismissLocationStatus()
        _state.update {
            it.copy(
                from = route.from,
                to = route.to,
                fromUsesGps = false,
                toUsesGps = false,
                fromQuery = route.from.name,
                toQuery = route.to.name,
                options = route.options,
                departureTime = JourneySearchTime.nowBerlin().truncatedTo(ChronoUnit.MINUTES),
                useNow = true,
            )
        }
        search()
    }

    fun search() = startSearch()

    /** Resolve the browser handoff locally so an API denial cannot prevent it. */
    suspend fun resolveBrowserStops(request: SearchUiState): Pair<Location, Location>? = withContext(Dispatchers.Default) {
        val from = request.from ?: stationIndex.resolveExact(request.fromQuery) ?: return@withContext null
        val to = request.to ?: stationIndex.resolveExact(request.toQuery) ?: return@withContext null
        from to to
    }

    fun setAutomaticTransitousFallback(enabled: Boolean) {
        _state.update { it.copy(automaticTransitousFallback = enabled) }
        viewModelScope.launch { userPreferences.setAutomaticTransitousFallback(enabled) }
    }

    fun searchWithTransitous() {
        val current = _state.value
        if (!current.transitousAvailable || searchJob?.isActive == true || !canSearchWithTransitous(current)) return
        searchJob = viewModelScope.launch {
            refreshNowTime()
            val time = if (current.useNow) JourneySearchTime.nowBerlin() else current.departureTime
            requestTransitous(current, time, automatic = false)
        }
    }

    private suspend fun requestTransitous(
        request: SearchUiState,
        time: LocalDateTime,
        automatic: Boolean,
    ) {
        val client = checkNotNull(transitous)
        val from = checkNotNull(request.from)
        val to = checkNotNull(request.to)
        val origin = checkNotNull(fallbackCoordinates(from))
        val destination = checkNotNull(fallbackCoordinates(to))
        val options = request.options
        val started = System.nanoTime()
        OpenBahnDebugLog.d("Transitous", "Search started after DB denial (automatic=$automatic, arriveBy=${options.arrivalSearch})")
        _state.update { it.copy(isLoading = true, error = null, info = null, usingTransitous = true) }
        try {
            val journeys = client.search(
                from = origin,
                to = destination,
                fromName = from.name,
                toName = to.name,
                time = time,
                arriveBy = options.arrivalSearch,
                maxTransfers = if (options.directOnly) 0 else options.maxTransfers,
                minTransferMinutes = options.minTransferMinutes,
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            OpenBahnDebugLog.d("Transitous", "Search returned ${journeys.size} itineraries (elapsedMs=$elapsedMs)")
            _state.update {
                it.copy(
                    isLoading = false,
                    transitousAvailable = false,
                    journeys = journeys,
                    info = "info_no_connections".takeIf { journeys.isEmpty() },
                    scrollToResultsToken = it.scrollToResultsToken + 1,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is TransitousHttpException) "HTTP ${e.status}" else e.javaClass.simpleName
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            OpenBahnDebugLog.w("Transitous", "Search failed ($reason, elapsedMs=$elapsedMs)")
            _state.update { it.copy(isLoading = false, error = "error_transitous") }
        }
    }

    private fun allowsAutomaticTransitous(state: SearchUiState): Boolean =
        state.automaticTransitousFallback && !state.needsGps && isPublicStop(state.from) && isPublicStop(state.to)

    private fun isPublicStop(location: Location?): Boolean =
        location != null && locationTypeFromHaltId(location.id) != LocationType.ADDRESS &&
            (location.type == LocationType.STATION || location.type == LocationType.STOP)

    fun canSearchWithTransitous(state: SearchUiState): Boolean = transitousUnavailableReason(state) == null

    private fun transitousUnavailableReason(state: SearchUiState): String? {
        val options = state.options
        return when {
            transitous == null -> "provider_missing"
            fallbackCoordinates(state.from) == null -> "origin_coordinates_missing"
            fallbackCoordinates(state.to) == null -> "destination_coordinates_missing"
            state.viaStops.any { it.query.isNotBlank() || it.usesGps } || options.viaStops.isNotEmpty() -> "via_stops"
            options.deutschlandTicketConnectionsOnly -> "deutschlandticket_only"
            options.products != TransportProduct.ALL -> "transport_products"
            options.accessibility != AccessibilityFilter.NONE || options.routingMode != RoutingMode.STANDARD ->
                "accessibility_or_routing"
            options.bikeCarriage || options.firstClass || options.fastRoutesOnly -> "journey_filters"
            else -> null
        }
    }

    private fun fallbackCoordinates(location: Location?): Pair<Double, Double>? {
        if (location == null) return null
        val latitude = location.latitude
        val longitude = location.longitude
        return if (latitude != null && longitude != null) {
            latitude to longitude
        } else {
            coordinatesFromHaltId(location.id) ?: stationIndex.coordinatesForEva(location.evaNumber)
        }
    }

    fun searchWithLastKnownPosition() {
        val fix = _state.value.gpsFallback ?: return
        if (!deviceLocation.hasPrecisePermission()) {
            reportLocationPermissionDenied()
            return
        }
        startSearch(fix.location)
    }

    private fun startSearch(acceptedGpsFallback: Location? = null) {
        if (searchJob?.isActive == true) return
        searchJob = viewModelScope.launch {
            val gps = if (_state.value.needsGps) {
                acceptedGpsFallback ?: findGpsForSearch() ?: return@launch
            } else {
                null
            }
            _state.update {
                it.copy(locationStatus = null, gpsFallback = null, usingLastKnownPosition = acceptedGpsFallback != null)
            }
            performSearch(replaceResults = true, gps = gps)
        }
    }

    fun selectFavoriteStation(location: Location, asOrigin: Boolean) {
        if (asOrigin) selectFrom(location) else selectTo(location)
        _state.update { it.copy(returnToForm = true, scrollToResultsToken = 0L) }
    }

    fun planTripToFavorite(location: Location) {
        selectFavoriteStation(location, asOrigin = false)
        setFromGps(true)
        selectNow()
        _state.update {
            it.copy(
                viaStops = emptyList(),
                showViaStopsEditor = false,
                options = it.options.copy(arrivalSearch = false),
                searchFromFavorite = true,
            )
        }
    }

    fun consumeReturnToForm() {
        _state.update { it.copy(returnToForm = false) }
    }

    fun consumeFavoriteSearch() {
        _state.update { it.copy(searchFromFavorite = false) }
    }

    fun swapLocations() {
        dismissLocationStatus()
        _state.update {
            it.copy(
                from = it.to, fromQuery = it.toQuery, fromUsesGps = it.toUsesGps,
                to = it.from, toQuery = it.fromQuery, toUsesGps = it.fromUsesGps,
                activeLocationField = ActiveLocationField.NONE,
                fromSuggestions = emptyList(), toSuggestions = emptyList(),
            )
        }
    }

    fun loadEarlierConnections() {
        if (_state.value.options.arrivalSearch && _state.value.hiddenArrivalJourneys.isNotEmpty()) {
            viewModelScope.launch { revealHiddenArrivalJourneys() }
            return
        }
        val token = _state.value.pagingEarlier ?: return
        viewModelScope.launch { loadMore(pagingReference = token, earlier = true) }
    }

    fun loadLaterConnections() {
        val token = _state.value.pagingLater ?: return
        viewModelScope.launch { loadMore(pagingReference = token, earlier = false) }
    }

    fun trackJourney(journey: Journey) {
        val from = _state.value.from
        val to = _state.value.to
        if (from == null || to == null) {
            OpenBahnDebugLog.w("Search", "trackJourney aborted: from/to not set")
            _state.update { it.copy(error = "track_missing_stations") }
            return
        }
        viewModelScope.launch {
            if (de.openbahn.navigator.ui.util.isJourneyLongArrived(journey)) {
                OpenBahnDebugLog.w("Search", "trackJourney aborted: journey already arrived")
                _state.update { it.copy(info = "track_already_arrived") }
                return@launch
            }
            trackingRepository.track(
                journey = journey,
                fromName = from.name,
                toName = to.name,
                fromLocation = from,
                toLocation = to,
            )
            OpenBahnDebugLog.d(
                "Search",
                "trackJourney ok id=${journey.id.take(24)} refresh=${!journey.refreshToken.isNullOrBlank()}",
            )
            _state.update { it.copy(info = "track_started") }
        }
    }

    fun toggleViaStopsEditor() {
        _state.update { state ->
            val show = !state.showViaStopsEditor
            state.copy(
                showViaStopsEditor = show,
                viaStops = if (show && state.viaStops.isEmpty()) listOf(ViaStopField()) else state.viaStops,
                activeViaIndex = null,
                viaSuggestions = emptyList(),
            )
        }
    }

    fun addViaStop() {
        _state.update { it.copy(viaStops = it.viaStops + ViaStopField()) }
    }

    fun removeViaStop(index: Int) {
        dismissLocationStatus()
        _state.update { state ->
            val remaining = state.viaStops.filterIndexed { i, _ -> i != index }
            state.copy(
                viaStops = remaining,
                showViaStopsEditor = remaining.isNotEmpty() && state.showViaStopsEditor,
                activeViaIndex = when (state.activeViaIndex) {
                    null -> null
                    index -> null
                    else -> if (state.activeViaIndex > index) state.activeViaIndex - 1 else state.activeViaIndex
                },
                viaSuggestions = emptyList(),
            )
        }
    }

    fun setViaQuery(index: Int, query: String) {
        dismissLocationStatus()
        _state.update { state ->
            val stops = state.viaStops.toMutableList()
            if (index !in stops.indices) return@update state
            val current = stops[index]
            val keep = current.location?.name.equals(query, ignoreCase = true)
            stops[index] = current.copy(query = query, location = if (keep) current.location else null, usesGps = false)
            state.copy(
                viaStops = stops,
                activeViaIndex = index,
                activeLocationField = ActiveLocationField.NONE,
                fromSuggestions = emptyList(),
                toSuggestions = emptyList(),
            )
        }
        loadViaSuggestions(index, query)
    }

    fun onViaFocusChanged(index: Int, focused: Boolean) {
        if (focused && _state.value.viaStops.getOrNull(index)?.usesGps == true) return
        if (focused) {
            _state.update {
                it.copy(
                    activeViaIndex = index,
                    activeLocationField = ActiveLocationField.NONE,
                    fromSuggestions = emptyList(),
                    toSuggestions = emptyList(),
                )
            }
            val query = _state.value.viaStops.getOrNull(index)?.query.orEmpty()
            loadViaSuggestions(index, query)
        } else if (_state.value.activeViaIndex == index) {
            _state.update { it.copy(activeViaIndex = null, viaSuggestions = emptyList()) }
        }
    }

    fun selectVia(index: Int, location: Location, displayLabel: String? = null) {
        dismissLocationStatus()
        _state.update { state ->
            val stops = state.viaStops.toMutableList()
            if (index !in stops.indices) return@update state
            stops[index] = stops[index].copy(location = location, query = displayLabel ?: location.name, usesGps = false)
            state.copy(
                viaStops = stops,
                viaSuggestions = emptyList(),
                activeViaIndex = null,
            )
        }
        viewModelScope.launch { locationHistory.recordUsed(location) }
    }

    fun useCurrentLocationForFrom() = setFromGps(!_state.value.fromUsesGps)

    private fun setFromGps(enabled: Boolean) {
        dismissLocationStatus()
        suggestJob?.cancel()
        _state.update {
            it.copy(
                fromUsesGps = enabled, from = null, fromQuery = "", fromSuggestions = emptyList(),
                activeLocationField = ActiveLocationField.NONE,
            )
        }
    }

    fun useCurrentLocationForTo() {
        dismissLocationStatus()
        suggestJob?.cancel()
        _state.update {
            it.copy(
                toUsesGps = !it.toUsesGps, to = null, toQuery = "", toSuggestions = emptyList(),
                activeLocationField = ActiveLocationField.NONE,
            )
        }
    }

    fun useCurrentLocationForVia(index: Int) {
        dismissLocationStatus()
        suggestJob?.cancel()
        _state.update { state ->
            val field = state.viaStops.getOrNull(index) ?: return@update state
            val stops = state.viaStops.toMutableList()
            stops[index] = field.copy(usesGps = !field.usesGps, query = "", location = null)
            state.copy(viaStops = stops, activeViaIndex = null, viaSuggestions = emptyList())
        }
    }

    fun dismissLocationStatus() {
        if (_state.value.locationStatus == "location_waiting") searchJob?.cancel()
        _state.update { it.copy(locationStatus = null, gpsFallback = null, usingLastKnownPosition = false) }
    }

    fun reportLocationPermissionDenied() {
        _state.update { it.copy(locationStatus = "error_location_permission", gpsFallback = null) }
    }

    private suspend fun findGpsForSearch(): Location? {
        if (!deviceLocation.hasPrecisePermission()) {
            reportLocationPermissionDenied()
            return null
        }
        if (!deviceLocation.isGpsEnabled()) {
            _state.update { it.copy(locationStatus = "error_location_disabled", gpsFallback = null) }
            return null
        }
        _state.update { it.copy(locationStatus = "location_waiting", gpsFallback = null, usingLastKnownPosition = false) }
        val fix = deviceLocation.findFreshGpsFix()
        if (fix == null) {
            val enabled = deviceLocation.isGpsEnabled()
            val fallback = if (enabled) deviceLocation.lastKnownGpsPosition() else null
            _state.update {
                it.copy(
                    locationStatus = if (enabled) "error_location_unavailable" else "error_location_disabled",
                    gpsFallback = fallback,
                )
            }
        }
        return fix
    }

    private fun applyAlternativesSearch(request: AlternativesSearchRequest) {
        dismissLocationStatus()
        _state.update {
            it.copy(
                from = request.from,
                to = request.to,
                fromUsesGps = false,
                toUsesGps = false,
                fromQuery = request.from.name,
                toQuery = request.to.name,
                departureTime = request.departureTime,
                useNow = false,
                options = it.options.copy(arrivalSearch = request.arrivalSearch),
                viaStops = emptyList(),
                showViaStopsEditor = false,
            )
        }
        search()
    }

    private suspend fun resolveViaFields(
        snapshot: SearchUiState,
        gps: Location?,
    ): List<ViaStopField>? {
        val resolved = ArrayList<ViaStopField>(snapshot.viaStops.size)
        for ((index, field) in snapshot.viaStops.withIndex()) {
            val location = when {
                field.usesGps -> gps ?: return null
                field.location != null || field.query.isBlank() -> field.location
                else -> {
                    val suggestions = snapshot.viaSuggestions.takeIf { index == snapshot.activeViaIndex }.orEmpty()
                    resolveLocation("via$index", field.query, selected = null, suggestions = suggestions)
                        ?: return null
                }
            }
            resolved += field.copy(location = location)
        }
        return resolved
    }

    private fun searchOptionsWithVia(): JourneySearchOptions {
        val state = _state.value
        var options = state.options.copy(
            locale = state.locale,
            viaStops = state.viaStops.mapNotNull { field ->
                field.location?.let { loc ->
                    ViaStop(
                        locationId = loc.haltIdForJourney(),
                        stayMinutes = field.stayMinutes,
                    )
                }
            },
        )
        if (options.products.isEmpty()) {
            options = options.copy(products = TransportProduct.ALL)
        }
        return options
    }

    private fun refreshInstantSuggestions() {
        val viaIndex = _state.value.activeViaIndex
        if (viaIndex != null) {
            loadViaSuggestions(viaIndex, _state.value.viaStops.getOrNull(viaIndex)?.query.orEmpty())
            return
        }
        when (_state.value.activeLocationField) {
            ActiveLocationField.FROM -> refreshSuggestionsFor(ActiveLocationField.FROM)
            ActiveLocationField.TO -> refreshSuggestionsFor(ActiveLocationField.TO)
            ActiveLocationField.NONE -> Unit
        }
    }

    private fun loadViaSuggestions(index: Int, query: String) {
        suggestJob?.cancel()
        suggestJob = viewModelScope.launch {
            val local = localAutocomplete(query)
                .excludingStations(_state.value, excludeViaIndex = index)
                .take(8)
            applyViaSuggestions(index, local)
            if (query.trim().length < 2) return@launch
            delay(300)
            if (_state.value.activeViaIndex != index) return@launch
            val api = liveAutocomplete(query)
                .filter { it.name.matchesAutocompleteQuery(query.trim()) || it.matchesNumberedAddress(query) }
                .excludingStations(_state.value, excludeViaIndex = index)
            applyViaSuggestions(index, mergeSuggestions(local, api, query))
        }
    }

    private fun applyViaSuggestions(index: Int, suggestions: List<Location>) {
        _state.update { state ->
            if (state.activeViaIndex != index) state
            else state.copy(viaSuggestions = suggestions.take(8))
        }
    }

    private fun refreshSuggestionsFor(field: ActiveLocationField) {
        when (field) {
            ActiveLocationField.FROM -> loadSuggestions(_state.value.fromQuery, isFrom = true)
            ActiveLocationField.TO -> loadSuggestions(_state.value.toQuery, isFrom = false)
            ActiveLocationField.NONE -> Unit
        }
    }

    /** Recent/favorites first, then bundled stations (ranked by match, importance, distance). */
    private suspend fun localAutocomplete(query: String, limit: Int = 8): List<Location> {
        val history = locationHistory.rankedForAutocomplete(query, limit = limit)
        if (query.trim().length < 2) return history
        val anchor = suggestionAnchor()
        val bundled = withContext(Dispatchers.Default) {
            stationIndex.search(
                query = query,
                limit = limit,
                nearLatitude = anchor?.first,
                nearLongitude = anchor?.second,
            )
        }
        return mergeSuggestions(history, bundled, query, limit)
    }

    /** Prefer the opposite endpoint (or via/from/to) so nearby stations rank higher. */
    private fun suggestionAnchor(): Pair<Double, Double>? {
        val state = _state.value
        val candidates = when (state.activeLocationField) {
            ActiveLocationField.FROM -> listOfNotNull(state.to, state.from)
            ActiveLocationField.TO -> listOfNotNull(state.from, state.to)
            ActiveLocationField.NONE -> listOfNotNull(state.from, state.to)
        } + state.viaStops.mapNotNull { it.location }
        return candidates.firstOrNull { it.latitude != null && it.longitude != null }
            ?.let { it.latitude!! to it.longitude!! }
    }

    private suspend fun performSearch(replaceResults: Boolean, gps: Location?) {
        OpenBahnDebugLog.d(
            "Search",
            "search() fromQuery=\"${_state.value.fromQuery}\" toQuery=\"${_state.value.toQuery}\" " +
                "departureTime=${_state.value.departureTime} arrivalSearch=${_state.value.options.arrivalSearch}",
        )
        predictionsJob?.cancel()
        searchGeneration++
        // Clearing suggestions for the loading UI must not change this search's inputs.
        val snapshot = _state.value
        _state.update {
            it.copy(
                isLoading = true,
                isRefiningArrivalResults = false,
                isLoadingEarlier = false,
                isLoadingLater = false,
                predictionsLoading = false,
                error = null,
                info = null,
                hasSearched = true,
                transitousAvailable = false,
                usingTransitous = false,
                activeLocationField = ActiveLocationField.NONE,
                activeViaIndex = null,
                fromSuggestions = emptyList(),
                toSuggestions = emptyList(),
                viaSuggestions = emptyList(),
                journeys = if (replaceResults) emptyList() else it.journeys,
                ratedJourneys = if (replaceResults) emptyList() else it.ratedJourneys,
                hiddenArrivalJourneys = if (replaceResults) emptyList() else it.hiddenArrivalJourneys,
                pagingEarlier = if (replaceResults) null else it.pagingEarlier,
                pagingLater = if (replaceResults) null else it.pagingLater,
            )
        }
        val from: Location
        val to: Location
        val resolvedViaFields: List<ViaStopField>
        try {
            val resolvedFrom = if (snapshot.fromUsesGps) gps else resolveLocation(
                "from", snapshot.fromQuery, snapshot.from, snapshot.fromSuggestions,
            )
            val resolvedTo = if (snapshot.toUsesGps) gps else resolveLocation(
                "to", snapshot.toQuery, snapshot.to, snapshot.toSuggestions,
            )
            if (resolvedFrom == null || resolvedTo == null) {
                OpenBahnDebugLog.w("Search", "search() aborted: could not resolve stations")
                _state.update { it.copy(isLoading = false, error = "error_select_stations") }
                return
            }
            from = resolvedFrom
            to = resolvedTo
            val resolvedVias = resolveViaFields(snapshot, gps)
            if (resolvedVias == null) {
                _state.update { it.copy(isLoading = false, error = "error_select_via_stop", showViaStopsEditor = true) }
                return
            }
            resolvedViaFields = resolvedVias
        } catch (e: CancellationException) {
            throw e
        } catch (e: DbApiBlockedException) {
            OpenBahnDebugLog.w("Search", "search() aborted: location API blocked (${e.message})")
            _state.update { it.copy(isLoading = false, error = "error_api_blocked") }
            return
        } catch (e: DbParseException) {
            OpenBahnDebugLog.w("Search", "search() aborted: location parse failed (${e.message})")
            _state.update { it.copy(isLoading = false, error = "error_parse") }
            return
        } catch (e: DbApiException) {
            OpenBahnDebugLog.w("Search", "search() aborted: location API error (${e.message})")
            _state.update { it.copy(isLoading = false, error = "error_search_failed") }
            return
        } catch (e: IOException) {
            OpenBahnDebugLog.w("Search", "search() aborted: network error (${e.message})")
            _state.update { it.copy(isLoading = false, error = "error_network") }
            return
        } catch (e: Exception) {
            OpenBahnDebugLog.w("Search", "search() aborted: location resolve failed (${e.message})", e)
            _state.update { it.copy(isLoading = false, error = "error_search_failed") }
            return
        }
        val current = _state.value
        if (current.viaStops != snapshot.viaStops ||
            current.fromQuery != snapshot.fromQuery || current.toQuery != snapshot.toQuery ||
            current.fromUsesGps != snapshot.fromUsesGps || current.toUsesGps != snapshot.toUsesGps ||
            current.from != snapshot.from || current.to != snapshot.to
        ) {
            _state.update { it.copy(isLoading = false) }
            return
        }
        _state.update { it.copy(from = from, to = to, viaStops = resolvedViaFields) }
        viewModelScope.launch {
            if (!snapshot.fromUsesGps) locationHistory.recordUsed(from)
            if (!snapshot.toUsesGps) locationHistory.recordUsed(to)
            resolvedViaFields.filterNot { it.usesGps }.mapNotNull { it.location }.forEach {
                locationHistory.recordUsed(it)
            }
        }
        runSearch(from, to, pagingReference = null, replaceResults = replaceResults)
    }

    private suspend fun loadMore(pagingReference: String, earlier: Boolean) {
        val from = _state.value.from ?: return
        val to = _state.value.to ?: return
        _state.update {
            it.copy(
                isLoadingEarlier = earlier,
                isLoadingLater = !earlier,
                error = null,
            )
        }
        runSearch(from, to, pagingReference = pagingReference, replaceResults = false, prepend = earlier)
    }

    private suspend fun revealHiddenArrivalJourneys() {
        val hidden = _state.value.hiddenArrivalJourneys
        if (hidden.isEmpty()) return
        _state.update {
            it.copy(
                isLoadingEarlier = true,
                error = null,
            )
        }
        val generation = searchGeneration
        val merged = mergeJourneys(_state.value.journeys, hidden, prepend = true)
        _state.update {
            it.copy(
                journeys = merged,
                hiddenArrivalJourneys = emptyList(),
                isLoadingEarlier = false,
            )
        }
        if (_state.value.showPredictions) {
            startPredictionsJob(hidden, prepend = true, generation)
        }
    }

    private suspend fun runSearch(
        from: Location,
        to: Location,
        pagingReference: String?,
        replaceResults: Boolean,
        prepend: Boolean = false,
    ) {
        val options = searchOptionsWithVia()
        val whenTime = if (pagingReference != null) {
            lastSearchTime ?: _state.value.departureTime
        } else {
            refreshNowTime()
            val current = _state.value
            (if (current.useNow) JourneySearchTime.nowBerlin() else current.departureTime)
                .also { lastSearchTime = it }
        }
        val request = _state.value.copy(from = from, to = to, options = options)
        try {
            val page = searchUseCase.searchJourneys(
                from, to, options, whenTime, pagingReference,
            )
            val existing = if (replaceResults) emptyList() else _state.value.journeys
            val generation = searchGeneration
            val isInitialArrivalSearch = options.arrivalSearch && replaceResults && pagingReference == null
            val needsArrivalRefinement = isInitialArrivalSearch && page.journeys.isNotEmpty() &&
                (page.pagingEarlier != null || page.pagingLater != null)

            if (needsArrivalRefinement) {
                publishSearchResults(
                    existing = existing,
                    incoming = page.journeys,
                    hiddenArrivalJourneys = emptyList(),
                    page = page,
                    fetchedEarlierPagingEarlier = null,
                    fetchedLaterPagingLater = null,
                    replaceResults = replaceResults,
                    prepend = prepend,
                    options = options,
                    generation = generation,
                    isRefiningArrivalResults = true,
                )
                try {
                    refineInitialArrivalSearch(
                        from = from,
                        to = to,
                        options = options,
                        whenTime = whenTime,
                        initialPage = page,
                        generation = generation,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    OpenBahnDebugLog.w("Search", "arrival refinement failed: ${e.message}")
                    _state.update { it.copy(isRefiningArrivalResults = false) }
                    if (_state.value.showPredictions) {
                        startPredictionsJob(_state.value.journeys, prepend = false, generation)
                    }
                }
                return
            }

            var incoming = page.journeys
            var hiddenArrivalJourneys = if (replaceResults) emptyList() else _state.value.hiddenArrivalJourneys
            var fetchedEarlierPagingEarlier: String? = null
            var fetchedLaterPagingLater: String? = null
            if (isInitialArrivalSearch && page.journeys.isNotEmpty()) {
                val trimmed = trimArrivalResultsForDisplay(page.journeys, whenTime)
                incoming = trimmed.visible
                hiddenArrivalJourneys = trimmed.hidden
            }
            publishSearchResults(
                existing = existing,
                incoming = incoming,
                hiddenArrivalJourneys = hiddenArrivalJourneys,
                page = page,
                fetchedEarlierPagingEarlier = fetchedEarlierPagingEarlier,
                fetchedLaterPagingLater = fetchedLaterPagingLater,
                replaceResults = replaceResults,
                prepend = prepend,
                options = options,
                generation = generation,
                isRefiningArrivalResults = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DbApiBlockedException) {
            val current = _state.value
            val unavailableReason = when {
                !replaceResults || pagingReference != null -> "paging"
                current.from != from || current.to != to -> "route_changed"
                else -> transitousUnavailableReason(request) ?: transitousUnavailableReason(current)
            }
            val canOfferFallback = unavailableReason == null
            val automaticSkipped = when {
                unavailableReason != null -> unavailableReason
                !current.automaticTransitousFallback || !request.automaticTransitousFallback -> "automatic_disabled"
                !allowsAutomaticTransitous(request) -> "private_location_requires_tap"
                else -> null
            }
            val useFallback = automaticSkipped == null
            OpenBahnDebugLog.w(
                "Search",
                "DB timetable denied; Transitous available=$canOfferFallback automatic=$useFallback" +
                    (automaticSkipped?.let { " reason=$it" } ?: ""),
            )
            if (useFallback) {
                _state.update { it.copy(transitousAvailable = true) }
                requestTransitous(request, whenTime, automatic = true)
                return
            }
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefiningArrivalResults = false,
                    isLoadingEarlier = false,
                    isLoadingLater = false,
                    error = "error_api_blocked",
                    transitousAvailable = canOfferFallback,
                )
            }
        } catch (e: DbParseException) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefiningArrivalResults = false,
                    isLoadingEarlier = false,
                    isLoadingLater = false,
                    error = "error_parse",
                )
            }
        } catch (e: DbApiException) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefiningArrivalResults = false,
                    isLoadingEarlier = false,
                    isLoadingLater = false,
                    error = "error_search_failed",
                )
            }
        } catch (e: IOException) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefiningArrivalResults = false,
                    isLoadingEarlier = false,
                    isLoadingLater = false,
                    error = "error_network",
                )
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefiningArrivalResults = false,
                    isLoadingEarlier = false,
                    isLoadingLater = false,
                    error = "error_search_failed",
                )
            }
        }
    }

    private suspend fun refineInitialArrivalSearch(
        from: Location,
        to: Location,
        options: JourneySearchOptions,
        whenTime: LocalDateTime,
        initialPage: JourneySearchResult,
        generation: Long,
    ) {
        if (generation != searchGeneration) return
        val (earlierPage, laterPage) = coroutineScope {
            val earlier = async {
                initialPage.pagingEarlier?.let { token ->
                    searchUseCase.searchJourneys(from, to, options, whenTime, token)
                }
            }
            val later = async {
                initialPage.pagingLater?.let { token ->
                    searchUseCase.searchJourneys(from, to, options, whenTime, token)
                }
            }
            earlier.await() to later.await()
        }
        if (generation != searchGeneration) return
        val trimmed = trimArrivalResultsForDisplay(
            mergeArrivalSearchPages(
                initial = initialPage.journeys,
                earlier = earlierPage?.journeys.orEmpty(),
                later = laterPage?.journeys.orEmpty(),
            ),
            whenTime,
        )
        publishSearchResults(
            existing = _state.value.journeys,
            incoming = trimmed.visible,
            hiddenArrivalJourneys = trimmed.hidden,
            page = initialPage,
            fetchedEarlierPagingEarlier = earlierPage?.pagingEarlier,
            fetchedLaterPagingLater = laterPage?.pagingLater,
            replaceResults = false,
            prepend = false,
            options = options,
            generation = generation,
            isRefiningArrivalResults = false,
            replaceVisibleJourneys = true,
        )
    }

    private fun publishSearchResults(
        existing: List<Journey>,
        incoming: List<Journey>,
        hiddenArrivalJourneys: List<Journey>,
        page: JourneySearchResult,
        fetchedEarlierPagingEarlier: String?,
        fetchedLaterPagingLater: String?,
        replaceResults: Boolean,
        prepend: Boolean,
        options: JourneySearchOptions,
        generation: Long,
        isRefiningArrivalResults: Boolean,
        replaceVisibleJourneys: Boolean = false,
    ) {
        val mergedJourneys = when {
            replaceVisibleJourneys -> incoming
            else -> mergeJourneys(existing, incoming, prepend)
        }
        val visibleIds = mergedJourneys.mapTo(mutableSetOf()) { it.id }
        val keptRated = if (replaceResults) emptyList() else {
            _state.value.ratedJourneys.filter { it.journey.id in visibleIds }
        }
        val ratedIds = keptRated.mapTo(mutableSetOf()) { it.journey.id }
        val unratedJourneys = mergedJourneys.filterNot { it.id in ratedIds }
        logSearchOutcome(mergedJourneys.size, mergedJourneys.isEmpty() && replaceResults)
        val scrollToken = if (replaceResults && mergedJourneys.isNotEmpty()) {
            _state.value.scrollToResultsToken + 1
        } else {
            _state.value.scrollToResultsToken
        }
        _state.update {
            it.copy(
                journeys = mergedJourneys,
                ratedJourneys = keptRated,
                hiddenArrivalJourneys = hiddenArrivalJourneys,
                pagingEarlier = when {
                    replaceResults || replaceVisibleJourneys ->
                        fetchedEarlierPagingEarlier ?: page.pagingEarlier
                    prepend -> page.pagingEarlier
                    else -> it.pagingEarlier
                },
                pagingLater = when {
                    replaceResults || replaceVisibleJourneys ->
                        fetchedLaterPagingLater ?: page.pagingLater
                    !prepend && page.pagingLater != null -> page.pagingLater
                    else -> it.pagingLater
                },
                isLoading = false,
                isRefiningArrivalResults = isRefiningArrivalResults,
                isLoadingEarlier = false,
                isLoadingLater = false,
                predictionsLoading = _state.value.showPredictions && unratedJourneys.isNotEmpty(),
                info = if (mergedJourneys.isEmpty() && replaceResults) {
                    noConnectionsInfoKey(options)
                } else {
                    null
                },
                scrollToResultsToken = scrollToken,
            )
        }
        if (_state.value.showPredictions && !isRefiningArrivalResults && unratedJourneys.isNotEmpty()) {
            startPredictionsJob(unratedJourneys, prepend, generation)
        }
    }

    private fun mergeJourneys(
        existing: List<Journey>,
        incoming: List<Journey>,
        prepend: Boolean,
    ): List<Journey> {
        val combined = if (prepend) incoming + existing else existing + incoming
        return combined.distinctBy { it.id }
    }

    private fun mergeRated(
        existing: List<RatedJourney>,
        incoming: List<RatedJourney>,
        prepend: Boolean,
    ): List<RatedJourney> {
        val combined = if (prepend) incoming + existing else existing + incoming
        return combined.distinctBy { it.journey.id }
    }

    private fun startPredictionsJob(
        journeys: List<Journey>,
        prepend: Boolean,
        generation: Long,
    ) {
        predictionsJob?.cancel()
        predictionsJob = viewModelScope.launch {
            rateJourneysProgressively(journeys, prepend, generation)
        }
    }

    private suspend fun rateJourneysProgressively(
        journeys: List<Journey>,
        prepend: Boolean,
        generation: Long,
    ) {
        val options = currentRatingOptions()
        for (journey in journeys) {
            if (generation != searchGeneration) return
            val rated = try {
                searchUseCase.rateJourney(journey, options)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OpenBahnDebugLog.w("Search", "prediction failed for ${journey.id}: ${e.message}")
                continue
            }
            if (generation != searchGeneration) return
            _state.update { state ->
                state.copy(
                    ratedJourneys = mergeRated(state.ratedJourneys, listOf(rated), prepend),
                )
            }
        }
        if (generation == searchGeneration) {
            _state.update { it.copy(predictionsLoading = false) }
            val count = _state.value.ratedJourneys.size
            OpenBahnDebugLog.d("Search", "predictions finished: $count rated journey(s)")
        }
    }

    private fun logSearchOutcome(journeyCount: Int, showNoConnections: Boolean) {
        if (showNoConnections) {
            OpenBahnDebugLog.w("Search", "search() UI will show info_no_connections — $journeyCount journey(s)")
        } else {
            OpenBahnDebugLog.d("Search", "search() success: $journeyCount journey(s) for UI")
        }
    }

    private suspend fun resolveLocation(
        label: String,
        query: String,
        selected: Location?,
        suggestions: List<Location>,
    ): Location? {
        if (query.trim().length < 2) return null
        if (selected?.name.equals(query.trim(), ignoreCase = true)) return selected
        val recent = locationHistory.recentMatching(query)
        val localResolved = resolveLocationForSearch(
            query, selected, suggestions, recent, apiResults = emptyList(),
        ) ?: withContext(Dispatchers.Default) { stationIndex.resolveExact(query) }
        if (localResolved != null) {
            OpenBahnDebugLog.d(
                "Search",
                "resolveLocation($label) used local match \"${localResolved.name}\" " +
                    "type=${localResolved.type} (skipped /orte)",
            )
            return localResolved
        }
        val apiResults = try {
            searchUseCase.searchLocations(query, _state.value.locale)
        } catch (e: Exception) {
            OpenBahnDebugLog.w(
                "Search",
                "resolveLocation($label) /orte failed q=\"$query\": ${e.message}",
            )
            throw e
        }
        val resolved = resolveLocationForSearch(
            query,
            selected,
            suggestions,
            recent,
            apiResults = apiResults,
        )
        if (resolved == null) {
            OpenBahnDebugLog.w(
                "Search",
                "resolveLocation($label) failed q=\"$query\" apiHits=${apiResults.size} " +
                    apiResults.take(3).joinToString { "${it.name}/${it.type}" },
            )
        }
        return resolved
    }

    private fun noConnectionsInfoKey(options: JourneySearchOptions): String = when {
        options.deutschlandTicketConnectionsOnly -> "info_no_connections_dticket"
        options.directOnly ||
            options.fastRoutesOnly ||
            options.products.size < TransportProduct.ALL.size ->
            "info_no_connections_filters"
        else -> "info_no_connections"
    }

    private fun loadSuggestions(query: String, isFrom: Boolean) {
        val field = if (isFrom) ActiveLocationField.FROM else ActiveLocationField.TO
        if (_state.value.activeLocationField != field) return
        suggestJob?.cancel()
        suggestJob = viewModelScope.launch {
            val local = localAutocomplete(query)
            applySuggestions(field, local)
            if (query.trim().length < 2) return@launch
            delay(300)
            if (_state.value.activeLocationField != field) return@launch
            val api = liveAutocomplete(query).filter { it.name.matchesAutocompleteQuery(query.trim()) }
            applySuggestions(field, mergeSuggestions(local, api, query))
        }
    }

    private fun applySuggestions(field: ActiveLocationField, suggestions: List<Location>) {
        _state.update { state ->
            val filtered = suggestions.excludingOppositeStation(field, state)
            when {
                field == ActiveLocationField.FROM && state.activeLocationField == ActiveLocationField.FROM ->
                    state.copy(fromSuggestions = filtered)
                field == ActiveLocationField.TO && state.activeLocationField == ActiveLocationField.TO ->
                    state.copy(toSuggestions = filtered)
                else -> state
            }
        }
    }

    private fun List<Location>.excludingOppositeStation(
        field: ActiveLocationField,
        state: SearchUiState,
    ): List<Location> = excludingStations(state, excludeField = field)

    private fun List<Location>.excludingStations(
        state: SearchUiState,
        excludeField: ActiveLocationField? = null,
        excludeViaIndex: Int? = null,
    ): List<Location> {
        val blocked = buildSet {
            if (excludeField != ActiveLocationField.FROM) state.from?.stableKey()?.let { add(it) }
            if (excludeField != ActiveLocationField.TO) state.to?.stableKey()?.let { add(it) }
            state.viaStops.forEachIndexed { index, via ->
                if (index != excludeViaIndex) via.location?.stableKey()?.let { add(it) }
            }
        }
        if (blocked.isEmpty()) return this
        return filter { it.stableKey() !in blocked }
    }

    private suspend fun liveAutocomplete(query: String): List<Location> = try {
        searchUseCase.searchLocations(query, _state.value.locale)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        emptyList()
    } catch (_: DbApiBlockedException) {
        emptyList()
    } catch (_: DbApiException) {
        emptyList()
    } catch (_: DbParseException) {
        emptyList()
    }

    private fun mergeSuggestions(
        local: List<Location>,
        additional: List<Location>,
        query: String,
        limit: Int = 8,
    ): List<Location> {
        val q = query.trim()
        return (local + additional)
            .distinctBy { it.stableKey() }
            .sortedBy {
                if (it.name.equals(q, ignoreCase = true)) -1 else it.name.autocompleteMatchRank(q)
            }
            .take(limit)
    }
}
