package net.sigmabeta.chipbox.abrender

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device counterpart to the desktop `abrender instances` command: the same [runInstances] over the
 * cores for the phone's ABI. Driven by `scripts/abrender/instances.sh --where device`, which stages the corpus as
 * `record.sh` does for [DeviceRenderTest]. The report goes to the instrumentation output.
 *
 * Instrumentation args mirror the desktop flags: `dir`, `ext`, `game`, `every-song`, `subsong`,
 * `limit`, `seconds`, `rounds`, `require-all`.
 */
@RunWith(AndroidJUnit4::class)
class DeviceInstancesTest {
    @Test
    fun instancesAreIndependent() {
        val bundle = InstrumentationRegistry.getArguments()
        val corpusDir = File(bundle.getString("dir") ?: "/sdcard/Music/chipbox-test/abrender/in")
        assertTrue("No corpus at $corpusDir", corpusDir.isDirectory)

        val args = Args(
            command = "instances",
            label = "",
            seconds = bundle.getString("seconds")?.toIntOrNull() ?: DEFAULT_INSTANCE_SECONDS,
            outDir = corpusDir,
            corpusDir = corpusDir,
            extensions = bundle.getString("ext")
                ?.split(",")?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet(),
            gameFilter = bundle.getString("game"),
            everySong = bundle.getString("every-song").toBoolean(),
            subsong = bundle.getString("subsong")?.toIntOrNull() ?: 0,
            limit = bundle.getString("limit")?.toIntOrNull(),
            overwrite = false,
            maxWallMillis = 0,
            shards = 1,
            shard = 0,
            runA = null,
            runB = null,
            topN = 0,
            tolerance = null,
            check = false,
            rounds = bundle.getString("rounds")?.toIntOrNull() ?: DEFAULT_INSTANCE_ROUNDS,
            requireAll = bundle.getString("require-all").toBoolean(),
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val passed = runInstances(args) { line ->
            instrumentation.sendStatus(0, Bundle().apply { putString("instances", line) })
        }
        assertTrue("The instance check failed; see its report above", passed)
    }
}
