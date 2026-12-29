package net.sigmabeta.chipbox.abrender

private const val CORE_COLUMN_WIDTH = 10

/**
 * `instances` — run [InstanceCheck] over a corpus: each core's songs in pairs, then one song of every
 * core at once. Writes one line per core, plus one per problem, to [report].
 *
 * A core whose factory keeps returning one emulator has nothing to compare; it is reported as "single
 * instance" and skipped. Returns whether everything compared matched and something was compared.
 */
fun runInstances(args: Args, report: (String) -> Unit = ::println): Boolean {
    val factories = hostEmulatorFactories()
    val songs = songsByCore(args, factories)
    val check = InstanceCheck(args.seconds, args.rounds)
    report("Instance check: ${args.corpusDir}  (${args.seconds}s per song, ${args.rounds} rounds)")

    var passed = true
    fun verdict(name: String, problems: List<String>, detail: String) {
        report("${name.padEnd(CORE_COLUMN_WIDTH)} ${if (problems.isEmpty()) "PASS" else "FAIL"}  $detail")
        problems.forEach { report("    $it") }
        if (problems.isNotEmpty()) passed = false
    }

    val multiInstance = songs.filterKeys { factory ->
        val multi = factory.create() !== factory.create()
        if (!multi) report("${factory.core.padEnd(CORE_COLUMN_WIDTH)} SKIP  single instance")
        multi
    }
    for ((factory, coreSongs) in multiInstance) {
        val pairs = pairUp(coreSongs)
        val detail = if (coreSongs.size == 1) "only one song, paired with itself" else "${pairs.size} pair(s)"
        verdict(factory.core, pairs.flatMap { (a, b) -> check.checkPair(a, b) }, detail)
    }

    if (multiInstance.size > 1) {
        val oneEach = multiInstance.values.map { it.first() }
        verdict("all cores", check.checkTogether(oneEach), "${oneEach.size} cores at once")
    } else {
        report("${"all cores".padEnd(CORE_COLUMN_WIDTH)} SKIP  needs songs for two multi-instance cores")
    }

    if (multiInstance.isEmpty()) report("Nothing was compared.")
    val ok = passed && multiInstance.isNotEmpty()
    report("INSTANCES: ${if (ok) "PASS" else "FAIL"}")
    return ok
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
