package dev.jondri.mesin.terminal

/**
 * VT100/xterm escape sequence parser and screen state machine.
 *
 * Input flows in via [append]; the emulator decodes UTF-8, walks its parser
 * state, and mutates the active [TerminalBuffer]. Output (DSR responses,
 * clipboard reads, etc.) flows back to the shell via [client.writeToProcess].
 *
 * The implementation is focused on real-world coverage rather than full xterm
 * parity: the ~40 escape sequences handled below cover shells, ls --color,
 * vim, nano, less, top, htop, git, ssh, and the other tools a user is likely
 * to run on day one.
 */
class TerminalEmulator(
    columns: Int,
    rows: Int,
    transcriptRows: Int,
    private val client: EmulatorClient,
) {

    interface EmulatorClient {
        fun onBell() {}
        fun onTitleChanged(title: String) {}
        fun onClipboardText(text: String) {}
        fun writeToProcess(data: ByteArray, offset: Int, length: Int) {}
        fun log(message: String) {}
    }

    // ----- Geometry -----

    val mainBuffer: TerminalBuffer = TerminalBuffer(columns, rows, rows + transcriptRows)
    val altBuffer: TerminalBuffer = TerminalBuffer(columns, rows, rows)
    var screen: TerminalBuffer = mainBuffer
        private set

    var columns: Int = columns; private set
    var rows: Int = rows; private set

    // ----- Cursor -----

    var cursorRow: Int = 0; private set
    var cursorCol: Int = 0; private set
    var cursorVisible: Boolean = true; private set
    var cursorBlink: Boolean = true

    private var savedCursorRow = 0
    private var savedCursorCol = 0
    private var savedEffect = 0
    private var savedFg = TextStyle.CI_FOREGROUND
    private var savedBg = TextStyle.CI_BACKGROUND
    private var savedOriginMode = false

    // Margins (top inclusive, bottom exclusive).
    private var topMargin = 0
    private var bottomMargin = rows

    // ----- Current style -----

    private var effect = 0
    private var foreColor = TextStyle.CI_FOREGROUND
    private var backColor = TextStyle.CI_BACKGROUND

    val colors = TerminalColors()

    val currentStyle: Long
        get() = TextStyle.encode(foreColor, backColor, effect)

    // ----- Modes -----

    var applicationCursorKeys = false; private set
    var applicationKeypad = false; private set
    var bracketedPasteMode = false; private set
    var originMode = false; private set
    var autoWrapMode = true; private set
    var insertMode = false; private set
    var reverseVideo = false; private set

    /** Set when the next printable char will trigger a line wrap. */
    private var lastColumnFlag = false

    var title: String = "Mesin"; private set

    // ----- Parser state -----

    private var state = STATE_GROUND
    private val args = IntArray(MAX_ARGS)
    private var argCount = 0
    private var argHasValue = false
    private val oscBuf = StringBuilder(256)
    private var privateMarker = 0 // '?' or '>' or '=' after ESC[

    // ----- Tab stops -----

    private var tabStops = BooleanArray(columns + 1)

    // ----- UTF-8 -----

    private var utf8Remaining = 0
    private var utf8Value = 0

    // Change counter; incremented on every visible update so the view knows to redraw.
    var revision: Long = 0; private set

    init {
        resetTabStops()
    }

    // =====================================================================
    //                               PUBLIC API
    // =====================================================================

    fun append(data: ByteArray, length: Int) {
        for (i in 0 until length) processByte(data[i].toInt() and 0xFF)
        revision++
    }

    fun resize(newColumns: Int, newRows: Int, newTranscriptRows: Int = rows + 2000) {
        if (newColumns == columns && newRows == rows) return
        mainBuffer.resize(newColumns, newRows, newRows + newTranscriptRows, currentStyle)
        altBuffer.resize(newColumns, newRows, newRows, currentStyle)
        columns = newColumns
        rows = newRows
        topMargin = 0
        bottomMargin = newRows
        cursorRow = cursorRow.coerceIn(0, newRows - 1)
        cursorCol = cursorCol.coerceIn(0, newColumns - 1)
        lastColumnFlag = false
        tabStops = BooleanArray(newColumns + 1)
        resetTabStops()
        revision++
    }

    fun reset() {
        effect = 0
        foreColor = TextStyle.CI_FOREGROUND
        backColor = TextStyle.CI_BACKGROUND
        cursorRow = 0
        cursorCol = 0
        lastColumnFlag = false
        topMargin = 0
        bottomMargin = rows
        originMode = false
        autoWrapMode = true
        insertMode = false
        applicationCursorKeys = false
        applicationKeypad = false
        bracketedPasteMode = false
        reverseVideo = false
        cursorVisible = true
        state = STATE_GROUND
        utf8Remaining = 0
        utf8Value = 0
        colors.resetAll()
        screen = mainBuffer
        for (r in 0 until rows) mainBuffer.externalRow(r).clear(currentStyle)
        for (r in 0 until rows) altBuffer.externalRow(r).clear(currentStyle)
        resetTabStops()
        revision++
    }

    // =====================================================================
    //                           BYTE / CODEPOINT FLOW
    // =====================================================================

    private fun processByte(b: Int) {
        // Inside an escape sequence, control bytes pass through as-is.
        if (state != STATE_GROUND) {
            processCodepoint(b)
            return
        }
        // ASCII fast path.
        if (b < 0x80) {
            processCodepoint(b)
            return
        }
        // UTF-8 continuation byte.
        if ((b and 0xC0) == 0x80) {
            if (utf8Remaining > 0) {
                utf8Value = (utf8Value shl 6) or (b and 0x3F)
                utf8Remaining--
                if (utf8Remaining == 0) {
                    processCodepoint(utf8Value)
                    utf8Value = 0
                }
            }
            return
        }
        // Start of a multi-byte sequence.
        utf8Remaining = when {
            (b and 0xE0) == 0xC0 -> { utf8Value = b and 0x1F; 1 }
            (b and 0xF0) == 0xE0 -> { utf8Value = b and 0x0F; 2 }
            (b and 0xF8) == 0xF0 -> { utf8Value = b and 0x07; 3 }
            else -> { utf8Value = 0; 0 }
        }
    }

    private fun processCodepoint(cp: Int) {
        when (state) {
            STATE_GROUND -> handleGround(cp)
            STATE_ESC -> handleEsc(cp)
            STATE_CSI -> handleCsi(cp)
            STATE_OSC, STATE_OSC_ESC -> handleOsc(cp)
            STATE_CHARSET -> handleCharset(cp)
        }
    }

    private fun handleGround(cp: Int) {
        when (cp) {
            0x00 -> {}                            // NUL
            BEL -> client.onBell()
            BS -> if (cursorCol > 0) { cursorCol--; lastColumnFlag = false }
            HT -> advanceToNextTab()
            LF, VT, FF -> doLineFeed()
            CR -> { cursorCol = 0; lastColumnFlag = false }
            0x0E, 0x0F -> {}                      // SO/SI: charset shift (ignored)
            ESC_BYTE -> enterEsc()
            else -> if (cp >= 0x20) printCell(cp)
        }
    }

    private fun enterEsc() {
        state = STATE_ESC
        argCount = 0
        argHasValue = false
        privateMarker = 0
        for (i in args.indices) args[i] = 0
        oscBuf.setLength(0)
    }

    // =====================================================================
    //                              PRINTING
    // =====================================================================

    private fun printCell(cp: Int) {
        val w = WcWidth.width(cp)
        if (w == 0) return // silently drop combining marks

        if (lastColumnFlag && autoWrapMode) {
            doLineFeed()
            cursorCol = 0
            lastColumnFlag = false
        }
        if (cursorCol + w > columns) {
            if (autoWrapMode) {
                doLineFeed()
                cursorCol = 0
                lastColumnFlag = false
            } else {
                cursorCol = columns - w
            }
        }

        if (insertMode) {
            // Shift existing cells right by w.
            val row = screen.externalRow(cursorRow)
            for (c in columns - 1 downTo cursorCol + w) {
                row.codepoints[c] = row.codepoints[c - w]
                row.styles[c] = row.styles[c - w]
            }
        }

        screen.setCell(cursorRow, cursorCol, cp, currentStyle, w)
        cursorCol += w

        if (cursorCol >= columns) {
            cursorCol = columns - 1
            lastColumnFlag = true
        }
    }

    private fun doLineFeed() {
        if (cursorRow >= bottomMargin - 1) {
            screen.scrollDownOneLine(topMargin, bottomMargin, currentStyle)
        } else {
            cursorRow++
        }
    }

    // =====================================================================
    //                               ESC STATE
    // =====================================================================

    private fun handleEsc(cp: Int) {
        when (cp.toChar()) {
            '[' -> { state = STATE_CSI }
            ']' -> { state = STATE_OSC; oscBuf.setLength(0) }
            '(', ')', '*', '+' -> { state = STATE_CHARSET }
            '7' -> { saveCursor(); state = STATE_GROUND }
            '8' -> { restoreCursor(); state = STATE_GROUND }
            '=' -> { applicationKeypad = true; state = STATE_GROUND }
            '>' -> { applicationKeypad = false; state = STATE_GROUND }
            'D' -> { doLineFeed(); state = STATE_GROUND }             // IND
            'E' -> { cursorCol = 0; doLineFeed(); state = STATE_GROUND } // NEL
            'H' -> { if (cursorCol in tabStops.indices) tabStops[cursorCol] = true; state = STATE_GROUND } // HTS
            'M' -> { doReverseLineFeed(); state = STATE_GROUND }      // RI
            'c' -> { reset(); state = STATE_GROUND }                  // RIS
            else -> state = STATE_GROUND
        }
    }

    private fun doReverseLineFeed() {
        if (cursorRow == topMargin) {
            screen.scrollUpOneLine(topMargin, bottomMargin, currentStyle)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun saveCursor() {
        savedCursorRow = cursorRow
        savedCursorCol = cursorCol
        savedEffect = effect
        savedFg = foreColor
        savedBg = backColor
        savedOriginMode = originMode
    }

    private fun restoreCursor() {
        cursorRow = savedCursorRow.coerceIn(0, rows - 1)
        cursorCol = savedCursorCol.coerceIn(0, columns - 1)
        effect = savedEffect
        foreColor = savedFg
        backColor = savedBg
        originMode = savedOriginMode
        lastColumnFlag = false
    }

    private fun handleCharset(cp: Int) {
        // Ignored: we render codepoints directly.
        state = STATE_GROUND
    }

    // =====================================================================
    //                              CSI STATE
    // =====================================================================

    private fun handleCsi(cp: Int) {
        // Private markers and intermediates.
        if (argCount == 0 && !argHasValue && privateMarker == 0 &&
            (cp == '?'.code || cp == '>'.code || cp == '='.code)) {
            privateMarker = cp
            return
        }
        // Parameter bytes.
        if (cp in 0x30..0x39) { // digit
            if (argCount < args.size) {
                args[argCount] = args[argCount] * 10 + (cp - 0x30)
                argHasValue = true
            }
            return
        }
        if (cp == ';'.code) {
            if (argCount < args.size - 1) argCount++
            argHasValue = false
            args[argCount] = 0
            return
        }
        // Intermediate bytes (space, '!', etc.): ignored for now.
        if (cp in 0x20..0x2F) return
        // Final byte.
        if (argHasValue || argCount > 0) argCount++
        dispatchCsi(cp)
        state = STATE_GROUND
        argCount = 0
        argHasValue = false
        privateMarker = 0
        for (i in args.indices) args[i] = 0
    }

    private fun arg(i: Int, default: Int): Int =
        if (i < argCount && args[i] > 0) args[i] else default

    private fun argZero(i: Int, default: Int): Int =
        if (i < argCount) args[i] else default

    private fun dispatchCsi(cp: Int) {
        if (privateMarker == '?'.code) {
            dispatchDecPrivate(cp)
            return
        }
        when (cp.toChar()) {
            'A' -> cursorRow = (cursorRow - arg(0, 1)).coerceAtLeast(topMargin)
            'B', 'e' -> cursorRow = (cursorRow + arg(0, 1)).coerceAtMost(bottomMargin - 1)
            'C', 'a' -> { cursorCol = (cursorCol + arg(0, 1)).coerceAtMost(columns - 1); lastColumnFlag = false }
            'D' -> { cursorCol = (cursorCol - arg(0, 1)).coerceAtLeast(0); lastColumnFlag = false }
            'E' -> { cursorRow = (cursorRow + arg(0, 1)).coerceAtMost(bottomMargin - 1); cursorCol = 0 }
            'F' -> { cursorRow = (cursorRow - arg(0, 1)).coerceAtLeast(topMargin); cursorCol = 0 }
            'G', '`' -> { cursorCol = (arg(0, 1) - 1).coerceIn(0, columns - 1); lastColumnFlag = false }
            'H', 'f' -> moveCursor(arg(0, 1), arg(1, 1))
            'd' -> cursorRow = (arg(0, 1) - 1).coerceIn(0, rows - 1)
            'J' -> eraseInDisplay(argZero(0, 0))
            'K' -> eraseInLine(argZero(0, 0))
            'L' -> insertLines(arg(0, 1))
            'M' -> deleteLines(arg(0, 1))
            'P' -> deleteChars(arg(0, 1))
            '@' -> insertBlanks(arg(0, 1))
            'X' -> eraseChars(arg(0, 1))
            'S' -> repeat(arg(0, 1)) { screen.scrollDownOneLine(topMargin, bottomMargin, currentStyle) }
            'T' -> repeat(arg(0, 1)) { screen.scrollUpOneLine(topMargin, bottomMargin, currentStyle) }
            'c' -> respond("\u001b[?1;2c")
            'g' -> clearTabStops(argZero(0, 0))
            'h' -> for (i in 0 until argCount) setMode(args[i], true)
            'l' -> for (i in 0 until argCount) setMode(args[i], false)
            'm' -> sgr()
            'n' -> deviceStatusReport(argZero(0, 0))
            'r' -> setScrollRegion(arg(0, 1), arg(1, rows))
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> {}
        }
    }

    private fun moveCursor(row: Int, col: Int) {
        val r = if (originMode) (row - 1 + topMargin) else (row - 1)
        cursorRow = r.coerceIn(0, rows - 1)
        cursorCol = (col - 1).coerceIn(0, columns - 1)
        lastColumnFlag = false
    }

    private fun eraseInDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseInLine(0)
                screen.clearRegion(cursorRow + 1, 0, rows, columns, currentStyle)
            }
            1 -> {
                screen.clearRegion(0, 0, cursorRow, columns, currentStyle)
                eraseInLine(1)
            }
            2, 3 -> screen.clearRegion(0, 0, rows, columns, currentStyle)
        }
    }

    private fun eraseInLine(mode: Int) {
        val row = screen.externalRow(cursorRow)
        when (mode) {
            0 -> row.clearRange(cursorCol, columns, currentStyle)
            1 -> row.clearRange(0, cursorCol + 1, currentStyle)
            2 -> row.clearRange(0, columns, currentStyle)
        }
    }

    private fun insertLines(n: Int) {
        if (cursorRow < topMargin || cursorRow >= bottomMargin) return
        val count = minOf(n, bottomMargin - cursorRow)
        repeat(count) { screen.scrollUpOneLine(cursorRow, bottomMargin, currentStyle) }
    }

    private fun deleteLines(n: Int) {
        if (cursorRow < topMargin || cursorRow >= bottomMargin) return
        val count = minOf(n, bottomMargin - cursorRow)
        // Deleting lines is an in-region scroll; it must never spill content into
        // the scrollback transcript, even at the top of a full-height screen.
        repeat(count) { screen.scrollDownOneLine(cursorRow, bottomMargin, currentStyle, toTranscript = false) }
    }

    private fun insertBlanks(n: Int) {
        val row = screen.externalRow(cursorRow)
        val shift = minOf(n, columns - cursorCol)
        for (c in columns - 1 downTo cursorCol + shift) {
            row.codepoints[c] = row.codepoints[c - shift]
            row.styles[c] = row.styles[c - shift]
        }
        row.clearRange(cursorCol, cursorCol + shift, currentStyle)
    }

    private fun deleteChars(n: Int) {
        val row = screen.externalRow(cursorRow)
        val shift = minOf(n, columns - cursorCol)
        for (c in cursorCol until columns - shift) {
            row.codepoints[c] = row.codepoints[c + shift]
            row.styles[c] = row.styles[c + shift]
        }
        row.clearRange(columns - shift, columns, currentStyle)
    }

    private fun eraseChars(n: Int) {
        val row = screen.externalRow(cursorRow)
        row.clearRange(cursorCol, minOf(columns, cursorCol + n), currentStyle)
    }

    private fun setScrollRegion(top: Int, bottom: Int) {
        val t = (top - 1).coerceIn(0, rows - 1)
        val b = bottom.coerceIn(1, rows)
        if (t < b) {
            topMargin = t
            bottomMargin = b
            cursorRow = if (originMode) topMargin else 0
            cursorCol = 0
        }
    }

    private fun clearTabStops(mode: Int) {
        when (mode) {
            0 -> if (cursorCol in tabStops.indices) tabStops[cursorCol] = false
            3 -> for (i in tabStops.indices) tabStops[i] = false
        }
    }

    private fun resetTabStops() {
        for (i in tabStops.indices) tabStops[i] = (i % 8 == 0)
    }

    private fun advanceToNextTab() {
        var c = cursorCol + 1
        while (c < columns && !tabStops[c]) c++
        cursorCol = minOf(c, columns - 1)
    }

    private fun deviceStatusReport(mode: Int) {
        when (mode) {
            5 -> respond("\u001b[0n")                               // Ready
            6 -> respond("\u001b[${cursorRow + 1};${cursorCol + 1}R") // Cursor position
        }
    }

    private fun respond(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        client.writeToProcess(bytes, 0, bytes.size)
    }

    // ----- DEC private modes -----

    private fun dispatchDecPrivate(cp: Int) {
        when (cp.toChar()) {
            'h' -> for (i in 0 until argCount) setDecPrivateMode(args[i], true)
            'l' -> for (i in 0 until argCount) setDecPrivateMode(args[i], false)
            else -> {}
        }
    }

    private fun setDecPrivateMode(mode: Int, enable: Boolean) {
        when (mode) {
            1 -> applicationCursorKeys = enable                   // DECCKM
            3 -> {}                                                // 132-column (ignored)
            5 -> reverseVideo = enable                            // DECSCNM
            6 -> {
                originMode = enable                               // DECOM
                cursorRow = if (enable) topMargin else 0
                cursorCol = 0
            }
            7 -> autoWrapMode = enable                            // DECAWM
            12 -> cursorBlink = enable                            // xterm cursor blink
            25 -> cursorVisible = enable                          // DECTCEM
            1000, 1002, 1006, 1049 -> {
                if (mode == 1049) {
                    if (enable && screen !== altBuffer) {
                        saveCursor()
                        screen = altBuffer
                        screen.clearRegion(0, 0, rows, columns, currentStyle)
                        cursorRow = 0
                        cursorCol = 0
                    } else if (!enable && screen === altBuffer) {
                        screen = mainBuffer
                        restoreCursor()
                    }
                }
                // mouse modes 1000/1002/1006 are accepted but not implemented
            }
            2004 -> bracketedPasteMode = enable
            else -> {}
        }
    }

    // ----- Standard modes -----

    private fun setMode(mode: Int, enable: Boolean) {
        when (mode) {
            4 -> insertMode = enable     // IRM
            20 -> {}                     // LNM (ignored)
            else -> {}
        }
    }

    // ----- SGR -----

    private fun sgr() {
        if (argCount == 0) {
            resetAttributes()
            return
        }
        var i = 0
        while (i < argCount) {
            val a = args[i]
            when {
                a == 0 -> resetAttributes()
                a == 1 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_BOLD
                a == 2 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_DIM
                a == 3 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_ITALIC
                a == 4 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE
                a == 5 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_BLINK
                a == 7 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_INVERSE
                a == 8 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE
                a == 9 -> effect = effect or TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH
                a == 22 -> effect = effect and (TextStyle.CHARACTER_ATTRIBUTE_BOLD or TextStyle.CHARACTER_ATTRIBUTE_DIM).inv()
                a == 23 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_ITALIC.inv()
                a == 24 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE.inv()
                a == 25 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_BLINK.inv()
                a == 27 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE.inv()
                a == 28 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE.inv()
                a == 29 -> effect = effect and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH.inv()
                a in 30..37 -> { foreColor = a - 30; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.inv() }
                a == 38 -> i = parseExtendedColor(i, isForeground = true)
                a == 39 -> { foreColor = TextStyle.CI_FOREGROUND; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.inv() }
                a in 40..47 -> { backColor = a - 40; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.inv() }
                a == 48 -> i = parseExtendedColor(i, isForeground = false)
                a == 49 -> { backColor = TextStyle.CI_BACKGROUND; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.inv() }
                a in 90..97 -> { foreColor = a - 90 + 8; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.inv() }
                a in 100..107 -> { backColor = a - 100 + 8; effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.inv() }
            }
            i++
        }
    }

    /**
     * @param i index of the 38/48 byte; returns the last index we consumed
     *          (caller will post-increment).
     */
    private fun parseExtendedColor(i: Int, isForeground: Boolean): Int {
        if (i + 1 >= argCount) return i
        return when (args[i + 1]) {
            5 -> {
                if (i + 2 < argCount) {
                    val idx = args[i + 2].coerceIn(0, 255)
                    if (isForeground) {
                        foreColor = idx
                        effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.inv()
                    } else {
                        backColor = idx
                        effect = effect and TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.inv()
                    }
                    i + 2
                } else i
            }
            2 -> {
                if (i + 4 < argCount) {
                    val r = args[i + 2] and 0xFF
                    val g = args[i + 3] and 0xFF
                    val b = args[i + 4] and 0xFF
                    val rgb = (r shl 16) or (g shl 8) or b
                    if (isForeground) {
                        foreColor = rgb
                        effect = effect or TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND
                    } else {
                        backColor = rgb
                        effect = effect or TextStyle.CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND
                    }
                    i + 4
                } else i
            }
            else -> i
        }
    }

    private fun resetAttributes() {
        effect = 0
        foreColor = TextStyle.CI_FOREGROUND
        backColor = TextStyle.CI_BACKGROUND
    }

    // =====================================================================
    //                              OSC STATE
    // =====================================================================

    private fun handleOsc(cp: Int) {
        // Terminated by BEL or ST (ESC \). Also tolerate CAN/SUB.
        if (cp == BEL) {
            dispatchOsc(oscBuf.toString())
            state = STATE_GROUND
            oscBuf.setLength(0)
            return
        }
        if (cp == ESC_BYTE) {
            // Expect the next byte to be '\' to finish; set a transient state.
            state = STATE_OSC_ESC
            return
        }
        if (state == STATE_OSC_ESC) {
            dispatchOsc(oscBuf.toString())
            state = STATE_GROUND
            oscBuf.setLength(0)
            return
        }
        if (oscBuf.length < OSC_MAX) oscBuf.appendCodePoint(cp)
    }

    private fun dispatchOsc(raw: String) {
        val semi = raw.indexOf(';')
        if (semi < 0) return
        val ps = raw.substring(0, semi).toIntOrNull() ?: return
        val pt = raw.substring(semi + 1)
        when (ps) {
            0, 1, 2 -> {
                title = pt.take(TITLE_MAX_LENGTH)
                client.onTitleChanged(title)
            }
            4 -> {} // set palette color (ignored; could parse)
            10 -> {
                val c = colors.parse(pt)
                if (c != 0) colors.current[TextStyle.CI_FOREGROUND] = c
            }
            11 -> {
                val c = colors.parse(pt)
                if (c != 0) colors.current[TextStyle.CI_BACKGROUND] = c
            }
            12 -> {
                val c = colors.parse(pt)
                if (c != 0) colors.current[TextStyle.CI_CURSOR] = c
            }
            52 -> {
                val secondSemi = pt.indexOf(';')
                if (secondSemi >= 0) {
                    val data = pt.substring(secondSemi + 1)
                    if (data.length <= CLIPBOARD_BASE64_MAX) {
                        try {
                            val bytes = android.util.Base64.decode(data, android.util.Base64.DEFAULT)
                            client.onClipboardText(String(bytes, Charsets.UTF_8))
                        } catch (_: Throwable) {}
                    }
                }
            }
            104 -> colors.resetAll()
            else -> {}
        }
    }

    // =====================================================================

    companion object {
        // Parser states.
        private const val STATE_GROUND = 0
        private const val STATE_ESC = 1
        private const val STATE_CSI = 2
        private const val STATE_OSC = 3
        private const val STATE_OSC_ESC = 4
        private const val STATE_CHARSET = 5

        // C0 controls.
        private const val BEL = 0x07
        private const val BS = 0x08
        private const val HT = 0x09
        private const val LF = 0x0A
        private const val VT = 0x0B
        private const val FF = 0x0C
        private const val CR = 0x0D
        private const val ESC_BYTE = 0x1B

        private const val MAX_ARGS = 32
        private const val OSC_MAX = 4096
        private const val TITLE_MAX_LENGTH = 256
        private const val CLIPBOARD_BASE64_MAX = 65536
    }
}
