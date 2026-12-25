import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The `key=value` file the app and benchmark read at runtime: sorted, one line each, byte-stable. */
class WriteBuildInfoTest {

    @Test
    fun `entries are written sorted, one key=value line each`() {
        val text = WriteBuildInfo.render(mapOf("second" to "1700000000000", "first" to "feature/a=b"))

        assertEquals("first=feature/a=b\nsecond=1700000000000\n", text)
    }

    @Test
    fun `an empty value is kept so the reader can tell it was unknown`() {
        assertEquals("second=\n", WriteBuildInfo.render(mapOf("second" to "")))
    }

    @Test
    fun `a line break in a value cannot start another entry`() {
        assertEquals("first=a b\n", WriteBuildInfo.render(mapOf("first" to "a\nb")))
    }

    @Test
    fun `a key holding the separator is rejected`() {
        assertFailsWith<IllegalArgumentException> { WriteBuildInfo.render(mapOf("a=b" to "c")) }
    }
}
