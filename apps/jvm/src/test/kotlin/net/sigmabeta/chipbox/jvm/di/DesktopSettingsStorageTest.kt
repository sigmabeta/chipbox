package net.sigmabeta.chipbox.jvm.di

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The desktop settings file is user data: the bound [net.sigmabeta.sage.storage.common.Storage] must
 * keep reading what chipbox's old `JvmStorage` wrote to `<workDir>/settings.properties`, and must
 * keep writing something the old format can read.
 */
class DesktopSettingsStorageTest {
    private lateinit var workDir: File

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("desktop-settings").toFile()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `reads a file written by the old JvmStorage`() = runBlocking {
        // Byte-for-byte what the old class produced: Properties.store, that header, typed key prefixes.
        File(workDir, "settings.properties").outputStream().use {
            Properties().apply {
                setProperty("string.setting.theme.mode", "DARK")
                setProperty("string.odd key: with=chars é", "väl\nue")
                setProperty("int.setting.volume", "7")
                setProperty("int.setting.broken", "not-a-number")
            }.store(it, "Chipbox desktop settings")
        }

        val storage = desktopSettingsStorage(workDir)

        assertEquals("DARK", storage.savedStringFlow("setting.theme.mode").first())
        assertEquals("väl\nue", storage.savedStringFlow("odd key: with=chars é").first())
        assertEquals(7, storage.savedIntFlow("setting.volume").first())
        assertNull(storage.savedIntFlow("setting.broken").first())
        assertNull(storage.savedStringFlow("setting.missing").first())
    }

    @Test
    fun `writes the same file name and typed keys the old format used`() {
        val storage = desktopSettingsStorage(workDir)

        storage.saveString("setting.theme.mode", "LIGHT")
        storage.saveInt("setting.volume", 3)

        val written = Properties().apply { File(workDir, "settings.properties").inputStream().use(::load) }
        assertEquals("LIGHT", written.getProperty("string.setting.theme.mode"))
        assertEquals("3", written.getProperty("int.setting.volume"))
        assertEquals(2, written.size)
        assertEquals(listOf("settings.properties"), workDir.list()!!.toList(), "no temp file may be left behind")
    }

    @Test
    fun `values survive reopening the file`() = runBlocking {
        desktopSettingsStorage(workDir).apply {
            saveString("a", "one")
            saveInt("b", 2)
        }

        val reopened = desktopSettingsStorage(workDir)

        assertEquals("one", reopened.savedStringFlow("a").first())
        assertEquals(2, reopened.savedIntFlow("b").first())
    }
}
