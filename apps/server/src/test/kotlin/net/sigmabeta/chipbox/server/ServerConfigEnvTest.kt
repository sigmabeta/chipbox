package net.sigmabeta.chipbox.server

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The environment contract of `chipbox-server`: variable names, defaults and how values are read. */
class ServerConfigEnvTest {
    private val library = Files.createTempDirectory("chipbox-library").toFile()
    private val work = Files.createTempDirectory("chipbox-work").toFile()

    @Test
    fun `only the library is required and everything else has its default`() {
        val config = ServerConfig.fromEnv(mapOf("CHIPBOX_LIBRARY_DIR" to library.path, "CHIPBOX_WORK_DIR" to work.path))

        assertEquals(library, config.libraryDir)
        assertEquals(work, config.workDir)
        assertEquals(File(work, "library.sqlite"), config.dbPath)
        assertEquals(8080, config.port)
        assertEquals("0.0.0.0", config.bindHost)
        assertEquals(emptyList(), config.corsAllowedOrigins)
    }

    @Test
    fun `every optional variable is read`() {
        val config = ServerConfig.fromEnv(
            mapOf(
                "CHIPBOX_LIBRARY_DIR" to library.path,
                "CHIPBOX_WORK_DIR" to work.path,
                "CHIPBOX_DB_PATH" to "/data/chipbox.sqlite",
                "CHIPBOX_PORT" to "9090",
                "CHIPBOX_BIND_HOST" to "127.0.0.1",
                "CHIPBOX_CORS_ALLOWED_ORIGINS" to " http://a.lan , ,https://b.lan",
            ),
        )

        assertEquals(File("/data/chipbox.sqlite"), config.dbPath)
        assertEquals(9090, config.port)
        assertEquals("127.0.0.1", config.bindHost)
        assertEquals(listOf("http://a.lan", "https://b.lan"), config.corsAllowedOrigins)
    }

    @Test
    fun `blank and unusable values fall back to the defaults`() {
        val config = ServerConfig.fromEnv(
            mapOf(
                "CHIPBOX_LIBRARY_DIR" to library.path,
                "CHIPBOX_WORK_DIR" to work.path,
                "CHIPBOX_DB_PATH" to " ",
                "CHIPBOX_PORT" to "eighty",
                "CHIPBOX_BIND_HOST" to "",
            ),
        )

        assertEquals(File(work, "library.sqlite"), config.dbPath)
        assertEquals(8080, config.port)
        assertEquals("0.0.0.0", config.bindHost)
    }
}
