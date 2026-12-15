package net.sigmabeta.chipbox.benchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import java.util.regex.Pattern
import net.sigmabeta.chipbox.benchresults.StartupScenario
import net.sigmabeta.chipbox.benchresults.UiScenario
import net.sigmabeta.sage.perfbench.device.DeviceBench
import net.sigmabeta.sage.perfbench.device.StartupKind
import net.sigmabeta.sage.perfbench.device.StartupSpec
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures app startup — cold and warm — for the library grid, and writes a perfbench
 * `results-startup.json` (device fingerprint + `startup` axis) to the run's additional test output
 * directory. The driver is SAGE's `DeviceBench`.
 *
 * "First content" is the library grid showing its first items: the app's Home launch screen renders
 * game-cover grids, and in the `benchmark` build type the app calls `Activity.reportFullyDrawn()`
 * the first time a grid cell composes, which the macrobenchmark's `StartupTimingMetric` records as
 * `timeToFullDisplayMs`. That time-to-full-display is what this benchmark reports as
 * time-to-first-content. Navigating elsewhere would measure startup *plus* navigation, not startup.
 *
 * The benchmark build must be seeded from a pushed snapshot first — see the module README. Run via:
 *
 *   ./gradlew :device-bench:connectedBenchmarkAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class LibraryStartupBenchmark {
    private val bench = DeviceBench(
        app = DeviceBenchmark.benchApp(),
        testClass = this::class.java,
        allKnownIds = StartupScenario.all.map { it.id } + UiScenario.all.map { it.id },
    )

    @Test
    fun coldAndWarmStartup() = bench.startup(StartupScenario.all.map(::spec))

    private fun spec(scenario: StartupScenario) = StartupSpec(
        id = scenario.id,
        testName = "${scenario.name.lowercase()}Startup",
        kind = when (scenario) {
            StartupScenario.COLD -> StartupKind.COLD
            StartupScenario.WARM -> StartupKind.WARM
        },
        // The measured block stays open until a grid cell shows, plus SAGE's trace tail, so the
        // frame after reportFullyDrawn() (RenderThread included) lands inside the trace.
        awaitContent = FIRST_GRID_CELL,
        // The compilation reset reinstalls the app and clears its appops, so the storage grant the
        // app's snapshot seed and this process's corpus pin need is renewed before every launch.
        beforeEach = { scope -> DeviceBenchmark.grantStorageAccess(scope.device) },
    )

    private companion object {
        private val NON_EMPTY: Pattern = Pattern.compile(".+")

        /**
         * A grid cell: a clickable node holding both an image with a description (the cover) and a
         * caption. Toolbar icon buttons have no caption and tab-bar items an undescribed icon, so
         * neither matches.
         */
        val FIRST_GRID_CELL: BySelector = By.clickable(true)
            .hasDescendant(By.desc(NON_EMPTY))
            .hasDescendant(By.text(NON_EMPTY))
    }
}
