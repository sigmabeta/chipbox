package net.sigmabeta.chipbox.debug.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The one-time developer-options migration and the host-level visibility gate. */
class MigratedDebugSettingsManagerTest {
    @Test
    fun `a missing legacy and new key leaves the new key unset and reads off`() = runTest {
        val storage = FakeStorage()
        val manager = migratedDebugSettingsManager(storage)

        assertFalse(manager.getShouldShowDebug().first())
        assertNull(storage.raw(SAGE_DEBUG_VISIBLE_KEY))
    }

    @Test
    fun `a stored legacy flag copies once to the new key`() = runTest {
        listOf("true" to true, "false" to false).forEach { (stored, expected) ->
            val storage = FakeStorage(mapOf(LEGACY_DEBUG_VISIBLE_KEY to stored))
            val manager = migratedDebugSettingsManager(storage)

            assertEquals(expected, manager.getShouldShowDebug().first(), stored)
            assertEquals(stored, storage.raw(SAGE_DEBUG_VISIBLE_KEY), stored)
            assertEquals(stored, storage.raw(LEGACY_DEBUG_VISIBLE_KEY), "legacy key is left in place")
        }
    }

    @Test
    fun `a value on the new key wins over the legacy key`() = runTest {
        val storage = FakeStorage(
            mapOf(
                LEGACY_DEBUG_VISIBLE_KEY to "true",
                SAGE_DEBUG_VISIBLE_KEY to "false",
            ),
        )

        assertFalse(migratedDebugSettingsManager(storage).getShouldShowDebug().first())
        assertEquals("false", storage.raw(SAGE_DEBUG_VISIBLE_KEY))
    }

    @Test
    fun `an invalid legacy value is not copied`() = runTest {
        listOf("", "garbage", "TRUE", "False", "1").forEach { stored ->
            val storage = FakeStorage(mapOf(LEGACY_DEBUG_VISIBLE_KEY to stored))

            assertFalse(migratedDebugSettingsManager(storage).getShouldShowDebug().first(), "'$stored'")
            assertNull(storage.raw(SAGE_DEBUG_VISIBLE_KEY), "'$stored'")
        }
    }

    @Test
    fun `a hidden host always reads developer options off while the migration still runs`() = runTest {
        val storage = FakeStorage(mapOf(LEGACY_DEBUG_VISIBLE_KEY to "true"))
        val manager = migratedDebugSettingsManager(storage, developerOptionsVisible = false)

        assertFalse(manager.getShouldShowDebug().first())
        assertEquals("true", storage.raw(SAGE_DEBUG_VISIBLE_KEY))

        manager.setShouldShowDebug(true)
        assertFalse(manager.getShouldShowDebug().first())
        assertEquals("true", storage.raw(SAGE_DEBUG_VISIBLE_KEY))
    }

    @Test
    fun `a hidden host's list-item overlay stays off even when both stored flags are on`() = runTest {
        val storage = FakeStorage(
            mapOf(
                SAGE_DEBUG_VISIBLE_KEY to "true",
                "setting.debug.listitem.overlay" to "true",
            ),
        )
        val manager = migratedDebugSettingsManager(storage, developerOptionsVisible = false)

        assertFalse(manager.getShouldShowDebug().first())
        assertFalse(manager.getShouldShowListItemOverlay().first() && manager.getShouldShowDebug().first())
    }
}
