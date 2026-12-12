package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class InstallIdStoreTest {
    @Test
    fun `the first read creates an id and stores it under its key`() = runTest {
        val storage = FakeStorage()

        val id = InstallIdStore(storage).installId()

        assertTrue(UUID_TEXT.matches(id), "not a UUID: $id")
        assertEquals(id, storage.raw("telemetry.install_id"))
    }

    @Test
    fun `later reads and later launches reuse the stored id`() = runTest {
        val storage = FakeStorage()
        val first = InstallIdStore(storage).installId()

        val sameLaunch = InstallIdStore(storage).installId()
        val nextLaunch = InstallIdStore(storage).installId()

        assertEquals(first, sameLaunch)
        assertEquals(first, nextLaunch)
    }

    @Test
    fun `an id already on disk is kept`() = runTest {
        val storage = FakeStorage(mapOf("telemetry.install_id" to "0b8f6f0e-1c39-4f39-9d49-5b5a1b9e2c11"))

        assertEquals("0b8f6f0e-1c39-4f39-9d49-5b5a1b9e2c11", InstallIdStore(storage).installId())
    }

    @Test
    fun `cleared data means a new id`() = runTest {
        val before = InstallIdStore(FakeStorage()).installId()
        val after = InstallIdStore(FakeStorage()).installId()

        assertNotEquals(before, after)
    }

    private companion object {
        val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
