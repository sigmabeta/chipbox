package net.sigmabeta.chipbox.telemetry.fake

/**
 * What a chipbox from before SAGE's shared Telemetry left on disk and sent, captured by running that code. An app that
 * replaces it must read every file, so never regenerate these: today's code can't write them as that code did.
 */
object OldInstall {
    /** The Install id in [settings]. */
    const val INSTALL_ID = "674b71e8-bf71-4042-bbb6-cc8ced9d8a61"

    /** The Install id on the Events in [queue]: they were captured in a run of their own. */
    const val QUEUE_INSTALL_ID = "48184912-6cb9-4a81-af1e-2a4f074f7508"

    /** The time of [crash]. Both settings files say that everything up to it has been reported. */
    const val CRASH_TIME_MS = 1_766_000_000_000L

    /** The crash's message, the message of its cause and an error logged before it. They must never be sent. */
    val crashTexts = listOf("Secret Title broke", "/music/Secret/01.spc", "Could not read Secret Title")

    /** The desktop settings file of a user who never touched the Privacy switch. */
    val settings: String get() = read("settings-on.properties")

    /** The same, from a user who turned the Privacy switch off. */
    val optedOutSettings: String get() = read("settings-opted-out.properties")

    /** Events waiting to be sent, as `telemetry/queue.jsonl`. */
    val queue: String get() = read("queue.jsonl")

    /** The body of every request of one launch, in order. */
    val requests: List<String> get() = read("requests.jsonl").trim().lines()

    /** A report that belongs in `crashes/crash-<timestampMs>.json`. */
    fun crash(timestampMs: Long = CRASH_TIME_MS): String =
        read("crash.json").replace("$CRASH_TIME_MS", "$timestampMs")

    /** The same report from a still older build, which didn't write `structuralStack`. */
    fun crashWithoutStructuralStack(timestampMs: Long = CRASH_TIME_MS): String =
        crash(timestampMs).replace(Regex(""",\s*"structuralStack": ".*""""), "")

    private fun read(name: String): String =
        checkNotNull(javaClass.getResource("/old-install/$name")) { "No $name" }.readText()
}
