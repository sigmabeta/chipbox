package net.sigmabeta.chipbox.uitest.harness

import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Multibinds
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraphFactory
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.crash.CrashReport
import net.sigmabeta.chipbox.crash.CrashReportStore
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.debug.real.migratedDebugSettingsManager
import net.sigmabeta.chipbox.debuginfo.DebugInfoManager
import net.sigmabeta.chipbox.debuginfo.fake.FakeDebugInfoManager
import net.sigmabeta.chipbox.favorites.FavoritesRepository
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.features.home.module.ScanRefreshInterval
import net.sigmabeta.chipbox.history.PlaybackHistoryRepository
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.notif.NotifManager
import net.sigmabeta.chipbox.notif.fake.FakeNotifManager
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.playlists.fake.FakePlaylistsRepository
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.memory.MemoryRepository
import net.sigmabeta.chipbox.repository.memory.RandomMemoryRepository
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.strings.loadStringTable
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.coroutines.appCoroutineScope
import net.sigmabeta.sage.coroutines.jvm
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.BasicHatchet
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.ui.MapStringProvider
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.viewmodel.factory.ViewModelFactoryBindings
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

/**
 * Cross-platform Metro test graph for the UI harness. Provides the leaf bindings a real screen's
 * ViewModel needs — backed by fakes so the suite is deterministic and free of I/O (no real DB,
 * audio, or filesystem):
 *
 *  - [Repository] → a seedable in-memory [MemoryRepository] (exposed as [memoryRepository] so the
 *    harness can `upsertGame(...)` before navigating).
 *  - [Director] → [FakeDirector] (records calls; real playback isn't needed to render/assert).
 *  - [StringProvider] → the real composeResources-backed [MapStringProvider] (preloaded via
 *    SAGE's `loadStringTable`, so screens render actual text and tests can assert on it);
 *    [Hatchet] → a real [BasicHatchet] (prints to stdout).
 *
 * Extends [ViewModelGraph] for the `metroViewModelFactory` accessor, and aggregates every
 * `@ContributesIntoMap` ViewModel + SAGE's `ViewModelFactoryBindings` (listed in
 * `bindingContainers`) on the test classpath via `@DependencyGraph(AppScope::class)`.
 */
@SingleIn(AppScope::class)
@DependencyGraph(AppScope::class, bindingContainers = [ViewModelFactoryBindings::class])
interface TestAppGraph : ViewModelGraph {
    val memoryRepository: MemoryRepository

    /** The bound [Director] as a [FakeDirector], so the harness can assert on its recorded
     *  [requests][FakeDirector.requests]. */
    val fakeDirector: FakeDirector

    /** The bound [Scanner] as a [CountingScanner], so the harness can drive scan state/events that
     *  the scan-status Home card reacts to. */
    val countingScanner: CountingScanner

    /** The bound [FavoritesRepository] as a [FakeFavoritesRepository], so the harness can seed
     *  favorites before navigating to a screen that reads them. */
    val fakeFavoritesRepository: FakeFavoritesRepository

    /** The bound [PlaylistsRepository] as a [FakePlaylistsRepository], so the harness can seed
     *  playlists before navigating to a screen that reads them. */
    val fakePlaylistsRepository: FakePlaylistsRepository

    /** The bound [NotifManager] as a [FakeNotifManager], so specs can seed in-app notifications. */
    val fakeNotifManager: FakeNotifManager

    /** The bound [TelemetryConsent] as a [FakeTelemetryConsent], so specs can re-read the stored
     *  Settings → Privacy choice after toggling it. */
    val fakeTelemetryConsent: FakeTelemetryConsent

    /** The bound [ChipboxTelemetry] as a [FakeChipboxTelemetry]: records Events, sends nothing. */
    val fakeChipboxTelemetry: FakeChipboxTelemetry

    /** The shared logger — screens log through it, and the harness reuses it to announce where it
     *  wrote failure artifacts. A real [BasicHatchet] (prints to stdout), not a no-op stub. */
    val hatchet: Hatchet

    /** The real string provider, exposed so the shell can install it as SAGE's `LocalSageStringProvider`
     *  (the same instance the screens' ViewModels resolve through DI). */
    val stringProvider: StringProvider

    /** The fake settings storage shared by the SAGE settings managers, so specs can seed values. */
    val storage: FakeStorage

    /** Effective list-item debug overlay flag, handed to the renderer suite at the root. */
    val listItemOverlayProvider: ListItemOverlayProvider

