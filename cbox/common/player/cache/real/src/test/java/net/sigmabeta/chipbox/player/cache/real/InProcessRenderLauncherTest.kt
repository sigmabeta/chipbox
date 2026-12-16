package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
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

    private class CountingEmulator : Emulator() {
        @Volatile var onLoad: () -> Unit = {}

        @Volatile var loads = 0

        @Volatile var teardowns = 0

        override val supportedFileExtensions = listOf("bin")
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) {
            loads++
            onLoad()
        }
        override fun teardownInternal() {
            teardowns++
        }
        override fun getLastError(): String? = null
        override fun getSampleRateInternal(): Int = 32_000
        override fun setTrackNumber(number: Int) = Unit
        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int = framesPerBuffer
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
