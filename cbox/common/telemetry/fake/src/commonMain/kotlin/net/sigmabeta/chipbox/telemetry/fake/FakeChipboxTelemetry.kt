package net.sigmabeta.chipbox.telemetry.fake

import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.TelemetryPlay

/** A [ChipboxTelemetry] that records each call in [calls], in order, and sends nothing. */
class FakeChipboxTelemetry : ChipboxTelemetry {
    /** One recorded call. */
    sealed interface Call {
        data object AppOpen : Call

        data class ScreenView(val destination: Any) : Call

        data class Crash(val crash: TelemetryCrash) : Call

        data class Error(val operation: String, val message: String) : Call

        data class Play(val play: TelemetryPlay) : Call

        data class Search(val resultCount: Int, val screen: String) : Call

        data class Action(val action: TelemetryAction, val detail: TelemetryDetail?) : Call

        data class RescanFinished(val games: Int, val tracks: Int, val failures: Int, val skipped: Int) : Call
    }

    val calls = mutableListOf<Call>()

    /** The destinations passed to [recordScreenView], in order. */
    val screenViews: List<Any> get() = calls.filterIsInstance<Call.ScreenView>().map { it.destination }

    override fun recordAppOpen() {
        calls += Call.AppOpen
    }

    override fun recordScreenView(destination: Any) {
        calls += Call.ScreenView(destination)
    }

    override fun recordCrash(crash: TelemetryCrash) {
        calls += Call.Crash(crash)
    }

    override fun recordError(operation: String, message: String) {
        calls += Call.Error(operation, message)
    }

    override fun recordPlay(play: TelemetryPlay) {
        calls += Call.Play(play)
    }

    override fun recordSearch(resultCount: Int, screen: String) {
        calls += Call.Search(resultCount, screen)
    }

    override fun recordAction(action: TelemetryAction, detail: TelemetryDetail?) {
        calls += Call.Action(action, detail)
    }

    override fun recordRescanFinished(games: Int, tracks: Int, failures: Int, skipped: Int) {
        calls += Call.RescanFinished(games, tracks, failures, skipped)
    }
}
