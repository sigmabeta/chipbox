package net.sigmabeta.chipbox.common.appui.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.fake.FakeDebugSettingsManager
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.library.Library
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.telemetry.ScreenViewRecorder
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetryConsent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * [ChipboxAppUiViewModel] is a thin wrapper that exposes three [ChipboxSettingsManager] streams
 * as `StateFlow`s for `ChipboxTheme` to consume. The interesting bit is the font streams —
 * each one maps the persisted string through `ChipboxFont.fromStorageValue(it, DEFAULT_X)`, so
 * a null / unknown name surfaces as the documented default.
 */
private val testAppInfo = AppInfo(
    isDebug = false,
    versionName = "test",
    versionCode = 0,
    buildTimeMs = null,
    buildBranch = "test",
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChipboxAppUiViewModelTest {

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `themeMode seeds with the shared general settings manager's stored value`() = runTest {
        val general = GeneralSettingsManager(FakeStorage(mapOf("setting.general.theme" to "LIGHT")))
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, general = general)
        assertEquals(ThemeMode.LIGHT, vm.themeMode.first())
    }

    @Test
    fun `themeMode updates as the shared theme flow emits`() = runTest {
        val general = GeneralSettingsManager(FakeStorage())
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, general = general)
        assertEquals(ThemeMode.SYSTEM, vm.themeMode.first())

        general.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, vm.themeMode.first { it == ThemeMode.DARK })
    }

    @Test
    fun `null brand font name resolves to the documented default`() = runTest {
        // The mapper is `ChipboxFont.fromStorageValue(it, DEFAULT_BRAND)`. A persisted null
        // (the cold-install case) should land on DEFAULT_BRAND, not crash or return some
        // arbitrary first-alphabetical entry.
        val settings = FakeChipboxSettingsManager(initialBrandFont = null)
        val vm = viewModel(settings, FakeDebugSettingsManager(), testAppInfo)
        assertEquals(ChipboxFont.DEFAULT_BRAND, vm.brandFont.first())
    }

    @Test
    fun `unknown brand font name also resolves to the default`() = runTest {
        // Same mapping path: if the persisted string doesn't match any enum entry,
        // fromStorageValue returns the supplied default rather than throwing.
        val settings = FakeChipboxSettingsManager(initialBrandFont = "a-font-that-was-removed")
        val vm = viewModel(settings, FakeDebugSettingsManager(), testAppInfo)
        assertEquals(ChipboxFont.DEFAULT_BRAND, vm.brandFont.first())
    }

    @Test
    fun `valid brand font name round-trips to the matching enum`() = runTest {
        // Pick any enum entry and feed its name; the VM should resolve to that entry.
        val target = ChipboxFont.entries.first { it != ChipboxFont.DEFAULT_BRAND }
        val settings = FakeChipboxSettingsManager(initialBrandFont = target.name)
        val vm = viewModel(settings, FakeDebugSettingsManager(), testAppInfo)
        assertEquals(target, vm.brandFont.first())
    }

    @Test
    fun `null plain font name resolves to DEFAULT_PLAIN`() = runTest {
        val settings = FakeChipboxSettingsManager(initialPlainFont = null)
        val vm = viewModel(settings, FakeDebugSettingsManager(), testAppInfo)
        assertEquals(ChipboxFont.DEFAULT_PLAIN, vm.plainFont.first())
    }

    @Test
    fun `isDebugBuild mirrors the injected AppInfo`() = runTest {
        val debug = AppInfo(isDebug = true, versionName = "x", versionCode = 1, buildTimeMs = null, buildBranch = "b")
        val release = testAppInfo.copy(isDebug = false)
        assertTrue(
            viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), debug)
                .isDebugBuild,
        )
        assertEquals(
            false,
            viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), release)
                .isDebugBuild,
        )
    }

    @Test
    fun `forceFakeImages reflects the debug image-loader setting`() = runTest {
        val debug = FakeDebugSettingsManager(initialImageLoaderSource = ImageLoaderSource.FAKE)
        val vm = viewModel(FakeChipboxSettingsManager(), debug, testAppInfo)
        assertTrue(vm.forceFakeImages.first())

        debug.setImageLoaderSource(ImageLoaderSource.REAL)
        assertEquals(false, vm.forceFakeImages.first { !it })
    }

    @Test
    fun `currentRoute starts null and updates on setCurrentRoute`() = runTest {
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo)
        assertNull(vm.currentRoute.value)

        vm.setCurrentRoute("HomeTab")
        assertEquals("HomeTab", vm.currentRoute.value)

        vm.setCurrentRoute("LibraryTab/GameDetail:42")
        assertEquals("LibraryTab/GameDetail:42", vm.currentRoute.value)

        vm.setCurrentRoute(null)
        assertNull(vm.currentRoute.value)
    }

    @Test
    fun `handleEvent forwards events through effects`() = runTest {
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo)
        // Subscribe first so the SharedFlow has a collector when we emit — same pattern as
        // the screen sink/applyEffect collector wiring in production.
        val collected = async(start = CoroutineStart.UNDISPATCHED) { vm.effects.first() }
        vm.handleEvent(ChipboxEvent.RequestMiniPlayerVisibility(visible = false))
        val event = collected.await()
        assertTrue(event is ChipboxEvent.RequestMiniPlayerVisibility)
        assertEquals(false, event.visible)
    }

    @Test
    fun `handleEvent passes every event type through verbatim today`() = runTest {
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo)
        val ordered = listOf<SageEvent>(
            SageEvent.NavigateBack(source = "Test"),
            ChipboxEvent.OpenUrl("https://example.com"),
            ChipboxEvent.PickFolder,
            ChipboxEvent.RequestMiniPlayerVisibility(visible = true),
        )
        val collected = async(start = CoroutineStart.UNDISPATCHED) {
            vm.effects.take(ordered.size).toList()
        }
        ordered.forEach(vm::handleEvent)
        assertEquals(ordered, collected.await())
    }

    @Test
    fun `font flows update as the underlying settings stream emits`() = runTest {
        val settings = FakeChipboxSettingsManager(initialBrandFont = null, initialPlainFont = null)
        val vm = viewModel(settings, FakeDebugSettingsManager(), testAppInfo)

        val targetBrand = ChipboxFont.entries.first { it != ChipboxFont.DEFAULT_BRAND }
        settings.setBrandFont(targetBrand.name)
        assertEquals(targetBrand, vm.brandFont.first { it == targetBrand })

        val targetPlain = ChipboxFont.entries.last { it != ChipboxFont.DEFAULT_PLAIN }
        settings.setPlainFont(targetPlain.name)
        assertEquals(targetPlain, vm.plainFont.first { it == targetPlain })
    }

    @Test
    fun `a screen that stays is sent as its route key`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, telemetry)

        vm.onScreenShown(Library)
        advanceTimeBy(1.seconds)

        assertEquals(listOf<Any>(Library), telemetry.screenViews)
    }

    @Test
    fun `the tab a deep link passes through is not sent`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, telemetry)

        vm.onScreenShown(Library)
        advanceTimeBy(100.milliseconds)
        vm.onScreenShown(GameDetail(42))
        advanceTimeBy(1.seconds)

        assertEquals(listOf<Any>(GameDetail(42)), telemetry.screenViews)
    }

    @Test
    fun `a screen pushed without a route key is not sent`() = runTest {
        val telemetry = FakeTelemetry()
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, telemetry)

        vm.onScreenShown(null)
        advanceTimeBy(1.seconds)

        assertEquals(emptyList(), telemetry.screenViews)
    }

    @Test
    fun `a playback error is shown as a snackbar naming the track`() = runTest {
        val director = FakeDirector()
        val vm = viewModel(FakeChipboxSettingsManager(), FakeDebugSettingsManager(), testAppInfo, director = director)
        val shown = async(start = CoroutineStart.UNDISPATCHED) { vm.effects.take(2).toList() }

        director.emitErrorSink(PlayerErrorEvent(PlaybackError(PlaybackErrorReason.TRACK_FAILED, "detail"), schala))
        director.emitErrorSink(PlayerErrorEvent(PlaybackError(PlaybackErrorReason.NO_TRACK_TO_PLAY, "detail"), null))

        assertEquals(
            listOf("Schala: PLAYBACK_ERROR_TRACK_FAILED", "PLAYBACK_ERROR_NO_TRACK_TO_PLAY"),
            shown.await().map { (it as SageEvent.ShowSnackbar).message },
        )
    }

    private val schala = Track(
        id = 1L,
        path = "/library/schala.spc",
        source = "test",
        title = "Schala",
        trackLengthMs = 60_000L,
        trackNumber = 1,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private fun viewModel(
        settings: ChipboxSettingsManager,
        debug: DebugSettingsManager,
        appInfo: AppInfo,
        telemetry: FakeTelemetry = FakeTelemetry(),
        general: GeneralSettingsManager = GeneralSettingsManager(FakeStorage()),
        director: FakeDirector = FakeDirector(),
    ) = ChipboxAppUiViewModel(
        settings,
        general,
        debug,
        appInfo,
        BluntHatchet(),
        ScreenViewRecorder(telemetry, FakeTelemetryConsent()),
        director,
        FakeStringProvider.ids(),
    )
}
