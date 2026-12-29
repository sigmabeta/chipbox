package net.sigmabeta.chipbox.abrender

private const val CORE_COLUMN_WIDTH = 10
private const val ALL_CORES = "all cores"

/**
 * `instances` — run [InstanceCheck] over a corpus: each core's songs in pairs, then one song of every
 * core at once. Writes one line for every one of [factories], plus one per problem, to [report].
 *
 * A core with no songs in the selection, or whose factory keeps returning one emulator, has nothing to
 * compare and is reported as skipped. Returns whether everything compared matched and something was
 * compared; with [Args.requireAll], a skip fails too.
 */
fun runInstances(
    args: Args,
    factories: List<EmulatorFactory> = hostEmulatorFactories(),
    report: (String) -> Unit = ::println,
): Boolean {
    val check = InstanceCheck(args.seconds, args.rounds)
    val outcome = InstancesReport(args.requireAll, report)
    report("Instance check: ${args.corpusDir}  (${args.seconds}s per song, ${args.rounds} rounds)")

    val songs = songsByCore(args, factories)
    val oneEach = mutableListOf<InstanceSong>()
    for (factory in factories) {
        val coreSongs = songs[factory].orEmpty()
        when {
            coreSongs.isEmpty() -> outcome.skip(factory.core, "no songs")

            factory.create() === factory.create() -> outcome.skip(factory.core, "single instance")

            else -> {
                outcome.verdict(factory.core, checkCore(check, coreSongs), describePairs(coreSongs))
                oneEach += coreSongs.first()
            }
        }
    }

    if (oneEach.size > 1) {
        outcome.verdict(ALL_CORES, check.checkTogether(oneEach), "${oneEach.size} cores at once")
    } else {
        outcome.skip(ALL_CORES, "needs songs for two multi-instance cores")
    }
    return outcome.finish()
}

private fun checkCore(check: InstanceCheck, songs: List<InstanceSong>): List<String> =
    pairUp(songs).flatMap { (a, b) -> check.checkPair(a, b) }

private fun describePairs(songs: List<InstanceSong>): String =
    if (songs.size == 1) "only one song, paired with itself" else "${pairUp(songs).size} pair(s)"

/** Writes the report's lines and keeps the overall result. */
private class InstancesReport(private val requireAll: Boolean, private val report: (String) -> Unit) {
    private var compared = false
    private var passed = true

    fun verdict(name: String, problems: List<String>, detail: String) {
        compared = true
        line(name, if (problems.isEmpty()) "PASS" else "FAIL", detail)
        problems.forEach { report("    $it") }
        if (problems.isNotEmpty()) passed = false
    }

    fun skip(name: String, why: String) {
        line(name, if (requireAll) "FAIL" else "SKIP", why)
        if (requireAll) passed = false
    }

    fun finish(): Boolean {
        if (!compared) report("Nothing was compared.")
        val ok = passed && compared
        report("INSTANCES: ${if (ok) "PASS" else "FAIL"}")
        return ok
    }

    private fun line(name: String, verdict: String, detail: String) =
        report("${name.padEnd(CORE_COLUMN_WIDTH)} $verdict  $detail")
}

private fun songsByCore(args: Args, factories: List<EmulatorFactory>): Map<EmulatorFactory, List<InstanceSong>> {
    val extensions = factories.map { factory ->
        factory to factory.create().supportedFileExtensions.map { it.lowercase() }.toSet()
    }
    val tracks = walkCorpus(
        root = args.corpusDir,
        supported = extensions.flatMap { it.second }.toSet(),
        extensionFilter = args.extensions,
        gameFilter = args.gameFilter,
        everySong = args.everySong,
        subsong = args.subsong,
    )
    return tracks.take(args.limit ?: tracks.size)
        .mapNotNull { track ->
            // The first backend that supports the extension, as playback selects it.
            extensions.firstOrNull { track.extension in it.second }?.let { (factory, _) ->
                InstanceSong(factory, track.path, track.trackNumber, track.trackKey)
            }
        }
        .groupBy { it.factory }
}

/**
 * Every song in at least one pair. The songs are sorted by path, so pairing across the middle mixes
 * formats and folders where pairing neighbours would not.
 */
fun <T> pairUp(songs: List<T>): List<Pair<T, T>> {
    val half = (songs.size + 1) / 2
    return (0 until half).map { songs[it] to songs[(it + half) % songs.size] }
}
