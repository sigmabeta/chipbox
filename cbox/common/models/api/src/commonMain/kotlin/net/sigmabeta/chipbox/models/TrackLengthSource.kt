package net.sigmabeta.chipbox.models

import kotlinx.serialization.Serializable

/** Where a track's `trackLengthMs` came from. Stored by name, so renaming a constant needs a migration. */
@Serializable
enum class TrackLengthSource {
    /**
     * Not recorded: the row was stored, or sent by a server, that predates this field. The length may
     * well be real, so never treat it as made up.
     */
    UNKNOWN,

    /** The file's own header or tags, or an m3u beside it. */
    FILE,

    /** Nothing gave a length, so the scanner used [DEFAULT_LENGTH_MS]. */
    DEFAULT,

    /** Loop detection found it. */
    DETECTED,
}

/** The length given to a track when neither its file nor an m3u has one. */
const val DEFAULT_LENGTH_MS: Long = 150_000L
