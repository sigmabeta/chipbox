package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.sage.analytics.http.TRUNCATION_MARKER
import net.sigmabeta.sage.analytics.http.capLength
import net.sigmabeta.sage.analytics.http.redactPaths

/**
 * Reduces what a crash says to the structural fields a `crash` **Event** may carry. No free text
 * leaves the device: an exception's message, a logged error's text and anything else that could
 * name the user's tracks or files is dropped, not redacted, because no redaction can reliably spot
 * a title.
 *
 * [stack] keeps only these lines, in order, and drops every other one:
 * - The first line's exception or error type, without its message (`pkg.SomeException: msg` →
 *   `pkg.SomeException`; a browser's `TypeError: msg` → `TypeError`).
 * - A `Caused by:` or `Suppressed:` line's type, without its message (`Caused by: X: msg` →
 *   `Caused by: X`).
 * - JVM frames (`at pkg.Class.method(File.kt:123)`, `at …(Native Method)`, `at …(Unknown Source)`)
 *   and `... N more`, unchanged.
 * - Browser frames, `fn@url:line:col` or `at fn (url:line:col)`, with the URL reduced to
 *   `scheme://…/last-segment` (`https://…/chipbox.js:12:345`).
 *
 * The result is cut after the last line that fits in [MAX_STACK_LENGTH]. Only a bounded window of
 * the input is scanned, so a huge stack costs bounded time.
 */
object TelemetryCrashFields {
    /**
     * The longest stack sent. SAGE's reporter sets no attribute size of its own; this keeps a crash
     * record to a few KiB (about a hundred frames) in the bounded queue and the request.
     */
    const val MAX_STACK_LENGTH = 8_192

    /** How many recent-error tags a crash carries, newest kept. */
    const val MAX_RECENT_ERRORS = 16

    /** A thread name, capped. Thread names are set by code, not by the user. */
    fun name(text: String): String = capLength(text, MAX_NAME_LENGTH)

    /** An exception type: a [TYPE] name, capped; any other text is `unknown`, so no message rides along. */
    fun exceptionClass(text: String): String =
        text.takeIf(TYPE_PATTERN::matches)?.let { capLength(it, MAX_NAME_LENGTH) }
            ?: TelemetryErrorForwarder.UNKNOWN_OPERATION

    /** The newest [MAX_RECENT_ERRORS] logger tags (oldest first), each capped; a blank one is `unknown`. */
    fun recentErrors(tags: List<String>): List<String> =
        tags.takeLast(MAX_RECENT_ERRORS).map { tag ->
            tag.takeIf(String::isNotBlank)?.let { capLength(it, MAX_TAG_LENGTH) }
                ?: TelemetryErrorForwarder.UNKNOWN_OPERATION
        }

    /** [text]'s structural lines only, as described above, at most [MAX_STACK_LENGTH] long. */
    fun stack(text: String): String {
        val lines = text.take(MAX_STACK_LENGTH * WINDOW_FACTOR).lines()
        val structural = lines.mapIndexedNotNull { index, line -> structuralLine(line, first = index == 0) }
        return capAtLine(structural)
    }

    /**
     * [lines] as one stack, cut after the last line that fits in [MAX_STACK_LENGTH]. The caller vouches
     * that no line holds text from a message: it built them from types and frames.
     */
    fun stack(lines: List<String>): String = capAtLine(lines)

    /**
     * The stack of a JVM exception of which only the printed [text] is left: [exceptionClass], then the
     * lines shaped like a frame of named code in a source file. The types of its causes and suppressed
     * exceptions are lost, because a message can hold a line that looks just like theirs.
     */
    fun printedStack(exceptionClass: String, message: String?, text: String): String {
        val type = exceptionClass(exceptionClass)
        val header = if (message == null) exceptionClass else "$exceptionClass: $message"
        return stack(listOf(type) + linesOf(text.removePrefix(header)).filter(PRINTED_FRAME::matches))
    }

    // Only a bounded part is scanned, so a huge stack costs bounded time.
    private fun linesOf(text: String): List<String> = text.take(MAX_STACK_LENGTH * WINDOW_FACTOR).lines()

