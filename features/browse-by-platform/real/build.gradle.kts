plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.browseByPlatform.api)

                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.appcomm.api)
                implementation(projects.cbox.common.strings.api)
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.models.api)

                implementation(projects.features.gamesForPlatform.api)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.repository.fake)
            }
        }
    }
}
