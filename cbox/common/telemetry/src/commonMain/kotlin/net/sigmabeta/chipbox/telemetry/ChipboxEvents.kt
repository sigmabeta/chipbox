package net.sigmabeta.chipbox.telemetry

import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetryValue
import net.sigmabeta.sage.telemetry.Telemetry

/** `play`: one **Recorded play**, with pseudonyms in place of every name. */
fun Telemetry.recordPlay(play: TelemetryPlay) {
    val artists = play.artistPseudonyms.sorted().joinToString(",")
    val attributes = buildMap {
        put("track_pseudonym", TelemetryValue.Text(play.trackPseudonym))
        play.gamePseudonym?.let { put("game_pseudonym", TelemetryValue.Text(it)) }
        if (artists.isNotEmpty()) put("artist_pseudonyms", TelemetryValue.Text(artists))
        put("track_platform", TelemetryValue.Text(play.trackPlatform))
        put("extension", TelemetryValue.Text(play.extension))
        put("length_ms", TelemetryValue.Integer(play.lengthMs))
    }
    record(TelemetryEvent("play", attributes = attributes))
}

/** `action` with `action` = `rescan_finished`: a library rescan ended, with what it found. */
fun Telemetry.recordRescanFinished(games: Int, tracks: Int, failures: Int, skipped: Int) {
    val attributes = mapOf(
        "action" to TelemetryValue.Text("rescan_finished"),
        "games" to TelemetryValue.Integer(games.toLong()),
        "tracks" to TelemetryValue.Integer(tracks.toLong()),
        "failures" to TelemetryValue.Integer(failures.toLong()),
        "skipped" to TelemetryValue.Integer(skipped.toLong()),
    )
    record(TelemetryEvent("action", attributes = attributes))
}
