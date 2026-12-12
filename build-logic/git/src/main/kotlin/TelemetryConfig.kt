import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory

/** Puts the `telemetryConfig` accessors and [WriteTelemetryConfig] on a module's build script classpath. */
class ChipboxTelemetryConfigPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.extensions.create("telemetryConfig", TelemetryConfig::class.java, project.providers)
    }
}

/**
 * The Telemetry endpoint and write token for this build, as lazy providers for a
 * [WriteTelemetryConfig] task. The `CHIPBOX_TELEMETRY_URL` / `CHIPBOX_TELEMETRY_TOKEN` environment
 * variables win over the `chipbox.telemetry.url` / `chipbox.telemetry.token` Gradle properties;
 * with neither, both are blank and the app binds the no-op reporter. Neither value is ever
 * committed: CI passes them to release and nightly builds only.
 */
open class TelemetryConfig(private val providers: ProviderFactory) {
    /** The collector's OTLP/HTTP logs URL, or blank. */
    fun url(): Provider<String> = resolved(property = "chipbox.telemetry.url", environment = "CHIPBOX_TELEMETRY_URL")

    /** The collector's write token, or blank. */
    fun token(): Provider<String> =
        resolved(property = "chipbox.telemetry.token", environment = "CHIPBOX_TELEMETRY_TOKEN")

    private fun resolved(property: String, environment: String): Provider<String> =
        providers.environmentVariable(environment).orElse("")
            .zip(providers.gradleProperty(property).orElse("")) { env, prop -> resolve(env, prop) }

    companion object {
        /**
         * The value from [environment] when it is set and not blank (GitHub Actions maps an
         * undefined variable or secret to an empty string), else from [property], else blank.
         */
        fun resolve(environment: String?, property: String?): String =
            environment?.trim()?.takeIf(String::isNotEmpty) ?: property?.trim().orEmpty()
    }
}
