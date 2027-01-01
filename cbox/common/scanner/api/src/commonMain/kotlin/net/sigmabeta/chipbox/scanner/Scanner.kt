package net.sigmabeta.chipbox.scanner

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.scanner.state.isChange
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.logging.Hatchet
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalAtomicApi::class)
abstract class Scanner(
    dispatcher: CoroutineDispatcher,
    private val hatchet: Hatchet = BluntHatchet(),
) {
    /**
     * Version of the scanner's reading/aggregation logic. Bump it whenever a change alters the
     * tracks a scan persists (tag merging, m3u overlays, length/fade defaults, chain resolution,
     * format dispatch, …) so tracks written by an older scan are re-read. Stored on each
     * persisted track and compared against the current code in the folder-skip check.
     */
    open val version: Int = INITIAL_VERSION

    abstract suspend fun CoroutineScope.scan()

    /**
     * Asks for a scan of the whole library, and returns at once. Only one scan runs at a time: a
     * request during one runs another afterwards, since the running scan may not know of a folder
     * just added. That one reads the library when it starts, so any further request before then is
     * met by it too.
     */
    fun startScan() {
        if (!scanIsWaiting.compareAndSet(expectedValue = false, newValue = true)) return
        scannerScope.launch {
            oneScan.withLock {
                // Before the scan reads the library: a request from here on may be about something
                // it misses.
                scanIsWaiting.store(false)
                beginScan()
                runScan()
            }
        }
    }

    private suspend fun runScan() {
        try {
            // The scope ends only once everything the scan launched has, so nothing is left to mix
            // with the next scan.
            coroutineScope { scan() }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            // A scan must always end in a terminal state: consumers block on
            // state().first { it is Complete || Failed }, so a failure that escapes scan()
            // without one hangs every consumer forever. Catch Throwable (not just Exception) so
            // an Error from a reader or the dispatcher surfaces as Failed instead of wedging
            // the UI/CLI.
            hatchet.e("Scan error. ${error.stackTraceToString()}")
            emitState(ScannerState.Failed(error.message ?: error::class.simpleName ?: "unknown error"))
        }
    }

    fun clearScan() {
        scannerScope.launch {
            emitEvent(ScannerEvent.Unknown)
            emitState(ScannerState.Idle)
        }
    }

    fun state(): Flow<ScannerState> = stateChannel
        .map { it.value }
        .onStart { emit(currentState) }

    fun scanEvents(): Flow<ScannerEvent> = eventChannel
        .map { it.value }
        .onStart { emit(lastEvent) }

    /**
     * [state], with the scan each state is from. It is all that tells two scans apart, as a short one may be over
     * before a collector has seen it run. A new collector gets the current state at once.
     */
    fun statesByScan(): Flow<InScan<ScannerState>> = stateChannel
        .onStart { if (stateChannel.replayCache.isEmpty()) emit(InScan(scanId, currentState)) }

    /**
     * [scanEvents], with the scan each event is from. A new collector gets the last event once; [scanEvents] gives it
     * twice, which would list a changed game twice.
     */
    fun eventsByScan(): Flow<InScan<ScannerEvent>> = eventChannel.asSharedFlow()

    /**
     * Every game the latest scan has added, updated or removed so far, oldest first. Unlike [eventsByScan] it loses
     * nothing: a collector that starts late, or can't keep up, still gets them all.
     */
    fun changesByScan(): StateFlow<InScan<PersistentList<ScannerEvent>>> = changes.asStateFlow()

    // Written only under [oneScan], or by a test fake; read by whatever emits.
    @Volatile
    private var scanId = 0L

    private var currentState: ScannerState = ScannerState.Unknown
    private var lastEvent: ScannerEvent = ScannerEvent.Unknown

    private val changes = MutableStateFlow(InScan(scanId, persistentListOf<ScannerEvent>()))

    private val scannerScope = CoroutineScope(dispatcher)

    private val oneScan = Mutex()

    /** Whether a scan has been asked for that hasn't started yet. */
    private val scanIsWaiting = AtomicBoolean(false)

    private val eventChannel = MutableSharedFlow<InScan<ScannerEvent>>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val stateChannel = MutableSharedFlow<InScan<ScannerState>>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /**
     * Live subscriber counts on the state / event streams, for a test fake to re-publish. A UI-test
     * harness can wait on these until a reactive consumer (e.g. the Home scan-status card) is
     * actually collecting before it drives events: the streams are `replay = 1` / `DROP_OLDEST` and
     * `onStart`-replay only the *last* event, so anything emitted before the collector subscribes is
     * unrecoverable (a folder heartbeat emitted just before a file one is gone for good).
     */
    protected val stateSubscriptionCount: StateFlow<Int> get() = stateChannel.subscriptionCount
    protected val eventSubscriptionCount: StateFlow<Int> get() = eventChannel.subscriptionCount

    /** Moves on to the next scan's id. [startScan] does this itself; only a fake that plays a scan's part calls it. */
    protected fun beginScan() {
        scanId++
        changes.value = InScan(scanId, persistentListOf())
    }

    protected suspend fun emitState(state: ScannerState) {
        currentState = state
        stateChannel.emit(InScan(scanId, state))
    }

    protected suspend fun emitEvent(event: ScannerEvent) {
        lastEvent = event
        if (event.isChange()) changes.update { it.copy(value = it.value.adding(event)) }
        eventChannel.emit(InScan(scanId, event))
    }

    protected fun isFailedAlready() = currentState is ScannerState.Failed

    companion object {
        // 2: server-side RSN extraction rewrites archive tracks to extracted `.spc` paths. Bumping
        // the scanner version forces every existing folder to be re-read once on upgrade (the
        // persisted rows written before extraction are extension `rsn`, so a reader-only bump
        // would not be enough to convert a row that later becomes `spc`). Future changes to
        // extraction naming/layout need another bump (or a dedicated stored extraction version).
        const val INITIAL_VERSION = 2
    }
}
