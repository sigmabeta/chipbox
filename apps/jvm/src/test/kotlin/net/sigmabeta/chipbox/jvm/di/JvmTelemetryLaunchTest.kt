package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.asContribution
import dev.zacsweers.metro.createGraphFactory
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertSame

/**
 * One launch-scope convention on every platform: the launch code (the log forwarder and the crash
 * drain) runs on the app scope's lifetime, through the scope the launch contribution exposes — as
 * `ChipboxApplication` does on Android — rather than reaching into the graph for it.
 */
class JvmTelemetryLaunchTest {
    private lateinit var workDir: File

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("desktop-telemetry-launch").toFile()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun theLaunchExposesTheAppScope() {
        val graph = createGraphFactory<JvmChipboxGraph.Factory>().create(
            dbPath = File(workDir, "chipbox.db").path,
            workDir = workDir,
        )

        val launch = graph.asContribution<JvmTelemetryLaunch>()

        assertSame(graph.appScope, launch.telemetryScope, "the crash drain runs on the app scope")
    }
}
