package net.sigmabeta.chipbox

import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

/**
 * Delivers the connected controller from [future] to [onConnected], or a failed connection to
 * [onFailure]. A future cancelled because the Activity stopped before it connected is expected
 * (releaseFuture cancels an unfinished future) and ignored.
 */
internal fun <T> deliverController(
    future: ListenableFuture<T>,
    onConnected: (T) -> Unit,
    onFailure: (Throwable) -> Unit,
) {
    val controller: T? = try {
        future.get()
    } catch (_: CancellationException) {
        null
    } catch (e: ExecutionException) {
        onFailure(e.cause ?: e)
        null
    } catch (e: InterruptedException) {
        onFailure(e)
        null
    }
    if (controller != null) onConnected(controller)
}
