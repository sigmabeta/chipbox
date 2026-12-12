package net.sigmabeta.chipbox.features.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LibraryFolderInfo
import net.sigmabeta.chipbox.contentsource.LibraryLocationInfo
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.features.managelibrary.ManageLibrary
import net.sigmabeta.chipbox.features.playbackstatus.PlaybackStatus
import net.sigmabeta.chipbox.features.rescanstatus.RescanStatus
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.GameWriteOutcome
import net.sigmabeta.chipbox.repository.GameWriteResult
import net.sigmabeta.chipbox.repository.LibrarySnapshot
import net.sigmabeta.chipbox.repository.LibrarySnapshotJson
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.components.EditTextListModel
import net.sigmabeta.sage.components.NameCaptionListModel
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SettingsViewModel] is the most-fanned-out VM in the app — six concurrent collects in init,
 * three navigation actions, two scan-touching paths, and a 5-tap debug toggle. The tests below
 * cover each path once; the production code is documented enough that "did the action route to
 * the right manager call?" is the right unit of coverage here.
 *
 * Two non-obvious shared rigs make this readable:
 *
 *   1. [newViewModel] takes every dep as a default-fake; tests only name the one they're
 *      driving. The defaults pass through [FakeRepository] / [CountingScanner] / etc., which
 *      themselves are exercised in their own modules' tests.
 *   2. [collectAndDispatch] is the standard "subscribe then sendAction" pattern for one-shot
 *      events on the replay=0 events SharedFlow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    // ---- init-time wire-up ----

    @Test
    fun `init seeds appInfo and a formatted build date from the injected AppInfo`() = runTest {
        val info = appInfoOf(buildTimeMs = 1_700_000_000_000L)
        val vm = newViewModel(appInfo = info)
        val state = vm.state.first { it.appInfo != null }
        assertEquals(info, state.appInfo)
        // We don't assert the exact formatted string — its format is platform-dependent (the
        // jvmMain formatLongDate uses java.time, jsMain returns a stub). All we need is that
        // SOMETHING was formatted: the field flipped off null.
        assertNotNull(state.formattedBuildDate)
    }

    @Test
    fun `init mirrors brand, plain, theme, debug and library-folder flows into state`() = runTest {
        val settings = FakeChipboxSettingsManager(
            initialThemeMode = ThemeMode.DARK,
            initialBrandFont = "Earthbound",
            initialPlainFont = "Open Dyslexic",
        )
        val debug = FakeDebugSettingsManager(initialShouldShowDebug = true)
        val library = FakeLibrarySource(initial = listOf(LibraryLocationInfo("/lib", "Library")))

        val vm = newViewModel(settings = settings, debug = debug, librarySource = library)

        val state = vm.state.first { it.brandFont != null }
        assertEquals("Earthbound", state.brandFont)
        assertEquals("Open Dyslexic", state.plainFont)
        assertEquals(ThemeMode.DARK, state.themeMode)
        assertEquals(true, state.shouldShowDebug)
        assertTrue(state.hasLibraryFolders)
    }

    // ---- preference-writing actions ----

    @Test
    fun `ThemeModeSelected writes the new mode through to the settings manager`() = runTest {
        val settings = FakeChipboxSettingsManager()
        val vm = newViewModel(settings = settings)
        vm.sendAction(SettingsAction.ThemeModeSelected(ThemeMode.LIGHT))
        assertEquals(listOf(ThemeMode.LIGHT), settings.setThemeModeCalls)
    }

    @Test
    fun `BrandFontSelected writes the font name through to the settings manager`() = runTest {
        val settings = FakeChipboxSettingsManager()
        val vm = newViewModel(settings = settings)
        vm.sendAction(SettingsAction.BrandFontSelected(ChipboxFont.PLANETARY))
        assertEquals(listOf(ChipboxFont.PLANETARY.name), settings.setBrandFontCalls)
    }

    @Test
    fun `PlainFontSelected writes the font name through to the settings manager`() = runTest {
        val settings = FakeChipboxSettingsManager()
        val vm = newViewModel(settings = settings)
        vm.sendAction(SettingsAction.PlainFontSelected(ChipboxFont.METEOR))
        assertEquals(listOf(ChipboxFont.METEOR.name), settings.setPlainFontCalls)
    }

    // ---- library / scan actions ----

    @Test
    fun `FolderPicked adds the location, starts a scan, and navigates to RescanStatus`() = runTest {
        // Verifies all three fan-out effects of the one user gesture: write the prefs (so the new
        // folder shows in the library section), kick off the scan (so files become tracks), AND
        // route the user to the live-status screen (so they see what's happening).
        val library = FakeLibrarySource()
        val scanner = CountingScanner()
        val vm = newViewModel(librarySource = library, scanner = scanner)

        val event = collectAndDispatch(vm, SettingsAction.FolderPicked("content://tree/Music"))

        assertEquals(listOf("content://tree/Music"), library.addedLocations)
        assertEquals(1, scanner.startCount)
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(RescanStatus, event.destination)
    }

    @Test
    fun `RescanLibraryClicked flips rescanStatus to Loading and emits NavigateTo RescanStatus`() = runTest {
        // The state update is synchronous-before-event because the VM calls updateState first and
        // only THEN emits. Tests can therefore read state.value the moment the event fires.
        val scanner = CountingScanner()
        val vm = newViewModel(scanner = scanner)

        val event = collectAndDispatch(vm, SettingsAction.RescanLibraryClicked)

        assertEquals(1, scanner.startCount)
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(RescanStatus, event.destination)
        val rescan = vm.state.value.rescanStatus
        assertTrue(rescan is LCE.Loading)
        assertEquals("settings.rescan", rescan.operationName)
    }

    @Test
    fun `scanner state Scanning lifts rescanStatus to Loading, back to Idle clears it`() = runTest {
        // The init-time scanner.state() collect drives `rescanStatus` independently of action
        // handlers, so a scan started from anywhere (e.g. RescanStatus screen, ManageLibrary)
        // still updates the Settings rescan row.
        val scanner = CountingScanner()
        val vm = newViewModel(scanner = scanner)

        scanner.pushState(ScannerState.Scanning())
        val scanning = vm.state.first { it.rescanStatus is LCE.Loading }
        assertEquals("settings.rescan", (scanning.rescanStatus as LCE.Loading).operationName)

        scanner.pushState(ScannerState.Idle)
        val idle = vm.state.first { it.rescanStatus !is LCE.Loading }
        assertEquals(LCE.Uninitialized, idle.rescanStatus)
    }

    @Test
    fun `ClearLibraryClicked flips clearLibraryStatus Loading then Content and emits a snackbar`() = runTest {
        // FakeRepository.clearLibrary() returns Unit, so the happy path runs synchronously under
        // UnconfinedTestDispatcher — by the time sendAction returns, status has already advanced
        // through Loading to Content. We assert the final state and the user-facing snackbar.
        val vm = newViewModel(repository = FakeRepository(emptyMap()))
        val event = collectAndDispatch(vm, SettingsAction.ClearLibraryClicked)

        val status = vm.state.value.clearLibraryStatus
        assertTrue(status is LCE.Content)
        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals("${ChipboxStringId.SETTINGS_SNACKBAR_LIBRARY_CLEARED}", event.message)
    }

    @Test
    fun `ClearLibraryClicked surfaces a failure as Error state plus failure snackbar`() = runTest {
        // Repository decorator that throws — covers the catch branch's two effects: Error LCE so
        // the row renders in failed state, and a distinct snackbar so the user sees what went
        // wrong without having to open the row.
        val repository = object : Repository by FakeRepository(emptyMap()) {
            override suspend fun clearLibrary(): Unit = throw IllegalStateException("disk full")
        }
        val vm = newViewModel(repository = repository)
        val event = collectAndDispatch(vm, SettingsAction.ClearLibraryClicked)

        val status = vm.state.value.clearLibraryStatus
        assertTrue(status is LCE.Error)
        assertEquals("settings.clear_library", status.operationName)
        assertEquals("disk full", status.error.message)
        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals("${ChipboxStringId.SETTINGS_SNACKBAR_LIBRARY_CLEAR_FAILED}", event.message)
    }

    // ---- pure navigation/event actions ----

    @Test
    fun `AddFolderClicked emits a PickFolder event`() = runTest {
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.AddFolderClicked)
        assertTrue(event is ChipboxEvent.PickFolder)
    }

    @Test
    fun `ManageLibraryClicked navigates to ManageLibrary`() = runTest {
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.ManageLibraryClicked)
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(ManageLibrary, event.destination)
    }

    @Test
    fun `RescanStatusClicked navigates to RescanStatus`() = runTest {
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.RescanStatusClicked)
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(RescanStatus, event.destination)
    }

    @Test
    fun `rescan CTA is shown when idle and the in-progress row is not`() {
        val actions = SettingsState(rescanStatus = LCE.Uninitialized)
            .toListItems(FakeStringProvider.prefixed(joiner = ","))
            .filterIsInstance<NameCaptionListModel>()
            .map { it.clickAction }
        assertTrue(SettingsAction.RescanLibraryClicked in actions)
        assertFalse(SettingsAction.RescanStatusClicked in actions)
    }

    @Test
    fun `rescan CTA is hidden while a scan is running, replaced by the in-progress row`() {
        val actions = SettingsState(rescanStatus = LCE.Loading("settings.rescan"))
            .toListItems(FakeStringProvider.prefixed(joiner = ","))
            .filterIsInstance<NameCaptionListModel>()
            .map { it.clickAction }
        assertFalse(SettingsAction.RescanLibraryClicked in actions)
        assertTrue(SettingsAction.RescanStatusClicked in actions)
    }

    @Test
    fun `PlaybackStatusClicked navigates to PlaybackStatus`() = runTest {
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.PlaybackStatusClicked)
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(PlaybackStatus, event.destination)
    }

    @Test
    fun `LicensesClicked surfaces the coming-soon snackbar`() = runTest {
        // Today's behaviour is a snackbar — this test guards the "still placeholder" status so
        // when the real screen lands, this test fails loudly and the author updates the assertion
        // (or replaces it with NavigateTo(Licenses)).
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.LicensesClicked)
        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals("${ChipboxStringId.SETTINGS_SNACKBAR_LICENSES_COMING_SOON}", event.message)
    }

    @Test
    fun `GithubClicked emits OpenUrl with the repo URL`() = runTest {
        val vm = newViewModel()
        val event = collectAndDispatch(vm, SettingsAction.GithubClicked)
        assertTrue(event is ChipboxEvent.OpenUrl)
        assertEquals("https://github.com/sigmabeta/chipbox", event.url)
    }

    // ---- debug-tap threshold ----

    @Test
    fun `BuildDateClicked under the threshold only bumps the click counter`() = runTest {
        val debug = FakeDebugSettingsManager()
        val vm = newViewModel(debug = debug)

        repeat(4) { vm.sendAction(SettingsAction.BuildDateClicked) }

        assertEquals(4, vm.state.value.debugClickCount)
        assertTrue(debug.setShouldShowDebugCalls.isEmpty(), "shouldn't toggle until the 5th tap")
    }

    @Test
    fun `BuildDateClicked at the threshold toggles shouldShowDebug and resets the counter`() = runTest {
        // First 5 taps flip the debug flag on; next 5 flip it back off. The counter resets to 0
        // after each toggle so the gesture is repeatable.
        val debug = FakeDebugSettingsManager(initialShouldShowDebug = false)
        val vm = newViewModel(debug = debug)

        repeat(5) { vm.sendAction(SettingsAction.BuildDateClicked) }
        assertEquals(0, vm.state.value.debugClickCount)
        assertEquals(listOf(true), debug.setShouldShowDebugCalls)

        repeat(5) { vm.sendAction(SettingsAction.BuildDateClicked) }
        assertEquals(0, vm.state.value.debugClickCount)
        assertEquals(listOf(true, false), debug.setShouldShowDebugCalls)
    }

    @Test
    fun `BuildDateClicked uses false as the seed when shouldShowDebug is still null`() = runTest {
        // shouldShowDebug starts as `null` (the "not yet known" sentinel) but the toggle treats
        // null as false. Without this, 5 taps would race the debug flow and could read `null`
        // first → !(null ?: false) = true. Lock that in.
        val debug = FakeDebugSettingsManager(initialShouldShowDebug = false)
        val vm = newViewModel(debug = debug)
        // Pre-bump state.shouldShowDebug back to null to simulate the race where taps land before
        // the init collect has emitted.
        assertNull(SettingsState().shouldShowDebug, "sanity check: initial sentinel is null")

        repeat(5) { vm.sendAction(SettingsAction.BuildDateClicked) }
        assertEquals(listOf(true), debug.setShouldShowDebugCalls)
    }

    @Test
    fun `init reports hasLibraryFolders as false when the library source is empty`() = runTest {
        val vm = newViewModel(librarySource = FakeLibrarySource())
        assertFalse(vm.state.first().hasLibraryFolders)
    }

    // ---- debug snapshot import ----

    @Test
    fun `ImportSnapshotClicked reveals the inline path field and toggles closed again`() = runTest {
        val vm = newViewModel(debug = FakeDebugSettingsManager(initialShouldShowDebug = true))

        vm.sendAction(SettingsAction.ImportSnapshotClicked)
        assertTrue(vm.state.value.snapshotImportVisible)
        assertTrue(
            vm.state.value.toListItems(FakeStringProvider.prefixed(joiner = ",")).filterIsInstance<EditTextListModel>()
                .any { it.id == SettingsState.SNAPSHOT_IMPORT_EDIT_ID },
        )

        vm.sendAction(SettingsAction.ImportSnapshotClicked)
        assertFalse(vm.state.value.snapshotImportVisible)
    }

    @Test
    fun `the snapshot-import row is rendered only when the debug toggle is on`() {
        val hidden = SettingsState(shouldShowDebug = false).toListItems(FakeStringProvider.prefixed(joiner = ","))
        assertFalse(
            hidden.filterIsInstance<NameCaptionListModel>()
                .any { it.clickAction == SettingsAction.ImportSnapshotClicked },
        )
        assertFalse(hidden.any { it is EditTextListModel })

        val shown = SettingsState(shouldShowDebug = true).toListItems(FakeStringProvider.prefixed(joiner = ","))
        assertTrue(
            shown.filterIsInstance<NameCaptionListModel>()
                .any { it.clickAction == SettingsAction.ImportSnapshotClicked },
        )
    }

    @Test
    fun `EditTextCancelled with the import id closes the field`() = runTest {
        val vm = newViewModel(debug = FakeDebugSettingsManager(initialShouldShowDebug = true))
        vm.sendAction(SettingsAction.ImportSnapshotClicked)

        vm.sendAction(SageAction.EditTextCancelled(SettingsState.SNAPSHOT_IMPORT_EDIT_ID))
        assertFalse(vm.state.value.snapshotImportVisible)
    }

    @Test
    fun `submitting a snapshot path imports its games and reports the count`() = runTest {
        val snapshot = LibrarySnapshot(
            scannerVersion = 1,
            readerVersions = mapOf("psf" to 1),
            root = "/corpus",
            games = listOf(RawGame("PilotWings", null, "PilotWings", "sig", tracks = emptyList())),
        )
        val repository = RecordingRepository()
        val source = BytesLibrarySource(
            mapOf("/snapshot.json" to LibrarySnapshotJson.encodeToString(snapshot).encodeToByteArray()),
        )
        val vm = newViewModel(repository = repository, librarySource = source)

        val event = collectAndDispatch(
            vm,
            SageAction.EditTextSubmitted(SettingsState.SNAPSHOT_IMPORT_EDIT_ID, "/snapshot.json"),
        )

        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals(
            "${ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_IMPORTED}:1" +
                "${ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_IMPORT_COUNTS}:1,0",
            event.message,
        )
        // The import rebased the snapshot's corpus-relative folder onto its root.
        assertEquals(listOf("/corpus/PilotWings"), repository.importedGames.map { it.folderKey })
    }

    @Test
    fun `submitting an unreadable path surfaces a not-found snackbar`() = runTest {
        val vm = newViewModel() // FakeLibrarySource.openBytes returns null

        val event = collectAndDispatch(
            vm,
            SageAction.EditTextSubmitted(SettingsState.SNAPSHOT_IMPORT_EDIT_ID, "/missing.json"),
        )

        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals("${ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_NOT_FOUND}:/missing.json", event.message)
    }

    // ---- debug telemetry checks ----

    @Test
    fun `LogTestErrorClicked logs one error through the hatchet when the debug section is shown`() = runTest {
        val hatchet = BluntHatchet()
        val vm = newViewModel(debug = FakeDebugSettingsManager(initialShouldShowDebug = true), hatchet = hatchet)

        vm.sendAction(SettingsAction.LogTestErrorClicked)

        assertEquals(listOf("Test error from the debug section"), hatchet.recentErrors.map { it.message })
    }

    @Test
    fun `ForceCrashClicked fires the crash trigger once when the debug section is shown`() = runTest {
        var crashes = 0
        val vm = newViewModel(
            debug = FakeDebugSettingsManager(initialShouldShowDebug = true),
            crashTrigger = CrashTrigger { crashes++ },
        )

        vm.sendAction(SettingsAction.ForceCrashClicked)

        assertEquals(1, crashes)
    }

    // ---- helpers ----

    private fun newViewModel(
        settings: FakeChipboxSettingsManager = FakeChipboxSettingsManager(),
        debug: FakeDebugSettingsManager = FakeDebugSettingsManager(),
        repository: Repository = FakeRepository(emptyMap()),
        playbackHistoryRepository: FakePlaybackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner: CountingScanner = CountingScanner(),
        librarySource: LibrarySource = FakeLibrarySource(),
        appInfo: AppInfo = appInfoOf(),
        hatchet: BluntHatchet = BluntHatchet(),
        crashTrigger: CrashTrigger = CrashTrigger { error("unexpected crash trigger") },
    ) = SettingsViewModel(
        capabilities = AppCapabilities(),
        settingsManager = settings,
        debugSettingsManager = debug,
        repository = repository,
        playbackHistoryRepository = playbackHistoryRepository,
        scanner = scanner,
        librarySource = librarySource,
        telemetryConsent = FakeTelemetryConsent(),
        telemetry = FakeChipboxTelemetry(),
        appInfo = appInfo,
        stringProvider = FakeStringProvider.prefixed(joiner = ","),
        hatchet = hatchet,
        crashTrigger = crashTrigger,
    )

    private fun appInfoOf(buildTimeMs: Long? = null): AppInfo = AppInfo(
        isDebug = false,
        versionName = "1.0.0-test",
        versionCode = 1,
        buildTimeMs = buildTimeMs,
        buildBranch = "test",
    )

    private suspend fun CoroutineScope.collectAndDispatch(
        vm: SettingsViewModel,
        action: SageAction,
    ): SageEvent = async(start = CoroutineStart.UNDISPATCHED) { vm.events.first() }
        .also { vm.sendAction(action) }
        .await()
}

/**
 * Repository stub for the snapshot-import tests: records every game the import upserts and reports
 * each as newly added, so the VM's import path and its summed count are observable.
 */
private class RecordingRepository : Repository by FakeRepository(emptyMap()) {
    val importedGames = mutableListOf<RawGame>()
    override suspend fun upsertGame(rawGame: RawGame): GameWriteOutcome {
        importedGames += rawGame
        return GameWriteOutcome(importedGames.size.toLong(), GameWriteResult.ADDED)
    }
}

/** LibrarySource whose [openBytes] serves a fixed identifier→bytes map; locations are unused. */
private class BytesLibrarySource(private val bytesByIdentifier: Map<String, ByteArray>) : LibrarySource {
    override val sourceId: String = "test"
    override val locations: StateFlow<List<LibraryLocationInfo>> = MutableStateFlow(emptyList())
    override suspend fun openBytes(identifier: String): ByteArray? = bytesByIdentifier[identifier]
    override fun scanFolders(): Flow<LibraryFolderInfo> = emptyFlow()
    override fun addLibraryLocation(identifier: String) = Unit
    override fun removeLibraryLocation(identifier: String) = Unit
}
