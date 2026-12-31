package net.sigmabeta.chipbox.features.folderpicker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.library.LibraryLocationInfo
import net.sigmabeta.sage.library.screens.FolderPickerAction
import net.sigmabeta.sage.library.screens.StorageVolumeProvider
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetry.Call
import net.sigmabeta.sage.testing.setUpMainDispatcher
import net.sigmabeta.sage.testing.single
import net.sigmabeta.sage.testing.tearDownMainDispatcher
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Chipbox adds to SAGE's folder picker, whose own behaviour is tested there. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderPickerViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val telemetry = FakeTelemetry()
    private val scanner = CountingScanner(dispatcher)
    private val fileSystem = FakeFileSystem().apply { createDirectories("/music/SNES".toPath()) }

    @BeforeTest
    fun setUp() {
        setUpMainDispatcher(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        tearDownMainDispatcher()
    }

    @Test
    fun `adding a folder starts a scan and reports folder_added once`() {
        val source = FakeLibrarySource()

        addFolder(source, "/music/SNES")

        assertEquals(listOf("/music/SNES"), source.addedLocations)
        assertEquals(1, scanner.startCount)
        assertEquals(listOf<Call>(Call.Action(ChipboxAction.FOLDER_ADDED, null)), telemetry.calls)
    }

    @Test
    fun `a folder that overlaps one in the library is not reported`() {
        addFolder(FakeLibrarySource(initial = listOf(LibraryLocationInfo("/music", "music"))), "/music/SNES")

        assertEquals(0, scanner.startCount)
        assertEquals(emptyList(), telemetry.calls)
    }

    @Test
    fun `a folder that can't be added is not reported`() {
        val source = object : LibrarySource by FakeLibrarySource() {
            override fun addLibraryLocation(identifier: String): Unit =
                throw IllegalArgumentException("Not a folder: $identifier")
        }

        addFolder(source, "/music/SNES")

        assertEquals(0, scanner.startCount)
        assertEquals(emptyList(), telemetry.calls)
    }

    private fun addFolder(source: LibrarySource, path: String) {
        val vm = FolderPickerViewModel(
            librarySource = source,
            scanner = scanner,
            fileSystem = fileSystem,
            dispatchers = SageDispatchers.single(dispatcher),
            storageVolumeProvider = StorageVolumeProvider.None,
            telemetry = telemetry,
            stringProvider = FakeStringProvider.ids(),
        )
        vm.sendAction(FolderPickerAction.FolderClicked(path))
        vm.sendAction(FolderPickerAction.AddThisFolderClicked(path))
    }
}
