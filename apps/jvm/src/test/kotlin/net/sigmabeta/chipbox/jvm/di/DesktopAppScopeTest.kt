package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The desktop graph's app-lifetime scope must be supervised: a background task that throws leaves
 * the scope, and every other task on it, running.
 */
class DesktopAppScopeTest {
    private lateinit var workDir: File

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("desktop-app-scope").toFile()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun failedBackgroundTaskLeavesAppScopeRunning() = runBlocking {
        val graph = createGraphFactory<JvmChipboxGraph.Factory>().create(
            dbPath = File(workDir, "chipbox.db").path,
            workDir = workDir,
            appInfo = JvmAppInfoModule.provideAppInfo(),
            telemetryEndpoint = TelemetryEndpoint(url = "", token = ""),
        )
        val scope = graph.appScope
        val swallow = CoroutineExceptionHandler { _, _ -> }

        val failed = scope.launch(swallow) { error("background task failed") }
        failed.join()

        val later = CompletableDeferred<Unit>()
        scope.launch { later.complete(Unit) }
        withTimeout(TIMEOUT_MS) { later.await() }

        assertTrue(failed.isCancelled, "the failing task should have failed")
        assertTrue(scope.coroutineContext[Job]!!.isActive, "the app scope should survive a failed child")
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
