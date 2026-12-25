package net.sigmabeta.chipbox.cli

import com.github.ajalt.mordant.input.interactiveSelectList
import com.github.ajalt.mordant.terminal.Terminal
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.tui.TuiListItem
import net.sigmabeta.sage.tui.TuiListState
import net.sigmabeta.sage.tui.TuiStringId
import net.sigmabeta.sage.ui.StringProvider

/**
 * Mordant-driven menu navigator over a tree of [MenuNode]s. A node with children opens a new
 * screen; a node with an [MenuNode.onSelect] action runs it (and may end navigation); a plain leaf
 * does nothing. Back / q / Esc returns one level — at the top level it returns to the caller.
 */
class LibraryBrowser(
    private val terminal: Terminal,
    private val strings: StringProvider = cliStringProvider,
) {
    fun browse(
        root: List<MenuNode>,
        title: String = strings.getString(ChipboxStringId.CLI_LIBRARY_TITLE),
        exitLabel: String = strings.getString(ChipboxStringId.CLI_LIBRARY_QUIT),
    ) = showMenu(title, root, exitLabel)

    private fun showMenu(title: String, nodes: List<MenuNode>, exitRow: String) {
        val nodesByLabel = nodes.associateBy { it.label }
        val rows = buildRows(exitRow, nodes.map { it.label })

        var exit = false
        while (!exit) {
            val choice = terminal.interactiveSelectList(rows, title = title)
            exit = when {
                choice == null || choice == exitRow -> true
                else -> handleSelection(nodesByLabel[choice])
            }
        }
    }

    // Runs a node's action (which decides whether to end navigation), drills into its children, or
    // does nothing for a leaf / the "more" note. Returns true to leave the current screen.
    private fun handleSelection(node: MenuNode?): Boolean {
        val action = node?.onSelect
        if (action != null) return action()
        val children = node?.children
        if (children != null) showMenu(node.label, children(), strings.getString(TuiStringId.BACK))
        return false
    }

    // The select list has no scroll viewport, so cap rows to what fits the terminal height and note
    // the remainder rather than overflowing the screen.
    private fun buildRows(exitRow: String, labels: List<String>): List<String> {
        val maxItems = (terminal.size.height - RESERVED_ROWS).coerceAtLeast(MIN_VISIBLE_ITEMS)
        return libraryRows(exitRow, labels, maxItems, strings)
    }

    private companion object {
        const val RESERVED_ROWS = 6
        const val MIN_VISIBLE_ITEMS = 5
    }
}

/**
 * Builds one browser screen's rows: the exit row, the first page of [labels] for a window of
 * [maxItems] rows (SAGE's shared [TuiListState] page window), and an app-styled overflow note when
 * the remainder does not fit.
 */
internal fun libraryRows(
    exitRow: String,
    labels: List<String>,
    maxItems: Int,
    strings: StringProvider,
): List<String> {
    val state = TuiListState(
        items = labels.mapIndexed { index, label -> TuiListItem(id = index.toString(), label = label) },
        pageSize = maxItems,
    )
    val shown = state.visible().map { it.label }
    val overflow = state.filtered().size - shown.size
    val moreNote = if (overflow > 0) {
        strings.getStringOneInt(ChipboxStringId.CLI_LIBRARY_MORE_ITEMS, overflow)
    } else {
        null
    }
    return listOf(exitRow) + shown + listOfNotNull(moreNote)
}

/**
 * One selectable row. [children] lazily produces the next screen (queried on demand); [onSelect]
 * runs an action and returns true to end navigation. A node with neither is an inert leaf.
 */
class MenuNode(
    val label: String,
    val onSelect: (() -> Boolean)? = null,
    val children: (() -> List<MenuNode>)? = null,
)
