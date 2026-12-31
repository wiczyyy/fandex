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
    // Dark glass (default) or OLED black, picked in the game's settings.
    var BG: Int = Color.argb(238, 0x17, 0x15, 0x1C)
    var CARD: Int = Color.argb(255, 0x1F, 0x1C, 0x25)
    var LINE: Int = Color.rgb(0x26, 0x23, 0x2D)
    var TEXT: Int = Color.rgb(0xF1, 0xEF, 0xF5)
    var SOFT: Int = Color.rgb(0xA9, 0xA3, 0xB3)
    var TEXT2: Int = Color.rgb(0xC9, 0xC3, 0xD4)
    var DEEP: Int = Color.rgb(0x12, 0x10, 0x16)
    var BASE: Int = Color.rgb(0x1C, 0x1A, 0x26)
    var RAISED: Int = Color.rgb(0x2A, 0x26, 0x31)
    var BAR: Int = Color.rgb(0x1A, 0x18, 0x20)
    var PANEL: Int = Color.rgb(0x17, 0x15, 0x1C)
    var SCREEN: Int = Color.rgb(0x0F, 0x0E, 0x13)
    val RED = Color.rgb(0xC8, 0x24, 0x3A)
    val TEAL = Color.rgb(0x3F, 0xC2, 0xA8)
    val TEAL_LIGHT = Color.rgb(0x8F, 0xE3, 0xD2)

    // Text: the clean app font, or a retro one: the game's own font when it
    // has one (most Essentials games do), otherwise Silkscreen (SIL OFL).
    var font: Typeface? = null
    var fontScale = 1f

    fun configure(ctx: Context, gameDir: File) {
        val prefs = ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE)
        val oled = prefs.getBoolean("companionOled", false)
        if (oled) {
            BG = Color.BLACK; CARD = Color.rgb(0x0D, 0x0D, 0x10); LINE = Color.rgb(0x2C, 0x2C, 0x34)
            TEXT = Color.WHITE; SOFT = Color.rgb(0xBD, 0xB8, 0xC6); TEXT2 = Color.rgb(0xD6, 0xD2, 0xDE)
            DEEP = Color.rgb(0x06, 0x06, 0x08); BASE = Color.rgb(0x0B, 0x0B, 0x0E); RAISED = Color.rgb(0x24, 0x24, 0x2B)
            BAR = Color.rgb(0x0C, 0x0C, 0x0F); PANEL = Color.rgb(0x08, 0x08, 0x0A); SCREEN = Color.BLACK
        } else {
            BG = Color.argb(238, 0x17, 0x15, 0x1C); CARD = Color.argb(255, 0x1F, 0x1C, 0x25); LINE = Color.rgb(0x26, 0x23, 0x2D)
            TEXT = Color.rgb(0xF1, 0xEF, 0xF5); SOFT = Color.rgb(0xA9, 0xA3, 0xB3); TEXT2 = Color.rgb(0xC9, 0xC3, 0xD4)
            DEEP = Color.rgb(0x12, 0x10, 0x16); BASE = Color.rgb(0x1C, 0x1A, 0x26); RAISED = Color.rgb(0x2A, 0x26, 0x31)
            BAR = Color.rgb(0x1A, 0x18, 0x20); PANEL = Color.rgb(0x17, 0x15, 0x1C); SCREEN = Color.rgb(0x0F, 0x0E, 0x13)
        }
        font = null; fontScale = 1f
        if (prefs.getString("companionFont", "clean") == "retro") {
            val files = File(gameDir, "Fonts").listFiles { f -> f.name.lowercase().let { it.endsWith(".ttf") || it.endsWith(".otf") } }?.toList().orEmpty()
            val pick = files.firstOrNull { it.name.lowercase().contains("power green") && !it.name.lowercase().contains("small") && !it.name.lowercase().contains("narrow") }
                ?: files.firstOrNull { Regex("pkmn|pokemon|emerald|power").containsMatchIn(it.name.lowercase()) }
            font = pick?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
            if (font != null) fontScale = 1.25f
            else { font = runCatching { androidx.core.content.res.ResourcesCompat.getFont(ctx, R.font.silkscreen) }.getOrNull(); fontScale = 0.9f }
        }
    }

    private val types = mapOf(
        "normal" to 0x9A9A8A, "fire" to 0xE0643A, "water" to 0x4A8FE0, "electric" to 0xE8C23A,
        "grass" to 0x5DB55A, "ice" to 0x7CCFD8, "fighting" to 0xC0453A, "poison" to 0x9A55B0,
        "ground" to 0xC9A35A, "flying" to 0x8C9EE8, "psychic" to 0xE85C8A, "bug" to 0x9AB83A,
        "rock" to 0xB59E5A, "ghost" to 0x6A5AA0, "dragon" to 0x6A5AE0, "dark" to 0x6A5A50,
        "steel" to 0x9AA0B5, "fairy" to 0xE29AD8,
        // Common fan-made types
        "sound" to 0x3FB5A8, "light" to 0xF2D06B, "cosmic" to 0x5B4FC9, "shadow" to 0x5A3F78,
    )
    fun type(name: String?): Int {
        val k = name?.trim()?.lowercase()
        val v = types[k]
        if (v == null && !k.isNullOrEmpty() && k != "null" && k != "???" && k != "qmarks") {
            // A type the game added itself: a colour of its own, from its name.
            val h = Math.floorMod(k.fold(7) { a, ch -> a * 31 + ch.code }, 360).toFloat()
            return Color.HSVToColor(floatArrayOf(h, 0.55f, 0.85f))
        }
        val c = v ?: 0x6E6878
        return Color.rgb(c shr 16 and 255, c shr 8 and 255, c and 255)
    }
}

