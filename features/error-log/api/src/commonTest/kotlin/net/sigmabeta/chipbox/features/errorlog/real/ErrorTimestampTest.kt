package net.sigmabeta.chipbox.features.errorlog.real

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ErrorTimestampTest {
    @Test
    fun `formats time of day in the given zone`() {
        assertEquals("14:23:01", formatErrorTimestamp(1_780_842_181_000L, TimeZone.UTC))
    }

    @Test
    fun `never falls back to the raw epoch string`() {
        val epochMs = 1_780_842_181_000L
        assertNotEquals(epochMs.toString(), formatErrorTimestamp(epochMs, TimeZone.UTC))
    }
}
