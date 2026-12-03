plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.sage.compose.kmp)
    // Compose Multiplatform for the string-resource codegen (Res.allStringResources). This is the
    // SINGLE source of string values (src/commonMain/composeResources/values/*.xml) for every platform.
    alias(libs.plugins.sage.compose.resources)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.strings.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.strings.api)
                implementation(libs.sage.common.ui.strings)
                implementation(libs.jetbrains.compose.resources)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

sageComposeResources {
    resourcePackage("net.sigmabeta.chipbox.common.strings.real.generated.resources")
}
