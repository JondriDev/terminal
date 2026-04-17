package dev.jondri.mesin.terminal

/**
 * The immutable default color palette (259 entries), laid out as xterm does:
 *   0-7   : standard dim colors
 *   8-15  : bright variants
 *   16-231: 6x6x6 RGB cube
 *   232-255: 24-step grayscale ramp
 *   256   : default foreground
 *   257   : default background
 *   258   : cursor color
 *
 * All values are ARGB with alpha forced to 0xFF. Session-level overrides live
 * in [TerminalColors].
 */
object TerminalColorScheme {

    val DEFAULT: IntArray = buildDefaultPalette()

    private fun buildDefaultPalette(): IntArray {
        val p = IntArray(TextStyle.NUM_INDEXED_COLORS)

        // 0-7 standard dim (based on common xterm defaults, slightly brightened).
        p[0] = 0xFF000000.toInt()
        p[1] = 0xFFCD0000.toInt()
        p[2] = 0xFF00CD00.toInt()
        p[3] = 0xFFCDCD00.toInt()
        p[4] = 0xFF0000EE.toInt()
        p[5] = 0xFFCD00CD.toInt()
        p[6] = 0xFF00CDCD.toInt()
        p[7] = 0xFFE5E5E5.toInt()

        // 8-15 bright.
        p[8] = 0xFF7F7F7F.toInt()
        p[9] = 0xFFFF0000.toInt()
        p[10] = 0xFF00FF00.toInt()
        p[11] = 0xFFFFFF00.toInt()
        p[12] = 0xFF5C5CFF.toInt()
        p[13] = 0xFFFF00FF.toInt()
        p[14] = 0xFF00FFFF.toInt()
        p[15] = 0xFFFFFFFF.toInt()

        // 16-231: 6x6x6 color cube.
        val steps = intArrayOf(0x00, 0x5F, 0x87, 0xAF, 0xD7, 0xFF)
        var i = 16
        for (r in 0..5) for (g in 0..5) for (b in 0..5) {
            p[i++] = 0xFF shl 24 or (steps[r] shl 16) or (steps[g] shl 8) or steps[b]
        }

        // 232-255: grayscale ramp 0x08..0xEE step 10.
        for (j in 0 until 24) {
            val v = 8 + j * 10
            p[232 + j] = 0xFF shl 24 or (v shl 16) or (v shl 8) or v
        }

        // Defaults (tuned for Ayu-dark-ish feel).
        p[TextStyle.CI_FOREGROUND] = 0xFFE6E1CF.toInt()
        p[TextStyle.CI_BACKGROUND] = 0xFF0A0E14.toInt()
        p[TextStyle.CI_CURSOR] = 0xFFE6E1CF.toInt()

        return p
    }
}
