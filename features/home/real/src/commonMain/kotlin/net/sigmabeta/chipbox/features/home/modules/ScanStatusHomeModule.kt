package net.sigmabeta.chipbox.features.home.modules

import dev.zacsweers.metro.Inject
import net.sigmabeta.chipbox.features.home.HomeAction
import net.sigmabeta.chipbox.features.home.module.ScanRefreshInterval
import net.sigmabeta.chipbox.features.rescanstatus.chipboxScanPresentation
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.asLibraryScanner
import net.sigmabeta.sage.library.screens.ScanStatusAction
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.library.screens.ScanStatusHomeModule as SageScanStatusHomeModule

/**
 * SAGE's scan card, over Chipbox's [Scanner]. Its place on Home, 50, is above Game of the Day (100) and below the
 * Now Playing card (0): prominent while a scan runs, without displacing active playback.
 */
@Inject
class ScanStatusHomeModule(
    scanner: Scanner,
    stringProvider: StringProvider,
    refreshInterval: ScanRefreshInterval,
) : SageScanStatusHomeModule(
    stringProvider = stringProvider,
    scanner = scanner.asLibraryScanner(),
    presentation = chipboxScanPresentation,
    refreshMillis = refreshInterval.millis,
    entryAction = HomeAction::GameClicked,
    openAction = ScanStatusAction.CardOpened,
)
