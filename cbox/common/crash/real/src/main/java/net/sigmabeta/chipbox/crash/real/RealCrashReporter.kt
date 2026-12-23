package net.sigmabeta.chipbox.crash.real

import net.sigmabeta.chipbox.crash.CrashReport
import net.sigmabeta.chipbox.crash.CrashReporter
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.atomicfiles.AtomicFiles
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.logging.HatchetError
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json

/**
 * [CrashReporter] for the JVM-family targets (Android + desktop): both have `java.lang.Thread` and
 * `java.io.File`, so the impl lives in `jvmSharedMain` (`src/main/java`) rather than per-platform.
 *
 * On [install] it registers a process-wide uncaught-exception handler. When one fires, the work has
 * to finish *before* the process dies, so the write is fully synchronous — the shared [Storage]
 * abstraction is async (DataStore / a launched disk write) and can't promise the bytes hit disk in
 * the sliver of time a dying process gets. Each crash becomes its own JSON file (so concurrent or
 * back-to-back crashes don't clobber each other), written through SAGE's `AtomicFiles` (temp file,
 * atomic move, temp file removed even on failure) so a second crash mid-write can't leave a
 * half-written report behind. After writing, the
 * handler delegates to whatever handler was installed before it, preserving the platform's default
 * crash behaviour (Android's dialog, the JVM's stderr dump).
 */
class RealCrashReporter internal constructor(
    private val crashDir: File,
    private val appInfo: AppInfo,
    private val hatchet: Hatchet,
    private val now: () -> Long,
    private val buildStack: (Throwable) -> String,
) : CrashReporter {
    constructor(
        crashDir: File,
        appInfo: AppInfo,
        hatchet: Hatchet,
        now: () -> Long = System::currentTimeMillis,
    ) : this(crashDir, appInfo, hatchet, now, ::structuralStack)

    private val installed = AtomicBoolean(false)
    private val json = Json { prettyPrint = true }

    override fun install() {
        // compareAndSet keeps install() idempotent and avoids stacking handlers if it's wired into
        // more than one startup path.
        if (!installed.compareAndSet(false, true)) return

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Never let a failure here swallow the original crash — persisting is best-effort; the
            // delegate below is what actually tears the process down.
            runCatching { writeReport(thread, throwable) }
                .onFailure { hatchet.e("CrashReporter failed to persist a crash report: $it") }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeReport(thread: Thread, throwable: Throwable) {
        val report = CrashReport(
            timestampMs = now(),
            threadName = thread.name,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message,
            // stackTraceToString() walks the full cause chain, so nested causes survive in the file.
            stackTrace = throwable.stackTraceToString(),
            appVersionName = appInfo.versionName,
            appVersionCode = appInfo.versionCode,
            appBuildBranch = appInfo.buildBranch,
            isDebugBuild = appInfo.isDebug,
            recentErrors = hatchet.recentErrors.map(::toRecentError),
            // Empty, not null, if it can't be built: null means an older file, whose printed stack is sent.
            structuralStack = runCatching { buildStack(throwable) }.getOrDefault(""),
        )

        crashDir.mkdirs()
        val target = File(crashDir, CrashReportFiles.fileName(report.timestampMs))
        // Encode to bytes and use the ByteArray overload: the String overload goes through
        // AtomicFiles' Files.writeString, which Android's java.nio.file.Files does not have at any
        // API level, so on a device it throws NoSuchMethodError and the report is never written.
        // Files.write(Path, ByteArray) has been there since API 26 (our minSdk).
        val jsonBytes = json.encodeToString(CrashReport.serializer(), report).encodeToByteArray()
        AtomicFiles.write(target.toPath(), jsonBytes)
        pruneOldReports()
    }

    /** Keep only the most recent [MAX_REPORTS] crash files so the directory can't grow unbounded. */
    private fun pruneOldReports() {
        CrashReportFiles.reportsIn(crashDir)
            .sortedByDescending { it.name }
            .drop(MAX_REPORTS)
            .forEach { it.delete() }
    }

    private fun toRecentError(error: HatchetError) = CrashReport.RecentError(
        timestampMs = error.timestamp,
        tag = error.tag,
        thread = error.thread,
        message = error.message,
    )

    private companion object {
        const val MAX_REPORTS = 20
    }
}
