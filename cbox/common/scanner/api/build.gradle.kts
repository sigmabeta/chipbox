plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.scanner.api"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.models.api)
                api(libs.kotlinx.coroutines.core)
                // asLibraryScanner() returns SAGE's LibraryScanner, with counts and failures in Chipbox's words.
                api(libs.sage.common.library.scan)
                api(projects.cbox.common.strings.api)

                implementation(libs.sage.common.logging)
            }
        }
        named("commonTest") {
            dependencies {
                implementation(projects.cbox.common.scanner.fake)
            }
        }
    }
}
