plugins {
    alias(chipbox.plugins.feature.real)
    alias(chipbox.plugins.kmp.test)
}

// SAGE's folder picker (:common:library-screens) over Chipbox's library folders and scanner, behind SAGE's request for
// file access. The storage volumes are bound per platform; each app's DI module binds the FileSystem.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.features.folderPicker.api)

                implementation(libs.sage.common.library.screens)
                implementation(libs.sage.common.ui.libraryComposables)
                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.strings.api)
                implementation(projects.cbox.common.contentsource.api)
                implementation(projects.cbox.common.scanner.api)
                implementation(projects.cbox.common.telemetry)
                implementation(libs.okio)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(projects.cbox.common.contentsource.fake)
                implementation(projects.cbox.common.scanner.fake)
                implementation(libs.okio.fakefilesystem)
            }
        }
    }
}
