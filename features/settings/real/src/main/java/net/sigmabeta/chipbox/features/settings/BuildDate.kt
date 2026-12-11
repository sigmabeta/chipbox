package net.sigmabeta.chipbox.features.settings

import java.time.ZoneId
import java.util.Locale
import net.sigmabeta.sage.time.formatLongDate as sageFormatLongDate

internal actual fun formatLongDate(epochMs: Long): String =
    sageFormatLongDate(epochMs, ZoneId.systemDefault(), Locale.getDefault())
