plugins {
    alias(chipbox.plugins.feature.api)
    alias(chipbox.plugins.kmp.test)
}

// State/action types live in :api; declare the public surface they expose.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.models.api)
                api(projects.cbox.common.strings.api)
                api(projects.cbox.common.appcomm.api)
                api(libs.sage.common.appcomm)
                api(libs.sage.common.ui.components)
                implementation(libs.sage.common.time)
                api(libs.sage.common.images)
                api(libs.sage.common.list)
                api(libs.sage.common.ui.iconsApi)
                api(libs.kotlinx.collections.immutable)
                api(libs.sage.common.ui.strings)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
