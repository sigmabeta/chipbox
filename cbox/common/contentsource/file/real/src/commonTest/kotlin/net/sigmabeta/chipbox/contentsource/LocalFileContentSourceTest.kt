package net.sigmabeta.chipbox.contentsource

import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalFileContentSourceTest {

    private val fileSystem = FakeFileSystem()

    private fun source() = LocalFileContentSource(fileSystem, "/work/locations.txt".toPath())

    @Test
    fun `a file found by the walk opens by its identifier`() = runTest {
        fileSystem.createDirectories("/music/SNES".toPath())
        fileSystem.write("/music/SNES/track.spc".toPath()) { writeUtf8("tune") }
        val source = source()
        source.addLocation("/music".toPath())

        val found = source.scanFolders().single().files.single()

        assertEquals("tune", source.openBytes(found.identifier)?.decodeToString())
    }

    @Test
    fun `a folder or a missing file has no bytes`() = runTest {
        fileSystem.createDirectories("/music".toPath())

        assertNull(source().openBytes("/music"))
        assertNull(source().openBytes("/music/gone.spc"))
    }

    @Test
    fun `tracks scanned earlier still find their source`() {
        assertEquals("file", source().sourceId)
    }
}
