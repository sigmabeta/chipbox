import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * One build identity value, resolved when its consumer (a task input) is evaluated — at execution
 * time — instead of while Gradle configures. A value read during configuration is a
 * configuration-cache input, so every commit would invalidate the cache entry; a [ValueSource]
 * that only a task input consumes is not.
 *
 * Branch and commit come from the `.git` files ([GitMetadata], no process). The commit time is in
 * the commit object, which may be packed, so it asks `git log` — at execution time only.
 */
abstract class GitIdentitySource : ValueSource<String, GitIdentitySource.Parameters> {
    enum class Kind { BRANCH, COMMIT, COMMIT_TIME_MS }

    interface Parameters : ValueSourceParameters {
        val kind: Property<Kind>
        val repoDir: Property<File>

        /** Wins over `.git` when present and not blank. */
        val override: Property<String>
    }

    @get:Inject
    abstract val exec: ExecOperations

    override fun obtain(): String {
        parameters.override.orNull?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        val repoDir = parameters.repoDir.get()
        return when (parameters.kind.get()) {
            Kind.BRANCH -> GitMetadata.branch(repoDir, GitMetadata::readFile)
            Kind.COMMIT -> GitMetadata.shortCommit(repoDir, GitMetadata::readFile)
            Kind.COMMIT_TIME_MS -> commitTimeMs(repoDir)?.toString().orEmpty()
        }
    }

    private fun commitTimeMs(repoDir: File): Long? {
        if (!File(repoDir, ".git").exists()) return null
        return runCatching {
            val output = ByteArrayOutputStream()
            val result = exec.exec {
                workingDir = repoDir
                commandLine("git", "log", "-1", "--format=%ct")
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
            if (result.exitValue != 0) null else output.toString().trim().toLongOrNull()?.times(MILLIS_PER_SECOND)
        }.getOrNull()
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
