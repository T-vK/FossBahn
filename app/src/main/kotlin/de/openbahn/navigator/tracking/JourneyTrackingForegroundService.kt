package de.openbahn.navigator.tracking

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.IBinder
import android.text.Spannable
import android.text.SpannableString
import android.text.style.StyleSpan
import androidx.core.app.NotificationCompat
import de.openbahn.api.debug.OpenBahnDebugLog
import de.openbahn.navigator.MainActivity
import de.openbahn.navigator.OpenBahnApplication
import de.openbahn.navigator.R
import de.openbahn.navigator.data.TrackedJourneyRepository
import de.openbahn.navigator.data.TrackedJourneyWithJourney
import de.openbahn.navigator.data.UserPreferencesRepository
import de.openbahn.navigator.ui.util.parseJourneyDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.getKoin

class JourneyTrackingForegroundService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private var trackingLoopJob: Job? = null
    private var countdownTickerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private val notificationStrings by lazy { AndroidTrackingNotificationStrings(this) }
    private val notificationFormatter by lazy { TrackingNotificationFormatter(notificationStrings) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (trackingLoopJob?.isActive == true) return START_STICKY
        startForeground(NOTIFICATION_ID, buildForegroundNotification(content = null))
        countdownTickerJob?.cancel()
        trackingLoopJob = serviceScope.launch {
            runTrackingLoop()
            stopSelf()
        }
        countdownTickerJob = serviceScope.launch {
            runCountdownTicker()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        trackingLoopJob?.cancel()
        countdownTickerJob?.cancel()
        serviceJob.cancel()
        super.onDestroy()
    }

    private suspend fun runTrackingLoop() {
        val repository = getKoin().get<TrackedJourneyRepository>()
        val delayCheck = getKoin().get<TrackedJourneyDelayCheckUseCase>()
        val userPreferences = getKoin().get<UserPreferencesRepository>()
        while (serviceScope.isActive) {
            val active = repository.getActiveWithJourneyForWorker()
            if (active.isEmpty()) break
            val (departureCountdown, arrivalCountdown) = countdownPreferences(userPreferences)
            updateForegroundNotification(active, departureCountdown, arrivalCountdown)
            try {
                delayCheck.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OpenBahnDebugLog.w(TAG, "tracking cycle failed: ${e.message}")
            }
            // Reload after the delay check so the notification reflects freshly refreshed times.
            val refreshed = repository.getActiveWithJourneyForWorker()
            if (refreshed.isEmpty()) break
            val (departureAfter, arrivalAfter) = countdownPreferences(userPreferences)
            updateForegroundNotification(refreshed, departureAfter, arrivalAfter)
            val departures = refreshed.mapNotNull { parseJourneyDateTime(it.entity.departureIso) }
            val nearInterval = userPreferences.nearDepartureCheckIntervalSeconds.first()
            val waitMs = TrackingRefreshPolicy.delayUntilNextCheckMillis(
                departureTimes = departures,
                nearDepartureIntervalSeconds = nearInterval,
            )
            delay(waitMs)
        }
    }

    /** Updates the notification every second while a countdown preference is enabled. */
    private suspend fun runCountdownTicker() {
        val repository = getKoin().get<TrackedJourneyRepository>()
        val userPreferences = getKoin().get<UserPreferencesRepository>()
        while (serviceScope.isActive) {
            val (departureCountdown, arrivalCountdown) = countdownPreferences(userPreferences)
            if (!departureCountdown && !arrivalCountdown) {
                delay(1_000)
                continue
            }
            val active = repository.getActiveWithJourneyForWorker()
            if (active.isEmpty()) break
            updateForegroundNotification(active, departureCountdown, arrivalCountdown)
            delay(1_000)
        }
    }

    private suspend fun countdownPreferences(
        userPreferences: UserPreferencesRepository,
    ): Pair<Boolean, Boolean> {
        val departure = userPreferences.trackingNotificationCountdownEnabled.first()
        val arrival = userPreferences.trackingNotificationArrivalCountdownEnabled.first()
        return departure to arrival
    }

    private fun updateForegroundNotification(
        tracked: List<TrackedJourneyWithJourney>,
        showDepartureCountdown: Boolean,
        showArrivalCountdown: Boolean,
    ) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        val content = notificationFormatter.format(
            tracked,
            showDepartureCountdown = showDepartureCountdown,
            showArrivalCountdown = showArrivalCountdown,
        )
        val paused = getKoin().get<TrackedJourneyRefreshUseCase>().liveDataPaused.value
        val notificationContent = if (paused && content != null) {
            val warning = StyledNotificationText(getString(R.string.tracking_live_data_paused))
            content.copy(text = warning, lines = listOf(warning) + content.lines)
        } else {
            content
        }
        manager.notify(NOTIFICATION_ID, buildForegroundNotification(notificationContent))
    }

    private fun buildForegroundNotification(content: TrackingNotificationContent?): Notification {
        val title = content?.title ?: getString(R.string.tracking_foreground_title)
        val collapsedText: CharSequence = content?.text?.toSpannable()
            ?: getString(R.string.tracking_foreground_starting)
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, OpenBahnApplication.CHANNEL_JOURNEY_TRACKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(collapsedText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .addAction(
                0,
                getString(R.string.tracking_notification_action_share),
                trackingActionPendingIntent(TrackingNotificationIntent.ACTION_SHARE_TRACKING, 1),
            )
            .addAction(
                0,
                getString(R.string.tracking_notification_action_stop),
                trackingActionPendingIntent(TrackingNotificationIntent.ACTION_STOP_TRACKING, 2),
            )
        if (content != null) {
            // Join every line into one BigTextStyle block so long routes/timelines wrap onto
            // multiple lines instead of being truncated with an ellipsis (as InboxStyle does).
            builder.setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(combineStyledLines(content.lines).toSpannable())
                    .setBigContentTitle(title),
            )
        }
        return builder.build()
    }

    private fun trackingActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, TrackingNotificationActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private class AndroidTrackingNotificationStrings(
        private val context: Context,
    ) : TrackingNotificationStrings {
        override fun platformSegment(platform: String): String =
            context.getString(R.string.tracking_foreground_platform, platform)

        override fun multiTitle(count: Int): String =
            context.getString(R.string.tracking_foreground_count_title, count)
    }

    private fun StyledNotificationText.toSpannable(): CharSequence {
        if (boldRanges.isEmpty()) return text
        val spannable = SpannableString(text)
        boldRanges.forEach { range ->
            spannable.setSpan(
                StyleSpan(Typeface.BOLD),
                range.start,
                range.end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return spannable
    }

    companion object {
        private const val TAG = "JourneyTrackingFgService"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            context.applicationContext.startForegroundService(
                Intent(context.applicationContext, JourneyTrackingForegroundService::class.java),
            )
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, JourneyTrackingForegroundService::class.java),
            )
        }
    }
}
