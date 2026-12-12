plugins {
    alias(libs.plugins.sage.screenshot)
}

sageScreenshot {
    previews(":cbox:android:ui:previews")
    // Compose resources the previews read, so Paparazzi renders real strings and fonts.
    resources(":cbox:common:strings:real", ":cbox:common:ui:fonts:real")
}

dependencies {
    implementation(projects.features.settings.api)
    // SettingsState.appInfo: the About rows read the version from it.
    implementation(libs.sage.common.appinfo)
}
