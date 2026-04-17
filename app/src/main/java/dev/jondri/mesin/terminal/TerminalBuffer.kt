package dev.jondri.mesin.terminal

/**
 * Circular buffer of [TerminalRow]s covering both the visible screen and the
 * scrollback transcript.
 *
 * Rows are addressed externally by screen row in [0, screenRows); scrollback
 * lines are addressed with negative indices, where -1 is the most recent line
 * off the top of the screen. Internally we rotate [screenFirstRow] instead of
 * copying rows when the screen scrolls -- O(1) scroll.
 */
class TerminalBuffer(
    var columns: Int,
    var screenRows: Int,
    var totalRows: Int,
) {

    /** Ring of size [totalRows]. */
    var lines: Array<TerminalRow> = Array(totalRows) { TerminalRow(columns, TextStyle.NORMAL) }

    /** Internal index of the first visible screen row. */
    private var screenFirstRow: Int = 0

    /** Number of transcript rows currently populated (<= totalRows - screenRows). */
    var transcriptRows: Int = 0
        private set

    fun externalRow(externalRow: Int): TerminalRow {
        val idx = externalToInternal(externalRow)
        return lines[idx]
    }

    private fun externalToInternal(externalRow: Int): Int {
        // externalRow in [-transcriptRows, screenRows).
        val offset = screenFirstRow + externalRow
        val mod = offset % totalRows
        return if (mod < 0) mod + totalRows else mod
    }

    /**
     * Scrolls the visible screen up by one line inside the margins
     * [topMargin, bottomMargin) (exclusive). Content above the margin region
     * that scrolls off the top is pushed to the transcript.
     */
    fun scrollDownOneLine(topMargin: Int, bottomMargin: Int, style: Long) {
        if (topMargin == 0 && bottomMargin == screenRows) {
            // Fast path: entire screen scrolls, push the top line to transcript.
            if (transcriptRows < totalRows - screenRows) {
                transcriptRows++
            }
            screenFirstRow = (screenFirstRow + 1) % totalRows
            val newBottom = externalToInternal(screenRows - 1)
            lines[newBottom].clear(style)
        } else {
            // Scroll only within margin region: shift rows up one by one.
            for (r in topMargin until bottomMargin - 1) {
                val dst = externalToInternal(r)
                val src = externalToInternal(r + 1)
                copyRow(lines[src], lines[dst])
            }
            val bottom = externalToInternal(bottomMargin - 1)
            lines[bottom].clear(style)
        }
    }

    /**
     * Scrolls the margin region down by one line (insert blank at top,
     * content at the bottom disappears).
     */
    fun scrollUpOneLine(topMargin: Int, bottomMargin: Int, style: Long) {
        for (r in bottomMargin - 1 downTo topMargin + 1) {
            val dst = externalToInternal(r)
            val src = externalToInternal(r - 1)
            copyRow(lines[src], lines[dst])
        }
        val top = externalToInternal(topMargin)
        lines[top].clear(style)
    }

    private fun copyRow(src: TerminalRow, dst: TerminalRow) {
        val n = minOf(src.columns, dst.columns)
        System.arraycopy(src.codepoints, 0, dst.codepoints, 0, n)
        System.arraycopy(src.styles, 0, dst.styles, 0, n)
        if (dst.columns > n) {
            for (i in n until dst.columns) {
                dst.codepoints[i] = TerminalRow.SPACE
                dst.styles[i] = TextStyle.NORMAL
            }
        }
        dst.wrapped = src.wrapped
    }

    fun setCell(row: Int, col: Int, codepoint: Int, style: Long, width: Int) {
        externalRow(row).setCell(col, codepoint, style, width)
    }

    fun clearRegion(top: Int, left: Int, bottom: Int, right: Int, style: Long) {
        for (r in top until bottom) {
            externalRow(r).clearRange(left, right, style)
        }
    }

    /**
     * Resizes the buffer. When [newColumns] changes every line is realloced;
     * when only the row counts change we just grow/shrink the ring.
     * Simple and predictable -- not a reflow.
     */
    fun resize(newColumns: Int, newScreenRows: Int, newTotalRows: Int, style: Long) {
        if (newColumns == columns && newScreenRows == screenRows && newTotalRows == totalRows) {
            return
        }
        val oldLines = lines
        val oldColumns = columns
        val oldTotal = totalRows
        val oldScreenFirst = screenFirstRow
        val oldTranscript = transcriptRows

        // Reset state for the new geometry.
        lines = Array(newTotalRows) { TerminalRow(newColumns, style) }
        screenFirstRow = 0
        transcriptRows = minOf(oldTranscript, newTotalRows - newScreenRows)

        // Copy what we can from the old ring, preserving visual order.
        // Source range is from oldFirstExternal..oldLastExternal.
        val sourceStart = -oldTranscript
        val sourceEnd = oldScreenFirst + (screenRows - 1) // unused
        // Figure out how many rows we actually want to keep: what fits in new buffer.
        val rowsToKeep = minOf(oldTranscript + screenRows, newTotalRows)
        val startExternal = (oldTranscript + screenRows) - rowsToKeep - oldTranscript
        // startExternal is relative to old external coordinates
        // We want the last rowsToKeep rows from the old buffer.
        var dstRow = 0
        for (srcExternal in startExternal until startExternal + rowsToKeep) {
            val srcInternal = oldExternalToInternal(srcExternal, oldScreenFirst, oldTotal)
            val srcLine = oldLines[srcInternal]
            val dstLine = lines[dstRow]
            val copyCols = minOf(oldColumns, newColumns)
            System.arraycopy(srcLine.codepoints, 0, dstLine.codepoints, 0, copyCols)
            System.arraycopy(srcLine.styles, 0, dstLine.styles, 0, copyCols)
            dstLine.wrapped = srcLine.wrapped
            dstRow++
        }

        // After rebuilding, the newest content sits at indices [0, rowsToKeep).
        // The visible screen is the last newScreenRows of those.
        val visibleStart = rowsToKeep - newScreenRows
        if (visibleStart > 0) {
            screenFirstRow = visibleStart
            transcriptRows = visibleStart
        } else {
            screenFirstRow = 0
            transcriptRows = 0
        }

        columns = newColumns
        screenRows = newScreenRows
        totalRows = newTotalRows

        @Suppress("UNUSED_VARIABLE")
        val _unused = sourceStart + sourceEnd // keep symbols reachable
    }

    private fun oldExternalToInternal(ext: Int, oldFirst: Int, oldTotal: Int): Int {
        val offset = oldFirst + ext
        val mod = offset % oldTotal
        return if (mod < 0) mod + oldTotal else mod
    }

    /**
     * Extracts the text of the region [startRow, endRow] x [startCol, endCol]
     * inclusive, for clipboard selection.
     */
    fun selectedText(startRow: Int, startCol: Int, endRow: Int, endCol: Int): String {
        val sb = StringBuilder()
        for (r in startRow..endRow) {
            val line = externalRow(r)
            val lo = if (r == startRow) startCol else 0
            val hi = if (r == endRow) endCol + 1 else line.columns
            var lastNonSpace = lo - 1
            for (c in lo until hi) {
                val cp = line.codepoints[c]
                if (cp != TerminalRow.SPACE && cp != TerminalRow.WIDE_CONTINUATION) {
                    lastNonSpace = c
                }
            }
            for (c in lo..lastNonSpace) {
                val cp = line.codepoints[c]
                if (cp == TerminalRow.WIDE_CONTINUATION) continue
                if (cp <= 0) sb.append(' ') else sb.appendCodePoint(cp)
            }
            if (r != endRow) sb.append('\n')
        }
        return sb.toString()
    }
}
