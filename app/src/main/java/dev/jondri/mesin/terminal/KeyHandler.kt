package dev.jondri.mesin.terminal

import android.view.KeyEvent

/**
 * Translates Android [KeyEvent] key codes into the escape sequences a
 * VT100/xterm-compatible shell expects. Modifier encoding follows xterm:
 *   Shift=2, Alt=3, Shift+Alt=4, Ctrl=5, Shift+Ctrl=6, Alt+Ctrl=7, All=8.
 */
object KeyHandler {

    const val MOD_SHIFT = 1
    const val MOD_ALT = 2
    const val MOD_CTRL = 4

    fun keyCodeToBytes(
        keyCode: Int,
        modifiers: Int,
        applicationCursorKeys: Boolean,
    ): String? {
        val modParam = modifierParam(modifiers)
        val appCursor = applicationCursorKeys && modifiers == 0
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_TAB -> if (modifiers and MOD_SHIFT != 0) "\u001b[Z" else "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DEL -> "\u007f" // Android DEL == backspace
            KeyEvent.KEYCODE_FORWARD_DEL -> csi("3~", modParam)
            KeyEvent.KEYCODE_INSERT -> csi("2~", modParam)
            KeyEvent.KEYCODE_MOVE_HOME -> cursor("H", modParam, appCursor)
            KeyEvent.KEYCODE_MOVE_END -> cursor("F", modParam, appCursor)
            KeyEvent.KEYCODE_PAGE_UP -> csi("5~", modParam)
            KeyEvent.KEYCODE_PAGE_DOWN -> csi("6~", modParam)
            KeyEvent.KEYCODE_DPAD_UP -> cursor("A", modParam, appCursor)
            KeyEvent.KEYCODE_DPAD_DOWN -> cursor("B", modParam, appCursor)
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursor("C", modParam, appCursor)
            KeyEvent.KEYCODE_DPAD_LEFT -> cursor("D", modParam, appCursor)
            KeyEvent.KEYCODE_F1 -> ss3("P", modParam)
            KeyEvent.KEYCODE_F2 -> ss3("Q", modParam)
            KeyEvent.KEYCODE_F3 -> ss3("R", modParam)
            KeyEvent.KEYCODE_F4 -> ss3("S", modParam)
            KeyEvent.KEYCODE_F5 -> csi("15~", modParam)
            KeyEvent.KEYCODE_F6 -> csi("17~", modParam)
            KeyEvent.KEYCODE_F7 -> csi("18~", modParam)
            KeyEvent.KEYCODE_F8 -> csi("19~", modParam)
            KeyEvent.KEYCODE_F9 -> csi("20~", modParam)
            KeyEvent.KEYCODE_F10 -> csi("21~", modParam)
            KeyEvent.KEYCODE_F11 -> csi("23~", modParam)
            KeyEvent.KEYCODE_F12 -> csi("24~", modParam)
            else -> null
        }
    }

    private fun modifierParam(modifiers: Int): Int {
        if (modifiers == 0) return 0
        var m = 1
        if (modifiers and MOD_SHIFT != 0) m += 1
        if (modifiers and MOD_ALT != 0) m += 2
        if (modifiers and MOD_CTRL != 0) m += 4
        return m
    }

    private fun cursor(letter: String, modParam: Int, appMode: Boolean): String {
        if (modParam == 0) {
            return if (appMode) "\u001bO$letter" else "\u001b[$letter"
        }
        return "\u001b[1;$modParam$letter"
    }

    private fun csi(suffix: String, modParam: Int): String {
        if (modParam == 0) return "\u001b[$suffix"
        // CSI<num>;<mod>~ form: insert mod before final ~
        val num = suffix.dropLast(1)
        return "\u001b[$num;$modParam~"
    }

    private fun ss3(letter: String, modParam: Int): String {
        if (modParam == 0) return "\u001bO$letter"
        return "\u001b[1;$modParam$letter"
    }
}
