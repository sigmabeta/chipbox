package net.sigmabeta.chipbox.server.di

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import net.sigmabeta.sage.ui.MapStringProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.LocalFileContentSource
import net.sigmabeta.chipbox.database.ChipboxDatabase
import net.sigmabeta.chipbox.database.MIGRATION_11_12
import net.sigmabeta.chipbox.database.MIGRATION_12_13
import net.sigmabeta.chipbox.readers.Readers
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.database.DatabaseRepository
import net.sigmabeta.chipbox.scanner.RsnExtractor
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.real.RealScanner
import net.sigmabeta.chipbox.server.scanner.ServerRsnExtractor
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.strings.loadStringTable
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.logging.RoutedHatchet
import net.sigmabeta.sage.logging.Severity
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * Binding containers for the headless HTTP server. Modelled on `JvmModules.kt` in `apps/jvm` —
 * almost a copy/paste, but stripped of every player/buffer/emulator/generator/speaker/UI module
 * (the server doesn't decode audio; the browser will). Differences from the desktop graph:
 *
 *  - **No HatchetModule from JvmHatchet** — uses a SAGE `RoutedHatchet` (routes through stdout/stderr;
 *    no per-frame stack-walk that the desktop JvmHatchet does, since the server log volume is
 *    much lower than the desktop UI's).
 *  - **No JvmStorageModule / SettingsModule / AppInfoModule** — the server has no settings UI;
 *    no user-facing About screen.
 *  - **No JvmBufferModule / JvmEmulatorsModule / JvmGeneratorModule / JvmSpeakerModule** —
 *    playback isn't a server concern.
 *  - **No JvmFileSystemModule** — that module only exists to feed the FolderPicker UI's injected
 *    FileSystem, which the headless server doesn't render. The one server consumer
 *    (LocalFileContentSource) pins FileSystem.SYSTEM inline instead.
 */

@BindingContainer
@ContributesTo(AppScope::class)
object ServerHatchetModule {
    @Provides @SingleIn(AppScope::class)
    fun provideHatchet(): Hatchet = RoutedHatchet(tag = SERVER_TAG, thread = "server") { severity, message ->
        val sink = if (severity >= Severity.WARN) System.err else System.out
        sink.println("${Severity.letter(severity)}/$SERVER_TAG: $message")
    }

    private const val SERVER_TAG = "chipbox-server"
}

@BindingContainer
@ContributesTo(AppScope::class)
object ServerStringsModule {
    // Single multiplatform source: cbox/common/strings/real's composeResources, preloaded once.
    // The scanner pulls localized platform names through StringProvider when bucketing tracks.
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
object ServerDatabaseModule {
    @Provides @SingleIn(AppScope::class)
    fun provideDatabase(
        @Named("dbPath") path: String,
        dispatchers: SageDispatchers,
    ): ChipboxDatabase = Room
        .databaseBuilder<ChipboxDatabase>(name = path)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(dispatchers.disk)
        .addMigrations(MIGRATION_11_12, MIGRATION_12_13)
        // Library is a derived cache; unhandled schema bumps rebuild on the next scan.
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@BindingContainer
@ContributesTo(AppScope::class)
object ServerRepositoryModule {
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

    @Provides @SingleIn(AppScope::class)
    fun provideRepository(impl: DatabaseRepository): Repository = impl
}

@BindingContainer
@ContributesTo(AppScope::class)
object ServerContentSourceModule {
    @Provides @SingleIn(AppScope::class)
    fun provideLocalFileContentSource(@Named("workDir") workDir: File): LocalFileContentSource =
        // The server has no FileSystem in its graph (no FolderPicker UI), so pin FileSystem.SYSTEM
        // inline here — same pattern as the other server call sites that pass it directly.
        LocalFileContentSource(FileSystem.SYSTEM, File(workDir, "library-locations.txt").toOkioPath())

    @Provides @SingleIn(AppScope::class)
    fun provideLibrarySource(impl: LocalFileContentSource): LibrarySource = impl

    @Provides @SingleIn(AppScope::class)
    fun provideContentSourceRegistry(impl: LocalFileContentSource): ContentSourceRegistry =
        ContentSourceRegistry(setOf<ContentSource>(impl))
}

@BindingContainer
@ContributesTo(AppScope::class)
object ServerReadersModule {
    @Provides @SingleIn(AppScope::class) fun provideReaders(hatchet: Hatchet): Readers = Readers(hatchet)
}

@BindingContainer
@ContributesTo(AppScope::class)
object ServerScannerModule {
    @Provides @SingleIn(AppScope::class)
    fun provideRsnExtractor(
        @Named("workDir") workDir: File,
        hatchet: Hatchet,
    ): RsnExtractor = ServerRsnExtractor(workDir, hatchet)

    @Provides @SingleIn(AppScope::class)
    fun provideRealScanner(
        repository: Repository,
        librarySource: LibrarySource,
        readers: Readers,
        hatchet: Hatchet,
        rsnExtractor: RsnExtractor,
        dispatchers: SageDispatchers,
    ): RealScanner = RealScanner(
        repository,
        librarySource,
        readers,
        hatchet,
        dispatcher = dispatchers.disk,
        rsnExtractor = rsnExtractor,
    )

    @Provides @SingleIn(AppScope::class)
    fun provideScanner(impl: RealScanner): Scanner = impl
}
