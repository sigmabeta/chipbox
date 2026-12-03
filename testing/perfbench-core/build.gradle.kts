import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import org.gradle.api.plugins.ExtensionAware

/*
 * Chipbox's side of the perfbench contract, on top of SAGE's `perfbench-core` (the result schema,
 * diff and baseline): the canonical scenario IDs, the app-defined audio and cache axes, the corpus
 * manifest + fixture hash, and the provenance chipbox records. Both homes of the harness depend on
 * it: the JVM CLI in `:testing:perfbench` (host axes) and the Android `:benchmark` module (device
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
        namespace = "net.sigmabeta.chipbox.perfbench"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.kotlinx.serialization.json)
                // The result schema, diff and baseline every chipbox axis is written in.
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
