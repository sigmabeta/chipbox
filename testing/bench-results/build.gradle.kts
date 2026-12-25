import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import org.gradle.api.plugins.ExtensionAware

/*
 * Chipbox's side of the SAGE perfbench contract, on top of SAGE's `perfbench-core` (the result schema): the canonical scenario IDs, the app-defined audio and cache axes, the corpus
 * manifest + fixture hash, and the provenance chipbox records. Both homes of the harness depend on
 * it: the JVM CLI in `:testing:host-bench` (host axes) and the Android `:device-bench` module (device
 * axes).
 *
 * No renderer, and no I/O beyond hashing corpus files. SAGE's schema is `api` because every result
 * this module builds is one of its types. The library-snapshot DTO and its ingest capability are a
 * repository concern and live in `:cbox:common:repository:api`.
 */
plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    (this as ExtensionAware).extensions.configure(
        KotlinMultiplatformAndroidLibraryExtension::class.java,
    ) {
        namespace = "net.sigmabeta.chipbox.benchresults"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.kotlinx.serialization.json)
                // The result schema every chipbox axis is written in.
                api(libs.sage.testing.perfbenchCore)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
