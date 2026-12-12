package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.TelemetryPlay
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.analytics.http.TelemetryValue

/**
 * Maps chipbox's **Events** onto [sink] (the reporter's). Checks [consent] itself as well, so
 * nothing is even handed to the sink while it is off; the reporter checks again when it records.
 */
class RealChipboxTelemetry(
    private val sink: TelemetrySink,
    private val consent: TelemetryConsent,
) : ChipboxTelemetry {
    private val lastScreen = MutableStateFlow<String?>(null)

    override fun recordAppOpen() {
        if (!consent.isEnabled()) return
        sink.record(TelemetryEvent(EVENT_APP_OPEN))
    }

    override fun recordScreenView(destination: Any) {
        // The class name only: a route key's arguments (ids, names, queries) never leave the device.
        val screen = destination::class.simpleName
        if (!consent.isEnabled() || screen == null || lastScreen.value == screen) return
        lastScreen.value = screen
        val attributes = mapOf(ATTRIBUTE_SCREEN to TelemetryValue.Text(screen))
        sink.record(TelemetryEvent(EVENT_SCREEN_VIEW, attributes = attributes))
    }

    override fun recordCrash(crash: TelemetryCrash) {
        if (!consent.isEnabled()) return
        val attributes = mapOf(
            ATTRIBUTE_EXCEPTION_CLASS to TelemetryValue.Text(crash.exceptionClass),
            ATTRIBUTE_THREAD to TelemetryValue.Text(crash.thread),
            ATTRIBUTE_MESSAGE to TelemetryValue.Text(crash.message),
            ATTRIBUTE_STACK to TelemetryValue.Text(crash.stack),
            ATTRIBUTE_RECENT_ERRORS to TelemetryValue.Text(crash.recentErrors.joinToString("\n")),
        )
        sink.record(TelemetryEvent(EVENT_CRASH, attributes = attributes))
    }

    override fun recordError(operation: String, message: String) {
        if (!consent.isEnabled()) return
        val attributes = mapOf(
            ATTRIBUTE_OPERATION to TelemetryValue.Text(operation),
            ATTRIBUTE_MESSAGE to TelemetryValue.Text(message),
        )
        sink.record(TelemetryEvent(EVENT_ERROR, attributes = attributes))
    }

    override fun recordPlay(play: TelemetryPlay) {
        if (!consent.isEnabled()) return
        val artists = play.artistPseudonyms.sorted().joinToString(",")
        val attributes = buildMap {
            put(ATTRIBUTE_TRACK_PSEUDONYM, TelemetryValue.Text(play.trackPseudonym))
            put(ATTRIBUTE_GAME_PSEUDONYM, TelemetryValue.Text(play.gamePseudonym))
            if (artists.isNotEmpty()) put(ATTRIBUTE_ARTIST_PSEUDONYMS, TelemetryValue.Text(artists))
            put(ATTRIBUTE_TRACK_PLATFORM, TelemetryValue.Text(play.trackPlatform))
            put(ATTRIBUTE_EXTENSION, TelemetryValue.Text(play.extension))
            put(ATTRIBUTE_LENGTH_MS, TelemetryValue.Integer(play.lengthMs))
        }
        sink.record(TelemetryEvent(EVENT_PLAY, attributes = attributes))
    }

    override fun recordSearch(resultCount: Int, screen: String) {
        if (!consent.isEnabled()) return
        val attributes = mapOf(
            ATTRIBUTE_RESULT_COUNT to TelemetryValue.Integer(resultCount.toLong()),
            ATTRIBUTE_SCREEN to TelemetryValue.Text(screen),
        )
        sink.record(TelemetryEvent(EVENT_SEARCH_PERFORMED, attributes = attributes))
    }

    override fun recordAction(action: TelemetryAction, detail: TelemetryDetail?) {
        if (!consent.isEnabled()) return
        val attributes = buildMap {
            put(ATTRIBUTE_ACTION, TelemetryValue.Text(action.wireName))
            if (detail != null) put(ATTRIBUTE_DETAIL, TelemetryValue.Text(detail.wireValue))
        }
        sink.record(TelemetryEvent(EVENT_ACTION, attributes = attributes))
    }

    override fun recordRescanFinished(games: Int, tracks: Int, failures: Int, skipped: Int) {
        if (!consent.isEnabled()) return
        val attributes = mapOf(
            ATTRIBUTE_ACTION to TelemetryValue.Text(ACTION_RESCAN_FINISHED),
            ATTRIBUTE_GAMES to TelemetryValue.Integer(games.toLong()),
            ATTRIBUTE_TRACKS to TelemetryValue.Integer(tracks.toLong()),
            ATTRIBUTE_FAILURES to TelemetryValue.Integer(failures.toLong()),
            ATTRIBUTE_SKIPPED to TelemetryValue.Integer(skipped.toLong()),
        )
        sink.record(TelemetryEvent(EVENT_ACTION, attributes = attributes))
    }

    companion object {
        const val EVENT_APP_OPEN = "app_open"
        const val EVENT_SCREEN_VIEW = "screen_view"
        const val EVENT_CRASH = "crash"
        const val EVENT_ERROR = "error"
        const val EVENT_PLAY = "play"
        const val EVENT_SEARCH_PERFORMED = "search_performed"
        const val EVENT_ACTION = "action"
        const val ATTRIBUTE_SCREEN = "screen"
        const val ATTRIBUTE_EXCEPTION_CLASS = "exception_class"
        const val ATTRIBUTE_THREAD = "thread"
        const val ATTRIBUTE_MESSAGE = "message"
        const val ATTRIBUTE_STACK = "stack"
        const val ATTRIBUTE_RECENT_ERRORS = "recent_errors"
        const val ATTRIBUTE_OPERATION = "operation"
        const val ATTRIBUTE_TRACK_PSEUDONYM = "track_pseudonym"
        const val ATTRIBUTE_GAME_PSEUDONYM = "game_pseudonym"
        const val ATTRIBUTE_ARTIST_PSEUDONYMS = "artist_pseudonyms"
        const val ATTRIBUTE_TRACK_PLATFORM = "track_platform"
        const val ATTRIBUTE_EXTENSION = "extension"
        const val ATTRIBUTE_LENGTH_MS = "length_ms"
        const val ATTRIBUTE_RESULT_COUNT = "result_count"
        const val ATTRIBUTE_ACTION = "action"
        const val ATTRIBUTE_DETAIL = "detail"
        const val ATTRIBUTE_GAMES = "games"
        const val ATTRIBUTE_TRACKS = "tracks"
        const val ATTRIBUTE_FAILURES = "failures"
        const val ATTRIBUTE_SKIPPED = "skipped"
        const val ACTION_RESCAN_FINISHED = "rescan_finished"
    }
}
