package net.sigmabeta.chipbox.uitest

import kotlin.test.Test

/**
 * The scan-status Home card (ScanStatusModule). It's hidden until a scan is driven, then surfaces
 * the coarse status, the file being read, and the changed games, the summary or the failure. Once settled
 * (complete/failed) a tap dismisses it.
 *
 * The card reacts to the fake [net.sigmabeta.chipbox.scanner.fake.CountingScanner] the harness
 * drives via beginScan / scanReadingFile / completeScan / failScan; the Home tab is already hosted
 * by the shell, so no navigation is needed. The card prepends at the top of the already-laid-out
 * Home list, so [revealScanCard] scrolls it into view before on-screen assertions/taps.
 */
class ScanStatusModuleTest {

    @Test
    fun hiddenWhenIdle() = runChipboxUiTest {
        // No scan driven — the default idle scanner keeps the card off Home.
        assertTextNotInRow("Scanning library")
        assertTextNotInRow("Scan complete")
        assertTextNotInRow("Scan failed")
    }

    @Test
    fun scanningShowsStatusAndCurrentFile() = runChipboxUiTest {
        beginScan()
        scanReadingFile("robotnik_theme.spc")

        waitForContent("Scanning library")
        revealScanCard()
        assertDisplayed("Scanning library")
        assertTextInRow("robotnik_theme.spc")
    }

    @Test
    fun scanningShowsCurrentFolder() = runChipboxUiTest {
        beginScan()
        scanReadingFolder("Sonic the Hedgehog")
        scanReadingFile("robotnik_theme.spc")

        waitForContent("Scanning library")
        revealScanCard()
        assertTextInRow("Sonic the Hedgehog")
        assertTextInRow("robotnik_theme.spc")
    }

    @Test
    fun completeShowsSummary() = runChipboxUiTest {
        beginScan()
        scanFoundGame("Chrono Trigger", trackCount = 60, gameId = 9L)
        completeScan(games = 10, tracks = 200)

        waitForContent("Scan complete")
        revealScanCard()
        assertDisplayed("Scan complete")
        // The summary mirrors the Rescan Status screen's progress labels.
        assertTextInRow("Games found")
        assertTextInRow("Chrono Trigger")
    }

    @Test
    fun completeWithoutChangesSaysSo() = runChipboxUiTest {
        beginScan()
        completeScan(games = 10, tracks = 200)

        waitForContent("Scan found nothing new")
        revealScanCard()
        assertDisplayed("Scan found nothing new")
    }

    @Test
    fun failedShowsErrorMessage() = runChipboxUiTest {
        failScan("/sdcard/Music/bad.spc")

        waitForContent("Scan failed")
        revealScanCard()
        assertDisplayed("Scan failed")
        assertTextInRow("Couldn't read /sdcard/Music/bad.spc.")
    }

    @Test
    fun tappingSettledCardDismissesIt() = runChipboxUiTest {
        beginScan()
        scanFoundGame("Chrono Trigger", trackCount = 60, gameId = 9L)
        completeScan(games = 1, tracks = 60)
        waitForContent("Scan complete")
        revealScanCard()

        // A tap on the settled card, outside its games, clears the scan, hiding the card again.
        click("Scan complete")
        waitForContentGone("Scan complete")
    }
}
