package net.sigmabeta.chipbox.jvm

import net.sigmabeta.sage.appdirs.AppDirHost
import net.sigmabeta.sage.appdirs.appDataDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The data directories chipbox's desktop and CLI apps use hold the user's library locations,
 * settings and caches, so SAGE's resolver must keep producing the paths chipbox always used. Every
 * OS / environment combination is asserted with a host built by hand; no case reads the machine.
 * Expected paths are built with [File] so the comparison is separator-agnostic.
 */
class AppDataDirPathsTest {
    private val home = "/home/user"

    private fun host(osName: String, vararg env: Pair<String, String>) = AppDirHost(
        osName = osName,
        userHome = home,
        env = env.toMap()::get,
        property = { null },
    )

    private fun desktop(host: AppDirHost) = appDataDir(xdgName = "chipbox", nativeName = "Chipbox", host = host)

    private fun cli(host: AppDirHost) = appDataDir(xdgName = "chipbox-cli", nativeName = "Chipbox CLI", host = host)

    @Test
    fun `linux without XDG_DATA_HOME falls back to local share`() {
        assertEquals(File("$home/.local/share/chipbox"), desktop(host("Linux")))
    }

    @Test
    fun `linux honours an absolute XDG_DATA_HOME`() {
        assertEquals(File("/custom/data/chipbox"), desktop(host("Linux", "XDG_DATA_HOME" to "/custom/data")))
    }

    @Test
    fun `linux ignores a relative or blank XDG_DATA_HOME`() {
        assertEquals(File("$home/.local/share/chipbox"), desktop(host("Linux", "XDG_DATA_HOME" to "relative/path")))
        assertEquals(File("$home/.local/share/chipbox"), desktop(host("Linux", "XDG_DATA_HOME" to " ")))
    }

    @Test
    fun `the cli keeps its own leaf on every OS`() {
        assertEquals(File("$home/.local/share/chipbox-cli"), cli(host("Linux")))
        assertEquals(File("$home/Library/Application Support/Chipbox CLI"), cli(host("Mac OS X")))
        assertEquals(
            File("C:\\Users\\u\\AppData\\Local", "Chipbox CLI"),
            cli(host("Windows 11", "LOCALAPPDATA" to "C:\\Users\\u\\AppData\\Local")),
        )
    }

    @Test
    fun `macOS uses Application Support with the native name`() {
        assertEquals(File("$home/Library/Application Support/Chipbox"), desktop(host("Mac OS X")))
        assertEquals(File("$home/Library/Application Support/Chipbox"), desktop(host("Darwin")))
    }

    @Test
    fun `windows prefers LOCALAPPDATA`() {
        val dir = desktop(
            host(
                "Windows 11",
                "LOCALAPPDATA" to "C:\\Users\\u\\AppData\\Local",
                "APPDATA" to "C:\\Users\\u\\AppData\\Roaming",
            ),
        )
        assertEquals(File("C:\\Users\\u\\AppData\\Local", "Chipbox"), dir)
    }

    @Test
    fun `windows falls back to APPDATA then to the home AppData Local`() {
        val viaAppData = desktop(host("Windows 10", "APPDATA" to "C:\\Users\\u\\AppData\\Roaming"))
        assertEquals(File("C:\\Users\\u\\AppData\\Roaming", "Chipbox"), viaAppData)

        val viaHome = desktop(host("Windows 10"))
        assertEquals(File(File(home, "AppData/Local").path, "Chipbox"), viaHome)
    }
}