    // Default to a deterministic, pre-populated library so hosted tabs/lists have content out of
    // the box (seed 1234 → same 10 games / 50 tracks / 5 artists every run). Tests can still
    // `upsertGame(...)` extra fixtures on top via the `memoryRepository` accessor.
    @Provides
    @SingleIn(AppScope::class)
    fun provideMemoryRepository(dispatchers: SageDispatchers): MemoryRepository =
        RandomMemoryRepository(dispatcher = dispatchers.disk)

    // SAGE's JVM dispatcher set, as the desktop graph binds it (the Android device tree runs on the
    // JVM family too), except `main`: the harness never calls Dispatchers.setMain, so a shared
    // settings ViewModel posting actions/state to Dispatchers.Main would fail on the JVM test's absent
    // Main dispatcher. Unconfined keeps the same immediate handling the UI harness expects.
    @Provides
    @SingleIn(AppScope::class)
    fun provideDispatchers(): SageDispatchers = SageDispatchers.jvm().copy(main = Dispatchers.Unconfined)

    @Provides
    @SingleIn(AppScope::class)
    fun provideAppScope(dispatchers: SageDispatchers): CoroutineScope = appCoroutineScope(dispatchers)

    @Provides
    @SingleIn(AppScope::class)
    fun provideRepository(memoryRepository: MemoryRepository): Repository = memoryRepository

    @Provides
    @SingleIn(AppScope::class)
    fun providePlaybackHistoryRepository(): PlaybackHistoryRepository = FakePlaybackHistoryRepository()

    @Provides
    @SingleIn(AppScope::class)
    fun provideFakeFavoritesRepository(): FakeFavoritesRepository = FakeFavoritesRepository()

    @Provides
    @SingleIn(AppScope::class)
    fun provideFavoritesRepository(fake: FakeFavoritesRepository): FavoritesRepository = fake

    @Provides
    @SingleIn(AppScope::class)
    fun provideFakePlaylistsRepository(): FakePlaylistsRepository = FakePlaylistsRepository()

    @Provides
    @SingleIn(AppScope::class)
    fun providePlaylistsRepository(fake: FakePlaylistsRepository): PlaylistsRepository = fake

    @Provides
    @SingleIn(AppScope::class)
    fun provideFakeDirector(): FakeDirector = FakeDirector()

    @Provides
    @SingleIn(AppScope::class)
    fun provideDirector(fakeDirector: FakeDirector): Director = fakeDirector

    // Home's notification row reads this; specs seed it through the fakeNotifManager accessor.
    @Provides
    @SingleIn(AppScope::class)
    fun provideFakeNotifManager(): FakeNotifManager = FakeNotifManager()

    @Provides
    @SingleIn(AppScope::class)
    fun provideNotifManager(fake: FakeNotifManager): NotifManager = fake

    // Preload all strings once (suspend → runBlocking), exactly like the production apps. The lookup
    // is then synchronous and happens outside composition, so runComposeUiTest never has to resolve a
    // composeResource mid-render (which the old empty-string stub existed to avoid).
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

    @Provides
    @SingleIn(AppScope::class)
    fun provideHatchet(): Hatchet = BasicHatchet()

    @Provides
    @SingleIn(AppScope::class)
    fun provideSettingsManager(): ChipboxSettingsManager = FakeChipboxSettingsManager()

    @Provides
    @SingleIn(AppScope::class)
    fun provideStorage(): FakeStorage = FakeStorage()

    @Provides
    @SingleIn(AppScope::class)
    fun provideGeneralSettingsManager(storage: FakeStorage): GeneralSettingsManager =
        GeneralSettingsManager(storage)

    @Provides
    @SingleIn(AppScope::class)
    fun provideSageDebugSettingsManager(
        storage: FakeStorage,
        capabilities: AppCapabilities,
    ): SageDebugSettingsManager =
        migratedDebugSettingsManager(storage, developerOptionsVisible = capabilities.showDebugSection)

    @Provides
    @SingleIn(AppScope::class)
    fun provideListItemOverlayProvider(
        debugSettingsManager: SageDebugSettingsManager,
        coroutineScope: CoroutineScope,
        dispatchers: SageDispatchers,
    ): ListItemOverlayProvider = ListItemOverlayProvider(
        debugSettingsManager = debugSettingsManager,
        coroutineScope = coroutineScope,
        dispatchers = dispatchers,
    )

