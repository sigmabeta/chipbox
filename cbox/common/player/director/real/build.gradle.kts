plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.player.director.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.player.director.api)

                implementation(projects.cbox.common.player.common.api)
                implementation(projects.cbox.common.player.generator.api)
                implementation(projects.cbox.common.player.speaker.api)
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.playlists.api)
                implementation(projects.cbox.common.favorites.api)
                implementation(projects.cbox.common.settings.api)
                api(libs.kotlinx.coroutines.core)
                implementation(libs.sage.common.logging)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(projects.cbox.common.player.generator.fake)
                implementation(projects.cbox.common.player.speaker.fake)
                implementation(projects.cbox.common.repository.fake)
                implementation(projects.cbox.common.playlists.fake)
                implementation(projects.cbox.common.favorites.fake)
                implementation(projects.cbox.common.settings.fake)
                // The persister runs over the real director in RealDirectorRestoreFailureTest.
                implementation(projects.cbox.common.player.persistence.real)
                implementation(projects.cbox.common.player.persistence.fake)
            }
        }

        named("jvmTest") {
            dependencies {
                // RealDirectorHungOutputTest runs the director over the real speaker.
                implementation(projects.cbox.common.player.speaker.real)
                implementation(libs.sage.common.audio.output.fake)
                // RealDirectorLoopSearchTest runs it over the real generator, cache and buffers.
                implementation(projects.cbox.common.player.generator.real)
                implementation(projects.cbox.common.player.buffer.real)
            }
        }
    }
}
