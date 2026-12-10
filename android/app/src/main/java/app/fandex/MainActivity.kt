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
import android.widget.ListView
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

    private lateinit var list: ListView
    private lateinit var empty: TextView
    private var games: List<Game> = emptyList()

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addFolder(uri)
    }
    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addZip(uri)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) Color.rgb(241, 239, 245) else Color.rgb(20, 18, 26)
        val soft = if (dark) Color.rgb(169, 163, 179) else Color.rgb(95, 90, 104)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(8))
        }
        root.addView(TextView(this).apply {
            text = "FanDex"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
        })
        root.addView(TextView(this).apply {
            text = "My games"
            textSize = 15f
            setTextColor(soft)
            setPadding(0, dp(2), 0, dp(14))
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) Color.WHITE else ink)
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                if (primary) setColor(Color.rgb(200, 36, 58)) else { setColor(Color.TRANSPARENT); setStroke(dp(1), soft) }
            }
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { onClick() }
        }
        buttons.addView(button("Add game folder", true) { startAddFolder() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) })
        buttons.addView(button("Add .zip", false) { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
            LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(buttons)

        // Performance mode, for every game (also in the in-game menu).
        val settings = getSharedPreferences("fandex-settings", MODE_PRIVATE)
        val perf = android.widget.Switch(this).apply {
            text = "Performance mode — smoother busy scenes on slower devices"
            textSize = 14f
            setTextColor(ink)
            isChecked = settings.getBoolean("perf", false)
            setOnCheckedChangeListener { _, on -> settings.edit().putBoolean("perf", on).apply() }
            setPadding(0, dp(14), 0, 0)
        }
        root.addView(perf)

        empty = TextView(this).apply {
            text = "No games yet. Add the folder of a game you downloaded (the one with Game.ini in it), or its .zip file."
            setTextColor(soft)
            textSize = 15f
            setPadding(0, dp(24), 0, 0)
        }
        root.addView(empty)
        list = ListView(this).apply {
            divider = null
            dividerHeight = dp(8)
            setPadding(0, dp(16), 0, 0)
            clipToPadding = false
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
    }

    private fun refresh() {
        games = Library.load(this).sortedByDescending { it.played }
        empty.visibility = if (games.isEmpty()) View.VISIBLE else View.GONE
        list.adapter = object : BaseAdapter() {
            override fun getCount() = games.size
            override fun getItem(p: Int) = games[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View = row(games[p], p)
        }
    }

    private fun row(g: Game, index: Int): View {
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val card = if (index % 2 == 0) (if (dark) Color.rgb(22, 20, 27) else Color.WHITE)
            else (if (dark) Color.rgb(28, 26, 35) else Color.rgb(241, 238, 246))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(card)
                setStroke(dp(1), if (dark) Color.rgb(38, 35, 45) else Color.rgb(231, 228, 236))
            }
        }
        // A colour card with the game's initials, like the website.
        var h = 0
        g.title.forEach { h = (h * 31 + it.code) }
        val hue = ((h % 360) + 360) % 360f
        val initials = g.title.replace(Regex("^(Pokémon|Pokemon|Project)\\s*:?\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^A-Za-z0-9 ]"), "").split(" ").filter { it.isNotEmpty() }.take(2)
            .joinToString("") { it.first().uppercase() }
        row.addView(TextView(this).apply {
            text = initials
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(dp(8), 0, 0, dp(4))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.30f)), Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.55f))
            )).apply { cornerRadius = dp(10).toFloat() }
        }, LinearLayout.LayoutParams(dp(84), dp(54)))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0) }
        text.addView(TextView(this).apply {
            this.text = g.title; textSize = 16f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (dark) Color.rgb(241, 239, 245) else Color.rgb(20, 18, 26))
        })
        text.addView(TextView(this).apply {
            this.text = (if (g.played > 0) "Last played " + android.text.format.DateFormat.getDateFormat(this@MainActivity).format(g.played) else "Not played yet") +
                (if (g.screen == "wide") " · Widescreen" else "")
            textSize = 13f
            setTextColor(if (dark) Color.rgb(169, 163, 179) else Color.rgb(95, 90, 104))
        })
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            this.text = "Play"; setTextColor(Color.WHITE); textSize = 15f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.rgb(200, 36, 58)) }
        }, LinearLayout.LayoutParams(dp(76), dp(42)))
        return row
    }

    private fun play(g: Game) {
        if (!g.gameIni.parentFile!!.isDirectory) {
            Toast.makeText(this, "This game's folder can't be found. It may have been moved or deleted.", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(Intent(this, GameActivity::class.java).putExtra("id", g.id))
    }

    private fun options(g: Game) {
        val wide = g.screen == "wide"
        AlertDialog.Builder(this)
            .setTitle(g.title)
            .setItems(arrayOf(
                if (wide) "Screen: switch to original shape" else "Screen: switch to widescreen (beta)",
                "Remove from My games",
            )) { _, which ->
                when (which) {
                    0 -> { g.screen = if (wide) "fit" else "wide"; Library.update(this, g); refresh() }
                    1 -> AlertDialog.Builder(this)
                        .setMessage(if (g.copied) "Remove ${g.title}? FanDex's copy of the game is deleted. Your saves are kept."
                            else "Remove ${g.title} from My games? The game's folder on your device isn't touched.")
                        .setPositiveButton("Remove") { _, _ -> Library.remove(this, g); refresh() }
                        .setNegativeButton("Cancel", null).show()
                }
            }.show()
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
