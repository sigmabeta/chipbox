package net.sigmabeta.chipbox.player.common

/**
 * Schedules [block] on the JS event loop after [ms] milliseconds, through `globalThis.setTimeout`
 * so it works in a page, in a worker and under Node. Returns a handle for [clearTimeoutOnEventLoop].
 */
fun setTimeoutOnEventLoop(ms: Int, block: () -> Unit): Any? =
    js("globalThis.setTimeout(block, ms)").unsafeCast<Any?>()

/** Cancels a timer scheduled by [setTimeoutOnEventLoop]. */
fun clearTimeoutOnEventLoop(handle: Any?) {
    js("globalThis.clearTimeout(handle)")
}
