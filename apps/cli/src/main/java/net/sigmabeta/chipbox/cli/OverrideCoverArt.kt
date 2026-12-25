package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.input.interactiveSelectList
import com.github.ajalt.mordant.rendering.TextColors.brightGreen
import com.github.ajalt.mordant.rendering.TextColors.brightRed
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.terminal.prompt
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.coverart.CoverArtOutcome
import net.sigmabeta.chipbox.coverart.CoverArtResult
import net.sigmabeta.chipbox.coverart.CoverLookup
import net.sigmabeta.chipbox.coverart.OverrideEntry
import net.sigmabeta.chipbox.coverart.real.CoverArtCache
import net.sigmabeta.chipbox.coverart.real.CoverArtFetcher
import net.sigmabeta.chipbox.coverart.real.CoverArtHttp
import net.sigmabeta.chipbox.coverart.real.CoverArtIgdb
import net.sigmabeta.chipbox.coverart.real.CoverArtOverrides
import net.sigmabeta.chipbox.coverart.real.KtorCoverArtHttp
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.igdb.IgdbClient
import net.sigmabeta.sage.igdb.IgdbCredentials
import net.sigmabeta.sage.igdb.IgdbCredentialsFile
import net.sigmabeta.sage.tui.TuiStringId
import net.sigmabeta.sage.tui.pick
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem

/**
 * "Link a game to an IGDB ID" flow. When the automatic name search picks the wrong game (or none),
 * the user finds the right one on igdb.com and pins it here by id or slug — e.g. "Air Management is
 * IGDB 1234". The game to fix can be chosen from the list of games that currently have no IGDB cover
 * link, or found by name. The override is stored (taking precedence on later "Get cover art" runs)
 * and the chosen cover is downloaded right away.
 */
