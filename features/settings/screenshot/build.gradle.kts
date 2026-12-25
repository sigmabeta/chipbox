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
    // Shared settings screen state/contribution and its About rows.
    implementation(libs.sage.common.ui.settingsScreen)
    implementation(libs.sage.common.settings.general)
    implementation(libs.sage.common.appinfo)
}
