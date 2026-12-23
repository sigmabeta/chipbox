import net.sigmabeta.sage.plugins.components.namespaceFromPath

plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.sage.compose.kmp)
    alias(libs.plugins.metro)
    alias(chipbox.plugins.kmp.test)
    // Only for Compose's ui-test artifact and `compose.desktop.currentOs`: jvmTest composes the
    // list-inset provider (PlayerStatusListInsetTest).
    alias(libs.plugins.compose.multiplatform)
}

// Promoted from sage.android → sage.kmp so the same `ChipboxAppUi()` composable drives the
// Android `MainActivity` and the JVM `DesktopMain.kt`. SAGE's tab shell and Voyager are both
// cross-platform; the Android-only pieces of the old
// `buildOuterSink` (Intent.ACTION_VIEW, ClipboardManager) became platform-callback parameters
// in [ChipboxAppUi], filled in by each app entry point.
kotlin {
    android {
        namespace = namespaceFromPath()
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                // PlayerStatusViewModel + the feature `:real` modules below need `api()` (not
                // `implementation()`) so their @ContributesIntoMap VMs are aggregated into the
                // host app's Metro graph (ChipboxAppGraph / JvmChipboxGraph) when the app
                // module compiles. Gradle's `implementation` hides transitive types from
                // second-level consumers — Metro's FIR pass then doesn't see those hints in
                // the app module. Promoting to `api` re-exposes them. Discovered when
                // LibraryViewModel started crashing at runtime with `Unknown model class`.
                api(projects.cbox.common.playerStatus.api)
                // The browser-history seam (BrowserNavigation / ShellNavigation) is SAGE's; both appear in
                // ChipboxAppUi's signature.
                api(libs.sage.common.web.shell)
                implementation(projects.cbox.common.ui.chrome.api)
                implementation(projects.cbox.common.ui.components.api)
                implementation(projects.cbox.common.ui.list.api)
                // Reads the platform LocalLifecycleOwner to feed LocalScreenLifecycleOwner (the
                // owner the screen entries observe for foreground/background).
                implementation(libs.androidx.lifecycle.runtimeCompose)
                implementation(projects.cbox.common.appcomm.api)
                // Host capability policy (which surfaces this installation exposes), seeded by each
                // app graph. The shell reads it to refuse blocked destinations.
                implementation(projects.cbox.common.capabilities.api)
                // ChipboxTelemetry: the shell records one screen_view per visible screen.
                implementation(projects.cbox.common.telemetry.api)
                // The route<->URL codec's pure home — it owns the shared `allowsNavigation`
                // policy so the shell and the browser decoder cannot drift.
                implementation(projects.cbox.common.webroutes)
                implementation(projects.cbox.common.strings.api)
                // Shared `ChipboxTheme()` — multiplatform. The Android-side `AppTheme()`
                // wrapper in `cbox/android/ui/theme/api` was thin syntactic sugar and is
                // no longer referenced from this module.
                implementation(projects.cbox.common.ui.theme.api)
                // ChipboxSettingsManager + ThemeMode — read by ChipboxAppUiViewModel to pick
                // the light/dark color scheme passed into ChipboxTheme.
                implementation(projects.cbox.common.settings.api)
                // Director.errorEvents(): ChipboxAppUiViewModel shows playback errors in the app's snackbar.
                implementation(projects.cbox.common.player.director.api)
                implementation(projects.cbox.common.player.common.api)
                // DebugSettingsManager + ImageLoaderSource — read by ChipboxAppUiViewModel to drive
                // LocalForceFakeImages (the debug "image loader = fake" switch).
                implementation(projects.cbox.common.debug.api)
                // GeneralSettingsManager + ThemeMode — read by ChipboxAppUiViewModel to pick
                // the light/dark color scheme passed into ChipboxTheme.
                implementation(libs.sage.common.settings.general)
                // AppInfo.isDebug — read by ChipboxAppUiViewModel so debug builds swap the
                // primary/secondary palette (ChipboxTheme.swapPrimaryAndSecondary).
                implementation(libs.sage.common.appinfo)
                // Needed for `GamesForPlatformDeepScreen(val platform: Platform)` — the typed
                // Voyager Screen that carries the route arg now that AndroidX nav's typesafe
                // routing is gone.
                implementation(projects.cbox.common.models.api)

                // Each feature's `:real` already `api()`s its own `:api`, so depending on `:real`
                // alone transitively exposes the `:api` nav markers (Home, GameDetail, …) that
                // ChipboxScreens references. `api(real)` (not implementation) so every feature's
                // @ContributesIntoMap VM aggregates into ChipboxAppGraph / JvmChipboxGraph.
                api(projects.features.home.real)
                api(projects.features.library.real)
                api(projects.features.folderPicker.real)
                api(projects.features.manageLibrary.real)
                api(projects.features.rescanStatus.real)
                api(projects.features.nowPlaying.real)
                // playback-status is plain `sage.kmp` now (the old debug=real/release=fake variant
                // split Metro 1.1.1 couldn't aggregate is gone); the debug gate lives in Settings'
                // `shouldShowDebug` section, not a build variant.
                api(projects.features.playbackStatus.real)
                // Debug-only error log reached from that same Settings debug section.
                api(projects.features.errorLog.real)
                // Debug-only crash log (persisted fatal exceptions), same Settings debug section.
                api(projects.features.crashLog.real)
                // Debug-only component gallery, reached from the same Settings debug section.
                api(projects.features.componentLibrary.real)
                api(projects.features.search.real)
                api(projects.features.settings.real)
                api(projects.features.browseAllTracks.real)
                api(projects.features.browseByArtist.real)
                api(projects.features.browseByGame.real)
                api(projects.features.browseByPlatform.real)
                api(projects.features.favorites.real)
                api(projects.features.playlists.real)
                api(projects.features.playlistDetail.real)
                api(projects.features.gamesForPlatform.real)
                api(projects.features.gameDetail.real)
                api(projects.features.artistDetail.real)
                api(projects.features.tracksForArtist.real)

                // `sage.di.android` plugin auto-included this; the sage.kmp + metro combo
                // doesn't, so it's explicit here. Needed for `ChipboxAppUiViewModel`'s
                // `@ContributesIntoMap(AppScope::class)`.
                implementation(libs.sage.common.di)
                implementation(libs.sage.common.ui.listScreens)
                // showSageSnackbar: the outer sink shows SageEvent.ShowSnackbar through it.
                implementation(libs.sage.common.ui.composables)
                implementation(libs.sage.common.ui.iconsReal)

                // SAGE's tab shell: the tabs, one Voyager back stack per tab, the rail/bottom bar,
                // top bar, mini-player overlay, insets and the Back policy. Chipbox supplies its
                // tabs, screens and top-bar options.
                implementation(libs.sage.common.ui.tabShell)
                implementation(libs.sage.common.ui.navScaffold)
                // Screens are Voyager `Screen`s pushed onto the shell's per-tab navigators.
                implementation(libs.voyager.navigator)
                // SAGE's Voyager plumbing: LocalScreenLifecycleOwner, which the app provides for
                // ScreenLifecycleEffect.
                implementation(libs.sage.common.ui.voyager)
                implementation(libs.metrox.viewmodel)
                implementation(libs.metrox.viewmodel.compose)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.settings.fake)
                implementation(projects.cbox.common.debug.fake)
                implementation(projects.cbox.common.telemetry.fake)
                implementation(projects.cbox.common.player.director.fake)
            }
        }
        // OuterSinkTest checks its event table against ChipboxEvent's sealed subclasses;
        // PlayerStatusListInsetTest composes the list-inset provider.
        named("jvmTest") {
            dependencies {
                implementation(libs.kotlin.reflect)
                implementation(libs.jetbrains.compose.ui.test)
                implementation(compose.desktop.currentOs)
            }
        }
    }
}

// appui's commonMain has top-level `staticCompositionLocalOf` declarations (LocalChipboxShellHost)
// and Compose types throughout. Those force the Material3 / Compose UI runtime to link at class-init on Kotlin/JS — which
// drags Skiko, whose JS distribution ships only browser/WASM builds, not a Node loader. The
// VM is fully covered by jvmTest; jsTest on every other module guards the cross-platform
// contract. Disable jsTest here rather than restructure the host-UI module.
//
// Today ChipboxAppUiViewModel just stitches together three settings flows — small enough that
// jvm coverage alone is fine. If it ever grows real logic (route stack reducers, app-lifecycle
// gating, anything subtle enough that JS-vs-JVM divergence could bite), carve the VM out into
// its own pure-Kotlin sibling (`cbox/common/appui/vm`) so it can be tested on JS too.
tasks.matching { it.name == "jsTest" || it.name == "jsNodeTest" }.configureEach { enabled = false }
