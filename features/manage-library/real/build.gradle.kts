plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

// SAGE's Manage Library screen (:common:library-screens) over Chipbox's library folders.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.manageLibrary.api)

                implementation(libs.sage.common.library.screens)
                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.contentsource.api)
                implementation(projects.cbox.common.telemetry)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.contentsource.fake)
            }
        }
    }
}
