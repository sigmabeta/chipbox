plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

// ViewModel/State + the ErrorLogRoute composable are all commonMain.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.errorLog.api)

                implementation(projects.cbox.common.appcomm.api)
                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.strings.api)

                implementation(libs.sage.common.ui.components)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
