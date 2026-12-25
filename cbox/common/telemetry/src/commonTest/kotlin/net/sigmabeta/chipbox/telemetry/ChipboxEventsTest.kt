package net.sigmabeta.chipbox.telemetry

import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetryValue
import net.sigmabeta.sage.telemetry.TelemetryDetail
import net.sigmabeta.sage.testing.FakeTelemetry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Chipbox's own Events. Installed apps already send these names, so a change here splits their history. */
class ChipboxEventsTest {
    private val telemetry = FakeTelemetry()

    @Test
    fun `play carries the pseudonyms, platform, extension and length`() {
        telemetry.recordPlay(
            TelemetryPlay(
                trackPseudonym = "track-hash",
                gamePseudonym = "game-hash",
                artistPseudonyms = listOf("second", "first"),
                trackPlatform = "snes",
                extension = "spc",
                lengthMs = 123_456,
            )
        )

        assertEquals("play", recorded().name)
        assertEquals(
            mapOf(
                "track_pseudonym" to TelemetryValue.Text("track-hash"),
                "game_pseudonym" to TelemetryValue.Text("game-hash"),
                "artist_pseudonyms" to TelemetryValue.Text("first,second"),
                "track_platform" to TelemetryValue.Text("snes"),
                "extension" to TelemetryValue.Text("spc"),
                "length_ms" to TelemetryValue.Integer(123_456),
            ),
            recorded().attributes,
        )
    }

    @Test
    fun `play leaves out an unknown game and missing artists`() {
        telemetry.recordPlay(TelemetryPlay("track-hash", null, emptyList(), "nes", "nsf", 1))

        assertTrue("game_pseudonym" !in recorded().attributes)
        assertTrue("artist_pseudonyms" !in recorded().attributes)
    }

    @Test
    fun `rescan_finished is an action Event with the four counts`() {
        telemetry.recordRescanFinished(games = 3, tracks = 40, failures = 1, skipped = 2)

        assertEquals("action", recorded().name)
        assertEquals(
            mapOf(
                "action" to TelemetryValue.Text("rescan_finished"),
                "games" to TelemetryValue.Integer(3),
                "tracks" to TelemetryValue.Integer(40),
                "failures" to TelemetryValue.Integer(1),
                "skipped" to TelemetryValue.Integer(2),
            ),
            recorded().attributes,
        )
    }

    @Test
    fun `the actions are these and no others`() {
        assertEquals(
            listOf(
                "favorite_toggled",
                "playlist_created",
                "playlist_tracks_added",
                "playlist_track_removed",
                "rescan_started",
                "folder_added",
                "folder_removed",
                "setting_changed",
            ),
            ChipboxAction.entries.map { it.wireName },
        )
    }

    @Test
    fun `the settings are these and no others`() {
        assertEquals(
            listOf(
                "theme=on",
                "resampler=on",
                "large_font=on",
                "small_font=on",
                "shuffle_skips_short_tracks=on",
                "normalize_volume=on",
                "muffle_glitches=on",
                "telemetry=on",
            ),
            ChipboxSetting.entries.map { TelemetryDetail.of(it, true).wireValue },
        )
    }

    @Test
    fun `a favorite says its kind only`() {
        assertEquals(
            listOf("kind=track", "kind=game", "kind=artist"),
            FavoriteKind.entries.map { TelemetryDetail.of(ChipboxDetailName.KIND, it).wireValue },
        )
    }

    private fun recorded(): TelemetryEvent =
        telemetry.calls.filterIsInstance<FakeTelemetry.Call.Recorded>().single().event
}
