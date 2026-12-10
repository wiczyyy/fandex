package app.fandex

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var list: GridView
    private val settings by lazy { getSharedPreferences("fandex-settings", MODE_PRIVATE) }
    private var iconFor: Game? = null
    private val pickIcon = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val g = iconFor
        if (uri != null && g != null) setIcon(g, uri)
    }
    private lateinit var empty: TextView
    private var games: List<Game> = emptyList()

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addFolder(uri)
    }
    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addZip(uri)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---- Look: dark glass, like the in-game controls ----
    // The website's dark colours (site/index.html).
    private val ink = Color.parseColor("#f1eff5")
    private val soft = Color.parseColor("#a9a3b3")
    private val red = Color.parseColor("#c8243a")
    private val accent = Color.parseColor("#3fc2a8") // the site's teal
    private val cardColor = Color.parseColor("#16141b")
    private val panelColor = Color.parseColor("#17151c")
    private val lineColor = Color.parseColor("#26232d")

    private fun glass(radius: Int = 18) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(Color.argb(235, Color.red(cardColor), Color.green(cardColor), Color.blue(cardColor)))
        setStroke(dp(1), lineColor)
    }

    private fun backdrop(): android.graphics.drawable.Drawable {
        val base = GradientDrawable().apply { setColor(Color.parseColor("#0f0e13")) }
        val glowTop = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = resources.displayMetrics.widthPixels * 0.9f
            setGradientCenter(0.1f, 0.0f)
            colors = intArrayOf(Color.argb(45, 63, 194, 168), Color.TRANSPARENT)
        }
        val glowBottom = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = resources.displayMetrics.widthPixels * 0.8f
            setGradientCenter(1.0f, 1.0f)
            colors = intArrayOf(Color.argb(40, 200, 36, 58), Color.TRANSPARENT)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(base, glowTop, glowBottom))
    }

    // The FanDex mark and name, as on the website.
    private fun logo(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ImageView(this).apply { setImageResource(R.drawable.fandex_logo) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        row.addView(TextView(this).apply {
            text = "FanDex"
            textSize = 26f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setTextColor(ink)
            setPadding(dp(12), 0, 0, 0)
        })
        return row
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Always the dark look, dialogs included.
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0f0e13")
        window.navigationBarColor = Color.parseColor("#0f0e13")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(8))
            background = backdrop()
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(logo(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Switch between a list and a grid of covers.
        head.addView(TextView(this).apply {
            fun label() { text = if (settings.getBoolean("grid", false)) "☰  List" else "▦  Grid" }
            label()
            textSize = 14f
            setTextColor(ink)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = glass(20)
            setOnClickListener { settings.edit().putBoolean("grid", !settings.getBoolean("grid", false)).apply(); label(); refresh() }
        })
        root.addView(head)
        root.addView(TextView(this).apply {
            text = "MY GAMES"
            textSize = 12f
            letterSpacing = 0.18f
            setTextColor(soft)
            setPadding(dp(2), dp(18), 0, dp(10))
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (primary) Color.WHITE else ink)
            background = if (primary) GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(red) } else glass(16)
            setOnClickListener { onClick() }
        }
        buttons.addView(button("+  Add game folder", true) { startAddFolder() },
            LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(10) })
        buttons.addView(button("Add .zip", false) { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
            LinearLayout.LayoutParams(0, dp(50), 1f))
        root.addView(buttons)

        // Performance mode, for every game (also in the in-game menu).
        val perfRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(panelColor); setStroke(dp(1), lineColor) }
        }
        val perfText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        perfText.addView(TextView(this).apply { text = "Performance mode"; textSize = 15f; setTypeface(typeface, Typeface.BOLD); setTextColor(ink) })
        perfText.addView(TextView(this).apply { text = "Smoother busy scenes on slower devices"; textSize = 12f; setTextColor(soft) })
        perfRow.addView(perfText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        perfRow.addView(android.widget.Switch(this).apply {
            isChecked = settings.getBoolean("perf", false)
            thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, Color.rgb(200, 198, 206)))
            trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Color.argb(115, 63, 194, 168), Color.argb(60, 255, 255, 255)))
            setOnCheckedChangeListener { _, on -> settings.edit().putBoolean("perf", on).apply() }
        })
        root.addView(perfRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        empty = TextView(this).apply {
            text = "No games yet. Add the folder of a game you downloaded (the one with Game.ini in it), or its .zip file."
            setTextColor(soft)
            textSize = 15f
            setPadding(0, dp(24), 0, 0)
        }
        root.addView(empty)
        list = GridView(this).apply {
            verticalSpacing = dp(8)
            horizontalSpacing = dp(10)
            setPadding(0, dp(16), 0, 0)
            clipToPadding = false
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        list.setOnItemClickListener { _, _, pos, _ -> play(games[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ -> options(games[pos]); true }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        CrashReport.showIfAny(this)
        offerRestoreOrBackUp()
    }

    // After a reinstall: bring back saves, games and settings. Otherwise keep
    // the backup up to date.
    private var restoreAsked = false
    private fun offerRestoreOrBackUp() {
        if (!Backup.hasAccess()) {
            // Fresh install: the backup can't be seen until file access is on.
            if (games.isEmpty() && !restoreAsked && !settings.getBoolean("askedAccessForRestore", false)) {
                restoreAsked = true
                settings.edit().putBoolean("askedAccessForRestore", true).apply()
                AlertDialog.Builder(this)
                    .setTitle("Had FanDex before?")
                    .setMessage("If you used FanDex on this device before, it can bring back your saves and games from its backup. It needs permission to read your files for that (FanDex needs this to play games from their folders too).")
                    .setPositiveButton("Allow access") { _, _ ->
                        runCatching {
                            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                        }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                        restoreAsked = false
                    }
                    .setNegativeButton("I'm new", null).show()
            }
            return
        }
        if (games.isEmpty() && Backup.exists() && !restoreAsked) {
            restoreAsked = true
            AlertDialog.Builder(this)
                .setTitle("Bring back your games?")
                .setMessage("FanDex found a backup of your saves, game list and settings on this device. Restore it?")
                .setPositiveButton("Restore") { _, _ ->
                    lifecycleScope.launch {
                        val (back, missing) = withContext(Dispatchers.IO) { Backup.restore(this@MainActivity) }
                        refresh()
                        val extra = if (missing > 0) " $missing game(s) FanDex had unpacked itself need adding again (your saves for them are kept)." else ""
                        Toast.makeText(this@MainActivity, "Restored $back game(s) and your saves.$extra", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Not now", null).show()
            return
        }
        if (games.isNotEmpty()) lifecycleScope.launch(Dispatchers.IO) { Backup.backup(this@MainActivity) }
    }

    // ---- Game pictures ----

    private fun iconFile(g: Game) = File(filesDir, "icons/${g.id}.png")

    private fun setIcon(g: Game, uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it) }
                    val side = 384
                    val scale = side.toFloat() / maxOf(bmp.width, bmp.height)
                    val small = android.graphics.Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true)
                    iconFile(g).apply { parentFile!!.mkdirs() }.outputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }.isSuccess
            }
            if (!ok) Toast.makeText(this@MainActivity, "That picture couldn't be opened.", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    // The game's picture, or a colour card with its initials.
    private fun picture(g: Game, w: Int, h: Int, textSize: Float): View {
        val f = iconFile(g)
        if (f.isFile) {
            android.graphics.BitmapFactory.decodeFile(f.path)?.let { bmp ->
                return ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.BLACK) }
                    layoutParams = LinearLayout.LayoutParams(w, h)
                }
            }
        }
        var hsh = 0
        g.title.forEach { hsh = (hsh * 31 + it.code) }
        val hue = ((hsh % 360) + 360) % 360f
        val initials = g.title.replace(Regex("^(Pokémon|Pokemon|Project)\\s*:?\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^A-Za-z0-9 ]"), "").split(" ").filter { it.isNotEmpty() }.take(2)
            .joinToString("") { it.first().uppercase() }
        return TextView(this).apply {
            text = initials
            setTextColor(Color.WHITE)
            this.textSize = textSize
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(dp(8), 0, 0, dp(4))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.30f)), Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.55f))
            )).apply { cornerRadius = dp(10).toFloat() }
            layoutParams = LinearLayout.LayoutParams(w, h)
        }
    }

    // Grid view: a cover card per game.
    private fun cover(g: Game): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(12))
            background = glass(18)
        }
        box.addView(picture(g, ViewGroup.LayoutParams.MATCH_PARENT, dp(100), 26f))
        box.addView(TextView(this).apply {
            text = g.title; textSize = 14f; setTypeface(typeface, Typeface.BOLD); maxLines = 2
            setTextColor(ink)
            setPadding(dp(4), dp(10), dp(4), 0)
        })
        return box
    }

    private fun refresh() {
        val grid = settings.getBoolean("grid", false)
        if (grid) { list.numColumns = GridView.AUTO_FIT; list.columnWidth = dp(150) } else list.numColumns = 1
        games = Library.load(this).sortedByDescending { it.played }
        empty.visibility = if (games.isEmpty()) View.VISIBLE else View.GONE
        list.adapter = object : BaseAdapter() {
            override fun getCount() = games.size
            override fun getItem(p: Int) = games[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View =
                if (settings.getBoolean("grid", false)) cover(games[p]) else row(games[p], p)
        }
    }

    private fun row(g: Game, index: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = glass(18)
        }
        row.addView(picture(g, dp(84), dp(54), 20f))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0) }
        text.addView(TextView(this).apply {
            this.text = g.title; textSize = 16f; setTypeface(typeface, Typeface.BOLD); maxLines = 2
            setTextColor(ink)
        })
        text.addView(TextView(this).apply {
            this.text = (if (g.played > 0) "Last played " + android.text.format.DateFormat.getDateFormat(this@MainActivity).format(g.played) else "Not played yet") +
                (if (g.screen == "wide") " · Widescreen" else "")
            textSize = 13f
            setTextColor(soft)
        })
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            this.text = "▶  Play"; setTextColor(Color.WHITE); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(red) }
        }, LinearLayout.LayoutParams(dp(84), dp(40)))
        return row
    }

    private fun play(g: Game) {
        if (!g.gameIni.parentFile!!.isDirectory) {
            Toast.makeText(this, "This game's folder can't be found. It may have been moved or deleted.", Toast.LENGTH_LONG).show()
            return
        }
        // Keep the game's pictures out of the phone's photo gallery.
        runCatching { File(g.dir, ".nomedia").let { if (!it.exists()) it.createNewFile() } }
        startActivity(Intent(this, GameActivity::class.java).putExtra("id", g.id))
    }

    private fun options(g: Game) {
        val wide = g.screen == "wide"
        AlertDialog.Builder(this)
            .setTitle(g.title)
            .setItems(arrayOf(
                if (wide) "Screen: switch to original shape" else "Screen: switch to widescreen (beta)",
                "Rename",
                "Change picture…",
                "Add to home screen",
                "Remove from My games",
            )) { _, which ->
                when (which) {
                    0 -> { g.screen = if (wide) "fit" else "wide"; Library.update(this, g); refresh() }
                    1 -> rename(g)
                    2 -> { iconFor = g; pickIcon.launch("image/*") }
                    3 -> addShortcut(g)
                    4 -> AlertDialog.Builder(this)
                        .setMessage(if (g.copied) "Remove ${g.title}? FanDex's copy of the game is deleted. Your saves are kept."
                            else "Remove ${g.title} from My games? The game's folder on your device isn't touched.")
                        .setPositiveButton("Remove") { _, _ -> Library.remove(this, g); refresh() }
                        .setNegativeButton("Cancel", null).show()
                }
            }.show()
    }

    private fun rename(g: Game) {
        val field = android.widget.EditText(this).apply { setText(g.title); setSelection(text.length) }
        val pad = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        AlertDialog.Builder(this)
            .setTitle("Rename")
            .setView(pad)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isNotEmpty()) { Library.update(this, g.copy(title = name)); refresh() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // A home-screen icon that starts this game straight away.
    private fun addShortcut(g: Game) {
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            Toast.makeText(this, "Your home screen doesn't support adding shortcuts.", Toast.LENGTH_LONG).show()
            return
        }
        val v = picture(g, dp(96), dp(96), 34f)
        v.measure(View.MeasureSpec.makeMeasureSpec(dp(96), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dp(96), View.MeasureSpec.EXACTLY))
        v.layout(0, 0, dp(96), dp(96))
        val bmp = android.graphics.Bitmap.createBitmap(dp(96), dp(96), android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        val intent = Intent(this, GameActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("id", g.id)
        val info = android.content.pm.ShortcutInfo.Builder(this, "game-${g.id}")
            .setShortLabel(g.title.take(24))
            .setIcon(android.graphics.drawable.Icon.createWithBitmap(bmp))
            .setIntent(intent)
            .build()
        sm.requestPinShortcut(info, null)
    }

    // ---- Adding a game folder: needs access to all files so the game runs where it is ----

    private fun hasFileAccess() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    private fun startAddFolder() {
        if (hasFileAccess()) {
            pickFolder.launch(null)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Allow access to your games")
            .setMessage("FanDex plays games straight from the folder you downloaded them to, so it needs permission to read your files. On the next screen, turn on \"Allow access to manage all files\", then come back.")
            .setPositiveButton("Open settings") { _, _ ->
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // A folder picked in the system picker, as a normal file path.
    private fun treeToPath(uri: Uri): File? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val parts = id.split(":", limit = 2)
        val vol = parts[0]
        val rel = parts.getOrElse(1) { "" }
        val base = if (vol.equals("primary", true)) Environment.getExternalStorageDirectory() else File("/storage/$vol")
        return if (rel.isEmpty()) base else File(base, rel)
    }

    private fun addFolder(uri: Uri) {
        val folder = treeToPath(uri)
        if (folder == null || !folder.isDirectory) {
            Toast.makeText(this, "FanDex couldn't open that folder. Try a folder in your device's storage.", Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val dir = withContext(Dispatchers.IO) { Library.findGameDir(folder) }
            if (dir == null) {
                AlertDialog.Builder(this@MainActivity).setTitle("No game found")
                    .setMessage("There's no Game.ini in ${folder.name}. Pick the game's own folder: the one with Game.ini, Data and Graphics inside.")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val title = withContext(Dispatchers.IO) { Library.titleOf(dir) }
            if (Library.load(this@MainActivity).any { it.dir == dir.absolutePath }) {
                Toast.makeText(this@MainActivity, "$title is already in My games.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Library.update(this@MainActivity, Game(Library.newId(title), title, dir.absolutePath, copied = false))
            Toast.makeText(this@MainActivity, "Added $title", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    // ---- Adding a .zip: unpacked into FanDex's own storage ----

    private fun addZip(uri: Uri) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val label = TextView(this).apply { text = "Unpacking…"; setPadding(0, 0, 0, dp(10)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(8)); addView(label); addView(bar) }
        val dlg = AlertDialog.Builder(this).setTitle("Adding game").setView(box).setCancelable(false).show()
        val total = runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        lifecycleScope.launch {
            val dest = File(filesDir, "games/zip-" + System.currentTimeMillis().toString(36))
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    unzip(uri, dest, Charsets.UTF_8, total) { done, name ->
                        runOnUiThread {
                            if (total > 0) { bar.isIndeterminate = false; bar.max = 1000; bar.progress = (done * 1000 / total).toInt() }
                            label.text = "Unpacking… ${name.substringAfterLast('/')}"
                        }
                    }
                }.recoverCatching {
                    // Older Japanese-made games often have Shift-JIS file names.
                    dest.deleteRecursively()
                    unzip(uri, dest, Charset.forName("Shift_JIS"), total) { _, _ -> }
                }
            }
            dlg.dismiss()
            result.onFailure {
                dest.deleteRecursively()
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't add this file")
                    .setMessage("It may not be a .zip, or it may be damaged. For .rar files, unpack them first and use Add game folder.\n\n(${it.message})")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val dir = withContext(Dispatchers.IO) { Library.findGameDir(dest, 4) }
            if (dir == null) {
                dest.deleteRecursively()
                AlertDialog.Builder(this@MainActivity).setTitle("No game found")
                    .setMessage("This .zip doesn't contain a Game.ini, so it isn't an RPG Maker XP game FanDex can play.")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val title = withContext(Dispatchers.IO) { Library.titleOf(dir) }
            Library.update(this@MainActivity, Game(Library.newId(title), title, dir.absolutePath, copied = true))
            Toast.makeText(this@MainActivity, "Added $title", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun unzip(uri: Uri, dest: File, charset: Charset, total: Long, progress: (Long, String) -> Unit) {
        dest.mkdirs()
        val root = dest.canonicalPath + File.separator
        val counting = contentResolver.openInputStream(uri) ?: error("can't open the file")
        var read = 0L
        val counter = object : java.io.FilterInputStream(counting.buffered(1 shl 16)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read += it }
            override fun read(): Int = super.read().also { if (it >= 0) read++ }
        }
        ZipInputStream(counter, charset).use { zip ->
            val buf = ByteArray(1 shl 16)
            var last = 0L
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(dest, e.name.replace('\\', '/'))
                if (!out.canonicalPath.startsWith(root)) continue // skip unsafe paths
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { o ->
                    while (true) {
                        val n = zip.read(buf)
                        if (n <= 0) break
                        o.write(buf, 0, n)
                    }
                }
                if (read - last > (1 shl 20)) { last = read; progress(read, e.name) }
            }
        }
    }
}
