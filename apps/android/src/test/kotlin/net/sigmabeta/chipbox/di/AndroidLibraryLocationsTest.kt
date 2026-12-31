package net.sigmabeta.chipbox.di

import android.content.ContextWrapper
import net.sigmabeta.chipbox.contentsource.AndroidFileContentSourceModule
import okio.FileSystem
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** An update must find the folders the user added: the list stays in `<filesDir>/library-locations.txt`. */
class AndroidLibraryLocationsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the folders an installed app saved are still its library`() {
        val appFiles = temporaryFolder.newFolder("files")
        val saved = File(appFiles, "library-locations.txt").apply { writeText("/music/SNES\n/music/Genesis") }
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = appFiles
        }

        val source = AndroidFileContentSourceModule.provideLocalFileContentSource(context, FileSystem.SYSTEM)

        assertEquals(listOf("/music/SNES", "/music/Genesis"), source.locations.value.map { it.identifier })
        source.removeLibraryLocation("/music/SNES")
        assertEquals("/music/Genesis", saved.readText())
    }
}
