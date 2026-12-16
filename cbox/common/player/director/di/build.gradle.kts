plugins {
    alias(libs.plugins.sage.jvm)
    alias(libs.plugins.sage.di)
}

dependencies {
    api(projects.cbox.common.player.director.real)

    implementation(projects.cbox.common.player.generator.api)
    implementation(projects.cbox.common.player.speaker.api)
    implementation(projects.cbox.common.playlists.api)
    implementation(projects.cbox.common.favorites.api)
    implementation(projects.cbox.common.settings.api)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.sage.common.coroutines)
}
