package net.sigmabeta.chipbox.telemetry.real

import kotlinx.browser.window
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.sage.logging.Hatchet
import org.w3c.dom.events.EventTarget

/**
 * Turns the page's uncaught errors (`error`) and unhandled promise rejections (`unhandledrejection`)
 * into crash Events through [crashes]: the error's name, its stack's frames and the tags of [hatchet]'s
 * recent errors ([browserCrash]), never a message. Code can throw any value; nothing is read from one
 * that isn't an `Error`. The listeners only observe: the browser still logs the error.
 */
fun installBrowserCrashListeners(crashes: PendingCrashes, hatchet: Hatchet) =
    installCrashListeners(window, crashes, hatchet)

internal fun installCrashListeners(target: EventTarget, crashes: PendingCrashes, hatchet: Hatchet) {
    target.addEventListener("error", { event ->
        crashes.record(crashOf(event.asDynamic().error, rejection = false, hatchet))
    })
    target.addEventListener("unhandledrejection", { event ->
        crashes.record(crashOf(event.asDynamic().reason, rejection = true, hatchet))
    })
}

private fun crashOf(thrown: dynamic, rejection: Boolean, hatchet: Hatchet): TelemetryCrash {
    // Kotlin/JS's Throwable is the JavaScript Error, so this is `thrown instanceof Error`.
    val error = thrown as? Throwable
    return browserCrash(
        name = error?.stringProperty("name"),
        message = error?.stringProperty("message"),
        stack = error?.stringProperty("stack"),
        rejection = rejection,
        recentErrors = hatchet.recentErrors,
    )
}

/** This error's [key] when it is a string; code can set it to any value. */
private fun Throwable.stringProperty(key: String): String? = asDynamic()[key] as? String
