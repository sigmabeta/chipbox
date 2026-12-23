package net.sigmabeta.chipbox.telemetry.fake

import kotlinx.coroutines.cancel
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetryLaunch
import net.sigmabeta.chipbox.telemetry.startTelemetry
import net.sigmabeta.sage.testing.TestCollector
import java.io.File

/** How long a launch that must send nothing gets to do it anyway. */
private const val SILENCE_MS = 1_000L

private const val POLL_MS = 20L
private const val POLLS = 1_500

/**
 * Starts [first], lets [use] record Events in it, ends it once [queue] holds all of [expected], then starts
 * [next] over the same files, as the user's next launch would. Returns every body once the collector has all
 * of [expected].
 */
fun <G : ChipboxTelemetryLaunch> TestCollector.bodiesOfTwoLaunches(
    first: G,
    next: () -> G,
    queue: File,
    expected: List<String>,
    use: G.() -> Unit,
): String {
    val texts = expected.toTypedArray()
    first.launched {
        await("app_open")
        use()
        await(*texts, queue = queue)
        queue.awaitWithout("app_open")
    }
    return next().launched { await(*texts) }
}

/** Starts [launch], lets [use] record Events in it and gives it time to send them. Returns what arrived. */
fun <G : ChipboxTelemetryLaunch> TestCollector.bodiesOfOneLaunch(launch: G, use: G.() -> Unit): List<String> =
    launch.launched {
        use()
        Thread.sleep(SILENCE_MS)
        bodies
    }

/**
 * Waits until a sent Event, one with [text], is out of this queue file. A launch that ends between the collector's
 * answer and this leaves the Events for the next one, which sends them again.
 */
private fun File.awaitWithout(text: String) {
    repeat(POLLS) {
        if (!exists() || text !in readText()) return
        Thread.sleep(POLL_MS)
    }
    throw AssertionError("$text is still in $this")
}

/** Runs [block] in a started launch, then ends it and takes its crash handler down again. */
private fun <G : ChipboxTelemetryLaunch, R> G.launched(block: G.() -> R): R {
    val handler = Thread.getDefaultUncaughtExceptionHandler()
    startTelemetry()
    try {
        return block()
    } finally {
        appScope.cancel()
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }
}
