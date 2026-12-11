package net.sigmabeta.chipbox

/**
 * Build-type constants for the `benchmark` build type. Each build type has its own copy of this file in
 * `src/<buildType>/kotlin`, replacing the BuildConfig fields of the same names: BuildConfig also
 * carries the per-commit release version, which would make every compile per-commit.
 */
internal object BuildFlags {
    /** Whether the build type is debuggable. */
    const val DEBUG: Boolean = false

    /**
     * True only for the benchmark build type; lets ChipboxApplication seed the library from a
     * pushed snapshot at startup (see BenchmarkLibrarySeed) without a test-only code path.
     */
    const val BENCHMARK: Boolean = true
}
