package net.sigmabeta.chipbox.features.settings

/**
 * Ends the process with an uncaught exception, for the debug section's crash-telemetry check. A
 * seam so a test can see it fire without killing its own runtime.
 */
fun interface CrashTrigger {
    fun crash()
}

/**
 * The real trigger: throws on a fresh background thread, so the exception reaches the process-wide
 * uncaught handler (and the crash reporter) whatever dispatcher the click ran on.
 */
internal expect val BackgroundCrashTrigger: CrashTrigger

internal const val FORCED_CRASH_MESSAGE = "Test crash from the debug section"
