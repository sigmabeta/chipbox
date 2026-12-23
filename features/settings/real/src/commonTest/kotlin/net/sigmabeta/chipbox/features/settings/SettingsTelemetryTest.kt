package net.sigmabeta.chipbox.features.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.chipbox.telemetry.ChipboxSetting
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.telemetry.TelemetryDetail
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetry.Call
import net.sigmabeta.sage.testing.FakeTelemetryConsent
import net.sigmabeta.sage.testing.single
import net.sigmabeta.sage.ui.settings.SageSettingsAction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Settings entries a user can change report `setting_changed` with the setting and its new
 * value; the hidden debug switches are not on the allowlist and report nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTelemetryTest {

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `picking a theme reports the setting and its value`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = newViewModel(telemetry)

        vm.sendAction(SageSettingsAction.ThemeSelected(ThemeMode.DARK))

        assertEquals(oneSetting(ChipboxSetting.THEME, ThemeMode.DARK), telemetry.calls)
    }

    @Test
    fun `picking a resampler reports the setting and its value`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = newViewModel(telemetry)

        vm.sendAction(SettingsAction.ResamplerModeSelected(ResamplerMode.CUBIC))

        assertEquals(oneSetting(ChipboxSetting.RESAMPLER, ResamplerMode.CUBIC), telemetry.calls)
    }

    @Test
    fun `picking a brand or plain font reports the setting and the font`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = newViewModel(telemetry)
        val font = ChipboxFont.LANDEEL

        vm.sendAction(SettingsAction.BrandFontSelected(font))
        vm.sendAction(SettingsAction.PlainFontSelected(font))

        assertEquals(
            listOf<Call>(
                Call.Action(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(ChipboxSetting.LARGE_FONT, font)),
                Call.Action(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(ChipboxSetting.SMALL_FONT, font)),
            ),
            telemetry.calls,
        )
    }

    @Test
    fun `each boolean toggle reports its setting and the flipped value`() = runTest {
        val telemetry = FakeTelemetry()
        // The fake starts every toggle on, so each first tap reports "off".
        val vm = newViewModel(telemetry)

        vm.sendAction(SettingsAction.ShuffleSkipsShortTracksToggled)
        vm.sendAction(SettingsAction.NormalizeVolumeToggled)
        vm.sendAction(SettingsAction.MuffleGlitchesToggled)

        assertEquals(
            listOf<Call>(
                Call.Action(
                    ChipboxAction.SETTING_CHANGED,
                    TelemetryDetail.of(ChipboxSetting.SHUFFLE_SKIPS_SHORT_TRACKS, false),
                ),
                Call.Action(
                    ChipboxAction.SETTING_CHANGED,
                    TelemetryDetail.of(ChipboxSetting.NORMALIZE_VOLUME, false),
                ),
                Call.Action(
                    ChipboxAction.SETTING_CHANGED,
                    TelemetryDetail.of(ChipboxSetting.MUFFLE_GLITCHES, false),
                ),
            ),
            telemetry.calls,
        )
    }

    @Test
    fun `the telemetry toggle reports each new choice, not the stored one`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = newViewModel(telemetry, consent = FakeTelemetryConsent(initial = true))

        assertEquals(emptyList<Call>(), telemetry.calls, "the stored choice is not a change")

        vm.sendAction(SageSettingsAction.TelemetryToggled)
        vm.sendAction(SageSettingsAction.TelemetryToggled)

        // The real Telemetry drops the first of the two: consent is off by then.
        assertEquals(
            listOf<Call>(
                Call.Action(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(ChipboxSetting.TELEMETRY, false)),
                Call.Action(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(ChipboxSetting.TELEMETRY, true)),
            ),
            telemetry.calls,
        )
    }

    @Test
    fun `the hidden debug switches report nothing`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = newViewModel(telemetry)

        vm.sendAction(SettingsAction.RepositorySourceSelected(RepositorySource.DEFAULT))
        vm.sendAction(SettingsAction.GeneratorSourceSelected(GeneratorSource.DEFAULT))
        vm.sendAction(SettingsAction.SpeakerSourceSelected(SpeakerSource.DEFAULT))
        vm.sendAction(SettingsAction.ImageLoaderSourceSelected(ImageLoaderSource.DEFAULT))
        vm.sendAction(SettingsAction.FavoritesSourceSelected(FavoritesSource.DEFAULT))
        vm.sendAction(SettingsAction.HistorySourceSelected(HistorySource.DEFAULT))
        vm.sendAction(SettingsAction.PlaylistsSourceSelected(PlaylistsSource.DEFAULT))
        vm.sendAction(SageSettingsAction.BuildDateClicked)

        assertEquals(emptyList<Call>(), telemetry.calls, "the debug switches are not allowlisted")
    }

    @Test
    fun `picking a folder reports folder_added once`() = runTest {
        val telemetry = FakeTelemetry()
        val source = FakeLibrarySource()
        val vm = newViewModel(telemetry, librarySource = source)

        vm.sendAction(SettingsAction.FolderPicked("file:///music/PSX"))

        assertEquals(listOf("file:///music/PSX"), source.addedLocations)
        assertEquals(
            listOf<Call>(Call.Action(ChipboxAction.FOLDER_ADDED, null)),
            telemetry.calls,
        )
    }

    private fun oneSetting(name: ChipboxSetting, value: Enum<*>): List<Call> =
        listOf(Call.Action(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(name, value)))

    private fun newViewModel(
        telemetry: FakeTelemetry,
        consent: FakeTelemetryConsent = FakeTelemetryConsent(),
        librarySource: FakeLibrarySource = FakeLibrarySource(),
    ) = SettingsViewModel(
        capabilities = AppCapabilities(),
        settingsManager = FakeChipboxSettingsManager(),
        debugSettingsManager = FakeDebugSettingsManager(),
        repository = FakeRepository(emptyMap()),
        playbackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner = CountingScanner(),
        librarySource = librarySource,
        telemetryConsent = consent,
        appInfo = AppInfo(
            isDebug = false,
            versionName = "test",
            versionCode = 1,
            buildTimeMs = null,
            buildBranch = "test",
        ),
        stringProvider = FakeStringProvider.prefixed(joiner = ","),
        hatchet = BluntHatchet(),
        telemetry = telemetry,
        dispatchers = SageDispatchers.single(),
        generalSettingsManager = GeneralSettingsManager(FakeStorage()),
        sageDebugSettingsManager = SageDebugSettingsManager(FakeStorage()),
    )
}
