package net.sigmabeta.chipbox.coverart.real

import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import net.sigmabeta.chipbox.coverart.COVER_ART_TTL_DAYS
import net.sigmabeta.chipbox.coverart.CoverLookup
import net.sigmabeta.chipbox.models.Platform
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * Reads and writes a small, human-readable `igdb.txt` in a game's folder describing which IGDB game
 * its cover art was matched to: the IGDB name and id, a link to the igdb.com page, the cover image id
 * (absent when the matched game has no cover on IGDB), and when the match was made. It sits next to
 * the downloaded `<Title>.jpg` so anyone browsing the folder can see — and double-check — where the
 * cover came from, and a later "Get cover art" run can [read] it back to skip the IGDB query for a
 * game whose folder already records its match.
 *
 * A descriptor counts as a usable record only while its "Matched" timestamp is within
 * [COVER_ART_TTL_DAYS] — the same window the [CoverArtCache] uses — so a long-stale file is re-queried
 * rather than trusted forever (letting covers IGDB has since added get picked up). The timestamp is
 * therefore "when the match was last confirmed against IGDB": [writeInto] refreshes it only on a fresh
 * lookup, and otherwise keeps the existing one so re-confirming from the cache or this file doesn't
 * churn it.
 *
 * A write that fails for one folder (e.g. read-only) is skipped without affecting the others or the
 * cover download itself.
 */
@OptIn(ExperimentalTime::class)
class IgdbLinkFile(private val fileSystem: FileSystem) {
    /**
     * Reconstructs the match recorded in the first of [folders] that holds a descriptor still within
     * the [COVER_ART_TTL_DAYS] window; a missing, unreadable, or long-stale file yields null so the
     * caller falls back to querying IGDB.
     */
    fun read(folders: List<Path>, now: Instant = Clock.System.now()): CoverLookup? =
        folders.firstNotNullOfOrNull { readOne(it / FILE_NAME, now) }

    /**
     * Writes the descriptor into each of [folders]. [refreshDate] stamps it with [now] (use it when
     * [match] came from a fresh IGDB lookup); otherwise the existing timestamp is kept for an
     * unchanged match so re-confirming from the cache or the file itself doesn't move it.
     */
    fun writeInto(
        folders: List<Path>,
        title: String,
        platforms: Set<Platform>,
        match: CoverLookup.Matched,
        refreshDate: Boolean,
        now: Instant = Clock.System.now(),
    ) {
        val body = bodyLines(title, platforms, match)
        for (folder in folders) {
            // A folder we cannot write to (read-only, gone) is skipped; the others still get the
            // descriptor and the cover download is unaffected.
            try {
                writeOne(folder / FILE_NAME, body, refreshDate, now)
            } catch (_: IOException) {
            }
        }
    }

    // Parses a descriptor back into the match it records: a "Cover" line means Found, an IGDB game
    // without one means NoCover, and anything we can't recognise as ours (or that has aged past the
    // TTL) is treated as absent (null).
    private fun readOne(file: Path, now: Instant): CoverLookup? {
        val lines = readTextOrNull(file)
            ?.lines()
            ?.takeUnless { isStale(it, now) }
            ?: return null
        val imageId = value(lines, COVER_LABEL)
        val (igdbName, igdbId) = igdbNameAndId(value(lines, IGDB_LABEL))
        val slug = value(lines, URL_LABEL)?.substringAfterLast('/')?.ifBlank { null }
        return when {
            imageId != null -> CoverLookup.Found(imageId, igdbId, igdbName, slug)
            igdbId != null || igdbName != null -> CoverLookup.NoCover(igdbId, igdbName, slug)
            else -> null
        }
    }

    private fun writeOne(file: Path, body: List<String>, refreshDate: Boolean, now: Instant) {
        val kept = if (refreshDate) null else unchangedStamp(file, body)
        val content = (body + line(MATCHED_LABEL, kept ?: now.toString())).joinToString("\n") + "\n"
        if (readTextOrNull(file) != content) {
            file.parent?.let { fileSystem.createDirectories(it) }
            fileSystem.write(file) { writeUtf8(content) }
        }
    }

