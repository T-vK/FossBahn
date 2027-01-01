package de.openbahn.navigator.tracking

import de.openbahn.api.DbVendoClient
import de.openbahn.api.debug.OpenBahnDebugLog
import de.openbahn.model.Journey
import de.openbahn.model.Location
import de.openbahn.model.maxDelayMinutes
import de.openbahn.model.withRealtimeFrom
import de.openbahn.navigator.data.TrackedJourneyEntity
import de.openbahn.navigator.data.TrackedJourneyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json

data class RefreshNotificationResult(
    val delayMinutes: Int?,
    val platformChanges: List<PlatformChange>,
)

class TrackedJourneyRefreshUseCase(
    private val client: DbVendoClient,
    private val repository: TrackedJourneyRepository,
    private val rightsCheck: TrackedJourneyRightsCheckUseCase,
    private val platformNotifier: PlatformChangeNotifier,
) {
    val liveDataPaused = client.liveDataPaused
    private val refreshLock = Mutex()
    private val lastRefresh = mutableMapOf<String, Long>()

    suspend fun refreshJourney(journey: Journey): Journey = refreshWithLiveData(journey)

    suspend fun refreshAllActive(): Int = refreshLock.withLock {
        val active = repository.getActiveForWorker()
        lastRefresh.keys.retainAll(active.mapTo(mutableSetOf()) { it.id })
        active.count { entity ->
            val result = refreshTrackedEntity(entity) ?: return@count false
            persistRefresh(entity, result)
            notifyPlatformChanges(entity, result.platformChanges)
            true
        }
    }

    suspend fun refreshAndCheckNotifications(
        entityId: String,
        refreshToken: String,
        notificationIncrementMinutes: Int,
    ): RefreshNotificationResult? = refreshLock.withLock {
        val entities = repository.getActiveForWorker()
        lastRefresh.keys.retainAll(entities.mapTo(mutableSetOf()) { it.id })
        val active = entities.firstOrNull { it.id == entityId } ?: return@withLock null
        val result = refreshTrackedEntity(active.copy(refreshToken = refreshToken)) ?: return@withLock null
        persistRefresh(active, result)
        val maxDelay = result.merged.maxDelayMinutes()
        val decision = DelayNotificationPolicy.evaluate(
            currentDelayMinutes = maxDelay,
            lastNotifiedDelayMinutes = active.lastNotifiedDelayMinutes,
            incrementMinutes = notificationIncrementMinutes,
        )
        rightsCheck.evaluateAndNotify(
            trackedId = entityId,
            journey = result.merged,
            minTransferMinutes = 0,
        )
        val delayMinutes = if (decision.shouldNotify) {
            repository.updateLastNotifiedDelay(entityId, decision.delayMinutes)
            decision.delayMinutes
        } else {
            null
        }
        RefreshNotificationResult(delayMinutes, result.platformChanges)
    }

    private suspend fun persistRefresh(entity: TrackedJourneyEntity, result: RefreshEntityResult) {
        if (result.changed) repository.updateJourney(entity.id, result.merged)
    }

    /** @deprecated Use [refreshAndCheckNotifications]. */
    suspend fun refreshAndCheckDelayNotification(
        entityId: String,
        refreshToken: String,
        notificationIncrementMinutes: Int,
    ): Int? = refreshAndCheckNotifications(
        entityId = entityId,
        refreshToken = refreshToken,
        notificationIncrementMinutes = notificationIncrementMinutes,
    )?.delayMinutes

    private suspend fun refreshTrackedEntity(entity: TrackedJourneyEntity): RefreshEntityResult? {
        val lastAttempt = lastRefresh[entity.id]
        if (lastAttempt != null && System.nanoTime() - lastAttempt < TimeUnit.SECONDS.toNanos(5)) return null
        val existing = Json.decodeFromString<Journey>(entity.journeyJson)
        val token = entity.refreshToken?.takeIf { it.isNotBlank() }
        val toRefresh = if (token != null) existing.copy(refreshToken = token) else existing
        val storedFrom = entity.fromLocationJson?.let {
            runCatching { Json.decodeFromString<Location>(it) }.getOrNull()
        }
        val storedTo = entity.toLocationJson?.let {
            runCatching { Json.decodeFromString<Location>(it) }.getOrNull()
        }
        val merged = refreshWithLiveData(toRefresh, storedFrom, storedTo)
        lastRefresh[entity.id] = System.nanoTime()
        if (liveDataPaused.value && merged == existing) return null
        return RefreshEntityResult(
            merged = merged,
            changed = merged != existing,
            platformChanges = PlatformChangeDetector.detect(existing, merged),
        )
    }

    private fun notifyPlatformChanges(entity: TrackedJourneyEntity, changes: List<PlatformChange>) {
        changes.forEach { change ->
            platformNotifier.showChange(entity.id, entity.fromName, entity.toName, change)
        }
    }

    /**
     * DB journey refresh plus station-board enrichment (same pipeline as connection search).
     * Prefers stop IDs on legs; falls back to locations stored when the user tapped Track
     * (needed for mobile-dbnav journeys whose legs historically lacked EVA ids).
     */
    private suspend fun refreshWithLiveData(
        journey: Journey,
        storedFrom: Location? = null,
        storedTo: Location? = null,
    ): Journey {
        val (legFrom, legTo) = journey.trackingEndpoints()
        val from = legFrom ?: storedFrom
        val to = legTo ?: storedTo
        val token = journey.refreshToken?.takeIf { it.isNotBlank() }
        val afterRefresh = if (token != null) {
            try {
                client.refreshJourney(token)?.let { journey.withRealtimeFrom(it) } ?: journey
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!liveDataPaused.value) OpenBahnDebugLog.w("Tracking", "refreshJourney failed: ${e.message}")
                journey
            }
        } else {
            journey
        }
        if (from == null && to == null) {
            OpenBahnDebugLog.w(
                "Tracking",
                "no board endpoints for journey ${journey.id.take(24)} (legs lack stop ids)",
            )
            return afterRefresh
        }
        return client.enrichJourneysWithRealtime(
            listOf(afterRefresh), from, to, refreshJourneyDetails = false,
        ).firstOrNull() ?: afterRefresh
    }

    private data class RefreshEntityResult(
        val merged: Journey,
        val changed: Boolean,
        val platformChanges: List<PlatformChange>,
    )
}
