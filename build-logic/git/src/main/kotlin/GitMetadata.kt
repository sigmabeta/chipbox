import java.io.File

/**
 * Branch and commit (the Android app's build info, the benchmark's commits) read from the working
 * copy's `.git` files — never by launching `git`.
 *
 * A tree without `.git` (Docker build context, source tarball) has nothing to run `git` against,
 * and a process per value is a needless fork. These readers touch the files directly — `HEAD`, loose refs,
 * `packed-refs`, and the `gitdir:` / `commondir` indirection that linked worktrees and submodules
 * use — so a normal checkout reports real values with no process, and a tree with no `.git`
 * reports [UNKNOWN].
 *
 * [GitIdentitySource] calls these at execution time, so the `.git` contents are task inputs, not
 * configuration-cache inputs: a new commit does not invalidate the configuration cache.
 */
object GitMetadata {
    /** Stamped when the value cannot be read from `.git`. */
    const val UNKNOWN: String = "unknown"

    private const val GITDIR_PREFIX = "gitdir: "

    /** `git rev-parse --short` abbreviates to at least seven characters. */
    private const val SHORT_COMMIT_LENGTH = 7

    private val commitSha = Regex("[0-9a-f]{40}")

    /**
     * The current branch name, or the abbreviated commit when HEAD is detached (the old
     * `rev-parse --abbrev-ref HEAD` reported the literal `HEAD` there, which is less useful), over
     * a [repoDir] and a "read this file's text, or null when absent/unreadable" function such as
     * [readFile].
     */
    internal fun branch(repoDir: File, readFile: (File) -> String?): String {
        val gitDir = GitDir.of(repoDir, readFile) ?: return UNKNOWN
        val head = gitDir.read(readFile, gitDir.head) ?: return UNKNOWN
        val ref = head.removePrefix("ref: ")
        if (ref != head) {
            // `refs/heads/<name>` — the working copy is on a branch.
            return ref.removePrefix("refs/heads/")
        }
        return head.takeIf(commitSha::matches)?.take(SHORT_COMMIT_LENGTH) ?: UNKNOWN
    }

    /**
     * The abbreviated commit of the working copy at [repoDir] — follows HEAD to its loose ref or
     * `packed-refs`, through the shared `commondir` when the checkout is a linked worktree or
     * submodule.
     */
    internal fun shortCommit(repoDir: File, readFile: (File) -> String?): String {
        val gitDir = GitDir.of(repoDir, readFile) ?: return UNKNOWN
        val head = gitDir.read(readFile, gitDir.head) ?: return UNKNOWN
        val commit = if (head.startsWith("ref: ")) {
            gitDir.readRef(readFile, head.removePrefix("ref: ").trim())
        } else {
            head
        }
        return commit?.takeIf(commitSha::matches)?.take(SHORT_COMMIT_LENGTH) ?: UNKNOWN
    }

    /**
     * Reads a small git metadata file (HEAD, a ref, packed-refs), or null when it is absent. These
     * values are informational, so an unreadable or racing checkout degrades to `unknown` instead
     * of failing the build.
     */
    internal fun readFile(file: File): String? = runCatching {
        if (file.isFile) file.readText() else null
    }.getOrNull()

    /**
     * The git directory of a working copy. A normal checkout keeps it at `.git/`; a linked
     * worktree or submodule has a `.git` *file* pointing at the real directory, and refs may live
     * in a shared common directory (`commondir`) rather than the per-worktree one.
     */
    private class GitDir(private val gitDir: File, private val commonDir: File) {
        val head: File get() = File(gitDir, "HEAD")

        fun read(readFile: (File) -> String?, file: File): String? =
            readFile(file)?.trim()?.takeIf(String::isNotEmpty)

        fun readRef(readFile: (File) -> String?, ref: String): String? {
            if (!ref.startsWith("refs/")) return null
            // Worktrees share every ref through the common dir; only HEAD is per-worktree.
            readFile(File(commonDir, ref))?.trim()?.takeIf(commitSha::matches)?.let { return it }
            val packedRefs = readFile(File(commonDir, "packed-refs")) ?: return null
            return packedRefs.lineSequence()
                .map(String::trim)
                .firstOrNull { it.endsWith(" $ref") && !it.startsWith("#") && !it.startsWith("^") }
                ?.substringBefore(' ')
        }

        companion object {
            fun of(repoDir: File, readFile: (File) -> String?): GitDir? {
                val dotGit = File(repoDir, ".git")
                val gitDir = when {
                    dotGit.isDirectory -> dotGit
                    dotGit.isFile -> gitDirFromFile(dotGit, readFile) ?: return null
                    else -> return null
                }
                return GitDir(gitDir, commonDirOf(gitDir, readFile))
            }

            private fun gitDirFromFile(dotGit: File, readFile: (File) -> String?): File? {
                // Same degrade-to-unknown rule as readFile: a malformed `.git` is not fatal.
                val line = readFile(dotGit)
                    ?.lineSequence()
                    ?.firstOrNull { it.startsWith(GITDIR_PREFIX) }
                    ?: return null
                // A relative `gitdir:` is relative to the `.git` file's own directory.
                val path = File(line.removePrefix(GITDIR_PREFIX).trim())
                return if (path.isAbsolute) path else File(dotGit.parentFile, path.toString())
            }

            private fun commonDirOf(gitDir: File, readFile: (File) -> String?): File {
                val path = readFile(File(gitDir, "commondir"))?.trim()
                return if (path.isNullOrEmpty()) gitDir else File(gitDir, path)
            }
        }
    }
}
