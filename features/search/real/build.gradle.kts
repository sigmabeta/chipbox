plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
    // Only for `compose.desktop.currentOs` and Compose's ui-test artifact: jvmTest renders SearchContent.
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.search.api)

                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.ui.components.api)
                implementation(projects.cbox.common.appcomm.api)
                implementation(projects.cbox.common.strings.api)
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.models.api)
                implementation(projects.cbox.common.player.common.api)
                implementation(projects.cbox.common.player.director.api)
                implementation(projects.features.gameDetail.api)
                implementation(projects.features.artistDetail.api)
                implementation(projects.cbox.common.telemetry.api)

                implementation(libs.sage.common.appcomm)
                implementation(libs.sage.common.images)
                implementation(libs.sage.common.ui.components)
                implementation(libs.sage.common.search)
                implementation(libs.sage.common.ui.searchScreen)
                implementation(libs.kotlinx.collections.immutable)
                implementation(libs.sage.common.ui.strings)
                implementation(libs.jetbrains.compose.material.icons.extended)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.repository.fake)
                implementation(projects.cbox.common.player.director.fake)
                implementation(projects.cbox.common.telemetry.fake)
            }
        }

        // Not commonTest: Compose UI tests need Skiko, which the Node test runner cannot load.
        named("jvmTest") {
            dependencies {
                implementation(libs.jetbrains.compose.ui.test)
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.collections.immutable)
            }
        }
    }
}
