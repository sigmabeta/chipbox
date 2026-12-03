package net.sigmabeta.chipbox.perfbench

import net.sigmabeta.sage.perfbench.main as sagePerfbench

/** The subcommands SAGE's `perfbench` CLI owns; this one hands them over unchanged. */
private val SAGE_COMMANDS = setOf("diff", "baseline")

/**
 * `perfbench` — the host-side performance benchmarking CLI. One entry point, one subcommand per
 * axis; the device axes live in the Android `:benchmark` module instead. It ships `audio`,
 * `cache`, `snapshot` and `reader-parity`; `diff` and `baseline` are SAGE's (`:sage:testing:perfbench`),
 * passed through so the same command line works from either task.
 */
fun main(rawArgs: Array<String>) {
    val command = rawArgs.firstOrNull()
    if (command == null || command in setOf("-h", "--help", "help")) {
        printUsage()
        return
    }
    if (command in SAGE_COMMANDS) {
        sagePerfbench(rawArgs)
        return
    }
    val options = parseOptions(rawArgs.drop(1))

    when (command) {
        "audio" -> runAudio(parseAudioOptions(options))

        "cache" -> runCache(parseCacheOptions(options))

        "snapshot" -> runSnapshot(parseSnapshotOptions(options))

        "reader-parity" -> runReaderParity(parseReaderParityOptions(options))

        else -> {
            println("Unknown command: $command\n")
            printUsage()
        }
    }
}

/**
 * Parses `--key value` and bare `--flag` options. A token starting with `--` followed by another
 * `--` token (or the end of input) is a boolean flag; otherwise it consumes the next token.
 */
private fun parseOptions(tokens: List<String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var i = 0
    while (i < tokens.size) {
        val token = tokens[i]
        require(token.startsWith("--")) { "Unexpected argument '$token' (options must start with --)" }
        val key = token.removePrefix("--")
        val next = tokens.getOrNull(i + 1)
        if (next == null || next.startsWith("--")) {
            out[key] = "true"
            i += 1
        } else {
            out[key] = next
            i += 2
        }
    }
    return out
}

private val USAGE = """
        perfbench — performance benchmarking harness for Chipbox.

        Usage:
          perfbench audio --dir <corpus> [options]
          perfbench cache --dir <corpus> [options]
          perfbench snapshot --dir <corpus> [--out <snapshot>]
          perfbench diff --a <baseline.json> --b <current.json> [--threshold <ratio>] [--json]
                         [--out <report.json>] [--refusal-out <reason.txt>]
          perfbench baseline --runs <a.json,b.json,...> --out <baseline.json> [--summary-out <summary.txt>]
          perfbench reader-parity --dir <corpus> [--reference <tsv>] [--reader <ext>] [--no-padding]

        audio — measure real-time factor (RTF) over a corpus. Renders every supported corpus file
        through the raw emulator core, one result per file keyed by its corpus-relative path, and
        reports the median RTF of N timed repeats after one warm-up. A file that fails to render is
        recorded as an errored result rather than dropped. Writes <out>/results.json (SAGE's result
        schema) with the host facts and the corpus manifest.

          --dir <folder>       corpus root to walk for audio files        (required)
          --filter <glob>      glob over each file's corpus-relative path (default: whole corpus)
                               no '/' -> basename at any depth (*.spc); with '/' -> full path
                               (Chrono Trigger/**), where ** crosses dirs and * does not
          --repeat <n>         timed repeats per file (median of N)       (default: $DEFAULT_REPEAT)
          --seconds <n>        audio seconds rendered per repeat          (default: $DEFAULT_SAMPLE_SECONDS)
          --out <dir>          results root; results.json is written here  (default: $DEFAULT_OUT)

        cache — measure the production PCM cache path over a corpus, through every host backend.
        Each track gets a fresh cache directory: one cold open (staging + native load +
        render-through into the cache file) then N warm opens that must hit the sealed cache file
        with no native load, and play back the cold render's exact PCM at its sample rate. Reports
        cold/warm wall time, time-to-first-frame, and native track-load/teardown counts per open.
        Writes cache.tsv. With --uncached it drives
        UncachedPcmTrackSourceFactory instead (N full live opens, no cache) and writes uncached.tsv.

          --dir <folder>       corpus root to walk for audio files        (required)
          --filter <glob>      glob over each file's corpus-relative path (default: whole corpus)
          --repeat <n>         timed opens per file (median of N)         (default: $DEFAULT_REPEAT)
          --seconds <n>        audio seconds rendered per open            (default: $DEFAULT_CACHE_SECONDS)
          --uncached           bypass the cache; measure the live emulator path
          --one-per-game       first playable file per folder, not every file
          --out <dir>          results root; cache.tsv/uncached.tsv here  (default: $DEFAULT_CACHE_OUT)

        snapshot — run the real host scanner once over the corpus and write a portable library
        snapshot (raw scan output with corpus-relative paths) for the app to ingest without rescanning.

          --dir <folder>       corpus root to scan                        (required)
          --out <snapshot>     snapshot file to write                     (default: $DEFAULT_SNAPSHOT_OUT)

        diff, baseline — SAGE's perfbench commands, run unchanged (see sage/testing/perfbench/README.md).
        diff compares two result files (A = baseline, B = current) per axis, ratio = A ÷ B, and refuses
        runs with a different scenario set or fixture hash (a different corpus, or a host run against a
        device run). baseline merges one device's recordings into a Baseline (per scenario, the median
        recording's whole entry).

        reader-parity — dev-only header-reader parity check (not a CI gate). Runs the registered
        reader for each reference row or corpus file and compares its length + padding against the
        stored length. With no reference it just reports parsed / unparsed files.

          --reference <tsv>    headerless DB export: id, path, trackNumber, length, extension, title
          --dir <folder>       corpus root; with --reference, only rows under it are run
          --reader <ext>       only files/rows with this extension (default: every reader)
          --no-padding         compare raw probe lengths instead of stored (padded) lengths
""".trimIndent()

private fun printUsage() = println(USAGE)
