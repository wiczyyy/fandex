package app.fandex

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import java.io.File

// Game keys: the extra keyboard keys a fan game uses (Gadir's F5 Med Kit, F6
// Fly…), for devices without a keyboard. The game script finds the names in
// the game's own text and leaves them in keys.json; a game that names none
// gets the usual extra keys. Each key can be tapped, pinned on the game
// screen, or set to a controller button. Pins and buttons are kept per game.
object GameKeys {
    class Key(val key: String, val label: String)

    private val usual = listOf("F5", "F6", "F7", "F8", "F9", "A", "S", "D", "Q", "W").map { Key(it, "Key $it") }

    /** The engine's keyboard code for "F5", "Z" or "7". */
    fun code(key: String): Int? = when {
        // RPG Maker XP's Z is its A button, which this engine only takes
        // from Shift (its Z already stands for the confirm button).
        key == "Z" -> 304
        key.length >= 2 && key[0] == 'F' -> key.substring(1).toIntOrNull()?.let { 281 + it }
        key.length == 1 && key[0].isLetter() -> key[0].lowercaseChar().code
        key.length == 1 && key[0].isDigit() -> key[0].code
        else -> null
    }

    fun load(dirs: List<File>): List<Key> {
        val f = dirs.map { File(it, "keys.json") }.filter { it.isFile }.maxByOrNull { it.lastModified() }
        val named = runCatching {
            val a = JSONArray(f!!.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { Key(it.getString("key"), it.getString("label")) }
                .filter { code(it.key) != null }
        }.getOrNull().orEmpty()
        return named.ifEmpty { usual }
    }

    // ---- Kept per game ----
    fun pins(p: SharedPreferences, game: String): List<Key> =
        (p.getString("gkPins.$game", "") ?: "").split("\n").filter { "|" in it }
            .map { Key(it.substringBefore("|"), it.substringAfter("|")) }

    private fun setPins(p: SharedPreferences, game: String, list: List<Key>) =
        p.edit().putString("gkPins.$game", list.joinToString("\n") { "${it.key}|${it.label}" }).apply()

    /** The game key a controller button is set to, if any. */
    fun bound(p: SharedPreferences, game: String, button: Int): String? = p.getString("gkBind.$game.$button", null)

    private fun bindingOf(p: SharedPreferences, game: String, key: String): Int? =
        p.all.entries.firstOrNull { it.key.startsWith("gkBind.$game.") && it.value == key }
            ?.key?.substringAfterLast('.')?.toIntOrNull()

    private fun buttonName(c: Int) = when (c) {
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"; KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L"; KeyEvent.KEYCODE_BUTTON_R1 -> "R"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"; KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_A -> "A"; KeyEvent.KEYCODE_BUTTON_B -> "B"
        KeyEvent.KEYCODE_BUTTON_X -> "X"; KeyEvent.KEYCODE_BUTTON_Y -> "Y"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"; KeyEvent.KEYCODE_BUTTON_START -> "Start"
        else -> KeyEvent.keyCodeToString(c).removePrefix("KEYCODE_").replace("BUTTON_", "").lowercase().replaceFirstChar { it.uppercase() }
    }

    // ---- The sheet ----
    fun show(a: Activity, p: SharedPreferences, game: String, title: String, keys: List<Key>,
             press: (Key) -> Unit, pinsChanged: () -> Unit, closed: () -> Unit) {
        val dp = a.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        val soft = Color.rgb(0xA9, 0xA3, 0xB3)
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(d(18), d(2), d(18), d(6)) }
        list.addView(TextView(a).apply {
            text = "Read from $title. Tap to press."
            textSize = 12f; setTextColor(soft); setPadding(0, 0, 0, d(10))
        })
        var dlg: AlertDialog? = null
        var pressed: Key? = null
        fun pill(t: String, on: Boolean, onColor: Int) = TextView(a).apply {
            text = t; textSize = 12f; gravity = Gravity.CENTER
            setTextColor(if (on) onColor else soft)
            setPadding(d(10), d(5), d(10), d(5))
            background = GradientDrawable().apply {
                cornerRadius = d(12).toFloat()
                setColor(Color.argb(if (on) 46 else 20, 255, 255, 255))
                setStroke(d(1), if (on) onColor else Color.argb(50, 255, 255, 255))
            }
        }
        lateinit var fill: () -> Unit
        fill = {
            while (list.childCount > 1) list.removeViewAt(1)
            val pinned = pins(p, game).map { it.key }.toSet()
            keys.forEach { k ->
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(d(10), d(8), d(8), d(8))
                    background = GradientDrawable().apply { cornerRadius = d(12).toFloat(); setColor(Color.argb(16, 255, 255, 255)) }
                    setOnClickListener { pressed = k; dlg?.dismiss() }
                }
                row.addView(TextView(a).apply {
                    text = k.key; textSize = 11f; gravity = Gravity.CENTER; minWidth = d(34)
                    setTextColor(Color.rgb(0xE7, 0xC8, 0xFF)); setTypeface(typeface, Typeface.BOLD)
                    setPadding(d(6), d(3), d(6), d(3))
                    background = GradientDrawable().apply { cornerRadius = d(7).toFloat(); setColor(Color.argb(56, 198, 120, 255)) }
                })
                row.addView(TextView(a).apply {
                    text = k.label; textSize = 15f; setTextColor(Color.rgb(0xF1, 0xEF, 0xF5)); setPadding(d(12), 0, d(8), 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                val b = bindingOf(p, game, k.key)
                row.addView(pill(if (b != null) buttonName(b) else "Button", b != null, Color.rgb(0x9F, 0xE1, 0xCB)).apply {
                    setOnClickListener { bind(a, p, game, k) { fill() } }
                })
                val on = k.key in pinned
                row.addView(pill(if (on) "Pinned" else "Pin", on, Color.rgb(0xF4, 0xC0, 0xD1)).apply {
                    setOnClickListener {
                        val now = pins(p, game)
                        setPins(p, game, if (on) now.filter { it.key != k.key } else now + k)
                        pinsChanged(); fill()
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(6) })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(6) })
            }
            list.addView(TextView(a).apply {
                text = "Pin puts a key on the game screen. Button sets a controller button to it."
                textSize = 12f; setTextColor(soft); setPadding(0, d(4), 0, 0)
            })
        }
        fill()
        dlg = AlertDialog.Builder(a)
            .setTitle("Game keys")
            .setView(ScrollView(a).apply { addView(list) })
            .setPositiveButton("Done", null)
            .setOnDismissListener { val k = pressed; closed(); if (k != null) press(k) }
            .show()
    }

    // Waits for the next controller button and sets it to this key.
    private fun bind(a: Activity, p: SharedPreferences, game: String, k: Key, done: () -> Unit) {
        val old = bindingOf(p, game, k.key)
        val b = AlertDialog.Builder(a)
            .setTitle(k.label)
            .setMessage("Press a controller button for ${k.label}.\nA stick click (L3 or R3) works well.")
            .setNegativeButton("Cancel", null)
        if (old != null) b.setNeutralButton("Clear") { _, _ -> p.edit().remove("gkBind.$game.$old").apply(); done() }
        val dlg = b.create()
        dlg.setOnKeyListener { di, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN || code == KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (!KeyEvent.isGamepadButton(code) && code !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return@setOnKeyListener false
            val e = p.edit()
            if (old != null) e.remove("gkBind.$game.$old")
            e.putString("gkBind.$game.$code", k.key).apply()
            di.dismiss(); done(); true
        }
        dlg.show()
    }

    // ---- Pinned keys on the game screen ----
    fun pinBar(a: Activity, keys: List<Key>, alpha: Float, press: (Key, Boolean) -> Unit): View? {
        if (keys.isEmpty()) return null
        val dp = a.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            this.alpha = alpha
            keys.forEach { k ->
                addView(TextView(a).apply {
                    text = k.label; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    setPadding(d(12), d(8), d(12), d(8))
                    background = GradientDrawable().apply {
                        cornerRadius = d(16).toFloat(); setColor(Color.argb(140, 20, 16, 28)); setStroke(d(1), Color.argb(90, 255, 255, 255))
                    }
                    setOnTouchListener { v, e ->
                        when (e.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> { v.isPressed = true; v.alpha = 0.6f; press(k, true) }
                            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; press(k, false) }
                        }
                        true
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(8); gravity = Gravity.END })
            }
        }
    }
}
