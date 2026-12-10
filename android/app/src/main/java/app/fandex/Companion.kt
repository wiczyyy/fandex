package app.fandex

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

// The companion panel: a live map and the party, read from what FanDex's game
// script writes to "fandex-companion" in the game's folder.
object CompanionColors {
    val BG = Color.argb(238, 0x17, 0x15, 0x1C)
    val CARD = Color.argb(255, 0x1F, 0x1C, 0x25)
    val LINE = Color.rgb(0x26, 0x23, 0x2D)
    val TEXT = Color.rgb(0xF1, 0xEF, 0xF5)
    val SOFT = Color.rgb(0xA9, 0xA3, 0xB3)
    val RED = Color.rgb(0xC8, 0x24, 0x3A)
    val TEAL = Color.rgb(0x3F, 0xC2, 0xA8)
    val TEAL_LIGHT = Color.rgb(0x8F, 0xE3, 0xD2)

    private val types = mapOf(
        "normal" to 0x9A9A8A, "fire" to 0xE0643A, "water" to 0x4A8FE0, "electric" to 0xE8C23A,
        "grass" to 0x5DB55A, "ice" to 0x7CCFD8, "fighting" to 0xC0453A, "poison" to 0x9A55B0,
        "ground" to 0xC9A35A, "flying" to 0x8C9EE8, "psychic" to 0xE85C8A, "bug" to 0x9AB83A,
        "rock" to 0xB59E5A, "ghost" to 0x6A5AA0, "dragon" to 0x6A5AE0, "dark" to 0x6A5A50,
        "steel" to 0x9AA0B5, "fairy" to 0xE29AD8,
    )
    fun type(name: String?): Int = Color.rgb(
        (types[name?.lowercase()] ?: 0x6E6878) shr 16 and 255,
        (types[name?.lowercase()] ?: 0x6E6878) shr 8 and 255,
        (types[name?.lowercase()] ?: 0x6E6878) and 255,
    )
}

@SuppressLint("ViewConstructor")
class CompanionPanel(ctx: Context, private val gameDir: File) : FrameLayout(ctx) {
    private val dir = File(gameDir, "fandex-companion")
    private val ui = Handler(Looper.getMainLooper())
    private var running = false
    private var lastState = ""
    private var lastParty = ""
    private var state: JSONObject? = null
    private var tab = "map"
    private var open = -1
    private val icons = HashMap<String, Bitmap?>()

