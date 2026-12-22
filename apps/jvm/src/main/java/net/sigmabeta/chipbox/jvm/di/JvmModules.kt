package net.sigmabeta.chipbox.jvm.di

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import net.sigmabeta.chipbox.jvm.DesktopBuildInfo
import net.sigmabeta.sage.ui.MapStringProvider
import java.io.File
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.crash.CrashReporter
import net.sigmabeta.chipbox.crash.CrashReportStore
import net.sigmabeta.chipbox.crash.real.RealCrashReporter
import net.sigmabeta.chipbox.crash.real.RealCrashReportStore
import net.sigmabeta.chipbox.database.ChipboxDatabase
import net.sigmabeta.chipbox.database.MIGRATION_11_12
import net.sigmabeta.chipbox.database.MIGRATION_12_13
import net.sigmabeta.chipbox.features.home.module.ScanRefreshInterval
import net.sigmabeta.chipbox.history.HistoryDatabase
import net.sigmabeta.chipbox.favorites.FavoritesDatabase
import net.sigmabeta.chipbox.playlists.PlaylistsDatabase
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.chipbox.debug.real.RealDebugSettingsManager
import net.sigmabeta.chipbox.debug.real.migratedDebugSettingsManager
import net.sigmabeta.chipbox.contentsource.LocalFileContentSource
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.file.FileSpeaker
import net.sigmabeta.chipbox.player.speaker.real.SourceDataLineSpeaker
import net.sigmabeta.chipbox.player.speaker.text.TextSpeaker
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.strings.loadStringTable
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.real.TelemetryErrorForwarder
import net.sigmabeta.chipbox.telemetry.real.TelemetryJvmHatchet
import net.sigmabeta.chipbox.player.buffer.BufferDebugSource
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.EmulatorProvider
import net.sigmabeta.chipbox.player.emulators.gba.GbaEmulator
import net.sigmabeta.chipbox.player.emulators.gme.GmeEmulator
import net.sigmabeta.chipbox.player.emulators.ncsf.NcsfEmulator
import net.sigmabeta.chipbox.player.emulators.psf.PsfEmulator
import net.sigmabeta.chipbox.player.emulators.ssf.SsfEmulator
import net.sigmabeta.chipbox.player.emulators.twosf.TwosfEmulator
import net.sigmabeta.chipbox.player.emulators.usf.UsfEmulator
import net.sigmabeta.chipbox.player.emulators.vgm.VgmEmulator
import net.sigmabeta.chipbox.player.emulators.vgmstream.VgmstreamEmulator
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.fake.SynthGenerator
import net.sigmabeta.chipbox.player.generator.real.RealGenerator
import net.sigmabeta.chipbox.readers.Readers
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.database.DatabaseRepository
import net.sigmabeta.chipbox.repository.memory.MemoryRepository
import net.sigmabeta.chipbox.repository.memory.RandomMemoryRepository
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.real.RealScanner
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.chipbox.settings.real.RealChipboxSettingsManager
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.migratedGeneralSettingsManager
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.storage.common.PropertiesFileStorage
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath

/**
 * Plain-Dagger modules for the headless JVM target. These mirror the Hilt `@Module` classes
 * under `cbox/.../di` shape-for-shape, but live in `apps/jvm` because the JVM has different
 * wiring needs: a JDBC SQLite driver instead of Context-backed Room, a file walker instead
 * of SAF, a CLI-supplied output dir instead of `Environment.getExternalStorageDirectory()`.
 *
 * Hilt itself is Android-only by design — the cbox `:di` modules are sage.android and apply
 * Hilt's Android plugin. Duplicating the trivial emulator/buffer providers here is simpler
 * than dragging those sage.android modules into a sage.jvm app's classpath; the duplication
 * is a few lines per binding.
 *
 * Caller-supplied paths (db file, render-cache workdir, WAV output dir) come into the graph
 * via `@BindsInstance` on [JvmChipboxComponent.Builder].
 */

@BindingContainer
@ContributesTo(AppScope::class)
object HatchetModule {
    // Errors logged before Main.kt attaches the app's telemetry are not sent.
    @Provides @SingleIn(AppScope::class)
    fun provideTelemetryErrorForwarder(): TelemetryErrorForwarder = TelemetryErrorForwarder()

