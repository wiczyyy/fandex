package app.fandex

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Settings > Tools > Pokemon editor: change a party Pokemon's nickname,
// level, nature, ability, shiny, IVs and EVs. The changes go to the running
// game as fandex-companion/edit.json, which the game script applies within
// about a second; saving in the game keeps them.
object PokemonEditor {
    private val NATURES = listOf(
        "Hardy", "Lonely", "Brave", "Adamant", "Naughty", "Bold", "Docile", "Relaxed", "Impish", "Lax",
        "Timid", "Hasty", "Serious", "Jolly", "Naive", "Modest", "Mild", "Quiet", "Bashful", "Rash",
        "Calm", "Gentle", "Sassy", "Careful", "Quirky"
    )
    private val STATS = listOf("HP", "Atk", "Def", "SpA", "SpD", "Spe")

    private fun dirs(act: Activity, game: Game): List<File> =
        listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(act, game)).map { File(it, "fandex-companion") }

    // The party as the game last wrote it (the newest state.json).
    private fun party(act: Activity, game: Game): JSONArray = runCatching {
        val f = dirs(act, game).map { File(it, "state.json") }.filter { it.isFile }.maxByOrNull { it.lastModified() }
        JSONObject(f!!.readText()).optJSONArray("party") ?: JSONArray()
    }.getOrDefault(JSONArray())

    private fun six(a: JSONArray?): IntArray = IntArray(6) { i -> a?.optInt(i, 0) ?: 0 }

    // One party member's values as loaded, and as edited.
    private class Mon(val slot: Int, val j: JSONObject) {
        val name0 = j.optString("name", "?")
        val level0 = j.optInt("level", 1)
        val nature0 = NATURES.indexOfFirst { it.equals(j.optString("nature", ""), true) }
        val ability0 = j.optString("ability", "")
        val shiny0 = j.optBoolean("shiny", false)
        val iv0 = six(j.optJSONArray("iv"))
        val ev0 = six(j.optJSONArray("ev"))
        var name = name0
        var level = level0
        var nature = nature0
        var abilityName = ability0
        var abilityPick: String? = null
        var shiny = shiny0
        val iv = iv0.copyOf()
        val ev = ev0.copyOf()
        val abilities: List<Pair<String, String>> = run {
            val a = j.optJSONArray("abilities") ?: JSONArray()
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { it.optString("name") to it.opt("pick").toString() } }
                .filter { it.first.isNotEmpty() }
        }
        val types: String = run {
            val t = j.optJSONArray("types") ?: JSONArray()
            (0 until t.length()).joinToString(" / ") { t.optString(it) }
        }
    }

    fun show(act: Activity, game: Game, closed: () -> Unit) {
        val p = party(act, game)
        val mons = (0 until p.length()).mapNotNull { i -> p.optJSONObject(i)?.let { if (it.optBoolean("egg", false)) null else Mon(i, it) } }
        if (mons.isEmpty()) {
            Toast.makeText(act, "No Pokémon in the party yet (the game needs to be past its start).", Toast.LENGTH_LONG).show()
            closed()
            return
        }
        val k = SaveTransfer.Kit(act)
        val red = Color.rgb(0xC8, 0x24, 0x3A)
        val pink = Color.rgb(0xFF, 0x8A, 0x9A)
        var at = 0
        var saved = false
        k.dialog.setOnDismissListener { if (!saved) closed() }

        fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(act).apply {
            text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        fun tile(): LinearLayout = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = k.round(Color.argb(16, 255, 255, 255), 11, Color.argb(26, 255, 255, 255))
            setPadding(k.dp(14), k.dp(11), k.dp(14), k.dp(11))
            minimumHeight = k.dp(46)
        }
        fun lp(top: Int = 6) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(top) }

        fun ask(title: String, now: String, max: Int, number: Boolean, done: (String) -> Unit) {
            val field = EditText(act).apply {
                setText(now); setSelection(text.length)
                filters = arrayOf(InputFilter.LengthFilter(max))
                inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
            }
            val pad = FrameLayout(act).apply { setPadding(k.dp(20), k.dp(8), k.dp(20), 0); addView(field) }
            AlertDialog.Builder(act).setTitle(title).setView(pad)
                .setPositiveButton("OK") { _, _ -> done(field.text.toString().trim()) }
                .setNegativeButton("Cancel", null).show()
        }

        lateinit var draw: () -> Unit
        draw = {
            val m = mons[at]
            k.card.removeAllViews()
            k.card.addView(k.title("Pokémon editor"))
            k.card.addView(k.body("Settings › Tools").apply { setPadding(0, k.dp(2), 0, k.dp(12)) })

            // Who: name, level and types, with arrows to the next party member.
            val head = LinearLayout(act).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = k.round(Color.argb(150, 0x3B, 0x18, 0x20), 14, red)
                setPadding(k.dp(14), k.dp(12), k.dp(8), k.dp(12))
            }
            val who = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            who.addView(label(m.name, 17f, Color.WHITE, true))
            who.addView(label("Lv ${m.level}${if (m.types.isNotEmpty()) " · " + m.types else ""}", 12.5f, k.soft))
            head.addView(who, LinearLayout.LayoutParams(0, -2, 1f))
            if (mons.size > 1) {
                head.addView(label("‹", 26f, Color.WHITE, true).apply {
                    setPadding(k.dp(12), 0, k.dp(12), 0); setOnClickListener { at = (at - 1 + mons.size) % mons.size; draw() }
                })
                head.addView(label("›", 26f, Color.WHITE, true).apply {
                    setPadding(k.dp(12), 0, k.dp(8), 0); setOnClickListener { at = (at + 1) % mons.size; draw() }
                })
            }
            k.card.addView(head, lp(0))

            fun field(name: String, value: String, onTap: () -> Unit) {
                val r = tile()
                r.addView(label(name, 14f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(label(value, 14f, pink, true))
                r.setOnClickListener { onTap() }
                k.card.addView(r, lp())
            }
            field("Nickname", "${m.name} ›") {
                ask("Nickname", m.name, 12, false) { v -> if (v.isNotEmpty()) { m.name = v; draw() } }
            }
            // Level: − and + step it, tapping the number types it.
            run {
                val r = tile()
                r.addView(label("Level", 14f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(label("−", 20f, pink, true).apply {
                    setPadding(k.dp(14), 0, k.dp(10), 0); setOnClickListener { if (m.level > 1) { m.level--; draw() } }
                })
                r.addView(label("${m.level}", 15f, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER; minWidth = k.dp(36)
                    setOnClickListener { ask("Level (1–100)", "${m.level}", 3, true) { v -> v.toIntOrNull()?.let { m.level = it.coerceIn(1, 100); draw() } } }
                })
                r.addView(label("+", 20f, pink, true).apply {
                    setPadding(k.dp(10), 0, 0, 0); setOnClickListener { if (m.level < 100) { m.level++; draw() } }
                })
                k.card.addView(r, lp())
            }
            field("Nature", "${if (m.nature >= 0) NATURES[m.nature] else "?"} ›") {
                AlertDialog.Builder(act).setTitle("Nature")
                    .setSingleChoiceItems(NATURES.toTypedArray(), m.nature) { d, i -> m.nature = i; d.dismiss(); draw() }
                    .setNegativeButton("Cancel", null).show()
            }
            if (m.abilities.isNotEmpty()) {
                field("Ability", "${m.abilityName} ›") {
                    val names = m.abilities.map { it.first }
                    AlertDialog.Builder(act).setTitle("Ability")
                        .setSingleChoiceItems(names.toTypedArray(), names.indexOfFirst { it.equals(m.abilityName, true) }) { d, i ->
                            m.abilityName = m.abilities[i].first; m.abilityPick = m.abilities[i].second; d.dismiss(); draw()
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            // Shiny: the same light-and-glow tile as the menu's switches.
            run {
                val r = tile()
                val dot = View(act)
                r.addView(dot, LinearLayout.LayoutParams(k.dp(9), k.dp(9)).apply { marginEnd = k.dp(10) })
                r.addView(label("Shiny", 14f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(label(if (m.shiny) "On" else "Off", 14f, if (m.shiny) pink else k.soft, true))
                dot.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (m.shiny) Color.rgb(0xFF, 0x5A, 0x6E) else Color.argb(70, 255, 255, 255))
                }
                if (m.shiny) r.background = k.round(Color.argb(230, 0x3B, 0x18, 0x20), 11, red)
                r.setOnClickListener { m.shiny = !m.shiny; draw() }
                k.card.addView(r, lp())
            }

            // IVs and EVs: six cells, tap one to change it.
            val evLeft = 510 - m.ev.sum()
            k.card.addView(label("IVs (0–31)  ·  EVs (0–252, ${evLeft.coerceAtLeast(0)} of 510 left)", 11.5f, k.teal, true).apply {
                setPadding(k.dp(2), k.dp(14), 0, k.dp(4))
            })
            for (row in 0 until 2) {
                val line = LinearLayout(act).apply { weightSum = 3f }
                for (col in 0 until 3) {
                    val i = row * 3 + col
                    val cell = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        background = k.round(Color.argb(16, 255, 255, 255), 11, Color.argb(26, 255, 255, 255))
                        setPadding(k.dp(10), k.dp(8), k.dp(10), k.dp(8))
                    }
                    cell.addView(label(STATS[i], 11.5f, k.soft, true))
                    val nums = LinearLayout(act)
                    nums.addView(label("${m.iv[i]}", 17f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                    nums.addView(label("${m.ev[i]}", 17f, k.teal, true))
                    cell.addView(nums)
                    cell.setOnClickListener { editStat(act, k, m, i) { draw() } }
                    line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(k.dp(3), k.dp(3), k.dp(3), k.dp(3)) })
                }
                k.card.addView(line, LinearLayout.LayoutParams(-1, -2))
            }

            k.card.addView(k.gap(14))
            k.card.addView(k.button("Save changes", true) {
                val out = JSONObject().put("id", System.currentTimeMillis()).put("slot", m.slot)
                var any = false
                if (m.name != m.name0) { out.put("nickname", m.name); any = true }
                if (m.level != m.level0) { out.put("level", m.level); any = true }
                if (m.nature != m.nature0 && m.nature >= 0) { out.put("nature", m.nature); any = true }
                m.abilityPick?.let { if (!m.abilityName.equals(m.ability0, true)) { out.put("ability", it); any = true } }
                if (m.shiny != m.shiny0) { out.put("shiny", m.shiny); any = true }
                if (!m.iv.contentEquals(m.iv0)) { out.put("iv", JSONArray(m.iv.toList())); any = true }
                if (!m.ev.contentEquals(m.ev0)) { out.put("ev", JSONArray(m.ev.toList())); any = true }
                if (!any) { Toast.makeText(act, "Nothing changed.", Toast.LENGTH_SHORT).show(); return@button }
                val text = out.toString()
                Thread { dirs(act, game).forEach { d -> runCatching { d.mkdirs(); File(d, "edit.json").writeText(text) } } }.start()
                saved = true
                k.dialog.dismiss()
                closed()
                Toast.makeText(act, "Saved — changes are in the game. Save in the game to keep them.", Toast.LENGTH_LONG).show()
            }, lp(0))
            k.card.addView(k.body("Changes go into the game right away · save in-game to keep them", 12f, true).apply {
                setPadding(0, k.dp(10), 0, 0)
            })
            k.card.addView(TextView(act).apply {
                text = "Close"; textSize = 13f; setTextColor(k.soft); gravity = Gravity.CENTER; setPadding(0, k.dp(10), 0, k.dp(2))
                setOnClickListener { k.dialog.dismiss() }
            })
        }
        draw()
        k.show()
    }

    // One stat's IV and EV, each with − / + steppers (EVs capped at 252, and
    // at 510 across all six).
    private fun editStat(act: Activity, k: SaveTransfer.Kit, m: Any, i: Int, done: () -> Unit) {
        val mon = m as Mon
        var iv = mon.iv[i]
        var ev = mon.ev[i]
        val evRoom = 510 - (mon.ev.sum() - mon.ev[i])
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(k.dp(20), k.dp(8), k.dp(20), 0) }
        fun stepper(name: String, get: () -> Int, set: (Int) -> Unit, max: Int, step: Int) {
            val r = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, k.dp(6), 0, k.dp(6)) }
            r.addView(TextView(act).apply { text = name; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD },
                LinearLayout.LayoutParams(0, -2, 1f))
            val v = TextView(act).apply { textSize = 17f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; minWidth = k.dp(48) }
            fun paint() { v.text = "${get()}" }
            fun btn(t: String, d: Int) = TextView(act).apply {
                text = t; textSize = 20f; setTextColor(Color.rgb(0xFF, 0x8A, 0x9A)); typeface = Typeface.DEFAULT_BOLD
                setPadding(k.dp(12), k.dp(2), k.dp(12), k.dp(2))
                setOnClickListener { set((get() + d).coerceIn(0, max)); paint() }
                setOnLongClickListener { set(if (d > 0) max else 0); paint(); true }
            }
            r.addView(btn("−", -step)); r.addView(v); r.addView(btn("+", step))
            paint()
            box.addView(r)
        }
        stepper("IV", { iv }, { iv = it }, 31, 1)
        stepper("EV", { ev }, { ev = it }, minOf(252, evRoom.coerceAtLeast(0)), 4)
        box.addView(TextView(act).apply {
            text = "Hold − or + to jump to the lowest or highest."; textSize = 12f; setTextColor(k.soft); setPadding(0, k.dp(4), 0, 0)
        })
        AlertDialog.Builder(act).setTitle(STATS[i]).setView(box)
            .setPositiveButton("OK") { _, _ -> mon.iv[i] = iv; mon.ev[i] = ev; done() }
            .setNegativeButton("Cancel", null).show()
    }
}
