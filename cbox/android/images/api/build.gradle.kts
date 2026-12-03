plugins {
    alias(libs.plugins.sage.kmp)
}

// Android-specific placeholder-art plumbing: `BitmapGenerator` paints with `android.graphics` so
// recorded Paparazzi goldens stay byte-identical (SAGE's shared generator draws differently, so
// this one stays). The Coil logger is SAGE's `HatchetCoilLogger` from `images-coil`.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.images.api"
    }

    sourceSets {
        named("androidMain") {
            dependencies {
                implementation(libs.androidx.core.ktx)
                // ImageBitmap / asImageBitmap.
                implementation(libs.jetbrains.compose.ui)
            }
        }
    }
}