    // True when the descriptor's "Matched" timestamp is missing, unparseable, or older than the TTL —
    // i.e. the recorded match shouldn't be trusted without re-checking IGDB.
    private fun isStale(lines: List<String>, now: Instant): Boolean {
        val matched = value(lines, MATCHED_LABEL)?.let { runCatching { Instant.parse(it) }.getOrNull() }
        return matched == null || (now - matched) > COVER_ART_TTL_DAYS.days
    }

    // If [file] already describes this exact match, returns its recorded timestamp so it isn't bumped
    // to now; otherwise null, meaning the descriptor is new or has changed and should be re-stamped.
    private fun unchangedStamp(file: Path, body: List<String>): String? {
        val lines = readTextOrNull(file)?.trimEnd('\n')?.lines() ?: return null
        val matched = lines.lastOrNull()?.takeIf { it.startsWith(MATCHED_LABEL) }
        return matched?.removePrefix(MATCHED_LABEL)?.trim()?.takeIf { lines.dropLast(1) == body }
    }

    private fun readTextOrNull(file: Path): String? {
        if (fileSystem.metadataOrNull(file)?.isRegularFile != true) return null
        return runCatching { fileSystem.read(file) { readUtf8() } }.getOrNull()
    }

    private fun bodyLines(
        title: String,
        platforms: Set<Platform>,
        match: CoverLookup.Matched,
    ): List<String> = buildList {
        add(HEADER)
        add("")
        add(line(GAME_LABEL, title))
        igdbLabel(match)?.let { add(line(IGDB_LABEL, it)) }
        gameUrl(match)?.let { add(line(URL_LABEL, it)) }
        platformList(platforms)?.let { add(line(PLATFORMS_LABEL, it)) }
        (match as? CoverLookup.Found)?.let { add(line(COVER_LABEL, it.imageId)) }
    }

    private fun line(label: String, value: String): String = label.padEnd(LABEL_WIDTH) + value

    private fun gameUrl(match: CoverLookup.Matched): String? =
        match.igdbSlug?.takeIf { it.isNotBlank() }?.let { "$IGDB_GAME_URL_BASE/$it" }

    private fun value(lines: List<String>, label: String): String? =
        lines.firstOrNull { it.startsWith(label) }?.removePrefix(label)?.trim()?.ifBlank { null }

    private fun igdbLabel(match: CoverLookup.Matched): String? {
        val name = match.igdbName?.takeIf { it.isNotBlank() }
        val id = match.igdbId?.takeIf { it.isNotBlank() }
        return when {
            name != null && id != null -> "$name (#$id)"
            name != null -> name
            id != null -> "#$id"
            else -> null
        }
    }

    // Splits an "IGDB" value like "Sonic the Hedgehog (#1234)" back into its (name, id).
    private fun igdbNameAndId(value: String?): Pair<String?, String?> {
        val match = value?.let { IGDB_VALUE_PATTERN.matchEntire(it) }
        return when {
            match != null -> match.groupValues[1] to match.groupValues[2]
            else -> value to null
        }
    }

    private fun platformList(platforms: Set<Platform>): String? =
        platforms.map { it.name }.sorted().joinToString(", ").ifBlank { null }

    companion object {
        const val FILE_NAME = "igdb.txt"

        private const val LABEL_WIDTH = 11
        private const val GAME_LABEL = "Game:"
        private const val IGDB_LABEL = "IGDB:"
        private const val URL_LABEL = "URL:"
        private const val PLATFORMS_LABEL = "Platforms:"
        private const val COVER_LABEL = "Cover:"
        private const val MATCHED_LABEL = "Matched:"
        private const val IGDB_GAME_URL_BASE = "https://www.igdb.com/games"
        private val IGDB_VALUE_PATTERN = Regex("""^(.*) \(#(.+)\)$""")
        private const val HEADER =
            "# Chipbox IGDB link — describes this folder's cover-art match. Safe to delete."
    }
}
