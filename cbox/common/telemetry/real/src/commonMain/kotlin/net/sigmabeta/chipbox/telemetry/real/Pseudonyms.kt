package net.sigmabeta.chipbox.telemetry.real

import okio.ByteString.Companion.encodeUtf8

/**
 * The **Track pseudonym**, game pseudonym and **Artist pseudonym** construction: the first 16 hex
 * characters of a SHA-256 over the normalised names, with a per-kind namespace in front so a track,
 * its game and an artist with the same text still get different values.
 *
 * There is deliberately **no salt**: a **Recorded play** must land on the same pseudonym on every
 * install and device, so the same tune adds up across a library and across the fleet, while the
 * platform in the input keeps the same titles on two chip platforms apart.
 *
 * Normalisation (trim, collapse internal whitespace, lowercase) makes the value insensitive to the
 * casing and spacing a library or a tag may have written. The hash runs in Kotlin over okio, so
 * every target produces the identical value.
 */
object Pseudonyms {
    /** The **Track pseudonym** of [trackTitle] in its game on [platform] (a `Platform.name`). */
    fun track(gameTitle: String, trackTitle: String, platform: String): String =
        pseudonym(TRACK, normalise(gameTitle), normalise(trackTitle), normalise(platform))

    /** The game's own pseudonym, distinct from any **Track pseudonym** it contains. */
    fun game(gameTitle: String, platform: String): String =
        pseudonym(GAME, normalise(gameTitle), normalise(platform))

    /** The **Artist pseudonym** of [name]. */
    fun artist(name: String): String = pseudonym(ARTIST, normalise(name))

    /** Trim, collapse every internal run of whitespace to one space, and lowercase. */
    private fun normalise(value: String): String = WHITESPACE.replace(value.trim(), " ").lowercase()

    private fun pseudonym(namespace: String, vararg parts: String): String = buildString {
        append(namespace)
        for (part in parts) {
            append(SEPARATOR)
            append(part)
        }
    }.encodeUtf8().sha256().hex().take(HEX_CHARS)

    private val WHITESPACE = Regex("\\s+")

    private const val SEPARATOR = '\u0000'
    private const val TRACK = "track"
    private const val GAME = "game"
    private const val ARTIST = "artist"
    private const val HEX_CHARS = 16
}