    private val mapView = MapView(ctx)
    private val partyList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val partyScroll = ScrollView(ctx).apply { addView(partyList); isVerticalScrollBarEnabled = false }
    private val place = text("", 15f, CompanionColors.TEXT, bold = true)
    private val sub = text("", 12f, CompanionColors.SOFT)
    private val tabViews = HashMap<String, TextView>()
    private val empty = text("Waiting for the game…", 13f, CompanionColors.SOFT).apply { gravity = Gravity.CENTER }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun rounded(color: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(r).toFloat(); setColor(color)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    init {
        background = rounded(CompanionColors.BG, 18, CompanionColors.LINE)
        isClickable = true // touches on the panel don't reach the game's buttons
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        // Tabs
        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.argb(255, 0x12, 0x10, 0x16), 12)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for ((id, label) in listOf("map" to "Map", "party" to "Party")) {
            val t = text(label, 13f, CompanionColors.SOFT, bold = true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { showTab(id) }
            }
            tabViews[id] = t
            tabs.addView(t, LinearLayout.LayoutParams(0, dp(32), 1f))
        }
        col.addView(tabs, LinearLayout.LayoutParams(-1, -2))
        val head = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(10), dp(4), dp(8)) }
        head.addView(place); head.addView(sub)
        col.addView(head)
        val body = FrameLayout(context)
        body.addView(mapView, LayoutParams(-1, -1))
        body.addView(partyScroll, LayoutParams(-1, -1))
        body.addView(empty, LayoutParams(-1, -1))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(col, LayoutParams(-1, -1))
        showTab("map")
    }

    private fun showTab(id: String) {
        tab = id
        for ((k, v) in tabViews) {
            val on = k == id
            v.setTextColor(if (on) CompanionColors.TEXT else CompanionColors.SOFT)
            v.background = if (on) rounded(Color.argb(255, 0x2A, 0x26, 0x31), 10) else null
        }
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        Thread({
            while (running) {
                val s = runCatching { File(dir, "state.json").readText() }.getOrNull()
                if (s != null && s != lastState) {
                    lastState = s
                    val j = runCatching { JSONObject(s) }.getOrNull()
                    if (j != null) {
                        val grid = loadGrid(j.optJSONObject("map"))
                        val party = j.optJSONArray("party") ?: JSONArray()
                        for (i in 0 until party.length()) iconFor(party.optJSONObject(i)?.optJSONObject("icon"))
                        ui.post { state = j; mapView.set(j.optJSONObject("map"), grid); render() }
                    }
                }
                Thread.sleep(250)
            }
        }, "fandex-companion").apply { isDaemon = true }.start()
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private var gridName = ""
    private var grid: List<String> = emptyList()
    private fun loadGrid(map: JSONObject?): List<String> {
        val name = map?.optString("grid") ?: return grid
        if (name != gridName) {
            val f = File(dir, name)
            if (f.isFile) { grid = f.readText().split("\n"); gridName = name }
        }
        return grid
    }

    // Party icons: a loose file in the game's folder, or a copy the game
    // script made ("FDXI", width, height, then RGBA). Only the first frame.
    private fun iconFor(icon: JSONObject?): Bitmap? {
        val key = icon?.optString("file")?.takeIf { it.isNotEmpty() }?.let { "f:$it" }
            ?: icon?.optString("raw")?.takeIf { it.isNotEmpty() }?.let { "r:$it" } ?: return null
        synchronized(icons) { if (icons.containsKey(key) && icons[key] != null) return icons[key] }
        val bmp = runCatching {
            if (key.startsWith("f:")) {
                val full = BitmapFactory.decodeFile(File(gameDir, key.substring(2)).absolutePath) ?: return@runCatching null
                val side = minOf(full.width, full.height)
                Bitmap.createBitmap(full, 0, 0, side, side)
            } else {
                val bytes = File(dir, key.substring(2)).readBytes()
                if (bytes.size < 12 || String(bytes, 0, 4) != "FDXI") return@runCatching null
                val buf = ByteBuffer.wrap(bytes)
                val w = buf.getInt(4); val h = buf.getInt(8)
                val px = IntArray(w * h)
                for (i in 0 until w * h) {
                    val o = 12 + i * 4
                    if (o + 3 >= bytes.size) break
                    px[i] = Color.argb(bytes[o + 3].toInt() and 255, bytes[o].toInt() and 255, bytes[o + 1].toInt() and 255, bytes[o + 2].toInt() and 255)
                }
                Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            }
        }.getOrNull()
        synchronized(icons) { icons[key] = bmp }
        return bmp
    }

    private fun cachedIcon(icon: JSONObject?): Bitmap? {
        val key = icon?.optString("file")?.takeIf { it.isNotEmpty() }?.let { "f:$it" }
            ?: icon?.optString("raw")?.takeIf { it.isNotEmpty() }?.let { "r:$it" } ?: return null
        return synchronized(icons) { icons[key] }
    }

    private fun render() {
        val s = state
        empty.visibility = if (s == null) View.VISIBLE else View.GONE
        mapView.visibility = if (s != null && tab == "map") View.VISIBLE else View.GONE
        partyScroll.visibility = if (s != null && tab == "party") View.VISIBLE else View.GONE
        if (s == null) { place.text = ""; sub.text = ""; return }
        val map = s.optJSONObject("map")
        val trainer = s.optJSONObject("trainer")
        if (tab == "map") {
            place.text = map?.optString("name")?.ifEmpty { null } ?: "Unknown place"
            sub.text = if (map != null) "X ${map.optInt("x")} · Y ${map.optInt("y")} · tap the map to zoom" else ""
        } else {
            val party = s.optJSONArray("party") ?: JSONArray()
            place.text = trainer?.optString("name")?.ifEmpty { null }?.let { "$it's party" } ?: "Party"
            val bits = mutableListOf("${party.length()} of 6")
            if (trainer?.has("badges") == true && !trainer.isNull("badges")) bits += "${trainer.optInt("badges")} badges"
            if (trainer?.has("money") == true && !trainer.isNull("money")) bits += "$${"%,d".format(trainer.optLong("money"))}"
            sub.text = bits.joinToString(" · ")
            val ps = party.toString()
            if (ps != lastParty) { lastParty = ps; buildParty(party) }
        }
    }

    private fun buildParty(party: JSONArray) {
        partyList.removeAllViews()
        if (open >= party.length()) open = -1
        for (i in 0 until party.length()) {
            val p = party.optJSONObject(i) ?: continue
            partyList.addView(card(i, p), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        if (party.length() == 0) partyList.addView(text("No Pokémon in the party yet.", 13f, CompanionColors.SOFT))
    }

    private fun chip(s: String, color: Int, fg: Int = Color.WHITE) = text(s, 10f, fg, bold = true).apply {
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = rounded(color, 8)
    }

    private fun card(i: Int, p: JSONObject): View {
        val egg = p.optBoolean("egg")
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CompanionColors.CARD, 14, if (open == i) CompanionColors.TEAL else CompanionColors.LINE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { open = if (open == i) -1 else i; buildParty(state?.optJSONArray("party") ?: JSONArray()) }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val img = ImageView(context).apply {
            setImageBitmap(cachedIcon(p.optJSONObject("icon")))
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(Color.argb(255, 0x14, 0x12, 0x19), 12)
        }
        img.drawable?.let { (it as? android.graphics.drawable.BitmapDrawable)?.paint?.isFilterBitmap = false }
        row.addView(img, LinearLayout.LayoutParams(dp(46), dp(46)))
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = p.optString("name").ifEmpty { p.optString("species") }
        val gender = when (p.optInt("gender", 2)) { 0 -> " ♂"; 1 -> " ♀"; else -> "" }
        top.addView(text(if (egg) "Egg" else name + gender, 14f, CompanionColors.TEXT, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        if (p.optBoolean("shiny")) top.addView(text("✦ ", 12f, Color.rgb(0xF2, 0xC9, 0x4C)))
        if (!egg) top.addView(text("Lv ${p.optInt("level")}", 12f, CompanionColors.SOFT))
        mid.addView(top)
        if (!egg) {
            val hp = p.optInt("hp"); val max = maxOf(1, p.optInt("max"))
            val frac = hp.toFloat() / max
            val barColor = when { frac > 0.5f -> CompanionColors.TEAL; frac > 0.2f -> Color.rgb(0xE8, 0xB3, 0x3A); else -> CompanionColors.RED }
            mid.addView(HpBar(context, frac, barColor), LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(5) })
            val info = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5), 0, 0) }
            info.addView(text("$hp / $max", 11f, CompanionColors.SOFT), LinearLayout.LayoutParams(0, -2, 1f))
            val status = p.optString("status")
            statusChip(status)?.let { info.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) }) }
            val types = p.optJSONArray("types") ?: JSONArray()
            for (t in 0 until types.length()) {
                info.addView(chip(types.optString(t), CompanionColors.type(types.optString(t))), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
            }
            mid.addView(info)
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
        if (open == i && !egg) box.addView(details(p))
        return box
    }

    private fun statusChip(s: String): View? {
        val (label, color) = when (s) {
            "sleep" -> "SLP" to Color.rgb(0x8A, 0x86, 0x96)
            "poison" -> "PSN" to Color.rgb(0x9A, 0x55, 0xB0)
            "burn" -> "BRN" to Color.rgb(0xE0, 0x64, 0x3A)
            "paralysis" -> "PAR" to Color.rgb(0xC9, 0xA8, 0x2A)
            "frozen" -> "FRZ" to Color.rgb(0x5A, 0xB0, 0xC8)
            else -> return null
        }
        return chip(label, color)
    }

    private fun details(p: JSONObject): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        val line = listOfNotNull(
            p.optString("species").takeIf { it.isNotEmpty() && it != p.optString("name") },
            p.optString("nature").takeIf { it.isNotEmpty() && it != "null" }?.let { "$it nature" },
            p.optString("ability").takeIf { it.isNotEmpty() && it != "null" },
            p.optString("item").takeIf { it.isNotEmpty() && it != "null" }?.let { "holds $it" },
        ).joinToString(" · ")
        if (line.isNotEmpty()) col.addView(text(line, 12f, CompanionColors.SOFT))
        // Stats with IVs and EVs
        val labels = listOf("HP", "Atk", "Def", "SpA", "SpD", "Spe")
        val stats = p.optJSONArray("stats"); val iv = p.optJSONArray("iv"); val ev = p.optJSONArray("ev")
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(4)) }
        fun gridRow(head: String, values: (Int) -> String, color: Int, bold: Boolean = false) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(text(head, 10f, CompanionColors.SOFT), LinearLayout.LayoutParams(dp(26), -2))
            for (k in 0 until 6) r.addView(text(values(k), 11f, color, bold).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
            grid.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
        }
        gridRow("", { labels[it] }, CompanionColors.SOFT)
        if (stats != null) gridRow("", { stats.optString(it, "–").replace("null", "–") }, CompanionColors.TEXT, bold = true)
        if (iv != null) gridRow("IV", { iv.optString(it, "–").replace("null", "–") }, CompanionColors.TEAL_LIGHT)
        if (ev != null) gridRow("EV", { ev.optString(it, "–").replace("null", "–") }, CompanionColors.SOFT)
        col.addView(grid)
        // Moves
        val moves = p.optJSONArray("moves") ?: JSONArray()
        for (m in 0 until moves.length()) {
            val mv = moves.optJSONObject(m) ?: continue
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = rounded(Color.argb(255, 0x17, 0x15, 0x1C), 10)
            }
            val type = mv.optString("type")
            r.addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CompanionColors.type(type)) } }, LinearLayout.LayoutParams(dp(8), dp(8)))
            r.addView(text(mv.optString("name"), 12f, CompanionColors.TEXT).apply { setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (!mv.isNull("pp")) r.addView(text("${mv.optInt("pp")}/${mv.optInt("max")} PP", 11f, CompanionColors.SOFT))
            col.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        return col
    }

    private class HpBar(ctx: Context, val frac: Float, val color: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            paint.color = Color.argb(255, 0x2A, 0x26, 0x31)
            c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            paint.color = color
            c.drawRoundRect(RectF(0f, 0f, width * frac.coerceIn(0f, 1f), height.toFloat()), r, r, paint)
        }
    }
}

