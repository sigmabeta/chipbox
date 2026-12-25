plugins {
    alias(libs.plugins.sage.jvm)
    alias(libs.plugins.sage.di)
}

dependencies {
    api(projects.cbox.common.debug.api)
    api(projects.cbox.common.debug.real)

    implementation(projects.cbox.common.capabilities.api)
    implementation(libs.sage.common.coroutines)
    implementation(libs.sage.common.debug)
    implementation(libs.sage.common.settings.general)
    implementation(libs.sage.common.storage.common)
}
