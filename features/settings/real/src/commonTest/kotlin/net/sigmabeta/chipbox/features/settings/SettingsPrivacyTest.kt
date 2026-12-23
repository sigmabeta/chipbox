package net.sigmabeta.chipbox.features.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.components.NameCaptionCheckboxListModel
import net.sigmabeta.sage.components.SectionHeaderListModel
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetryConsent
import net.sigmabeta.sage.testing.single
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.settings.SageSettingsAction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Settings → Privacy: the one Telemetry toggle, backed by [net.sigmabeta.sage.telemetry.TelemetryConsent]. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsPrivacyTest {
    private val strings = FakeStringProvider.prefixed(joiner = ",")

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the toggle mirrors the stored consent`() = runTest {
        assertEquals(true, newViewModel(FakeTelemetryConsent(initial = true)).state.value.telemetryEnabled)
        assertEquals(false, newViewModel(FakeTelemetryConsent(initial = false)).state.value.telemetryEnabled)
    }

    @Test
    fun `toggling stores the flipped choice, and back`() = runTest {
        val consent = FakeTelemetryConsent(initial = true)
        val vm = newViewModel(consent)

        vm.sendAction(SageSettingsAction.TelemetryToggled)
        assertFalse(consent.stored)
        assertEquals(false, vm.state.value.telemetryEnabled)

        vm.sendAction(SageSettingsAction.TelemetryToggled)
        assertEquals(listOf(false, true), consent.setEnabledCalls)
        assertEquals(true, vm.state.value.telemetryEnabled)
    }

    @Test
    fun `Privacy sits between Library and About`() {
        val headers = testSettingsState().toListItems(strings)
            .filterIsInstance<SectionHeaderListModel>()
            .map { it.title }

        val privacy = headers.indexOf(SageSettingsStringId.SECTION_PRIVACY.toString())
        assertEquals(headers.indexOf(ChipboxStringId.SETTINGS_SECTION_LIBRARY.toString()) + 1, privacy)
        assertEquals(headers.indexOf(SageSettingsStringId.SECTION_ABOUT.toString()) - 1, privacy)
    }

    @Test
    fun `the Privacy row is a captioned checkbox that toggles consent`() {
        val on = privacyRow(enabled = true)
        val off = privacyRow(enabled = false)

        assertEquals(true, on.checked)
        assertEquals(false, off.checked)
        assertEquals(SageSettingsStringId.LABEL_SHARE_TELEMETRY.toString(), on.name)
        assertEquals(ChipboxStringId.SETTINGS_CAPTION_SHARE_TELEMETRY.toString(), on.caption)
        assertEquals(SageSettingsAction.TelemetryToggled, on.clickAction)
    }

    @Test
    fun `the Privacy section shows on every host, the browser included`() {
        val browser = SettingsState(canManageLibrary = false, showDebugSection = false)
        assertEquals(SageSettingsAction.TelemetryToggled, privacyRow(browser, enabled = true).clickAction)
    }

    private fun privacyRow(
        state: SettingsState = SettingsState(),
        enabled: Boolean,
    ): NameCaptionCheckboxListModel =
        testSettingsState(appState = state, developerVisible = false).copy(telemetryEnabled = enabled)
            .toListItems(strings)
            .filterIsInstance<NameCaptionCheckboxListModel>()
            .single { it.name == SageSettingsStringId.LABEL_SHARE_TELEMETRY.toString() }

    private fun newViewModel(consent: FakeTelemetryConsent) = SettingsViewModel(
        capabilities = AppCapabilities(),
        settingsManager = FakeChipboxSettingsManager(),
        debugSettingsManager = FakeDebugSettingsManager(),
        repository = FakeRepository(emptyMap()),
        playbackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner = CountingScanner(),
        librarySource = FakeLibrarySource(),
        telemetryConsent = consent,
        telemetry = FakeTelemetry(),
        appInfo = AppInfo(
            isDebug = false,
            versionName = "test",
            versionCode = 1,
            buildTimeMs = null,
            buildBranch = "test",
        ),
        stringProvider = strings,
        hatchet = BluntHatchet(),
        dispatchers = SageDispatchers.single(),
        generalSettingsManager = GeneralSettingsManager(FakeStorage()),
        sageDebugSettingsManager = SageDebugSettingsManager(FakeStorage()),
    )
}
