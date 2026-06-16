package dev.jondri.mesin.view

import android.content.Context
import android.graphics.Canvas
import android.text.InputType
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import dev.jondri.mesin.terminal.KeyHandler
import dev.jondri.mesin.terminal.TerminalSession
import kotlin.math.max
import kotlin.math.min

/**
 * The terminal surface. Draws the emulator with [TerminalRenderer], forwards
 * hardware/soft keys into the session via [KeyHandler], and mediates touch
 * gestures (tap to focus/show keyboard, drag to scroll, pinch to zoom).
 */
class TerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var textSizePx: Float = dpToPx(DEFAULT_TEXT_SIZE_DP)
    var renderer: TerminalRenderer = TerminalRenderer(textSizePx)
        private set

    var session: TerminalSession? = null
        private set

    /** How many lines we've scrolled into the transcript (0 = showing live screen). */
    private var scrollOffset: Int = 0

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            requestFocus()
            showKeyboard()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val lines = (distanceY / renderer.cellHeight).toInt()
            if (lines == 0) return true
            val em = session?.emulator ?: return true
            val maxScroll = em.mainBuffer.transcriptRows
            scrollOffset = min(maxScroll, max(0, scrollOffset + lines))
            invalidate()
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // Disable hardware layer so Canvas invalidation is cheap.
    }

    // ========================================================================
    //                                PUBLIC API
    // ========================================================================

    fun attachSession(s: TerminalSession) {
        session = s
        invalidate()
    }

    fun setTextSizeSp(sp: Float) {
        val newPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics
        )
        if (renderer.setTextSize(newPx)) {
            textSizePx = newPx
            renderer = TerminalRenderer(newPx)
            notifyGeometryChanged()
            invalidate()
        }
    }

    fun onScreenUpdated() {
        // New output resets the scroll-back view (mirror desktop terminals).
        if (scrollOffset != 0) scrollOffset = 0
        invalidate()
    }

    // ========================================================================
    //                                 DRAWING
    // ========================================================================

    override fun onDraw(canvas: Canvas) {
        val em = session?.emulator
        if (em == null) {
            // No session yet; just fill black.
            canvas.drawColor(0xFF0A0E14.toInt())
            return
        }
        // Convert scrollOffset into the "topRow" argument expected by renderer:
        // topRow = 0 means live view; negative is scrollback.
        val topRow = -scrollOffset
        renderer.render(em, canvas, topRow, em.reverseVideo)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        notifyGeometryChanged()
    }

    private fun notifyGeometryChanged() {
        if (width == 0 || height == 0) return
        val cols = renderer.columnsForWidth(width)
        val rows = renderer.rowsForHeight(height)
        session?.updateSize(
            cols, rows,
            renderer.cellWidth.toInt().coerceAtLeast(1),
            renderer.cellHeight.toInt().coerceAtLeast(1),
        )
    }

    // ========================================================================
    //                                   INPUT
    // ========================================================================

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (text == null) return false
                session?.writeString(text.toString())
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                return if (event.action == KeyEvent.ACTION_DOWN) {
                    this@TerminalView.onKeyDown(event.keyCode, event)
                } else {
                    this@TerminalView.onKeyUp(event.keyCode, event)
                }
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength) { session?.write(byteArrayOf(0x7F)) }
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val s = session ?: return false
        val mod = modifiers(event) or extraKeysModifier
        val appCursor = s.emulator?.applicationCursorKeys ?: false

        val seq = KeyHandler.keyCodeToBytes(keyCode, mod, appCursor)
        if (seq != null) {
            s.writeString(seq)
            consumeExtraKeysModifier()
            return true
        }
        // Ctrl+letter -> control byte.
        if (mod and KeyHandler.MOD_CTRL != 0) {
            val uni = event.getUnicodeChar(0)
            if (uni in 'a'.code..'z'.code) {
                s.write(byteArrayOf((uni - 'a'.code + 1).toByte()))
                consumeExtraKeysModifier()
                return true
            }
            if (uni in 'A'.code..'Z'.code) {
                s.write(byteArrayOf((uni - 'A'.code + 1).toByte()))
                consumeExtraKeysModifier()
                return true
            }
        }
        val unicode = event.unicodeChar
        if (unicode != 0) {
            val prefixEsc = (mod and KeyHandler.MOD_ALT) != 0
            s.writeCodePoint(prefixEsc, unicode)
            consumeExtraKeysModifier()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // Sticky Ctrl/Alt toggled from the extra keys bar.
    private var extraKeysModifier: Int = 0
    fun toggleCtrl() { extraKeysModifier = extraKeysModifier xor KeyHandler.MOD_CTRL }
    fun toggleAlt() { extraKeysModifier = extraKeysModifier xor KeyHandler.MOD_ALT }
    fun isCtrlLatched() = extraKeysModifier and KeyHandler.MOD_CTRL != 0
    fun isAltLatched() = extraKeysModifier and KeyHandler.MOD_ALT != 0
    private fun consumeExtraKeysModifier() { extraKeysModifier = 0 }

    /**
     * Called by ExtraKeysView for named keys (TAB, ESC, arrows, etc.).
     * Applies any sticky Ctrl/Alt and clears it afterwards.
     */
    fun sendKey(keyCode: Int) {
        val s = session ?: return
        val mod = extraKeysModifier
        val appCursor = s.emulator?.applicationCursorKeys ?: false
        val seq = KeyHandler.keyCodeToBytes(keyCode, mod, appCursor)
        if (seq != null) s.writeString(seq)
        consumeExtraKeysModifier()
    }

    fun sendChar(c: Char) {
        val s = session ?: return
        val mod = extraKeysModifier
        if (mod and KeyHandler.MOD_CTRL != 0 && c in 'a'..'z') {
            s.write(byteArrayOf((c.code - 'a'.code + 1).toByte()))
        } else {
            val prefixEsc = (mod and KeyHandler.MOD_ALT) != 0
            s.writeCodePoint(prefixEsc, c.code)
        }
        consumeExtraKeysModifier()
    }

    private fun modifiers(event: KeyEvent): Int {
        var m = 0
        if (event.isShiftPressed) m = m or KeyHandler.MOD_SHIFT
        if (event.isCtrlPressed) m = m or KeyHandler.MOD_CTRL
        if (event.isAltPressed) m = m or KeyHandler.MOD_ALT
        return m
    }

    // ========================================================================

    private fun showKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun dpToPx(dp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics
    )

    companion object {
        private const val DEFAULT_TEXT_SIZE_DP = 14f
    }
}