    @Provides
    @SingleIn(AppScope::class)
    fun provideAppInfo(): AppInfo = AppInfo(
        isDebug = true,
        versionName = "uitest",
        versionCode = 1,
        buildTimeMs = null,
        buildBranch = "uitest",
    )

    // The harness exercises the full desktop/Android surface; capability-specific specs construct
    // a view model/state with explicit flags instead of rerouting the whole graph.
    @Provides
    @SingleIn(AppScope::class)
    fun provideAppCapabilities(): AppCapabilities = AppCapabilities.Default

    @Provides
    @SingleIn(AppScope::class)
    fun provideLibrarySource(): LibrarySource = FakeLibrarySource()

    // Unconfined rather than the default Dispatchers.Main: the UI harness never calls
    // Dispatchers.setMain, so a Main-confined scanner scope would throw the moment clearScan()
    // (tap-to-dismiss) launches on it.
    @Provides
    @SingleIn(AppScope::class)
    fun provideCountingScanner(): CountingScanner = CountingScanner(Dispatchers.Unconfined)

    @Provides
    @SingleIn(AppScope::class)
    fun provideScanner(scanner: CountingScanner): Scanner = scanner

    // Disable the Home scan-status card's sampling throttle so it re-renders on every driven scan
    // input; the `sample` timer otherwise makes the scan-status specs race the next sampled frame.
    @Provides
    @SingleIn(AppScope::class)
    fun provideScanRefreshInterval(): ScanRefreshInterval = ScanRefreshInterval(0L)

    // Tests default to the fake image loader, so screens render deterministic generated gradients
    // instead of fetching cover art through Coil. The shell reads this and provides LocalForceFakeImages.
    @Provides
    @SingleIn(AppScope::class)
    fun provideChipboxDebugSettingsManager(): DebugSettingsManager =
        FakeDebugSettingsManager(initialImageLoaderSource = ImageLoaderSource.FAKE)

    @Provides
    @SingleIn(AppScope::class)
    fun provideFakeTelemetryConsent(): FakeTelemetryConsent = FakeTelemetryConsent()

    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetryConsent(fake: FakeTelemetryConsent): TelemetryConsent = fake

    @Provides
    @SingleIn(AppScope::class)
    fun provideFakeChipboxTelemetry(): FakeChipboxTelemetry = FakeChipboxTelemetry()

    @Provides
    @SingleIn(AppScope::class)
    fun provideChipboxTelemetry(fake: FakeChipboxTelemetry): ChipboxTelemetry = fake

    @Provides
    @SingleIn(AppScope::class)
    fun provideDebugInfoManager(): DebugInfoManager = FakeDebugInfoManager()

    @Provides
    @SingleIn(AppScope::class)
    fun provideCrashReportStore(): CrashReportStore = object : CrashReportStore {
        override fun list(): List<CrashReport> = emptyList()
        override fun clear() = Unit
    }

    /** What the platform's test tree needs done before the shell is hosted; run by the harness. */
    val uiTestSetUps: Set<UiTestSetUp>

    @Multibinds(allowEmpty = true)
    fun declareUiTestSetUps(): Set<UiTestSetUp>

    /** Directories a platform's screens land in, beyond `user.home`; the device tree adds Android's. */
    @Multibinds(allowEmpty = true)
    fun fakeFileSystemDirectories(): Set<FakeFileSystemDirectory>

    @Provides
    @SingleIn(AppScope::class)
    fun provideFileSystem(platformDirectories: Set<FakeFileSystemDirectory>): FileSystem = FakeFileSystem().apply {
        // The folder picker lands in the platform default directory (jvm: user.home; Android: the
        // external storage directory). In production that directory always exists and is readable;
        // materialize it here so the picker renders its browse controls instead of the
        // unreadable-directory error state (which only exists for Android's traverse-only /storage
        // chain).
        createDirectories((System.getProperty("user.home") ?: "/").toPath())
        platformDirectories.forEach { createDirectories(it.path.toPath()) }
    }

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(): TestAppGraph
    }
}

/** An absolute directory the fake filesystem starts with, because a screen opens there by default. */
data class FakeFileSystemDirectory(val path: String)

/** Builds a fresh [TestAppGraph] — one per test, so seeded state never leaks between cases. */
fun createTestAppGraph(): TestAppGraph = createGraphFactory<TestAppGraph.Factory>().create()
