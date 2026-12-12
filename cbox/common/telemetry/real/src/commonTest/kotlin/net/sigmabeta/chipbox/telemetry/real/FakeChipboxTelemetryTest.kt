package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.TelemetryPlay
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry.Call
import kotlin.test.Test
import kotlin.test.assertEquals

class FakeChipboxTelemetryTest {
    @Test
    fun `records each call as its typed value, in order`() {
        val crash = TelemetryCrash("Type", "main", "message", "stack", listOf("recent"))
        val play = TelemetryPlay("track", "game", listOf("artist"), "snes", "spc", 123_456)
        val detail = TelemetryDetail.of(FavoriteKind.GAME)
        val telemetry = FakeChipboxTelemetry()

        telemetry.recordCrash(crash)
        telemetry.recordError(operation = "scan", message = "message")
        telemetry.recordPlay(play)
        telemetry.recordSearch(resultCount = 4, screen = "Search")
        telemetry.recordAction(TelemetryAction.FAVORITE_TOGGLED, detail)
        telemetry.recordRescanFinished(games = 2, tracks = 3, failures = 0, skipped = 1)

        assertEquals(
            listOf(
                Call.Crash(crash),
                Call.Error("scan", "message"),
                Call.Play(play),
                Call.Search(4, "Search"),
                Call.Action(TelemetryAction.FAVORITE_TOGGLED, detail),
                Call.RescanFinished(2, 3, 0, 1),
            ),
            telemetry.calls,
        )
    }
}
