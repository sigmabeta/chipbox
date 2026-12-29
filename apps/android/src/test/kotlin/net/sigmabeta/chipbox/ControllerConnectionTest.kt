package net.sigmabeta.chipbox

import com.google.common.util.concurrent.Futures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ControllerConnectionTest {

    @Test
    fun `a future cancelled before it connects is ignored`() {
        val future = Futures.immediateCancelledFuture<String>()
        var connected: String? = null
        var failure: Throwable? = null

        deliverController(future, onConnected = { connected = it }, onFailure = { failure = it })

        assertNull(connected)
        assertNull(failure)
    }

    @Test
    fun `a real connection failure is reported`() {
        val cause = IllegalStateException("service unavailable")
        val future = Futures.immediateFailedFuture<String>(cause)
        var connected: String? = null
        var failure: Throwable? = null

        deliverController(future, onConnected = { connected = it }, onFailure = { failure = it })

        assertNull(connected)
        assertEquals(cause, failure)
    }

    @Test
    fun `a connected controller is delivered`() {
        val future = Futures.immediateFuture("controller")
        var connected: String? = null
        var failure: Throwable? = null

        deliverController(future, onConnected = { connected = it }, onFailure = { failure = it })

        assertEquals("controller", connected)
        assertNull(failure)
    }
}
