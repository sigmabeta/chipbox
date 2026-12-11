package net.sigmabeta.chipbox.features.crashlog.real

import kotlinx.datetime.TimeZone
import net.sigmabeta.sage.time.TimestampFormats
import net.sigmabeta.sage.time.formatTimestamp

/**
 * Wall-clock date + time (e.g. "2026-06-07 14:23:01") for a persisted crash timestamp. Crashes
 * outlive the session that produced them, so — unlike the error log's time-of-day — the crash log
 * shows the date too. Common code, so every target (the browser included) prints the same layout.
 */
internal fun formatCrashTimestamp(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String =
    formatTimestamp(epochMs, zone, TimestampFormats.DateTimeSeconds)
