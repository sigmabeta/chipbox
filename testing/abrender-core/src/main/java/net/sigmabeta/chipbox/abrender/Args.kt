package net.sigmabeta.chipbox.abrender

import java.io.File

/**
 * Parsed invocation. One [Args] drives `render` (most fields), `instances` (the corpus selection,
 * [seconds] and [rounds]) or `diff` ([runA]/[runB], with the optional gate [check]/[tolerance]).
 */
class Args(
    val command: String,
    val label: String,
    val seconds: Int,
    val outDir: File,
    val corpusDir: File,
    val extensions: Set<String>?,
    val gameFilter: String?,
    val everySong: Boolean,
    val subsong: Int,
    val limit: Int?,
    val overwrite: Boolean,
    val maxWallMillis: Long,
    val shards: Int,
    val shard: Int,
    val runA: String?,
    val runB: String?,
    val topN: Int,
    /** `diff --check`: tolerance name (`strict` or `cross-isa`) a divergence is judged against. */
    val tolerance: String?,
    /** `diff --check`: exit non-zero if any track fails [tolerance] (the verify gate). */
    val check: Boolean,
    /** `instances`: how many times each pair is rendered interleaved and concurrently. */
    val rounds: Int = DEFAULT_INSTANCE_ROUNDS,
    /** `instances`: fail unless every core was compared, and all of them at once. */
    val requireAll: Boolean = false,
)
