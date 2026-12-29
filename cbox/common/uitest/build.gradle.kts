import org.jetbrains.kotlin.gradle.plugin.KotlinDependencyHandler

plugins {
    alias(libs.plugins.sage.kmp)
    // The generic UI-test rails — Compose compiler + JetBrains Compose plugin, the on-device
    // (`withDeviceTest`) Android half, the canonical `src/jvmTest` specs mirrored onto
    // androidDeviceTest, and the compose-test + instrumentation deps — live in this sage convention
    // plugin (a sage-wide capability, not chipbox-specific). The app-specific harness deps stay below.
    alias(libs.plugins.sage.compose.uitest)
    // Metro compiler plugin — lets the test source sets declare a @DependencyGraph (the
    // TestAppGraph that hosts real screens over fake bindings). AppScope + the metrox ViewModel
    // multibindings come from the deps below, not the sage.di mixin (which targets non-KMP bases).
    alias(libs.plugins.metro)
    alias(chipbox.plugins.kmp.test)
}

// The harness's app-specific dependencies. The shared specs in src/jvmTest compile into BOTH the
// jvmTest (unit-test tree) and androidDeviceTest (instrumented tree) source sets, and those trees
// share no dependsOn (KMP forbids it across trees), so each must carry the same classpath. Applied
// to both below. appui.api api-exposes every feature `:real` VM, so the Metro graph must satisfy all
// their deps — hence the fakes + leaf bindings.
val harnessDependencies: KotlinDependencyHandler.() -> Unit = {
    implementation(projects.cbox.common.appui.api)
    implementation(projects.cbox.common.capabilities.api)
    implementation(projects.cbox.common.webroutes)
    implementation(libs.sage.common.ui.tabShell)
    implementation(projects.features.gameDetail.real)
    implementation(projects.features.gameDetail.api)
    implementation(projects.features.artistDetail.api)
    implementation(projects.features.favorites.api)
    implementation(projects.features.playlists.api)
    implementation(projects.features.playlistDetail.api)
    implementation(projects.cbox.common.repository.api)
    implementation(projects.cbox.common.repository.fake)
    implementation(projects.cbox.common.history.api)
    implementation(projects.cbox.common.history.fake)
    implementation(projects.cbox.common.favorites.api)
    implementation(projects.cbox.common.favorites.fake)
    implementation(projects.cbox.common.playlists.api)
    implementation(projects.cbox.common.playlists.fake)
    implementation(projects.cbox.common.player.common.api)
    implementation(projects.cbox.common.player.director.api)
    implementation(projects.cbox.common.player.director.fake)
    implementation(projects.cbox.common.settings.api)
    implementation(projects.cbox.common.settings.fake)
    implementation(projects.cbox.common.notif.api)
    implementation(projects.cbox.common.notif.fake)
    implementation(projects.cbox.common.contentsource.api)
    implementation(projects.cbox.common.contentsource.fake)
    implementation(projects.cbox.common.scanner.api)
    implementation(projects.cbox.common.scanner.fake)
    implementation(projects.cbox.common.debug.api)
    implementation(projects.cbox.common.debug.fake)
    implementation(projects.cbox.common.debug.real)
    implementation(libs.sage.common.debug)
    implementation(libs.sage.common.settings.general)
    implementation(libs.sage.testing.testSupport)
    implementation(projects.cbox.common.debugInfo.api)
    implementation(projects.cbox.common.debugInfo.fake)
    implementation(libs.sage.common.crash)
    // Telemetry fakes: the shell records screen_views and Settings reads/writes the consent setting.
    implementation(projects.cbox.common.telemetry)
    implementation(libs.okio.fakefilesystem)
    implementation(projects.cbox.common.models.api)
    implementation(projects.cbox.common.ui.list.api)
    implementation(projects.cbox.common.ui.components.api)
    implementation(projects.cbox.common.ui.freeform.api)
    implementation(projects.cbox.common.ui.chrome.api)
    implementation(projects.cbox.common.ui.theme.api)
    implementation(projects.cbox.common.appcomm.api)
    implementation(projects.cbox.common.strings.api)
    // Real string provider (composeResources-backed) so screens render actual text — section headers
    // ("Songs"/"Artists"/"Games") are asserted on. Preloaded via SAGE's loadStringTable, so no
    // in-composition resource reads (the reason the old stub existed).
    implementation(projects.cbox.common.strings.real)
    implementation(libs.sage.testing.uitestHarness)
    implementation(libs.sage.common.di)
    implementation(libs.sage.common.coroutines)
    implementation(libs.sage.common.viewmodel.factory)
    implementation(libs.sage.common.logging)
    implementation(libs.sage.common.appinfo)
    implementation(libs.sage.common.ui.strings)
    implementation(libs.sage.common.ui.stringResources)
    implementation(libs.sage.common.ui.perfCompose)
    implementation(libs.metrox.viewmodel)
    implementation(libs.metrox.viewmodel.compose)
    // The shell's entries drive a LifecycleResumeEffect; real windows provide a LocalLifecycleOwner
    // but the bare runComposeUiTest scene doesn't, so the harness provides a resumed one itself.
    implementation(libs.androidx.lifecycle.runtimeCompose)
}

// `-Pchipbox.uitest.actionDelayMs=1500` keeps working next to SAGE's own property name.
sageComposeUiTest {
    propertyPrefix("chipbox.uitest")
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.uitest"
    }

    sourceSets {
        named("jvmTest") {
            dependencies { harnessDependencies() }
        }

        named("androidDeviceTest") {
            dependencies {
                harnessDependencies()
                // Drives the system permission UI the folder picker's prompt opens on a device.
                implementation(libs.androidx.test.uiautomator)
                // Edge-to-edge window setup and root-window IME insets for the device IME spec.
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.core.ktx)
            }
        }
    }
}
