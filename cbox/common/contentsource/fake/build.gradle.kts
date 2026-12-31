plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

// SAGE's fake library folder source as a LibrarySource. Depend on it from test source sets only.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.contentsource.fake"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.contentsource.api)
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
