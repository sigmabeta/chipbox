plugins {
    alias(libs.plugins.sage.kmp)
}

// Production Speaker implementations over SAGE's audio outputs: the shared AudioOutputSpeaker
// (jvmSharedMain, src/main/java) bridges BaseSpeaker's push loop to a pull-based AudioOutput, and
// each platform binds its output — Oboe on Android (androidMain), javax.sound SourceDataLine on the
// JVM/desktop (jvmMain). Each platform's DI picks its own; no expect/actual needed.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.player.speaker.real"

        // The instrumented test that plays through the real speaker on a phone. The gate only compiles it.
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.player.speaker.api)
                api(projects.cbox.common.player.buffer.api)
                api(libs.sage.common.audio.output.api)
                implementation(libs.sage.common.audio.output.real)
                implementation(projects.cbox.common.player.resampler.api)
                implementation(projects.cbox.common.settings.api)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.sage.common.logging)
            }
        }

        named("jvmSharedTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.sage.common.audio.output.fake)
                implementation(libs.sage.testing.testSupport)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        named("androidDeviceTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(projects.cbox.common.player.buffer.real)
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.ext.junit)
            }
        }
    }
}
