package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class TelemetrySessionTest {
    @Test
    fun `a session keeps one id for its launch`() {
        val session = TelemetrySession()

        assertEquals(session.id, session.id)
    }

    @Test
    fun `two launches over the same storage share the Install id but not the Session id`() = runTest {
        val storage = FakeStorage()

        val firstInstall = InstallIdStore(storage).installId()
        val firstSession = TelemetrySession()
        val secondInstall = InstallIdStore(storage).installId()
        val secondSession = TelemetrySession()

        assertEquals(firstInstall, secondInstall)
        assertNotEquals(firstSession.id, secondSession.id)
        assertNotEquals(firstInstall, firstSession.id)
    }
}
