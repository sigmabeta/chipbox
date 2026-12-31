plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.contentsource.api"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                // LibrarySource is SAGE's LibraryFolderSource plus the bytes of its files.
                api(libs.sage.common.library.folders)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
