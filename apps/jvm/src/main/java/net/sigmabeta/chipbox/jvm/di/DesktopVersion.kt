package net.sigmabeta.chipbox.jvm.di

import java.io.InputStream
import java.util.Properties

/**
 * The desktop app's version, as the build wrote it: `generateDesktopVersionResource` in
 * `apps/jvm/build.gradle.kts` puts SAGE's tag-derived desktop version in [RESOURCE].
 */
internal data class DesktopVersion(val name: String, val code: Int) {
    companion object {
        const val RESOURCE = "/net/sigmabeta/chipbox/jvm/version.properties"

        /** What a run without the generated resource (an IDE run that skipped the task) reports. */
        val UNKNOWN = DesktopVersion(name = "0.0.0", code = 0)

        fun load(): DesktopVersion = DesktopVersion::class.java.getResourceAsStream(RESOURCE)?.use(::read) ?: UNKNOWN

        fun read(stream: InputStream): DesktopVersion {
            val properties = Properties().apply { load(stream) }
            return DesktopVersion(
                name = properties.getProperty("versionName") ?: UNKNOWN.name,
                code = properties.getProperty("versionCode")?.toIntOrNull() ?: UNKNOWN.code,
            )
        }
    }
}
