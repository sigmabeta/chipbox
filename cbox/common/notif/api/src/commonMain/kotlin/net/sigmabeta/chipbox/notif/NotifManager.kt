package net.sigmabeta.chipbox.notif

import net.sigmabeta.chipbox.strings.api.ChipboxStringId

/**
 * Owns the active in-app notifications. Producers call `addNotif`; the Home notification module
 * observes `notifState` and the clear button routes back to `removeNotif`.
 */
typealias NotifManager = net.sigmabeta.sage.notif.NotifManager<ChipboxStringId, NotifCategory>
