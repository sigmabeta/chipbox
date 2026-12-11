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
    implementation(projects.features.home.api)

    // Home previews build sage list models (GridImageListModel) inline because each
    // HomeModule owns its own item construction — without this, only the State pipeline
    // (transitively available through :previews) would be visible.
    implementation(libs.sage.common.ui.components)
    // ChipboxAction (HomeAction's parent) — without it the compiler can't see GameClicked
    // is-a SageAction when assigning it as a click action.
    implementation(projects.cbox.common.appcomm.api)
    // NowPlayingHomeCardListModel — chipbox-specific ListModel used by the NowPlayingHomeModule
    // preview alongside sage's stock ListModel set.
    implementation(projects.cbox.common.ui.components.api)
}