    // SAGE's JvmHatchet mirrors AndroidHatchet (caller-derived tag, Thr/Msg body, Log.* severity
    // ints), routed through stdout/stderr instead of logcat. This subclass also turns every error
    // into a Telemetry error Event (once per message, 20 per Session).
    @Provides @SingleIn(AppScope::class)
    fun provideHatchet(forwarder: TelemetryErrorForwarder): Hatchet =
        TelemetryJvmHatchet(fallbackTag = "Chipbox", forwarder = forwarder)
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmStringsModule {
    // Single multiplatform source: cbox/common/strings/real's composeResources, preloaded once.
    @Provides @SingleIn(AppScope::class)
    fun provideStringProvider(): StringProvider =
        runBlocking {
            MapStringProvider(
                loadStringTable(
                    ChipboxStringId.entries + SageComponentStringId.entries + SageSettingsStringId.entries,
                    Res.allStringResources,
                ),
            )
        }
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmHomeConfigModule {
    // Throttle the Home scan-status card to a calm cadence; the scanner heartbeats per file.
    @Provides @SingleIn(AppScope::class)
    fun provideScanRefreshInterval(): ScanRefreshInterval = ScanRefreshInterval(ScanRefreshInterval.PRODUCTION_MILLIS)
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmDatabaseModule {
    @Provides @SingleIn(AppScope::class)
    fun provideDatabase(
        @Named("dbPath") path: String,
        dispatchers: SageDispatchers,
    ): ChipboxDatabase = Room
        .databaseBuilder<ChipboxDatabase>(name = path)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(dispatchers.disk)
        .addMigrations(MIGRATION_11_12, MIGRATION_12_13)
        // The library is a derived cache; on an unhandled schema bump just rebuild it on the next
        // scan rather than ship migrations. Versioned column changes get a real migration (above).
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmHistoryModule {
    // Separate file from the library DB so playback history survives library rebuilds. The repo +
    // recorder that consume this are provided by the shared cbox/common/history/di module.
    @Provides @SingleIn(AppScope::class)
    fun provideHistoryDatabase(
        @Named("dbPath") path: String,
        dispatchers: SageDispatchers,
    ): HistoryDatabase = Room
        .databaseBuilder<HistoryDatabase>(name = "$path.history")
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(dispatchers.disk)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmFavoritesModule {
    // Separate file from the library DB so favorites survive library rebuilds. The repository that
    // consumes this is provided by the shared cbox/common/favorites/di module.
    @Provides @SingleIn(AppScope::class)
    fun provideFavoritesDatabase(
        @Named("dbPath") path: String,
        dispatchers: SageDispatchers,
    ): FavoritesDatabase = Room
        .databaseBuilder<FavoritesDatabase>(name = "$path.favorites")
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(dispatchers.disk)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmPlaylistsModule {
    // Separate file from the library DB so playlists survive library rebuilds. The repository that
    // consumes this is provided by the shared cbox/common/playlists/di module.
    @Provides @SingleIn(AppScope::class)
    fun providePlaylistsDatabase(
        @Named("dbPath") path: String,
        dispatchers: SageDispatchers,
    ): PlaylistsDatabase = Room
        .databaseBuilder<PlaylistsDatabase>(name = "$path.playlists")
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(dispatchers.disk)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmRepositoryModule {
    @Provides @SingleIn(AppScope::class)
    fun provideDatabaseRepository(
        database: ChipboxDatabase,
        hatchet: Hatchet,
        dispatchers: SageDispatchers,
    ): DatabaseRepository =
        DatabaseRepository(
            database.artistDao(),
            database.gameDao(),
            database.trackDao(),
            database.gameArtistDao(),
            database.trackArtistDao(),
            database.searchHistoryDao(),
            hatchet,
            dispatchers.disk,
        )

    // Pick the Repository impl from the debug "repository source" setting, read once at graph build
    // (app launch). The switch takes effect on the next launch — no runtime swapping needed.
    @Provides @SingleIn(AppScope::class)
    fun provideRepository(
        databaseRepository: DatabaseRepository,
        memoryRepository: MemoryRepository,
        randomMemoryRepository: RandomMemoryRepository,
        debugSettingsManager: DebugSettingsManager,
    ): Repository = when (runBlocking { debugSettingsManager.getRepositorySource().first() }) {
        RepositorySource.REAL -> databaseRepository
        RepositorySource.MEMORY -> memoryRepository
        RepositorySource.RANDOM -> randomMemoryRepository
    }
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmContentSourceModule {
    @Provides
    @SingleIn(AppScope::class)
    fun provideLocalFileContentSource(
        @Named("workDir") workDir: File,
        fileSystem: FileSystem,
    ): LocalFileContentSource =
        LocalFileContentSource(fileSystem, File(workDir, "library-locations.txt").toOkioPath())

    @Provides @SingleIn(AppScope::class)
    fun provideLibrarySource(impl: LocalFileContentSource): LibrarySource = impl

    @Provides @SingleIn(AppScope::class)
    fun provideContentSourceRegistry(impl: LocalFileContentSource): ContentSourceRegistry =
        ContentSourceRegistry(setOf<ContentSource>(impl))
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmFileSystemModule {
    // FolderPicker's OkioFolderLister @Inject ctor takes a FileSystem; pin it to the live
    // platform filesystem. Other call sites that need a FileSystem (PCM cache, FileSpeaker,
    // …) currently pass FileSystem.SYSTEM inline in their @Provides — this is the first one
    // that injects it as a graph type.
    @Provides @SingleIn(AppScope::class)
    fun provideFileSystem(): FileSystem = FileSystem.SYSTEM
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmBufferModule {
    @Provides
    @SingleIn(AppScope::class)
    fun provideRealBufferManager(hatchet: Hatchet): RealBufferManager = RealBufferManager(hatchet)

    @Provides @SingleIn(AppScope::class)
    fun provideProducer(impl: RealBufferManager): ProducerBufferManager = impl

    @Provides @SingleIn(AppScope::class)
    fun provideConsumer(impl: RealBufferManager): ConsumerBufferManager = impl

    // RealDebugInfoManager (DebugInfoModule, pulled in via :debug-info:di) reads buffer
    // diagnostics through this — the Android side binds it the same way in BufferModule.
    @Provides @SingleIn(AppScope::class)
    fun provideBufferDebugSource(impl: RealBufferManager): BufferDebugSource = impl
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmEmulatorsModule {
    // Build the EmulatorProvider from direct singleton refs — matches the Android-side
    // EmulatorModule.kt in :cbox:android:player:emulators:di. No per-emulator @Provides
    // needed since nothing else in the graph injects an individual `*Emulator` type.
    @Provides @SingleIn(AppScope::class)
    fun provideEmulatorProvider(): EmulatorProvider = EmulatorProvider(
        listOf<Emulator>(
            GbaEmulator,
            GmeEmulator,
            NcsfEmulator,
            PsfEmulator,
            SsfEmulator,
            TwosfEmulator,
            UsfEmulator,
            VgmEmulator,
            // Last: broad catch-all, so dedicated chiptune emulators win shared extensions.
            VgmstreamEmulator,
        ),
    )
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmReadersModule {
    @Provides @SingleIn(AppScope::class) fun provideReaders(hatchet: Hatchet): Readers = Readers(hatchet)
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmScannerModule {
    @Provides @SingleIn(AppScope::class)
    fun provideRealScanner(
        repository: Repository,
        librarySource: LibrarySource,
        readers: Readers,
        hatchet: Hatchet,
        telemetry: ChipboxTelemetry,
        dispatchers: SageDispatchers,
    ): RealScanner = RealScanner(
        repository,
        librarySource,
        readers,
        hatchet,
        dispatcher = dispatchers.disk,
        telemetry = telemetry,
    )

    @Provides @SingleIn(AppScope::class)
    fun provideScanner(impl: RealScanner): Scanner = impl
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmGeneratorModule {
    @Provides @SingleIn(AppScope::class)
    fun provideRealGenerator(
        repository: Repository,
        contentSources: ContentSourceRegistry,
        bufferManager: ProducerBufferManager,
        emulatorProvider: EmulatorProvider,
        @Named("workDir") workDir: File,
        hatchet: Hatchet,
        dispatchers: SageDispatchers,
    ): RealGenerator = RealGenerator(
        repository,
        contentSources,
        bufferManager,
        emulatorProvider.emulators,
        File(workDir, "staging").absolutePath.toPath(),
        File(workDir, "pcm-cache").absolutePath.toPath(),
        FileSystem.SYSTEM,
        hatchet,
        dispatchers.disk,
    )

    @Provides @SingleIn(AppScope::class)
    fun provideSynthGenerator(
        repository: Repository,
        contentSources: ContentSourceRegistry,
        bufferManager: ProducerBufferManager,
        hatchet: Hatchet,
        dispatchers: SageDispatchers,
    ): SynthGenerator = SynthGenerator(repository, contentSources, bufferManager, hatchet, dispatchers.disk)

    // Pick the Generator impl from the debug "generator source" setting, read once at graph build
    // (app launch); the switch takes effect on the next launch. FAKE = the in-process synth.
    @Provides @SingleIn(AppScope::class)
    fun provideGenerator(
        realGenerator: RealGenerator,
        synthGenerator: SynthGenerator,
        debugSettingsManager: DebugSettingsManager,
    ): Generator = when (runBlocking { debugSettingsManager.getGeneratorSource().first() }) {
        GeneratorSource.REAL -> realGenerator
        GeneratorSource.FAKE -> synthGenerator
    }
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmSpeakerModule {
    /**
     * Real-time JVM speaker — backs `Speaker` (the abstract type Director receives) for the
     * desktop UI. The headless `FileSpeaker` (WAV output) was used by the removed `play` CLI
     * mode and is no longer wired into the graph.
     */
    @Provides @SingleIn(AppScope::class)
    fun provideLiveSpeaker(
        hatchet: Hatchet,
        bufferManager: ConsumerBufferManager,
        settingsManager: ChipboxSettingsManager,
        resamplers: Map<ResamplerMode, Resampler>,
        dispatchers: SageDispatchers,
    ): SourceDataLineSpeaker = SourceDataLineSpeaker(
        bufferManager,
        hatchet,
        resamplerFor(settingsManager, resamplers),
        deviceOutputSampleRate(hatchet),
        dispatchers.computation,
    )

    // Debug speaker sources: FILE writes WAV under the work dir; TEXT logs each buffer.
    @Provides @SingleIn(AppScope::class)
    fun provideFileSpeaker(
        @Named("workDir") workDir: File,
        hatchet: Hatchet,
        bufferManager: ConsumerBufferManager,
        dispatchers: SageDispatchers,
    ): FileSpeaker = FileSpeaker(
        File(workDir, "speaker-output").absolutePath.toPath(),
        FileSystem.SYSTEM,
        hatchet,
        bufferManager,
        dispatchers.disk,
    )

    @Provides @SingleIn(AppScope::class)
    fun provideTextSpeaker(
        hatchet: Hatchet,
        bufferManager: ConsumerBufferManager,
        dispatchers: SageDispatchers,
    ): TextSpeaker = TextSpeaker(hatchet, bufferManager, dispatchers.disk)

    // Pick the Speaker impl from the debug "speaker source" setting, read once at graph build
    // (app launch); the switch takes effect on the next launch.
    @Provides @SingleIn(AppScope::class)
    fun provideSpeaker(
        liveSpeaker: SourceDataLineSpeaker,
        fileSpeaker: FileSpeaker,
        textSpeaker: TextSpeaker,
        debugSettingsManager: DebugSettingsManager,
    ): Speaker = when (runBlocking { debugSettingsManager.getSpeakerSource().first() }) {
        SpeakerSource.REAL -> liveSpeaker
        SpeakerSource.FILE -> fileSpeaker
        SpeakerSource.TEXT -> textSpeaker
    }

    /**
     * The single-technique resampler the speaker should use, resolved once from the saved setting:
     * OS mode → null (the line opens at the native rate and the OS mixer resamples), otherwise the
     * kernel for the mode. A one-time blocking read — no live switching, so a setting change applies
     * on the next launch.
     */
    private fun resamplerFor(
        settingsManager: ChipboxSettingsManager,
        resamplers: Map<ResamplerMode, Resampler>,
    ): Resampler? {
        val mode = runBlocking { settingsManager.getResamplerMode().first() }
        return if (mode == ResamplerMode.OS) null else resamplers[mode]
    }

    /**
     * The audio device's output rate for the in-app resampler modes (LINEAR/CUBIC), the desktop
     * analogue of Android's `AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE`: resampling to it keeps the
     * line on the device's own rate so the OS mixer never takes its arbitrary-ratio path.
     *
     * We ask `javax.sound` what the default mixer's output line supports. Many backends advertise
     * `NOT_SPECIFIED` ("any rate") rather than a concrete device rate — when that's all we get, we
     * fall back to a ubiquitous 48 kHz. OS mode ignores this and opens at the native rate.
     */
    private fun deviceOutputSampleRate(hatchet: Hatchet): Int {
        val advertised = runCatching {
            AudioSystem.getMixer(null).sourceLineInfo
                .filterIsInstance<DataLine.Info>()
                .flatMap { it.formats.toList() }
                .map { it.sampleRate }
                .filter { it > 0f } // drop AudioSystem.NOT_SPECIFIED (-1f)
                .map { it.toInt() }
                .toSortedSet()
        }.getOrElse {
            hatchet.w("Couldn't query device sample rates (${it.message}); using default.")
            sortedSetOf()
        }

        val chosen = when {
            advertised.isEmpty() -> DEFAULT_OUTPUT_SAMPLE_RATE
            DEFAULT_OUTPUT_SAMPLE_RATE in advertised -> DEFAULT_OUTPUT_SAMPLE_RATE
            else -> advertised.last() // highest concrete rate the device offers
        }
        hatchet.i("Desktop output rate: $chosen Hz (device advertised: ${advertised.toList()}).")
        return chosen
    }

    /** Fallback / preferred line rate when the backend reports no concrete device rate. */
    private const val DEFAULT_OUTPUT_SAMPLE_RATE = 48_000
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmStorageModule {
    @Provides @SingleIn(AppScope::class)
    fun provideStorage(@Named("workDir") workDir: File): Storage = desktopSettingsStorage(workDir)
}

/**
 * The desktop settings file. Its name, its `string.`/`int.` key layout and its header are user data
 * from before SAGE's backend replaced chipbox's own, so they must not change.
 */
internal fun desktopSettingsStorage(workDir: File): Storage =
    PropertiesFileStorage(File(workDir, "settings.properties"), header = "Chipbox desktop settings")

@BindingContainer
@ContributesTo(AppScope::class)
object JvmCrashModule {
    // Crash reports go under the same per-OS app-data dir as the DB and settings (see Main.kt's
    // workDir). Shared by the writer (CrashReporter) and the reader (CrashReportStore).
    @Provides @SingleIn(AppScope::class) @Named("crashDir")
    fun provideCrashDir(@Named("workDir") workDir: File): File = File(workDir, "crashes")

    // Installed from main() after the graph is built.
    @Provides @SingleIn(AppScope::class)
    fun provideCrashReporter(
        @Named("crashDir") crashDir: File,
        appInfo: AppInfo,
        hatchet: Hatchet,
    ): CrashReporter = RealCrashReporter(
        crashDir = crashDir,
        appInfo = appInfo,
        hatchet = hatchet,
    )

    @Provides @SingleIn(AppScope::class)
    fun provideCrashReportStore(
        @Named("crashDir") crashDir: File,
        hatchet: Hatchet,
    ): CrashReportStore = RealCrashReportStore(crashDir = crashDir, hatchet = hatchet)
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmSettingsManagersModule {
    @Provides @SingleIn(AppScope::class)
    fun provideChipboxSettingsManager(storage: Storage): ChipboxSettingsManager =
        RealChipboxSettingsManager(storage)

    @Provides @SingleIn(AppScope::class)
    fun provideGeneralSettingsManager(storage: Storage): GeneralSettingsManager =
        migratedGeneralSettingsManager(storage, RealChipboxSettingsManager.KEY_LEGACY_THEME_MODE)

    @Provides @SingleIn(AppScope::class)
    fun provideChipboxDebugSettingsManager(storage: Storage): DebugSettingsManager =
        RealDebugSettingsManager(storage)

    @Provides @SingleIn(AppScope::class)
    fun provideSageDebugSettingsManager(
        storage: Storage,
        capabilities: AppCapabilities,
    ): SageDebugSettingsManager =
        migratedDebugSettingsManager(storage, developerOptionsVisible = capabilities.showDebugSection)

    @Provides @SingleIn(AppScope::class)
    fun provideListItemOverlayProvider(
        debugSettingsManager: SageDebugSettingsManager,
        coroutineScope: CoroutineScope,
        dispatchers: SageDispatchers,
    ): ListItemOverlayProvider = ListItemOverlayProvider(
        debugSettingsManager = debugSettingsManager,
        coroutineScope = coroutineScope,
        dispatchers = dispatchers,
    )
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmCapabilitiesModule {
    // Desktop manages its own library and keeps the full debug surface.
    @Provides @SingleIn(AppScope::class)
    fun provideAppCapabilities(): AppCapabilities = AppCapabilities.Default
}

@BindingContainer
@ContributesTo(AppScope::class)
object JvmAppInfoModule {
    // The Android target builds this from Gradle-injected BuildConfig fields; on JVM there's no
    // BuildConfig. isDebug defaults to release (false) — packaged installers get the release
    // name/icon/colors/splash — and is flipped on only for the dev `run` task via
    // -Dchipbox.debug=true (apps/jvm/build.gradle.kts). Version, build time (the commit's) and branch
    // come from DesktopBuildInfo, which SAGE's sage.desktop.app generates from git.
    @Provides @SingleIn(AppScope::class) fun provideAppInfo(): AppInfo = AppInfo(
        isDebug = System.getProperty("chipbox.debug")?.toBooleanStrictOrNull() ?: false,
        versionName = DesktopBuildInfo.VERSION_NAME,
        versionCode = DesktopBuildInfo.VERSION_CODE,
        buildTimeMs = DesktopBuildInfo.BUILD_TIME_MS,
        buildBranch = DesktopBuildInfo.BUILD_BRANCH,
    )
}
