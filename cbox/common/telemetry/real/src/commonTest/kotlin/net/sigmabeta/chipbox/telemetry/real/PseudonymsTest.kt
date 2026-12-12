package net.sigmabeta.chipbox.telemetry.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [Pseudonyms]. The expected values are pinned against an independent
 * implementation of the same byte string (`printf … | shasum -a 256`, truncated to 16 hex chars),
 * so a change to the construction fails here instead of silently splitting the play counts in two.
 */
class PseudonymsTest {

    @Test
    fun `track pseudonym is the pinned hash of the normalised titles and platform`() {
        assertEquals("f74cae70bbae5082", Pseudonyms.track("Super Metroid", "Title Theme", "SNES"))
    }

    @Test
    fun `game pseudonym is the pinned hash of the normalised title and platform`() {
        assertEquals("ca316d57c89f87a9", Pseudonyms.game("Super Metroid", "SNES"))
    }

    @Test
    fun `artist pseudonym is the pinned hash of the normalised name`() {
        assertEquals("86af9a13517198ef", Pseudonyms.artist("Hiro Kazuo"))
    }

    @Test
    fun `identical input gives an identical pseudonym`() {
        assertEquals(
            Pseudonyms.track("Super Metroid", "Title Theme", "SNES"),
            Pseudonyms.track("Super Metroid", "Title Theme", "SNES"),
        )
        assertEquals(Pseudonyms.artist("Hiro Kazuo"), Pseudonyms.artist("Hiro Kazuo"))
    }

    @Test
    fun `case and whitespace variants normalise to the same pseudonym`() {
        val plain = Pseudonyms.track("Super Metroid", "Title Theme", "SNES")

        assertEquals(plain, Pseudonyms.track("super metroid", "title theme", "snes"))
        assertEquals(plain, Pseudonyms.track("  Super   Metroid ", "\tTitle  Theme", " snes "))
        assertEquals(Pseudonyms.artist("Hiro Kazuo"), Pseudonyms.artist("  hiro\t\tkazuo  "))
        assertEquals(Pseudonyms.game("Super Metroid", "SNES"), Pseudonyms.game("SUPER METROID", "snes"))
    }

    @Test
    fun `the same titles on another chip platform give another pseudonym`() {
        val snes = Pseudonyms.track("Super Metroid", "Title Theme", "SNES")
        val nes = Pseudonyms.track("Super Metroid", "Title Theme", "NES")

        assertNotEquals(snes, nes)
        assertEquals("efebc154693ec4fc", nes)
        assertNotEquals(Pseudonyms.game("Super Metroid", "SNES"), Pseudonyms.game("Super Metroid", "NES"))
    }

    @Test
    fun `track, game and artist pseudonyms differ for the same text`() {
        val text = "Super Metroid"
        assertEquals(
            3,
            setOf(
                Pseudonyms.track(text, text, text),
                Pseudonyms.game(text, text),
                Pseudonyms.artist(text),
            ).size,
        )
    }

    @Test
    fun `a pseudonym is sixteen lowercase hex characters with no part of the input`() {
        val values = listOf(
            Pseudonyms.track("Super Metroid", "Title Theme", "SNES"),
            Pseudonyms.game("Super Metroid", "SNES"),
            Pseudonyms.artist("Hiro Kazuo"),
        )

        for (value in values) {
            assertTrue(Regex("[0-9a-f]{16}").matches(value), "$value is 16 lowercase hex characters")
            for (fragment in listOf("super", "metroid", "title", "theme", "snes", "hiro", "kazuo")) {
                assertTrue(!value.contains(fragment), "$value leaks no part of the input")
            }
        }
    }
}
