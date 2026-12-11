plugins {
    alias(chipbox.plugins.feature.api)
}

// State/action types live in :api; declare the public surface they expose.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                // The route key, re-exported; split out for Node-testable consumers (see its README).
                api(projects.features.componentLibrary.route)
                api(projects.cbox.common.strings.api)
                api(projects.cbox.common.appcomm.api)
                api(libs.sage.common.appcomm)
                api(libs.sage.common.ui.components)
                api(libs.sage.common.ui.component.library)
                // The Home cards the gallery shows as its own rows.
                api(projects.cbox.common.ui.components.api)
                api(libs.sage.common.images)
                api(libs.sage.common.list)
                api(libs.sage.common.ui.iconsApi)
                api(libs.kotlinx.collections.immutable)
                api(libs.sage.common.ui.strings)
            }
        }
    }
}