// The live map: the current map drawn from its walls, floors, grass and water,
// with the player and the people around. Tap to switch between close-up and the
// whole map.
class MapView(ctx: Context) : View(ctx) {
    private var map: JSONObject? = null
    private var grid: List<String> = emptyList()
    private var whole = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    fun set(m: JSONObject?, g: List<String>) { map = m; grid = g; invalidate() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) { whole = !whole; invalidate() }
        return true
    }

    override fun onDraw(c: Canvas) {
        val bg = RectF(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = Color.rgb(0x12, 0x10, 0x16)
        c.drawRoundRect(bg, 14 * d, 14 * d, paint)
        val m = map ?: return
        val mw = maxOf(1, m.optInt("w")); val mh = maxOf(1, m.optInt("h"))
        val px = m.optInt("x"); val py = m.optInt("y")
        val cols = if (whole) mw.toFloat() else minOf(mw, 19).toFloat()
        val rows = if (whole) mh.toFloat() else minOf(mh.toFloat(), cols * height / maxOf(1, width))
        val cell = minOf(width / cols, height / maxOf(1f, rows))
        // Keep the player in the middle, without going past the map's edges.
        val viewW = width / cell; val viewH = height / cell
        var ox = if (mw <= viewW) (mw - viewW) / 2f else (px + 0.5f - viewW / 2f).coerceIn(0f, mw - viewW)
        var oy = if (mh <= viewH) (mh - viewH) / 2f else (py + 0.5f - viewH / 2f).coerceIn(0f, mh - viewH)
        if (whole) { ox = (mw - viewW) / 2f; oy = (mh - viewH) / 2f }
        c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        val x0 = maxOf(0, ox.toInt()); val y0 = maxOf(0, oy.toInt())
        val x1 = minOf(mw - 1, (ox + viewW).toInt() + 1); val y1 = minOf(mh - 1, (oy + viewH).toInt() + 1)
        val gap = if (cell > 6 * d) d * 0.6f else 0f
        val rr = cell * 0.18f
        for (y in y0..y1) {
            val row = grid.getOrNull(y) ?: continue
            for (x in x0..x1) {
                val ch = row.getOrNull(x) ?: continue
                paint.color = when (ch) {
                    '.' -> Color.rgb(0x2C, 0x29, 0x35)
                    'g' -> Color.rgb(0x1E, 0x4D, 0x41)
                    'w' -> Color.rgb(0x1D, 0x3A, 0x5C)
                    'l' -> Color.rgb(0x3A, 0x34, 0x43)
                    else -> continue
                }
                val l = (x - ox) * cell; val t = (y - oy) * cell
                c.drawRoundRect(l + gap, t + gap, l + cell - gap, t + cell - gap, rr, rr, paint)
            }
        }
        // People and things on the map
        paint.color = Color.argb(200, 0xA9, 0xA3, 0xB3)
        val ev = m.optJSONArray("events") ?: JSONArray()
        for (i in 0 until ev.length()) {
            val e = ev.optJSONArray(i) ?: continue
            val ex = (e.optInt(0) - ox + 0.5f) * cell; val ey = (e.optInt(1) - oy + 0.5f) * cell
            c.drawCircle(ex, ey, maxOf(1.5f * d, cell * 0.22f), paint)
        }
        // The player, with a glow and a mark for the way they face
        val cx = (px - ox + 0.5f) * cell; val cy = (py - oy + 0.5f) * cell
        val r = maxOf(3f * d, cell * 0.36f)
        paint.color = Color.argb(70, 0xC8, 0x24, 0x3A)
        c.drawCircle(cx, cy, r * 2.1f, paint)
        paint.color = Color.WHITE
        c.drawCircle(cx, cy, r + 1.5f * d, paint)
        paint.color = CompanionColors.RED
        c.drawCircle(cx, cy, r, paint)
        val (dx, dy) = when (m.optInt("dir")) { 4 -> -1f to 0f; 6 -> 1f to 0f; 8 -> 0f to -1f; else -> 0f to 1f }
        paint.color = Color.WHITE
        c.drawCircle(cx + dx * r * 0.5f, cy + dy * r * 0.5f, r * 0.28f, paint)
        c.restore()
    }
}
