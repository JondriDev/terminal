package dev.jondri.mesin.terminal

/**
 * Mutable per-session copy of the default [TerminalColorScheme]. OSC 4/10/11/12
 * sequences can redefine colors at runtime; this holds that state.
 */
class TerminalColors {

    val current: IntArray = TerminalColorScheme.DEFAULT.copyOf()

    fun resetAll() {
        System.arraycopy(
            TerminalColorScheme.DEFAULT, 0,
            current, 0,
            TerminalColorScheme.DEFAULT.size
        )
    }

    fun reset(index: Int) {
        if (index in current.indices) {
            current[index] = TerminalColorScheme.DEFAULT[index]
        }
    }

    /**
     * Parses an xterm color spec (`#RGB`, `#RRGGBB`, `#RRRRGGGGBBBB`,
     * or `rgb:RR/GG/BB`). Returns the ARGB color (alpha forced to 0xFF) or 0
     * on parse failure.
     */
    fun parse(spec: String): Int {
        return try {
            val s = spec.trim()
            when {
                s.startsWith("#") -> parseHash(s)
                s.startsWith("rgb:", ignoreCase = true) -> parseRgb(s.substring(4))
                else -> 0
            }
        } catch (_: Throwable) {
            0
        }
    }

    private fun parseHash(s: String): Int {
        val hex = s.substring(1)
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToInt(16) * 17
                val g = hex[1].digitToInt(16) * 17
                val b = hex[2].digitToInt(16) * 17
                0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
            6 -> 0xFF000000.toInt() or hex.toInt(16)
            12 -> {
                val r = hex.substring(0, 2).toInt(16)
                val g = hex.substring(4, 6).toInt(16)
                val b = hex.substring(8, 10).toInt(16)
                0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
            else -> 0
        }
    }

    private fun parseRgb(s: String): Int {
        val parts = s.split('/')
        if (parts.size != 3) return 0
        val r = parts[0].substring(0, 2).toInt(16)
        val g = parts[1].substring(0, 2).toInt(16)
        val b = parts[2].substring(0, 2).toInt(16)
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }
}
