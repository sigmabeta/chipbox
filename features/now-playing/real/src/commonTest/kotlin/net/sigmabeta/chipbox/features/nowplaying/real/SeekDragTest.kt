package net.sigmabeta.chipbox.features.nowplaying.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SeekDragTest {
    private val drag = SeekDrag(lengthMs = 150_000L, positionMs = 100_000L)

    @Test
    fun `seeks to where it was let go of whatever the length is by then`() {
        for (lengthMs in listOf(100_000L, 150_000L, 162_000L)) assertEquals(100_000L, drag.target(lengthMs))
    }

    @Test
    fun `doesn't seek past the end of a track that got shorter meanwhile`() {
        assertNull(drag.target(46_000L))
    }
}
