package net.sigmabeta.chipbox.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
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
 * waits up to [MENU_TIMEOUT_MS] for Menu. The Search root raises the keyboard over the bottom bar:
 * the control closes it with Back; an artist iteration presses nothing and waits for the app to hide
 * it on artist detail. Just before the Home tap it keeps `…-<n>-pretap` and checks the screen is the
 * one under test (the Search root's empty field, or artist detail with Back; no Menu on either).
 * An iteration that throws is recorded with its reason and the next one runs, so one run always
 * gives every sample; a missing Home tab keeps `failure-topbar-after-tab-switch-<n>-no-home-tab`
 * first. Not a perfbench axis;
 * run it alone by class filter, with the corpus and snapshot pushed as for `TelemetrySmokeTest`.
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

            val results = linkedMapOf<String, String>()
            results[CONTROL] = sample(CONTROL, artist = null)
            for (n in 1..ARTIST_ITERATIONS) {
                results["$n"] = sample("$n", artist)
            }
            Log.i(LOG_TAG, "$DIAG_PREFIX results=$results")
            assertTrue("Home showed no '$MENU' after leaving Search: $results", results.values.all { it == PASS })
        } finally {
            DeviceBenchmark.endTest(TEST_NAME)
        }
    }

    /**
     * Runs one [iteration] and returns its outcome: [PASS], `menu-missing`, or `error: <message>`
     * when a step threw (including `not on artist detail` / `not on the Search root` when the screen
     * before the Home tap isn't the one under test). A throw is logged and recorded, not rethrown,
     * so every iteration gives a sample.
     */
    @Suppress("TooGenericExceptionCaught") // any failure is this iteration's sample, not the run's end
    private fun sample(name: String, artist: String?): String = try {
        if (iteration(name, artist)) PASS else "menu-missing"
    } catch (failure: Exception) {
        Log.e(LOG_TAG, "$DIAG_PREFIX iteration=$name error=${failure.message}", failure)
        "error: ${failure.message}"
    }

    /**
     * Fresh launch on Home (Menu checked), Search tab, then either stays on the Search root
     * ([artist] null, the control) or opens [artist]'s detail; then a Home tab tap. Before the tap it
     * keeps the screen (`…-<name>-pretap`) and checks it is the screen under test. Keeps the screen
     * at ~1 s and ~5 s after the tap, then waits for Menu; returns whether it showed.
     */
    private fun iteration(name: String, artist: String?): Boolean {
        relaunch()
        check(device.wait(Until.hasObject(By.desc(MENU)), NAV_TIMEOUT_MS)) { "fresh Home showed no '$MENU'" }
        tab(SEARCH)
        checkNotNull(awaitSearchField(device)) { "the Search screen showed no search field" }

        // The Search root focuses its field and raises the keyboard, which covers the bottom bar.
        // On the Search root, Back closes it. On artist detail the app hides it by itself a moment
        // after the push, so no Back is pressed there: one that lands after the hide pops the detail.
        val imeDismissed: Boolean
        val imeHideMs: Long
        if (artist == null) {
            imeDismissed = dismissIme()
            imeHideMs = 0
        } else {
            openArtist(artist)
            imeDismissed = false
            imeHideMs = awaitImeHiddenOnArtistDetail(name)
        }
        val home = awaitHomeTab(name)
        keepFailureArtifacts(device, "$ARTIFACT_PREFIX-$name-pretap")
        if (artist == null) checkOnSearchRoot() else checkOnArtistDetail(artist)
        Log.i(
            LOG_TAG,
            "$DIAG_PREFIX iteration=$name screen=${if (artist == null) "search-root" else "artist-detail"} " +
                "imeDismissed=$imeDismissed imeHideMs=$imeHideMs homeTab=${home.visibleBounds}",
        )
        home.click()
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

    /**
     * Waits up to [IME_SELF_HIDE_TIMEOUT_MS] for the keyboard to go away by itself on artist detail,
     * pressing nothing, and returns how long that took. If it stays up, keeps the screen
     * (`…-<name>-ime-over-artist`) and throws: the keyboard would be covering the bottom bar.
     */
    private fun awaitImeHiddenOnArtistDetail(name: String): Long {
        val start = SystemClock.uptimeMillis()
        val deadline = start + IME_SELF_HIDE_TIMEOUT_MS
        while (imeShown()) {
            if (SystemClock.uptimeMillis() >= deadline) {
                keepFailureArtifacts(device, "$ARTIFACT_PREFIX-$name-ime-over-artist")
                error("the keyboard stayed up over artist detail for $IME_SELF_HIDE_TIMEOUT_MS ms")
            }
            SystemClock.sleep(SHORT_POLL_MS)
        }
        return SystemClock.uptimeMillis() - start
    }

    /** Artist detail is up: [artist] and its Play All on screen, Back in the top bar, no Menu. */
    private fun checkOnArtistDetail(artist: String) {
        val ok = device.hasObject(By.desc(BACK)) &&
            device.hasObject(By.text(artist)) &&
            device.hasObject(By.text(UiScrollBenchmark.ARTIST_DETAIL_CTA)) &&
            !device.hasObject(By.desc(MENU))
        check(ok) { "not on artist detail" }
    }

    /**
     * The Search root is up: its empty field (an EditText with its placeholder) on screen and no
     * Menu. The field's own leading Back is expected there, so Back is not checked.
     */
    private fun checkOnSearchRoot() {
        val ok = device.hasObject(By.clazz(UiScrollBenchmark.SEARCH_FIELD_CLASS)) &&
            device.hasObject(By.text(SEARCH_PLACEHOLDER)) &&
            !device.hasObject(By.desc(MENU))
        check(ok) { "not on the Search root" }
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

    /** Taps the bottom-bar tab labelled [name]. */
    private fun tab(name: String) {
        (bottomBarTab(name) ?: error("no '$name' tab in the bottom bar")).click()
    }

    /** The lowest node labelled [name] in the bottom bar's band, or null. */
    private fun bottomBarTab(name: String): UiObject2? = device.findObjects(By.text(name))
        .mapNotNull { node -> runCatching { node to node.visibleBounds }.getOrNull() }
        .filter { (_, bounds) -> bounds.top > device.displayHeight * BOTTOM_BAR_FRACTION }
        .maxByOrNull { (_, bounds) -> bounds.bottom }
        ?.first

    /**
     * Waits up to [NAV_TIMEOUT_MS] for the Home tab in the bottom band. If it never shows, keeps the
     * screen (`failure-topbar-after-tab-switch-<name>-no-home-tab`) before throwing.
     */
    private fun awaitHomeTab(name: String): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + NAV_TIMEOUT_MS
        var home = bottomBarTab(HOME)
        while (home == null && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(SHORT_POLL_MS)
            home = bottomBarTab(HOME)
        }
        if (home == null) {
            keepFailureArtifacts(device, "$ARTIFACT_PREFIX-$name-no-home-tab")
            error("no '$HOME' tab in the bottom bar (ime shown=${imeShown()})")
        }
        return home
    }

    /**
     * Closes the soft keyboard on the Search root if, and only if, it is showing, and returns
     * whether it did. Back is pressed only while `dumpsys input_method` reports the keyboard shown,
     * and each press is followed by a bounded wait for it to report hidden. Used only on the Search
     * root: the dump can read shown just before the app hides the keyboard itself, and a Back that
     * then reaches the app pops whatever is pushed. The pretap check catches a Back that switched tab.
     */
    private fun dismissIme(): Boolean {
        var dismissed = false
        repeat(IME_BACK_ATTEMPTS) {
            if (!imeShown()) return dismissed
            device.pressBack()
            dismissed = true
            val deadline = SystemClock.uptimeMillis() + IME_HIDE_TIMEOUT_MS
            while (imeShown() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(SHORT_POLL_MS)
        }
        check(!imeShown()) { "the keyboard stayed up after $IME_BACK_ATTEMPTS Back presses" }
        return dismissed
    }

    private fun imeShown(): Boolean =
        IME_SHOWN.containsMatchIn(device.executeShellCommand("dumpsys input_method"))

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
        const val PASS = "pass"
        const val ARTIST_ITERATIONS = 3

        const val MAIN_ACTIVITY = ".MainActivity"
        const val LAUNCH_TIMEOUT_MS = 90_000L
        const val NAV_TIMEOUT_MS = 20_000L
        const val SEARCH_TIMEOUT_MS = 30_000L
        const val POLL_MS = 1_000L
        const val SHORT_POLL_MS = 200L
        const val IME_HIDE_TIMEOUT_MS = 3_000L
        const val IME_BACK_ATTEMPTS = 2
        const val IME_SELF_HIDE_TIMEOUT_MS = 5_000L
        const val FIRST_CAPTURE_MS = 1_000L
        const val SECOND_CAPTURE_MS = 5_000L
        const val MENU_TIMEOUT_MS = 10_000L
        const val BOTTOM_BAR_FRACTION = 0.85

        const val HOME = "Home"
        const val SEARCH = "Search"
        const val MENU = "Menu"
        const val BACK = "Back"
        const val SEARCH_PLACEHOLDER = "Search games, artists, tracks…"
        const val GAME_OF_THE_DAY = "Game of the day"

        /** InputMethodManagerService's dump line while the keyboard is up (API 26 through 36). */
        val IME_SHOWN = Regex("""\bmInputShown=true\b""")
    }
}
