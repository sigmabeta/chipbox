package net.sigmabeta.chipbox.crash.real

import kotlinx.coroutines.flow.first
import net.sigmabeta.chipbox.crash.CrashReport
import net.sigmabeta.chipbox.crash.CrashReportStore
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.real.TelemetryCrashFields
import net.sigmabeta.sage.storage.common.Storage
import kotlin.time.Instant

/**
 * Sends the crashes the app recorded locally as `crash` **Events**, at the next launch (Android and
 * desktop: the crash handler writes synchronously and the process dies, so nothing is sent then).
 *
 * [drain] reads [store] and records, oldest first and reduced to structural fields
 * ([TelemetryCrashFields]: no message, no error text), each report
 * newer than the marker kept in [storage] under [MARKER_KEY], then moves the marker to the newest
 * report. The marker moves even while [consent] is off, so a crash from a time with Telemetry off is
 * never sent later. The first drain only sets the marker: crashes recorded before Telemetry existed
 * on this install stay on the device. The crash files are only read, never changed or deleted; the
 * crash-log screen keeps showing them.
 */
class CrashTelemetryDrain(
    private val store: CrashReportStore,
    private val storage: Storage,
    private val consent: TelemetryConsent,
    private val telemetry: ChipboxTelemetry,
) {
    /** Sends what is new since the last drain; call once per launch, off the main thread. */
    suspend fun drain() {
        val enabled = consent.enabled.first()
        val marker = storage.savedStringFlow(MARKER_KEY).first()?.toLongOrNull()
        val reports = store.list()
        val newest = reports.maxOfOrNull { it.timestampMs }

        if (marker != null && enabled) {
            reports.filter { it.timestampMs > marker }
                .sortedBy { it.timestampMs }
                .forEach { telemetry.recordCrash(it.toTelemetryCrash()) }
        }

        val through = maxOf(marker ?: 0L, newest ?: 0L)
        if (marker == null || through > marker) storage.saveString(MARKER_KEY, through.toString())
    }

    companion object {
        /** The newest crash timestamp (epoch ms) already handled. */
        const val MARKER_KEY = "telemetry.crash.reported_through_ms"
    }

    // The report's message and its recent errors' text stay in the file on disk; the Event takes
    // only the type, the thread, the stack's structural lines and the recent errors' tags. A file from
    // before structuralStack has printed text alone, in which a message can still hold a perfect frame.
    private fun CrashReport.toTelemetryCrash() = TelemetryCrash(
        exceptionClass = TelemetryCrashFields.exceptionClass(exceptionClass),
        thread = TelemetryCrashFields.name(threadName),
        stack = structuralStack ?: TelemetryCrashFields.printedStack(exceptionClass, message, stackTrace),
        recentErrors = TelemetryCrashFields.recentErrors(recentErrors.map { it.tag }),
        timestamp = Instant.fromEpochMilliseconds(timestampMs),
    )
}
