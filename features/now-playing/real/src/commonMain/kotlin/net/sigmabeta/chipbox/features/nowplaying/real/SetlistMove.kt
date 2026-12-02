package net.sigmabeta.chipbox.features.nowplaying.real

/** A move within the setlist rows, in setlist (not LazyColumn) indices. */
internal data class SetlistMove(val from: Int, val to: Int)

/**
 * Translates a reorderable-list move, reported in LazyColumn item indices, into setlist row
 * indices. [headerCount] is the number of non-row items ahead of the rows (the optional
 * add-to-playlist header: 0 or 1); [rowCount] is the number of setlist rows.
 *
 * A target on the header clamps to the first row (the user dragged past the top) and a target past
 * the end clamps to the last row. Returns null when [fromIndex] is not a setlist row.
 */
internal fun setlistMove(fromIndex: Int, toIndex: Int, headerCount: Int, rowCount: Int): SetlistMove? {
    val from = fromIndex - headerCount
    if (from !in 0 until rowCount) return null

    return SetlistMove(from, (toIndex - headerCount).coerceIn(0, rowCount - 1))
}
