package net.sigmabeta.chipbox.crash.real

import net.sigmabeta.chipbox.telemetry.real.TelemetryCrashFields
import java.util.Collections
import java.util.IdentityHashMap

/**
 * [throwable]'s stack laid out as `printStackTrace` does, with its causes and suppressed exceptions, but
 * built from class names and frames, so that no message can be in it. As long as `TelemetryCrashFields`
 * allows. Never throws: an exception whose own getters fail gives what was read before that.
 */
internal fun structuralStack(throwable: Throwable): String {
    val stack = StructuralStack()
    runCatching { stack.add(throwable, indent = "", label = "", enclosing = emptyArray()) }.getOrDefault(Unit)
    return TelemetryCrashFields.stack(stack.lines)
}

private class StructuralStack {
    val lines = mutableListOf<String>()
    private var length = 0
    private val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())

    // Past the limit the rest would be cut anyway, so an endless chain of causes ends here.
    private val isFull get() = length > TelemetryCrashFields.MAX_STACK_LENGTH

    fun add(throwable: Throwable, indent: String, label: String, enclosing: Array<StackTraceElement>) {
        var current: Throwable? = throwable
        var currentLabel = label
        var outer = enclosing
        while (current != null && !isFull && seen.add(current)) {
            addLine(indent + currentLabel + TelemetryCrashFields.exceptionClass(current.javaClass.name))
            val frames = current.stackTrace
            addFrames(frames, indent, framesInCommon(frames, outer))
            current.suppressed.forEach { add(it, "$indent\t", "Suppressed: ", frames) }
            outer = frames
            currentLabel = "Caused by: "
            current = current.cause
        }
    }

    private fun addFrames(frames: Array<StackTraceElement>, indent: String, inCommon: Int) {
        for (index in 0 until frames.size - inCommon) {
            if (isFull) return
            // A library can put any text in a frame, as coroutines do for their boundary; it isn't code.
            frames[index].toString().takeIf(FRAME::matches)?.let { addLine("$indent\tat $it") }
        }
        if (inCommon > 0) addLine("$indent\t... $inCommon more")
    }

    private fun framesInCommon(frames: Array<StackTraceElement>, outer: Array<StackTraceElement>): Int {
        var count = 0
        while (count < minOf(frames.size, outer.size) &&
            frames[frames.lastIndex - count] == outer[outer.lastIndex - count]
        ) {
            count++
        }
        return count
    }

    private fun addLine(line: String) {
        lines += line
        length += line.length + 1
    }

    private companion object {
        val FRAME = Regex("""[\w$.<>/@+-]+\((?:Native Method|Unknown Source|[\w$.-]+)(?::\d+)?\)""")
    }
}
