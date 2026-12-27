package net.sigmabeta.chipbox.models

import kotlinx.serialization.Serializable

/** Where a track's `trackLengthMs` came from. Stored by name, so renaming a constant needs a migration. */
@Serializable
enum class TrackLengthSource {
    /**
     * Not recorded: the row was stored, or sent by a server, that predates this field. The length is
     * taken as real unless it is exactly [DEFAULT_LENGTH_MS]; see [isMadeUpLength].
     */
    UNKNOWN,

    /** The file's own header or tags, or an m3u beside it. */
    FILE,

    /** Nothing gave a length, so the scanner used [DEFAULT_LENGTH_MS]. */
    DEFAULT,

    /** A loop search found it: the song loops, or ends by itself. */
    DETECTED,

    ;

    /**
     * Whether a length of [lengthMs] from this source is not the track's own, so loop detection may
     * search for a better one and replace it. An [UNKNOWN] length counts when it is exactly
     * [DEFAULT_LENGTH_MS]: a library stored before sources were recorded is not rescanned by itself,
     * and nearly every such length was the scanner's. A real length of exactly that is searched too,
     * which is accepted. `TrackDao`'s loop-search writes repeat this rule in SQL.
     */
    fun isMadeUpLength(lengthMs: Long): Boolean = when (this) {
        DEFAULT, DETECTED -> true
        UNKNOWN -> lengthMs == DEFAULT_LENGTH_MS
        FILE -> false
    }
}

/** The length given to a track when neither its file nor an m3u has one. */
const val DEFAULT_LENGTH_MS: Long = 150_000L
