package net.sigmabeta.chipbox.features.settings

// The browser hides the debug section, so this is unreachable there; it still fails loudly.
internal actual val BackgroundCrashTrigger: CrashTrigger = CrashTrigger {
    throw IllegalStateException(FORCED_CRASH_MESSAGE)
}
