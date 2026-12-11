plugins {
    alias(libs.plugins.sage.screenshot)
}

sageScreenshot {
    previews(":cbox:android:ui:previews")
    // Compose resources the previews read, so Paparazzi renders real strings and fonts.
    resources(":cbox:common:strings:real", ":cbox:common:ui:fonts:real")
    implementation(projects.cbox.common.models.api)
}

dependencies {
    implementation(projects.features.search.real)

    // SearchContent's signature exposes ImmutableList<ListModel> (search renders its own
    // custom screen rather than going through ListScreenPreview).
    implementation(libs.sage.common.ui.components)
}
