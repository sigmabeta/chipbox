plugins {
    alias(libs.plugins.sage.jvm)
    alias(libs.plugins.sage.di)
}

dependencies {
    api(projects.cbox.common.repository.api)
    api(projects.cbox.common.repository.fake)
    implementation(libs.sage.common.coroutines)
}
