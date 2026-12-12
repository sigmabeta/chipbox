@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StorageTelemetryConsentTest {
    @Test
    fun `consent is on when nothing is stored`() = runTest {
        val consent = StorageTelemetryConsent(FakeStorage(), backgroundScope)

        assertTrue(consent.enabled.first())
        assertTrue(consent.isEnabled())
    }

    @Test
    fun `nothing is consented before the stored choice has been read`() = runTest {
        val consent = StorageTelemetryConsent(FakeStorage(), backgroundScope)

        assertFalse(consent.isEnabled())
        runCurrent()
        assertTrue(consent.isEnabled())
    }

    @Test
    fun `turning it off is stored under its key and holds on the next launch`() = runTest {
        val storage = FakeStorage()
        val consent = StorageTelemetryConsent(storage, backgroundScope)
        consent.enabled.first()

        consent.setEnabled(false)

        assertFalse(consent.isEnabled())
        assertEquals("false", storage.raw("setting.telemetry.enabled"))
        val nextLaunch = StorageTelemetryConsent(storage, backgroundScope)
        assertFalse(nextLaunch.enabled.first())
        assertFalse(nextLaunch.isEnabled())
    }

    @Test
    fun `turning it back on resumes`() = runTest {
        val storage = FakeStorage(mapOf("setting.telemetry.enabled" to "false"))
        val consent = StorageTelemetryConsent(storage, backgroundScope)
        assertFalse(consent.enabled.first())

        consent.setEnabled(true)

        assertTrue(consent.isEnabled())
        assertEquals("true", storage.raw("setting.telemetry.enabled"))
    }

    @Test
    fun `an unreadable stored value reads as on`() = runTest {
        val storage = FakeStorage(mapOf("setting.telemetry.enabled" to "nope"))
        val consent = StorageTelemetryConsent(storage, backgroundScope)

        assertTrue(consent.enabled.first())
    }
}