    private fun structuralLine(line: String, first: Boolean): String? = when {
        JVM_FRAME.matches(line) || JVM_MORE.matches(line) -> line
        else -> browserFrame(line) ?: header(line, first)
    }

    private fun header(line: String, first: Boolean): String? {
        val match = CHAINED_HEADER.matchEntire(line) ?: FIRST_HEADER.matchEntire(line)?.takeIf { first }
        return match?.let { it.groupValues[1] + it.groupValues[2] }
    }

    private fun browserFrame(line: String): String? {
        val match = CHROME_FRAME.matchEntire(line) ?: FIREFOX_FRAME.matchEntire(line) ?: return null
        val (prefix, url, position, suffix) = match.destructured
        return prefix + redactPaths(url) + position + suffix
    }

    private fun capAtLine(lines: List<String>): String {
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

    private const val MAX_NAME_LENGTH = 256
    private const val MAX_TAG_LENGTH = 64
    private const val WINDOW_FACTOR = 8
    private const val TRUNCATED_LINE = "\n$TRUNCATION_MARKER"

    // A type name: dotted identifiers, such as `java.io.IOException`, `Outer$Inner` or `TypeError`.
    private const val TYPE = """[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*"""

    private val TYPE_PATTERN = Regex(TYPE)

    // The first line: `Type` or `Type: message`.
    private val FIRST_HEADER = Regex("""^(\s*)($TYPE)(?::.*)?$""")

    // `Caused by: Type: message` or `Suppressed: Type: message`, possibly indented.
    private val CHAINED_HEADER = Regex("""^(\s*(?:Caused by|Suppressed): )($TYPE)(?::.*)?$""")

    // `at pkg.Class.method(File.kt:42)`, `at java.base/java.lang.Thread.run(Thread.java:1583)`,
    // `at x.Y.z(Native Method)`, `at x.Y.z(Unknown Source:3)`: the parenthesis holds only a file
    // name and line, so no message text can ride along.
    private val JVM_FRAME =
        Regex("""^\s*at [^\s()]+\((?:Native Method|Unknown Source|[\w$.-]+)(?::\d+)?\)\s*$""")

    private const val NAME = """[A-Za-z_$][\w$-]*"""

    // `\tat pkg.Class.method(File.kt:42)`, `\tat java.base/java.lang.Thread.run(Thread.java:1583)`,
    // `\tat x.Y.<init>(Native Method)`, `\tat x.Y.z(Unknown Source:3)`: identifiers only, and a source file.
    private val PRINTED_FRAME = Regex(
        """\t+at (?:[\w.@-]*/){0,2}$NAME(?:\.$NAME)*\.(?:$NAME|<init>|<clinit>)""" +
            """\((?:Native Method|Unknown Source|SourceFile|r8-map-id-\w+|[\w$-]+\.(?:kt|java))(?::\d+)?\)""",
    )

    // `... 3 more`
    private val JVM_MORE = Regex("""^\s*\.\.\. \d+ more\s*$""")

    // A script URL and its `:line` or `:line:column`.
    private const val URL = """([A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>()\[\]{}|^`]*?)((?::\d+){1,2})"""

    // V8: `    at fn (url:1:2)`, `    at new Foo (url:1:2)`, `    at Object.fn [as x] (url:1:2)` or
    // `    at url:1:2`. The function part is code-named: an optional `new`/`async`, one identifier,
    // an optional `[as x]`, and the space before the paren. Anything else (stray message text) fails
    // the match and drops the line.
    private const val CHROME_FUNCTION =
        """(?:(?:new |async )?[\w$.<>]+(?: \[as [\w$]+\])? \()?"""

    private val CHROME_FRAME = Regex("""^(\s*at $CHROME_FUNCTION)$URL(\)?)\s*$""")

    // SpiderMonkey / JavaScriptCore: `fn@url:1:2`, `fn/<@url:1:2`, `@url:1:2`.
    private val FIREFOX_FRAME = Regex("""^(\s*[\w$.<>/\[\]*-]*@)$URL()\s*$""")
}
