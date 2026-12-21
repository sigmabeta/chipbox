package net.sigmabeta.chipbox.features.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.components.NameCaptionListModel
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.single
import net.sigmabeta.sage.ui.settings.SageSettingsAction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Host-policy rendering: the same [SettingsState] list is used on desktop/Android and in the
 * browser, so the library-administration and debug surfaces must be suppressible without changing
 * the default (desktop) output.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsCapabilitiesTest {

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `server-managed library hides admin rows and keeps clear playback history`() {
        val actions = clickActions(
            SettingsState(canManageLibrary = false, hasLibraryFolders = true),
        )

        assertFalse(SettingsAction.AddFolderClicked in actions)
        assertFalse(SettingsAction.ManageLibraryClicked in actions)
        assertFalse(SettingsAction.RescanLibraryClicked in actions)
        assertFalse(SettingsAction.RescanStatusClicked in actions)
        assertFalse(SettingsAction.ClearLibraryClicked in actions)
        assertTrue(SettingsAction.ClearPlaybackHistoryClicked in actions)
    }

    @Test
    fun `server-managed library hides the rescan status row even while a scan reports loading`() {
        val actions = clickActions(
            SettingsState(canManageLibrary = false, rescanStatus = net.sigmabeta.sage.appcomm.LCE.Loading("rescan")),
        )

        assertFalse(SettingsAction.RescanStatusClicked in actions)
    }

    @Test
    fun `diagnostics row exposes the error log when the debug section is unavailable`() {
        val items = testSettingsState(
            appState = SettingsState(showDebugSection = false, showErrorLog = true),
            // The real browser graph gates developer visibility off; even if it were on, the
            // Diagnostics row is the only debug-adjacent entry point the host exposes.
            developerVisible = false,
        ).toListItems(FakeStringProvider.ids())

        val actions = items.filterIsInstance<NameCaptionListModel>().map { it.clickAction }
        assertTrue(SettingsAction.ErrorLogClicked in actions)
        assertFalse(SettingsAction.ImportSnapshotClicked in actions)
        assertFalse(SettingsAction.PlaybackStatusClicked in actions)
        assertFalse(SettingsAction.CrashLogClicked in actions)
        assertFalse(SageSettingsAction.ComponentLibraryClicked in actions)
    }

    @Test
    fun `no error-log entry point when the host withholds it`() {
        val actions = clickActions(SettingsState(showDebugSection = false, showErrorLog = false))

        assertFalse(SettingsAction.ErrorLogClicked in actions)
    }

    @Test
    fun `the debug section honours showErrorLog independently`() {
        val actions = clickActions(
            state = SettingsState(showDebugSection = true, showErrorLog = false),
            developerVisible = true,
        )

        assertFalse(SettingsAction.ErrorLogClicked in actions, "showErrorLog=false must drop the row from the debug section")
        assertTrue(SettingsAction.PlaybackStatusClicked in actions, "the rest of the debug section still renders")
    }

    @Test
    fun `debug section is still absent without the persisted toggle`() {
        val actions = clickActions(
            state = SettingsState(showDebugSection = true),
            developerVisible = false,
        )

        assertFalse(SettingsAction.ErrorLogClicked in actions)
        assertFalse(SettingsAction.PlaybackStatusClicked in actions)
    }

    @Test
    fun `the telemetry check rows render only inside the shown debug section`() {
        val telemetryChecks = listOf(SettingsAction.LogTestErrorClicked, SettingsAction.ForceCrashClicked)

        val shown = clickActions(SettingsState(showDebugSection = true), developerVisible = true)
        val toggleOff = clickActions(SettingsState(showDebugSection = true), developerVisible = false)
        val hostHidden = clickActions(SettingsState(showDebugSection = false), developerVisible = false)

        assertTrue(shown.containsAll(telemetryChecks))
        assertTrue(toggleOff.none { it in telemetryChecks })
        assertTrue(hostHidden.none { it in telemetryChecks })
    }

    @Test
    fun `view model seeds the state flags from capabilities`() = runTest {
        val vm = newViewModel(
            capabilities = AppCapabilities(
                canManageLibrary = false,
                showDebugSection = false,
                showErrorLog = true,
            ),
        )

        val state = vm.state.first()
        assertFalse(state.appState.canManageLibrary)
        assertFalse(state.appState.showDebugSection)
        assertTrue(state.appState.showErrorLog)
    }

    @Test
    fun `server-managed library rejects every admin action at the view model`() = runTest {
        val library = FakeLibrarySource()
        val scanner = CountingScanner()
        val repository = FakeRepository(emptyMap())
        val vm = newViewModel(
            capabilities = AppCapabilities(canManageLibrary = false),
            librarySource = library,
            scanner = scanner,
            repository = repository,
        )

        val adminActions = listOf(
            SettingsAction.AddFolderClicked,
            SettingsAction.ManageLibraryClicked,
            SettingsAction.RescanLibraryClicked,
            SettingsAction.RescanStatusClicked,
            SettingsAction.ClearLibraryClicked,
            SettingsAction.FolderPicked("content://tree/Music"),
        )
        adminActions.forEach { action ->
            assertNull(collectOrNull(vm, action), "expected no event for $action")
        }

        assertTrue(library.addedLocations.isEmpty())
        assertEquals(0, scanner.startCount)
        assertFalse(
            vm.state.value.appState.clearLibraryStatus is net.sigmabeta.sage.appcomm.LCE.Loading,
            "clear-library must not start",
        )
    }

    @Test
    fun `server-managed library keeps clear playback history functional`() = runTest {
        val history = FakePlaybackHistoryRepository()
        val vm = newViewModel(
            capabilities = AppCapabilities(canManageLibrary = false),
            playbackHistoryRepository = history,
        )

        val event = collectAndDispatch(vm, SettingsAction.ClearPlaybackHistoryClicked)

        assertTrue(event is SageEvent.ShowSnackbar)
        assertEquals(1, history.clearCalls)
    }

    @Test
    fun `five debug taps do not persist developer visibility when the host hides debug`() = runTest {
        val storage = FakeStorage()
        val vm = newViewModel(
            capabilities = AppCapabilities(showDebugSection = false),
            storage = storage,
        )

        repeat(5) { vm.sendAction(SageSettingsAction.BuildDateClicked) }

        assertNull(storage.raw("setting.debug.visible"))
    }

    @Test
    fun `the telemetry checks are inert when the host hides debug`() = runTest {
        val hatchet = BluntHatchet()
        var crashes = 0
        val vm = newViewModel(
            capabilities = AppCapabilities(showDebugSection = false),
            storage = FakeStorage(mapOf("setting.debug.visible" to "true")),
            hatchet = hatchet,
            crashTrigger = CrashTrigger { crashes++ },
        )

        vm.sendAction(SettingsAction.LogTestErrorClicked)
        vm.sendAction(SettingsAction.ForceCrashClicked)

        assertTrue(hatchet.recentErrors.isEmpty())
        assertEquals(0, crashes)
    }

    @Test
    fun `the telemetry checks are inert until the five-tap toggle reveals the debug section`() = runTest {
        val hatchet = BluntHatchet()
        var crashes = 0
        val vm = newViewModel(
            hatchet = hatchet,
            crashTrigger = CrashTrigger { crashes++ },
        )

        vm.sendAction(SettingsAction.LogTestErrorClicked)
        vm.sendAction(SettingsAction.ForceCrashClicked)

        assertTrue(hatchet.recentErrors.isEmpty())
        assertEquals(0, crashes)
    }

    private fun newViewModel(
        capabilities: AppCapabilities = AppCapabilities(),
        settings: FakeChipboxSettingsManager = FakeChipboxSettingsManager(),
        debug: FakeDebugSettingsManager = FakeDebugSettingsManager(),
        storage: FakeStorage = FakeStorage(),
        repository: Repository = FakeRepository(emptyMap()),
        playbackHistoryRepository: FakePlaybackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner: CountingScanner = CountingScanner(),
        librarySource: LibrarySource = FakeLibrarySource(),
        hatchet: BluntHatchet = BluntHatchet(),
        crashTrigger: CrashTrigger = CrashTrigger { error("unexpected crash trigger") },
    ) = SettingsViewModel(
        capabilities = capabilities,
        settingsManager = settings,
        debugSettingsManager = debug,
        repository = repository,
        playbackHistoryRepository = playbackHistoryRepository,
        scanner = scanner,
        librarySource = librarySource,
        telemetryConsent = FakeTelemetryConsent(),
        telemetry = FakeChipboxTelemetry(),
        hatchet = hatchet,
        stringProvider = FakeStringProvider.ids(),
        dispatchers = SageDispatchers.single(),
        generalSettingsManager = GeneralSettingsManager(storage),
        sageDebugSettingsManager = SageDebugSettingsManager(storage),
        appInfo = testAppInfo,
        crashTrigger = crashTrigger,
    )

    private suspend fun CoroutineScope.collectAndDispatch(
        vm: SettingsViewModel,
        action: SageAction,
    ): SageEvent = async(start = CoroutineStart.UNDISPATCHED) { vm.uiEvents.first() }
        .also { vm.sendAction(action) }
        .await()

    private suspend fun collectOrNull(vm: SettingsViewModel, action: SageAction): SageEvent? =
        withTimeoutOrNull(50) {
            coroutineScope {
                async(start = CoroutineStart.UNDISPATCHED) { vm.uiEvents.first() }
                    .also { vm.sendAction(action) }
                    .await()
            }
        }

    private fun clickActions(
        state: SettingsState,
        developerVisible: Boolean = false,
    ): List<Any?> = testSettingsState(appState = state, developerVisible = developerVisible)
        .toListItems(FakeStringProvider.ids())
        .filterIsInstance<NameCaptionListModel>()
        .map { it.clickAction }
}
