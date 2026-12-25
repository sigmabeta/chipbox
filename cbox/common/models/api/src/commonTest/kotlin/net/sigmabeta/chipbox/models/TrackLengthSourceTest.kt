package net.sigmabeta.chipbox.models

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackLengthSourceTest {

    @Test
    fun a_length_the_scanner_or_a_detector_gave_is_made_up_whatever_it_is() {
        for (source in listOf(TrackLengthSource.DEFAULT, TrackLengthSource.DETECTED)) {
            assertTrue(track(source, DEFAULT_LENGTH_MS).hasMadeUpLength, "$source")
            assertTrue(track(source, 97_000L).hasMadeUpLength, "$source")
        }
    }

    @Test
    fun a_length_from_the_file_is_never_made_up() {
        assertFalse(track(TrackLengthSource.FILE, DEFAULT_LENGTH_MS).hasMadeUpLength)
        assertFalse(track(TrackLengthSource.FILE, 97_000L).hasMadeUpLength)
    }

    @Test
    fun an_unrecorded_length_is_made_up_only_at_exactly_the_default() {
        assertTrue(track(TrackLengthSource.UNKNOWN, DEFAULT_LENGTH_MS).hasMadeUpLength)
        assertFalse(track(TrackLengthSource.UNKNOWN, DEFAULT_LENGTH_MS - 1).hasMadeUpLength)
        assertFalse(track(TrackLengthSource.UNKNOWN, DEFAULT_LENGTH_MS + 1).hasMadeUpLength)
    }

    private fun track(source: TrackLengthSource, lengthMs: Long) = Track(
        id = 1L,
        path = "/library/track.nsf",
        source = "test",
        title = "Track",
        trackLengthMs = lengthMs,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.NES,
        lengthSource = source,
    )
}
