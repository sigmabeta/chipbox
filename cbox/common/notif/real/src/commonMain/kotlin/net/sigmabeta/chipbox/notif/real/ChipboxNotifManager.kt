package net.sigmabeta.chipbox.notif.real

import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.notif.NotifCategory
import net.sigmabeta.chipbox.notif.NotifManager
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.notif.StorageNotifManager
import net.sigmabeta.sage.storage.common.Storage

/**
 * The storage key the active notifications live under. It is user data from earlier releases and
 * must not change.
 */
const val NOTIF_STORAGE_KEY = "notif.state"

/**
 * Chipbox's [NotifManager]: SAGE's [StorageNotifManager] persisting under [NOTIF_STORAGE_KEY], with
 * chipbox's title and category types serialized as their enum names.
 */
fun chipboxNotifManager(
    storage: Storage,
    scope: CoroutineScope,
    hatchet: Hatchet,
): NotifManager = StorageNotifManager(
    storage = storage,
    scope = scope,
    hatchet = hatchet,
    storageKey = NOTIF_STORAGE_KEY,
    titleSerializer = ChipboxStringId.serializer(),
    categorySerializer = NotifCategory.serializer(),
)
