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

        // 0-7 standard, tuned to the XENO "Deep Field" palette so the shell
        // glows in the same bioluminescent language as the rest of the ecosystem.
        p[0] = 0xFF0A1018.toInt()  // near-void black
        p[1] = 0xFFFF6B8A.toInt()  // danger
        p[2] = 0xFF5CF0A8.toInt()  // aurora green
        p[3] = 0xFFFFCF6B.toInt()  // warn amber
        p[4] = 0xFF4D9BFF.toInt()  // ion blue
        p[5] = 0xFFB06BFF.toInt()  // plasma violet
        p[6] = 0xFF34F5D6.toInt()  // signal teal
        p[7] = 0xFFC7D6E2.toInt()  // dim text

        // 8-15 bright variants.
        p[8] = 0xFF3A4D60.toInt()
        p[9] = 0xFFFF8FA6.toInt()
        p[10] = 0xFF8CF7C2.toInt()
        p[11] = 0xFFFFE08A.toInt()
        p[12] = 0xFF7FB4FF.toInt()
        p[13] = 0xFFC99BFF.toInt()
        p[14] = 0xFF6FFAE6.toInt()
        p[15] = 0xFFEAF6FF.toInt()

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

        // Defaults — XENO Deep Field: xenon glow on void, signal-teal cursor.
        p[TextStyle.CI_FOREGROUND] = 0xFFD6FBF4.toInt()
        p[TextStyle.CI_BACKGROUND] = 0xFF03060E.toInt()
        p[TextStyle.CI_CURSOR] = 0xFF34F5D6.toInt()

        return p
    }
}
