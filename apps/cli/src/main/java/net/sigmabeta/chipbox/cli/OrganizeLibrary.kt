package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.input.interactiveSelectList
import com.github.ajalt.mordant.rendering.TextColors.gray
import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.organizer.FolderMove
import net.sigmabeta.chipbox.organizer.INVALID_CATEGORY
import net.sigmabeta.chipbox.organizer.real.LibraryOrganizer
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.tui.TuiStringId
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * "Organize Library" flow. Picks a destination library location (only when more than one is
 * saved), computes the proposed `$destination/$platform/$game/` layout, lets the user navigate it,
 * and on a confirmed commit moves the files into place.
 */
class OrganizeLibrary(
    private val terminal: Terminal,
    private val library: ChipboxLibrary,
    private val strings: StringProvider = cliStringProvider,
) {
    private val organizer = LibraryOrganizer(FileSystem.SYSTEM, strings)

    fun run() {
        val destination = chooseDestination() ?: return
        val moves = runBlocking {
            organizer.plan(library.gamesWithTracks(), destination, library.savedLocations().toSet())
        }
        if (moves.isEmpty()) {
            terminal.println(strings.getString(ChipboxStringId.CLI_ORGANIZE_NOTHING))
            return
        }
        LibraryBrowser(terminal, strings).browse(
            proposalTree(moves),
            title = strings.getString(ChipboxStringId.CLI_ORGANIZE_PROPOSAL_TITLE),
            exitLabel = strings.getString(TuiStringId.CANCEL),
        )
    }

    private fun chooseDestination(): Path? {
        val locations = library.savedLocations()
        if (locations.size == 1) return locations.first().toPath()
        val cancel = strings.getString(TuiStringId.CANCEL)
        val choice = terminal.interactiveSelectList(
            locations + cancel,
            title = strings.getString(ChipboxStringId.CLI_ORGANIZE_DESTINATION_TITLE),
        )
        return if (choice == null || choice == cancel) null else choice.toPath()
    }

    private fun proposalTree(moves: List<FolderMove>): List<MenuNode> {
        val grouped = moves.groupBy { it.category }
        // Platforms alphabetical; the "Invalid Folders" bucket always sorts last.
        val sortedKeys = grouped.keys.sortedWith(compareBy({ it == INVALID_CATEGORY }, { it }))
        val categories = sortedKeys.map { category ->
            val group = grouped.getValue(category)
            MenuNode(sectionLabel(category, group.size)) { group.map { folderNode(it) } }
        }
        return listOf(commitNode(moves)) + categories
    }

    private fun folderNode(move: FolderMove): MenuNode =
        MenuNode(sectionLabel(move.folderName, move.entries.size)) {
            move.entries.map { MenuNode(it.name) }
        }

    private fun sectionLabel(name: String, count: Int): String =
        strings.getStringTwoArgs(ChipboxStringId.CLI_SECTION_COUNT, name, count.toString())

    private fun commitNode(moves: List<FolderMove>): MenuNode =
        MenuNode(strings.getString(ChipboxStringId.CLI_ORGANIZE_COMMIT_ROW), onSelect = { confirmAndCommit(moves) })

    private fun confirmAndCommit(moves: List<FolderMove>): Boolean {
        val confirmNo = strings.getString(ChipboxStringId.CLI_ORGANIZE_CONFIRM_NO)
        val confirmYes = strings.getString(ChipboxStringId.CLI_ORGANIZE_CONFIRM_YES)
        val choice = terminal.interactiveSelectList(
            listOf(confirmNo, confirmYes),
            title = strings.getStringOneInt(ChipboxStringId.CLI_ORGANIZE_CONFIRM_TITLE, moves.size),
        )
        if (choice != confirmYes) return false

        val result = organizer.commit(moves)
        val failure = if (result.failedFolders > 0) {
            strings.getStringOneInt(ChipboxStringId.CLI_ORGANIZE_FAILED_SUFFIX, result.failedFolders)
        } else {
            ""
        }
        terminal.println(
            strings.getStringTwoArgs(ChipboxStringId.CLI_ORGANIZE_DONE, result.movedFolders.toString(), failure),
        )
        // Files moved, so the database paths are now stale; rescan to pick up the new locations.
        terminal.println(gray(strings.getString(ChipboxStringId.CLI_ORGANIZE_REFRESHING)))
        LibraryScan(terminal, library, strings).run()
        return true
    }
}
