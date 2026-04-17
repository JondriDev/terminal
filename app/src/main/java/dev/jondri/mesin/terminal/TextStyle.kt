package dev.jondri.mesin.terminal

/**
 * Style encoding for a single terminal cell.
 *
 * Packed into a Long to avoid per-cell object allocation:
 *   bits 40-63 : foreground color value (24 bits)
 *   bits 16-39 : background color value (24 bits)
 *   bits  0-15 : effect flags
 *
 * A color value is either:
 *   - a palette index in [0, NUM_INDEXED_COLORS), when the corresponding
 *     TRUECOLOR_* effect bit is NOT set, or
 *   - a packed RGB triple (0xRRGGBB), when that bit IS set.
 */
object TextStyle {

    const val CI_FOREGROUND = 256
    const val CI_BACKGROUND = 257
    const val CI_CURSOR = 258
    const val NUM_INDEXED_COLORS = 259

    const val CHARACTER_ATTRIBUTE_BOLD = 1
    const val CHARACTER_ATTRIBUTE_ITALIC = 1 shl 1
    const val CHARACTER_ATTRIBUTE_UNDERLINE = 1 shl 2
    const val CHARACTER_ATTRIBUTE_BLINK = 1 shl 3
    const val CHARACTER_ATTRIBUTE_INVERSE = 1 shl 4
    const val CHARACTER_ATTRIBUTE_INVISIBLE = 1 shl 5
    const val CHARACTER_ATTRIBUTE_STRIKETHROUGH = 1 shl 6
    const val CHARACTER_ATTRIBUTE_DIM = 1 shl 7
    const val CHARACTER_ATTRIBUTE_PROTECTED = 1 shl 8
    const val CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND = 1 shl 9
    const val CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND = 1 shl 10

    /** Default style for cleared cells. */
    val NORMAL: Long = encode(CI_FOREGROUND, CI_BACKGROUND, 0)

    fun encode(foreColor: Int, backColor: Int, effect: Int): Long {
        return ((foreColor.toLong() and 0xFFFFFFL) shl 40) or
                ((backColor.toLong() and 0xFFFFFFL) shl 16) or
                (effect.toLong() and 0xFFFFL)
    }

    fun decodeForeColor(style: Long): Int = ((style ushr 40) and 0xFFFFFFL).toInt()
    fun decodeBackColor(style: Long): Int = ((style ushr 16) and 0xFFFFFFL).toInt()
    fun decodeEffect(style: Long): Int = (style and 0xFFFFL).toInt()
}
