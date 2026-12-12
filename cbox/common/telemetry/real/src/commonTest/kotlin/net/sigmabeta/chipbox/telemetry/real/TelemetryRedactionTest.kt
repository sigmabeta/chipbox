package net.sigmabeta.chipbox.telemetry.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TelemetryRedactionTest {
    @Test
    fun `a unix path becomes its file name`() {
        assertEquals(
            "Failed to open 01 Title.spc",
            TelemetryRedaction.message("Failed to open /home/alice/Music/Zelda/01 Title.spc"),
        )
        assertEquals("Failed to open track.spc", TelemetryRedaction.message("Failed to open /home/alice/track.spc"))
    }

    @Test
    fun `a windows drive path becomes its file name`() {
        assertEquals(
            "open track.spc failed",
            TelemetryRedaction.message("""open C:\Users\alice\Music\track.spc failed"""),
        )
    }

    @Test
    fun `a windows network path becomes its file name`() {
        assertEquals("open track.spc failed", TelemetryRedaction.message("""open \\nas\music\alice\track.spc failed"""))
    }

    @Test
    fun `file and content uris keep only their last segment`() {
        assertEquals("read file://…/track.spc", TelemetryRedaction.message("read file:///home/alice/track.spc"))
        assertEquals(
            "read content://…/Alice Music",
            TelemetryRedaction.message(
                "read content://com.android.externalstorage.documents/tree/primary%3AAlice%20Music",
            ),
        )
    }

    @Test
    fun `web urls lose their host, path and query`() {
        assertEquals(
            "GET https://…/cover.png failed",
            TelemetryRedaction.message(
                "GET https://alice:pw@music.example.org:8443/api/files/cover.png?token=x failed",
            ),
        )
    }

    @Test
    fun `email addresses are removed`() {
        assertEquals(
            "no account for …, retry",
            TelemetryRedaction.message("no account for alice.smith+chip@mail.example.com, retry"),
        )
    }

    @Test
    fun `ip addresses are removed`() {
        assertEquals("connect to … refused", TelemetryRedaction.message("connect to 192.168.1.20:8080 refused"))
        assertEquals(
            "connect to … refused",
            TelemetryRedaction.message("connect to [fe80::1ff:fe23:4567:890a]:80 refused"),
        )
    }

    @Test
    fun `a message is capped at 1024 characters`() {
        val capped = TelemetryRedaction.message("x".repeat(5_000))

        assertEquals(1_024, capped.length)
        assertTrue(capped.endsWith("…"))
    }

    @Test
    fun `only the 16 newest recent errors are kept, each capped at 256 characters`() {
        val errors = (1..20).map { "error $it at /home/alice/file$it.spc " + "y".repeat(300) }

        val redacted = TelemetryRedaction.recentErrors(errors)

        assertEquals(16, redacted.size)
        assertTrue(redacted.first().startsWith("error 5 at file5.spc "), redacted.first())
        assertTrue(redacted.last().startsWith("error 20 at file20.spc "), redacted.last())
        assertTrue(redacted.all { it.length == 256 && it.endsWith("…") })
    }

    @Test
    fun `stack frames stay intact while message lines are redacted`() {
        val stack = """
            java.lang.IllegalStateException: cannot read /storage/emulated/0/Music/alice/track.spc
            	at net.sigmabeta.chipbox.reader.SpcReader.read(SpcReader.kt:42)
            	at java.base/java.lang.Thread.run(Thread.java:1583)
            Caused by: java.io.FileNotFoundException: /storage/emulated/0/Music/alice/track.spc (No such file)
            	at java.io.FileInputStream.open0(Native Method)
            	... 3 more
        """.trimIndent()

        assertEquals(
            """
            java.lang.IllegalStateException: cannot read track.spc
            	at net.sigmabeta.chipbox.reader.SpcReader.read(SpcReader.kt:42)
            	at java.base/java.lang.Thread.run(Thread.java:1583)
            Caused by: java.io.FileNotFoundException: track.spc (No such file)
            	at java.io.FileInputStream.open0(Native Method)
            	... 3 more
            """.trimIndent(),
            TelemetryRedaction.stack(stack),
        )
    }

    @Test
    fun `a browser stack keeps the script name with its line and column`() {
        val stack = "TypeError: x is undefined\n" +
            "    at play (https://music.example.org/chipbox.js:12:345)\n" +
            "play@https://music.example.org/chipbox.js:12:345"

        assertEquals(
            "TypeError: x is undefined\n" +
                "    at play (https://…/chipbox.js:12:345)\n" +
                "play@https://…/chipbox.js:12:345",
            TelemetryRedaction.stack(stack),
        )
    }

    @Test
    fun `a long stack is cut at a line boundary within the limit`() {
        val frame = "\tat net.sigmabeta.chipbox.Deep.recurse(Deep.kt:10)"
        val stack = (listOf("java.lang.StackOverflowError") + List(1_000) { frame }).joinToString("\n")

        val capped = TelemetryRedaction.stack(stack)

        assertTrue(capped.length <= TelemetryRedaction.MAX_STACK_LENGTH, "length ${capped.length}")
        val lines = capped.lines()
        assertEquals("java.lang.StackOverflowError", lines.first())
        assertEquals("…", lines.last())
        assertTrue(lines.drop(1).dropLast(1).all { it == frame })
    }
}
