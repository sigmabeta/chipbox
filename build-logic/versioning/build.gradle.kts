import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "net.sigmabeta.chipbox.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

gradlePlugin {
    plugins {
        register("chipboxAppVersioning") {
            id = "chipbox.app.versioning"
            implementationClass = "ChipboxAppVersioningPlugin"
        }
    }
}

// SAGE's versioning helper (AppVersioning, VersionLayout) lives in its convention build. The app
// module already has that jar on its script classpath through sage.compose.android.app, so this
// adds nothing new there. The layout test needs only kotlin-test/JUnit 4.
dependencies {
    implementation("net.sigmabeta.sage.buildlogic:convention")
    testImplementation(kotlin("test-junit"))
}
