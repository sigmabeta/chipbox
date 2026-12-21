package net.sigmabeta.chipbox.settings.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The one-time theme migration from Chipbox's old key to SAGE's shared theme key. */
class MigratedGeneralSettingsManagerTest {
    @Test
    fun `a missing legacy and new key leaves the new key unset and reads the default`() = runTest {
        val storage = FakeStorage()
        val manager = migratedGeneralSettingsManager(storage)

        assertEquals(ThemeMode.DEFAULT, manager.getThemeMode().first())
        assertNull(storage.raw(SAGE_THEME_MODE_KEY))
    }

    @Test
    fun `a stored legacy theme copies once to the new key`() = runTest {
        ThemeMode.entries.forEach { mode ->
            val storage = FakeStorage(mapOf(LEGACY_THEME_MODE_KEY to mode.name))
            val manager = migratedGeneralSettingsManager(storage)

            assertEquals(mode, manager.getThemeMode().first(), mode.name)
            assertEquals(mode.name, storage.raw(SAGE_THEME_MODE_KEY), mode.name)
            assertEquals(mode.name, storage.raw(LEGACY_THEME_MODE_KEY), "legacy key is left in place")
        }
    }

    @Test
    fun `a value already on the new key wins over the legacy key`() = runTest {
        val storage = FakeStorage(
            mapOf(
                LEGACY_THEME_MODE_KEY to "DARK",
                SAGE_THEME_MODE_KEY to "LIGHT",
            ),
        )
        val manager = migratedGeneralSettingsManager(storage)

        assertEquals(ThemeMode.LIGHT, manager.getThemeMode().first())
        assertEquals("LIGHT", storage.raw(SAGE_THEME_MODE_KEY))
    }

    @Test
    fun `an invalid legacy value is not copied`() = runTest {
        listOf("", "garbage", "dark", "Dark", "1", " DARK").forEach { stored ->
            val storage = FakeStorage(mapOf(LEGACY_THEME_MODE_KEY to stored))
            val manager = migratedGeneralSettingsManager(storage)

            assertEquals(ThemeMode.DEFAULT, manager.getThemeMode().first(), "'$stored'")
            assertNull(storage.raw(SAGE_THEME_MODE_KEY), "'$stored'")
        }
    }

    @Test
    fun `writing the new key is seen by the flow and stops migration`() = runTest {
        val storage = FakeStorage(mapOf(LEGACY_THEME_MODE_KEY to "DARK"))
        val manager = migratedGeneralSettingsManager(storage)
        assertEquals(ThemeMode.DARK, manager.getThemeMode().first())

        manager.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, manager.getThemeMode().first())
        assertEquals("LIGHT", storage.raw(SAGE_THEME_MODE_KEY))
    }

    @Test
    fun `an invalid new key still wins over the legacy key`() = runTest {
        val storage = FakeStorage(
            mapOf(
                LEGACY_THEME_MODE_KEY to "DARK",
                SAGE_THEME_MODE_KEY to "BOGUS",
            ),
        )

        assertEquals(ThemeMode.DEFAULT, migratedGeneralSettingsManager(storage).getThemeMode().first())
        assertEquals("BOGUS", storage.raw(SAGE_THEME_MODE_KEY))
    }

    @Test
    fun `other general settings pass through untouched`() = runTest {
        val storage = FakeStorage(mapOf("setting.general.screen" to "false"))
        val manager = migratedGeneralSettingsManager(storage)

        assertEquals(false, manager.getKeepScreenOn().first())
        manager.setNeedsAutoMigrate(false)
        assertEquals("false", storage.raw("setting.general.automigrate"))
    }
}
