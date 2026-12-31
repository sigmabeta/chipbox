plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

// SAGE's scan status screen (:common:library-screens) over Chipbox's scanner.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.rescanStatus.api)

                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.scanner.api)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.scanner.fake)
                implementation(projects.cbox.common.strings.api)
            }
        }
    }
}
