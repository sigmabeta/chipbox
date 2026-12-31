plugins {
    alias(libs.plugins.sage.kmp)
}

// The LibrarySource over a local file system, shared by every target that has one (Android, desktop, CLI,
// server). All I/O goes through an injected okio FileSystem, so there is no per-platform code.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.contentsource.file.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.contentsource.api)
                implementation(libs.okio)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.okio.fakefilesystem)
            }
        }
    }
}
