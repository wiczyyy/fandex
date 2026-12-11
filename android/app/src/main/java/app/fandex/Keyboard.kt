package app.fandex

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView

// A full PC keyboard drawn on screen, for games that need keys a controller
// doesn't have (typing names, F-keys, Esc...). Keys are sent as keyboard keys
// (RETROK codes). Shift, Ctrl and Alt stay held until the next key is pressed.
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Keyboard(
    context: Context,
    private val send: (down: Boolean, code: Int, char: Int) -> Unit,
    private val buzz: (android.view.View) -> Unit,
) : LinearLayout(context) {

    private class K(val label: String, val code: Int, val weight: Float = 1f, val char: Int = 0, val sticky: Boolean = false)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val heldModifiers = LinkedHashMap<Int, TextView>()
    private var shiftOn = false

    private fun letter(c: Char) = K(c.toString(), c.code, char = c.code)

    private val rows: List<List<K>> = listOf(
        listOf(K("Esc", 27)) + (1..12).map { K("F$it", 281 + it) },
        listOf(K("`", 96, char = '`'.code)) + "1234567890".map { letter(it) } +
            listOf(K("-", 45, char = '-'.code), K("=", 61, char = '='.code), K("⌫", 8, 1.6f)),
        listOf(K("Tab", 9, 1.4f)) + "qwertyuiop".map { letter(it) } +
            listOf(K("[", 91, char = '['.code), K("]", 93, char = ']'.code), K("\\", 92, char = '\\'.code)),
        listOf(K("Caps", 301, 1.6f)) + "asdfghjkl".map { letter(it) } +
            listOf(K(";", 59, char = ';'.code), K("'", 39, char = '\''.code), K("Enter", 13, 1.8f)),
        listOf(K("Shift", 304, 2f, sticky = true)) + "zxcvbnm".map { letter(it) } +
            listOf(K(",", 44, char = ','.code), K(".", 46, char = '.'.code), K("/", 47, char = '/'.code), K("Shift", 303, 2f, sticky = true)),
        listOf(K("Ctrl", 306, 1.4f, sticky = true), K("Alt", 308, 1.4f, sticky = true), K("Space", 32, 5f, char = ' '.code),
            K("◀", 276), K("▲", 273), K("▼", 274), K("▶", 275)),
    )

    private val letterViews = ArrayList<Pair<TextView, K>>()

    init {
        orientation = VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.argb(200, 20, 20, 26))
        }
        for (row in rows) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (k in row) {
                val v = keyView(k)
                line.addView(v, LayoutParams(0, LayoutParams.MATCH_PARENT, k.weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                if (k.label.length == 1 && k.label[0].isLetter()) letterViews.add(v to k)
            }
            addView(line, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun paint(v: TextView, on: Boolean) {
        v.setTextColor(Color.WHITE)
        v.background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(if (on) Color.rgb(0x3B, 0x18, 0x20) else Color.argb(60, 255, 255, 255))
            if (on) setStroke(dp(1), Color.rgb(0xC8, 0x24, 0x3A))
        }
    }

    private fun showCase() {
        for ((v, k) in letterViews) v.text = if (shiftOn) k.label.uppercase() else k.label
    }

    private fun keyView(k: K): TextView = TextView(context).apply {
        text = k.label
        textSize = if (k.label.length > 2) 11f else 14f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        paint(this, false)
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    buzz(v)
                    if (k.sticky) {
                        if (heldModifiers.containsKey(k.code)) {
                            heldModifiers.remove(k.code)
                            send(false, k.code, 0)
                            paint(this, false)
                        } else {
                            heldModifiers[k.code] = this
                            send(true, k.code, 0)
                            paint(this, true)
                        }
                        shiftOn = heldModifiers.keys.any { it == 304 || it == 303 }
                        showCase()
                    } else {
                        paint(this, true)
                        val ch = if (shiftOn && k.char in 'a'.code..'z'.code) k.char - 32 else k.char
                        send(true, k.code, ch)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!k.sticky) {
                        paint(this, false)
                        send(false, k.code, 0)
                        // One key typed: let go of Shift/Ctrl/Alt.
                        for ((code, view) in heldModifiers) { send(false, code, 0); paint(view, false) }
                        heldModifiers.clear()
                        if (shiftOn) { shiftOn = false; showCase() }
                    }
                }
            }
            true
        }
    }

    fun releaseAll() {
        for ((code, view) in heldModifiers) { send(false, code, 0); paint(view, false) }
        heldModifiers.clear()
        shiftOn = false
        showCase()
    }
}
