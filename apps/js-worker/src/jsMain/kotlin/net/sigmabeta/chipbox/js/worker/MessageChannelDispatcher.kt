package net.sigmabeta.chipbox.js.worker

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import org.w3c.dom.MessageChannel

/**
 * A [CoroutineDispatcher] for a dedicated worker that runs each dispatched block in its own task,
 * scheduled through a [MessageChannel].
 *
 * kotlinx-coroutines' default dispatcher in a worker (no `window`) schedules through `setTimeout`,
 * which browsers clamp to 4 ms once timers nest; a render loop that yields after every chunk would
 * then lose 4 ms per chunk. A message to one's own channel is not clamped, and because each block
 * is a task of its own, a `yield()` lets the worker's incoming messages (credit, close) run.
 */
class MessageChannelDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()

    private val channel = MessageChannel().also { channel ->
        channel.port1.onmessage = { queue.removeFirstOrNull()?.run() }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
        channel.port2.postMessage(null)
    }
}
