package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.sage.analytics.http.TRUNCATION_MARKER
import net.sigmabeta.sage.analytics.http.capLength
import net.sigmabeta.sage.analytics.http.redactPaths

/**
 * Redacts the free text of `crash` and `error` **Events** before they are recorded: what a crash
 * report or a logged error says about the user's files, accounts or network never leaves the
 * device.
 *
 * Every text goes through [text]: SAGE's `redactPaths` (Unix, `~/` and drive-letter Windows paths
 * become their file name; any `scheme://` URL becomes `scheme://…/last-segment`; IP and MAC
 * addresses become `…`), plus what chipbox adds: Windows network paths (`\\host\share\a.spc`)
 * become their file name, email addresses become `…`, and a URL followed by `:line:column` (a
 * browser stack frame) keeps that suffix after its last segment.
 *
 * The caps: a [message] at [MAX_MESSAGE_LENGTH], each of the newest [MAX_RECENT_ERRORS]
 * [recentErrors] at [MAX_RECENT_ERROR_LENGTH], a [stack] at [MAX_STACK_LENGTH], cut at a line
 * boundary. Only a bounded window of each text is scanned, so a huge input costs bounded time.
 */
object TelemetryRedaction {
    /** The longest crash or error message sent. */
    const val MAX_MESSAGE_LENGTH = 1_024

    /** The longest single recent-error line sent with a crash. */
    const val MAX_RECENT_ERROR_LENGTH = 256

    /** How many recent-error lines a crash carries, newest kept. */
    const val MAX_RECENT_ERRORS = 16

    /**
     * The longest stack sent. SAGE's reporter sets no attribute size of its own; this keeps a crash
     * record to a few KiB (about a hundred frames) in the bounded queue and the request.
     */
    const val MAX_STACK_LENGTH = 8_192

    /** A crash's or an error's message: redacted, at most [MAX_MESSAGE_LENGTH] long. */
    fun message(text: String): String = text(text, MAX_MESSAGE_LENGTH)

    /** The newest [MAX_RECENT_ERRORS] of [errors] (oldest first), each redacted and capped. */
    fun recentErrors(errors: List<String>): List<String> =
        errors.takeLast(MAX_RECENT_ERRORS).map { text(it, MAX_RECENT_ERROR_LENGTH) }

    /**
     * A stack trace: JVM frame lines (`at pkg.Class.method(File.kt:42)`) are kept as they are,
     * every other line (the exception messages, `Caused by:`, browser frames) is redacted, and the
     * whole is cut after the last line that fits in [MAX_STACK_LENGTH], ending with a `…` line.
     */
    fun stack(text: String): String {
        val lines = capLength(text, MAX_STACK_LENGTH * WINDOW_FACTOR).lines()
            .map { line -> if (JVM_FRAME.matches(line)) line else redactText(line) }
        val kept = StringBuilder()
        for (line in lines) {
            val separator = if (kept.isEmpty()) 0 else 1
            if (kept.length + separator + line.length > MAX_STACK_LENGTH - TRUNCATED_LINE.length) {
                return if (kept.isEmpty()) capLength(line, MAX_STACK_LENGTH) else kept.append(TRUNCATED_LINE).toString()
            }
            if (separator == 1) kept.append('\n')
            kept.append(line)
        }
        return kept.toString()
    }

    /** [text] redacted and capped at [max]; only the first 8 × [max] characters are scanned. */
    fun text(text: String, max: Int): String = capLength(redactText(capLength(text, max * WINDOW_FACTOR)), max)

    private fun redactText(text: String): String {
        val out = StringBuilder()
        var start = 0
        // A URL with a `:line:column` suffix is reduced on its own, so the suffix survives.
        for (match in URL_WITH_POSITION.findAll(text)) {
            out.append(redactPlain(text.substring(start, match.range.first)))
            out.append(redactPaths(match.groupValues[1])).append(match.groupValues[2])
            start = match.range.last + 1
        }
        out.append(redactPlain(text.substring(start)))
        return out.toString()
    }

    private fun redactPlain(text: String): String =
        redactPaths(text.replace(EMAIL, ELIDED)).replace(WINDOWS_NETWORK_PATH) { basename(it.value) }

    private fun basename(path: String): String {
        val trimmed = path.trimEnd('\\', '/')
        return trimmed.substring(trimmed.lastIndexOfAny(charArrayOf('\\', '/')) + 1)
    }

    private const val ELIDED = "…"
    private const val WINDOW_FACTOR = 8
    private const val TRUNCATED_LINE = "\n$TRUNCATION_MARKER"

    // `at pkg.Class.method(File.kt:42)`, `at java.base/java.lang.Thread.run(Thread.java:1583)`,
    // `at x.Y.z(Native Method)`: no spaces before the parenthesis, so a browser frame never matches.
    private val JVM_FRAME = Regex("""^\s*at [^\s(]+\([^()]*\)\s*$""")

    // `local@domain.tld`, not inside a longer word. A browser frame's `fn@https://…` has no dot
    // after `https`, so it survives.
    private val EMAIL = Regex("""(?<![\w.+%-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")

    // `\\host\share\…`, not inside a longer path.
    private val WINDOWS_NETWORK_PATH = Regex("""(?<![\w\\/])\\\\[^\s\\/"'<>|?*]+(?:\\[^\s\\/"'<>|?*]*)+""")

    // A URL ending in `:line` or `:line:column`, followed by the end, a space, a quote or a bracket.
    private val URL_WITH_POSITION =
        Regex("""(?<![A-Za-z0-9+.-])([A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>()\[\]{}|^`]*?)((?::\d+){1,2})(?=$|[\s"')\]])""")
}
