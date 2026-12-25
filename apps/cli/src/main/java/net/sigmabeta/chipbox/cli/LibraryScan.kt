package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.rendering.TextColors.brightGreen
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.formatPlaceholders

/**
 * Runs a full library scan over the saved locations, printing each game as it's found and a final
 * summary. Shared by the "Rescan library" menu action and by "Organize library", which rescans
 * after moving files so the database picks up their new paths.
 */
class LibraryScan(
    private val terminal: Terminal,
    private val library: ChipboxLibrary,
    private val strings: StringProvider = cliStringProvider,
) {
    fun run() {
        val locations = library.savedLocations()
        terminal.println(strings.getStringOneInt(ChipboxStringId.CLI_SCAN_LOCATIONS_HEADER, locations.size))
        locations.forEach {
            terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_INDENTED_LINE, gray(it)))
        }

        val state = runBlocking {
            library.scan { name, trackCount ->
                val trackCountText = gray(strings.getStringOneInt(ChipboxStringId.CLI_SCAN_TRACK_COUNT, trackCount))
                val line = formatPlaceholders(
                    strings.getString(ChipboxStringId.CLI_SCAN_GAME_LINE),
                    listOf(brightGreen("+"), name, trackCountText),
                )
                terminal.println(line)
            }
        }
        printResult(state)
    }

    private fun printResult(state: ScannerState) = when (state) {
        is ScannerState.Complete -> {
            val summary = formatPlaceholders(
                strings.getString(ChipboxStringId.CLI_SCAN_COMPLETE),
                listOf(
                    state.gamesFound.toString(),
                    state.tracksFound.toString(),
                    state.tracksFailed.toString(),
                    state.filesSkipped.toString(),
                    state.timeInSeconds.toString(),
                ),
            )
            terminal.println(summary)
        }

        is ScannerState.Failed -> terminal.println(strings.getStringOneArg(ChipboxStringId.CLI_SCAN_FAILED, state.path))

        else -> Unit
    }
}
