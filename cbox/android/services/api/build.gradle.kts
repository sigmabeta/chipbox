import net.sigmabeta.sage.plugins.components.namespaceFromPath

plugins {
    alias(libs.plugins.sage.android)
    alias(libs.plugins.sage.di)
}

android {
    namespace = namespaceFromPath()

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api(libs.androidx.media3.session)

    implementation(projects.cbox.android.artworkprovider.api)
    implementation(projects.cbox.common.history.api)
    implementation(projects.cbox.common.player.common.api)
    implementation(projects.cbox.common.player.director.api)
    implementation(projects.cbox.common.player.persistence.api)
    implementation(projects.cbox.common.repository.api)
    implementation(projects.cbox.common.strings.api)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(projects.cbox.common.player.director.fake)
    testImplementation(libs.sage.testing.testSupport)
    testImplementation(chipbox.robolectric)
}
