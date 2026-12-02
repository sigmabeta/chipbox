package net.sigmabeta.chipbox.features.nowplaying.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SetlistMoveTest {
    private data class Case(
        val name: String,
        val from: Int,
        val to: Int,
        val header: Int,
        val rows: Int,
        val expected: SetlistMove?,
    )

    @Test
    fun translatesLazyIndicesToSetlistIndices() {
        listOf(
            Case("no header, middle", 1, 3, 0, 5, SetlistMove(1, 3)),
            Case("no header, last row", 0, 4, 0, 5, SetlistMove(0, 4)),
            Case("header, middle", 2, 3, 1, 5, SetlistMove(1, 2)),
            Case("header, first row to last row", 1, 5, 1, 5, SetlistMove(0, 4)),
            Case("header, last row to first row", 5, 1, 1, 5, SetlistMove(4, 0)),
            Case("header, target on header clamps to first row", 3, 0, 1, 5, SetlistMove(2, 0)),
            Case("target past the end clamps to last row", 1, 9, 1, 5, SetlistMove(0, 4)),
            Case("no header, target past the end clamps", 0, 9, 0, 5, SetlistMove(0, 4)),
            Case("source on header is ignored", 0, 2, 1, 5, null),
            Case("source out of range is ignored", 6, 2, 1, 5, null),
            Case("empty list", 0, 0, 0, 0, null),
        ).forEach { case ->
            assertEquals(case.expected, setlistMove(case.from, case.to, case.header, case.rows), case.name)
        }
    }

    @Test
    fun noHeaderNoRowsIgnoresEverything() {
        assertNull(setlistMove(0, 1, 0, 0))
    }
}
