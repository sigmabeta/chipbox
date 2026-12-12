plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.artistDetail.api)

                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.appcomm.api)
                implementation(projects.cbox.common.strings.api)
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.favorites.api)
                implementation(projects.cbox.common.models.api)
                implementation(projects.cbox.common.player.common.api)
                implementation(projects.cbox.common.player.director.api)
                implementation(projects.cbox.common.telemetry.api)

                implementation(projects.features.gameDetail.api)
                implementation(projects.features.playlists.api)
                implementation(projects.features.tracksForArtist.api)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.repository.fake)
                implementation(projects.cbox.common.favorites.fake)
                implementation(projects.cbox.common.player.director.fake)
                implementation(projects.cbox.common.telemetry.fake)
            }
        }
    }
}
