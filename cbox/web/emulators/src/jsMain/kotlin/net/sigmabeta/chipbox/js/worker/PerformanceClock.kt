package net.sigmabeta.chipbox.js.worker

/**
 * Monotonic milliseconds from the JS performance clock. Public because the emulator worker
 * (`:apps:js-worker`) is a separate module from the page-side code here.
 */
fun performanceNow(): Double = js("performance.now()").unsafeCast<Double>()
