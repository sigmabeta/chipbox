import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

group = "net.sigmabeta.chipbox.buildlogic"

// Lint as the app modules are linted; see ../convention/build.gradle.kts, which has the same block.
ktlint {
    version.set(libs.versions.ktlintTool)
}
detekt {
    config.setFrom(
        "../../sage/sage-build-logic/convention/src/main/resources/net/sigmabeta/sage/detekt/sage-detekt-config.yml",
        "../../detekt-config.yml",
    )
    buildUponDefaultConfig.set(true)
    baseline.set(layout.projectDirectory.file("detekt-baseline.xml"))
}
val lintedKotlin = layout.projectDirectory.dir("src").asFileTree.matching { include("**/*.kt") }
tasks.withType<Detekt>().configureEach { setSource(lintedKotlin) }
tasks.withType<DetektCreateBaselineTask>().configureEach { setSource(lintedKotlin) }

// Build identity is a leaf plugin: the modules that stamp their branch/commits are also the ones
// that would otherwise not touch build-logic at all, so it deliberately declares NO dependencies.
// Keeping it out of :convention means applying it does not drag paparazzi/metro/AGP onto the
// module's build script classpath (that classpath is set up on every build, configuration cache
// hit or not).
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
        register("chipboxBuildIdentity") {
            id = "chipbox.build.identity"
            implementationClass = "ChipboxBuildIdentityPlugin"
        }
        register("chipboxTelemetryConfig") {
            id = "chipbox.telemetry.config"
            implementationClass = "ChipboxTelemetryConfigPlugin"
        }
    }
}

dependencies {
    // The `.git` resolver is pure (a File + a read function), so its regression tests need no
    // Gradle test fixture — just kotlin-test/JUnit 4.
    testImplementation(kotlin("test-junit"))
}
