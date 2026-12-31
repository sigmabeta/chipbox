package net.sigmabeta.chipbox.strings.api

import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageLibraryStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.SageStringId

/**
 * Every string id Chipbox's string tables load: its own [ChipboxStringId] entries plus SAGE's shared
 * component, settings and library screen string ids.
 */
val chipboxStringIds: List<SageStringId> =
    ChipboxStringId.entries +
        SageComponentStringId.entries +
        SageSettingsStringId.entries +
        SageLibraryStringId.entries
