package net.sigmabeta.chipbox.di

import android.content.Context
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.BuildFlags
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.LocalFileContentSource
import net.sigmabeta.chipbox.crash.CrashReporter
import net.sigmabeta.chipbox.crash.CrashReportStore
import net.sigmabeta.chipbox.crash.real.RealCrashReporter
import net.sigmabeta.chipbox.crash.real.RealCrashReportStore
import net.sigmabeta.chipbox.features.home.module.HomeDay
import net.sigmabeta.chipbox.features.home.module.ScanRefreshInterval
import net.sigmabeta.chipbox.repository.SampleSeed
import net.sigmabeta.sage.ui.MapStringProvider
import java.io.File
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.strings.loadStringTable
import net.sigmabeta.chipbox.telemetry.real.TelemetryAndroidHatchet
import net.sigmabeta.chipbox.telemetry.real.TelemetryErrorForwarder
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.appinfo.readAppInfo
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem

@BindingContainer
@ContributesTo(AppScope::class)
object AndroidAppModule {
    // Strings now come from the single multiplatform source (cbox/common/strings/real's
    // composeResources), preloaded once into an in-memory map. runBlocking is fine here: it's a
    // one-time app-scope construction reading bundled resources, off the UI critical path.
    @Provides
    @SingleIn(AppScope::class)
    fun provideStringProvider(): StringProvider =
        runBlocking {
            MapStringProvider(
                loadStringTable(
                    ChipboxStringId.entries + SageComponentStringId.entries + SageSettingsStringId.entries,
                    Res.allStringResources,
                ),
            )
        }

    // Throttle the Home scan-status card to a calm cadence; the scanner heartbeats per file.
    @Provides
    @SingleIn(AppScope::class)
    fun provideScanRefreshInterval(): ScanRefreshInterval = ScanRefreshInterval(ScanRefreshInterval.PRODUCTION_MILLIS)

    // The device benchmark measures Home on every pass, so the benchmark build pins what Home
    // shows: the sampled rows use one seed and "Game of the day" one day. Other builds sample
    // afresh per query and follow the clock.
    @Provides
    @SingleIn(AppScope::class)
    fun provideSampleSeed(): SampleSeed =
        if (BuildFlags.BENCHMARK) SampleSeed.fixed(BENCHMARK_SAMPLE_SEED) else SampleSeed.Random

    @Provides
    @SingleIn(AppScope::class)
    fun provideHomeDay(): HomeDay = if (BuildFlags.BENCHMARK) HomeDay.fixed(BENCHMARK_EPOCH_DAY) else HomeDay.System

    private const val BENCHMARK_SAMPLE_SEED = 20_261_124L

    // 2026-11-24, UTC.
    private const val BENCHMARK_EPOCH_DAY = 20_781L

    // Errors logged before ChipboxApplication attaches the app's telemetry are not sent.
    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetryErrorForwarder(): TelemetryErrorForwarder = TelemetryErrorForwarder()

    // Logcat like SAGE's AndroidHatchet (output in debuggable builds only, caller-derived tags),
    // and every error also becomes a Telemetry error Event (once per message, 20 per Session).
    @Provides
    @SingleIn(AppScope::class)
    fun provideHatchet(forwarder: TelemetryErrorForwarder): Hatchet =
        TelemetryAndroidHatchet(enabled = BuildFlags.DEBUG, forwarder = forwarder)

    @Provides
    @SingleIn(AppScope::class)
    fun provideAppInfo(context: Context): AppInfo = readAppInfo(context, isDebug = BuildFlags.DEBUG)

    // Android manages its own library and keeps the full debug surface.
    @Provides
    @SingleIn(AppScope::class)
    fun provideAppCapabilities(): AppCapabilities = AppCapabilities.Default

    // Crash reports go under the app's private files dir (survives backgrounding, wiped on
    // uninstall/clear-data). Shared by the writer (CrashReporter) and the reader (CrashReportStore).
    @Provides
    @SingleIn(AppScope::class)
    @Named("crashDir")
    fun provideCrashDir(context: Context): File = context.filesDir.resolve("crashes")

    // Installed from ChipboxApplication.onCreate().
    @Provides
    @SingleIn(AppScope::class)
    fun provideCrashReporter(
        @Named("crashDir") crashDir: File,
        appInfo: AppInfo,
        hatchet: Hatchet,
    ): CrashReporter = RealCrashReporter(
        crashDir = crashDir,
        appInfo = appInfo,
        hatchet = hatchet,
    )

    @Provides
    @SingleIn(AppScope::class)
    fun provideCrashReportStore(
        @Named("crashDir") crashDir: File,
        hatchet: Hatchet,
    ): CrashReportStore = RealCrashReportStore(crashDir = crashDir, hatchet = hatchet)

    // Both Android and JVM now resolve LibrarySource to the raw-path LocalFileContentSource (the
    // interface lives in cbox/common/contentsource/api; the impl is bound as a ContentSource in
    // AndroidFileContentSourceModule — this binding adds the LibrarySource face).
    @Provides
    @SingleIn(AppScope::class)
    fun provideLibrarySource(impl: LocalFileContentSource): LibrarySource = impl

    // FolderPicker's OkioFolderLister @Inject ctor takes a FileSystem; pin it to the live
    // platform filesystem. Other call sites that need a FileSystem (PCM cache, FileSpeaker,
    // …) currently pass FileSystem.SYSTEM inline in their @Provides — this is the first one
    // that injects it as a graph type.
    @Provides
    @SingleIn(AppScope::class)
    fun provideFileSystem(): FileSystem = FileSystem.SYSTEM
}
