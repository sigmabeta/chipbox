plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.debug.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.debug.api)

                api(libs.sage.common.settings.general)
                implementation(libs.sage.common.storage.common)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.common.debug)
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
