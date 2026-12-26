plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.player.common"
    }

    // Only sage.kmp.js creates the JS target, so configure it only when JS is on.
    if (providers.gradleProperty("sage.js").orNull.toBoolean()) {
        js {
            nodejs {
                testTask {
                    // LoopDetectorTest scans a fixed 5-minute stream; the default 30 s timeout is
                    // too tight on a loaded CI runner.
                    useMocha {
                        timeout = "2 minutes"
                    }
                }
            }
        }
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
