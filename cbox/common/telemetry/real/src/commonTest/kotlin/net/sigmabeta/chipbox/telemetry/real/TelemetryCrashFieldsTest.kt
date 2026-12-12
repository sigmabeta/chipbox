package net.sigmabeta.chipbox.telemetry.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TelemetryCrashFieldsTest {
    @Test
    fun `a JVM stack keeps its frames and exception types and drops every message`() {
        val stack = """
            java.lang.IllegalStateException: cannot read /storage/emulated/0/Music/alice/track.spc
            and a second line of the message
            	at net.sigmabeta.chipbox.reader.SpcReader.read(SpcReader.kt:42)
            	at java.base/java.lang.Thread.run(Thread.java:1583)
            	at net.sigmabeta.chipbox.R8.a(Unknown Source:3)
            	Suppressed: java.lang.RuntimeException: close failed for Secret Title
            		at java.io.FileInputStream.close(FileInputStream.java:10)
            Caused by: java.io.FileNotFoundException: /storage/emulated/0/Music/alice/track.spc (No such file)
            	at java.io.FileInputStream.open0(Native Method)
            	... 3 more
        """.trimIndent()

        assertEquals(
            """
            java.lang.IllegalStateException
            	at net.sigmabeta.chipbox.reader.SpcReader.read(SpcReader.kt:42)
            	at java.base/java.lang.Thread.run(Thread.java:1583)
            	at net.sigmabeta.chipbox.R8.a(Unknown Source:3)
            	Suppressed: java.lang.RuntimeException
            		at java.io.FileInputStream.close(FileInputStream.java:10)
            Caused by: java.io.FileNotFoundException
            	at java.io.FileInputStream.open0(Native Method)
            	... 3 more
            """.trimIndent(),
            TelemetryCrashFields.stack(stack),
        )
    }

    @Test
    fun `a line shaped like a frame but carrying text is dropped`() {
        assertEquals(
            "java.lang.Error",
            TelemetryCrashFields.stack("java.lang.Error: x\n\tat a.B.c(Secret Title.spc)"),
        )
    }

    @Test
    fun `a browser frame whose function part carries text is dropped`() {
        assertEquals(
            "TypeError",
            TelemetryCrashFields.stack(
                "TypeError: x\n    at Secret Title (https://music.example.org/app/chipbox.js:1:2)",
            ),
        )
    }

    @Test
    fun `a browser frame keeps its new, async and as-function prefixes`() {
        val stack = listOf(
            "TypeError",
            "    at new Foo (https://music.example.org/app/chipbox.js:1:2)",
            "    at async bar (https://music.example.org/app/chipbox.js:3:4)",
            "    at Object.baz [as qux] (https://music.example.org/app/chipbox.js:5:6)",
        ).joinToString("\n")

        assertEquals(
            listOf(
                "TypeError",
                "    at new Foo (https://…/chipbox.js:1:2)",
                "    at async bar (https://…/chipbox.js:3:4)",
                "    at Object.baz [as qux] (https://…/chipbox.js:5:6)",
            ).joinToString("\n"),
            TelemetryCrashFields.stack(stack),
        )
    }

    @Test
    fun `an exception class that is not a type becomes unknown`() {
        assertEquals("unknown", TelemetryCrashFields.exceptionClass("Secret Title"))
    }

    @Test
    fun `a browser stack keeps the error name and its frames, with each URL reduced`() {
        val stack = listOf(
            "TypeError: Secret Title is undefined",
            "and more of the message",
            "    at play (https://music.example.org/app/chipbox.js:12:345)",
            "    at new Player (https://music.example.org/chipbox.js:1:2)",
            "    at https://music.example.org/chipbox.js?v=3:4:5",
            "play@https://music.example.org/app/chipbox.js:12:345",
            "@https://music.example.org/chipbox.js:7:8",
        ).joinToString("\n")

        assertEquals(
            listOf(
                "TypeError",
                "    at play (https://…/chipbox.js:12:345)",
                "    at new Player (https://…/chipbox.js:1:2)",
                "    at https://…/chipbox.js:4:5",
                "play@https://…/chipbox.js:12:345",
                "@https://…/chipbox.js:7:8",
            ).joinToString("\n"),
            TelemetryCrashFields.stack(stack),
        )
    }

    @Test
    fun `a long stack is cut at a line boundary within the limit`() {
        val frame = "\tat net.sigmabeta.chipbox.Deep.recurse(Deep.kt:10)"
        val stack = (listOf("java.lang.StackOverflowError") + List(1_000) { frame }).joinToString("\n")

        val capped = TelemetryCrashFields.stack(stack)

        assertTrue(capped.length <= TelemetryCrashFields.MAX_STACK_LENGTH, "length ${capped.length}")
        val lines = capped.lines()
        assertEquals("java.lang.StackOverflowError", lines.first())
        assertEquals("…", lines.last())
        assertTrue(lines.drop(1).dropLast(1).all { it == frame })
    }

    @Test
    fun `recent errors are the newest 16 tags, a blank one unknown`() {
        val tags = (1..19).map { "Tag$it" } + ""

        val kept = TelemetryCrashFields.recentErrors(tags)

        assertEquals((5..19).map { "Tag$it" } + "unknown", kept)
    }
}