@SuppressLint("ViewConstructor")
class CompanionPanel(ctx: Context, private val gameDir: File, private val savesDir: File) : FrameLayout(ctx) {
    // The game script writes here. The engine routes the game's writes into its
    // save folder, so use whichever copy is newest.
    @Volatile private var dir = File(gameDir, "fandex-companion")
    private fun findDir(): File {
        val all = listOf(File(gameDir, "fandex-companion")) +
            GameFolders.writeDirs(savesDir).map { File(it, "fandex-companion").apply { File(this, "icons").mkdirs() } }
        return all.maxByOrNull { File(it, "state.json").lastModified() } ?: dir
    }
    private val ui = Handler(Looper.getMainLooper())
    private var running = false
    private var lastState = ""
    private var lastParty = ""
    private var state: JSONObject? = null
    private var tab = "home"
    // The region map shows everywhere; this switches the Map tab (and Home's
    // small map) to the squares of the room or area you're in, and back.
    // Read aloud is kept per game and starts off in each new game.
    private val speakKey by lazy { "talkSpeak." + gameDir.absolutePath.hashCode() }
    private var showRoom = false
    private val talkSwitch by lazy {
        text("", 12f, CompanionColors.TEXT2, bold = true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = View.GONE
            setOnClickListener {
                val on = !settings.getBoolean(speakKey, false)
                settings.edit().putBoolean(speakKey, on).apply()
                if (on) { talkSpokenAt = File(dir, "talk.jsonl").length(); ensureTts() } else tts?.stop()
                paintTalkSwitch()
            }
        }
    }
    private val roomSwitch by lazy {
        TextView(context).apply {
            textSize = 12f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setTextColor(CompanionColors.TEXT)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.argb(200, 20, 18, 26)); setStroke(dp(1), CompanionColors.LINE) }
            setOnClickListener { showRoom = !showRoom; render() }
        }
    }
    private var bagPocket = 0
    private val strip = TextView(ctx)
    private val stripRight = TextView(ctx)
    // A small battery next to the time: outline, level and percent.
    private val battIcon = BatteryIcon(ctx)
    private val battText = TextView(ctx)
    private var open = -1
    private val icons = HashMap<String, Bitmap?>()

    private val mapView = MapView(ctx)
    private val regionView = RegionView(ctx)
    private val partyList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val partyScroll = ScrollView(ctx).apply { addView(partyList); isVerticalScrollBarEnabled = false; isFillViewport = true }
    // Battle, Wild, Bag and Dex share one scrolling list, rebuilt when its data changes.
    private val otherList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val otherScroll = ScrollView(ctx).apply { addView(otherList); isVerticalScrollBarEnabled = false; isFillViewport = true }
    // Touch battle: Bag, Pokémon and Run stay pinned under the moves, always in view.
    private val battleBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
    // Back buttons and switches that belong to a page stay here, above the part
    // that scrolls, so they never slide out of view (one for the party, one for
    // the tabs that share the other list).
    private val partyPin = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private val otherPin = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    // The bag's pocket list: it follows the scrolling, for the same reason.
    private var bagRail: View? = null
    private lateinit var headBox: LinearLayout
    private var otherKey = ""
    private var types: Pair<List<String>, List<List<Double>>>? = null
    private var inBattle = false
    private var tabBeforeBattle: String? = null
    private val place = text("", 15f, CompanionColors.TEXT, bold = true)
    private val sub = text("", 12f, CompanionColors.SOFT)
    private val tabViews = HashMap<String, View>()
    private val empty = text("Load your save to see your party and map.", 13f, CompanionColors.SOFT).apply { gravity = Gravity.CENTER }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s; textSize = size * CompanionColors.fontScale; setTextColor(color)
        val f = CompanionColors.font
        typeface = if (f != null) f else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun rounded(color: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(r).toFloat(); setColor(color)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private val tabIcons = mapOf("home" to R.drawable.tab_home, "party" to R.drawable.tab_party, "battle" to R.drawable.tab_battle,
        "map" to R.drawable.tab_map, "wild" to R.drawable.tab_wild, "bag" to R.drawable.tab_bag, "dex" to R.drawable.tab_dex,
        "talk" to R.drawable.tab_talk, "more" to R.drawable.tab_more, "boxes" to R.drawable.tab_boxes,
        "journal" to R.drawable.tab_journal, "team" to R.drawable.tab_team)
    private val tabNames = mapOf("home" to "Home", "party" to "Party", "battle" to "Battle", "map" to "Map", "wild" to "Wild", "bag" to "Bag", "dex" to "Dex",
        "talk" to "Talk", "more" to "More", "boxes" to "Boxes", "journal" to "Journal", "team" to "Team")

    // The bar: the player's six favourite tabs, then More (every feature, and
    // where they choose the six). Battle joins after Map during battles.
    private val settings = ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE)
    private val allTabs = listOf("home", "party", "map", "talk", "bag", "wild", "dex", "boxes", "journal", "team")
    private val comingTabs = setOf("boxes", "journal", "team") // shown on More, not built yet
    private val defaultTabs = listOf("home", "party", "map", "talk", "bag", "wild")
    private fun pinned(): List<String> =
        settings.getString("companionTabs", null)?.split(",")?.filter { it in allTabs && it !in comingTabs }?.distinct()?.take(6)
            ?.takeIf { it.isNotEmpty() } ?: defaultTabs
    private fun dmgPreview() = settings.getBoolean("dmgPreview", true)
    private fun setPinned(list: List<String>) = settings.edit().putString("companionTabs", list.joinToString(",")).apply()
    private var editingBar = false
    // Tabs drawn in the shared scrolling list
    private val listTabs = setOf("home", "battle", "wild", "bag", "dex", "talk", "more", "boxes", "journal", "team")
    private val tabBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

    init {
        background = rounded(CompanionColors.BG, 18, CompanionColors.LINE)
        isClickable = true // touches on the panel don't reach the game's buttons
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        // Status strip: where you are, money and the time
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), dp(6)) }
        strip.apply { textSize = 12f; setTextColor(CompanionColors.TEXT2); typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        stripRight.apply { textSize = 12f; setTextColor(CompanionColors.TEXT2) }
        top.addView(strip, LinearLayout.LayoutParams(0, -2, 1f)); top.addView(stripRight)
        battText.apply { textSize = 12f; setTextColor(CompanionColors.TEXT2) }
        top.addView(battIcon, LinearLayout.LayoutParams(dp(19), dp(10)).apply { leftMargin = dp(10); rightMargin = dp(4) })
        top.addView(battText)
        col.addView(top)
        col.addView(View(context).apply { setBackgroundColor(CompanionColors.LINE) }, LinearLayout.LayoutParams(-1, dp(1)))
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(6)) }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        words.addView(place); words.addView(sub)
        head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        // Talk: the Read aloud switch stays up here, always in reach.
        head.addView(talkSwitch, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        headBox = head
        col.addView(head)
        col.addView(partyPin); col.addView(otherPin)
        otherScroll.setOnScrollChangeListener { _, _, _, _, _ -> followRail() }
        val body = FrameLayout(context)
        body.addView(mapView, LayoutParams(-1, -1))
        body.addView(regionView, LayoutParams(-1, -1))
        body.addView(roomSwitch, LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) })
        body.addView(partyScroll, LayoutParams(-1, -1))
        body.addView(otherScroll, LayoutParams(-1, -1))
        body.addView(empty, LayoutParams(-1, -1))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(battleBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        col.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        addView(col, LayoutParams(-1, -1))
        buildTabs()
        showTab("home")
    }

    // The tab bar along the bottom: drawn icons, and the open tab widens into
    // a red pill with its name. Battle only shows while a battle is on.
    private fun buildTabs() {
        tabBar.removeAllViews(); tabViews.clear()
        // Glass, like the party cards
        tabBar.background = TypeMarks.withMark(rounded(CompanionColors.BAR, 14), null, 0, dp(14).toFloat())
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4))
        tabBar.gravity = Gravity.CENTER_VERTICAL
        val ids = pinned().toMutableList()
        if (inBattle) { val m = ids.indexOf("map"); ids.add(if (m >= 0) m + 1 else minOf(2, ids.size), "battle") }
        ids += "more"
        // A tab opened from More (not on the bar) lights up More.
        val lit = if (tab in ids) tab else "more"
        for (id in ids) {
            val on = id == lit
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                if (on) background = TypeMarks.withMark(GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat(); setColor(Color.argb(200, 0x5A, 0x1C, 0x2A)); setStroke(dp(1), Color.rgb(0xE8, 0x46, 0x5F))
                }, null, 0, dp(11).toFloat())
                contentDescription = tabNames[id]
                setOnClickListener { if (id == "more") editingBar = false; showTab(id) }
            }
            cell.addView(ImageView(context).apply {
                setImageResource(tabIcons[id]!!)
                setColorFilter(if (on) Color.rgb(0xFF, 0x82, 0x94) else Color.rgb(0x8A, 0x84, 0x96))
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            if (on) cell.addView(text(tabNames[if (id == "more" && tab != "more") tab else id] ?: "", 12f, Color.WHITE, bold = true).apply { setPadding(dp(5), 0, 0, 0); maxLines = 1 })
            tabBar.addView(cell, LinearLayout.LayoutParams(if (on) -2 else 0, -2, if (on) 0f else 1f).apply { marginStart = dp(1); marginEnd = dp(1) })
        }
    }

    private fun showTab(id: String) {
        // Tapping Party again while one Pokémon is open goes back to the whole party.
        if (id == "party" && tab == "party" && open >= 0) closePokemon()
        tab = id
        buildTabs()
        render()
        tellGameTab()
    }

    // Tells the game script which tab is open, so it only prepares what's
    // being looked at (making every part all the time stuttered slow games).
    private fun tellGameTab() {
        val now = tab
        Thread {
            val dirs = listOf(File(gameDir, "fandex-companion")) + GameFolders.writeDirs(savesDir).map { File(it, "fandex-companion") }
            dirs.forEach { d -> runCatching { d.mkdirs(); File(d, "view.json").writeText("{\"tab\":\"$now\"}") } }
        }.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        tellGameTab()
        Thread({
            var n = 0
            while (running) {
                if (n++ % 8 == 0) dir = findDir()
                val s = runCatching { File(dir, "state.json").readText() }.getOrNull()
                if (s != null && s != lastState) {
                    lastState = s
                    val j = runCatching { JSONObject(s) }.getOrNull()
                    if (j != null) {
                        val grid = loadGrid(j.optJSONObject("map"))
                        val party = j.optJSONArray("party") ?: JSONArray()
                        for (i in 0 until party.length()) {
                            iconFor(party.optJSONObject(i)?.optJSONObject("icon"))
                            iconFor(party.optJSONObject(i)?.optJSONObject("sprite"))
                        }
                        j.optJSONObject("battle")?.optJSONArray("foes")?.let { fs ->
                            for (k in 0 until fs.length()) iconFor(fs.optJSONObject(k)?.optJSONObject("sprite"))
                        }
                        val bag = j.optJSONArray("bag") ?: JSONArray()
                        for (i in 0 until bag.length()) bag.optJSONObject(i)?.optJSONArray("items")?.let { items ->
                            for (k in 0 until items.length()) iconFor(items.optJSONArray(k)?.optJSONObject(2))
                        }
                        // Wild list pictures: (kind, list of Pokémon) groups
                        val wild = j.optJSONArray("wild") ?: JSONArray()
                        for (g in 0 until wild.length()) wild.optJSONObject(g)?.optJSONArray("list")?.let { l ->
                            for (k in 0 until l.length()) iconFor(l.optJSONObject(k)?.optJSONObject("icon"))
                        }
                        val region = j.optJSONObject("map")?.optJSONObject("region")
                        val pic = iconFor(region?.optJSONObject("picture"))
                        val pts = loadPoints(region?.optString("points"))
                        ui.post { state = j; mapView.set(j.optJSONObject("map"), grid); regionView.set(region, pic); regionView.points = pts; render() }
                    }
                }
                // New dialogue lines
                val tl = runCatching { File(dir, "talk.jsonl").length() }.getOrDefault(0L)
                if (tl != talkLen) {
                    val grew = tl > talkLen && talkLen > 0
                    talkLen = tl
                    ui.post { if (grew) speakNew(); if (tab == "talk") render() }
                }
                Thread.sleep(250)
            }
        }, "fandex-companion").apply { isDaemon = true }.start()
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private var pointsName = ""
    private var points: List<RegionView.Place> = emptyList()
    private fun loadPoints(name: String?): List<RegionView.Place> {
        if (name.isNullOrEmpty() || name == "null") return points
        if (name != pointsName) runCatching {
            val a = JSONArray(File(dir, name).readText())
            points = (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { RegionView.Place(it.optInt(0), it.optInt(1), it.optString(2), it.optString(3)) } }
            pointsName = name
        }
        return points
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
                if (icon?.optBoolean("whole") == true) full else {
                    val side = minOf(full.width, full.height)
                    Bitmap.createBitmap(full, 0, 0, side, side)
                }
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

    private fun iconsReady() = synchronized(icons) { icons.values.count { it != null } }

    private fun cachedIcon(icon: JSONObject?): Bitmap? {
        val key = icon?.optString("file")?.takeIf { it.isNotEmpty() }?.let { "f:$it" }
            ?: icon?.optString("raw")?.takeIf { it.isNotEmpty() }?.let { "r:$it" } ?: return null
        return synchronized(icons) { icons[key] }
    }

    private fun render() {
        val s = state
        empty.visibility = if (s == null) View.VISIBLE else View.GONE
        // The region's own Town Map when the game has one; the drawn map otherwise.
        val hasRegion = regionView.ready && !showRoom
        mapView.visibility = if (s != null && tab == "map" && !hasRegion) View.VISIBLE else View.GONE
        regionView.visibility = if (s != null && tab == "map" && hasRegion) View.VISIBLE else View.GONE
        roomSwitch.visibility = if (s != null && tab == "map" && regionView.ready) View.VISIBLE else View.GONE
        talkSwitch.visibility = if (s != null && tab == "talk") View.VISIBLE else View.GONE
        roomSwitch.text = if (showRoom) "Region map" else "This area"
        roomSwitch.bringToFront()
        partyScroll.visibility = if (s != null && tab == "party") View.VISIBLE else View.GONE
        otherScroll.visibility = if (s != null && tab in listTabs) View.VISIBLE else View.GONE
        partyPin.visibility = if (s != null && tab == "party" && open >= 0 && partyPin.childCount > 0) View.VISIBLE else View.GONE
        otherPin.visibility = if (s != null && (tab == "battle" || tab == "more")) View.VISIBLE else View.GONE
        val battleMoves = s != null && tab == "battle" && s.optJSONObject("battle") != null && battleView == "moves"
        battleBar.visibility = if (battleMoves) View.VISIBLE else View.GONE
        if (s == null || s.optJSONObject("battle") == null) battleFoeMax = 0
        // In a battle the screen title isn't needed: more room for the moves.
        headBox.visibility = if (s != null && (tab == "home" || tab == "party" && open >= 0 || tab == "battle" && s.optJSONObject("battle") != null)) View.GONE else View.VISIBLE
        if (s == null) { place.text = ""; sub.text = ""; return }
        val tr = s.optJSONObject("trainer")
        strip.text = s.optJSONObject("map")?.optString("name")?.ifEmpty { null } ?: "FanDex"
        val money = if (tr != null && tr.has("money") && !tr.isNull("money")) "₽" + "%,d".format(tr.optLong("money")) + " · " else ""
        stripRight.text = money + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date())
        runCatching {
            val bi = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val lvl = bi?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bi?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
            val st = bi?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (lvl >= 0 && scale > 0) lvl * 100 / scale else -1
            battIcon.set(pct, st == android.os.BatteryManager.BATTERY_STATUS_CHARGING || st == android.os.BatteryManager.BATTERY_STATUS_FULL)
            battText.text = if (pct >= 0) "$pct%" else ""
            battIcon.visibility = if (pct >= 0) View.VISIBLE else View.GONE
        }
        // Same retro font as the rest of the companion when one is chosen.
        val f = CompanionColors.font
        for (v in listOf(strip, stripRight, battText)) {
            v.typeface = f ?: if (v === strip) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            v.textSize = 12f * (if (f != null) CompanionColors.fontScale else 1f)
        }
        // Battles: the Battle tab appears and opens when one starts, and goes when it ends.
        val battleNow = s.optJSONObject("battle") != null
        if (battleNow != inBattle) {
            inBattle = battleNow
            buildTabs()
            if (battleNow) { battleView = "moves"; picking = false; swapOpen = -1 }
            if (battleNow && tab != "battle") { tabBeforeBattle = tab; showTab("battle"); return }
            if (!battleNow) { val back = tabBeforeBattle ?: "home"; tabBeforeBattle = null; showTab(if (tab == "battle") back else tab); return }
        }
        // The game's party screen opened in a battle: show who is best to send
        // in. When it closes, back to the moves.
        val pickNow = s.optJSONObject("battle")?.optBoolean("picking") == true
        if (pickNow != picking) {
            picking = pickNow
            if (pickNow) swapOpen = -1
            if (pickNow || battleView == "swap") {
                battleView = if (pickNow) "swap" else "moves"
                otherKey = ""
                otherScroll.scrollTo(0, 0)
                showTab("battle"); return
            }
        }
        if (tab in listTabs) { renderOther(s); return }
        val map = s.optJSONObject("map")
        val trainer = s.optJSONObject("trainer")
        if (tab == "map") {
            place.text = map?.optString("name")?.ifEmpty { null } ?: "Unknown place"
            val rn = map?.optJSONObject("region")?.optString("name")?.takeIf { it.isNotEmpty() && it != "null" }
            sub.text = if (map == null) "" else if (regionView.ready && !showRoom) listOfNotNull(rn, "tap a place · double-tap to zoom").joinToString(" · ") else "X ${map.optInt("x")} · Y ${map.optInt("y")} · tap the map to zoom"
        } else {
            val party = s.optJSONArray("party") ?: JSONArray()
            place.text = trainer?.optString("name")?.ifEmpty { null }?.let { "$it's party" } ?: "Party"
            val bits = mutableListOf("${party.length()} of 6")
            if (trainer?.has("badges") == true && !trainer.isNull("badges")) bits += "${trainer.optInt("badges")} badges"
            sub.text = bits.joinToString(" · ")
            val ps = party.toString() + iconsReady()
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
        background = TypeMarks.withMark(rounded(CompanionColors.CARD, 14, CompanionColors.LINE), null, 0, dp(14).toFloat())
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun rowOf(vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun renderOther(s: JSONObject) {
        loadTypes()
        val data = when (tab) {
            "home" -> listOf(s.optJSONArray("party"), s.optJSONObject("map")?.optString("name"), s.optJSONObject("dex"), s.optJSONArray("wild"), showRoom, regionView.ready).joinToString("|")
            "battle" -> (s.optJSONObject("battle")?.toString() ?: "") + dmgPreview() + (if (battleView == "swap") s.optJSONArray("party")?.toString() else "")
            "wild" -> (s.optJSONArray("wild")?.toString() ?: "") + s.optJSONObject("map")?.optString("name")
            "bag" -> s.optJSONArray("bag")?.toString() ?: ""
            "talk" -> "$talkLen:${settings.getBoolean(speakKey, false)}"
            "more" -> pinned().joinToString(",") + editingBar
            "dex" -> (s.optJSONObject("dex")?.toString() ?: "") + (dexOpen?.let { "|$it|" + File(dir, "where.json").lastModified() } ?: "")
            else -> tab
        }
        when (tab) {
            "home" -> { place.text = s.optJSONObject("trainer")?.optString("name")?.ifEmpty { null }?.let { "Welcome back, $it" } ?: "Home"; sub.text = "Tap a card to open it" }
            "battle" -> { place.text = if (s.optJSONObject("battle")?.optBoolean("wild") == true) "Wild battle" else if (s.has("battle") && !s.isNull("battle")) "Trainer battle" else "Battle"; sub.text = if (s.isNull("battle") || !s.has("battle")) "" else "Your moves against each foe" }
            "wild" -> { place.text = "Wild Pokémon"; sub.text = s.optJSONObject("map")?.optString("name") ?: "" }
            "bag" -> { place.text = "Bag"; sub.text = "" }
            "talk" -> { place.text = "What they said"; sub.text = "Everything the game showed · newest at the bottom" }
            "more" -> { place.text = "Everything"; sub.text = if (editingBar) "Tap to put a tab on your bar or take it off (six at most)" else "Tap to open · Edit bar to choose your six" }
            "boxes", "journal", "team" -> { place.text = tabNames[tab] ?: ""; sub.text = "Coming soon" }
            "dex" -> { val d = s.optJSONObject("dex"); place.text = "Pokédex"; sub.text = if (d != null) "${d.optInt("owned")} caught · ${d.optInt("seen")} seen" else "" }
        }
        val key = tab + data + (if (tab == "bag" || tab == "wild" || tab == "home" || tab == "battle") iconsReady() else 0) + bagPocket
        if (key == otherKey) return
        otherKey = key
        otherList.removeAllViews()
        otherPin.removeAllViews()
        bagRail = null
        when (tab) {
            "home" -> buildHome(s)
            "battle" -> buildBattle(s.optJSONObject("battle"))
            "wild" -> buildWild(s.optJSONArray("wild"))
            "bag" -> buildBag(s.optJSONArray("bag"))
            "dex" -> buildDex(s.optJSONObject("dex"))
            "talk" -> buildTalk()
            "more" -> buildMore()
            else -> otherList.addView(text("This feature is coming in a later version of FanDex.", 13f, CompanionColors.SOFT))
        }
    }

    // Keeps the bag's pockets in view while the items scroll beside them (when
    // the pockets are taller than the screen they scroll along until their end).
    private fun followRail() {
        val rail = bagRail ?: return
        val row = rail.parent as? View ?: return
        val over = maxOf(0, rail.height - otherScroll.height)
        rail.translationY = (otherScroll.scrollY - over).coerceIn(0, maxOf(0, row.height - rail.height)).toFloat()
    }

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }

    // ---- Talk: the dialogue log ----
    @Volatile private var talkLen = 0L
    private var talkSeen = -1 // lines the player has already seen (new ones get a teal outline)
    private var talkSpoken = -1
    private var tts: android.speech.tts.TextToSpeech? = null
    private fun paintTalkSwitch() {
        val speak = settings.getBoolean(speakKey, false)
        talkSwitch.text = if (speak) "🔈  Reading aloud" else "🔈  Read aloud: off"
        talkSwitch.setTextColor(if (speak) CompanionColors.TEAL_LIGHT else CompanionColors.TEXT2)
        talkSwitch.background = TypeMarks.withMark(rounded(if (speak) Color.argb(60, 0x3F, 0xC8, 0xA8) else CompanionColors.CARD, 14,
            if (speak) CompanionColors.TEAL else CompanionColors.LINE), null, 0, dp(14).toFloat())
    }

    private data class Line(val text: String, val who: String?, val place: String, val sys: Boolean)

    private fun talkLines(): List<Line> = runCatching {
        val f = File(dir, "talk.jsonl")
        if (!f.isFile) return@runCatching emptyList()
        var lines = f.readLines()
        // Keep the file small: the newest 800 lines once it passes 1500.
        if (lines.size > 1500) { lines = lines.takeLast(800); f.writeText(lines.joinToString("\n", postfix = "\n")) }
        lines.takeLast(300).mapNotNull { l ->
            runCatching {
                val j = JSONObject(l)
                Line(j.optString("t"), j.optString("w").takeIf { it.isNotEmpty() && it != "null" }, j.optString("p"), j.optString("k") == "sys")
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun buildTalk() {
        val lines = talkLines()
        paintTalkSwitch()
        if (lines.isEmpty()) {
            otherList.addView(text("Nothing yet. What characters say in the game shows up here, so you can read back anything you skipped past.", 13f, CompanionColors.SOFT))
            return
        }
        if (talkSeen < 0 || talkSeen > lines.size) talkSeen = lines.size
        var lastPlace: String? = null
        lines.forEachIndexed { i, l ->
            if (l.place.isNotEmpty() && l.place != lastPlace) {
                lastPlace = l.place
                otherList.addView(text(l.place, 11f, CompanionColors.SOFT, bold = true).apply { setPadding(dp(2), dp(8), 0, dp(4)) })
            }
            val fresh = i >= talkSeen
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(11), dp(8), dp(11), dp(9))
                val fill = if (l.sys) Color.argb(200, 0x15, 0x2B, 0x26) else CompanionColors.CARD
                background = TypeMarks.withMark(rounded(fill, 14, if (fresh) CompanionColors.TEAL else CompanionColors.LINE), null, 0, dp(14).toFloat())
                setOnClickListener {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("FanDex", (l.who?.let { "$it: " } ?: "") + l.text))
                    android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            l.who?.let { card.addView(text(it, 11f, CompanionColors.TEAL_LIGHT, bold = true).apply { setPadding(0, 0, 0, dp(2)) }) }
            card.addView(text(l.text, 13f, if (l.sys) Color.rgb(0xB4, 0xE6, 0xD2) else CompanionColors.TEXT))
            otherList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        otherList.addView(text("Scroll up for earlier · tap a line to copy it", 11f, CompanionColors.SOFT).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(6)) }, LinearLayout.LayoutParams(-1, -2))
        talkSeen = lines.size
        otherScroll.post { otherScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // Lines that arrive while the voice is still starting are spoken once it's ready.
    private var ttsReady = false
    private val ttsWaiting = mutableListOf<Pair<String, String>>()
    private fun say(text: String, id: String) {
        if (ttsReady) tts?.speak(text, android.speech.tts.TextToSpeech.QUEUE_ADD, null, id) else ttsWaiting += text to id
    }

    private fun ensureTts() {
        if (tts != null) return
        // A voice installed while FanDex is open may not be the device's
        // default yet: use Google's by name when it's there.
        val google = runCatching { context.packageManager.getPackageInfo("com.google.android.tts", 0); "com.google.android.tts" }.getOrNull()
        tts = android.speech.tts.TextToSpeech(context.applicationContext, { status ->
            ui.post {
                val engine = tts
                val ok = status == android.speech.tts.TextToSpeech.SUCCESS && engine != null
                if (!ok) {
                    // Some handhelds ship without a voice: say so once, and
                    // open the place to get one.
                    runCatching { engine?.shutdown() }
                    tts = null; ttsReady = false; ttsWaiting.clear()
                    settings.edit().putBoolean(speakKey, false).apply()
                    android.widget.Toast.makeText(context, "This device has no text-to-speech voice. Install \"Speech Services by Google\", then come back and turn Read aloud on again. No need to restart.", android.widget.Toast.LENGTH_LONG).show()
                    runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("market://details?id=com.google.android.tts")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        runCatching { context.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                    otherKey = ""; render()
                    return@post
                }
                ttsReady = true
                for ((t, id) in ttsWaiting) engine.speak(t, android.speech.tts.TextToSpeech.QUEUE_ADD, null, id)
                ttsWaiting.clear()
            }
        }, google).apply {
            setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) { ui.post { duck?.invoke(true) } }
                override fun onDone(id: String?) { ui.postDelayed({ if (tts?.isSpeaking != true) duck?.invoke(false) }, 250) }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { ui.post { duck?.invoke(false) } }
            })
        }
    }

    // Read the new lines aloud (when switched on).
    // Reads what the game added to talk.jsonl since last time, by position in
    // the file: counting lines stopped working once a long game passed the
    // 300 lines the Talk tab shows (Desolation).
    private var talkSpokenAt = -1L
    private fun speakNew() {
        if (!settings.getBoolean(speakKey, false)) return
        val f = File(dir, "talk.jsonl")
        val len = f.length()
        if (talkSpokenAt < 0 || len < talkSpokenAt) { talkSpokenAt = len; return }
        if (len == talkSpokenAt) return
        val fresh = runCatching {
            java.io.RandomAccessFile(f, "r").use { r ->
                r.seek(talkSpokenAt)
                val b = ByteArray((len - talkSpokenAt).toInt().coerceAtMost(64 * 1024))
                r.readFully(b); String(b, Charsets.UTF_8)
            }
        }.getOrDefault("")
        talkSpokenAt = len
        ensureTts()
        fresh.split('\n').filter { it.isNotBlank() }.forEachIndexed { k, l ->
            runCatching {
                val j = JSONObject(l)
                val who = j.optString("w").takeIf { it.isNotEmpty() && it != "null" }
                say((who?.let { "$it says: " } ?: "") + j.optString("t"), "talk-$len-$k")
            }
        }
    }

    // ---- More: every feature, and the bar's six ----
    private fun buildMore() {
        val bar = pinned()
        otherPin.addView(text(if (editingBar) "Done" else "Edit bar", 12f, Color.WHITE, bold = true).apply {
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = TypeMarks.withMark(GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(Color.argb(200, 0x5A, 0x1C, 0x2A)); setStroke(dp(1), Color.rgb(0xE8, 0x46, 0x5F))
            }, null, 0, dp(14).toFloat())
            setOnClickListener { editingBar = !editingBar; buildTabs(); render() }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = dp(8) })
        var row: LinearLayout? = null
        allTabs.forEachIndexed { i, id ->
            if (i % 3 == 0) {
                row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                otherList.addView(row, LinearLayout.LayoutParams(-1, dp(92)).apply { bottomMargin = dp(6) })
            }
            val on = id in bar
            val coming = id in comingTabs
            val t = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = TypeMarks.withMark(rounded(CompanionColors.CARD, 14, if (on) CompanionColors.TEAL else CompanionColors.LINE), null, 0, dp(14).toFloat())
                alpha = if (coming) 0.6f else 1f
                setOnClickListener {
                    when {
                        coming -> android.widget.Toast.makeText(context, "${tabNames[id]} is coming in a later version", android.widget.Toast.LENGTH_SHORT).show()
                        editingBar && on && bar.size <= 1 -> {}
                        editingBar && on -> { setPinned(bar - id); buildTabs(); render() }
                        editingBar && bar.size >= 6 -> android.widget.Toast.makeText(context, "Your bar holds six. Take one off first.", android.widget.Toast.LENGTH_SHORT).show()
                        editingBar -> { setPinned(bar + id); buildTabs(); render() }
                        else -> showTab(id)
                    }
                }
            }
            val top = FrameLayout(context)
            top.addView(ImageView(context).apply { setImageResource(tabIcons[id]!!); setColorFilter(Color.rgb(0xC8, 0xC2, 0xD4)) }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            t.addView(top, LinearLayout.LayoutParams(-1, dp(32)))
            t.addView(text(tabNames[id] ?: id, 12f, CompanionColors.TEXT, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
            t.addView(text(when { coming -> "coming"; on -> "★ on your bar"; editingBar -> "tap to add"; else -> "" }, 9f, if (on) CompanionColors.TEAL_LIGHT else CompanionColors.SOFT).apply { gravity = Gravity.CENTER })
            row!!.addView(t, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        }
        // Fill the last row so tiles keep their size
        val left = (3 - allTabs.size % 3) % 3
        repeat(left) { row!!.addView(View(context), LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(3); marginEnd = dp(3) }) }
    }

    // ---- Touch battle: Moves | Info ----
    private var battleView = "moves"
    // Which foe the Info page shows in a double battle (the card you tapped).
    private var infoFoe = 0
    // Most foe cards seen in this battle, so the move buttons keep their size after a foe faints.
    private var battleFoeMax = 0

    private fun buildBattle(b: JSONObject?) {
        if (b == null) { otherList.addView(text("No battle right now. This tab opens by itself when one starts.", 13f, CompanionColors.SOFT)); return }
        // The switch between the touch buttons and the foe's details
        val sw = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(CompanionColors.DEEP, 11)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        for ((id, label) in listOf("moves" to "Moves", "swap" to "Switch", "info" to "Info")) {
            val on = battleView == id
            sw.addView(text(label, 13f, if (on) Color.WHITE else CompanionColors.SOFT, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6))
                background = if (on) rounded(CompanionColors.RAISED, 9) else null
                setOnClickListener { battleView = id; otherKey = ""; render() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        otherPin.addView(sw, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        when (battleView) { "moves" -> buildBattleMoves(b); "swap" -> buildSwap(b); else -> buildBattleInfo(b) }
    }

    // Touch battle goes to the game as a key press (F13 + a number-pad key: letters
    // are games' own shortcuts, and Q is often the speed-up key), set by the
    // game screen; the note file is only a fallback.
    var touch: ((Int) -> Unit)? = null
    // Saves the game now (the same as Save now in the game menu), set by the game screen.
    var saveNow: (() -> Unit)? = null
    // Turns the game's sound down while a line is read aloud, and back up after.
    var duck: ((Boolean) -> Unit)? = null

    private fun sendBattle(act: String, index: Int = 0) {
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        val key = when (act) {
            "move" -> listOf(257, 259, 261, 263).getOrNull(index) // number pad 1 3 5 7
            "bag" -> 265; "party" -> 267; "run" -> 268             // number pad 9 / *
            else -> null
        }
        touch?.let { t -> if (key != null) { t(key); return } }
        Thread {
            runCatching {
                val tmp = File(dir, "cmd.json.tmp")
                tmp.writeText(JSONObject().put("act", act).put("index", index).put("at", System.currentTimeMillis()).toString())
                tmp.renameTo(File(dir, "cmd.json"))
                android.util.Log.i("FanDex", "Touch battle: $act $index -> " + dir.absolutePath.substringAfter("files/"))
            }
        }.start()
    }

    private fun buildBattleMoves(b: JSONObject) {
        val foes = b.optJSONArray("foes") ?: JSONArray()
        val first = foes.optJSONObject(0)
        val ft = strings(first?.optJSONArray("types"))
        // Two foes (a double battle): the cards sit side by side, so the move
        // buttons below stay on screen without scrolling. One foe keeps the long card.
        battleFoeMax = maxOf(battleFoeMax, foes.length())
        val sideBySide = battleFoeMax >= 2
        val foeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (f in 0 until foes.length()) {
            val foe = foes.optJSONObject(f) ?: continue
            val t = strings(foe.optJSONArray("types"))
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = tint(t.firstOrNull(), t.getOrNull(1)); setPadding(dp(7), dp(7), dp(if (sideBySide) 7 else 9), dp(7))
                setOnClickListener { infoFoe = f; battleView = "info"; otherKey = ""; render() }
            }
            val pic = if (sideBySide) 68 else 88
            card.addView(monView(foe.optJSONObject("sprite"), pic), LinearLayout.LayoutParams(dp(pic), dp(pic)).apply { marginEnd = dp(if (sideBySide) 6 else 8) })
            val side = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            head.addView(text(foe.optString("name"), 14f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(text("Lv ${foe.optInt("level")}", 12f, CompanionColors.TEXT2))
            side.addView(head)
            val fr = foe.optInt("hp").toFloat() / maxOf(1, foe.optInt("max"))
            side.addView(HpBarView(context, fr, hpColor(fr)), LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(4) })
            // Who probably moves first: both Speeds are known, but priority
            // moves, abilities, items and ties can change it, hence "probably".
            val mySpd = b.optJSONObject("mine")?.optInt("spd", 0) ?: 0
            val foeSpd = foe.optInt("spd", 0)
            val order = if (f == 0 && dmgPreview() && mySpd > 0 && foeSpd > 0 && mySpd != foeSpd)
                (if (sideBySide) (if (mySpd > foeSpd) "You first" else "They first")
                 else (if (mySpd > foeSpd) "You'll probably move first" else "They'll probably move first")) else null
            side.addView(text(if (order != null) "$order  ·  info ›" else "Tap for info  ›", 11f,
                if (order != null && mySpd > foeSpd) CompanionColors.TEAL_LIGHT else CompanionColors.TEXT2).apply {
                    setPadding(0, dp(4), 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            card.addView(side, LinearLayout.LayoutParams(0, -2, 1f))
            if (sideBySide) foeRow.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply { if (f == 0) marginEnd = dp(3) else marginStart = dp(3) })
            else otherList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        if (sideBySide) {
            // A foe that fainted leaves its half empty, so the other card keeps its size.
            for (gap in foes.length() until 2) foeRow.addView(View(context), LinearLayout.LayoutParams(0, dp(82), 1f))
            otherList.addView(foeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        // Your moves: glass buttons in the move's type colour; tap to use
        val moves = b.optJSONObject("mine")?.optJSONArray("moves") ?: JSONArray()
        // Always four places (two rows of two), so the buttons are the same
        // size with one move or four.
        var i = 0
        while (i < 4) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0..1) {
                val mv = moves.optJSONObject(i + k)
                val lp = LinearLayout.LayoutParams(0, -1, 1f).apply { if (k == 0) marginEnd = dp(3) else marginStart = dp(3) }
                if (mv == null) { row.addView(emptySlot(), lp); continue }
                row.addView(moveButton(mv, i + k, ft, first, (0 until foes.length()).mapNotNull { foes.optJSONObject(it) }), lp)
            }
            otherList.addView(row, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(6); height = 0 }.also { row.minimumHeight = dp(64) })
            i += 2
        }
        // Bag, Pokémon and Run in one bar, pinned under the list so it's always in view
        val bar = battleBar.apply {
            removeAllViews()
            background = TypeMarks.withMark(rounded(CompanionColors.BAR, 12, CompanionColors.LINE), null, 0, dp(12).toFloat())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for ((act, label, icon) in listOf(Triple("bag", "Bag", R.drawable.tab_bag), Triple("party", "Pokémon", R.drawable.tab_party), Triple("run", "Run", R.drawable.act_run))) {
            val col = if (act == "run") Color.rgb(0xFF, 0x8A, 0x9A) else CompanionColors.TEXT2
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                setPadding(0, dp(15), 0, dp(15))
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, rounded(Color.WHITE, 9))
                setOnClickListener { sendBattle(act) }
            }
            cell.addView(ImageView(context).apply { setImageResource(icon); setColorFilter(col) }, LinearLayout.LayoutParams(dp(22), dp(22)))
            cell.addView(text(label, 15f, col, bold = true).apply { setPadding(dp(7), 0, 0, 0) })
            bar.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun moveButton(mv: JSONObject, index: Int, foeTypes: List<String>, foe: JSONObject? = null, allFoes: List<JSONObject> = emptyList()): View {
        // Two foes (a double battle): the matchup and damage are shown for each one.
        val twin = allFoes.size >= 2
        val type = mv.optString("type")
        val c = CompanionColors.type(type)
        val box = FrameLayout(context).apply {
            background = TypeMarks.withMark(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.argb(120, Color.red(c), Color.green(c), Color.blue(c)), Color.argb(150, 0x1F, 0x1C, 0x25))).apply {
                cornerRadius = dp(13).toFloat(); setStroke(dp(1), Color.argb(130, Color.red(c), Color.green(c), Color.blue(c)))
            }, type, c, dp(13).toFloat())
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), null, rounded(Color.WHITE, 13))
            setPadding(dp(10), dp(if (twin) 7 else 9), dp(10), dp(if (twin) 7 else 9))
            setOnClickListener { sendBattle("move", index) }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(mv.optString("name"), 14f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, if (twin) 0 else dp(34), 0) })
        val cat = when (mv.optString("cat")) { "physical" -> "Physical"; "special" -> "Special"; "status" -> "Status"; else -> "" }
        val power = mv.optInt("power", 0)
        val line1 = listOfNotNull(type.takeIf { it.isNotEmpty() && it != "null" }, cat.takeIf { it.isNotEmpty() }, if (power > 1) "$power" else null).joinToString(" · ")
        val showDmg = dmgPreview() && mv.optJSONArray("dmg")?.length() == 2 && (foe?.optInt("max") ?: 0) > 0
        val l1 = text(line1, 11f, Color.argb(200, 0xF1, 0xEF, 0xF5)).apply {
            setPadding(0, dp(2), if (twin) 0 else if (showDmg) dp(58) else 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            // Priority moves (Quick Attack and friends) always go first.
            if (dmgPreview() && mv.optInt("prio", 0) > 0) {
                val sp = android.text.SpannableString("Goes first · $line1")
                sp.setSpan(android.text.style.ForegroundColorSpan(CompanionColors.TEAL_LIGHT), 0, 10, 0)
                sp.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, 10, 0)
                text = sp
            }
        }
        // In a double battle the type line and the PP share one row, so there
        // is room underneath for the per-foe panel without making the button taller.
        val ppView = if (!mv.isNull("pp")) {
            val pp = mv.optInt("pp"); val mx = maxOf(1, mv.optInt("max"))
            text("$pp/$mx PP", 11f, if (pp == 0) Color.rgb(0xFF, 0x6B, 0x7F) else if (pp * 4 <= mx) Color.rgb(0xE8, 0xB3, 0x3A) else Color.argb(200, 0xF1, 0xEF, 0xF5), bold = pp * 4 <= mx)
        } else null
        if (twin) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(l1, LinearLayout.LayoutParams(0, -2, 1f))
            if (ppView != null) r.addView(ppView.apply { setPadding(dp(6), dp(2), 0, 0); maxLines = 1 }, LinearLayout.LayoutParams(-2, -2))
            col.addView(r)
        } else {
            col.addView(l1)
            if (ppView != null) col.addView(ppView)
        }
        box.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        // Damage estimate on the first foe: share of its full HP, and whether
        // the best roll could knock it out from where it is now.
        val dmg = mv.optJSONArray("dmg")
        val foeMax = foe?.optInt("max") ?: 0
        if (!twin && showDmg && dmg != null) {
            val lo = dmg.optInt(0); val hi = dmg.optInt(1)
            val hp = foe!!.optInt("hp")
            fun pct(v: Int) = minOf(100, (v * 100 + foeMax - 1) / foeMax)
            val est = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            when {
                hp > 0 && lo >= hp -> est.addView(text("KO", 10f, CompanionColors.TEAL, bold = true).apply { gravity = Gravity.END })
                hp > 0 && hi >= hp -> est.addView(text("Could KO", 10f, CompanionColors.TEAL, bold = true).apply { gravity = Gravity.END })
                // How many hits from where the foe is now.
                hp > 0 && hi > 0 && lo > 0 -> {
                    val few = (hp + hi - 1) / hi; val most = (hp + lo - 1) / lo
                    val label = when { few > 9 -> "10+ hits"; few == most -> "$few hits"; else -> "$few–${minOf(most, 10)}${if (most > 10) "+" else ""} hits" }
                    est.addView(text(label, 10f, Color.argb(225, 0xE1, 0xDE, 0xEB), bold = true).apply { gravity = Gravity.END })
                }
            }
            val range = if (pct(lo) == pct(hi)) "${pct(hi)}%" else "${pct(lo)}–${pct(hi)}%"
            est.addView(text(range, 15f, Color.WHITE, bold = true).apply { gravity = Gravity.END })
            box.addView(est, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        }
        if (twin) {
            // One dark panel along the bottom of the button: for each foe, its own
            // little picture, how well the move hits it, and the damage. The dark
            // backing keeps it readable over the move's patterned colour.
            val dmgs = mv.optJSONArray("dmgs")
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.argb(185, 10, 8, 16), 9)
                setPadding(dp(5), dp(3), dp(5), dp(3))
            }
            var cells = 0
            allFoes.forEachIndexed { k, fo ->
                val cell = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                var any = false
                cell.addView(monView(fo.optJSONObject("sprite"), 28), LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(3) })
                if (mv.optString("cat") != "status") hit(type, strings(fo.optJSONArray("types")))?.let { m ->
                    val (label0, color) = multLabel(m)
                    val label = if (label0 == "No effect") "×0" else label0
                    cell.addView(text(label, 11f, if (color == CompanionColors.TEAL) Color.rgb(0x04, 0x34, 0x2C) else Color.WHITE, bold = true).apply {
                        setPadding(dp(5), dp(1), dp(5), dp(1)); background = rounded(color, 7)
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
                    any = true
                }
                val r = dmgs?.optJSONArray(k)
                val fmax = fo.optInt("max"); val fhp = fo.optInt("hp")
                if (dmgPreview() && r != null && r.length() == 2 && fmax > 0) {
                    fun pct(v: Int) = minOf(100, (v * 100 + fmax - 1) / fmax)
                    val lo = r.optInt(0); val hi = r.optInt(1)
                    val label = when {
                        fhp > 0 && lo >= fhp -> "KO"
                        fhp > 0 && hi >= fhp -> "Could KO"
                        pct(lo) == pct(hi) -> "${pct(hi)}%"
                        else -> "${pct(lo)}–${pct(hi)}%"
                    }
                    val ko = label.startsWith("KO") || label.startsWith("Could")
                    cell.addView(text(label, if (label == "Could KO") 11f else 13f, if (ko) CompanionColors.TEAL_LIGHT else Color.WHITE, bold = true).apply { maxLines = 1 })
                    any = true
                }
                if (!any) return@forEachIndexed
                if (cells > 0) panel.addView(View(context).apply { setBackgroundColor(Color.argb(60, 255, 255, 255)) }, LinearLayout.LayoutParams(dp(1), dp(18)).apply { marginStart = dp(2); marginEnd = dp(2) })
                panel.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
                cells++
            }
            if (cells > 0) col.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        } else if (mv.optString("cat") != "status") hit(type, foeTypes)?.let { m ->
            val (label, color) = multLabel(m)
            box.addView(chip(label, color, if (color == CompanionColors.TEAL) Color.rgb(0x04, 0x34, 0x2C) else Color.WHITE),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }
        return box
    }

    // ---- Switch: who to send in, best first ----
    private var picking = false
    private var swapOpen = -1 // the party place whose moves are unfolded

    private fun takes(m: Double): Pair<String, Int> = when {
        m <= 0.0 -> "Takes nothing" to CompanionColors.TEAL
        m < 0.5 -> "Takes ×¼" to CompanionColors.TEAL
        m < 1.0 -> "Takes ×½" to CompanionColors.TEAL
        m < 2.0 -> "Takes ×1" to Color.rgb(0x4A, 0x45, 0x55)
        m < 4.0 -> "Takes ×2" to CompanionColors.RED
        else -> "Takes ×4" to CompanionColors.RED
    }

    private fun onTeal(c: Int) = if (c == CompanionColors.TEAL) Color.rgb(0x04, 0x34, 0x2C) else Color.WHITE

    // "34–40%" of the foe's full HP, or KO from where it is now.
    private fun dmgLabel(mv: JSONArray, foe: JSONObject?): String? {
        val max = foe?.optInt("max") ?: 0
        if (mv.isNull(3) || mv.isNull(4) || max <= 0) return null
        val lo = mv.optInt(3); val hi = mv.optInt(4); val hp = foe!!.optInt("hp")
        fun pct(v: Int) = minOf(100, (v * 100 + max - 1) / max)
        return when {
            hi <= 0 -> "0%"
            hp > 0 && lo >= hp -> "KO"
            hp > 0 && hi >= hp -> "Could KO"
            pct(lo) == pct(hi) -> "${pct(hi)}%"
            else -> "${pct(lo)}–${pct(hi)}%"
        }
    }

    private fun buildSwap(b: JSONObject) {
        val party = state?.optJSONArray("party") ?: JSONArray()
        val foes = b.optJSONArray("foes") ?: JSONArray()
        val rows = b.optJSONArray("swap") ?: JSONArray()
        val list = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
        val bench = list.filter { !it.optBoolean("cur") }
        if (bench.isEmpty()) { otherList.addView(text("Nobody else in your party can battle right now.", 13f, CompanionColors.SOFT)); return }
        val names = (0 until foes.length()).mapNotNull { foes.optJSONObject(it)?.optString("name") }.joinToString(" and ")
        otherList.addView(text("Best against $names", 13f, CompanionColors.TEXT, bold = true).apply { setPadding(dp(2), 0, 0, 0) })
        // Switching costs a turn, so say when staying in is just as good.
        val cur = list.firstOrNull { it.optBoolean("cur") }
        val stay = foes.length() == 1 && cur != null && cur.optInt("score") >= bench[0].optInt("score")
        val curName = party.optJSONObject(cur?.optInt("i") ?: -1)?.optString("name") ?: ""
        otherList.addView(text(if (stay && curName.isNotEmpty()) "$curName is already your best match here" else "By type, moves, HP and Speed · tap one for its moves", 11f,
            if (stay && curName.isNotEmpty()) CompanionColors.TEAL_LIGHT else CompanionColors.SOFT).apply { setPadding(dp(2), dp(1), 0, dp(6)) })
        bench.forEachIndexed { n, r -> otherList.addView(swapCard(r, party.optJSONObject(r.optInt("i")), foes, n == 0 && r.optInt("score") > 0), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }) }
        if (cur != null && foes.length() == 1) {
            otherList.addView(section("In battle now"))
            otherList.addView(swapCard(cur, party.optJSONObject(cur.optInt("i")), foes, false), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
    }

    private fun swapCard(r: JSONObject, p: JSONObject?, foes: JSONArray, best: Boolean): View {
        val at = r.optInt("i")
        val types = strings(p?.optJSONArray("types"))
        val vs = r.optJSONArray("vs") ?: JSONArray()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = tint(types.firstOrNull(), types.getOrNull(1)).also { if (best) (it as? GradientDrawable)?.setStroke(dp(2), CompanionColors.TEAL) }
            setPadding(dp(8), dp(6), dp(10), dp(6))
            setOnClickListener { swapOpen = if (swapOpen == at) -1 else at; otherKey = ""; render() }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val pic = p?.optJSONObject("sprite")?.takeIf { cachedIcon(it) != null } ?: p?.optJSONObject("icon")
        row.addView(monView(pic, 68), LinearLayout.LayoutParams(dp(68), dp(68)).apply { marginEnd = dp(8) })
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(p?.optString("name") ?: "", 14f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (best) head.addView(chip("Best pick", CompanionColors.TEAL, onTeal(CompanionColors.TEAL)), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        head.addView(text("Lv ${p?.optInt("level")}", 12f, CompanionColors.TEXT2))
        mid.addView(head)
        val fr = (p?.optInt("hp") ?: 0).toFloat() / maxOf(1, p?.optInt("max") ?: 1)
        mid.addView(HpBarView(context, fr, hpColor(fr)), LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(3) })
        for (k in 0 until vs.length()) {
            val v = vs.optJSONObject(k) ?: continue
            val foe = foes.optJSONObject(k)
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            if (vs.length() > 1) line.addView(monView(foe?.optJSONObject("sprite"), 24), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(4) })
            val (label, color) = takes(v.optDouble("take", 1.0))
            line.addView(chip(label, color, onTeal(color)), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(7) })
            val mv = if (v.isNull("best")) null else v.optJSONArray("moves")?.optJSONArray(v.optInt("best"))
            val hit = mv?.let { "${it.optString(0)}  ${multLabel(it.optDouble(2, 1.0)).first}" + (if (dmgPreview()) dmgLabel(it, foe)?.let { d -> "  $d" } ?: "" else "") } ?: "No attacking moves"
            line.addView(text(hit, 12f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            if (v.optBoolean("faster")) line.addView(text("Faster", 10f, CompanionColors.TEAL_LIGHT, bold = true))
            mid.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
        // Unfolded: every move against each foe
        if (swapOpen == at) for (k in 0 until vs.length()) {
            val moves = vs.optJSONObject(k)?.optJSONArray("moves") ?: continue
            val foe = foes.optJSONObject(k)
            if (vs.length() > 1) box.addView(section("Against ${foe?.optString("name")}"))
            for (m in 0 until moves.length()) {
                val mv = moves.optJSONArray(m) ?: continue
                val type = if (mv.isNull(1)) "" else mv.optString(1)
                val l = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6)); background = rounded(Color.argb(150, 10, 8, 16), 10)
                }
                l.addView(chip(type.ifEmpty { "?" }, CompanionColors.type(type)), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                l.addView(text(mv.optString(0), 13f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
                if (mv.isNull(2)) l.addView(text("Status move", 11f, CompanionColors.SOFT))
                else {
                    val (ml, mc) = multLabel(mv.optDouble(2, 1.0))
                    l.addView(chip(ml, mc, onTeal(mc)))
                    if (dmgPreview()) dmgLabel(mv, foe)?.let { l.addView(text(it, 13f, Color.WHITE, bold = true).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(dp(74), -2)) }
                }
                box.addView(l, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }
        }
        return box
    }

    private fun buildBattleInfo(b: JSONObject) {
        val mine = b.optJSONObject("mine")
        val moves = mine?.optJSONArray("moves") ?: JSONArray()
        val foes = b.optJSONArray("foes") ?: JSONArray()
        if (infoFoe >= foes.length()) infoFoe = 0
        // Double battle: a switch at the top to pick which foe's info to read.
        if (foes.length() > 1) {
            val pick = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0 until foes.length()) {
                val on = k == infoFoe
                pick.addView(text(foes.optJSONObject(k)?.optString("name") ?: "", 13f, if (on) Color.WHITE else CompanionColors.SOFT, bold = true).apply {
                    gravity = Gravity.CENTER; setPadding(dp(8), dp(9), dp(8), dp(9)); maxLines = 1
                    background = if (on) rounded(Color.argb(60, 255, 255, 255), 12, CompanionColors.TEAL) else rounded(Color.argb(16, 255, 255, 255), 12, Color.argb(40, 255, 255, 255))
                    setOnClickListener { infoFoe = k; otherKey = ""; render() }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (k > 0) marginStart = dp(6) })
            }
            otherPin.addView(pick, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        for (f in 0 until foes.length()) {
            if (foes.length() > 1 && f != infoFoe) continue
            val foe = foes.optJSONObject(f) ?: continue
            val ft = strings(foe.optJSONArray("types"))
            val card = box().apply { background = tint(ft.firstOrNull(), ft.getOrNull(1)) }
            // The foe's own picture from the battle screen, beside its name and HP
            val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(monView(foe.optJSONObject("sprite"), 104), LinearLayout.LayoutParams(dp(104), dp(104)).apply { marginEnd = dp(8) })
            val side = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val info = foe.optJSONObject("info")
            val g = when (info?.optInt("gender", 2)) { 0 -> " ♂"; 1 -> " ♀"; else -> "" }
            head.addView(text(foe.optString("name") + g, 15f, CompanionColors.TEXT, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            if (info?.optBoolean("shiny") == true) head.addView(text("✦ ", 12f, Color.rgb(0xF2, 0xC9, 0x4C)))
            head.addView(text("Lv ${foe.optInt("level")}", 12f, CompanionColors.SOFT))
            side.addView(head)
            val max = maxOf(1, foe.optInt("max")); val frac = foe.optInt("hp").toFloat() / max
            side.addView(HpBarView(context, frac, if (frac > 0.5f) CompanionColors.TEAL else if (frac > 0.2f) Color.rgb(0xE8, 0xB3, 0x3A) else CompanionColors.RED),
                LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(5) })
            val chips = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, 0) }
            chips.addView(text("${foe.optInt("hp")}/${foe.optInt("max")}", 11f, CompanionColors.SOFT), LinearLayout.LayoutParams(0, -2, 1f))
            ft.forEach { chips.addView(chip(it, CompanionColors.type(it)), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) }) }
            side.addView(chips)
            top.addView(side, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(top)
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
                    setPadding(dp(8), dp(6), dp(8), dp(6)); background = rounded(CompanionColors.PANEL, 10)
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
            // Its nature, ability, stats, IVs and moves
            if (info != null) {
                card.addView(section("About it"))
                val more = details(info)
                foe.optString("ability").takeIf { it.isNotEmpty() && it != "null" && info.optString("ability").let { a -> a.isEmpty() || a == "null" } }?.let {
                    card.addView(text("Ability: $it", 12f, CompanionColors.SOFT))
                }
                card.addView(more)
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
        "seen" -> chip("Seen", CompanionColors.RAISED, CompanionColors.SOFT)
        else -> chip("New!", Color.rgb(0x3A, 0x30, 0x12), Color.rgb(0xF2, 0xC1, 0x4E))
    }

    // Wild guide: how many of this map's Pokémon you've caught, and a filter
    // that leaves only the ones still to catch.
    private fun wildSummary(w: JSONArray): View {
        val marks = LinkedHashMap<String, String>()
        for (i in 0 until w.length()) {
            val list = w.optJSONObject(i)?.optJSONArray("list") ?: continue
            for (j in 0 until list.length()) {
                val e = list.optJSONObject(j) ?: continue
                val n = e.optString("name")
                val m = e.optString("mark")
                val old = marks[n]
                // The best mark wins if a Pokémon shows up under several kinds.
                if (old == null || old == "new" || (old == "seen" && m == "caught")) marks[n] = m
            }
        }
        val caught = marks.values.count { it == "caught" }
        val seen = marks.values.count { it == "seen" }
        val fresh = marks.values.count { it != "caught" && it != "seen" }
        val missing = settings.getBoolean("wildMissing", false)
        val card = box()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text("Caught $caught of ${marks.size} here", 14f, CompanionColors.TEXT, bold = true))
        words.addView(text("$seen seen, $fresh new", 11f, CompanionColors.SOFT))
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(text("Not caught yet", 11f, if (missing) Color.WHITE else CompanionColors.SOFT, bold = true).apply {
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = if (missing) rounded(Color.rgb(0x3B, 0x18, 0x20), 14, CompanionColors.RED)
                else rounded(Color.argb(16, 255, 255, 255), 14, Color.argb(40, 255, 255, 255))
            setOnClickListener { settings.edit().putBoolean("wildMissing", !missing).apply(); otherKey = ""; render() }
        })
        card.addView(row)
        return card
    }

    private fun buildWild(w: JSONArray?) {
        if (w == null || w.length() == 0) { otherList.addView(text("No wild Pokémon on this map.", 13f, CompanionColors.SOFT)); return }
        otherList.addView(wildSummary(w), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        val missing = settings.getBoolean("wildMissing", false)
        var shown = 0
        for (i in 0 until w.length()) {
            val g = w.optJSONObject(i) ?: continue
            val all = g.optJSONArray("list") ?: JSONArray()
            val list = JSONArray()
            for (j in 0 until all.length()) all.optJSONObject(j)?.let { if (!missing || it.optString("mark") != "caught") list.put(it) }
            if (list.length() == 0) continue
            shown += list.length()
            otherList.addView(section(kindName(g.optString("kind"))))
            // Two cards a row, each with a big picture so you know what you're looking for
            var j = 0
            while (j < list.length()) {
                val pair = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (k in 0..1) {
                    val lp = LinearLayout.LayoutParams(0, -1, 1f).apply { if (k == 0) marginEnd = dp(3) else marginStart = dp(3) }
                    val e = list.optJSONObject(j + k)
                    if (e == null) { pair.addView(View(context), lp); continue }
                    val lv = if (e.optInt("lo") == e.optInt("hi")) "Lv ${e.optInt("lo")}" else "Lv ${e.optInt("lo")}–${e.optInt("hi")}"
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        background = rounded(CompanionColors.CARD, 12, CompanionColors.LINE); setPadding(dp(7), dp(6), dp(7), dp(6))
                    }
                    card.addView(monView(e.optJSONObject("icon"), 64), LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(8) })
                    val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    words.addView(text(e.optString("name"), 14f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    words.addView(text("$lv · ${e.optInt("chance")}%", 11f, CompanionColors.SOFT).apply { maxLines = 1 })
                    words.addView(markChip(e.optString("mark")), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
                    card.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                    pair.addView(card, lp)
                }
                otherList.addView(pair, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
                j += 2
            }
        }
        if (shown == 0 && missing) otherList.addView(text("You've caught everything here.", 13f, CompanionColors.SOFT).apply { setPadding(dp(2), dp(4), 0, 0) })
    }

    // "Where to find": the game script lists every map's wild Pokémon once a
    // session in where.json ({"Name": [[place, kind, lo, hi, chance], ...]}).
    private var whereCache: JSONObject? = null
    private var whereStamp = -1L
    private var dexOpen: String? = null

    private fun whereList(): JSONObject? {
        val f = File(dir, "where.json")
        val t = if (f.isFile) f.lastModified() else 0L
        if (t == 0L) return null
        if (t != whereStamp) { whereCache = runCatching { JSONObject(f.readText()) }.getOrNull(); whereStamp = t }
        return whereCache
    }

    private fun whereCard(name: String): View {
        val card = box()
        card.addView(text("Where to find $name", 13f, CompanionColors.TEXT, bold = true).apply { setPadding(0, 0, 0, dp(4)) })
        val all = whereList()
        val rows = all?.optJSONArray(name)
        when {
            all == null -> card.addView(text("Still looking through the game's areas…", 11f, CompanionColors.SOFT))
            rows == null || rows.length() == 0 -> card.addView(text("Not found in the wild in this game", 11f, CompanionColors.SOFT))
            else -> for (i in 0 until rows.length()) {
                val r = rows.optJSONArray(i) ?: continue
                val lo = r.optInt(2); val hi = r.optInt(3)
                val lv = if (lo == hi) "Lv $lo" else "Lv $lo–$hi"
                val kind = kindName(r.optString(1)).substringBefore(" (").let { if (it.endsWith(" Rod")) "Fishing" else it }
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
                row.addView(text(r.optString(0), 12f, CompanionColors.TEXT, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(text("$kind · $lv · ${r.optInt(4)}%", 11f, CompanionColors.SOFT))
                card.addView(row)
            }
        }
        return card
    }

    // Pockets down the side, the chosen pocket's items beside them.
    private fun buildBag(b: JSONArray?) {
        if (b == null || b.length() == 0) { otherList.addView(text("The bag is empty.", 13f, CompanionColors.SOFT)); return }
        if (bagPocket >= b.length()) bagPocket = 0
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val rail = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (i in 0 until b.length()) {
            val p = b.optJSONObject(i) ?: continue
            val on = i == bagPocket
            rail.addView(text(p.optString("name"), 12f, if (on) Color.WHITE else CompanionColors.SOFT, bold = on).apply {
                setPadding(dp(8), dp(7), dp(6), dp(7))
                background = if (on) rounded(CompanionColors.RED, 9) else null
                setOnClickListener { bagPocket = i; otherKey = ""; render(); otherScroll.scrollTo(0, 0) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
        }
        row.addView(rail, LinearLayout.LayoutParams(dp(84), -2))
        bagRail = rail; rail.post { followRail() }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CompanionColors.CARD, 12, CompanionColors.LINE)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val items = b.optJSONObject(bagPocket)?.optJSONArray("items") ?: JSONArray()
        for (j in 0 until items.length()) {
            val it = items.optJSONArray(j) ?: continue
            if (j > 0) list.addView(View(context).apply { setBackgroundColor(CompanionColors.LINE) }, LinearLayout.LayoutParams(-1, dp(1)))
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5), 0, dp(5)) }
            r.addView(iconView(it.optJSONObject(2), 26), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) })
            r.addView(text(it.optString(0), 13f, CompanionColors.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(chip("×${it.optInt(1)}", CompanionColors.RAISED, CompanionColors.TEXT))
            list.addView(r)
        }
        row.addView(list, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        otherList.addView(row)
    }

    // A game picture (party icon or item), drawn sharp; a soft square until it's ready.
    private fun iconView(icon: JSONObject?, size: Int, smooth: Boolean = false): View {
        val bmp = cachedIcon(icon)
        return ImageView(context).apply {
            if (bmp != null) {
                setImageDrawable(android.graphics.drawable.BitmapDrawable(resources, bmp).apply { paint.isFilterBitmap = smooth })
            } else background = rounded(CompanionColors.RAISED, size / 4)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    }

    // A Pokémon's picture. Battle sprites and party icons sit in a mostly empty
    // square, so most of the empty edges are cut off. Everyone gets bigger, but
    // sizes stay relative: a small Pokémon keeps more space around it than a big
    // one, so it still looks smaller beside it (square root of its share).
    private val trimmed = java.util.WeakHashMap<Bitmap, Bitmap>()

    private fun trim(src: Bitmap): Bitmap = trimmed[src] ?: runCatching {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > 24) {
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        if (x1 < 0) return@runCatching src
        val cw = x1 - x0 + 1; val ch = y1 - y0 + 1
        val big = maxOf(cw, ch)
        val side = maxOf(big, Math.sqrt(big.toDouble() * maxOf(w, h)).toInt(), 1)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        out.setPixels(px, y0 * w + x0, w, (side - cw) / 2, (side - ch) / 2, cw, ch)
        out
    }.getOrDefault(src).also { if (it !== src) trimmed[src] = it }

    private fun monView(icon: JSONObject?, size: Int): View {
        val bmp = cachedIcon(icon)?.let { trim(it) } ?: return iconView(icon, size)
        return ImageView(context).apply {
            // Sharp when enlarged, smoothed only when a big picture is shrunk.
            setImageDrawable(android.graphics.drawable.BitmapDrawable(resources, bmp).apply { paint.isFilterBitmap = bmp.width > dp(size) })
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    }

    // ---- Home: a card for each tab, at a glance ----
    // Home: the whole party in a strip along the top (a dot marks anyone who
    // needs healing), the map filling the middle, and three numbers at the
    // bottom: Pokédex, wild Pokémon here and when you last saved.
    private fun buildHome(s: JSONObject) {
        val home = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun tile(title: String?, color: Int, go: String, tap: (() -> Unit)? = null, fill: (LinearLayout) -> Unit) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TypeMarks.withMark(rounded(color, 14, CompanionColors.LINE), null, 0, dp(14).toFloat())
            setPadding(dp(9), dp(7), dp(9), dp(7))
            if (title != null) addView(text(title.uppercase(), 10f, CompanionColors.SOFT, bold = true).apply { letterSpacing = 0.1f; setPadding(0, 0, 0, dp(3)) })
            fill(this)
            setOnClickListener { if (tap != null) tap() else showTab(go) }
        }
        // Party strip: six slots, icon on top, a slim HP bar under it
        val party = s.optJSONArray("party") ?: JSONArray()
        val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0 until 6) {
            val p = party.optJSONObject(i)
            val slot = FrameLayout(context).apply {
                background = rounded(CompanionColors.CARD, 11, CompanionColors.LINE)
                setPadding(dp(4), dp(5), dp(4), dp(6))
                setOnClickListener { showTab("party") }
            }
            if (p != null) {
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                // A shiny shows its shiny picture (shrunk) instead of the game's icon,
                // which has no shiny version; everyone else keeps the icon.
                val shinyPic = if (p.optBoolean("shiny") && !p.optBoolean("egg")) p.optJSONObject("sprite")?.takeIf { cachedIcon(it) != null } else null
                col.addView(monView(shinyPic ?: p.optJSONObject("icon"), 60), LinearLayout.LayoutParams(-1, dp(60)))
                if (!p.optBoolean("egg")) {
                    val f = p.optInt("hp").toFloat() / maxOf(1, p.optInt("max"))
                    col.addView(HpBarView(context, f, hpColor(f)), LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(4) })
                }
                slot.addView(col, FrameLayout.LayoutParams(-1, -2))
                // Needs healing: fainted, low HP or a status problem
                val st = p.optString("status")
                val hurt = !p.optBoolean("egg") && (p.optInt("hp") == 0 || st.isNotEmpty() && st != "null" && st != "none" ||
                    p.optInt("hp").toFloat() / maxOf(1, p.optInt("max")) <= 0.25f)
                if (hurt) slot.addView(View(context).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (p.optInt("hp") == 0) CompanionColors.RED else Color.rgb(0xE8, 0xB3, 0x3A)); setStroke(dp(2), CompanionColors.BASE) }
                }, FrameLayout.LayoutParams(dp(11), dp(11), Gravity.TOP or Gravity.END))
            }
            strip.addView(slot, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }
        home.addView(strip, LinearLayout.LayoutParams(-1, -2))
        // The map, as big as the space allows
        val mapTile = tile(null, Color.rgb(0x1D, 0x3A, 0x5C), "map") { t ->
            val mini: View = if (regionView.ready && !showRoom) RegionView(context).apply { interactive = false; copyFrom(regionView) }
                else MapView(context).apply { interactive = false; set(s.optJSONObject("map"), grid) }
            t.addView(mini, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        home.addView(mapTile, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6); height = 0 }.also { mapTile.minimumHeight = dp(70) })
        // Three numbers
        val d = s.optJSONObject("dex")
        val wild = s.optJSONArray("wild") ?: JSONArray()
        var kinds = 0; var fresh = 0
        val names = HashSet<String>()
        for (i in 0 until wild.length()) wild.optJSONObject(i)?.optJSONArray("list")?.let { l ->
            for (k in 0 until l.length()) l.optJSONObject(k)?.let { if (names.add(it.optString("name"))) { kinds++; if (it.optString("mark") == "new") fresh++ } }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun stat(title: String, big: String, small: String, color: Int, go: String, smallColor: Int = CompanionColors.SOFT, tap: (() -> Unit)? = null) =
            row.addView(tile(title, color, go, tap) { t ->
                t.addView(text(big, 20f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; includeFontPadding = false })
                t.addView(text(small, 11f, smallColor).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        stat("Pokédex", "${d?.optInt("owned") ?: 0}", "caught · ${d?.optInt("seen") ?: 0} seen", CompanionColors.CARD, "dex")
        stat("Wild here", if (kinds == 0) "None" else "$kinds", if (fresh > 0) "$fresh new to you" else "on this map", Color.rgb(0x3B, 0x18, 0x20), "wild", Color.rgb(0xF0, 0xB0, 0xBA))
        // Last saved: turns red after half an hour without saving
        val loadedOnly = s.optString("savedKind") == "loaded"
        val since = if (loadedOnly) "since you loaded" else "since you saved"
        // Minutes as the game counted them when it last wrote its state
        val mins = if (!s.has("savedMin") || s.isNull("savedMin")) -1L else s.optLong("savedMin", -1L)
        val (big, small) = when {
            mins < 0 -> "—" to "not saved yet"
            mins < 1 -> "Now" to (if (loadedOnly) "save loaded" else "just saved")
            mins < 60 -> "$mins min" to since
            mins < 60 * 48 -> "${mins / 60} h" to since
            else -> "${mins / 1440} d" to since
        }
        val late = mins >= 30
        stat("Last saved ›", big, small, if (late) Color.rgb(0x5A, 0x14, 0x22) else CompanionColors.CARD, "home", if (late) Color.rgb(0xFF, 0x8A, 0x9A) else CompanionColors.SOFT) {
            // Tap to save right now, like Save now in the game menu
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            val go = saveNow
            android.widget.Toast.makeText(context, if (go != null) "Saving… it saves once you're on the map" else "Open the game menu > Tools > Save now", android.widget.Toast.LENGTH_SHORT).show()
            go?.invoke()
        }
        // Tall enough for its words at any text size (the tiles set the height)
        row.isBaselineAligned = false
        home.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        otherList.addView(home, LinearLayout.LayoutParams(-1, 0, 1f).apply { height = 0 })
        // Keep "min since you saved" ticking while Home is open
        removeCallbacks(homeTick)
        postDelayed(homeTick, 60_000)
    }

    private val homeTick = Runnable { if (tab == "home") { otherKey = ""; render() } }

    private fun hpColor(f: Float) = when { f > 0.5f -> CompanionColors.TEAL; f > 0.2f -> Color.rgb(0xE8, 0xB3, 0x3A); else -> CompanionColors.RED }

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
            // Tap a Pokémon you've met for where to find it.
            if (!e.isNull(1)) r.setOnClickListener {
                dexOpen = if (dexOpen == name) null else name
                otherKey = ""; render()
            }
            grid.addView(r)
            if (dexOpen == name) grid.addView(whereCard(name), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(6) })
        }
        otherList.addView(grid, LinearLayout.LayoutParams(-1, -2))
    }

    private class HpBarView(ctx: Context, val frac: Float, val color: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            paint.color = CompanionColors.RAISED
            c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            paint.color = color
            c.drawRoundRect(RectF(0f, 0f, width * frac.coerceIn(0f, 1f), height.toFloat()), r, r, paint)
        }
    }

    // Two columns of cards, each tinted with the Pokémon's type, its icon on
    // the left. Tap one for its stats and moves.
    private fun closePokemon() {
        open = -1
        buildParty(state?.optJSONArray("party") ?: JSONArray())
        partyScroll.scrollTo(0, 0)
    }

    private fun buildParty(party: JSONArray) {
        partyList.removeAllViews()
        partyPin.removeAllViews(); partyPin.visibility = View.GONE
        if (open >= party.length()) open = -1
        // One Pokémon open: drop the "party" heading so its whole card fits.
        if (tab == "party") headBox.visibility = if (open >= 0) View.GONE else View.VISIBLE
        if (party.length() == 0) { partyList.addView(text("No Pokémon in the party yet.", 13f, CompanionColors.SOFT)); return }
        if (open >= 0) {
            partyPin.addView(text("‹  All of the party", 14f, CompanionColors.TEAL_LIGHT, bold = true).apply {
                setPadding(dp(12), dp(8), dp(14), dp(8)); background = rounded(CompanionColors.CARD, 12, CompanionColors.LINE)
                setOnClickListener { closePokemon() }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
            partyPin.visibility = if (tab == "party") View.VISIBLE else View.GONE
            val p = party.optJSONObject(open) ?: return
            val c = card(open, p, big = true)
            if (!p.optBoolean("egg")) (c as LinearLayout).addView(details(p))
            partyList.addView(c)
            return
        }
        // Always six places (three rows of two), so a card is the same size
        // with one Pokémon or six; free places are faint outlines.
        var i = 0
        while (i < 6) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0..1) {
                val p = party.optJSONObject(i + k)
                val lp = LinearLayout.LayoutParams(0, -1, 1f).apply { if (k == 0) marginEnd = dp(3) else marginStart = dp(3) }
                if (p != null) r.addView(card(i + k, p, big = false), lp) else r.addView(emptySlot(), lp)
            }
            partyList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(6); height = 0 })
            i += 2
        }
    }

    // A free party place or move slot: a faint outline of the same size.
    private fun emptySlot() = View(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat(); setColor(Color.argb(10, 255, 255, 255))
            setStroke(dp(1), Color.argb(28, 255, 255, 255), dp(6).toFloat(), dp(4).toFloat())
        }
    }

    private fun chip(s: String, color: Int, fg: Int = Color.WHITE) = text(s, 10f, fg, bold = true).apply {
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = rounded(color, 8)
    }

    // The card's colour: its type, or both types for a dual-type Pokémon.
    private fun tint(type: String?, type2: String? = null): android.graphics.drawable.Drawable {
        val c = CompanionColors.type(type)
        fun dark(x: Int) = Color.rgb(Color.red(x) * 45 / 100, Color.green(x) * 45 / 100, Color.blue(x) * 45 / 100)
        val base = CompanionColors.BASE
        val colors = if (!type2.isNullOrEmpty() && type2 != type) intArrayOf(dark(c), dark(CompanionColors.type(type2)), base) else intArrayOf(dark(c), base)
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(14).toFloat(); setStroke(dp(1), Color.argb(120, Color.red(c), Color.green(c), Color.blue(c)))
        }
    }

    private fun card(i: Int, p: JSONObject, big: Boolean): View {
        val egg = p.optBoolean("egg")
        val types = p.optJSONArray("types") ?: JSONArray()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val t1 = types.optString(0, "")
            background = TypeMarks.withMark(tint(t1, types.optString(1, "")), t1, CompanionColors.type(t1), dp(14).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(8))
            gravity = Gravity.CENTER_VERTICAL
            if (!big) setOnClickListener { open = i; buildParty(state?.optJSONArray("party") ?: JSONArray()); partyScroll.scrollTo(0, 0) }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // 84 keeps all three rows of the party on the Thor's lower screen
        val size = if (big) 112 else 84
        // The battle picture once it's ready; the party icon until then.
        val pic = p.optJSONObject("sprite")?.takeIf { cachedIcon(it) != null } ?: p.optJSONObject("icon")
        row.addView(monView(pic, size), LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(8) })
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = p.optString("name").ifEmpty { p.optString("species") }
        val gender = when (p.optInt("gender", 2)) { 0 -> " ♂"; 1 -> " ♀"; else -> "" }
        top.addView(text(if (egg) "Egg" else name + gender, if (big) 15f else 13f, CompanionColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (p.optBoolean("shiny")) top.addView(text("✦ ", 12f, Color.rgb(0xF2, 0xC9, 0x4C)))
        if (!egg) top.addView(text("Lv ${p.optInt("level")}", 11f, CompanionColors.TEXT2))
        mid.addView(top)
        if (!egg) {
            val hp = p.optInt("hp"); val max = maxOf(1, p.optInt("max"))
            val frac = hp.toFloat() / max
            mid.addView(HpBar(context, frac, hpColor(frac)), LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(5) })
            val info = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
            info.addView(text("$hp/$max", 11f, CompanionColors.TEXT2), LinearLayout.LayoutParams(0, -2, 1f))
            statusChip(p.optString("status"))?.let { info.addView(it) }
            if (big) for (t in 0 until types.length()) {
                info.addView(chip(types.optString(t), CompanionColors.type(types.optString(t))), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
            }
            mid.addView(info)
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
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
        // The nature's raised stat gets ▲, the lowered one ▼.
        val nud = p.optJSONArray("nature_up_down")
        val up = nud?.optInt(0, -1) ?: -1; val down = nud?.optInt(1, -1) ?: -1
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text("", 10f, CompanionColors.SOFT), LinearLayout.LayoutParams(dp(26), -2))
        for (k in 0 until 6) {
            val (lab, col) = when (k) { up -> "${labels[k]}▲" to CompanionColors.TEAL_LIGHT; down -> "${labels[k]}▼" to Color.rgb(0xFF, 0x6B, 0x7F); else -> labels[k] to CompanionColors.SOFT }
            head.addView(text(lab, 11f, col, bold = k == up || k == down).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        grid.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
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
                background = rounded(CompanionColors.PANEL, 10)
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
            paint.color = CompanionColors.RAISED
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
    var interactive = true
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    fun set(m: JSONObject?, g: List<String>) { map = m; grid = g; invalidate() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) return false
        if (e.action == MotionEvent.ACTION_UP) { whole = !whole; invalidate() }
        return true
    }

    override fun onDraw(c: Canvas) {
        val bg = RectF(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = CompanionColors.DEEP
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

// The region's Town Map from the game, with a Poké Ball where the player is.
// The ball glides to each new spot as you walk. Tap to zoom in or see it all.
class RegionView(ctx: Context) : View(ctx) {
    data class Place(val x: Int, val y: Int, val name: String, val poi: String)
    var points: List<Place> = emptyList()
    private var picked: Place? = null
    private var lastOx = 0f; private var lastOy = 0f; private var lastScale = 1f
    private val hide = Runnable { picked = null; invalidate() }
    private var lastTap = 0L
    private var pic: Bitmap? = null
    private var tx = 0f; private var ty = 0f
    private var cx = -1f; private var cy = -1f
    private var square = 16f
    private var zoomed = false
    var interactive = true
    val ready get() = pic != null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    fun set(region: JSONObject?, bmp: Bitmap?) {
        if (region == null || bmp == null) { pic = null; invalidate(); return }
        pic = bmp
        square = region.optDouble("square", 16.0).toFloat()
        // No spot known yet: the whole map, no marker.
        noMark = region.optBoolean("nomark")
        if (noMark) zoomed = false
        val nx = region.optDouble("x").toFloat(); val ny = region.optDouble("y").toFloat()
        // A new spot: follow the marker again (forget any dragging).
        if (kotlin.math.abs(nx - tx) > 0.01f || kotlin.math.abs(ny - ty) > 0.01f) { panX = 0f; panY = 0f }
        tx = nx; ty = ny
        if (cx < 0 || kotlin.math.abs(cx - tx) > 6 || kotlin.math.abs(cy - ty) > 6) { cx = tx; cy = ty }
        invalidate()
    }

    private var noMark = false
    fun copyFrom(o: RegionView) { pic = o.pic; square = o.square; tx = o.tx; ty = o.ty; cx = o.tx; cy = o.ty; noMark = o.noMark; zoomed = false }

    // Dragging moves the map around (it fills the width, so a tall map runs
    // past the top and bottom).
    private var panX = 0f; private var panY = 0f
    private var downX = 0f; private var downY = 0f; private var startPanX = 0f; private var startPanY = 0f
    private var dragged = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; startPanX = panX; startPanY = panY; dragged = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragged && kotlin.math.hypot(e.x - downX, e.y - downY) > 10 * d) dragged = true
                if (dragged) { panX = startPanX + (e.x - downX); panY = startPanY + (e.y - downY); invalidate() }
                return true
            }
        }
        if (e.action == MotionEvent.ACTION_UP && !dragged) {
            // A tap on a town, route or other place shows its name; anywhere else zooms.
            val sq = square * lastScale
            val gx = kotlin.math.floor((e.x - lastOx) / sq).toInt(); val gy = kotlin.math.floor((e.y - lastOy) / sq).toInt()
            val hit = points.firstOrNull { it.x == gx && it.y == gy }
                ?: points.filter { kotlin.math.abs(it.x - gx) <= 1 && kotlin.math.abs(it.y - gy) <= 1 }
                    .minByOrNull { (it.x - gx) * (it.x - gx) + (it.y - gy) * (it.y - gy) }
            val now = System.currentTimeMillis()
            if (now - lastTap < 320) { zoomed = !zoomed; picked = null; lastTap = 0 }
            else {
                lastTap = now
                picked = hit
                removeCallbacks(hide); if (hit != null) postDelayed(hide, 3000)
            }
            invalidate()
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val b = pic ?: return
        paint.color = CompanionColors.DEEP
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 14 * d, 14 * d, paint)
        // Glide toward the latest spot
        cx += (tx - cx) * 0.18f; cy += (ty - cy) * 0.18f
        if (kotlin.math.abs(tx - cx) > 0.01f || kotlin.math.abs(ty - cy) > 0.01f) postInvalidateOnAnimation()
        // Fill the width (side to side); a tall map runs past the top and
        // bottom and centres on the marker. Double-tap zooms in further.
        val fit = width.toFloat() / b.width
        val scale = if (zoomed) fit * 2.2f else fit
        val px = (cx + 0.5f) * square * scale; val py = (cy + 0.5f) * square * scale
        val iw = b.width * scale; val ih = b.height * scale
        val fx = if (noMark) iw / 2f else px; val fy = if (noMark) ih / 2f else py
        var ox = (width / 2f - fx + panX).coerceIn(minOf(0f, width - iw), 0f)
        var oy = (height / 2f - fy + panY).coerceIn(minOf(0f, height - ih), 0f)
        if (iw < width) ox = (width - iw) / 2f
        if (ih < height) oy = (height - ih) / 2f
        // Keep the drag within the map's edges.
        panX = ox - (width / 2f - fx); panY = oy - (height / 2f - fy)
        c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        paint.isFilterBitmap = false
        c.drawBitmap(b, null, RectF(ox, oy, ox + iw, oy + ih), paint)
        lastOx = ox; lastOy = oy; lastScale = scale
        // Poké Ball marker
        val mx = ox + px; val my = oy + py
        if (!noMark) {
        val r = maxOf(7f * d, square * scale * 0.55f)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(70, 0, 0, 0); c.drawCircle(mx + d, my + 1.5f * d, r + d, paint)
        paint.color = Color.WHITE; c.drawCircle(mx, my, r, paint)
        paint.color = CompanionColors.RED
        c.drawArc(RectF(mx - r, my - r, mx + r, my + r), 180f, 180f, true, paint)
        paint.color = CompanionColors.BASE
        c.drawRect(mx - r, my - r * 0.12f, mx + r, my + r * 0.12f, paint)
        c.drawCircle(mx, my, r * 0.38f, paint)
        paint.color = Color.WHITE; c.drawCircle(mx, my, r * 0.24f, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f * d; paint.color = CompanionColors.BASE
        c.drawCircle(mx, my, r, paint)
        paint.style = Paint.Style.FILL
        }
        // The tapped place: its square outlined, and its name in a bubble
        picked?.let { p ->
            val sq = square * scale
            val l = ox + p.x * sq; val t = oy + p.y * sq
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * d; paint.color = CompanionColors.TEAL
            c.drawRoundRect(RectF(l, t, l + sq, t + sq), 3 * d, 3 * d, paint)
            paint.style = Paint.Style.FILL
            val label = if (p.poi.isNotEmpty() && p.poi != "null") "${p.name} · ${p.poi}" else p.name
            paint.textSize = 13 * d; paint.typeface = CompanionColors.font ?: Typeface.DEFAULT_BOLD
            val tw = paint.measureText(label)
            val bw = tw + 20 * d; val bh = 28 * d
            var bx = (l + sq / 2 - bw / 2).coerceIn(4 * d, width - bw - 4 * d)
            var by = t - bh - 6 * d
            if (by < 4 * d) by = t + sq + 6 * d
            paint.color = Color.argb(235, 0x12, 0x10, 0x16)
            c.drawRoundRect(RectF(bx, by, bx + bw, by + bh), 10 * d, 10 * d, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = d; paint.color = Color.argb(90, 255, 255, 255)
            c.drawRoundRect(RectF(bx, by, bx + bw, by + bh), 10 * d, 10 * d, paint)
            paint.style = Paint.Style.FILL; paint.color = Color.WHITE
            c.drawText(label, bx + 10 * d, by + bh / 2 + paint.textSize * 0.35f, paint)
        }
        c.restore()
    }
}


// The companion's little battery: an outline with a nub, filled to the level.
// Low (15% or less) is red, charging is green, otherwise the soft text colour.
class BatteryIcon(ctx: Context) : View(ctx) {
    private var pct = 100
    private var charging = false
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    fun set(level: Int, charge: Boolean) {
        if (level == pct && charge == charging) return
        pct = level; charging = charge; invalidate()
    }
    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val nub = 2f * d
        val body = android.graphics.RectF(d * 0.6f, d * 0.6f, w - nub - d * 0.6f, h - d * 0.6f)
        val col = when { charging -> Color.rgb(0x5C, 0xD6, 0x8A); pct in 0..15 -> CompanionColors.RED; else -> CompanionColors.TEXT2 }
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = col
        c.drawRoundRect(body, 2.2f * d, 2.2f * d, p)
        p.style = android.graphics.Paint.Style.FILL
        c.drawRoundRect(android.graphics.RectF(body.right + 0.6f * d, h * 0.32f, w, h * 0.68f), d, d, p)
        val inner = android.graphics.RectF(body.left + 1.8f * d, body.top + 1.8f * d, body.right - 1.8f * d, body.bottom - 1.8f * d)
        inner.right = inner.left + (inner.width() * pct.coerceIn(0, 100) / 100f)
        if (inner.width() > 0.5f) c.drawRoundRect(inner, d, d, p)
    }
}
