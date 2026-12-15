package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.TelemetryPlay
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.analytics.http.TelemetryValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class RealChipboxTelemetryTest {
    private val sink = RecordingSink()

    @Test
    fun `app_open is recorded when consent is on`() {
        telemetry(consent = true).recordAppOpen()

        assertEquals(listOf("app_open"), sink.events.map { it.name })
        assertEquals(emptyMap(), sink.events.single().attributes)
    }

    @Test
    fun `app_open is not recorded when consent is off`() {
        telemetry(consent = false).recordAppOpen()

        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `screen_view carries the route key's simple class name and nothing else`() {
        val telemetry = telemetry(consent = true)

        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(GameDetail(id = 4242))
        telemetry.recordScreenView(TracksForArtist(artistId = 7, artistName = "Secret Name"))

        assertEquals(listOf("screen_view", "screen_view", "screen_view"), sink.events.map { it.name })
        assertEquals(
            listOf(
                mapOf("screen" to TelemetryValue.Text("Settings")),
                mapOf("screen" to TelemetryValue.Text("GameDetail")),
                mapOf("screen" to TelemetryValue.Text("TracksForArtist")),
            ),
            sink.events.map { it.attributes },
        )
        val sent = sink.events.joinToString { it.toString() }
        listOf("4242", "Secret Name", "id=", "artistId").forEach { arg ->
            assertTrue(arg !in sent, "a route argument was sent: $arg in $sent")
        }
    }

    @Test
    fun `a screen equal to the previous one is not sent again`() {
        val telemetry = telemetry(consent = true)

        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(GameDetail(id = 1))
        telemetry.recordScreenView(GameDetail(id = 2))
        telemetry.recordScreenView(Settings)

        assertEquals(
            listOf("Settings", "GameDetail", "Settings"),
            sink.events.map { (it.attributes.getValue("screen") as TelemetryValue.Text).value },
        )
    }

    @Test
    fun `crash carries its fields and the recent error tags joined by newlines`() {
        telemetry(consent = true).recordCrash(
            TelemetryCrash(
                exceptionClass = "IllegalStateException",
                thread = "main",
                stack = "at Game.kt:12",
                recentErrors = listOf("Scanner", "Player"),
                timestamp = Instant.fromEpochMilliseconds(123_456_789L),
            )
        )

        assertEquals(listOf("crash"), sink.events.map { it.name })
        assertEquals(
            mapOf(
                "exception_class" to TelemetryValue.Text("IllegalStateException"),
                "thread" to TelemetryValue.Text("main"),
                "stack" to TelemetryValue.Text("at Game.kt:12"),
                "recent_errors" to TelemetryValue.Text("Scanner\nPlayer"),
            ),
            sink.events.single().attributes,
        )
        assertEquals(Instant.fromEpochMilliseconds(123_456_789L), sink.events.single().timestamp)
    }

    @Test
    fun `error carries only the operation`() {
        telemetry(consent = true).recordError(operation = "scan")

        assertEquals(listOf("error"), sink.events.map { it.name })
        assertEquals(mapOf("operation" to TelemetryValue.Text("scan")), sink.events.single().attributes)
    }

    @Test
    fun `play carries the pseudonyms, platform, extension and length`() {
        telemetry(consent = true).recordPlay(
            TelemetryPlay(
                trackPseudonym = "track-hash",
                gamePseudonym = "game-hash",
                artistPseudonyms = listOf("second", "first"),
                trackPlatform = "snes",
                extension = "spc",
                lengthMs = 123_456,
            )
        )

        assertEquals(listOf("play"), sink.events.map { it.name })
        assertEquals(
            mapOf(
                "track_pseudonym" to TelemetryValue.Text("track-hash"),
                "game_pseudonym" to TelemetryValue.Text("game-hash"),
                "artist_pseudonyms" to TelemetryValue.Text("first,second"),
                "track_platform" to TelemetryValue.Text("snes"),
                "extension" to TelemetryValue.Text("spc"),
                "length_ms" to TelemetryValue.Integer(123_456),
            ),
            sink.events.single().attributes,
        )
    }

    @Test
    fun `play omits artist_pseudonyms when there is no artist`() {
        telemetry(consent = true).recordPlay(
            TelemetryPlay(
                trackPseudonym = "track-hash",
                gamePseudonym = "game-hash",
                artistPseudonyms = emptyList(),
                trackPlatform = "nes",
                extension = "nsf",
                lengthMs = 1,
            )
        )

        assertTrue("artist_pseudonyms" !in sink.events.single().attributes)
    }

    @Test
    fun `play omits game_pseudonym when the game is unknown`() {
        telemetry(consent = true).recordPlay(
            TelemetryPlay(
                trackPseudonym = "track-hash",
                gamePseudonym = null,
                artistPseudonyms = listOf("artist"),
                trackPlatform = "nes",
                extension = "nsf",
                lengthMs = 1,
            )
        )

        assertTrue("game_pseudonym" !in sink.events.single().attributes)
    }

    @Test
    fun `search_performed carries the result count and the screen`() {
        telemetry(consent = true).recordSearch(resultCount = 7, screen = "Search")

        assertEquals(listOf("search_performed"), sink.events.map { it.name })
        assertEquals(
            mapOf(
                "result_count" to TelemetryValue.Integer(7),
                "screen" to TelemetryValue.Text("Search"),
            ),
            sink.events.single().attributes,
        )
    }

    @Test
    fun `action carries its wire name and omits a null detail`() {
        telemetry(consent = true).recordAction(TelemetryAction.RESCAN_STARTED)

        assertEquals(listOf("action"), sink.events.map { it.name })
        assertEquals(
            mapOf("action" to TelemetryValue.Text("rescan_started")),
            sink.events.single().attributes,
        )
    }

    @Test
    fun `action includes a detail when given`() {
        telemetry(consent = true).recordAction(
            action = TelemetryAction.FAVORITE_TOGGLED,
            detail = TelemetryDetail.kind(FavoriteKind.TRACK),
        )

        assertEquals(listOf("action"), sink.events.map { it.name })
        assertEquals(
            mapOf(
                "action" to TelemetryValue.Text("favorite_toggled"),
                "detail" to TelemetryValue.Text("kind=track"),
            ),
            sink.events.single().attributes,
        )
    }

    @Test
    fun `rescan_finished is an action Event with the four counts`() {
        telemetry(consent = true).recordRescanFinished(games = 3, tracks = 40, failures = 1, skipped = 2)

        assertEquals(listOf("action"), sink.events.map { it.name })
        assertEquals(
            mapOf(
                "action" to TelemetryValue.Text("rescan_finished"),
                "games" to TelemetryValue.Integer(3),
                "tracks" to TelemetryValue.Integer(40),
                "failures" to TelemetryValue.Integer(1),
                "skipped" to TelemetryValue.Integer(2),
            ),
            sink.events.single().attributes,
        )
    }

    @Test
    fun `the new Events are not recorded when consent is off`() {
        val telemetry = telemetry(consent = false)

        telemetry.recordCrash(TelemetryCrash("Type", "main", "stack", emptyList()))
        telemetry.recordError(operation = "scan")
        telemetry.recordPlay(TelemetryPlay("track", "game", listOf("artist"), "snes", "spc", 1))
        telemetry.recordSearch(resultCount = 3, screen = "Search")
        telemetry.recordAction(TelemetryAction.FOLDER_ADDED)
        telemetry.recordRescanFinished(games = 1, tracks = 2, failures = 0, skipped = 0)

        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `screen_view is not recorded when consent is off`() {
        val consent = FakeTelemetryConsent(initial = false)
        val telemetry = RealChipboxTelemetry(sink, consent)

        telemetry.recordScreenView(Settings)
        consent.setEnabled(true)
        telemetry.recordScreenView(Settings)

        assertEquals(1, sink.events.size)
    }

    private fun telemetry(consent: Boolean) = RealChipboxTelemetry(sink, FakeTelemetryConsent(initial = consent))

    private data object Settings

    private data class GameDetail(val id: Long)

    private data class TracksForArtist(val artistId: Long, val artistName: String)

    private class RecordingSink : TelemetrySink {
        val events = mutableListOf<TelemetryEvent>()

        override fun record(event: TelemetryEvent) {
            events += event
        }
    }
}
