package net.sigmabeta.chipbox.benchmark

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.time.OffsetDateTime
import net.sigmabeta.chipbox.benchresults.BuildCommits
import net.sigmabeta.chipbox.benchresults.ChipboxProvenance
import net.sigmabeta.chipbox.benchresults.DeviceBenchmarkLayout
import net.sigmabeta.chipbox.benchresults.MachineClass
import net.sigmabeta.chipbox.benchresults.chipboxResult
import net.sigmabeta.chipbox.benchresults.corpusPin
import net.sigmabeta.chipbox.benchresults.fixtureHashOf
import net.sigmabeta.sage.android.logging.AndroidHatchet
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.perfbench.Axis
import net.sigmabeta.sage.perfbench.DeviceEnvironment
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.device.BenchApp
import net.sigmabeta.sage.perfbench.device.BenchArgs
import net.sigmabeta.sage.perfbench.device.artifactFile
import net.sigmabeta.sage.perfbench.device.probeEnvironment
import net.sigmabeta.sage.perfbench.device.writeResult
import net.sigmabeta.sage.perfbench.deviceFingerprint

/**
 * Device-side plumbing shared by the macrobenchmarks: the target package, the run options SAGE's
 * device script passes, the build-stamped commits, the fixed corpus path, and the chipbox result
 * shell (fingerprint, fixture hash, provenance). The device facts, the portrait lock and the result
 * files themselves come from SAGE's `perfbench-device` library.
 *
 * The macrobenchmark process runs in its own APK and can't read the app's external files dir on
 * modern Android; it reads the pushed corpus + snapshot from shared external storage instead, under
 * All Files Access it grants itself in [grantStorageAccess]. That read is what pins each result
 * ([corpusPin]) — the app's `BenchmarkLibrarySeed` separately seeds the library from the snapshot.
 */
internal object DeviceBenchmark {
    const val TARGET_PACKAGE = "net.sigmabeta.chipbox"

    private const val NANOS_PER_MILLI = 1_000_000L

    /**
     * The label every axis's progress line carries, so a run's begin/end/section lines are greppable
     * in logcat (`adb logcat | grep '\[bench\]'`) amid the app's own logging.
     */
    private const val BENCH_LABEL = "[bench]"

    /**
     * The one [Hatchet] the device axes log progress through. This test APK resolves
     * `:android:logging` to its **release** variant, whose `AndroidHatchet` default (`BuildConfig.DEBUG`)
     * would emit nothing, so output is forced on. A ~20-minute audio run is otherwise silent between
     * `TestRunner: started` and `TestRunner: finished`.
     */
    private val hatchet: Hatchet = AndroidHatchet(enabled = true)

    private var testStartNanos = 0L

    /** Logs the start of a device test and the clock its matching [endTest] measures against. */
    fun beginTest(name: String) {
        testStartNanos = System.nanoTime()
        hatchet.i("$BENCH_LABEL begin test=$name")
    }

    /**
     * Logs the end of a device test with its wall duration. Call it from a `finally` so an exception
     * mid-run still emits the end; only a hard process crash leaves a `begin` with no matching `end`.
     */
    fun endTest(name: String) {
        hatchet.i("$BENCH_LABEL end test=$name ms=${elapsedMillis(testStartNanos)}")
    }

    /**
     * Runs [block] as a labelled section: logs its begin, then its end with the wall duration, on
     * both success and failure. Extra [attributes] (e.g. a corpus path or scenario id) are appended
     * to each line as `key=value` pairs.
     */
    fun <T> section(name: String, vararg attributes: Pair<String, String>, block: () -> T): T {
        val start = System.nanoTime()
        hatchet.i(sectionLine("begin", name, attributes, ms = null))
        return try {
            block()
        } finally {
            hatchet.i(sectionLine("end", name, attributes, ms = elapsedMillis(start)))
        }
    }

    private fun sectionLine(
        phase: String,
        name: String,
        attributes: Array<out Pair<String, String>>,
        ms: Long?,
    ): String {
        val parts = buildList {
            add(BENCH_LABEL)
            add(phase)
            add("section=$name")
            attributes.forEach { add("${it.first}=${it.second}") }
            if (ms != null) add("ms=$ms")
        }
        return parts.joinToString(" ")
    }