class OverrideCoverArt(
    private val terminal: Terminal,
    private val library: ChipboxLibrary,
    private val strings: StringProvider = cliStringProvider,
) {
    fun run() {
        val credentials = IgdbCredentialsFile.load(FileSystem.SYSTEM, library.coverArtConfigFile)
        val games = if (credentials == null) emptyList() else runBlocking { library.gamesWithTracks() }
        when {
            credentials == null -> reportMissingConfig()
            games.isEmpty() -> terminal.println(strings.getString(ChipboxStringId.CLI_COVER_ART_NO_GAMES))
            else -> chooseAndLink(credentials, games)
        }
    }

    private fun chooseAndLink(credentials: IgdbCredentials, games: List<Game>) {
        val overrides = CoverArtOverrides(FileSystem.SYSTEM, library.coverArtOverridesFile)
        val cache = CoverArtCache(FileSystem.SYSTEM, library.coverArtCacheFile)
        // Loop back to "Link which game?" after each successful link so several games can be linked in
        // one sitting; the just-linked game drops out of the unlinked list on the next pass.
        do {
            val game = pickGame(games, cache, overrides) ?: return
            val linked = link(credentials, overrides, cache, game)
        } while (linked)
    }

    private fun pickGame(games: List<Game>, cache: CoverArtCache, overrides: CoverArtOverrides): Game? {
        val listRow = strings.getString(ChipboxStringId.CLI_OVERRIDE_LIST_ROW)
        val searchRow = strings.getString(ChipboxStringId.CLI_OVERRIDE_SEARCH_ROW)
        val cancel = strings.getString(TuiStringId.CANCEL)
        val choice = terminal.interactiveSelectList(
            listOf(listRow, searchRow, cancel),
            title = strings.getString(ChipboxStringId.CLI_OVERRIDE_LINK_WHICH_TITLE),
        )
        return when (choice) {
            listRow -> pickUnlinked(games, cache, overrides)
            searchRow -> pickByName(games)
            else -> null
        }
    }

    private fun pickUnlinked(games: List<Game>, cache: CoverArtCache, overrides: CoverArtOverrides): Game? {
        val unlinked = games.filter { !isLinked(it, cache, overrides) }.sortedBy { it.title.lowercase() }
        if (unlinked.isEmpty()) {
            terminal.println(strings.getString(ChipboxStringId.CLI_OVERRIDE_ALL_LINKED))
            return null
        }
        terminal.println(gray(strings.getStringOneInt(ChipboxStringId.CLI_OVERRIDE_UNLINKED_COUNT, unlinked.size)))
        return selectFrom(unlinked)
    }

    private fun pickByName(games: List<Game>): Game? {
        val query = terminal.prompt(strings.getString(ChipboxStringId.CLI_OVERRIDE_SEARCH_PROMPT))?.trim().orEmpty()
        val matches = games.filter { it.title.contains(query, ignoreCase = true) }
            .sortedBy { it.title.lowercase() }
        return when {
            query.isEmpty() -> null

            matches.isEmpty() -> {
                terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_NO_MATCH, query))
                null
            }

            else -> selectFrom(matches)
        }
    }

    private fun selectFrom(games: List<Game>): Game? =
        terminal.pick(
            strings,
            games,
            title = strings.getString(ChipboxStringId.CLI_OVERRIDE_SELECT_TITLE),
            label = { gameLabel(it) },
        )

    // A game is "linked" if the user has pinned it or the cache already holds an IGDB cover for it.
    private fun isLinked(game: Game, cache: CoverArtCache, overrides: CoverArtOverrides): Boolean {
        val platforms = platformsOf(game)
        return overrides.imageId(game.title, platforms) != null ||
            cache.get(game.title, platforms) is CoverLookup.Found
    }

    // Returns true only when a new override was successfully applied, so the caller can loop back to
    // the "Link which game?" menu; cancelling, clearing, or a failed lookup returns to the main menu.
    private fun link(
        credentials: IgdbCredentials,
        overrides: CoverArtOverrides,
        cache: CoverArtCache,
        game: Game,
    ): Boolean {
        val platforms = platformsOf(game)
        overrides.get(game.title, platforms)?.let {
            terminal.println(
                gray(
                    strings.getStringTwoArgs(
                        ChipboxStringId.CLI_OVERRIDE_CURRENT,
                        it.igdbName,
                        it.igdbId,
                    ),
                ),
            )
        }
        val question = strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_ID_PROMPT, game.title)
        val input = terminal.prompt(question)?.trim().orEmpty()
        return when {
            input.isEmpty() -> false

            input.equals(CLEAR, ignoreCase = true) -> {
                clear(overrides, game, platforms)
                false
            }

            else -> apply(credentials, overrides, cache, game, platforms, input)
        }
    }

    private fun clear(overrides: CoverArtOverrides, game: Game, platforms: Set<Platform>) {
        val id = if (overrides.clear(game.title, platforms)) {
            ChipboxStringId.CLI_OVERRIDE_REMOVED
        } else {
            ChipboxStringId.CLI_OVERRIDE_NONE_TO_REMOVE
        }
        terminal.println(strings.getStringOneArg(id, game.title))
    }

    private fun apply(
        credentials: IgdbCredentials,
        overrides: CoverArtOverrides,
        cache: CoverArtCache,
        game: Game,
        platforms: Set<Platform>,
        idOrSlug: String,
    ): Boolean {
        val httpClient = HttpClient(OkHttp)
        try {
            val http = KtorCoverArtHttp(httpClient)
            val igdb = CoverArtIgdb(IgdbClient(credentials, httpClient))
            val info = runCatching { runBlocking { igdb.fetchGame(idOrSlug) } }.getOrElse { error ->
                val failure = strings.getStringOneArg(
                    ChipboxStringId.CLI_OVERRIDE_LOOKUP_FAILED,
                    error.message.toString(),
                )
                terminal.println(brightRed(failure))
                return false
            }
            val imageId = info?.imageId
            return when {
                info == null -> {
                    terminal.println(
                        yellow(strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_NOT_FOUND, idOrSlug)),
                    )
                    false
                }

                imageId == null -> {
                    terminal.println(
                        yellow(strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_NO_COVER, info.name)),
                    )
                    false
                }

                else -> {
                    overrides.set(game.title, platforms, OverrideEntry(info.id, info.name, imageId, info.slug))
                    val linked = strings.getStringTwoArgs(ChipboxStringId.CLI_OVERRIDE_LINKED, game.title, info.name)
                    terminal.println(brightGreen(linked))
                    downloadNow(igdb, overrides, cache, game, http)
                    true
                }
            }
        } finally {
            httpClient.close()
        }
    }

    private fun downloadNow(
        igdb: CoverArtIgdb,
        overrides: CoverArtOverrides,
        cache: CoverArtCache,
        game: Game,
        http: CoverArtHttp,
    ) {
        runBlocking {
            CoverArtFetcher(igdb, http, cache, overrides, FileSystem.SYSTEM).fetch(listOf(game)) { report(it) }
        }
        cache.save()
    }

    private fun report(result: CoverArtResult) {
        val message = when (result.outcome) {
            CoverArtOutcome.DOWNLOADED -> {
                brightGreen(
                    strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_SAVED_COVER, result.detail.toString()),
                )
            }

            CoverArtOutcome.UP_TO_DATE -> {
                strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_COVER_UP_TO_DATE, result.detail.toString())
            }

            CoverArtOutcome.NO_FOLDER -> yellow(strings.getString(ChipboxStringId.CLI_OVERRIDE_NO_FOLDER))

            CoverArtOutcome.FAILED -> {
                brightRed(
                    strings.getStringOneArg(ChipboxStringId.CLI_OVERRIDE_DOWNLOAD_FAILED, result.detail.toString()),
                )
            }

            CoverArtOutcome.NO_MATCH, CoverArtOutcome.NO_COVER -> {
                yellow(strings.getString(ChipboxStringId.CLI_OVERRIDE_NO_COVER_AVAILABLE))
            }
        }
        terminal.println(message)
    }

    private fun reportMissingConfig() {
        IgdbCredentialsFile.writeTemplate(FileSystem.SYSTEM, library.coverArtConfigFile)
        terminal.println(yellow(strings.getString(ChipboxStringId.CLI_COVER_ART_MISSING_CONFIG)))
        terminal.println(strings.getString(ChipboxStringId.CLI_COVER_ART_CONFIG_HINT))
        terminal.println(
            strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, gray(library.coverArtConfigFile.toString())),
        )
        terminal.println(
            strings.getStringOneArg(ChipboxStringId.CLI_COVER_ART_REGISTER_HINT, gray("https://dev.twitch.tv")),
        )
    }

    private fun gameLabel(game: Game): String {
        val platforms = platformsOf(game).map { it.name }.sorted().joinToString(", ")
        return if (platforms.isEmpty()) {
            game.title
        } else {
            strings.getStringTwoArgs(ChipboxStringId.CLI_OVERRIDE_GAME_LABEL, game.title, platforms)
        }
    }

    private fun platformsOf(game: Game): Set<Platform> =
        game.tracks.orEmpty().map { it.platform }.toSet()

    private companion object {
        const val CLEAR = "clear"
    }
}
