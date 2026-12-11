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
    // Battle, Wild, Bag and Dex share one scrolling list, rebuilt when its data changes.
    private val otherList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val otherScroll = ScrollView(ctx).apply { addView(otherList); isVerticalScrollBarEnabled = false }
    private var otherKey = ""
    private var types: Pair<List<String>, List<List<Double>>>? = null
    private var inBattle = false
    private var tabBeforeBattle: String? = null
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
        for ((id, label) in listOf("map" to "Map", "party" to "Party", "battle" to "Battle", "wild" to "Wild", "bag" to "Bag", "dex" to "Dex")) {
            val t = text(label, 12f, CompanionColors.SOFT, bold = true).apply {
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
        body.addView(otherScroll, LayoutParams(-1, -1))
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
        otherScroll.visibility = if (s != null && tab in listOf("battle", "wild", "bag", "dex")) View.VISIBLE else View.GONE
        if (s == null) { place.text = ""; sub.text = ""; return }
        // Battles: jump to the Battle tab when one starts, and back when it ends.
        val battleNow = s.optJSONObject("battle") != null
        if (battleNow != inBattle) {
            inBattle = battleNow
            if (battleNow && tab != "battle") { tabBeforeBattle = tab; showTab("battle"); return }
            if (!battleNow && tab == "battle" && tabBeforeBattle != null) { val back = tabBeforeBattle!!; tabBeforeBattle = null; showTab(back); return }
        }
        if (tab in listOf("battle", "wild", "bag", "dex")) { renderOther(s); return }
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

    // ---- Battle, Wild, Bag, Dex ----

    private fun loadTypes() {
        if (types != null) return
        val j = runCatching { JSONObject(File(dir, "types.json").readText()) }.getOrNull() ?: return
        val names = j.optJSONArray("names") ?: return
        val chart = j.optJSONArray("chart") ?: return
        types = (0 until names.length()).map { names.optString(it).lowercase() } to
            (0 until chart.length()).map { r -> chart.getJSONArray(r).let { row -> (0 until row.length()).map { row.optDouble(it, 1.0) } } }
    }

    // How hard a type hits a Pokémon of these types (null if unknown).
    private fun hit(attack: String?, defend: List<String>): Double? {
        val (names, chart) = types ?: return null
        val a = names.indexOf(attack?.lowercase() ?: return null).takeIf { it >= 0 } ?: return null
        var m = 1.0
        for (d in defend) { val i = names.indexOf(d.lowercase()); if (i >= 0) m *= chart[a][i] }
        return m
    }

    private fun multLabel(m: Double): Pair<String, Int> = when {
        m == 0.0 -> "No effect" to CompanionColors.RED
        m >= 4.0 -> "×4" to CompanionColors.TEAL
        m >= 2.0 -> "×2" to CompanionColors.TEAL
        m <= 0.25 -> "×¼" to Color.rgb(0xE8, 0xB3, 0x3A)
        m < 1.0 -> "×½" to Color.rgb(0xE8, 0xB3, 0x3A)
        else -> "×1" to Color.rgb(0x4A, 0x45, 0x55)
    }

    private fun section(title: String) = text(title.uppercase(), 10f, CompanionColors.SOFT, bold = true).apply {
        letterSpacing = 0.12f; setPadding(dp(2), dp(10), 0, dp(4))
    }

    private fun box(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CompanionColors.CARD, 14, CompanionColors.LINE)
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun rowOf(vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun renderOther(s: JSONObject) {
        loadTypes()
        val data = when (tab) {
            "battle" -> s.optJSONObject("battle")?.toString() ?: ""
            "wild" -> (s.optJSONArray("wild")?.toString() ?: "") + s.optJSONObject("map")?.optString("name")
            "bag" -> s.optJSONArray("bag")?.toString() ?: ""
            else -> s.optJSONObject("dex")?.toString() ?: ""
        }
        when (tab) {
            "battle" -> { place.text = if (s.optJSONObject("battle")?.optBoolean("wild") == true) "Wild battle" else if (s.has("battle") && !s.isNull("battle")) "Trainer battle" else "Battle"; sub.text = if (s.isNull("battle") || !s.has("battle")) "" else "Your moves against each foe" }
            "wild" -> { place.text = "Wild Pokémon"; sub.text = s.optJSONObject("map")?.optString("name") ?: "" }
            "bag" -> { place.text = "Bag"; sub.text = "" }
            "dex" -> { val d = s.optJSONObject("dex"); place.text = "Pokédex"; sub.text = if (d != null) "${d.optInt("owned")} caught · ${d.optInt("seen")} seen" else "" }
        }
        val key = tab + data
        if (key == otherKey) return
        otherKey = key
        otherList.removeAllViews()
        when (tab) {
            "battle" -> buildBattle(s.optJSONObject("battle"))
            "wild" -> buildWild(s.optJSONArray("wild"))
            "bag" -> buildBag(s.optJSONArray("bag"))
            "dex" -> buildDex(s.optJSONObject("dex"))
        }
    }

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }

    private fun buildBattle(b: JSONObject?) {
        if (b == null) { otherList.addView(text("No battle right now. This tab opens by itself when one starts.", 13f, CompanionColors.SOFT)); return }
        val mine = b.optJSONObject("mine")
        val moves = mine?.optJSONArray("moves") ?: JSONArray()
        val foes = b.optJSONArray("foes") ?: JSONArray()
        for (f in 0 until foes.length()) {
            val foe = foes.optJSONObject(f) ?: continue
            val ft = strings(foe.optJSONArray("types"))
            val card = box()
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(text(foe.optString("name"), 14f, CompanionColors.TEXT, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(text("Lv ${foe.optInt("level")}", 12f, CompanionColors.SOFT))
            card.addView(head)
            val max = maxOf(1, foe.optInt("max")); val frac = foe.optInt("hp").toFloat() / max
            card.addView(HpBarView(context, frac, if (frac > 0.5f) CompanionColors.TEAL else if (frac > 0.2f) Color.rgb(0xE8, 0xB3, 0x3A) else CompanionColors.RED),
                LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(5) })
            val chips = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, 0) }
            chips.addView(text("${(frac * 100).toInt()}% HP", 11f, CompanionColors.SOFT), LinearLayout.LayoutParams(0, -2, 1f))
            ft.forEach { chips.addView(chip(it, CompanionColors.type(it)), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) }) }
            card.addView(chips)
            // What it's weak to
            types?.let { (names, _) ->
                val weak = names.mapNotNull { a -> hit(a, ft)?.takeIf { it >= 2.0 }?.let { a to it } }
                if (weak.isNotEmpty()) {
                    card.addView(text("Weak to " + weak.joinToString(", ") { (a, m) -> a.replaceFirstChar { it.uppercase() } + if (m >= 4) " ×4" else "" }, 11f, CompanionColors.TEAL_LIGHT).apply { setPadding(0, dp(6), 0, 0) })
                }
            }
            // Your moves against it
            for (m in 0 until moves.length()) {
                val mv = moves.optJSONObject(m) ?: continue
                val r = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6)); background = rounded(Color.argb(255, 0x17, 0x15, 0x1C), 10)
                }
                val type = mv.optString("type")
                r.addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CompanionColors.type(type)) } }, LinearLayout.LayoutParams(dp(8), dp(8)))
                val power = mv.optInt("power", 0)
                r.addView(text(mv.optString("name") + if (power > 1) "  ·  $power" else "", 12f, CompanionColors.TEXT).apply { setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                if (mv.optString("cat") != "status") hit(type, ft)?.let { mult ->
                    val (label, color) = multLabel(mult)
                    r.addView(chip(label, color))
                } else r.addView(text("Status", 11f, CompanionColors.SOFT))
                card.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }
            otherList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        if (types == null) otherList.addView(text("Matchups appear once the game has shared its type chart.", 11f, CompanionColors.SOFT))
    }

    private fun kindName(k: String) = when (k.lowercase()) {
        "land", "grass", "landday", "landnight", "landmorning", "landafternoon", "landevening" -> "Grass" + when { "day" in k.lowercase() -> " (day)"; "night" in k.lowercase() -> " (night)"; "morning" in k.lowercase() -> " (morning)"; "afternoon" in k.lowercase() -> " (afternoon)"; "evening" in k.lowercase() -> " (evening)"; else -> "" }
        "cave", "caveday", "cavenight" -> "Cave"
        "water", "waterday", "waternight" -> "Surfing"
        "oldrod" -> "Old Rod"; "goodrod" -> "Good Rod"; "superrod" -> "Super Rod"
        "rocksmash" -> "Rock Smash"; "headbutthigh", "headbuttlow" -> "Headbutt"
        "bugcontest" -> "Bug Contest"
        else -> k.replace(Regex("([a-z])([A-Z])"), "$1 $2").ifEmpty { "Other" }
    }

    private fun markChip(mark: String): View = when (mark) {
        "caught" -> chip("Caught", Color.rgb(0x11, 0x30, 0x2B), CompanionColors.TEAL_LIGHT)
        "seen" -> chip("Seen", Color.rgb(0x2A, 0x26, 0x31), CompanionColors.SOFT)
        else -> chip("New", CompanionColors.RED)
    }

    private fun buildWild(w: JSONArray?) {
        if (w == null || w.length() == 0) { otherList.addView(text("No wild Pokémon on this map.", 13f, CompanionColors.SOFT)); return }
        for (i in 0 until w.length()) {
            val g = w.optJSONObject(i) ?: continue
            otherList.addView(section(kindName(g.optString("kind"))))
            val card = box()
            val list = g.optJSONArray("list") ?: JSONArray()
            for (j in 0 until list.length()) {
                val e = list.optJSONObject(j) ?: continue
                val lv = if (e.optInt("lo") == e.optInt("hi")) "Lv ${e.optInt("lo")}" else "Lv ${e.optInt("lo")}–${e.optInt("hi")}"
                val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
                r.addView(text(e.optString("name"), 13f, CompanionColors.TEXT, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(text("$lv · ${e.optInt("chance")}%  ", 11f, CompanionColors.SOFT))
                r.addView(markChip(e.optString("mark")))
                card.addView(r)
            }
            otherList.addView(card, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun buildBag(b: JSONArray?) {
        if (b == null || b.length() == 0) { otherList.addView(text("The bag is empty.", 13f, CompanionColors.SOFT)); return }
        for (i in 0 until b.length()) {
            val p = b.optJSONObject(i) ?: continue
            otherList.addView(section(p.optString("name")))
            val card = box()
            val items = p.optJSONArray("items") ?: JSONArray()
            for (j in 0 until items.length()) {
                val it = items.optJSONArray(j) ?: continue
                val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3)) }
                r.addView(text(it.optString(0), 13f, CompanionColors.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(text("×${it.optInt(1)}", 12f, CompanionColors.SOFT))
                card.addView(r)
            }
            otherList.addView(card, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun buildDex(d: JSONObject?) {
        if (d == null) { otherList.addView(text("No Pokédex yet.", 13f, CompanionColors.SOFT)); return }
        val list = runCatching { JSONArray(File(dir, d.optString("list")).readText()) }.getOrNull() ?: JSONArray()
        val total = maxOf(1, list.length())
        val card = box()
        card.addView(text("${d.optInt("owned")} of ${list.length()} caught", 13f, CompanionColors.TEXT, bold = true))
        card.addView(HpBarView(context, d.optInt("owned").toFloat() / total, CompanionColors.TEAL), LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) })
        card.addView(text("${d.optInt("seen")} seen. Pokémon you haven't seen stay hidden, so nothing is spoiled.", 11f, CompanionColors.SOFT).apply { setPadding(0, dp(6), 0, 0) })
        otherList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        val grid = box()
        for (i in 0 until list.length()) {
            val e = list.optJSONArray(i) ?: continue
            val mark = e.optString(2)
            val name = if (e.isNull(1)) "———" else e.optString(1)
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(2)) }
            r.addView(text("%03d".format(e.optInt(0)), 11f, CompanionColors.SOFT), LinearLayout.LayoutParams(dp(34), -2))
            r.addView(text(name, 12f, if (mark == "new") Color.rgb(0x5A, 0x55, 0x66) else CompanionColors.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(when (mark) { "caught" -> CompanionColors.TEAL; "seen" -> CompanionColors.SOFT; else -> Color.TRANSPARENT }) } }, LinearLayout.LayoutParams(dp(7), dp(7)))
            grid.addView(r)
        }
        otherList.addView(grid, LinearLayout.LayoutParams(-1, -2))
    }

    private class HpBarView(ctx: Context, val frac: Float, val color: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            paint.color = Color.argb(255, 0x2A, 0x26, 0x31)
            c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            paint.color = color
            c.drawRoundRect(RectF(0f, 0f, width * frac.coerceIn(0f, 1f), height.toFloat()), r, r, paint)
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
