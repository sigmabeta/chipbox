package net.sigmabeta.chipbox.crash.real

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StructuralStackTest {
    private val run = StackTraceElement("com.example.app.Main", "run", "Main.kt", 7)
    private val read = StackTraceElement("com.example.app.Reader", "read", "Reader.kt", 42)
    private val open = StackTraceElement("java.io.FileInputStream", "open0", null, -2)

    @Test
    fun `it has the types and frames of the exception, its causes and its suppressed exceptions`() {
        val cause = IOException("Zelda").at(open, read, run)
        val crash = IllegalStateException("Zelda", cause).at(run)
        crash.addSuppressed(IllegalArgumentException("Zelda").at(read, run))

        assertEquals(
            listOf(
                "java.lang.IllegalStateException",
                "\tat com.example.app.Main.run(Main.kt:7)",
                "\tSuppressed: java.lang.IllegalArgumentException",
                "\t\tat com.example.app.Reader.read(Reader.kt:42)",
                "\t\t... 1 more",
                "Caused by: java.io.IOException",
                "\tat java.io.FileInputStream.open0(Native Method)",
                "\tat com.example.app.Reader.read(Reader.kt:42)",
                "\t... 1 more",
            ).joinToString("\n"),
            structuralStack(crash),
        )
    }

    @Test
    fun `no text of a message or a toString is in it, whatever its shape`() {
        val shaped = listOf("x", "Caused by: Zelda", "\tat com.example.Zelda.secret(Zelda.kt:1)").joinToString("\n")

        listOf(IOException(shaped), TextOnly("Zelda: not found"), TextOnly("Zelda"), TextOnly(shaped)).forEach {
            val stack = structuralStack(IllegalStateException(shaped, it.at(read)).at(run))
            assertFalse("Zelda" in stack, stack)
        }
    }

    @Test
    fun `a frame that is not code is left out`() {
        val boundary = StackTraceElement("\b\b\b(Coroutine boundary", "\b)", "Secret Title", 1)

        assertEquals(
            "java.io.IOException\n\tat com.example.app.Main.run(Main.kt:7)",
            structuralStack(IOException().at(boundary, run)),
        )
    }

    @Test
    fun `a cycle of causes ends`() {
        val first = IOException().at(read)
        val second = IllegalStateException(first).at(run)
        first.initCause(second)

        assertEquals(2, structuralStack(first).lines().count { "\tat " !in it })
    }

    @Test
    fun `a long stack and an endless chain of causes stay within the limit`() {
        val deep = StackOverflowError().at(*Array(1_024) { read })
        val chain = structuralStack(Endless())

        assertTrue(structuralStack(deep).length <= 8_192)
        assertTrue(chain.length <= 8_192)
        assertTrue(chain.endsWith("\n…"), chain.takeLast(50))
    }

    @Test
    fun `an exception whose getters throw still gives its type`() {
        assertEquals(Unreadable::class.java.name, structuralStack(Unreadable()))
    }

    private fun <T : Throwable> T.at(vararg frames: StackTraceElement): T = apply { stackTrace = frames }

    private class TextOnly(private val text: String) : Exception(text) {
        override fun toString(): String = text
    }

    private class Endless : Exception() {
        override val cause: Throwable get() = Endless()
    }

    private class Unreadable : Exception() {
        override fun getStackTrace(): Array<StackTraceElement> = error("unreadable")
    }
}
