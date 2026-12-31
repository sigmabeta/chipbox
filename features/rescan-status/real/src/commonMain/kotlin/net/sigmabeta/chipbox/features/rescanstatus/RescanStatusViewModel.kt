package net.sigmabeta.chipbox.features.rescanstatus

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.asLibraryScanner
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.library.screens.ScanStatusViewModel
import net.sigmabeta.sage.ui.StringProvider

/** SAGE's scan status screen, over Chipbox's [Scanner]. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class RescanStatusViewModel(
    scanner: Scanner,
    stringProvider: StringProvider,
) : ScanStatusViewModel(stringProvider, scanner.asLibraryScanner(), chipboxScanPresentation)
