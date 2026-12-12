package net.sigmabeta.chipbox.telemetry

/**
 * A **Recorded play** to send as a `play` Event: the **Track pseudonym**, the game's pseudonym
 * (null when the game is unknown, and then left out), the track's **Artist pseudonym**s, the chip
 * platform, the file's extension and the track's length.
 *
 * Every pseudonym is an opaque hash made by the caller, never a raw name or path.
 */
data class TelemetryPlay(
    val trackPseudonym: String,
    val gamePseudonym: String?,
    val artistPseudonyms: List<String>,
    val trackPlatform: String,
    val extension: String,
    val lengthMs: Long,
)
