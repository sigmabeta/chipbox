plugins {
    alias(libs.plugins.sage.android)
    alias(libs.plugins.sage.compose.android)
}

android {
    namespace = "net.sigmabeta.chipbox.ui.previews"
}

dependencies {
    implementation(projects.cbox.android.ui.theme.api)
    implementation(projects.cbox.common.ui.components.api)
    implementation(projects.cbox.common.strings.real)
    implementation(projects.cbox.common.strings.api)
    implementation(projects.cbox.common.models.api)

    implementation(libs.sage.common.list)
    implementation(libs.sage.common.ui.listScreens)
    implementation(libs.sage.common.appcomm)
    implementation(libs.sage.common.ui.strings)
    implementation(libs.sage.common.ui.components)
    implementation(libs.sage.common.ui.settingsScreen)
    implementation(libs.sage.common.logging)
    // SAGE's screenshot harness: device matrix, ScreenshotTest, list previews, DevicePreviews. It is
    // `api` because the screenshot modules write their tests against it and reach it through here.
    api(libs.sage.testing.screenshotHarness)
    implementation(libs.sage.common.ui.perfCompose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
}
