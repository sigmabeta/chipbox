package net.sigmabeta.chipbox.notif

import net.sigmabeta.chipbox.strings.api.ChipboxStringId

/**
 * One in-app notification row, shown on Home until dismissed (or, for `isOneTime` notices, until
 * the next app launch). The title is a [ChipboxStringId] so the text is localized when the row
 * renders; the description is already-resolved prose because its arguments (a file path, a failure
 * message) are only known where the notification is created.
 *
 * SAGE's generic notification, fixed to chipbox's title and category types.
 */
typealias Notif = net.sigmabeta.sage.notif.Notif<ChipboxStringId, NotifCategory>
