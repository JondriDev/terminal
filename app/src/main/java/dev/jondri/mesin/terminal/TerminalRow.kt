package dev.jondri.mesin.terminal

/**
 * One line of the terminal.
 *
 * Storage is column-indexed: [codepoints] has exactly [columns] entries, one
 * per cell. A width-2 character (CJK, emoji) stores its codepoint in the left
 * cell and writes 0 to the right cell; the renderer treats 0 as "skip".
 *
 * This is deliberately simpler than Termux's row representation -- we trade
 * Unicode combining-mark precision for a clean, bug-resistant v1. Combining
 * marks are silently dropped (they render as the base character only).
 */
class TerminalRow(
    var columns: Int,
    style: Long,
) {

    var codepoints: IntArray = IntArray(columns) { SPACE }
    var styles: LongArray = LongArray(columns) { style }
    var wrapped: Boolean = false

    init {
        clear(style)
    }

    fun clear(style: Long) {
        for (i in codepoints.indices) {
            codepoints[i] = SPACE
            styles[i] = style
        }
        wrapped = false
    }

    fun getCodepoint(col: Int): Int =
        if (col in codepoints.indices) codepoints[col] else SPACE

    fun getStyle(col: Int): Long =
        if (col in styles.indices) styles[col] else TextStyle.NORMAL

    /**
     * Writes a single character. [width] must be 1 or 2. If width=2 and col is
     * the last column, a space is written and the caller is expected to handle
     * wrapping to the next line.
     */
    fun setCell(col: Int, codepoint: Int, style: Long, width: Int) {
        if (col < 0 || col >= columns) return
        // If we're overwriting the second cell of a previous wide char, clear
        // the first cell to prevent visual leaks.
        if (col > 0 && codepoints[col] == WIDE_CONTINUATION) {
            codepoints[col - 1] = SPACE
        }
        // If we're overwriting the first cell of a previous wide char, clear
        // the second cell.
        if (col + 1 < columns && codepoints[col + 1] == WIDE_CONTINUATION) {
            codepoints[col + 1] = SPACE
            styles[col + 1] = style
        }
        codepoints[col] = codepoint
        styles[col] = style
        if (width == 2 && col + 1 < columns) {
            codepoints[col + 1] = WIDE_CONTINUATION
            styles[col + 1] = style
        }
    }

    /** Blanks a range of columns [start, endExclusive). */
    fun clearRange(start: Int, endExclusive: Int, style: Long) {
        val lo = maxOf(0, start)
        val hi = minOf(columns, endExclusive)
        for (i in lo until hi) {
            codepoints[i] = SPACE
            styles[i] = style
        }
    }

    /**
     * Resizes the row in place. Content beyond [newColumns] is dropped; new
     * cells are filled with spaces in the given [style].
     */
    fun resize(newColumns: Int, style: Long) {
        if (newColumns == columns) return
        val newCodes = IntArray(newColumns)
        val newStyles = LongArray(newColumns)
        val keep = minOf(newColumns, columns)
        System.arraycopy(codepoints, 0, newCodes, 0, keep)
        System.arraycopy(styles, 0, newStyles, 0, keep)
        for (i in keep until newColumns) {
            newCodes[i] = SPACE
            newStyles[i] = style
        }
        codepoints = newCodes
        styles = newStyles
        columns = newColumns
    }

    companion object {
        const val SPACE = 0x20
        /** Sentinel written to the right cell of a width-2 character. */
        const val WIDE_CONTINUATION = -1
    }
}
