package net.sigmabeta.chipbox.benchresults

/**
 * The chipbox and sage commits a device-benchmark APK was built from, as `device-bench/build.gradle.kts`
 * writes them into its `benchmark-build-info.properties` asset (`key=value` lines). The values are
 * written when the build runs, not while it configures, so a new commit does not invalidate the
 * configuration cache.
 */
data class BuildCommits(val chipboxCommit: String, val sageCommit: String) {
    companion object {
        /** The asset the benchmark APK carries. */
        const val ASSET_NAME: String = "benchmark-build-info.properties"

        const val CHIPBOX_COMMIT: String = "chipboxCommit"
        const val SAGE_COMMIT: String = "sageCommit"

        private const val UNKNOWN = "unknown"

        /** The commits in [buildInfo] (the asset's text, null when absent); each missing one is `unknown`. */
        fun parse(buildInfo: String?): BuildCommits {
            val entries = buildInfo.orEmpty().lineSequence()
                .filter { '=' in it }
                .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
            fun commit(key: String) = entries[key]?.takeIf(String::isNotEmpty) ?: UNKNOWN
            return BuildCommits(chipboxCommit = commit(CHIPBOX_COMMIT), sageCommit = commit(SAGE_COMMIT))
        }
    }
}
