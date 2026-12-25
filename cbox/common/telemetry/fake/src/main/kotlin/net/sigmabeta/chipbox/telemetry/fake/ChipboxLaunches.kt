package net.sigmabeta.chipbox.telemetry.fake

import kotlinx.coroutines.cancel
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetryLaunch
import net.sigmabeta.chipbox.telemetry.startTelemetry
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.testing.TestCollector
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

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
        awaitQueueEmpty(queue)
        use()
        await(*texts, queue = queue)
        queue.awaitWithout("app_open")
    }
    return next().launched {
        await(*texts).also { queue.awaitWithout(*texts) }
    }
}

/**
 * Crashes a launch with [crash], then starts three more over the same files: one that can't reach the collector, one
 * that delivers the crash and one that must not send it again. Returns every body.
 *
 * [savedMarker] reads what the crash drain has stored under `StoredCrashes.MARKER_KEY`; it must be blank at first.
 */
fun <G : ChipboxTelemetryLaunch> TestCollector.bodiesAfterACrash(
    launch: (TelemetryEndpoint) -> G,
    queue: File,
    savedMarker: () -> String?,
    crash: Throwable,
): String {
    launch(endpoint).launched {
        // The first launch marks everything up to now as seen, so the crash must be later than that.
        val marker = awaitValue("a saved crash marker") { savedMarker()?.toLongOrNull() }
        awaitValue("a time after the marker") { System.currentTimeMillis().takeIf { it > marker } }
        checkNotNull(Thread.getDefaultUncaughtExceptionHandler()).uncaughtException(Thread.currentThread(), crash)
    }
    check(bodies.none { CRASH_EVENT in it }) { "The launch that crashed sent it: $bodies" }

    // The crash is recorded some time after app_open. Without a collector both wait in the queue, so the next launch
    // sends them at once and not a minute later.
    launch(unusedEndpoint()).launched {
        awaitValue("the crash in $queue") { Unit.takeIf { CRASH_EVENT in queue.textOrEmpty() } }
    }
    launch(endpoint).launched {
        await(CRASH_EVENT)
        queue.awaitWithout(CRASH_EVENT)
    }
    val delivered = bodies.size
    launch(endpoint).launched {
        awaitValue("the last launch's app_open") { Unit.takeIf { bodies.drop(delivered).any { "app_open" in it } } }
        Thread.sleep(SILENCE_MS)
        check(CRASH_EVENT !in queue.textOrEmpty()) { "The crash was recorded again" }
    }
    return bodies.joinToString("\n")
}

/** What a body holds for each `crash` Event. */
const val CRASH_EVENT = """"eventName":"crash""""

/** Starts [launch], lets [use] record Events in it and gives it time to send them. Returns what arrived. */
fun <G : ChipboxTelemetryLaunch> TestCollector.bodiesOfOneLaunch(launch: G, use: G.() -> Unit): List<String> =
    launch.launched {
        use()
        Thread.sleep(SILENCE_MS)
        bodies
    }

/**
 * Waits until sent Events, those with one of [texts], are out of this queue file. A launch that ends between the
 * collector's answer and this leaves them for the next one, which sends them again.
 */
private fun File.awaitWithout(vararg texts: String) {
    awaitValue("${texts.toList()} to leave $this") {
        val queued = textOrEmpty()
        Unit.takeIf { texts.none { it in queued } }
    }
}

/** Empty only when there is no file. */
private fun File.textOrEmpty(): String = if (exists()) readText() else ""

/** Polls [read] until it returns a value; one that fails, as while a file is being replaced, counts as none. */
private fun <T : Any> awaitValue(what: String, read: () -> T?): T {
    repeat(POLLS) {
        try {
            read()?.let { return it }
        } catch (_: IOException) {
            // Read it again.
        }
        Thread.sleep(POLL_MS)
    }
    throw AssertionError("Waited in vain for $what")
}

/** On a port nothing listens on. */
private fun unusedEndpoint(): TelemetryEndpoint {
    val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    return TelemetryEndpoint(url = "http://127.0.0.1:$port/v1/logs", token = "test-token")
}

/** Runs [block] in a started launch, then ends it and takes its crash handler down again. */
private fun <G : ChipboxTelemetryLaunch, R> G.launched(block: G.() -> R): R {
    val handler = Thread.getDefaultUncaughtExceptionHandler()
    // The app's handler calls the one before it, which must not end the test's process.
    Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
    startTelemetry()
    try {
        return block()
    } finally {
        appScope.cancel()
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }
}
