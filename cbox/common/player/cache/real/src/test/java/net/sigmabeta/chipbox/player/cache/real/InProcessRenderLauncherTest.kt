package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

internal class InProcessRenderLauncherTest {

    private val fileSystem = FileSystem.SYSTEM
    private lateinit var workDir: File

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("in-process-render-").toFile()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `a start cancelled after the source was built tears the source down`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val emulator = CountingEmulator()
            val stagingTrackDir = workDir.absolutePath.toPath() / "track-1"
            fileSystem.createDirectories(stagingTrackDir)
            val stagedFile = stagingTrackDir / "main.bin"
            fileSystem.write(stagedFile) { writeUtf8("x") }
            val launcher = InProcessRenderLauncher(fileSystem, BluntHatchet(), dispatcher)

            lateinit var starting: Job
            // The skip lands while the emulator thread is inside loadTrack: the source is built,
            // but withContext then throws instead of returning it.
            emulator.onLoad = { starting.cancel() }
            starting = launch { launcher.start(emulator, trackOf(), stagedFile, stagingTrackDir) }
            starting.join()

            assertTrue(starting.isCancelled)
            assertEquals(1, emulator.loads)
            assertEquals(1, emulator.teardowns, "the built source's emulator must be torn down")
            assertFalse(fileSystem.exists(stagingTrackDir), "the staging directory must be deleted")
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun `a teardown failure after a late cancel keeps the cancellation`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, EMULATOR_THREAD) }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val emulator = CountingEmulator()
            emulator.teardownFailure = IllegalStateException("teardown exploded")
            val stagingTrackDir = workDir.absolutePath.toPath() / "track-1"
            fileSystem.createDirectories(stagingTrackDir)
            val stagedFile = stagingTrackDir / "main.bin"
            fileSystem.write(stagedFile) { writeUtf8("x") }
            val hatchet = BluntHatchet()
            val launcher = InProcessRenderLauncher(fileSystem, hatchet, dispatcher)

            lateinit var starting: Job
            var caught: Throwable? = null
            emulator.onLoad = { starting.cancel() }
            starting = launch {
                try {
                    launcher.start(emulator, trackOf(), stagedFile, stagingTrackDir)
                } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                    caught = t
                    throw t
                }
            }
            starting.join()

            val failure = caught
            assertIs<CancellationException>(failure, "the cancelled caller must see its cancellation, not $failure")
            assertTrue(
                failure.suppressed.any { it.message == "teardown exploded" },
                "the teardown failure is kept as suppressed: ${failure.suppressed.toList()}",
            )
            assertEquals(1, emulator.teardowns, "teardown still runs once")
            assertEquals(listOf(EMULATOR_THREAD), emulator.teardownThreads, "teardown runs on the emulator dispatcher")
            assertFalse(fileSystem.exists(stagingTrackDir), "the staging directory is still deleted")
        } finally {
            executor.shutdown()
        }
    }

    private class CountingEmulator : Emulator() {
        @Volatile var onLoad: () -> Unit = {}

        @Volatile var loads = 0

        @Volatile var teardowns = 0

        @Volatile var teardownFailure: Throwable? = null

        // Thread names without the coroutine debug suffix (" @coroutine#2").
        val teardownThreads = mutableListOf<String>()

        override val supportedFileExtensions = listOf("bin")
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) {
            loads++
            onLoad()
        }
        override fun teardownInternal() {
            teardowns++
            teardownThreads += Thread.currentThread().name.substringBefore(" @")
            teardownFailure?.let { throw it }
        }
        override fun getLastError(): String? = null
        override fun getSampleRateInternal(): Int = 32_000
        override fun setTrackNumber(number: Int) = Unit
        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int = framesPerBuffer
    }

    private companion object {
        const val EMULATOR_THREAD = "emulator-thread"
    }

    private fun trackOf(): Track = Track(
        id = 1L,
        path = "/library/track.bin",
        source = "test",
        title = "Track",
        trackLengthMs = 60_000L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )
}
