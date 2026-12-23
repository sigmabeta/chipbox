package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.rendering.TextColors.brightGreen
import com.github.ajalt.mordant.rendering.TextColors.brightRed
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.rendering.TextColors.yellow
import com.github.ajalt.mordant.terminal.Terminal
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.coverart.CoverArtOutcome
import net.sigmabeta.chipbox.coverart.CoverArtResult
import net.sigmabeta.chipbox.coverart.CoverArtSummary
import net.sigmabeta.chipbox.coverart.real.CoverArtCache
import net.sigmabeta.chipbox.coverart.real.CoverArtFetcher
import net.sigmabeta.chipbox.coverart.real.CoverArtIgdb
import net.sigmabeta.chipbox.coverart.real.CoverArtOverrides
import net.sigmabeta.chipbox.coverart.real.CoverArtTally
import net.sigmabeta.chipbox.coverart.real.KtorCoverArtHttp
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.igdb.IgdbClient
import net.sigmabeta.sage.igdb.IgdbCredentials
import net.sigmabeta.sage.igdb.IgdbCredentialsFile
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.formatPlaceholders
import okio.FileSystem
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Get cover art" flow. Reads IGDB credentials from the library's config file (writing a template
 * and bailing out with instructions if they're missing), then searches IGDB for every scanned game
 * and downloads each cover into the game's folder, printing one line of progress per game and a
 * summary at the end.
 *
 * Lookups are cached to disk and reused on later runs, so re-running only queries IGDB for games it
 * hasn't seen. The cache is saved on normal completion and on an early Ctrl-C, whose shutdown hook
 * also prints a summary of the work done so far.
 */
class GetCoverArt(
    private val terminal: Terminal,
    private val library: ChipboxLibrary,
    private val strings: StringProvider = cliStringProvider,
) {
    fun run() {
        val credentials = IgdbCredentialsFile.load(FileSystem.SYSTEM, library.coverArtConfigFile)
        if (credentials == null) {
            reportMissingConfig()
            return
        }
        val games = runBlocking { library.gamesWithTracks() }
        if (games.isEmpty()) {
            terminal.println(strings.getString(ChipboxStringId.CLI_COVER_ART_NO_GAMES))
            return
        }
        downloadFor(credentials, games)
    }

    private fun downloadFor(credentials: IgdbCredentials, games: List<Game>) {
        terminal.println(
            strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SEARCHING, games.size),
        )
        terminal.println(
            gray(strings.getString(ChipboxStringId.CLI_COVER_ART_CTRL_C_HINT)),
        )
        val httpClient = HttpClient(OkHttp)
        val http = KtorCoverArtHttp(httpClient)
        val cache = CoverArtCache(FileSystem.SYSTEM, library.coverArtCacheFile)
        val overrides = CoverArtOverrides(FileSystem.SYSTEM, library.coverArtOverridesFile)
        val tally = CoverArtTally()
        val finished = AtomicBoolean(false)
        // On Ctrl-C the JVM runs this before halting; persist the cache and print what's been done so
        // far (unless the run already finished and printed its own summary).
        val hook = Thread {
            synchronized(printLock) {
                if (!finished.get()) printSummary(tally.snapshot(), stoppedEarly = true)
            }
            cache.save()
        }
        val runtime = Runtime.getRuntime()
        runtime.addShutdownHook(hook)
        try {
            val igdb = CoverArtIgdb(IgdbClient(credentials, httpClient))
            val fetcher = CoverArtFetcher(igdb, http, cache, overrides, FileSystem.SYSTEM)
            runBlocking {
                fetcher.fetch(games) { result ->
                    tally.record(result)
                    synchronized(printLock) { printResult(result) }
                }
            }
            finished.set(true)
            synchronized(printLock) { printSummary(tally.snapshot(), stoppedEarly = false) }
        } finally {
            // Throws once the JVM is already shutting down; nothing to undo then.
            val _ = runCatching { runtime.removeShutdownHook(hook) }
            cache.save()
            httpClient.close()
        }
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

    private fun printResult(result: CoverArtResult) {
        val title = result.title
        val detail = result.detail.toString()
        val line = when (result.outcome) {
            CoverArtOutcome.DOWNLOADED -> {
                val arrow = strings.getStringOneArg(ChipboxStringId.CLI_COVER_ART_DETAIL_ARROW, detail)
                "${brightGreen("+")} $title ${gray(arrow)}"
            }

            CoverArtOutcome.UP_TO_DATE -> {
                "${gray("=")} $title ${gray(strings.getString(ChipboxStringId.CLI_COVER_ART_UP_TO_DATE))}"
            }

            CoverArtOutcome.NO_MATCH -> {
                "${gray("?")} $title ${gray(strings.getString(ChipboxStringId.CLI_COVER_ART_NO_MATCH))}"
            }

            CoverArtOutcome.NO_COVER -> {
                "${gray("·")} $title ${gray(strings.getString(ChipboxStringId.CLI_COVER_ART_NO_COVER))}"
            }

            CoverArtOutcome.NO_FOLDER -> {
                "${gray("·")} $title ${gray(strings.getString(ChipboxStringId.CLI_COVER_ART_NO_FOLDER))}"
            }

            CoverArtOutcome.FAILED -> {
                val failure = result.detail ?: strings.getString(ChipboxStringId.CLI_COVER_ART_FAILED)
                "${brightRed("✗")} $title ${gray("($failure)")}"
            }
        }
        terminal.println(line)
    }

    private fun printSummary(summary: CoverArtSummary, stoppedEarly: Boolean) {
        val header = if (stoppedEarly) {
            strings.getString(ChipboxStringId.CLI_COVER_ART_SUMMARY_STOPPED)
        } else {
            strings.getString(ChipboxStringId.CLI_COVER_ART_SUMMARY_DONE)
        }
        terminal.println(
            formatPlaceholders(
                strings.getString(ChipboxStringId.CLI_COVER_ART_SUMMARY_PROCESSED),
                listOf(header, summary.total.toString()),
            ),
        )
        val downloaded = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_DOWNLOADED, summary.downloaded)
        terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, brightGreen(downloaded)))
        if (summary.upToDate > 0) {
            val upToDate = strings.getStringOneInt(
                ChipboxStringId.CLI_COVER_ART_SUMMARY_UP_TO_DATE,
                summary.upToDate,
            )
            terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, upToDate))
        }
        val noMatch = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_NO_MATCH, summary.noMatch)
        terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, noMatch))
        val noCover = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_NO_COVER, summary.noCover)
        terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, noCover))
        if (summary.skipped > 0) {
            val skipped = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_SKIPPED, summary.skipped)
            terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, skipped))
        }
        if (summary.failed > 0) {
            val failed = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_FAILED, summary.failed)
            terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, brightRed(failed)))
        }
        if (summary.fromCache > 0) {
            val cached = strings.getStringOneInt(ChipboxStringId.CLI_COVER_ART_SUMMARY_FROM_CACHE, summary.fromCache)
            terminal.println(gray(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, cached)))
        }
    }

    // Serializes progress lines against the Ctrl-C hook's summary so they can't interleave.
    private val printLock = Any()
}
