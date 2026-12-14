package net.sigmabeta.chipbox.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.SEARCH_SECTION_HEADERS
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.awaitSearchField
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.enterSearchQuery
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.tapArtistTile
import net.sigmabeta.sage.perfbench.device.keepFailureArtifacts
import net.sigmabeta.sage.perfbench.device.lockPortrait
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks that the Home tab shows its top bar (with the Menu button) after a tab switch away from a
 * deep Search screen. The Search root hides the top bar; with an artist's detail pushed on the
 * Search tab, tapping Home has been seen to leave Home without one.
 *
 * One control iteration (Search root, then Home) and [ARTIST_ITERATIONS] iterations of Search →
 * the snapshot's richest artist → Home, each from a fresh launch. Every iteration keeps a window
 * dump and screenshot at about 1 s and 5 s after the Home tap
 * (`failure-topbar-after-tab-switch-<n>-<1s|5s>.{xml,png}` in the additional test output), then
 * waits up to [MENU_TIMEOUT_MS] for Menu. All iterations run before the assertion, so one run
 * gives every sample. Not a perfbench axis; run it alone by class filter, with the corpus and
 * snapshot pushed as for `TelemetrySmokeTest`.
 */
@RunWith(AndroidJUnit4::class)
class TopBarAfterTabSwitchTest {

    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun homeShowsMenuAfterLeavingSearch() {
        DeviceBenchmark.beginTest(TEST_NAME)
        try {
            DeviceBenchmark.grantStorageAccess(device)
            val artist = checkNotNull(BenchmarkArtists.richestArtistName(DeviceBenchmark.snapshotFile())) {
                "no artist in the pushed library snapshot"
            }
            device.executeShellCommand("pm clear ${DeviceBenchmark.TARGET_PACKAGE}")
            DeviceBenchmark.grantStorageAccess(device)
            lockPortrait(device)

            val results = linkedMapOf<String, Boolean>()
            results[CONTROL] = iteration(CONTROL) { /* stay on the Search root */ }
            for (n in 1..ARTIST_ITERATIONS) {
                results["$n"] = iteration("$n") { openArtist(artist) }
            }
            Log.i(LOG_TAG, "$DIAG_PREFIX results=$results")
            assertTrue("Home showed no '$MENU' after leaving Search: $results", results.values.all { it })
        } finally {
            DeviceBenchmark.endTest(TEST_NAME)
        }
    }

    /**
     * Fresh launch on Home (Menu checked), Search tab, [onSearch], then a Home tab tap. Keeps the
     * screen at ~1 s and ~5 s after the tap, then waits for Menu; returns whether it showed.
     */
    private fun iteration(name: String, onSearch: () -> Unit): Boolean {
        relaunch()
        check(device.wait(Until.hasObject(By.desc(MENU)), NAV_TIMEOUT_MS)) { "fresh Home showed no '$MENU'" }
        tab(SEARCH)
        checkNotNull(awaitSearchField(device)) { "the Search screen showed no search field" }
        onSearch()

        tab(HOME)
        val tapped = SystemClock.uptimeMillis()
        // Observation points the brief asks for, not waits for a condition: the screen is kept as
        // it is at each moment, whether or not Menu is already there.
        sleepUntil(tapped + FIRST_CAPTURE_MS)
        keepFailureArtifacts(device, "$ARTIFACT_PREFIX-$name-1s")
        sleepUntil(tapped + SECOND_CAPTURE_MS)
        keepFailureArtifacts(device, "$ARTIFACT_PREFIX-$name-5s")
        val remaining = (tapped + MENU_TIMEOUT_MS - SystemClock.uptimeMillis()).coerceAtLeast(0)
        val menu = device.wait(Until.findObject(By.desc(MENU)), remaining)
        val bounds = menu?.let { runCatching { it.visibleBounds }.getOrNull() }
        Log.i(LOG_TAG, "$DIAG_PREFIX iteration=$name menuFound=${menu != null} bounds=$bounds")
        return menu != null
    }

    /** Search → [artist] → its detail, as `TelemetrySmokeTest`'s search and favorite phases reach it. */
    private fun openArtist(artist: String) {
        val field = awaitSearchField(device) ?: error("the Search screen showed no search field")
        check(enterSearchQuery(device, field, artist)) { "the search field did not take the query" }
        val deadline = SystemClock.uptimeMillis() + SEARCH_TIMEOUT_MS
        while (SEARCH_SECTION_HEADERS.none { device.hasObject(By.text(it)) }) {
            check(SystemClock.uptimeMillis() < deadline) { "the query never showed results" }
            SystemClock.sleep(POLL_MS)
        }
        val searchBarBottom = awaitSearchField(device)?.visibleBounds?.bottom ?: 0
        check(tapArtistTile(device, artist, searchBarBottom)) { "could not open the artist from the results" }
    }

    private fun relaunch() {
        device.executeShellCommand("am force-stop ${DeviceBenchmark.TARGET_PACKAGE}")
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("am start -W -n ${DeviceBenchmark.TARGET_PACKAGE}/$MAIN_ACTIVITY")
        check(device.wait(Until.hasObject(By.text(GAME_OF_THE_DAY)), LAUNCH_TIMEOUT_MS)) {
            "no '$GAME_OF_THE_DAY' on Home after launch (is the snapshot pushed?)"
        }
    }

    /** Taps the bottom-bar tab labelled [name] (the lowest node with that text, in the bar's band). */
    private fun tab(name: String) {
        val tab = device.findObjects(By.text(name))
            .mapNotNull { node -> runCatching { node to node.visibleBounds }.getOrNull() }
            .filter { (_, bounds) -> bounds.top > device.displayHeight * BOTTOM_BAR_FRACTION }
            .maxByOrNull { (_, bounds) -> bounds.bottom }
            ?.first
            ?: error("no '$name' tab in the bottom bar")
        tab.click()
    }

    private fun sleepUntil(uptimeMs: Long) {
        val wait = uptimeMs - SystemClock.uptimeMillis()
        if (wait > 0) SystemClock.sleep(wait)
    }

    private companion object {
        const val TEST_NAME = "topBarAfterTabSwitch"
        const val LOG_TAG = "TopBarAfterTabSwitch"
        const val DIAG_PREFIX = "TOPBAR_TAB_SWITCH"
        const val ARTIFACT_PREFIX = "topbar-after-tab-switch"
        const val CONTROL = "control"
        const val ARTIST_ITERATIONS = 3

        const val MAIN_ACTIVITY = ".MainActivity"
        const val LAUNCH_TIMEOUT_MS = 90_000L
        const val NAV_TIMEOUT_MS = 20_000L
        const val SEARCH_TIMEOUT_MS = 30_000L
        const val POLL_MS = 1_000L
        const val FIRST_CAPTURE_MS = 1_000L
        const val SECOND_CAPTURE_MS = 5_000L
        const val MENU_TIMEOUT_MS = 10_000L
        const val BOTTOM_BAR_FRACTION = 0.85

        const val HOME = "Home"
        const val SEARCH = "Search"
        const val MENU = "Menu"
        const val GAME_OF_THE_DAY = "Game of the day"
    }
}
