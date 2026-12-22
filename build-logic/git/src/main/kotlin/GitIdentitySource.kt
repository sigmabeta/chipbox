import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.io.File

/**
 * One build identity value, resolved when its consumer (a task input) is evaluated — at execution
 * time — instead of while Gradle configures. A value read during configuration is a
 * configuration-cache input, so every commit would invalidate the cache entry; a [ValueSource]
 * that only a task input consumes is not.
 *
 * The commit comes from the `.git` files ([GitMetadata], no process).
 */
abstract class GitIdentitySource : ValueSource<String, GitIdentitySource.Parameters> {
    enum class Kind { COMMIT }

    interface Parameters : ValueSourceParameters {
        val kind: Property<Kind>
        val repoDir: Property<File>

        /** Wins over `.git` when present and not blank. */
        val override: Property<String>
    }

    override fun obtain(): String {
        parameters.override.orNull?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        val repoDir = parameters.repoDir.get()
        return when (parameters.kind.get()) {
            Kind.COMMIT -> GitMetadata.shortCommit(repoDir, GitMetadata::readFile)
        }
    }
}
