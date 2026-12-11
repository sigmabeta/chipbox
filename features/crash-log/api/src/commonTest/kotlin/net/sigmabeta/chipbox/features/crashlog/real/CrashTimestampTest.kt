package net.sigmabeta.chipbox.features.crashlog.real

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CrashTimestampTest {
    @Test
    fun `formats date and time in the given zone`() {
        // 2026-06-07 14:23:01 UTC
        assertEquals("2026-06-07 14:23:01", formatCrashTimestamp(1_780_842_181_000L, TimeZone.UTC))
    }

    @Test
    fun `never falls back to the raw epoch string`() {
        val epochMs = 1_780_842_181_000L
        assertNotEquals(epochMs.toString(), formatCrashTimestamp(epochMs, TimeZone.UTC))
    }

    @Test
    fun `zero is 1970 not unknown`() {
        assertEquals("1970-01-01 00:00:00", formatCrashTimestamp(0L, TimeZone.UTC))
    }
}
