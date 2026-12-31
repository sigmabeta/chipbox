package net.sigmabeta.chipbox.cli

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** An update must find the folders the user added: the list stays in `<workDir>/library-locations.txt`. */
class SavedLocationsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the folders an earlier run saved are still the library`() {
        val workDir = temporaryFolder.newFolder("work")
        val saved = File(workDir, "library-locations.txt").apply { writeText("/music/SNES\n/music/Genesis") }

        val library = ChipboxLibrary(workDir)

        assertEquals(listOf("/music/SNES", "/music/Genesis"), library.savedLocations())
        library.removeLibraryFolder("/music/SNES")
        assertEquals("/music/Genesis", saved.readText())
    }
}
