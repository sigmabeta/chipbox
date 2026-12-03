package net.sigmabeta.chipbox.notif

import net.sigmabeta.chipbox.strings.api.ChipboxStringId

/** The persisted set of active notifications, keyed by their id. */
typealias NotifState = net.sigmabeta.sage.notif.NotifState<ChipboxStringId, NotifCategory>
