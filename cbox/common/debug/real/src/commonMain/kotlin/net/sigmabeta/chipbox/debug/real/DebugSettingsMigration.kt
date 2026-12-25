package net.sigmabeta.chipbox.debug.real

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import net.sigmabeta.sage.settings.DebugSettingsManager
import net.sigmabeta.sage.storage.common.Storage

/** The legacy Chipbox developer-options key, copied once to SAGE's `setting.debug.visible`. */
internal const val LEGACY_DEBUG_VISIBLE_KEY = "setting.debug.enabled"

/** SAGE's developer-options key. */
internal const val SAGE_DEBUG_VISIBLE_KEY = "setting.debug.visible"

/**
 * A SAGE [DebugSettingsManager] whose developer-options flag is migrated from Chipbox's old
 * `setting.debug.enabled` key on first read. A new key that already has a value always wins; the
 * legacy key is left in place.
 *
 * When [developerOptionsVisible] is false, reads of the developer-options flag always come back
 * off. The migration still runs, so a later host that exposes the section sees the stored choice;
 * writes go to the underlying storage but stay hidden while the host hides the section.
 */
fun migratedDebugSettingsManager(
    storage: Storage,
    developerOptionsVisible: Boolean = true,
): DebugSettingsManager {
    val migration = DebugVisibilityMigrationStorage(storage)
    val effective = if (developerOptionsVisible) {
        migration
    } else {
        HiddenDeveloperOptionsStorage(migration)
    }
    return DebugSettingsManager(effective)
}

/**
 * Copies the stored legacy developer-options flag into SAGE's key lazily when that key is still
 * unset, without blocking: the copy runs when the flag flow is first collected.
 */
internal class DebugVisibilityMigrationStorage(private val delegate: Storage) : Storage by delegate {
    override fun savedStringFlow(key: String): Flow<String?> {
        if (key != SAGE_DEBUG_VISIBLE_KEY) return delegate.savedStringFlow(key)
        return flow {
            val legacy = delegate.savedStringFlow(LEGACY_DEBUG_VISIBLE_KEY).first()?.takeIf(::isValidBoolean)
            var migratedLegacy: String? = null
            delegate.savedStringFlow(SAGE_DEBUG_VISIBLE_KEY).collect { current ->
                when {
                    current != null -> {
                        migratedLegacy = null
                        emit(current)
                    }

                    migratedLegacy != null -> emit(migratedLegacy)

                    legacy != null -> {
                        delegate.saveString(SAGE_DEBUG_VISIBLE_KEY, legacy)
                        migratedLegacy = legacy
                        emit(legacy)
                    }

                    else -> emit(null)
                }
            }
        }.distinctUntilChanged()
    }

    private fun isValidBoolean(stored: String): Boolean = stored == "true" || stored == "false"
}

/**
 * Hides the developer-options flag from a host that does not expose the debug section. The inner
 * flow is still collected so the legacy migration runs; only the emitted value is masked off.
 */
internal class HiddenDeveloperOptionsStorage(private val delegate: Storage) : Storage by delegate {
    override fun savedStringFlow(key: String): Flow<String?> =
        if (key != SAGE_DEBUG_VISIBLE_KEY) {
            delegate.savedStringFlow(key)
        } else {
            delegate.savedStringFlow(key).map { "false" }.distinctUntilChanged()
        }
}
