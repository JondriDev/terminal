package dev.jondri.mesin.terminal

/**
 * Approximation of POSIX wcwidth(3) for the Basic Multilingual Plane plus
 * common supplementary ranges. Returns 0, 1, or 2.
 *
 *  0 = zero-width (combining marks, control codes other than tab/newline,
 *      some format characters).
 *  1 = normal narrow character.
 *  2 = East-Asian Wide / Fullwidth characters and most emoji.
 *
 * This does not implement every Unicode edge case but covers the ranges that
 * matter for rendering a terminal correctly on typical input.
 */
object WcWidth {

    // Range pairs [start, end] inclusive, sorted and non-overlapping.
    private val ZERO_WIDTH = intArrayOf(
        0x0300, 0x036F,     // Combining diacritical marks
        0x0483, 0x0489,
        0x0591, 0x05BD,
        0x05BF, 0x05BF,
        0x05C1, 0x05C2,
        0x05C4, 0x05C5,
        0x05C7, 0x05C7,
        0x0600, 0x0605,
        0x0610, 0x061A,
        0x061C, 0x061C,
        0x064B, 0x065F,
        0x0670, 0x0670,
        0x06D6, 0x06DD,
        0x06DF, 0x06E4,
        0x06E7, 0x06E8,
        0x06EA, 0x06ED,
        0x070F, 0x070F,
        0x0711, 0x0711,
        0x0730, 0x074A,
        0x07A6, 0x07B0,
        0x07EB, 0x07F3,
        0x07FD, 0x07FD,
        0x0816, 0x0819,
        0x081B, 0x0823,
        0x0825, 0x0827,
        0x0829, 0x082D,
        0x0859, 0x085B,
        0x08D3, 0x0902,
        0x093A, 0x093A,
        0x093C, 0x093C,
        0x0941, 0x0948,
        0x094D, 0x094D,
        0x0951, 0x0957,
        0x0962, 0x0963,
        0x0981, 0x0981,
        0x09BC, 0x09BC,
        0x09C1, 0x09C4,
        0x09CD, 0x09CD,
        0x09E2, 0x09E3,
        0x09FE, 0x09FE,
        0x200B, 0x200F,     // Zero-width space, directional marks
        0x202A, 0x202E,
        0x2060, 0x2064,
        0x2066, 0x206F,
        0xFE00, 0xFE0F,     // Variation selectors
        0xFE20, 0xFE2F,     // Combining half marks
        0xFEFF, 0xFEFF,     // BOM
        0xFFF9, 0xFFFB,
        0x1F3FB, 0x1F3FF,   // Emoji skin tone modifiers (treated as zero-width when combined)
        0xE0100, 0xE01EF,
    )

    private val WIDE = intArrayOf(
        0x1100, 0x115F,     // Hangul Jamo
        0x2329, 0x232A,
        0x2E80, 0x303E,     // CJK Radicals, Kangxi
        0x3041, 0x33FF,     // Hiragana, Katakana, Bopomofo, Hangul Compat, CJK Symbols
        0x3400, 0x4DBF,     // CJK Extension A
        0x4E00, 0x9FFF,     // CJK Unified Ideographs
        0xA000, 0xA4CF,     // Yi
        0xAC00, 0xD7A3,     // Hangul Syllables
        0xF900, 0xFAFF,     // CJK Compatibility Ideographs
        0xFE30, 0xFE4F,     // CJK Compatibility Forms
        0xFE50, 0xFE6F,     // Small Form Variants
        0xFF00, 0xFF60,     // Fullwidth forms
        0xFFE0, 0xFFE6,
        0x1F300, 0x1F64F,   // Misc Symbols, Emoticons
        0x1F680, 0x1F6FF,   // Transport / Map
        0x1F900, 0x1F9FF,   // Supplemental Symbols and Pictographs
        0x1FA70, 0x1FAFF,
        0x20000, 0x2FFFD,   // CJK Extension B-F
        0x30000, 0x3FFFD,
    )

    fun width(codePoint: Int): Int {
        if (codePoint == 0) return 0
        if (codePoint < 32 || (codePoint in 0x7F..0x9F)) return 0
        if (inRange(codePoint, ZERO_WIDTH)) return 0
        if (inRange(codePoint, WIDE)) return 2
        return 1
    }

    private fun inRange(cp: Int, ranges: IntArray): Boolean {
        var lo = 0
        var hi = ranges.size / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val start = ranges[mid * 2]
            val end = ranges[mid * 2 + 1]
            when {
                cp < start -> hi = mid - 1
                cp > end -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }
}
