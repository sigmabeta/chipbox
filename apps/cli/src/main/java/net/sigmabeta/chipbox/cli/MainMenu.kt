package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.input.interactiveSelectList
import com.github.ajalt.mordant.rendering.TextColors.brightCyan
import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.tui.TuiStringId
import net.sigmabeta.sage.ui.StringProvider

/**
 * Top-level CLI menu. Loops over the available actions, re-evaluating which apply each time:
 * View, Get cover art, and the IGDB-link override need a scanned database, Rescan needs at least one
 * saved location, Organize needs both; Add, Remove, and Exit are always offered. Returns when the
 * user picks Exit (or aborts with q / Esc).
 */
class MainMenu(
    private val terminal: Terminal,
    private val library: ChipboxLibrary,
    private val strings: StringProvider = cliStringProvider,
) {
    private enum class Action {
        VIEW,
        RESCAN,
        ORGANIZE,
        COVER_ART,
        COVER_ART_OVERRIDE,
        ADD,
        REMOVE,
        EXIT,
    }

    fun run() {
        while (true) {
            val entries = menuEntries()
            val choice = terminal.interactiveSelectList(
                entries.map { it.first },
                title = strings.getString(ChipboxStringId.CLI_MAIN_TITLE),
            )
            if (choice == null || choice == strings.getString(TuiStringId.EXIT)) break
            dispatch(entries.firstOrNull { it.first == choice }?.second)
        }
    }

    private fun menuEntries(): List<Pair<String, Action>> = buildList {
        val hasDatabase = library.hasDatabase()
        val hasLocations = library.savedLocations().isNotEmpty()
        if (hasDatabase) add(strings.getString(ChipboxStringId.CLI_MAIN_VIEW_LIBRARY) to Action.VIEW)
        if (hasLocations) add(strings.getString(ChipboxStringId.CLI_MAIN_RESCAN_LIBRARY) to Action.RESCAN)
        if (hasDatabase && hasLocations) {
            add(strings.getString(ChipboxStringId.CLI_MAIN_ORGANIZE_LIBRARY) to Action.ORGANIZE)
        }
        if (hasDatabase) add(strings.getString(ChipboxStringId.CLI_MAIN_GET_COVER_ART) to Action.COVER_ART)
        if (hasDatabase) {
            add(strings.getString(ChipboxStringId.CLI_MAIN_LINK_GAME) to Action.COVER_ART_OVERRIDE)
        }
        add(strings.getString(ChipboxStringId.CLI_MAIN_ADD_LOCATION) to Action.ADD)
        add(strings.getString(ChipboxStringId.CLI_MAIN_REMOVE_LOCATION) to Action.REMOVE)
        add(strings.getString(TuiStringId.EXIT) to Action.EXIT)
    }

    private fun dispatch(action: Action?) {
        when (action) {
            Action.VIEW -> viewLibrary()
            Action.RESCAN -> rescan()
            Action.ORGANIZE -> OrganizeLibrary(terminal, library, strings).run()
            Action.COVER_ART -> GetCoverArt(terminal, library, strings).run()
            Action.COVER_ART_OVERRIDE -> OverrideCoverArt(terminal, library, strings).run()
            Action.ADD -> addLocation()
            Action.REMOVE -> removeLocation()
            Action.EXIT, null -> Unit
        }
    }

    private fun viewLibrary() {
        val root = runBlocking { LibraryMenu(library, strings).root() }
        LibraryBrowser(terminal, strings).browse(root)
    }

    private fun rescan() = LibraryScan(terminal, library, strings).run()

    private fun addLocation() {
        val folder = LibraryFolderPicker(terminal, strings).choose() ?: return
        library.addLibraryFolder(folder)
        terminal.println(
            strings.getStringOneArg(ChipboxStringId.CLI_MAIN_LOCATION_ADDED, brightCyan(folder.path)),
        )
    }

    private fun removeLocation() {
        val locations = library.savedLocations()
        if (locations.isEmpty()) {
            terminal.println(strings.getString(ChipboxStringId.CLI_MAIN_NO_LOCATIONS))
            return
        }
        val cancel = strings.getString(TuiStringId.CANCEL)
        val choice = terminal.interactiveSelectList(
            locations + cancel,
            title = strings.getString(ChipboxStringId.CLI_MAIN_REMOVE_TITLE),
        )
        if (choice == null || choice == cancel) return
        library.removeLibraryFolder(choice)
        terminal.println(
            strings.getStringOneArg(ChipboxStringId.CLI_MAIN_LOCATION_REMOVED, brightCyan(choice)),
        )
    }
}
