package de.openbahn.navigator

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * UI e2e with a **fake** [de.openbahn.navigator.ui.search.FakeJourneySearchRepository]
 * (see [OpenBahnTestApplication]). Does not call bahn.de — see [SearchLiveE2ETest] for live API.
 */
@RunWith(AndroidJUnit4::class)
class SearchE2ETest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun searchScreen_displaysFromAndToFields() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_from").assertIsDisplayed()
        composeRule.onNodeWithTag("search_to").assertIsDisplayed()
        composeRule.onNodeWithTag("search_button").assertIsDisplayed()
    }

    @Test
    fun searchScreen_displaysTitle() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_screen_title").assertIsDisplayed()
    }

    @Test
    fun searchConnections_showsJourneyResult() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_from").performTextInput("Hamburg Hbf")
        waitForTag("location_suggestion_8002549")
        composeRule.onNodeWithTag("location_suggestion_8002549").performClick()
        composeRule.onNodeWithTag("search_to").performTextInput("Berlin Hbf")
        waitForTag("location_suggestion_8011160")
        composeRule.onNodeWithTag("location_suggestion_8011160").performClick()
        composeRule.onNodeWithTag("search_button").performClick()
        composeRule.waitUntil(15_000) {
            scrollToJourneyCardIfNeeded()
            composeRule.onAllNodesWithTag("journey_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("journey_card").assertIsDisplayed()
        composeRule.onNodeWithTag("search_results").assertIsDisplayed()
    }

    @Test
    fun busStopOutsideRailDirectory_canBeSelected() {
        composeRule.onNodeWithTag("search_from").performTextInput("Spielplatz Am Graben")
        waitForTag("location_suggestion_100005")
        composeRule.onNodeWithTag("location_suggestion_100005").performClick()
        composeRule.onNodeWithTag("search_from").assertTextContains("Spielplatz Am Graben, Kolbermoor")
    }

    @Test
    fun searchOnBahnDeOpensBrowserWithoutSubmittingNativeSearch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val captured = AtomicReference<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.data?.host != "www.bahn.de") return null
                captured.set(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            selectKielToHamburg()
            composeRule.onNodeWithTag("search_results").performScrollToKey("search_button")
            composeRule.onNodeWithTag("search_bahn_direct").performClick()
            composeRule.waitUntil(10_000) { captured.get() != null }
            assertEquals("/buchung/fahrplan/suche", captured.get().data?.path)
            assertEquals("https:", captured.get().selector?.dataString)
            composeRule.onNodeWithTag("search_transitous").assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun blockedTimetableSearchOffersRecoveryActions() {
        setAutomaticFallback(enabled = false)
        submitBlockedSearch()
        val results = composeRule.onNodeWithTag("search_results")
        results.performScrollToKey("error")
        // Location resolution + denied search can take longer than the default on a busy emulator.
        waitForTag("search_open_bahn", timeoutMillis = 30_000)
        composeRule.onNodeWithTag("search_open_bahn").assertIsDisplayed()
        composeRule.onNodeWithTag("search_transitous").assertIsDisplayed()
    }

    /** Exercise the real fallback service on demand, while simulating DB denial. */
    @Test
    fun blockedTimetableSearchReturnsLiveTransitousJourneys() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("runLiveTransitousE2e") == "true")
        setAutomaticFallback(enabled = true)
        submitBlockedSearch()
        waitForTag("transitous_source", timeoutMillis = 25_000)
        composeRule.waitUntil(25_000) {
            scrollToJourneyCardIfNeeded()
            composeRule.onAllNodesWithTag("journey_card").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun submitBlockedSearch() {
        selectKielToHamburg()
        composeRule.onNodeWithTag("search_button").performClick()
    }

    private fun selectKielToHamburg() {
        composeRule.onNodeWithTag("search_from").performTextInput("Kiel Hbf")
        waitForTag("location_suggestion_8000199")
        composeRule.onNodeWithTag("location_suggestion_8000199").performClick()
        composeRule.onNodeWithTag("search_to").performTextInput("Hamburg Hbf")
        waitForTag("location_suggestion_8002549")
        composeRule.onNodeWithTag("location_suggestion_8002549").performClick()
    }

    private fun setAutomaticFallback(enabled: Boolean) {
        val toggle = composeRule.onNodeWithTag("search_automatic_transitous")
        composeRule.onNodeWithTag("search_results").performScrollToKey("search_button")
        val enabledBefore = runCatching { toggle.assertIsOn() }.isSuccess
        if (enabledBefore != enabled) toggle.performClick()
        if (enabled) toggle.assertIsOn() else toggle.assertIsOff()
        composeRule.onNodeWithTag("search_results").performScrollToKey("from_field")
    }

    @Test
    fun app_launchesWithCorrectPackage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assert(context.packageName.startsWith("de.openbahn.navigator"))
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun scrollToJourneyCardIfNeeded() {
        if (composeRule.onAllNodesWithTag("journey_card").fetchSemanticsNodes().isNotEmpty()) return
        repeat(6) {
            composeRule.onNodeWithTag("search_results").performTouchInput { swipeUp() }
            if (composeRule.onAllNodesWithTag("journey_card").fetchSemanticsNodes().isNotEmpty()) return
        }
    }
}
