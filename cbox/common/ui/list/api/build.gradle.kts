import net.sigmabeta.sage.plugins.components.namespaceFromPath

plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.sage.compose.kmp)
    alias(chipbox.plugins.kmp.test)
    // Only for Compose's ui-test artifact and `compose.desktop.currentOs`: jvmTest renders
    // ChipboxListEntry on the desktop host.
    alias(libs.plugins.compose.multiplatform)
}

// ChipboxListViewModel + ChipboxListEntry both live in commonMain — ChipboxListEntry is the
// Compose scaffolding that binds a list VM to sage's GridScreen / ListScreen (also commonMain).
kotlin {
    android {
        namespace = namespaceFromPath()
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.sage.common.list)
                api(libs.sage.common.appcomm)
                api(libs.sage.common.ui.strings)
                api(libs.sage.common.ui.components)
                api(libs.sage.common.logging)
                api(libs.androidx.lifecycle.viewmodel)
                // SAGE's ScreenLifecycleEffect feeds the lifecycle → active-VM Resume/Pause dispatch.
                implementation(libs.sage.common.ui.voyager)
                api(projects.cbox.common.appcomm.api)

                implementation(libs.sage.common.ui.listScreens)
                implementation(libs.sage.common.ui.navScaffold)
                implementation(projects.cbox.common.ui.chrome.api)
                implementation(projects.cbox.common.ui.components.api)
            }
        }
        // Not commonTest: Compose UI tests need Skiko, which the Node test runner cannot load.
        named("jvmTest") {
            dependencies {
                implementation(libs.jetbrains.compose.ui.test)
                implementation(compose.desktop.currentOs)
                implementation(projects.cbox.common.ui.chrome.api)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
