package net.sigmabeta.chipbox.server

import dev.zacsweers.metro.createGraphFactory
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.server.di.ServerChipboxGraph
import net.sigmabeta.sage.server.isLoopbackHost
import okio.Path.Companion.toOkioPath

/**
 * Boots the Metro graph, kicks off a background scan, and starts Ktor. The server starts serving
 * immediately — endpoints return whatever is in the DB *now*, which on first run is empty until
 * the scan finishes. RealScanner's folder-signature skip-unchanged optimization makes second-run
 * startup near-instant; blocking on first-run scan would be terrible UX. `/api/health` exposes the
 * live scan state so the browser can re-read the library when the scan completes.
 */
@Suppress("LongMethod")
fun main() {
    val config = ServerConfig.fromEnv()
    println("chipbox-server: starting on http://${config.bindHost}:${config.port}")
    println("chipbox-server: library = ${config.libraryDir.absolutePath}")
    println("chipbox-server: db      = ${config.dbPath.absolutePath}")
    println("chipbox-server: no authentication — use on loopback or a trusted LAN only.")
    // The v1 server has no authentication, so anything but loopback (the wildcard included) warns.
    // SAGE's check is textual: no DNS lookup, and a host name is treated as exposed.
    if (!isLoopbackHost(config.bindHost)) {
        System.err.println(
            "chipbox-server: WARNING: binding ${config.bindHost} exposes the library to every host " +
                "that can reach this port, with no authentication. Bind 127.0.0.1 (or put a reverse " +
                "proxy with auth in front) unless you trust the whole network.",
        )
    }

    val graph = createGraphFactory<ServerChipboxGraph.Factory>().create(
        dbPath = config.dbPath.absolutePath,
        workDir = config.workDir,
    )
    // Seed the configured library directory into the persisted locations list. Idempotent —
    // LocalFileContentSource dedups against `library-locations.txt`.
    graph.localFileContentSource.addLocation(config.libraryDir.toOkioPath())

    // The latest scanner state, not just a `scanning` boolean: `/api/health` reports the real
    // Idle/Scanning/Complete/Failed state with its counters so the browser can wait for the
    // startup scan and operators can see why a scan failed. The flow starts with the scanner's
    // current state, so this subscription also catches a scan that started before it attached.
    val scannerState = AtomicReference<ScannerState>(ScannerState.Unknown)
    graph.appScope.launch {
        graph.scanner.state().collect(scannerState::set)
    }
    graph.scanner.startScan()

    embeddedServer(Netty, port = config.port, host = config.bindHost) {
        configureChipboxServer(
            repository = graph.repository,
            contentSources = graph.contentSources,
            currentScannerState = { scannerState.get() },
            corsAllowedOrigins = config.corsAllowedOrigins,
        )
    }.start(wait = true)
}
