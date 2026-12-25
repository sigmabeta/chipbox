package net.sigmabeta.chipbox.features.settings

internal actual val BackgroundCrashTrigger: CrashTrigger = CrashTrigger {
    Thread(
        { throw IllegalStateException(FORCED_CRASH_MESSAGE) },
        "debug-forced-crash",
    ).start()
}
