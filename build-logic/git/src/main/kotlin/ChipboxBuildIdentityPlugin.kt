import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory
import java.io.File

/**
 * Exposes the `buildIdentity` accessors a module uses to stamp its build commits, and puts
 * [WriteBuildInfo] on that module's build script classpath.
 */
class ChipboxBuildIdentityPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.extensions.create(
            "buildIdentity",
            BuildIdentity::class.java,
            project.providers,
            project.rootDir,
        )
    }
}

/**
 * Build identity of the working copy, as lazy providers that resolve **when a task runs**, never
 * while Gradle configures (see [GitIdentitySource]). Wire them into a task input such as
 * [WriteBuildInfo.entries]; calling `get()` on them from a build script would make the `.git`
 * contents a configuration input again, so a new commit would invalidate the configuration cache.
 *
 * A container or source-tarball build has no `.git`, so the checkout's identity can be supplied
 * out of band: the `chipbox.build.commit` Gradle property wins over the `CHIPBOX_BUILD_COMMIT`
 * environment variable, which wins over `.git`.
 */
open class BuildIdentity(
    private val providers: ProviderFactory,
    private val repoRoot: File,
) {
    /**
     * The abbreviated commit of the working copy at [repoDir]. The out-of-band override names this
     * checkout, so it does not leak into a submodule's own commit.
     */
    fun shortCommit(repoDir: File = repoRoot): Provider<String> = source(
        GitIdentitySource.Kind.COMMIT,
        repoDir,
        if (repoDir == repoRoot) override("chipbox.build.commit", "CHIPBOX_BUILD_COMMIT") else null,
    )

    private fun source(kind: GitIdentitySource.Kind, repoDir: File, override: Provider<String>?): Provider<String> =
        providers.of(GitIdentitySource::class.java) {
            parameters.kind.set(kind)
            parameters.repoDir.set(repoDir)
            if (override != null) parameters.override.set(override)
        }

    private fun override(property: String, environment: String): Provider<String> =
        providers.gradleProperty(property).orElse(providers.environmentVariable(environment))
}
