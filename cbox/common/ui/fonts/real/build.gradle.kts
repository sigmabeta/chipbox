plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.sage.compose.kmp)
    // Compose Multiplatform for the `Res.font.*` codegen over the .otf files under
    // `src/commonMain/composeResources/font/`. Sibling :api is pure Kotlin (the enum metadata only)
    // so consumers that only carry a ChipboxFont don't drag Compose-Resources (and Skiko) in.
    alias(libs.plugins.sage.compose.resources)
}

// Compose binding for ChipboxFont. Holds the 18 .otf assets, the generated `Res.font.*`
// accessors, and the [ChipboxFont.resource] / [ChipboxFont.toFontFamily] extensions. Apply
// this module only where Compose UI is also in scope (e.g. cbox/common/ui/theme/api).
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.ui.fonts.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.ui.fonts.api)
                api(libs.jetbrains.compose.resources)
            }
        }
    }
}

sageComposeResources {
    resourcePackage("net.sigmabeta.chipbox.common.ui.fonts.real.generated.resources")
}
