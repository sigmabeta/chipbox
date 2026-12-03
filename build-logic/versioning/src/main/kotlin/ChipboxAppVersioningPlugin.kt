import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Puts [ChipboxVersioning] on the build script classpath of the module that applies it, so the
 * app's `appVersioning { }` block can call it. It configures nothing.
 */
class ChipboxAppVersioningPlugin : Plugin<Project> {
    override fun apply(target: Project) = Unit
}
