package net.sigmabeta.chipbox.settings.real

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.storage.common.Storage

/** The legacy Chipbox theme key, copied once to SAGE's `setting.general.theme`. */
internal const val LEGACY_THEME_MODE_KEY = "setting.theme.mode"

/** SAGE's shared theme key, owned by [GeneralSettingsManager]. */
internal const val SAGE_THEME_MODE_KEY = "setting.general.theme"

/**
 * A [GeneralSettingsManager] whose theme mode is migrated from Chipbox's old `setting.theme.mode`
 * key on first read. A new key that already has a value always wins; the legacy key is left in
 * place.
 */
fun migratedGeneralSettingsManager(storage: Storage): GeneralSettingsManager =
    GeneralSettingsManager(ThemeMigrationStorage(storage))

/**
 * Copies the stored legacy theme mode into SAGE's key lazily when that key is still unset, without
 * blocking: the copy runs when the theme flow is first collected, on whatever dispatcher the
 * collector uses.
 */
internal class ThemeMigrationStorage(private val delegate: Storage) : Storage by delegate {
    override fun savedStringFlow(key: String): Flow<String?> {
        if (key != SAGE_THEME_MODE_KEY) return delegate.savedStringFlow(key)
        return flow {
            val legacy = delegate.savedStringFlow(LEGACY_THEME_MODE_KEY).first()?.takeIf(::isValidThemeMode)
            var migratedLegacy: String? = null
            delegate.savedStringFlow(SAGE_THEME_MODE_KEY).collect { current ->
                when {
                    current != null -> {
                        migratedLegacy = null
                        emit(current)
                    }

                    migratedLegacy != null -> emit(migratedLegacy)

                    legacy != null -> {
                        delegate.saveString(SAGE_THEME_MODE_KEY, legacy)
                        migratedLegacy = legacy
                        emit(legacy)
                    }

                    else -> emit(null)
                }
            }
        }.distinctUntilChanged()
    }

    private fun isValidThemeMode(stored: String): Boolean = ThemeMode.entries.any { it.name == stored }
}
