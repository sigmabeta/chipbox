package net.sigmabeta.chipbox.coverart.real

import net.sigmabeta.chipbox.coverart.CoverLookup
import net.sigmabeta.chipbox.coverart.IgdbGameInfo
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.sage.igdb.IgdbClient
import net.sigmabeta.sage.igdb.IgdbGame
import net.sigmabeta.sage.igdb.igdbImageUrl

/**
 * Chipbox's cover-art view over SAGE's shared [IgdbClient]: maps Chipbox platforms to IGDB platform
 * ids and SAGE's [IgdbGame] onto Chipbox's [CoverLookup] and [IgdbGameInfo].
 */
class CoverArtIgdb(private val client: IgdbClient) {
    /**
     * The best IGDB match for [gameTitle] on [platforms], as a [CoverLookup]. SAGE's search decides
     * what counts as a match: unrelated or loosely matching titles produce [CoverLookup.NoMatch].
     */
    suspend fun lookupCover(gameTitle: String, platforms: Set<Platform>): CoverLookup {
        val platformIds = platforms.mapNotNull { IGDB_PLATFORM_IDS[it] }.toSet()
        return client.findGame(gameTitle, platformIds)?.toCoverLookup() ?: CoverLookup.NoMatch
    }

    /**
     * Looks up a single game directly by its IGDB id (numeric) or slug, for manual cover-art
     * overrides where the user already knows which IGDB game to link to. Returns null if no such
     * game exists.
     */
    suspend fun fetchGame(idOrSlug: String): IgdbGameInfo? =
        client.fetchGame(idOrSlug)?.let { IgdbGameInfo(it.id, it.name, it.slug, it.coverImageId) }

    /** The CDN download URL for a cover [imageId] at Chipbox's configured IGDB image size. */
    fun coverUrl(imageId: String): String = igdbImageUrl(imageId)

    private fun IgdbGame.toCoverLookup(): CoverLookup {
        val imageId = coverImageId
        return if (imageId == null) {
            CoverLookup.NoCover(id, name, slug)
        } else {
            CoverLookup.Found(imageId, id, name, slug)
        }
    }
}

// Chipbox platforms mapped to IGDB platform IDs (https://api.igdb.com/v4/platforms), used to rank
// results by platform. Platform.OTHER has no IGDB equivalent and is intentionally absent.
@Suppress("MagicNumber") // IGDB's own platform identifiers.
internal val IGDB_PLATFORM_IDS: Map<Platform, Int> = mapOf(
    Platform.ARCADE to 52,
    Platform.DREAMCAST to 23,
    Platform.GAMEBOY to 33,
    Platform.GAMEBOY_ADVANCE to 24,
    Platform.GENESIS to 29,
    Platform.NES to 18,
    Platform.N64 to 4,
    Platform.NDS to 20,
    Platform.PC to 6,
    Platform.PS2 to 8,
    Platform.PSX to 7,
    Platform.SATURN to 32,
    Platform.SNES to 19,
)
