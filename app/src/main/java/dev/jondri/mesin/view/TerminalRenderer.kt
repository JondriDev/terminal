package dev.jondri.mesin.view

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import dev.jondri.mesin.terminal.TerminalBuffer
import dev.jondri.mesin.terminal.TerminalEmulator
import dev.jondri.mesin.terminal.TerminalRow
import dev.jondri.mesin.terminal.TextStyle

/**
 * Paints a [TerminalEmulator]'s active screen onto a [Canvas].
 *
 * The renderer does NOT try to be fully xterm-faithful: it groups consecutive
 * cells with identical style into a single drawText() call, then overlays the
 * cursor and any selection highlight. This is fast enough to keep 60fps while
 * `cat`-ing a large file on a mid-range device.
 */
class TerminalRenderer(textSizePx: Float) {

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = textSizePx
    }
    private val bgPaint = Paint()

    val cellWidth: Float
    val cellHeight: Float
    val fontAscent: Float

    init {
        cellWidth = textPaint.measureText("M")
        val fm = textPaint.fontMetrics
        cellHeight = fm.descent - fm.ascent + fm.leading
        fontAscent = fm.ascent
    }

    val textSize: Float get() = textPaint.textSize

    fun setTextSize(px: Float): Boolean {
        if (textPaint.textSize == px) return false
        textPaint.textSize = px
        return true
    }

    /** Rows visible in a region of given height in pixels. */
    fun rowsForHeight(heightPx: Int): Int =
        maxOf(1, (heightPx / cellHeight).toInt())

    /** Columns that fit in a region of given width in pixels. */
    fun columnsForWidth(widthPx: Int): Int =
        maxOf(1, (widthPx / cellWidth).toInt())

    fun render(
        emulator: TerminalEmulator,
        canvas: Canvas,
        topRow: Int,
        reverseVideo: Boolean,
    ) {
        val palette = emulator.colors.current
        val defaultBg = palette[TextStyle.CI_BACKGROUND]

        bgPaint.color = defaultBg
        canvas.drawRect(
            0f, 0f,
            emulator.columns * cellWidth,
            emulator.rows * cellHeight,
            bgPaint
        )

        val screen = emulator.screen
        for (screenRow in 0 until emulator.rows) {
            val externalRow = screenRow + topRow
            val line = screen.externalRow(externalRow)
            drawRow(canvas, line, screenRow, emulator.columns, palette, reverseVideo)
        }

        if (emulator.cursorVisible && topRow == 0) {
            drawCursor(canvas, emulator, palette)
        }
    }

    private fun drawRow(
        canvas: Canvas,
        row: TerminalRow,
        screenRow: Int,
        columns: Int,
        palette: IntArray,
        reverseVideo: Boolean,
    ) {
        val y = screenRow * cellHeight
        var col = 0
        while (col < columns) {
            val cp = row.codepoints[col]
            if (cp == TerminalRow.WIDE_CONTINUATION) { col++; continue }
            val startCol = col
            val style = row.styles[col]
            // Extend run while style matches and cells are not continuations.
            var end = col + 1
            while (end < columns &&
                row.styles[end] == style &&
                row.codepoints[end] != TerminalRow.WIDE_CONTINUATION) {
                // wide char's right half would break the run anyway -- handled by continue above.
                end++
            }
            drawRun(canvas, row, startCol, end, y, style, palette, reverseVideo)
            col = end
        }
    }

    private fun drawRun(
        canvas: Canvas,
        row: TerminalRow,
        start: Int,
        endExclusive: Int,
        y: Float,
        style: Long,
        palette: IntArray,
        reverseVideo: Boolean,
    ) {
        val attrs = TextStyle.decodeEffect(style)
        var fg = resolveColor(
            TextStyle.decodeForeColor(style),
            (attrs and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND) != 0,
            palette,
            TextStyle.CI_FOREGROUND,
        )
        var bg = resolveColor(
            TextStyle.decodeBackColor(style),
            (attrs and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND) != 0,
            palette,
            TextStyle.CI_BACKGROUND,
        )

        val invert = ((attrs and TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0) xor reverseVideo
        if (invert) {
            val tmp = fg; fg = bg; bg = tmp
        }
        if ((attrs and TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0) {
            fg = dim(fg)
        }

        val xStart = start * cellWidth
        val xEnd = endExclusive * cellWidth
        if (bg != palette[TextStyle.CI_BACKGROUND]) {
            bgPaint.color = bg
            canvas.drawRect(xStart, y, xEnd, y + cellHeight, bgPaint)
        }

        if ((attrs and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) != 0) return

        textPaint.color = fg
        textPaint.isFakeBoldText = (attrs and TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0
        textPaint.textSkewX = if ((attrs and TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0) -0.2f else 0f
        textPaint.isUnderlineText = (attrs and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0
        textPaint.isStrikeThruText = (attrs and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0

        val baseline = y - fontAscent
        val sb = StringBuilder(endExclusive - start + 4)
        for (c in start until endExclusive) {
            val cp = row.codepoints[c]
            if (cp == TerminalRow.WIDE_CONTINUATION) continue
            if (cp <= 0) sb.append(' ') else sb.appendCodePoint(cp)
        }
        canvas.drawText(sb, 0, sb.length, xStart, baseline, textPaint)
    }

    private fun drawCursor(canvas: Canvas, emulator: TerminalEmulator, palette: IntArray) {
        val x = emulator.cursorCol * cellWidth
        val y = emulator.cursorRow * cellHeight
        bgPaint.color = palette[TextStyle.CI_CURSOR]
        // Block cursor with alpha so the char underneath remains readable.
        bgPaint.alpha = 160
        canvas.drawRect(x, y, x + cellWidth, y + cellHeight, bgPaint)
        bgPaint.alpha = 255
    }

    private fun resolveColor(
        value: Int,
        trueColor: Boolean,
        palette: IntArray,
        defaultIndex: Int,
    ): Int {
        return if (trueColor) {
            0xFF shl 24 or (value and 0xFFFFFF)
        } else {
            val idx = when {
                value in palette.indices -> value
                defaultIndex in palette.indices -> defaultIndex
                else -> 0
            }
            palette[idx]
        }
    }

    private fun dim(argb: Int): Int {
        val a = argb ushr 24 and 0xFF
        val r = (argb ushr 16 and 0xFF) * 2 / 3
        val g = (argb ushr 8 and 0xFF) * 2 / 3
        val b = (argb and 0xFF) * 2 / 3
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
