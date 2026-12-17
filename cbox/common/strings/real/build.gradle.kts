plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.sage.compose.kmp)
    // Compose Multiplatform for the string-resource codegen (Res.allStringResources). This is the
    // SINGLE source of string values (src/commonMain/composeResources/values/*.xml) for every platform.
    alias(libs.plugins.sage.compose.resources)
    // Only for `compose.desktop.currentOs`: jvmTest loads the real string table and Compose's
    // getString asks Skiko for the system theme.
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.strings.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.strings.api)
                implementation(libs.jetbrains.compose.resources)
            }
        }

        named("jvmTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.sage.common.ui.stringResources)
                implementation(libs.sage.testing.testSupport)
                implementation(compose.desktop.currentOs)
            }
        }
    }
}

sageComposeResources {
    resourcePackage("net.sigmabeta.chipbox.common.strings.real.generated.resources")
}