    private fun elapsedMillis(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLI

    /**
     * The run options SAGE's device script passes as instrumentation arguments: measured iterations
     * per scenario (`net.sigmabeta.sage.perfbench.iterations`, default 5) and an optional single
     * scenario id (`net.sigmabeta.sage.perfbench.scenario`, or the older `scenario`).
     */
    fun benchArgs(): BenchArgs = BenchArgs.parse(InstrumentationRegistry.getArguments().toArgumentMap())

    private fun Bundle.toArgumentMap(): Map<String, String?> = keySet().associateWith { getString(it) }

    /**
     * The device facts a fingerprint records, probed from the running benchmark process (SAGE's
     * probe: model, Android build, ABI, thermal status at start, and the app's version name).
     */
    fun environment(): DeviceEnvironment = probeEnvironment(TARGET_PACKAGE)

    /**
     * The chipbox and sage commits this APK was built from, read from the build-info asset the build
     * writes into it (see `device-bench/build.gradle.kts`); each is `unknown` when the asset lacks it.
     */
    fun commits(): BuildCommits = BuildCommits.parse(
        runCatching {
            InstrumentationRegistry.getInstrumentation().context.assets.open(BuildCommits.ASSET_NAME)
                .bufferedReader().use { it.readText() }
        }.getOrNull(),
    )

    /**
     * Grants All Files Access to both the target app — so its benchmark seed can read the pushed
     * corpus + snapshot — and the benchmark process itself, so it can hash that same corpus +
     * snapshot to pin every result ([corpusPin]). The benchmark APK declares
     * `MANAGE_EXTERNAL_STORAGE`; the op defaults to denied, so it is allowed here.
     *
     * The macrobenchmark's compilation-mode reset uninstalls + reinstalls the app on API < 34 when
     * unrooted, which clears the app's appops — so this must run in each benchmark's `setupBlock`,
     * after that reset and before the measured launch. Idempotent, and harmless on devices where the
     * op is already allowed.
     */
    @Suppress("DEPRECATION")
    fun grantStorageAccess(device: UiDevice) {
        val benchmarkPackage = InstrumentationRegistry.getInstrumentation().context.packageName
        device.executeShellCommand("appops set $TARGET_PACKAGE MANAGE_EXTERNAL_STORAGE allow")
        device.executeShellCommand("appops set $benchmarkPackage MANAGE_EXTERNAL_STORAGE allow")
    }

    /**
     * Assembles one run's result — the fingerprint every device axis shares, plus chipbox's
     * provenance (the build-stamped commits and the corpus block) and the fixture hash built from
     * the pushed corpus ([corpusPin]) — around the measured [scenarios] and [axes].
     */
    fun perfResult(
        environment: DeviceEnvironment,
        scenarios: List<String>,
        axes: Map<String, Axis>,
    ): PerfResult = chipboxResult(
        generated = OffsetDateTime.now().toString(),
        scenarios = scenarios,
        machine = deviceFingerprint(environment),
        provenance = provenance(),
        axes = axes,
    )

    /**
     * chipbox as SAGE's `DeviceBench` sees it: the target package, and the same fixture hash and
     * provenance [perfResult] writes. Both are read when the result is written, after the measured
     * launches have granted storage access; the corpus is hashed once, for both.
     */
    fun benchApp(): BenchApp {
        val provenance by lazy { provenance() }
        return BenchApp(
            targetPackage = TARGET_PACKAGE,
            fixtureHash = { fixtureHashOf(provenance) },
            provenance = { provenance.toJson() },
        )
    }

    /** chipbox's provenance for a device run: the build-stamped commits and the corpus pin. */
    private fun provenance(): ChipboxProvenance {
        val commits = commits()
        return ChipboxProvenance(
            machineClass = MachineClass.DEVICE,
            chipboxCommit = commits.chipboxCommit,
            sageCommit = commits.sageCommit,
            corpus = corpusPin(corpusRoot(), snapshotFile()),
        )
    }

    /**
     * Writes [result] into the run's additional test output dir as `results-<axis>.json`, one file
     * per axis it carries (SAGE's `writeResult`), so no two tests of a run overwrite each other.
     */
    fun write(result: PerfResult) = writeResult(result)

    /**
     * The fixed shared location the benchmark build seeds its library from (see
     * [DeviceBenchmarkLayout]), as an absolute path under shared external storage. The audio axis
     * renders the same pushed corpus the UI/startup axes' results are pinned to.
     */
    fun corpusRoot(): File = File(
        externalStorageDir(),
        "${DeviceBenchmarkLayout.ROOT_DIR}/${DeviceBenchmarkLayout.CORPUS_DIR_NAME}",
    )

    /** The pushed library snapshot the app seeds from, sibling to [corpusRoot] under the same root. */
    internal fun snapshotFile(): File = File(
        externalStorageDir(),
        "${DeviceBenchmarkLayout.ROOT_DIR}/${DeviceBenchmarkLayout.SNAPSHOT_FILE_NAME}",
    )

    @Suppress("DEPRECATION")
    private fun externalStorageDir(): File = android.os.Environment.getExternalStorageDirectory()

    /**
     * Writes a free-form artifact into the same additional-test-output directory AGP pulls, next to
     * `results-<axis>.json` — the production PCM-cache probe's `cache-device.tsv`.
     */
    fun writeArtifact(fileName: String, text: String) {
        artifactFile(fileName).writeText(text)
    }
}
