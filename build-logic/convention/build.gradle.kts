import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

group = "net.sigmabeta.chipbox.buildlogic"

// Lint as the app modules are linted (SAGE's configureDetekt()/configureKtlint(), which a kotlin-dsl
// project can't apply): the catalog's ktlint engine, and detekt on its defaults, then SAGE's shared
// rules, then chipbox's detekt-config.yml, over every Kotlin file under src. The same block is in
// ../git/build.gradle.kts; isolated projects rule out configuring both from one place.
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

// Build-logic runs inside the Gradle daemon (JDK 21); targeting 21 lets the convention classpath
// consume Gradle plugins published for Java 21 (e.g. Paparazzi 2.0.0-alpha). Module targets are
// still JVM 17 (set by the SAGE base plugins these chipbox plugins layer on).
java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

// These chipbox-specific convention plugins layer on the SAGE base plugins (sage.kmp, sage.di,
// sage.compose.*) by id; applying a plugin programmatically resolves it against the defining
// build's classpath, so depend on the SAGE convention (the `libs` helper rides along too). The
// third-party Gradle plugins whose types/ids the chipbox plugins reference are declared explicitly.
dependencies {
    implementation("net.sigmabeta.sage.buildlogic:convention")
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    // implementation, not compileOnly: applied by id at runtime — ChipboxFeatureApiPlugin applies
    // kotlin serialization — so its classes must be on the runtime classpath, not just compile.
    implementation(libs.kotlin.serialization.gradlePlugin)
    // ChipboxFeatureRealPlugin applies Metro and configures MetroPluginExtension (KT-82395 gate).
    implementation(libs.metro.gradlePlugin)
    testImplementation(libs.kotlin.test.junit)
}

gradlePlugin {
    plugins {
        register("chipboxFeatureApi") {
            id = "chipbox.feature.api"
            implementationClass = "ChipboxFeatureApiPlugin"
        }
        register("chipboxFeatureReal") {
            id = "chipbox.feature.real"
            implementationClass = "ChipboxFeatureRealPlugin"
        }
        register("chipboxEmulatorReal") {
            id = "chipbox.emulator.real"
            implementationClass = "ChipboxEmulatorRealPlugin"
        }
        register("chipboxEmulatorNative") {
            id = "chipbox.emulator.native"
            implementationClass = "ChipboxEmulatorNativePlugin"
        }
        register("chipboxNativeHost") {
            id = "chipbox.native.host"
            implementationClass = "ChipboxNativeHostPlugin"
        }
        register("chipboxKmpTest") {
            id = "chipbox.kmp.test"
            implementationClass = "ChipboxKmpTestPlugin"
        }
    }
}
