package net.sigmabeta.chipbox.server.di

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** An update must find the library an installed server scans: the list stays in `<workDir>/library-locations.txt`. */
class ServerLibraryLocationsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the folders an installed server saved are still its library`() {
        val workDir = temporaryFolder.newFolder("work")
        val saved = File(workDir, "library-locations.txt").apply { writeText("/music/SNES\n/music/Genesis") }

        val source = ServerContentSourceModule.provideLocalFileContentSource(workDir)

        assertEquals(listOf("/music/SNES", "/music/Genesis"), source.locations.value.map { it.identifier })
        source.removeLibraryLocation("/music/SNES")
        assertEquals("/music/Genesis", saved.readText())
    }
}
