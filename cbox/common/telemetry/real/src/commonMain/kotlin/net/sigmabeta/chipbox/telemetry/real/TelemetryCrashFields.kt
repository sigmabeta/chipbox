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
 * A message can hold any text, a line that looks like a frame included. So a stack is best built from the
 * exception itself ([stack]); [printedStack] and [browserStack], which only have text, first take the
 * known message off the front and drop what doesn't look like a frame; each says what can still get through.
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

    /**
     * [lines] as one stack, cut after the last line that fits in [MAX_STACK_LENGTH]. The caller vouches
     * that no line holds text from a message: it built them from types and frames.
     */
    fun stack(lines: List<String>): String {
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

    /**
     * The stack of a JVM exception of which only the printed [text] is left: [exceptionClass], then the
     * lines shaped like a frame of named code in a source file. The types of its causes and suppressed
     * exceptions are lost, because a message can hold a line that looks just like theirs.
     *
     * A line that is a perfect copy of a frame is still kept if it comes from the message of a cause or a
     * suppressed exception, or from the exception's own when [text] doesn't start with
     * `exceptionClass: message`, as with an overridden `toString()` or `getLocalizedMessage()`.
     */
    fun printedStack(exceptionClass: String, message: String?, text: String): String {
        val type = exceptionClass(exceptionClass)
        val header = if (message == null) exceptionClass else "$exceptionClass: $message"
        return stack(listOf(type) + linesOf(text.removePrefix(header)).filter(JVM_FRAME::matches))
    }

    /**
     * A browser error's stack: frames only, each URL reduced to `scheme://…/script` (`https://…/chipbox.js:12:345`),
     * or to `scheme://…` if it is not a script's, such as the page's own: a page address can hold a search.
     *
     * - V8 prints `name: message` first. That is taken off, and [type] is the first line instead. If the
     *   stack doesn't start with the error's [message], where the message ends is unknown and nothing is kept.
     * - Firefox and Safari print frames only, so there is no first line.
     *
     * V8 prints the message the error was made with. If code has since cut lines off the end of [message],
     * they are still in [stack], and any that are perfect copies of a frame are kept.
     *
     * If the message was set only after that, V8 has printed the type alone. So the error's own [name] or a
     * built-in type right above V8's first frame is a header too. Text can only pass for one if the error
     * had no name when V8 printed it, its message was such a type and then a line starting with `    at `,
     * and the message has changed since; its lines that are perfect copies of a frame are then kept.
     */
    internal fun browserStack(type: String, name: String?, message: String?, stack: String): String {
        val frames = afterMessage(name.orEmpty(), message.orEmpty(), stack)
        return when {
            frames != null -> stack(listOf(type) + linesOf(frames).mapNotNull { frame(CHROME_FRAME, it) })
            isFramesOnly(stack) -> stack(linesOf(stack).mapNotNull { frame(FIREFOX_FRAME, it) })
            else -> ""
        }
    }

    /** What follows V8's header, or null if [stack] doesn't start with one that ends in [message]. */
    private fun afterMessage(name: String, message: String, stack: String): String? {
        // The error's name may have been set after V8 printed the stack, so accept any type there.
        val types = listOf(name, LEADING_TYPE.find(stack)?.value.orEmpty()).filter(String::isNotEmpty)
        val headers = if (message.isEmpty()) types else types.map { "$it: $message" } + message
        return headers.filter(stack::startsWith)
            .map { stack.substring(it.length) }
            .firstOrNull { it.isEmpty() || it.startsWith('\n') }
            ?: afterBareType(name, stack)
    }

    /** What follows a header that is only a type, printed before the error had its message. */
    private fun afterBareType(name: String, stack: String): String? =
        (BUILT_IN_ERRORS + name).filter(String::isNotEmpty)
            .firstOrNull { stack.startsWith(it + CHROME_AT) }
            ?.let(stack::removePrefix)

    // Firefox and Safari start with a frame: a function, which can have any name, then `@` and where it is.
    // V8 can too, if the message looks like one, but only V8 prints `    at`. A `: ` before the `@` is
    // V8's `name: message`.
    private fun isFramesOnly(stack: String): Boolean {
        val firstLine = stack.substringBefore('\n')
        val at = firstLine.indexOf('@')
        return at >= 0 && ": " !in firstLine.take(at) && FRAME_SOURCE.matchesAt(firstLine, at + 1) &&
            CHROME_AT !in stack
    }

    // Only a bounded part is scanned, so a huge stack costs bounded time.
    private fun linesOf(text: String): List<String> = text.take(MAX_STACK_LENGTH * WINDOW_FACTOR).lines()

    private fun frame(pattern: Regex, line: String): String? {
        val match = pattern.matchEntire(line) ?: return null
        val (prefix, url, position, suffix) = match.destructured
        return prefix + scriptUrl(url) + position + suffix
    }

    private fun scriptUrl(url: String): String {
        val reduced = redactPaths(url)
        return if (SCRIPT_URL.matches(reduced)) reduced else reduced.substringBefore("://") + "://$TRUNCATION_MARKER"
    }

    private const val MAX_NAME_LENGTH = 256
    private const val MAX_TAG_LENGTH = 64
    private const val WINDOW_FACTOR = 8
    private const val TRUNCATED_LINE = "\n$TRUNCATION_MARKER"
    private const val CHROME_AT = "\n    at "

    // A type name: dotted identifiers, such as `java.io.IOException`, `Outer$Inner` or `TypeError`.
    private const val TYPE = """[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*"""

    private val TYPE_PATTERN = Regex(TYPE)

    private val LEADING_TYPE = Regex("^$TYPE")

    private const val NAME = """[A-Za-z_$][\w$-]*"""

    // `\tat pkg.Class.method(File.kt:42)`, `\tat java.base/java.lang.Thread.run(Thread.java:1583)`,
    // `\tat x.Y.<init>(Native Method)`, `\tat x.Y.z(Unknown Source:3)`: identifiers only, and a source file.
    private val JVM_FRAME = Regex(
        """\t+at (?:[\w.@-]*/){0,2}$NAME(?:\.$NAME)*\.(?:$NAME|<init>|<clinit>)""" +
            """\((?:Native Method|Unknown Source|SourceFile|r8-map-id-\w+|[\w$-]+\.(?:kt|java))(?::\d+)?\)""",
    )

    // A script URL and its `:line` or `:line:column`.
    private const val URL = """([A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>()\[\]{}|^`]*?)((?::\d+){1,2})"""

    // What [redactPaths] leaves of a script's URL.
    private val SCRIPT_URL = Regex("""[A-Za-z][A-Za-z0-9+.-]*://…/[\w$.-]+\.(?:m?js|wasm)""")

    // V8: `    at fn (url:1:2)`, `    at new Foo (url:1:2)`, `    at Object.fn [as x] (url:1:2)` or
    // `    at url:1:2`. The function part is code-named: an optional `new`/`async`, one identifier,
    // an optional `[as x]`, and the space before the paren. Anything else (stray message text) fails
    // the match and drops the line.
    private const val CHROME_FUNCTION =
        """(?:(?:new |async )?[\w$.<>]+(?: \[as [\w$]+\])? \()?"""

    private val CHROME_FRAME = Regex("""^(\s*at $CHROME_FUNCTION)$URL(\)?)\s*$""")

    // SpiderMonkey and JavaScriptCore: `fn@url:1:2`, `fn/<@url:1:2`, `async fn@url:1:2`, `global code@url:1:2`,
    // and `@url:1:2` for a function without a name.
    private const val FIREFOX_FUNCTION = """(?:(?:global|module|eval) code|(?:async )?[\w$.<>/\[\]*-]*)@"""

    private val FIREFOX_FRAME = Regex("""^(\s*$FIREFOX_FUNCTION)$URL()\s*$""")

    // Where a Firefox or Safari frame is: a URL, `[native code]`, `[wasm code]`, `wasm-function[12]`,
    // `skiko:wasm-function[12]` or nothing.
    private val FRAME_SOURCE =
        Regex("""\[(?:native|wasm) code\]|wasm-function\[|[A-Za-z][A-Za-z0-9+.-]*:|$""")

    // The types V8 itself throws.
    private val BUILT_IN_ERRORS = listOf(
        "Error", "AggregateError", "EvalError", "RangeError", "ReferenceError", "SyntaxError", "TypeError",
        "URIError", "CompileError", "LinkError", "RuntimeError",
    )
}
