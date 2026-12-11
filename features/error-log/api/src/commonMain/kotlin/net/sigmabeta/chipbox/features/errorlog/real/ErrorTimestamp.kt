package net.sigmabeta.chipbox.features.errorlog.real

import kotlinx.datetime.TimeZone
import net.sigmabeta.sage.time.TimestampFormats
import net.sigmabeta.sage.time.formatTimestamp

/**
 * Wall-clock time of day (e.g. "14:23:01") for an in-session error. Common code, so every target
 * (the browser included) prints the same layout.
 */
internal fun formatErrorTimestamp(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String =
    formatTimestamp(epochMs, zone, TimestampFormats.TimeSeconds)
