package de.openbahn.navigator.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import de.openbahn.api.JourneyRatingOptions
import de.openbahn.model.OnTimeToleranceSettings
import de.openbahn.navigator.tracking.DelayNotificationPolicy
import androidx.datastore.preferences.preferencesDataStore
import de.openbahn.navigator.locale.AppLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.userPrefsDataStore: DataStore<Preferences> by preferencesDataStore("user_prefs")

enum class ExternalMapProvider(val displayName: String) {
    GOOGLE_MAPS("Google Maps"),
    OSMAND("OsmAnd"),
    ORGANIC_MAPS("Organic Maps"),
}

class UserPreferencesRepository(private val context: Context) {
    private val dataStore = context.userPrefsDataStore

    val favoritesOnStartup: Flow<Boolean> = dataStore.data.map { it[KEY_FAVORITES_ON_STARTUP] ?: false }

    val automaticTransitousFallback: Flow<Boolean> = dataStore.data.map {
        it[KEY_AUTOMATIC_TRANSITOUS_FALLBACK] ?: true
    }

    suspend fun setAutomaticTransitousFallback(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTOMATIC_TRANSITOUS_FALLBACK] = enabled }
    }

    val externalMapProvider: Flow<ExternalMapProvider> = dataStore.data.map { prefs ->
        ExternalMapProvider.entries.firstOrNull { it.name == prefs[KEY_EXTERNAL_MAP_PROVIDER] }
            ?: ExternalMapProvider.GOOGLE_MAPS
    }

    suspend fun setFavoritesOnStartup(enabled: Boolean) {
        dataStore.edit { it[KEY_FAVORITES_ON_STARTUP] = enabled }
    }

    suspend fun setExternalMapProvider(provider: ExternalMapProvider) {
        dataStore.edit { it[KEY_EXTERNAL_MAP_PROVIDER] = provider.name }
    }

    val onboardingCompleted: Flow<Boolean> = dataStore.data.map {
        it[KEY_ONBOARDING_DONE] ?: false
    }

    /** Default for “D-Ticket connections only”; updated from Settings, Options, or onboarding. */
    val deutschlandTicketConnectionsOnly: Flow<Boolean> = dataStore.data.map {
        it[KEY_DTICKET_CONNECTIONS_ONLY] ?: false
    }

    val appLanguage: Flow<AppLanguage> = dataStore.data.map { prefs ->
        AppLanguage.fromStorage(prefs[KEY_APP_LANGUAGE])
    }

    val onTimeTolerance: Flow<OnTimeToleranceSettings> = dataStore.data.map { prefs ->
        readOnTimeTolerance(prefs)
    }

    /** Final-arrival tolerance only (legacy). */
    val punctualityToleranceMinutes: Flow<Int> = onTimeTolerance.map { it.arrivalMinutes }

    /** Extra delay (minutes) on a tracked journey before sending another alert. */
    val delayNotificationIncrementMinutes: Flow<Int> = dataStore.data.map { prefs ->
        prefs[KEY_DELAY_NOTIFICATION_INCREMENT]?.coerceIn(1, 60)
            ?: DelayNotificationPolicy.DEFAULT_INCREMENT_MINUTES
    }

    /** How often to refresh tracked journeys when departure is under 20 minutes away. */
    val nearDepartureCheckIntervalSeconds: Flow<Int> = dataStore.data.map { prefs ->
        prefs[KEY_NEAR_DEPARTURE_CHECK_SECONDS]?.coerceIn(5, 120)
            ?: DEFAULT_NEAR_DEPARTURE_CHECK_SECONDS
    }

    /** Show a minutes:seconds countdown in the tracking notification title. */
    val trackingNotificationCountdownEnabled: Flow<Boolean> = dataStore.data.map {
        it[KEY_TRACKING_NOTIFICATION_COUNTDOWN] ?: false
    }

    /** Show arrival countdown at the start of the title after departure. */
    val trackingNotificationArrivalCountdownEnabled: Flow<Boolean> = dataStore.data.map {
        it[KEY_TRACKING_NOTIFICATION_ARRIVAL_COUNTDOWN] ?: false
    }

    val batteryOptimizationPromptDismissed: Flow<Boolean> = dataStore.data.map {
        it[KEY_BATTERY_OPTIMIZATION_DISMISSED] ?: false
    }

    val passengerRightsNotificationsEnabled: Flow<Boolean> = dataStore.data.map {
        it[KEY_PASSENGER_RIGHTS_NOTIFICATIONS] ?: true
    }

    val passengerRightsSimulationJson: Flow<String?> = dataStore.data.map {
        it[KEY_PASSENGER_RIGHTS_SIMULATION]
    }

    /** Development: poll GitHub releases and auto-install newer APKs. Off by default. */
    val changelogCacheJson: Flow<String?> = dataStore.data.map { it[KEY_CHANGELOG_CACHE] }

    val autoUpdateEnabled: Flow<Boolean> = dataStore.data.map {
        it[KEY_AUTO_UPDATE_ENABLED] ?: false
    }

    suspend fun currentAppLanguage(): AppLanguage = appLanguage.first()

    suspend fun setAppLanguage(language: AppLanguage) {
        dataStore.edit { it[KEY_APP_LANGUAGE] = language.storageValue }
    }

    suspend fun setOnTimeTolerance(settings: OnTimeToleranceSettings) {
        dataStore.edit { prefs ->
            prefs[KEY_ON_TIME_DEPARTURE] = settings.departureMinutes.coerceIn(0, 30)
            prefs[KEY_ON_TIME_VIA] = settings.viaStopMinutes.coerceIn(0, 30)
            prefs[KEY_ON_TIME_ARRIVAL] = settings.arrivalMinutes.coerceIn(0, 30)
            prefs.remove(KEY_PUNCTUALITY_TOLERANCE)
        }
    }

    suspend fun setPunctualityToleranceMinutes(minutes: Int) {
        setOnTimeTolerance(OnTimeToleranceSettings.uniform(minutes.coerceIn(0, 30)))
    }

    suspend fun setDelayNotificationIncrementMinutes(minutes: Int) {
        dataStore.edit {
            it[KEY_DELAY_NOTIFICATION_INCREMENT] = minutes.coerceIn(1, 60)
        }
    }

    suspend fun setNearDepartureCheckIntervalSeconds(seconds: Int) {
        dataStore.edit {
            it[KEY_NEAR_DEPARTURE_CHECK_SECONDS] = seconds.coerceIn(5, 120)
        }
    }

    suspend fun setTrackingNotificationCountdownEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_TRACKING_NOTIFICATION_COUNTDOWN] = enabled }
    }

    suspend fun setTrackingNotificationArrivalCountdownEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_TRACKING_NOTIFICATION_ARRIVAL_COUNTDOWN] = enabled }
    }

    suspend fun setBatteryOptimizationPromptDismissed(dismissed: Boolean) {
        dataStore.edit { it[KEY_BATTERY_OPTIMIZATION_DISMISSED] = dismissed }
    }

    suspend fun setPassengerRightsNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_PASSENGER_RIGHTS_NOTIFICATIONS] = enabled }
    }

    suspend fun loadDticketLedgerJson(yearMonth: String): String? =
        dataStore.data.first()[dticketLedgerKey(yearMonth)]

    suspend fun saveDticketLedgerJson(yearMonth: String, json: String) {
        dataStore.edit { it[dticketLedgerKey(yearMonth)] = json }
    }

    suspend fun savePassengerRightsSimulationJson(json: String?) {
        dataStore.edit { prefs ->
            if (json == null) {
                prefs.remove(KEY_PASSENGER_RIGHTS_SIMULATION)
            } else {
                prefs[KEY_PASSENGER_RIGHTS_SIMULATION] = json
            }
        }
    }

    suspend fun setDeutschlandTicketConnectionsOnly(enabled: Boolean) {
        dataStore.edit { it[KEY_DTICKET_CONNECTIONS_ONLY] = enabled }
    }

    suspend fun setAutoUpdateEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_UPDATE_ENABLED] = enabled }
    }

    suspend fun setChangelogCacheJson(json: String) {
        dataStore.edit { it[KEY_CHANGELOG_CACHE] = json }
    }

    suspend fun completeOnboarding(deutschlandTicketOnlyDefault: Boolean) {
        dataStore.edit {
            it[KEY_ONBOARDING_DONE] = true
            it[KEY_DTICKET_CONNECTIONS_ONLY] = deutschlandTicketOnlyDefault
        }
    }

    companion object {
        private val KEY_FAVORITES_ON_STARTUP = booleanPreferencesKey("favorites_on_startup")
        private val KEY_AUTOMATIC_TRANSITOUS_FALLBACK = booleanPreferencesKey("automatic_transitous_fallback")
        private val KEY_EXTERNAL_MAP_PROVIDER = stringPreferencesKey("external_map_provider")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        private val KEY_DTICKET_CONNECTIONS_ONLY = booleanPreferencesKey("dticket_filter_default")
        private val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")
        private val KEY_PUNCTUALITY_TOLERANCE = intPreferencesKey("punctuality_tolerance_minutes")
        private val KEY_ON_TIME_DEPARTURE = intPreferencesKey("on_time_departure_minutes")
        private val KEY_ON_TIME_VIA = intPreferencesKey("on_time_via_minutes")
        private val KEY_ON_TIME_ARRIVAL = intPreferencesKey("on_time_arrival_minutes")

        private fun readOnTimeTolerance(prefs: Preferences): OnTimeToleranceSettings {
            if (prefs[KEY_ON_TIME_DEPARTURE] != null ||
                prefs[KEY_ON_TIME_VIA] != null ||
                prefs[KEY_ON_TIME_ARRIVAL] != null
            ) {
                return OnTimeToleranceSettings(
                    departureMinutes = prefs[KEY_ON_TIME_DEPARTURE] ?: OnTimeToleranceSettings.DEFAULT_MINUTES,
                    viaStopMinutes = prefs[KEY_ON_TIME_VIA] ?: OnTimeToleranceSettings.DEFAULT_MINUTES,
                    arrivalMinutes = prefs[KEY_ON_TIME_ARRIVAL] ?: OnTimeToleranceSettings.DEFAULT_MINUTES,
                )
            }
            val legacy = prefs[KEY_PUNCTUALITY_TOLERANCE]
                ?: JourneyRatingOptions.DEFAULT_PUNCTUALITY_TOLERANCE_MINUTES
            return OnTimeToleranceSettings.uniform(legacy)
        }
        private val KEY_DELAY_NOTIFICATION_INCREMENT = intPreferencesKey("delay_notification_increment_minutes")
        private val KEY_NEAR_DEPARTURE_CHECK_SECONDS = intPreferencesKey("near_departure_check_seconds")
        private val KEY_TRACKING_NOTIFICATION_COUNTDOWN =
            booleanPreferencesKey("tracking_notification_countdown_enabled")
        private val KEY_TRACKING_NOTIFICATION_ARRIVAL_COUNTDOWN =
            booleanPreferencesKey("tracking_notification_arrival_countdown_enabled")
        private val KEY_BATTERY_OPTIMIZATION_DISMISSED =
            booleanPreferencesKey("battery_optimization_prompt_dismissed")
        private val KEY_PASSENGER_RIGHTS_NOTIFICATIONS =
            booleanPreferencesKey("passenger_rights_notifications")
        private val KEY_PASSENGER_RIGHTS_SIMULATION =
            stringPreferencesKey("passenger_rights_simulation_json")
        private val KEY_AUTO_UPDATE_ENABLED = booleanPreferencesKey("auto_update_enabled")
        private val KEY_CHANGELOG_CACHE = stringPreferencesKey("changelog_cache_json")

        const val DEFAULT_NEAR_DEPARTURE_CHECK_SECONDS = 5

        private fun dticketLedgerKey(yearMonth: String) =
            stringPreferencesKey("dticket_ledger_$yearMonth")
    }
}
