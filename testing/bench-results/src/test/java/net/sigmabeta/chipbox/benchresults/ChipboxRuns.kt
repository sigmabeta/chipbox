package net.sigmabeta.chipbox.benchresults

import net.sigmabeta.sage.perfbench.Axis
import net.sigmabeta.sage.perfbench.DeviceFingerprint
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.StartupAxis
import net.sigmabeta.sage.perfbench.StartupAxisConfig
import net.sigmabeta.sage.perfbench.StartupResult
import net.sigmabeta.sage.perfbench.UiAxis
import net.sigmabeta.sage.perfbench.UiAxisConfig
import net.sigmabeta.sage.perfbench.UiResult

/** Builders for chipbox-shaped runs, so each test states only what it varies. */
internal object ChipboxRuns {
    const val SNAPSHOT = "5ee5ee"

    val corpus = listOf(
        CorpusEntry(path = "Chrono Trigger/a.spc", sha256 = "aa", bytes = 10L),
        CorpusEntry(path = "Chrono Trigger/b.spc", sha256 = "bb", bytes = 20L),
    )

    val pixel = DeviceFingerprint(
        manufacturer = "Google",
        model = "Pixel 7",
        androidBuild = "google/panther/panther:14/UQ1A/1:user/release-keys",
        abi = "arm64-v8a",
        thermalStatus = "none",
        appVersion = "2.0.0",
    )

    val hostEnvironment = HostEnvironment(
        cpuModel = "AMD Ryzen 9 5900X 12-Core Processor",
        cpuCores = 24,
        os = "Arch Linux",
        kernel = "6.8.9-arch1-1",
        jvm = "OpenJDK 64-Bit Server VM 17.0.10",
    )

    fun run(
        axes: Map<String, Axis>,
        machineClass: MachineClass = MachineClass.DEVICE,
        manifest: List<CorpusEntry> = corpus,
        // A device run is seeded from a snapshot; a host run has none.
        snapshotHash: String? = if (machineClass == MachineClass.DEVICE) SNAPSHOT else null,
        machine: DeviceFingerprint =
            if (machineClass == MachineClass.HOST) hostMachine(hostEnvironment, "abc1234") else pixel,
        generated: String = "2026-12-01T00:00:00Z",
    ): PerfResult = chipboxResult(
        generated = generated,
        scenarios = axes.values.flatMap { it.keys() },
        machine = machine,
        provenance = ChipboxProvenance(
            machineClass = machineClass,
            chipboxCommit = "abc1234",
            sageCommit = "def5678",
            corpus = CorpusRef(root = "/corpus", manifest = manifest, snapshotHash = snapshotHash),
            host = hostEnvironment.takeIf { machineClass == MachineClass.HOST },
        ),
        axes = axes,
    )

    fun audio(vararg medians: Pair<String, Double?>): Pair<String, Axis> = AUDIO_AXIS to audioAxis(
        AudioAxisConfig(sampleSeconds = 30, repeats = 3),
        medians.map { (path, median) ->
            if (median == null) {
                erroredAudioResult(path, "no audio produced")
            } else {
                AudioResult(
                    path = path,
                    rtf = 30.0 / median,
                    median = median,
                    min = median,
                    max = median,
                    samples = listOf(median),
                )
            }
        },
    )

    fun ui(vararg p50s: Pair<String, Double>): Pair<String, Axis> = "ui" to UiAxis(
        UiAxisConfig(iterations = 5),
        p50s.map { (scenario, p50) ->
            UiResult(scenario = scenario, frames = 100, frameP50Ms = p50, frameP90Ms = p50 * 2, frameP99Ms = p50 * 3)
        },
    )

    fun startup(vararg p50s: Pair<String, Double>): Pair<String, Axis> = "startup" to StartupAxis(
        StartupAxisConfig(iterations = 5),
        p50s.map { (scenario, p50) ->
            StartupResult(
                scenario = scenario,
                timeToFirstContentP50Ms = p50,
                timeToFirstContentP90Ms = p50,
                timeToFirstContentP99Ms = p50,
                samplesMs = listOf(p50),
            )
        },
    )

    fun cache(vararg warmMedians: Pair<String, Double?>): Pair<String, Axis> = CACHE_AXIS to cacheAxis(
        warmMedians.map { (scenario, warm) ->
            CacheResult(scenario = scenario, path = "Game/track.mini2sf", warmWallMedianSeconds = warm)
        },
    )

    private fun Axis.keys(): List<String> = when (this) {
        is UiAxis -> results.map { it.scenario }
        is StartupAxis -> results.map { it.scenario }
        else -> audioResults().map { it.path } + cacheResults().map { it.scenario }
    }
}
