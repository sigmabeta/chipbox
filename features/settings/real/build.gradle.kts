plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

// SettingsViewModel is commonMain now (its deps are all KMP); the build-date java.time formatting
// became the formatLongDate expect/actual (jvm java.time + jsMain stub). SettingsRoute stays a
// commonMain `expect` with platform actuals for the folder picker behind ChipboxEvent.PickFolder:
// androidMain (SAF OpenDocumentTree), jvmMain (push the in-app :features:folder-picker screen —
// replaces the old Swing JFileChooser), and an enforcement-only jsMain stub that just forwards
// events.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.settings.api)

                implementation(libs.sage.common.ui.settingsScreen)
                implementation(libs.sage.common.settings.general)
                implementation(libs.sage.common.coroutines)
                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.ui.chrome.api)
                implementation(libs.sage.common.list)
                implementation(libs.sage.common.ui.listScreens)
                implementation(libs.sage.common.ui.voyager)
                implementation(projects.cbox.common.ui.fonts.api)
                implementation(projects.cbox.common.appcomm.api)
                // Host-policy flags (library administration, debug surfaces) shared with Home and
                // the shell; the browser binds them off.
                implementation(projects.cbox.common.capabilities.api)
                implementation(projects.cbox.common.strings.api)
                implementation(projects.cbox.common.settings.api)
                implementation(projects.cbox.common.debug.api)
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.history.api)
                implementation(projects.cbox.common.scanner.api)
                implementation(projects.cbox.common.contentsource.api)
                // TelemetryConsent backs the Settings → Privacy toggle.
                implementation(projects.cbox.common.telemetry.api)
                // PlaybackStatus route key for SettingsAction.PlaybackStatusClicked -> NavigateTo.
                implementation(projects.features.playbackStatus.api)
                // ErrorLog route key for SettingsAction.ErrorLogClicked -> NavigateTo.
                implementation(projects.features.errorLog.api)
                // CrashLog route key for SettingsAction.CrashLogClicked -> NavigateTo.
                implementation(projects.features.crashLog.api)
                // ComponentLibrary route key for SettingsAction.ComponentLibraryClicked -> NavigateTo.
                implementation(projects.features.componentLibrary.api)
                // ManageLibrary route key for SettingsAction.ManageLibraryClicked -> NavigateTo.
                implementation(projects.features.manageLibrary.api)
                // RescanStatus route key — navigated to when a scan starts / from the in-progress row.
                implementation(projects.features.rescanStatus.api)

                implementation(libs.sage.common.appinfo)
                implementation(libs.sage.common.ui.components)
                implementation(libs.sage.common.time)
                implementation(libs.kotlinx.collections.immutable)
            }
        }
        named("androidMain") {
            dependencies {
                // FolderPicker route key — Android now pushes the in-app picker (raw-path + All
                // Files Access) instead of launching SAF OpenDocumentTree.
                implementation(projects.features.folderPicker.api)
            }
        }
        named("jvmMain") {
            dependencies {
                // FolderPicker route key — the JVM actual routes PickFolder to it instead of
                // launching JFileChooser.
                implementation(projects.features.folderPicker.api)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.settings.fake)
                implementation(projects.cbox.common.debug.fake)
                implementation(projects.cbox.common.repository.fake)
                implementation(projects.cbox.common.history.fake)
                implementation(projects.cbox.common.scanner.fake)
                implementation(projects.cbox.common.contentsource.fake)
                implementation(projects.cbox.common.telemetry.fake)
            }
        }
    }
}
