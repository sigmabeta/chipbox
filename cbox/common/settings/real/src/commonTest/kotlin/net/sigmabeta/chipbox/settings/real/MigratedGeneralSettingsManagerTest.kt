package net.sigmabeta.chipbox.settings.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.settings.migratedGeneralSettingsManager
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What Chipbox users already have on disk migrates to SAGE's theme setting. The key and values are
 * spelled out because they are stored data; SAGE tests the migration's other rules.
 */
class MigratedGeneralSettingsManagerTest {
    @Test
    fun `every theme Chipbox stored under its old key carries over`() = runTest {
        val stored = mapOf("LIGHT" to ThemeMode.LIGHT, "DARK" to ThemeMode.DARK, "SYSTEM" to ThemeMode.SYSTEM)
        stored.forEach { (value, mode) ->
            val storage = FakeStorage(mapOf("setting.theme.mode" to value))
            val manager = migratedGeneralSettingsManager(storage, RealChipboxSettingsManager.KEY_LEGACY_THEME_MODE)

            assertEquals(mode, manager.getThemeMode().first(), value)
            assertEquals(value, storage.raw("setting.general.theme"), value)
        }
    }
}
