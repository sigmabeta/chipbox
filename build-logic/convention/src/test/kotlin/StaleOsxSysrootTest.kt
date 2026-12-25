import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StaleOsxSysrootTest {

    @Test
    fun `reports a sysroot whose SDK directory is gone`() {
        val cache = """
            //This is the CMakeCache file.
            CMAKE_OSX_SYSROOT:PATH=/Library/Developer/CommandLineTools/SDKs/MacOSX27.0.sdk
            ZLIB_INCLUDE_DIR:PATH=/Library/Developer/CommandLineTools/SDKs/MacOSX27.0.sdk/usr/include
        """.trimIndent()

        assertEquals(
            "/Library/Developer/CommandLineTools/SDKs/MacOSX27.0.sdk",
            staleOsxSysroot(cache) { false },
        )
    }

    @Test
    fun `keeps a sysroot whose SDK directory still exists`() {
        val cache = "CMAKE_OSX_SYSROOT:PATH=/Applications/Xcode.app/SDKs/MacOSX27.2.sdk\n"

        assertNull(staleOsxSysroot(cache) { true })
    }

    @Test
    fun `ignores a cache with no sysroot entry`() {
        val cache = """
            CMAKE_C_COMPILER:FILEPATH=/usr/bin/clang
            ZLIB_INCLUDE_DIR:PATH=/usr/include
        """.trimIndent()

        assertNull(staleOsxSysroot(cache) { false })
    }

    @Test
    fun `ignores an empty sysroot, which is how a non-macOS configure records it`() {
        val cache = "CMAKE_OSX_SYSROOT:PATH=\n"

        assertNull(staleOsxSysroot(cache) { false })
    }

    @Test
    fun `ignores a bare SDK name, which CMake resolves at configure time`() {
        // A shell with SDKROOT=macosx exports makes this the recorded value; it is not a path that a
        // toolchain update can orphan, and treating it as missing would re-configure on every build.
        val cache = "CMAKE_OSX_SYSROOT:STRING=macosx\n"

        assertNull(staleOsxSysroot(cache) { false })
    }

    @Test
    fun `reads the sysroot entry, not a lookalike key`() {
        val cache = """
            CMAKE_OSX_SYSROOT-ADVANCED:INTERNAL=1
            //ADVANCED property for variable: CMAKE_OSX_SYSROOT
            CMAKE_OSX_SYSROOT:PATH=/gone/MacOSX99.0.sdk
        """.trimIndent()

        assertEquals("/gone/MacOSX99.0.sdk", staleOsxSysroot(cache) { false })
    }

    @Test
    fun `passes the recorded path to the existence check`() {
        val seen = mutableListOf<String>()

        staleOsxSysroot("CMAKE_OSX_SYSROOT:PATH=/sdk/MacOSX27.2.sdk\n") {
            seen += it
            true
        }

        assertEquals(listOf("/sdk/MacOSX27.2.sdk"), seen)
    }
}
