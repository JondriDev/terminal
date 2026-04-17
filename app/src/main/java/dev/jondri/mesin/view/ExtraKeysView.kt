package dev.jondri.mesin.view

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import dev.jondri.mesin.R

/**
 * Two-row bar of special keys you cannot get from a soft keyboard: ESC, TAB,
 * CTRL, ALT, arrow keys, HOME/END/PGUP/PGDN. Ctrl/Alt are sticky toggles -- a
 * pressed state is applied to the next keypress then cleared.
 *
 * The bar finds the attached [TerminalView] by crawling the activity's content
 * view so the host Activity doesn't have to wire anything up manually.
 */
class ExtraKeysView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private var terminalView: TerminalView? = null
    private val buttons = mutableListOf<Pair<Button, Int>>() // button + modifier mask (for refresh)

    init {
        orientation = VERTICAL
        buildRow(listOf(
            Key("ESC") { it.sendKey(KeyEvent.KEYCODE_ESCAPE) },
            Key("/") { it.sendChar('/') },
            Key("\u2212") { it.sendChar('-') },
            Key("HOME") { it.sendKey(KeyEvent.KEYCODE_MOVE_HOME) },
            Key("\u2191") { it.sendKey(KeyEvent.KEYCODE_DPAD_UP) },
            Key("END") { it.sendKey(KeyEvent.KEYCODE_MOVE_END) },
            Key("PGUP") { it.sendKey(KeyEvent.KEYCODE_PAGE_UP) },
        ))
        buildRow(listOf(
            Key("TAB") { it.sendKey(KeyEvent.KEYCODE_TAB) },
            Key("CTRL", latched = true) { it.toggleCtrl() },
            Key("ALT", latched = true) { it.toggleAlt() },
            Key("\u2190") { it.sendKey(KeyEvent.KEYCODE_DPAD_LEFT) },
            Key("\u2193") { it.sendKey(KeyEvent.KEYCODE_DPAD_DOWN) },
            Key("\u2192") { it.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) },
            Key("PGDN") { it.sendKey(KeyEvent.KEYCODE_PAGE_DOWN) },
        ))
    }

    fun bindTerminalView(view: TerminalView) {
        terminalView = view
    }

    private data class Key(
        val label: String,
        val latched: Boolean = false,
        val action: (TerminalView) -> Unit,
    )

    private fun buildRow(keys: List<Key>) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
            )
        }
        for (k in keys) {
            val btn = Button(context).apply {
                text = k.label
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
                isAllCaps = false
                background = null
                setTextColor(ContextCompat.getColor(context, R.color.extra_keys_foreground))
                val lp = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                lp.setMargins(dp(1), dp(1), dp(1), dp(1))
                layoutParams = lp
                setOnClickListener {
                    val tv = terminalView ?: return@setOnClickListener
                    k.action(tv)
                    if (k.latched) refreshLatchedStates()
                }
            }
            row.addView(btn)
            if (k.latched) buttons.add(btn to keyLatchMask(k.label))
        }
        addView(row)
    }

    private fun keyLatchMask(label: String): Int = when (label) {
        "CTRL" -> 1
        "ALT" -> 2
        else -> 0
    }

    private fun refreshLatchedStates() {
        val tv = terminalView ?: return
        for ((btn, mask) in buttons) {
            val active = when (mask) {
                1 -> tv.isCtrlLatched()
                2 -> tv.isAltLatched()
                else -> false
            }
            btn.setTextColor(
                if (active) ContextCompat.getColor(context, R.color.extra_keys_toggled)
                else ContextCompat.getColor(context, R.color.extra_keys_foreground)
            )
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()
}
