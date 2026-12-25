plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.player.common"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.sage.common.logging)
                // VolumeProcessor's ramp, per-frame application and 16-bit clamp.
                implementation(libs.sage.common.audio.gain)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
