package net.sigmabeta.chipbox.telemetry

import kotlin.time.Instant

/**
 * A **Crash** to send as a `crash` Event: the exception's type, the thread it was thrown on, the
 * structural lines of its stack, and the logger tags (the `operation`s) of the recent errors.
 *
 * [timestamp] is when the crash happened; null means the Event is sent at the crash's own time.
 *
 * There is deliberately no message: an exception's or a logged error's text can name the user's
 * tracks and files, which no redaction can reliably spot. The caller passes a stack already reduced
 * to its frames and exception types, and tags, never the errors' messages.
 */
data class TelemetryCrash(
    val exceptionClass: String,
    val thread: String,
    val stack: String,
    val recentErrors: List<String>,
    val timestamp: Instant? = null,
)
