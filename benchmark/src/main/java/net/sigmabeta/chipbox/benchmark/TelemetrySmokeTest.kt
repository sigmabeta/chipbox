package net.sigmabeta.chipbox.benchmark

import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.SEARCH_SECTION_HEADERS
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.awaitSearchField
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.enterSearchQuery
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.tapArtistTile
import net.sigmabeta.chipbox.benchmark.UiScrollBenchmark.Companion.verticalScroller
import net.sigmabeta.chipbox.perfbench.DeviceBenchmarkLayout
import net.sigmabeta.sage.perfbench.device.keepFailureArtifacts
import net.sigmabeta.sage.perfbench.device.lockPortrait
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the installed `benchmark` build through every telemetry Event kind, so a run can prove the
 * pipeline end to end on a phone: app open, screen views, a play, searches with and without results,
 * a favorite, a rescan, an error, a crash (sent on the relaunch after it), and the opt-out.
 *
 * It only drives the app; the Events are checked afterwards in the log store. To cut those queries,
 * each phase boundary writes `TELEMETRY_SMOKE phase=<name> t=<epoch ms>` to logcat (tag
 * `TelemetrySmoke`) and as an instrumentation status, after one `TELEMETRY_SMOKE model=<model>` line.
 * Its log lines never carry the text it types. A failed step also keeps a screenshot and window dump
 * (`failure-telemetry-smoke-<step>.{png,xml}`), which show whatever was on screen.
 *
 * It is not a perfbench axis and writes no result: run it alone by class filter (see the module
 * README's "Telemetry smoke test"). It needs the pushed corpus + snapshot, and an app built with a
 * telemetry endpoint; without one the app sends nothing and this still passes.
 */
@RunWith(AndroidJUnit4::class)
class TelemetrySmokeTest {

    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device: UiDevice = UiDevice.getInstance(instrumentation)

    /** Set while the telemetry toggle is off, so a failure still turns it back on. */
    private var optedOut = false

    /** The phase currently running, so diagnostics written from a helper name their phase. */
    private var phaseName = ""

    @Test
    fun telemetrySmoke() {
        DeviceBenchmark.beginTest(TEST_NAME)
        try {
            write("TELEMETRY_SMOKE model=${Build.MODEL} t=${System.currentTimeMillis()}")
            // This APK needs its own All Files Access to read the snapshot; grant it before the read,
            // so a missing snapshot fails setup and not a later step.
            DeviceBenchmark.grantStorageAccess(device)
            var artist = ""
            phase("setup") {
                artist = checkNotNull(BenchmarkArtists.richestArtistName(DeviceBenchmark.snapshotFile())) {
                    "no artist in the pushed library snapshot"
                }
                setUp()
            }
            phase("navigation") { navigate() }
            phase("play") { play() }
            phase("search") { search(artist) }
            phase("favorite") { favoriteFromSearchResults(artist) }
            phase("rescan") { rescan() }
            phase("test_error") { logTestError() }
            phase("crash") { crash() }
            phase("relaunch") { relaunchAfterCrash() }
            phase("opt_out") { optOut() }
            phase("opt_out_actions") { actWhileOptedOut(artist) }
            phase("opt_out_flush_wait") { SystemClock.sleep(FLUSH_WAIT_MS) }
            phase("cleanup") { setTelemetry(enabled = true) }
            marker("done")
        } finally {
            // Best effort: a failure here must not hide the step that failed.
            if (optedOut) {
                val _ = runCatching { setTelemetry(enabled = true) }
            }
            DeviceBenchmark.endTest(TEST_NAME)
        }
    }

    // ---- phases ----

    /** A fresh install id and crash marker, storage for the seed, the seeded library, telemetry on. */
    private fun setUp() {
        device.executeShellCommand("pm clear ${DeviceBenchmark.TARGET_PACKAGE}")
        DeviceBenchmark.grantStorageAccess(device)
        lockPortrait(device)
        launchApp()
        // This first launch also records the crash marker, so the crash later in the run is sent.
        setTelemetry(enabled = true)
    }

    /** Home, Library, a game's detail, Search and Settings: one screen view each. */
    private fun navigate() {
        tab(HOME)
        awaitText(GAME_OF_THE_DAY, NAV_TIMEOUT_MS, "Home")
        openFirstGame()
        tab(SEARCH)
        checkNotNull(awaitSearchField(device)) { "the Search screen showed no search field" }
        openSettings()
    }

    /** Plays a game past the history threshold, then pauses so the rest of the run is quiet. */
    private fun play() {
        openFirstGame()
        click(PLAY_ALL, "game detail")
        SystemClock.sleep(PLAY_MS)
        device.executeShellCommand("input keyevent $KEYCODE_MEDIA_PAUSE")
    }

    /** One query with no results, then one that matches the snapshot's richest artist. */
    private fun search(artist: String) {
        tab(SEARCH)
        enterQuery(NO_MATCH_QUERY)
        check(device.wait(Until.hasObject(By.textStartsWith(NO_RESULTS_PREFIX)), SEARCH_TIMEOUT_MS)) {
            "the no-match query never showed its empty state"
        }
        enterQuery(artist)
        awaitSearchResults()
        // Past the 3 s history gate, so the submission settles before the next phase.
        SystemClock.sleep(SEARCH_SETTLE_MS)
    }

    /** Opens the artist from the results the search phase left on screen and toggles a favorite. */
    private fun favoriteFromSearchResults(artist: String) {
        val searchBarBottom = awaitSearchField(device)?.visibleBounds?.bottom ?: 0
        check(tapArtistTile(device, artist, searchBarBottom)) { "could not open the artist from the results" }
        toggleFavorite()
    }

    /** Adds the pushed corpus as a library folder if there is none, then runs a rescan to the end. */
    private fun rescan() {
        openSettings()
        if (findInList(ADD_FOLDER, NAV_TIMEOUT_MS) != null) {
            click(ADD_FOLDER, "Settings")
            addCorpusFolder()
            backToSettings()
            awaitScanFinished()
        }
        click(RESCAN_LIBRARY, "Settings")
        backToSettings()
        awaitScanFinished()
    }

    /** Reveals the debug section (five taps on Build date) and logs one test error. */
    private fun logTestError() {
        openSettings()
        repeat(DEBUG_TAPS) {
            // Re-found per tap: the row can recompose under the previous node.
            click(BUILD_DATE, "Settings")
            SystemClock.sleep(DEBUG_TAP_GAP_MS)
        }
        click(LOG_TEST_ERROR, "the debug section")
        // Let the Event reach the on-disk queue before the crash phase kills the process.
        SystemClock.sleep(QUEUE_SETTLE_MS)
    }

    /** Crashes the app from the debug section and waits for the process to die. */
    private fun crash() {
        click(FORCE_CRASH, "the debug section")
        val deadline = SystemClock.uptimeMillis() + PROCESS_DEATH_TIMEOUT_MS
        while (appIsRunning() && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(POLL_MS)
        }
        check(!appIsRunning()) { "the app was still running ${PROCESS_DEATH_TIMEOUT_MS / MS_PER_S} s after the crash" }
        // The system's "has stopped" dialog, where the device shows one.
        device.wait(Until.findObject(By.text(CLOSE_APP)), DIALOG_TIMEOUT_MS)?.click()
    }

    /** Relaunches, which sends the crash, and waits out a flush interval so the reporter sends it. */
    private fun relaunchAfterCrash() {
        launchApp()
        SystemClock.sleep(FLUSH_WAIT_MS)
    }

    /** Turns the telemetry toggle off; this phase's marker is the opt-out moment. */
    private fun optOut() = setTelemetry(enabled = false)

    /** A navigation, a search and a favorite toggle that must send nothing. */
    private fun actWhileOptedOut(artist: String) {
        tab(LIBRARY)
        tab(HOME)
        tab(SEARCH)
        enterQuery(artist)
        awaitSearchResults()
        favoriteFromSearchResults(artist)
    }

    // ---- app steps ----

    private fun launchApp() {
        device.executeShellCommand("am start -W -n ${DeviceBenchmark.TARGET_PACKAGE}/$MAIN_ACTIVITY")
        // The benchmark build seeds its library before the first frame, so Home's section shows it.
        awaitText(GAME_OF_THE_DAY, LAUNCH_TIMEOUT_MS, "Home after launch (is the snapshot pushed?)")
    }

    private fun appIsRunning(): Boolean =
        device.executeShellCommand("pidof ${DeviceBenchmark.TARGET_PACKAGE}").isNotBlank()

    /**
     * Taps the bottom-bar tab labelled [name]. A Settings or detail screen may share the label (the
     * Settings "Library" section) or hide the bar, so it backs out until the tab is at the bottom.
     */
    private fun tab(name: String) {
        repeat(BACK_ATTEMPTS) {
            val tab = device.findObjects(By.text(name))
                .mapNotNull { node -> runCatching { node to node.visibleBounds }.getOrNull() }
                .filter { (_, bounds) -> bounds.top > device.displayHeight * BOTTOM_BAR_FRACTION }
                .maxByOrNull { (_, bounds) -> bounds.bottom }
                ?.first
            if (tab != null) {
                tab.click()
                device.waitForIdle()
                return
            }
            device.pressBack()
            device.waitForIdle()
        }
        error("no '$name' tab in the bottom bar")
    }

    /** Library → Browse by Game → the grid's first tile, landing on its game detail. */
    private fun openFirstGame() {
        tab(LIBRARY)
        click(BROWSE_BY_GAME, "Library")
        check(device.wait(Until.hasObject(By.scrollable(true)), NAV_TIMEOUT_MS)) { "Browse by Game showed no grid" }
        device.waitForIdle()
        val tile = verticalScroller(device).findObjects(By.clickable(true)).firstOrNull()
            ?: error("Browse by Game showed no game tile")
        tile.click()
        awaitText(PLAY_ALL, NAV_TIMEOUT_MS, "game detail")
    }

    /**
     * Opens Settings from the top bar's Menu. After a deep screen on the Search tab the app's
     * chrome can lag behind a tab switch (the bar hidden, or a Menu tap landing on another tab's
     * stack), so if a plain Menu tap doesn't open Settings this restarts the app, which always
     * opens on a fresh Home. Events are already in the on-disk queue, so the restart loses none,
     * but it adds an app_open and a Home screen_view to the phase.
     */
    private fun openSettings() {
        for (attempt in 1..OPEN_SETTINGS_ATTEMPTS) {
            if (device.hasObject(By.text(SETTINGS_TITLE))) return
            if (attempt > 1) restartApp()
            val menu = device.wait(Until.findObject(By.desc(MENU)), NAV_TIMEOUT_MS)
            val bounds = menu?.let { runCatching { it.visibleBounds }.getOrNull() }
            menu?.click()
            Log.i(
                LOG_TAG,
                "$DIAG_PREFIX openSettings phase=$phaseName attempt=$attempt " +
                    "menuFound=${menu != null} menuClicked=${menu != null} menuBounds=$bounds",
            )
            if (device.wait(Until.hasObject(By.text(SETTINGS_TITLE)), NAV_TIMEOUT_MS)) return
            Log.i(LOG_TAG, "Settings did not open on attempt $attempt")
            saveOpenSettingsDiagnostics(attempt)
        }
        error("Settings did not open from the '$MENU' button after $OPEN_SETTINGS_ATTEMPTS attempts")
    }

    /**
     * Saves what the device showed when a Menu tap did not open Settings: a window hierarchy dump
     * and a screenshot under [DIAG_DIR], named by [phaseName] and [attempt], and logs their
     * absolute paths under [DIAG_PREFIX]. Best effort, like `keepFailureArtifacts`.
     */
    private fun saveOpenSettingsDiagnostics(attempt: Int) {
        val dir = File(DIAG_DIR)
        device.executeShellCommand("mkdir -p ${dir.absolutePath}")
        val stem = "menu-$phaseName-attempt$attempt"
        val hierarchy = File(dir, "$stem.xml")
        val screenshot = File(dir, "$stem.png")
        val hierarchySaved = runCatching { device.dumpWindowHierarchy(hierarchy) }.isSuccess && hierarchy.length() > 0
        val screenshotSaved = runCatching { device.takeScreenshot(screenshot) }.isSuccess && screenshot.length() > 0
        Log.i(
            LOG_TAG,
            "$DIAG_PREFIX phase=$phaseName attempt=$attempt " +
                "hierarchy=${hierarchy.absolutePath} saved=$hierarchySaved " +
                "screenshot=${screenshot.absolutePath} saved=$screenshotSaved",
        )
    }

    private fun restartApp() {
        SystemClock.sleep(QUEUE_SETTLE_MS)
        device.executeShellCommand("am force-stop ${DeviceBenchmark.TARGET_PACKAGE}")
        // A long run can outlast the screen timeout; the launch must not land behind the keyguard.
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        launchApp()
    }

    /** Backs out of the picker / Rescan Status to the Settings screen. */
    private fun backToSettings() {
        repeat(BACK_ATTEMPTS) {
            if (device.wait(Until.hasObject(By.text(SETTINGS_TITLE)), SHORT_WAIT_MS)) return
            device.pressBack()
        }
        check(device.hasObject(By.text(SETTINGS_TITLE))) { "could not get back to Settings" }
    }

    /** Settings shows "Scan in progress" only while a scan runs; done is its absence, held a while. */
    private fun awaitScanFinished() {
        checkNotNull(findInList(RESCAN_LIBRARY, NAV_TIMEOUT_MS)) { "no '$RESCAN_LIBRARY' row" }
        val deadline = SystemClock.uptimeMillis() + SCAN_TIMEOUT_MS
        var idlePolls = 0
        while (idlePolls < SCAN_IDLE_POLLS) {
            check(SystemClock.uptimeMillis() < deadline) {
                "the scan was still running after ${SCAN_TIMEOUT_MS / MS_PER_S} s"
            }
            idlePolls = if (device.hasObject(By.text(SCAN_IN_PROGRESS))) 0 else idlePolls + 1
            SystemClock.sleep(POLL_MS)
        }
    }

    /**
     * In the in-app folder picker (raw paths, rooted at external storage), descends to the pushed
     * corpus folder and adds it. A phone with an SD card opens on the volume chooser first.
     */
    private fun addCorpusFolder() {
        if (!device.wait(Until.hasObject(By.text(ADD_THIS_FOLDER)), NAV_TIMEOUT_MS)) {
            val volume = device.findObject(By.textContains(INTERNAL_VOLUME)) ?: error("no internal storage volume")
            volume.click()
            awaitText(ADD_THIS_FOLDER, NAV_TIMEOUT_MS, "the folder picker")
        }
        CORPUS_PATH_SEGMENTS.forEach { segment ->
            val row = findInList(segment, NAV_TIMEOUT_MS) ?: error("no '$segment' folder in the picker")
            row.click()
            device.waitForIdle()
        }
        click(ADD_THIS_FOLDER, "the folder picker")
    }

    /** Turns the Settings telemetry toggle to [enabled] and checks the row now reads so. */
    private fun setTelemetry(enabled: Boolean) {
        openSettings()
        val before = awaitTelemetryState { it != null }
        if (before.state != enabled) {
            // One tap, then wait for the row to leave the state it was read in before judging it.
            before.row?.click() ?: error("no clickable '$SHARE_TELEMETRY' row; walked ${before.walk}")
            val after = awaitTelemetryState { it != null && it != before.state }
            check(after.state == enabled) {
                "the telemetry toggle did not turn ${if (enabled) "on" else "off"}; walked ${after.walk}"
            }
        }
        optedOut = !enabled
    }

    /**
     * Re-reads the telemetry row until [accept] takes its state, logging each read. Fails with the
     * last walk (each node's class, text, state description and checkable/checked flags) if it never
     * does within [TOGGLE_TIMEOUT_MS].
     */
    private fun awaitTelemetryState(accept: (Boolean?) -> Boolean): ToggleRead {
        // Each read may scroll the list for several seconds, so this gets more than NAV_TIMEOUT_MS.
        val deadline = SystemClock.uptimeMillis() + TOGGLE_TIMEOUT_MS
        var read = readTelemetryRow()
        while (!accept(read.state)) {
            check(SystemClock.uptimeMillis() < deadline) {
                "the '$SHARE_TELEMETRY' row never reached the expected state; walked ${read.walk}"
            }
            SystemClock.sleep(POLL_MS)
            read = readTelemetryRow()
        }
        return read
    }

    /**
     * Finds the telemetry row and reads its state. The row is the first clickable (or checkable)
     * node from the label up: the label is an unclickable child of it. The state comes from the
     * row's checkable/checked flags when it exposes them, otherwise from its state description
     * (SAGE's checkbox row sets only that; its inner Checkbox clears its own semantics).
     */
    // isChecked is deprecated at API 36; its replacement (getChecked) doesn't exist below it.
    @Suppress("DEPRECATION")
    private fun readTelemetryRow(): ToggleRead {
        val label = findInList(SHARE_TELEMETRY, SHORT_WAIT_MS)
        val walked = mutableListOf<String>()
        var node: UiObject2? = label
        var row: UiObject2? = null
        var depth = 0
        while (node != null && row == null && depth < STATE_PARENT_DEPTH) {
            val info = runCatching { node.accessibilityNodeInfo }.getOrNull()
            walked += describe(info)
            if (info != null && (info.isClickable || info.isCheckable)) row = node
            node = runCatching { node.parent }.getOrNull()
            depth++
        }
        val info = row?.let { runCatching { it.accessibilityNodeInfo }.getOrNull() }
        val state = when {
            info == null -> null
            info.isCheckable -> info.isChecked
            else -> stateFromDescription(info.stateDescription?.toString())
        }
        val walk = if (label == null) "no '$SHARE_TELEMETRY' label on screen" else walked.joinToString(" -> ")
        Log.i(LOG_TAG, "telemetry row state=$state walked $walk")
        return ToggleRead(row, state, walk)
    }

    /** The checkbox row's state descriptions (Chipbox's strings); Loading or anything else is not a state yet. */
    private fun stateFromDescription(description: String?): Boolean? = when (description) {
        CHECKED -> true
        UNCHECKED -> false
        else -> null
    }

    // isChecked is deprecated at API 36; its replacement (getChecked) doesn't exist below it.
    @Suppress("DEPRECATION")
    private fun describe(info: AccessibilityNodeInfo?): String = if (info == null) {
        "[stale node]"
    } else {
        "[${info.className} text=${info.text} state=${info.stateDescription} " +
            "clickable=${info.isClickable} checkable=${info.isCheckable} checked=${info.isChecked}]"
    }

    /** One read of the telemetry row: the node to tap, its state (`null` = unknown) and the walk. */
    private class ToggleRead(val row: UiObject2?, val state: Boolean?, val walk: String)

    private fun toggleFavorite() {
        val add = device.findObject(By.text(ADD_TO_FAVORITES))
        val (tap, expected) = if (add != null) {
            add to REMOVE_FROM_FAVORITES
        } else {
            (device.findObject(By.text(REMOVE_FROM_FAVORITES)) ?: error("no favorite button on artist detail")) to
                ADD_TO_FAVORITES
        }
        tap.click()
        awaitText(expected, NAV_TIMEOUT_MS, "artist detail after the favorite tap")
    }

    private fun enterQuery(query: String) {
        val field = awaitSearchField(device) ?: error("the Search screen showed no search field")
        check(enterSearchQuery(device, field, query)) { "the search field did not take the query" }
    }

    private fun awaitSearchResults() {
        val deadline = SystemClock.uptimeMillis() + SEARCH_TIMEOUT_MS
        while (SEARCH_SECTION_HEADERS.none { device.hasObject(By.text(it)) }) {
            check(SystemClock.uptimeMillis() < deadline) { "the query never showed results" }
            SystemClock.sleep(POLL_MS)
        }
    }

    // ---- UiAutomator helpers ----

    private fun awaitText(text: String, timeoutMs: Long, where: String) {
        check(device.wait(Until.hasObject(By.text(text)), timeoutMs)) { "no '$text' on $where after $timeoutMs ms" }
    }

    /**
     * Finds the row labelled [text] and clicks it. Settings' last rows can sit under the mini player
     * even at the list's end, where a tap would hit the player or miss, so a row whose clickable
     * ancestor is in the accessibility tree is clicked through it; a screen tap is the fallback.
     */
    private fun click(text: String, where: String) {
        val node = findInList(text, NAV_TIMEOUT_MS) ?: error("no '$text' on $where")
        if (!clickByAccessibility(text)) {
            Log.i(LOG_TAG, "no accessibility click for '$text'; tapping it")
            node.click()
        }
        device.waitForIdle()
    }

    private fun clickByAccessibility(text: String): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        // Compose's virtual tree doesn't answer findAccessibilityNodeInfosByText, so walk it.
        var node = findNodeWithText(root, text)
        var depth = 0
        // Bounded like readTelemetryRow, so a label without a clickable row never clicks a container.
        while (node != null && !node.isClickable && depth < STATE_PARENT_DEPTH) {
            node = node.parent
            depth++
        }
        return node?.takeIf { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun findNodeWithText(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val pending = ArrayDeque(listOf(root))
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.text?.toString() == text) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
        }
        return null
    }

    /**
     * Finds the node labelled [text], waiting up to [appearTimeoutMs] for it and then scrolling the
     * screen's list down, then up, until it is on screen. `null` if it never shows.
     */
    private fun findInList(text: String, appearTimeoutMs: Long): UiObject2? {
        val selector: BySelector = By.text(text)
        var found = device.wait(Until.findObject(selector), appearTimeoutMs)
        for (direction in listOf(Direction.DOWN, Direction.UP)) {
            var scrolls = 0
            var moved = true
            while (found == null && moved && scrolls < LIST_SCROLLS) {
                // Compose sends no scroll events, so `scroll`'s result says nothing; the list is at
                // its end once a swipe leaves the visible text unchanged.
                val before = visibleTexts()
                val _ = runCatching {
                    val list = verticalScroller(device)
                    val margin = device.displayWidth / GESTURE_MARGIN_DIVISOR
                    // Once something plays, the mini player overlays the list's bottom edge and
                    // would swallow a swipe that starts there.
                    val bottom = maxOf(margin, list.visibleBounds.height() / PLAYER_CLEAR_DIVISOR)
                    list.setGestureMargins(margin, margin, margin, bottom)
                    list.scroll(direction, LIST_SCROLL_FRACTION)
                }
                scrolls++
                device.waitForIdle()
                found = device.findObject(selector)
                moved = visibleTexts() != before
            }
        }
        return found
    }

    private fun visibleTexts(): List<String> =
        runCatching { device.findObjects(By.textContains("")).mapNotNull { it.text } }.getOrDefault(emptyList())

    // ---- markers ----

    /** Writes a phase marker, then runs [block]; a failure names the step. */
    @Suppress("TooGenericExceptionCaught") // any failure is reported as this step's
    private fun phase(name: String, block: () -> Unit) {
        phaseName = name
        marker(name)
        // Long waits (the scan, the flush waits) can outlast the screen timeout; a dark screen would
        // send openSettings to its restart fallback and add Events the phase doesn't plan for.
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        try {
            DeviceBenchmark.section(name) { block() }
        } catch (failure: Throwable) {
            val message = "Telemetry smoke step '$name' failed: ${failure.message}"
            Log.e(LOG_TAG, message)
            // The window dump and screenshot land in the additional-output dir the Gradle task
            // copies back. They show what was on screen, which can include a typed search query.
            keepFailureArtifacts(device, "telemetry-smoke-$name")
            throw AssertionError(message, failure)
        }
    }

    private fun marker(phase: String) = write("TELEMETRY_SMOKE phase=$phase t=${System.currentTimeMillis()}")

    /** One line to logcat and as an instrumentation status, so either capture finds it. */
    private fun write(line: String) {
        Log.i(LOG_TAG, line)
        instrumentation.sendStatus(
            STATUS_IN_PROGRESS,
            Bundle().apply {
                putString(LOG_TAG, line)
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "$line\n")
            },
        )
    }

    private companion object {
        const val TEST_NAME = "telemetrySmoke"
        const val LOG_TAG = "TelemetrySmoke"

        /** Prefix of the openSettings diagnostic lines (menu state and artifact paths). */
        const val DIAG_PREFIX = "TELEMETRY_SMOKE_DIAG"

        /** Shared external folder for openSettings failure dumps, pullable with adb. */
        const val DIAG_DIR = "/sdcard/Download/chipbox-smoke"

        /** The status code androidx.benchmark also reports progress with: neither a start nor a result. */
        const val STATUS_IN_PROGRESS = 2

        const val MAIN_ACTIVITY = ".MainActivity"
        const val KEYCODE_MEDIA_PAUSE = 127

        // Generous for a slow phone (a Pixel 3 XL): a cold launch also blocks on the snapshot seed.
        const val LAUNCH_TIMEOUT_MS = 90_000L
        const val NAV_TIMEOUT_MS = 20_000L
        const val SEARCH_TIMEOUT_MS = 30_000L
        const val SHORT_WAIT_MS = 2_000L
        const val OPEN_SETTINGS_ATTEMPTS = 2
        const val TOGGLE_TIMEOUT_MS = 60_000L
        const val DIALOG_TIMEOUT_MS = 5_000L
        const val PROCESS_DEATH_TIMEOUT_MS = 30_000L
        const val SCAN_TIMEOUT_MS = 15 * 60_000L
        const val POLL_MS = 1_000L
        const val MS_PER_S = 1_000L

        /** Consecutive one-second polls without "Scan in progress" that count as finished. */
        const val SCAN_IDLE_POLLS = 3

        /** History records a play at 10 s; leave margin. */
        const val PLAY_MS = 15_000L

        /** The search pipeline's 3 s history gate, plus margin. */
        const val SEARCH_SETTLE_MS = 5_000L

        /** The batcher flushes every 60 s (SAGE's AnalyticsHttpConfig default); wait that plus 30 s. */
        const val FLUSH_WAIT_MS = 90_000L

        const val QUEUE_SETTLE_MS = 3_000L
        const val DEBUG_TAPS = 5
        const val DEBUG_TAP_GAP_MS = 300L
        const val BACK_ATTEMPTS = 5
        const val STATE_PARENT_DEPTH = 4
        const val LIST_SCROLLS = 12
        const val LIST_SCROLL_FRACTION = 0.6f
        const val GESTURE_MARGIN_DIVISOR = 5
        const val PLAYER_CLEAR_DIVISOR = 3
        const val BOTTOM_BAR_FRACTION = 0.85

        // App text the steps find. The search queries are never logged.
        const val HOME = "Home"
        const val LIBRARY = "Library"
        const val SEARCH = "Search"
        const val MENU = "Menu"
        const val SETTINGS_TITLE = "Settings"
        const val GAME_OF_THE_DAY = "Game of the day"
        const val BROWSE_BY_GAME = "Browse by Game"
        const val PLAY_ALL = "Play All"
        const val ADD_TO_FAVORITES = "Add to Favorites"
        const val REMOVE_FROM_FAVORITES = "Remove from Favorites"
        const val NO_RESULTS_PREFIX = "No results for"
        const val NO_MATCH_QUERY = "zqxjvkw"
        const val ADD_FOLDER = "Add folder to library"
        const val RESCAN_LIBRARY = "Rescan library"
        const val SCAN_IN_PROGRESS = "Scan in progress"
        const val ADD_THIS_FOLDER = "Add this folder"
        const val INTERNAL_VOLUME = "nternal"
        const val SHARE_TELEMETRY = "Share usage and crash data"

        // Chipbox overrides SAGE's checkbox state descriptions
        // (cbox/common/strings/real/.../strings-accessibility.xml).
        const val CHECKED = "Enabled"
        const val UNCHECKED = "Disabled"
        const val BUILD_DATE = "Build date"
        const val LOG_TEST_ERROR = "Log a test error"
        const val FORCE_CRASH = "Force a crash"
        const val CLOSE_APP = "Close app"

        /** DeviceBenchmarkLayout's corpus folder, under external storage, one picker row at a time. */
        val CORPUS_PATH_SEGMENTS =
            DeviceBenchmarkLayout.ROOT_DIR.split('/') + DeviceBenchmarkLayout.CORPUS_DIR_NAME
    }
}
