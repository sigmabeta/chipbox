package net.sigmabeta.chipbox.telemetry

/**
 * A **Crash** to send as a `crash` Event: the exception's type, the thread it was thrown on, its
 * message and stack, and the recent error lines the logger kept.
 *
 * The caller passes every field **already redacted**: paths reduced to file names, addresses
 * removed and long text capped. This type adds no redaction of its own.
 */
data class TelemetryCrash(
    val exceptionClass: String,
    val thread: String,
    val message: String,
    val stack: String,
    val recentErrors: List<String>,
)
