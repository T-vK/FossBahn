package de.openbahn.navigator.ui.settings

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import de.openbahn.navigator.R
import de.openbahn.navigator.data.ExternalMapProvider
import de.openbahn.navigator.locale.AppLanguage

internal data class SettingsCategory(
    val titleRes: Int,
    val keywordsRes: List<Int> = emptyList(),
    val items: List<SettingsItem>,
)

internal data class SettingsItem(
    val titleRes: Int,
    val descriptionRes: Int? = null,
    val keywordsRes: List<Int> = emptyList(),
    val content: @Composable () -> Unit,
)

@Composable
internal fun buildSettingsCategories(
    favoritesOnStartup: Boolean,
    onFavoritesOnStartupChange: (Boolean) -> Unit,
    externalMapProvider: ExternalMapProvider,
    onExternalMapProviderChange: (ExternalMapProvider) -> Unit,
    appLanguage: AppLanguage,
    onAppLanguageSelect: (AppLanguage) -> Unit,
    onTimeTolerance: de.openbahn.model.OnTimeToleranceSettings,
    onOnTimeToleranceChange: (de.openbahn.model.OnTimeToleranceSettings) -> Unit,
    deutschlandTicketOnly: Boolean,
    onDeutschlandTicketOnlyChange: (Boolean) -> Unit,
    delayNotificationIncrement: Int,
    onDelayNotificationIncrementSelect: (Int) -> Unit,
    nearDepartureCheckSeconds: Int,
    onNearDepartureCheckIntervalSelect: (Int) -> Unit,
    trackingNotificationCountdownEnabled: Boolean,
    onTrackingNotificationCountdownChange: (Boolean) -> Unit,
    trackingNotificationArrivalCountdownEnabled: Boolean,
    onTrackingNotificationArrivalCountdownChange: (Boolean) -> Unit,
    autoUpdateEnabled: Boolean,
    onAutoUpdateEnabledChange: (Boolean) -> Unit,
    onOpenClaims: () -> Unit,
    showDebugSimulation: Boolean,
): List<SettingsCategory> = buildList {
    add(
        SettingsCategory(
            titleRes = de.openbahn.navigator.R.string.settings_category_general,
            items = listOf(
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_language,
                    descriptionRes = de.openbahn.navigator.R.string.settings_language_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.settings_language_system,
                        de.openbahn.navigator.R.string.settings_language_german,
                        de.openbahn.navigator.R.string.settings_language_english,
                    ),
                ) {
                    LanguagePreferenceSection(
                        selected = appLanguage,
                        onSelect = onAppLanguageSelect,
                    )
                },
                SettingsItem(titleRes = R.string.settings_favorites_on_startup) {
                    val label = stringResource(R.string.settings_favorites_on_startup)
                    Switch(
                        checked = favoritesOnStartup,
                        onCheckedChange = onFavoritesOnStartupChange,
                        modifier = Modifier.semantics {
                            contentDescription = label
                        },
                    )
                },
                SettingsItem(titleRes = R.string.settings_map_provider) {
                    SettingsFilterChipFlow {
                        ExternalMapProvider.entries.forEach { provider ->
                            FilterChip(
                                selected = provider == externalMapProvider,
                                onClick = { onExternalMapProviderChange(provider) },
                                label = { Text(provider.displayName) },
                            )
                        }
                    }
                },
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_dticket_only,
                    descriptionRes = de.openbahn.navigator.R.string.settings_dticket_only_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.settings_dticket_only,
                        de.openbahn.navigator.R.string.dticket_valid,
                    ),
                ) {
                    DeutschlandTicketDefaultSection(
                        enabled = deutschlandTicketOnly,
                        onEnabledChange = onDeutschlandTicketOnlyChange,
                    )
                },
            ),
        ),
    )
    add(
        SettingsCategory(
            titleRes = de.openbahn.navigator.R.string.settings_category_predictions,
            keywordsRes = listOf(de.openbahn.navigator.R.string.settings_punctuality),
            items = listOf(
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_punctuality,
                    descriptionRes = de.openbahn.navigator.R.string.settings_punctuality_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.settings_on_time_departure,
                        de.openbahn.navigator.R.string.settings_on_time_arrival,
                        de.openbahn.navigator.R.string.settings_on_time_via,
                    ),
                ) {
                    OnTimeDefinitionsSection(
                        settings = onTimeTolerance,
                        onChange = onOnTimeToleranceChange,
                    )
                },
            ),
        ),
    )
    add(
        SettingsCategory(
            titleRes = de.openbahn.navigator.R.string.settings_category_live_updates,
            keywordsRes = listOf(
                de.openbahn.navigator.R.string.settings_delay_notification_increment,
                de.openbahn.navigator.R.string.settings_near_departure_check,
                de.openbahn.navigator.R.string.tracking_title,
            ),
            items = listOf(
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_delay_notification_increment,
                    descriptionRes = de.openbahn.navigator.R.string.settings_delay_notification_increment_hint,
                ) {
                    DelayNotificationIncrementSection(
                        selectedMinutes = delayNotificationIncrement,
                        onSelect = onDelayNotificationIncrementSelect,
                    )
                },
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_near_departure_check,
                    descriptionRes = de.openbahn.navigator.R.string.settings_near_departure_check_hint,
                ) {
                    NearDepartureCheckIntervalSection(
                        selectedSeconds = nearDepartureCheckSeconds,
                        onSelect = onNearDepartureCheckIntervalSelect,
                    )
                },
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_tracking_notification_countdown,
                    descriptionRes = de.openbahn.navigator.R.string.settings_tracking_notification_countdown_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.tracking_title,
                        de.openbahn.navigator.R.string.tracking_foreground_title,
                    ),
                ) {
                    TrackingNotificationCountdownSection(
                        enabled = trackingNotificationCountdownEnabled,
                        onEnabledChange = onTrackingNotificationCountdownChange,
                    )
                },
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_tracking_notification_arrival_countdown,
                    descriptionRes = de.openbahn.navigator.R.string.settings_tracking_notification_arrival_countdown_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.tracking_title,
                        de.openbahn.navigator.R.string.tracking_foreground_title,
                    ),
                ) {
                    TrackingNotificationCountdownSection(
                        enabled = trackingNotificationArrivalCountdownEnabled,
                        onEnabledChange = onTrackingNotificationArrivalCountdownChange,
                    )
                },
            ),
        ),
    )
    add(
        SettingsCategory(
            titleRes = de.openbahn.navigator.R.string.settings_category_development,
            items = listOf(
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.settings_auto_update_title,
                    descriptionRes = de.openbahn.navigator.R.string.settings_auto_update_hint,
                    keywordsRes = listOf(
                        de.openbahn.navigator.R.string.settings_auto_update_switch,
                    ),
                ) {
                    AutoUpdateSection(
                        enabled = autoUpdateEnabled,
                        onEnabledChange = onAutoUpdateEnabledChange,
                    )
                },
            ),
        ),
    )
    add(
        SettingsCategory(
            titleRes = de.openbahn.navigator.R.string.passenger_rights_settings_heading,
            keywordsRes = listOf(
                de.openbahn.navigator.R.string.passenger_rights_claims_title,
                de.openbahn.navigator.R.string.passenger_rights_notifications,
            ),
            items = listOf(
                SettingsItem(
                    titleRes = de.openbahn.navigator.R.string.passenger_rights_settings_heading,
                    descriptionRes = de.openbahn.navigator.R.string.passenger_rights_notifications_desc,
                ) {
                    PassengerRightsSettingsSection(onOpenClaims = onOpenClaims)
                },
            ),
        ),
    )
    if (showDebugSimulation) {
        add(
            SettingsCategory(
                titleRes = de.openbahn.navigator.R.string.settings_category_debug,
                items = listOf(
                    SettingsItem(
                        titleRes = de.openbahn.navigator.R.string.passenger_rights_simulation_heading,
                        descriptionRes = de.openbahn.navigator.R.string.passenger_rights_simulation_hint,
                    ) {
                        PassengerRightsSimulationSection()
                    },
                ),
            ),
        )
    }
}

internal fun AppCompatActivity?.recreateForLanguageChange(onApplied: () -> Unit) {
    this?.recreate()
    onApplied()
}
