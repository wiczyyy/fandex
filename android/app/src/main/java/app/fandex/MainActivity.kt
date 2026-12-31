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
    private lateinit var tabMine: TextView
    private lateinit var tabBrowse: TextView
    private lateinit var mineView: View
    private lateinit var browseView: View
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
    private val pickSaves = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SaveTransfer.fromFile(uri)
    }
    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addZip(uri)
    }
    // "Update from a zip" on one game. Its id is kept in the settings, so it
    // survives Android closing FanDex while the file picker is open.
    private val pickUpdateZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = settings.getString("zipFor", null)
        settings.edit().remove("zipFor").apply()
        val g = Library.load(this).firstOrNull { it.id == id }
        if (uri != null && g != null) updateFromZip(g, uri)
    }

    // "Add extra files" on one game, kept the same way.
    private val pickExtrasZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = settings.getString("extrasFor", null)
        settings.edit().remove("extrasFor").apply()
        val g = Library.load(this).firstOrNull { it.id == id }
        if (uri != null && g != null) addExtras(g, uri)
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
    private lateinit var mineButtons: LinearLayout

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
        Reporter.lightModeForSlowPhones(this)
        window.statusBarColor = Color.parseColor("#0f0e13")
        window.navigationBarColor = Color.parseColor("#0f0e13")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(4))
            background = backdrop()
        }
        // One slim glass bar: logo, My games | Browse, and small icon buttons.
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.argb(140, 20, 18, 25)); setStroke(dp(1), Color.argb(26, 255, 255, 255)) }
        }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.fandex_logo); setOnClickListener { Support.show(this@MainActivity) } }, LinearLayout.LayoutParams(dp(26), dp(26)))
        val narrow = resources.displayMetrics.widthPixels / resources.displayMetrics.density < 480
        if (!narrow) head.addView(TextView(this).apply {
            text = "FanDex"; textSize = 16f; setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD)); setTextColor(ink)
            setPadding(dp(8), 0, dp(10), 0)
        })
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.argb(90, 0, 0, 0)) }
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        fun tab(label: String) = TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(if (narrow) 9 else 12), dp(6), dp(if (narrow) 9 else 12), dp(6))
        }
        tabMine = tab("My games"); tabBrowse = tab("Browse")
        seg.addView(tabMine); seg.addView(tabBrowse)
        tabMine.setOnClickListener { showTab(false) }
        tabBrowse.setOnClickListener { showTab(true) }
        head.addView(seg)
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        fun iconButton(icon: Int, desc: String, fill: Int? = null, tint: Int = ink, onClick: (ImageView) -> Unit) = ImageView(this).apply {
            setImageResource(icon); setColorFilter(tint)
            val ip = if (narrow) 6 else 7
            setPadding(dp(ip), dp(ip), dp(ip), dp(ip))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(fill ?: Color.argb(18, 255, 255, 255)); setStroke(dp(1), fill ?: Color.argb(20, 255, 255, 255))
            }
            contentDescription = desc
            tooltipText = desc
            setOnClickListener { onClick(this) }
            setOnLongClickListener { Toast.makeText(this@MainActivity, desc, Toast.LENGTH_SHORT).show(); true }
        }
        mineButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Phones: slightly smaller buttons and gaps, so the heart isn't cut off.
        val btn = dp(if (narrow) 30 else 34)
        val gap = dp(if (narrow) 4 else 6)
        fun add(v: View, into: LinearLayout) = into.addView(v, LinearLayout.LayoutParams(btn, btn).apply { marginStart = gap })
        add(iconButton(R.drawable.ic_folder_plus, "Add game folder", fill = red, tint = Color.WHITE) { startAddFolder() }, mineButtons)
        add(iconButton(R.drawable.ic_zip, "Add a .zip, .rar or .7z") { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/x-rar-compressed", "application/vnd.rar", "application/x-7z-compressed", "application/octet-stream")) }, mineButtons)
        head.addView(mineButtons)
        // Performance mode, for every game (also in the in-game menu): teal when on.
        fun perfTint() = if (settings.getBoolean("perf", false)) accent else Color.argb(160, 241, 239, 245)
        add(iconButton(R.drawable.ic_bolt, "Performance mode: smoother busy scenes on slower devices", tint = perfTint()) { v ->
            val on = !settings.getBoolean("perf", false)
            settings.edit().putBoolean("perf", on).apply()
            v.setColorFilter(perfTint())
            Toast.makeText(this, if (on) "Performance mode on" else "Performance mode off", Toast.LENGTH_SHORT).show()
        }, head)
        // Grid of covers or a list.
        fun gridIcon() = if (settings.getBoolean("grid", false)) R.drawable.ic_list else R.drawable.ic_grid
        add(iconButton(gridIcon(), "Grid or list") { v ->
            settings.edit().putBoolean("grid", !settings.getBoolean("grid", false)).apply()
            v.setImageResource(gridIcon()); refresh()
        }, head)
        // Made by Wiczy: Discord, Ko-fi, GitHub (Patreon is hidden for now)
        head.addView(iconButton(R.drawable.ic_heart, "About and support FanDex", tint = Color.rgb(0xFF, 0x5A, 0x6E)) { Support.show(this) },
            LinearLayout.LayoutParams(btn, btn).apply { marginStart = gap })
        root.addView(head)
        val mine = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mineView = mine

        empty = TextView(this).apply {
            text = "No games yet. Tap the red folder button at the top to add a game you downloaded (the folder with Game.ini in it), or the zip button to add its .zip file."
            setTextColor(soft)
            textSize = 15f
            setPadding(0, dp(24), 0, 0)
        }
        mine.addView(empty)
        list = GridView(this).apply {
            verticalSpacing = dp(8)
            horizontalSpacing = dp(10)
            setPadding(0, dp(8), 0, 0)
            clipToPadding = false
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
        }
        mine.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(mine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        browseView = buildBrowse()
        root.addView(browseView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // Version and maker, small at the very bottom (both tabs).
        val appVer = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        root.addView(TextView(this).apply {
            text = "FanDex $appVer · Made by Wiczy · Check for updates"; textSize = 11.5f; setTextColor(soft); alpha = 0.85f
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(4))
            setOnClickListener { checkForAppUpdate(manual = true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        showTab(settings.getBoolean("browseTab", false))
        setContentView(root)

        list.setOnItemClickListener { _, _, pos, _ -> play(games[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ -> options(games[pos]); true }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        CrashReport.showIfAny(this)
        Reporter.pendingSpeedCheck(this)
        Welcome.refresh()
        offerRestoreOrBackUp()
        checkPendingDownload()
        checkForAppUpdate()
    }

    // ---- FanDex updating itself ----

    private var updateChecked = false

    // Opening FanDex asks about updates; coming back from a game doesn't.
    // Leaving FanDex itself (home screen, another app) for 30 minutes or more
    // counts as opening it again, since Android often keeps it in memory.
    private var inGame = false
    private var leftAt = 0L
    override fun onStop() {
        super.onStop()
        if (!inGame && !isChangingConfigurations) leftAt = System.currentTimeMillis()
    }
    private var waitingForInstallPermission: Updater.Release? = null

    private fun checkForAppUpdate(manual: Boolean = false) {
        if (manual) { inGame = false; updateChecked = false }
        waitingForInstallPermission?.let { r ->
            waitingForInstallPermission = null
            if (Updater.canInstall(this)) downloadAppUpdate(r)
            return
        }
        // Checked each time FanDex opens or comes back on screen, and always
        // asked about, so nobody stays on an old version by accident.
        val back = inGame
        inGame = false
        if (!back && leftAt > 0 && System.currentTimeMillis() - leftAt > 30 * 60_000L) updateChecked = false
        leftAt = 0
        if (back || updateChecked) return
        updateChecked = true
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Updater.check(this@MainActivity) }
            if (r == null) {
                if (manual) Toast.makeText(this@MainActivity, "You have the newest FanDex.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            settings.edit().putLong("appUpdateCheckedAt", System.currentTimeMillis()).apply()
            if (isFinishing) return@launch
            AlertDialog.Builder(this@MainActivity)
                .setTitle("FanDex ${r.name} is ready")
                .setMessage("A new version of FanDex is out. Update now? Your games, saves and settings stay as they are.")
                .setPositiveButton("Update") { _, _ ->
                    if (Updater.canInstall(this@MainActivity)) downloadAppUpdate(r)
                    else AlertDialog.Builder(this@MainActivity)
                        .setTitle("One-time setting")
                        .setMessage("Android needs you to allow FanDex to install its own updates. Turn on \"Allow from this source\" on the next screen, then come back.")
                        .setPositiveButton("Open setting") { _, _ -> waitingForInstallPermission = r; Updater.askToAllowInstalls(this@MainActivity) }
                        .setNegativeButton("Cancel", null).show()
                }
                .setNegativeButton("Later", null).show()
        }
    }

    private fun downloadAppUpdate(r: Updater.Release) {
        val (dlg, bar, label) = progressDialog("Updating FanDex", "Downloading FanDex ${r.name}…")
        lifecycleScope.launch {
            val apk = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.download(this@MainActivity, r) { done, total ->
                        runOnUiThread { showProgress(bar, label, "Downloading FanDex ${r.name}…", done, total) }
                    }
                }.getOrNull()
            }
            dlg.dismiss()
            if (apk == null) { Toast.makeText(this@MainActivity, "Couldn't download the update. Try again later.", Toast.LENGTH_LONG).show(); return@launch }
            runCatching { Updater.install(this@MainActivity, apk) }
                .onFailure { Toast.makeText(this@MainActivity, "Couldn't open the installer.", Toast.LENGTH_LONG).show() }
        }
    }

    private fun progressDialog(title: String, text: String): Triple<AlertDialog, ProgressBar, TextView> {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val label = TextView(this).apply { this.text = text; setPadding(0, 0, 0, dp(10)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(8)); addView(label); addView(bar) }
        return Triple(AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(false).show(), bar, label)
    }

    private fun showProgress(bar: ProgressBar, label: TextView, text: String, done: Long, total: Long) {
        val mb = "%.1f".format(done / 1048576.0)
        if (total > 0) {
            bar.isIndeterminate = false; bar.max = 1000; bar.progress = (done * 1000 / total).toInt()
            label.text = "$text\n$mb of ${"%.1f".format(total / 1048576.0)} MB"
        } else label.text = "$text\n$mb MB"
    }

    // ---- Downloading games straight into FanDex ----

    @Volatile private var cancelFetch = false

    private fun fetchGame(g: CatGame, url: String, updating: Game?) {
        cancelFetch = false
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val label = TextView(this).apply { text = "Starting the download…"; setPadding(0, 0, 0, dp(10)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(8)); addView(label); addView(bar) }
        val dlg = AlertDialog.Builder(this).setTitle(if (updating != null) "Updating ${updating.title}" else "Downloading ${g.name}")
            .setView(box).setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancelFetch = true }.show()
        val what = updating?.title ?: g.name
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !settings.getBoolean("askedNotify", false)) {
            settings.edit().putBoolean("askedNotify", true).apply()
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41) }
        }
        KeepAlive.start(this, "Downloading $what")
        val prog: (Long, Long) -> Unit = { done, total ->
            runOnUiThread { showProgress(bar, label, "Downloading…", done, total) }
            val pct = if (total > 0) (done * 100 / total).toInt() else -1
            KeepAlive.progress(this@MainActivity, "Downloading $what",
                if (total > 0) "${done / 1048576} of ${total / 1048576} MB" else "${done / 1048576} MB", pct)
        }
        lifecycleScope.launch {
            var result = withContext(Dispatchers.IO) {
                runCatching { Downloader.fetch(url, File(cacheDir, "downloads"), prog, { cancelFetch }) }
            }
            // A page that shows its link only to a real browser: open it in a
            // hidden one, then download from the link it shows.
            if (result.exceptionOrNull() is Downloader.NeedsBrowser && !cancelFetch) {
                label.text = "Opening the download page…"
                val found = kotlinx.coroutines.suspendCancellableCoroutine<WebResolve.Found?> { c ->
                    WebResolve.find(this@MainActivity, url) { f -> if (c.isActive) c.resumeWith(Result.success(f)) }
                }
                if (found != null && !cancelFetch) result = withContext(Dispatchers.IO) {
                    runCatching { Downloader.fetch(found, File(cacheDir, "downloads"), prog, { cancelFetch }) }
                }
            }
            dlg.dismiss()
            if (result.isFailure) KeepAlive.stop(this@MainActivity)
            else KeepAlive.progress(this@MainActivity, "Adding $what", "Unpacking…", -1)
            val file = result.getOrElse { e ->
                if (e is InterruptedException) return@launch
                val (plain, detail) = Downloader.explain(e)
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't download it here")
                    .setMessage("FanDex couldn't download this file itself.\n\n$plain\n\nOpen the download in your browser instead? FanDex picks it up from your Downloads.\n\n(For a bug report: $detail)")
                    .setPositiveButton("Open in browser") { _, _ -> startDownload(g, url, updating) }
                    .setNegativeButton("Cancel", null).show()
                return@launch
            }
            if (updating != null) applyUpdate(updating, Uri.fromFile(file), deleteAfter = file)
            else { pendingCatalogId = g.id; showTab(false); addZip(Uri.fromFile(file), deleteAfter = file) }
        }
    }

    // Put a new version of a game in place of the old one. Saves are backed up
    // first and never removed: the new files go over the old ones, and the game
    // keeps its id, so its saves, settings and picture stay with it.
    // `unpacked`: the new version, when it has been unpacked already.
    private fun applyUpdate(g: Game, zip: Uri, deleteAfter: File? = null, unpacked: File? = null, catalogId: String? = null) {
        val (dlg, bar, label) = progressDialog("Updating ${g.title}", "Backing up your saves…")
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lifecycleScope.launch {
            var begun = false
            var newTitle: String? = null
            val error = withContext(Dispatchers.IO) {
                val tmp = unpacked ?: File(filesDir, "games/update-" + System.currentTimeMillis().toString(36))
                runCatching {
                    // No backup, no update.
                    val note = SaveBackup.run(this@MainActivity, g)
                    android.util.Log.i("FanDex", "Update of ${g.id}: saves $note")
                    if (note.startsWith("failed")) error("your saves couldn't be backed up")
                    if (Backup.hasAccess()) Backup.backup(this@MainActivity)
                    if (unpacked == null) {
                        runOnUiThread { label.text = "Unpacking…" }
                        val total = sizeOf(zip)
                        if (isRarOr7z(zip)) unarchive(zip, tmp) { _, name -> runOnUiThread { label.text = "Unpacking… ${name.substringAfterLast('/')}" } }
                        else unzipAny(zip, tmp, total) { done, _ -> runOnUiThread { showProgress(bar, label, "Unpacking…", done, total) } }
                    }
                    val newDir = Library.findGameDir(tmp, 4) ?: error("the new version has no Game.ini")
                    runOnUiThread { label.text = "Putting the new version in place…"; bar.isIndeterminate = true }
                    newTitle = GameFiles.title(newDir)
                    GameFiles.keepTitle(File(g.dir), newDir)
                    GameFiles.merge(newDir, File(g.dir)) { begun = true }
                }.exceptionOrNull().also {
                    tmp.deleteRecursively()
                    deleteAfter?.delete()
                }
            }
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dlg.dismiss()
            KeepAlive.stop(this@MainActivity)
            if (error != null) {
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't update ${g.title}")
                    .setMessage((if (begun) "It stopped partway, so the game may not start until you update it again. Your saves are safe."
                        else "The old version is still there and your saves are safe.") + "\n\n(${error.message})")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            g.added = System.currentTimeMillis()
            if (g.catalogId == null && catalogId != null) g.catalogId = catalogId
            Library.update(this@MainActivity, g)
            // The game keeps its old title line (see GameFiles.keepTitle), so
            // remember what the new version calls itself for the next zip.
            settings.edit().remove("pendingUpdate").putString("zipTitle.${g.id}", newTitle).apply()
            refresh()
            Toast.makeText(this@MainActivity, "Updated ${g.title}. Your saves are kept.", Toast.LENGTH_LONG).show()
            if (catalogId != null) patchesFor(catalogId).takeIf { it.isNotEmpty() }?.let { applyPatches(g.title, File(g.dir), it) }
        }
    }

    private fun patchesFor(catId: String?) =
        catId?.let { id -> (catalog.ifEmpty { Catalog.cached(this) }).firstOrNull { it.id == id }?.patch }.orEmpty()

    private fun sizeOf(uri: Uri): Long = if (uri.scheme == "file") File(uri.path ?: "").length()
        else runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L

    // The title in a .zip's Game.ini, read without unpacking the whole file.
    // Null for .rar and .7z, or when the zip can't be opened this way.
    private fun peekTitle(uri: Uri): String? =
        if (uri.scheme == "file") GameFiles.titleInZip(uri.path ?: "")
        else runCatching { contentResolver.openFileDescriptor(uri, "r")?.use { GameFiles.titleInZip("/proc/self/fd/${it.fd}") } }.getOrNull()

    // The games in My games with this title in their own Game.ini.
    private fun sameTitle(title: String?): List<Game> {
        val k = GameFiles.key(title)
        if (k.isEmpty()) return emptyList()
        return Library.load(this).filter { g ->
            GameFiles.key(GameFiles.title(File(g.dir)) ?: g.title) == k || GameFiles.key(settings.getString("zipTitle.${g.id}", null)) == k
        }.sortedByDescending { it.played }
    }

    // Puts a second part or a patch (a zip without a whole game in it) into a
    // game: unpack, say what is in it, then move the files over.
    private fun addExtras(g: Game, zip: Uri?, unpacked: File? = null) {
        lifecycleScope.launch {
            if (zip != null && withContext(Dispatchers.IO) { peekTitle(zip) } != null) { updateFromZip(g, zip); return@launch }
            val tmp = unpacked ?: File(filesDir, "games/extras-" + System.currentTimeMillis().toString(36))
            val fail = { m: String ->
                Thread { tmp.deleteRecursively() }.start()
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't add the files").setMessage(m).setPositiveButton("OK", null).show()
            }
            if (zip != null) {
                val (dlg, bar, label) = progressDialog("Adding files to ${g.title}", "Unpacking…")
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val e = withContext(Dispatchers.IO) {
                    runCatching {
                        val total = sizeOf(zip)
                        if (isRarOr7z(zip)) unarchive(zip, tmp) { _, name -> runOnUiThread { label.text = "Unpacking… ${name.substringAfterLast('/')}" } }
                        else unzipAny(zip, tmp, total) { done, _ -> runOnUiThread { showProgress(bar, label, "Unpacking…", done, total) } }
                    }.exceptionOrNull()
                }
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                dlg.dismiss()
                if (e != null) { fail("It may not be a .zip, .rar or .7z, or it may be damaged. ${g.title} wasn't changed.\n\n(${e.message})"); return@launch }
            }
            val found = withContext(Dispatchers.IO) { GameFiles.extrasRoot(tmp, File(g.dir))?.let { it to GameFiles.extras(it.first, it.second) } }
            if (found == null || found.second.files == 0) {
                fail("FanDex can't tell where these files belong: there's no Audio, Graphics or Data folder in the zip. ${g.title} wasn't changed."); return@launch
            }
            val (where, x) = found
            UpdateScreen.askExtras(this@MainActivity, g, x, { putExtras(g, tmp, where.first, where.second, x.files) }, { Thread { tmp.deleteRecursively() }.start() })
        }
    }

    private fun putExtras(g: Game, tmp: File, from: File, to: File, count: Int) {
        val (dlg, bar, _) = progressDialog("Adding files to ${g.title}", "Putting the files in place…")
        bar.isIndeterminate = true
        lifecycleScope.launch {
            var begun = false
            val e = withContext(Dispatchers.IO) {
                runCatching {
                    if (to == File(g.dir)) GameFiles.keepTitle(to, from)
                    GameFiles.merge(from, to) { begun = true }
                }.exceptionOrNull().also { tmp.deleteRecursively() }
            }
            dlg.dismiss()
            if (e != null) {
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't add the files")
                    .setMessage((if (begun) "It stopped partway. Try adding the same zip again." else "${g.title} wasn't changed.") + " Your saves are safe.\n\n(${e.message})")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            g.added = System.currentTimeMillis()
            Library.update(this@MainActivity, g)
            refresh()
            Toast.makeText(this@MainActivity, "Added ${"%,d".format(count)} ${if (count == 1) "file" else "files"} to ${g.title}.", Toast.LENGTH_LONG).show()
        }
    }

    // One game's "Update from a zip": the same as the catalog's update, with a
    // question first when the zip says it is another game.
    private fun updateFromZip(g: Game, uri: Uri) {
        lifecycleScope.launch {
            val (title, same) = withContext(Dispatchers.IO) { peekTitle(uri).let { it to sameTitle(it) } }
            if (title == null || same.any { it.id == g.id }) applyUpdate(g, uri)
            else UpdateScreen.askOther(this@MainActivity, g, title, { applyUpdate(g, uri) }, {})
        }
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
                    .setNegativeButton("I'm new") { _, _ -> Welcome.show(this) }.show()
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

    // ---- My games and the catalog: updates and suggestions ----

    private var pendingCatalogId: String? = null
    private var catalogForBadges: List<CatGame> = emptyList()
    private var catalogFetched = false

    private fun norm(t: String) = t.lowercase().replace(Regex("pok[eé]mon"), "").replace(Regex("[^a-z0-9]"), "")

    // Match each game with the catalog by name (once), and keep the list fresh.
    private fun linkToCatalog() {
        if (catalogForBadges.isEmpty()) catalogForBadges = Catalog.cached(this)
        if (!catalogFetched) {
            catalogFetched = true
            lifecycleScope.launch {
                val fresh = withContext(Dispatchers.IO) { Catalog.fetch(this@MainActivity) }
                if (fresh != null) { catalogForBadges = fresh; catalog = fresh; refresh(); showCatalog() }
            }
        }
        if (catalogForBadges.isEmpty()) return
        for (g in games) {
            if (g.catalogId != null || g.own) continue
            val n = norm(g.title)
            if (n.length < 3) continue
            val hit = catalogForBadges.firstOrNull { norm(it.name) == n }
                ?: catalogForBadges.firstOrNull { val c = norm(it.name); c.length >= 4 && (n.contains(c) || c.contains(n)) }
            if (hit != null) { g.catalogId = hit.id; Library.update(this, g) }
        }
    }

    private fun catalogGame(g: Game) = g.catalogId?.let { id -> catalogForBadges.firstOrNull { it.id == id } }

    // The developer updated the game after it was added here.
    private fun updateFor(g: Game): CatGame? {
        val c = catalogGame(g) ?: return null
        val upd = c.upd ?: return null
        val t = runCatching { java.time.LocalDate.parse(upd).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull() ?: return null
        return if (t > g.added) c else null
    }

    private fun badge(text: String, warm: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 11f
        setPadding(dp(8), dp(2), dp(8), dp(2))
        setTextColor(if (warm) Color.parseColor("#f0b35a") else soft)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            if (warm) setColor(Color.parseColor("#3a2b10")) else { setColor(Color.TRANSPARENT); setStroke(dp(1), lineColor) }
        }
        setOnClickListener { onClick() }
    }

    // Suggest a game for the catalog: a ready-filled suggestion on GitHub.
    private fun suggest(g: Game) {
        val dir = File(g.dir)
        val names = dir.list()?.map { it.lowercase() } ?: emptyList()
        val engine = when {
            File(dir, "Data/Scripts").isDirectory || names.any { it.startsWith("ruby") && it.endsWith(".dll") } -> "Pokémon Essentials (made for mkxp-z)"
            names.any { it.startsWith("rgss") } -> "RPG Maker XP / Pokémon Essentials"
            else -> "Not sure"
        }
        val body = listOf(
            "Please add this game to the FanDex catalog.", "",
            "Name: ${g.title}",
            "Engine: $engine",
            "Folder name: ${dir.name}",
            "Plays in the FanDex app: " + (if (g.played > 0) "yes, I've played it" else "not tried yet"), "",
            "Where to download it (link, if you know it):",
            "Developer or game page (if you know it):",
        ).joinToString("\n")
        val url = "https://github.com/wiczyyy/fandex/issues/new?title=" + Uri.encode("Suggest a game: ${g.title}") + "&body=" + Uri.encode(body)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    // ---- Browse: the website's catalog ----

    private var catalog: List<CatGame> = emptyList()
    private var query = ""
    private val chipFilters = HashSet<String>()
    private lateinit var browseGrid: GridView
    private lateinit var browseNote: TextView

    private fun showTab(browse: Boolean) {
        settings.edit().putBoolean("browseTab", browse).apply()
        mineView.visibility = if (browse) View.GONE else View.VISIBLE
        browseView.visibility = if (browse) View.VISIBLE else View.GONE
        for ((t, on) in listOf(tabMine to !browse, tabBrowse to browse)) {
            t.setTextColor(if (on) Color.WHITE else soft)
            t.background = if (on) GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(red) } else null
        }
        if (::mineButtons.isInitialized) mineButtons.visibility = if (browse) View.GONE else View.VISIBLE
        if (browse) {
            if (catalog.isEmpty() && catalogForBadges.isNotEmpty()) catalog = catalogForBadges
            if (catalog.isEmpty()) loadCatalog() else showCatalog()
        }
    }

    private fun loadCatalog() {
        catalog = Catalog.cached(this)
        showCatalog()
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { Catalog.fetch(this@MainActivity) }
            if (fresh != null) { catalog = fresh; showCatalog() }
            else if (catalog.isEmpty()) browseNote.text = "Couldn't reach the FanDex website. Check your internet connection, then switch tabs to try again."
        }
    }

    private fun buildBrowse(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        box.addView(searchRow)
        searchRow.addView(TextView(this).apply {
            text = "⇅  Sort"; textSize = 13f; setTextColor(ink)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = glass(14)
            setOnClickListener { pickSort() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        searchRow.addView(android.widget.EditText(this).apply {
            hint = "Search games"
            setHintTextColor(soft)
            setTextColor(ink)
            textSize = 14f
            isSingleLine = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(panelColor); setStroke(dp(1), lineColor) }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { query = e.toString().trim().lowercase(); showCatalog() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }, 0, LinearLayout.LayoutParams(0, -2, 1f))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        val chipViews = ArrayList<Pair<String, TextView>>()
        fun paintChips() {
            val cur = settings.getString("browseCat", "recent")
            for ((key, v) in chipViews) {
                val on = key == cur
                v.setTextColor(if (on) Color.WHITE else soft)
                v.background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    if (on) setColor(red) else { setColor(Color.TRANSPARENT); setStroke(dp(1), lineColor) }
                }
            }
        }
        for ((key, label) in listOf("recent" to "Recently updated", "complete" to "Complete", "dev" to "In development",
                "plays" to "Plays in FanDex", "all" to "All")) {
            val v = TextView(this).apply {
                text = label; textSize = 12f
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { settings.edit().putString("browseCat", key).apply(); paintChips(); showCatalog() }
            }
            chipViews.add(key to v)
            chips.addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        paintChips()
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        browseNote = TextView(this).apply { setTextColor(soft); textSize = 13f; setPadding(dp(2), dp(10), 0, 0) }
        box.addView(browseNote)
        browseGrid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(150)
            verticalSpacing = dp(8)
            horizontalSpacing = dp(8)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(0, dp(8), 0, 0)
            clipToPadding = false
            adapter = browseAdapter
            setOnItemClickListener { _, _, pos, _ -> browseShown.getOrNull(pos)?.let { showGamePage(it) } }
            // Safety net: if the list ever comes up empty after a scroll, put it back.
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: android.widget.AbsListView, state: Int) {
                    if (state == android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE && v.childCount == 0 && browseShown.isNotEmpty()) {
                        v.setSelection(minOf(v.firstVisiblePosition, browseShown.size - 1).coerceAtLeast(0))
                        browseAdapter.notifyDataSetChanged()
                    }
                }
                override fun onScroll(v: android.widget.AbsListView, first: Int, visible: Int, total: Int) {}
            })
        }
        box.addView(browseGrid, LinearLayout.LayoutParams(-1, 0, 1f))
        return box
    }

    private fun showCatalog() {
        if (!::browseGrid.isInitialized) return
        val recent = java.time.LocalDate.now().minusDays(90).toString()
        val cat = settings.getString("browseCat", "recent")
        val sort = settings.getString("browseSort", "updated")
        val shown = catalog.filter { g ->
            (query.isEmpty() || g.name.lowercase().contains(query) || g.by.lowercase().contains(query)) &&
                when (cat) {
                    "recent" -> (g.upd ?: "") >= recent
                    "complete" -> g.status == "Complete"
                    "dev" -> g.status != "Complete"
                    "plays" -> g.plays
                    else -> true
                }
        }.let { list ->
            when (sort) {
                "name" -> list.sortedBy { it.name.replace(Regex("^Pokémon\\s+"), "").lowercase() }
                "release" -> list.sortedByDescending { it.rel ?: "" }
                "tested" -> list.sortedWith(compareByDescending<CatGame> { it.tested?.first == "works" }.thenByDescending { it.upd ?: "" })
                else -> list.sortedByDescending { it.upd ?: "" }
            }
        }
        val sortName = mapOf("updated" to "newest updates first", "release" to "newest releases first", "name" to "A to Z", "tested" to "tested first")[sort] ?: ""
        browseNote.text = if (catalog.isEmpty()) "Loading games…" else "${shown.size} games · $sortName"
        // Only touch the list when what it shows has changed, and start from the
        // top when it does (replacing it mid-scroll could leave it blank).
        if (shown.map { it.id } != browseShown.map { it.id }) {
            browseShown = shown
            browseAdapter.notifyDataSetChanged()
            if (shown.isNotEmpty()) browseGrid.setSelection(0)
        }
    }

    private var browseShown: List<CatGame> = emptyList()
    private val browseAdapter = object : BaseAdapter() {
        override fun getCount() = browseShown.size
        override fun getItem(p: Int) = browseShown[p]
        override fun getItemId(p: Int) = (browseShown.getOrNull(p)?.id ?: "").hashCode().toLong()
        override fun hasStableIds() = true
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View = catCard(browseShown[p])
    }

    private fun pickSort() {
        val keys = listOf("updated", "release", "name", "tested")
        val names = arrayOf("Last updated", "Newest release", "Name, A to Z", "Tested in FanDex first")
        AlertDialog.Builder(this)
            .setTitle("Sort by")
            .setSingleChoiceItems(names, keys.indexOf(settings.getString("browseSort", "updated")).coerceAtLeast(0)) { d, i ->
                settings.edit().putString("browseSort", keys[i]).apply(); showCatalog(); d.dismiss()
            }.show()
    }

    // A picture from the website, or the coloured initials card while it loads.
    private fun catPicture(g: CatGame, w: Int, h: Int, textSize: Float): View {
        val frame = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(w, h) }
        frame.addView(picture(Game(g.id, g.name, "", false), -1, -1, textSize), FrameLayout.LayoutParams(-1, -1))
        val url = g.cover ?: return frame
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.TRANSPARENT) }
        }
        frame.addView(img, FrameLayout.LayoutParams(-1, -1))
        val now = Catalog.coverNow(url)
        if (now != null) img.setImageBitmap(now)
        else lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { Catalog.cover(this@MainActivity, url) }
            if (bmp != null) img.setImageBitmap(bmp)
        }
        return frame
    }

    private fun catCard(g: CatGame): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(10)); background = glass(16) }
        box.addView(catPicture(g, -1, dp(92), 24f))
        box.addView(TextView(this).apply {
            text = g.name.replace(Regex("^Pokémon\\s+"), ""); textSize = 13f; setTypeface(typeface, Typeface.BOLD); maxLines = 2
            setTextColor(ink); setPadding(dp(4), dp(8), dp(4), 0)
        })
        box.addView(TextView(this).apply {
            val ok = g.tested?.first == "works"
            text = if (ok) "✓ Tested" else g.upd?.let { "Updated " + it } ?: g.status
            textSize = 11f
            setTextColor(if (ok) Color.parseColor("#8fe3d2") else soft)
            setPadding(dp(4), dp(2), dp(4), 0)
        })
        return box
    }

    private fun showGamePage(g: CatGame, updating: Game? = null) {
        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(24)) }
        page.addView(TextView(this).apply {
            text = "‹  Browse"; textSize = 14f; setTextColor(soft); setPadding(0, 0, 0, dp(10))
            setOnClickListener { dialog.dismiss() }
        })
        page.addView(catPicture(g, -1, dp(170), 34f))
        page.addView(TextView(this).apply { text = g.name; textSize = 22f; setTypeface(typeface, Typeface.BOLD); setTextColor(ink); setPadding(0, dp(14), 0, 0) })
        page.addView(TextView(this).apply { text = listOf("by " + g.by, g.engine).filter { it.isNotBlank() }.joinToString(" · "); textSize = 13f; setTextColor(soft) })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        fun chip(t: String, good: Boolean = false) = chips.addView(TextView(this).apply {
            text = t; textSize = 12f; setPadding(dp(12), dp(5), dp(12), dp(5))
            setTextColor(if (good) Color.parseColor("#8fe3d2") else soft)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); if (good) setColor(Color.parseColor("#11302b")) else { setColor(Color.TRANSPARENT); setStroke(dp(1), lineColor) } }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        if (g.tested?.first == "works") chip("✓ Tested in FanDex", true)
        if (g.status.isNotBlank()) chip(g.status)
        chip(listOfNotNull(g.ver.takeIf { it.isNotBlank() }?.let { "v$it" }, g.upd).joinToString(" · ").ifEmpty { "Version not listed" })
        page.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        page.addView(TextView(this).apply { text = g.blurb; textSize = 15f; setTextColor(Color.parseColor("#d9d5e0")); setLineSpacing(0f, 1.25f); setPadding(0, dp(12), 0, 0) })
        g.tested?.second?.takeIf { it.isNotBlank() }?.let { note ->
            page.addView(TextView(this).apply { text = note; textSize = 13f; setTextColor(soft); setPadding(0, dp(8), 0, 0) })
        }
        if (!g.plays) page.addView(TextView(this).apply {
            text = "This game isn't made with Pokémon Essentials, so it doesn't play in FanDex yet."
            textSize = 13f; setTextColor(Color.parseColor("#f0b35a")); setPadding(0, dp(10), 0, 0)
        })
        val links = if (g.dl.isNotEmpty()) g.dl else listOf("Game page (${g.src})" to g.link)
        val fetchable = links.firstOrNull { Downloader.canFetch(it.second) }
        if (updating != null) {
            page.addView(TextView(this).apply { text = "UPDATE"; textSize = 11f; letterSpacing = 0.14f; setTextColor(soft); setPadding(0, dp(18), 0, dp(6)) })
            page.addView(TextView(this).apply {
                text = if (fetchable != null) "⟳  Update ${updating.title} now" else "⟳  Update ${updating.title}"
                textSize = 15f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.parseColor("#0f0e13"))
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(accent) }
                setOnClickListener {
                    if (fetchable != null) { dialog.dismiss(); fetchGame(g, fetchable.second, updating) }
                    else startDownload(g, links.first().second, updating)
                }
            }, LinearLayout.LayoutParams(-1, -2))
            page.addView(TextView(this).apply {
                text = (if (fetchable != null) "FanDex downloads the new version and puts it in place. " else "This game's download is on a site FanDex can't fetch from, so it opens in your browser. Once it's downloaded, FanDex puts it in place. ") +
                    "Your saves are kept, and backed up first."
                textSize = 12f; setTextColor(soft); setPadding(0, dp(8), 0, 0)
            })
        }
        page.addView(TextView(this).apply { text = "DOWNLOAD"; textSize = 11f; letterSpacing = 0.14f; setTextColor(soft); setPadding(0, dp(18), 0, dp(6)) })
        val pageOnly = g.launcher == null && fetchable == null && updating == null
        when {
            g.launcher != null -> page.addView(TextView(this).apply {
                text = "PC launcher only. ${g.launcher} Play it on PC with the creator's launcher."
                textSize = 13f; setTextColor(Color.parseColor("#f0b35a")); setPadding(0, 0, 0, dp(6))
            })
            pageOnly -> page.addView(TextView(this).apply {
                text = "The creator only offers this game on their own page. Tap below, download it there, then come back: FanDex finds it in your Downloads and adds it."
                textSize = 13f; setTextColor(ink); setPadding(0, 0, 0, dp(6))
            })
        }
        if (g.patch.isNotEmpty()) page.addView(TextView(this).apply {
            text = "This game needs " + (if (g.patch.size > 1) "${g.patch.size} patches" else "a patch") + " on top of the download (" +
                g.patch.joinToString(", ") { it.first } + "). FanDex adds " + (if (g.patch.size > 1) "them" else "it") + " by itself after the game."
            textSize = 13f; setTextColor(soft); setPadding(0, 0, 0, dp(6))
        })
        links.forEachIndexed { i, (label, url) ->
            val inApp = Downloader.canFetch(url)
            page.addView(TextView(this).apply {
                text = (if (inApp) "⤓  " else "↗  ") + label
                textSize = 14f; setTypeface(typeface, Typeface.BOLD)
                val main = i == 0 && updating == null && g.launcher == null
                setTextColor(if (main) Color.WHITE else ink)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = if (main) GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(red) } else glass(14)
                setOnClickListener { if (inApp) { dialog.dismiss(); fetchGame(g, url, null) } else startDownload(g, url) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        page.addView(TextView(this).apply {
            text = "⤓ downloads straight into FanDex. ↗ opens the developer's page in your browser: when the file lands in your Downloads, FanDex offers to add it."
            textSize = 12f; setTextColor(soft); setPadding(0, dp(12), 0, 0)
        })
        if (g.link.isNotBlank()) page.addView(TextView(this).apply {
            text = "More about this game on ${g.src} ›"; textSize = 13f; setTextColor(accent); setPadding(0, dp(12), 0, 0)
            setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(g.link))) } }
        })
        val scroll = android.widget.ScrollView(this).apply { background = backdrop(); addView(page) }
        dialog.setContentView(scroll)
        dialog.show()
    }

    // ---- Picking up a downloaded game ----

    private fun startDownload(g: CatGame, url: String, updating: Game? = null) {
        settings.edit().putString("pendingGame", g.id).putString("pendingName", g.name)
            .putString("pendingUpdate", updating?.id)
            .putLong("pendingSince", System.currentTimeMillis()).apply()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "No browser found to open the download.", Toast.LENGTH_LONG).show() }
    }

    // After a download from Browse: look in Downloads for a new .zip or .rar.
    private fun checkPendingDownload() {
        val since = settings.getLong("pendingSince", 0)
        val name = settings.getString("pendingName", null) ?: return
        if (since == 0L || System.currentTimeMillis() - since > 6 * 3600_000L) return
        if (!Backup.hasAccess()) return
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val found = dl.listFiles()?.filter {
            it.isFile && it.lastModified() >= since - 60_000 && !it.name.endsWith(".crdownload") && !it.name.endsWith(".part") &&
                Regex("\\.(zip|rar|7z)$", RegexOption.IGNORE_CASE).containsMatchIn(it.name)
        }?.maxByOrNull { it.lastModified() } ?: return
        settings.edit().remove("pendingSince").apply()
        val isZip = true // .zip, .rar and .7z all open now
        val upd = settings.getString("pendingUpdate", null)?.let { id -> games.firstOrNull { it.id == id } }
        if (upd != null && isZip) {
            AlertDialog.Builder(this)
                .setTitle("Update ${upd.title}?")
                .setMessage("FanDex found ${found.name} in your Downloads. Put it in place of the old version? Your saves are kept.")
                .setPositiveButton("Update") { _, _ -> applyUpdate(upd, Uri.fromFile(found)) }
                .setNegativeButton("Not now", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Add $name to My games?")
            .setMessage(if (isZip) "FanDex found ${found.name} in your Downloads." else "FanDex found ${found.name} in your Downloads. FanDex can't open .rar files yet: unpack it with a file manager, then use Add game folder.")
            .setPositiveButton(if (isZip) "Add" else "OK") { _, _ ->
                if (isZip) { pendingCatalogId = settings.getString("pendingGame", null); showTab(false); addZip(Uri.fromFile(found)) }
            }
            .setNegativeButton(if (isZip) "Not now" else "Close", null).show()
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
        updateFor(g)?.let { upd -> box.addView(updateButton(upd, g), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) }
        return box
    }

    // One clear button on the game itself: tap, confirm, and FanDex updates it.
    private fun updateButton(upd: CatGame, g: Game) = TextView(this).apply {
        text = "⟳  Update" + (upd.ver.takeIf { it.isNotBlank() }?.let { " to v$it" } ?: "")
        textSize = 14f; setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor("#0f0e13"))
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(9), dp(16), dp(9))
        background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(Color.parseColor("#f0b35a")) }
        setOnClickListener { quickUpdate(upd, g) }
    }

    private fun quickUpdate(upd: CatGame, g: Game) {
        val links = if (upd.dl.isNotEmpty()) upd.dl else listOf("Game page (${upd.src})" to upd.link)
        val fetchable = links.firstOrNull { Downloader.canFetch(it.second) }
        if (fetchable == null) { showGamePage(upd, g); return }  // that page explains the browser step
        AlertDialog.Builder(this)
            .setTitle("Update ${g.title}?")
            .setMessage("FanDex downloads the new version and puts it in place. Your saves are kept and backed up first.")
            .setPositiveButton("Update") { _, _ -> fetchGame(upd, fetchable.second, g) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun refresh() {
        val grid = settings.getBoolean("grid", false)
        if (grid) { list.numColumns = GridView.AUTO_FIT; list.columnWidth = dp(150) } else list.numColumns = 1
        games = Library.load(this).sortedByDescending { it.played }
        linkToCatalog()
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
            // Two copies of the same game: the time too, to tell them apart.
            val twin = games.any { it.id != g.id && GameFiles.key(it.title) == GameFiles.key(g.title) }
            this.text = (if (g.played > 0) "Last played " + (if (twin) UpdateScreen.moment(this@MainActivity, g.played) else android.text.format.DateFormat.getDateFormat(this@MainActivity).format(g.played)) else "Not played yet") +
                (if (g.screen == "wide") " · Widescreen" else "")
            textSize = 13f
            setTextColor(soft)
        })
        val upd = updateFor(g)
        when {
            upd != null -> text.addView(updateButton(upd, g),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            g.catalogId == null && !g.own && catalogForBadges.isNotEmpty() -> text.addView(badge("Not in the catalog · Suggest it", false) { suggest(g) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }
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
        inGame = true
        startActivity(Intent(this, Engine.activity(this, g)).putExtra("id", g.id))
    }

    private fun options(g: Game) {
        val wide = g.screen == "wide"
        AlertDialog.Builder(this)
            .setTitle(g.title)
            .setItems(arrayOf<CharSequence>(
                if (wide) "Screen: switch to original shape" else "Screen: switch to widescreen (beta)",
                "Rename",
                "Change picture…",
                "Add to home screen",
                "Send saves to another device",
                "Get saves from another device",
                "Save backups…",
                "Bring back old saves…",
                "Update from a zip…",
                "Add extra files (part 2 or patch)…",
                if (Engine.useNative(this, g)) "Engine: new (fast). Tap to use the old one" else if (Engine.available(this)) "Engine: old. Tap to use the new (fast) one" else "Engine: old (the only one in this build)",
                if (g.own) "Not my own game (show catalog badges)" else if (g.catalogId == null) "This is my own game" else "See it in the catalog",
                android.text.SpannableString("Remove from My games").apply {
                    setSpan(android.text.style.ForegroundColorSpan(Color.parseColor("#E05A6E")), 0, length, 0)
                },
            )) { _, which ->
                when (which) {
                    0 -> { g.screen = if (wide) "fit" else "wide"; Library.update(this, g); refresh() }
                    1 -> rename(g)
                    2 -> { iconFor = g; pickIcon.launch("image/*") }
                    3 -> addShortcut(g)
                    4 -> SaveTransfer.send(this, g)
                    5 -> SaveTransfer.get(this, g, { pickSaves.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) })
                    6 -> SaveBackupScreen.show(this, g)
                    7 -> OldSavesScreen.show(this, g)
                    8 -> {
                        settings.edit().putString("zipFor", g.id).apply()
                        pickUpdateZip.launch(arrayOf("*/*"))
                    }
                    9 -> {
                        settings.edit().putString("extrasFor", g.id).apply()
                        pickExtrasZip.launch(arrayOf("*/*"))
                    }
                    10 -> if (Engine.available(this)) {
                        val toNative = !Engine.useNative(this, g)
                        Engine.setNative(this, g, toNative)
                        Toast.makeText(this, if (toNative) "${g.title} will use the new engine." else "${g.title} will use the old engine.", Toast.LENGTH_LONG).show()
                    }
                    11 -> when {
                        g.own -> { g.own = false; Library.update(this, g); refresh() }
                        g.catalogId == null -> { g.own = true; Library.update(this, g); refresh() }
                        else -> catalogGame(g)?.let { showGamePage(it) }
                    }
                    12 -> AlertDialog.Builder(this)
                        .setMessage(if (g.copied) "Remove ${g.title}? FanDex's copy of the game is deleted. Your saves are kept: if you add it again, use \"Bring back old saves\" in its options."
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

    // A game with the same title is already here: ask before unpacking when the
    // title can be read straight from the zip, otherwise right after unpacking.
    private fun addZip(uri: Uri, deleteAfter: File? = null) {
        val catId = pendingCatalogId.also { pendingCatalogId = null }
        lifecycleScope.launch {
            val (title, same) = withContext(Dispatchers.IO) { peekTitle(uri).let { it to sameTitle(it) } }
            if (same.isEmpty()) { unpackNew(uri, deleteAfter, catId, ask = title == null); return@launch }
            KeepAlive.stop(this@MainActivity)
            UpdateScreen.ask(this@MainActivity, same,
                update = { g -> applyUpdate(g, uri, deleteAfter, catalogId = catId) },
                separate = { unpackNew(uri, deleteAfter, catId, ask = false) },
                cancel = { deleteAfter?.delete() })
        }
    }

    private fun unpackNew(uri: Uri, deleteAfter: File?, catId: String?, ask: Boolean) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val label = TextView(this).apply { text = "Unpacking…"; setPadding(0, 0, 0, dp(10)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(8)); addView(label); addView(bar) }
        val dlg = AlertDialog.Builder(this).setTitle("Adding game").setView(box).setCancelable(false).show()
        val total = runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        lifecycleScope.launch {
            val dest = File(filesDir, "games/zip-" + System.currentTimeMillis().toString(36))
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (isRarOr7z(uri)) unarchive(uri, dest) { done, name ->
                        runOnUiThread { label.text = "Unpacking… ${name.substringAfterLast('/')}" }
                    } else
                    unzipAny(uri, dest, total) { done, name ->
                        runOnUiThread {
                            if (total > 0) { bar.isIndeterminate = false; bar.max = 1000; bar.progress = (done * 1000 / total).toInt() }
                            label.text = "Unpacking… ${name.substringAfterLast('/')}"
                        }
                    }
                }
            }
            dlg.dismiss()
            KeepAlive.stop(this@MainActivity)
            deleteAfter?.delete()
            result.onFailure {
                dest.deleteRecursively()
                AlertDialog.Builder(this@MainActivity).setTitle("Couldn't add this file")
                    .setMessage("It may not be a .zip, .rar or .7z, or it may be damaged.\n\n(${it.message})")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val dir = withContext(Dispatchers.IO) { Library.findGameDir(dest, 4) }
            if (dir == null) {
                // A second part or a patch? Offer to put it into a game.
                val mine = Library.load(this@MainActivity)
                if (mine.isNotEmpty() && withContext(Dispatchers.IO) { mine.any { GameFiles.extrasRoot(dest, File(it.dir)) != null } }) {
                    UpdateScreen.askNoGame(this@MainActivity, mine, { addExtras(it, null, unpacked = dest) }, { Thread { dest.deleteRecursively() }.start() })
                    return@launch
                }
                dest.deleteRecursively()
                AlertDialog.Builder(this@MainActivity).setTitle("No game found")
                    .setMessage("This file doesn't contain a Game.ini, so it isn't an RPG Maker XP game FanDex can play. (Some download links give only an update or an installer, not the game.)")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val title = withContext(Dispatchers.IO) { Library.titleOf(dir) }
            val add = {
                Library.update(this@MainActivity, Game(Library.newId(title), title, dir.absolutePath, copied = true,
                    catalogId = catId))
                Toast.makeText(this@MainActivity, "Added $title", Toast.LENGTH_SHORT).show()
                refresh()
                patchesFor(catId).takeIf { it.isNotEmpty() }?.let { applyPatches(title, dir, it) }
                Unit
            }
            val same = if (ask) withContext(Dispatchers.IO) { sameTitle(GameFiles.title(dir)) } else emptyList()
            if (same.isEmpty()) { add(); return@launch }
            UpdateScreen.ask(this@MainActivity, same,
                update = { g -> applyUpdate(g, uri, unpacked = dest, catalogId = catId) },
                separate = add,
                cancel = { kotlin.concurrent.thread { dest.deleteRecursively() } })
        }
    }

    // Download each patch and put its files on top of the game, in order.
    private fun applyPatches(title: String, gameDir: File, patches: List<Pair<String, String>>) {
        cancelFetch = false
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val label = TextView(this).apply { text = "Starting…"; setPadding(0, 0, 0, dp(10)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(8)); addView(label); addView(bar) }
        val dlg = AlertDialog.Builder(this).setTitle("Adding $title's patch").setView(box).setCancelable(false)
            .setNegativeButton("Skip") { _, _ -> cancelFetch = true }.show()
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    for ((name, url) in patches) {
                        runOnUiThread { label.text = "Downloading $name…" }
                        val file = Downloader.fetch(url, File(cacheDir, "downloads"), { done, total ->
                            runOnUiThread { showProgress(bar, label, "Downloading $name…", done, total) }
                        }, { cancelFetch })
                        val tmp = File(filesDir, "games/patch-" + System.currentTimeMillis().toString(36))
                        try {
                            runOnUiThread { label.text = "Adding $name…"; bar.isIndeterminate = true }
                            if (isRarOr7z(Uri.fromFile(file))) unarchive(Uri.fromFile(file), tmp) { _, _ -> }
                            else unzipAny(Uri.fromFile(file), tmp, file.length()) { _, _ -> }
                            patchRoot(tmp).copyRecursively(gameDir, overwrite = true)
                        } finally {
                            tmp.deleteRecursively(); file.delete()
                        }
                    }
                }.exceptionOrNull()
            }
            dlg.dismiss()
            if (error != null && error !is InterruptedException) {
                AlertDialog.Builder(this@MainActivity).setTitle("Patch not added")
                    .setMessage("$title was added, but FanDex couldn't add its patch (${error.message}). The game still plays, without the patch's fixes.")
                    .setPositiveButton("OK", null).show()
            } else if (error == null) Toast.makeText(this@MainActivity, "Patch added to $title", Toast.LENGTH_SHORT).show()
        }
    }

    // The folder in an unpacked patch that lines up with the game's own folder:
    // the shallowest one holding game folders like Data or Graphics.
    private fun patchRoot(dir: File): File {
        val marks = setOf("data", "graphics", "audio", "scripts", "fonts", "game.ini", "plugins")
        var level = listOf(dir)
        repeat(4) {
            level.firstOrNull { d -> d.listFiles()?.any { it.name.lowercase() in marks } == true }?.let { return it }
            level = level.flatMap { d -> d.listFiles()?.filter { it.isDirectory }.orEmpty() }
        }
        return dir
    }

    // .rar (RAR4 and RAR5) and .7z files, unpacked with libarchive.
    private fun isRarOr7z(uri: Uri): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { s ->
            val h = ByteArray(6); val n = s.read(h)
            n >= 4 && (String(h, 0, 4, Charsets.ISO_8859_1) == "Rar!" ||
                (n == 6 && h.contentEquals(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C))))
        } ?: false
    }.getOrDefault(false)

    private fun unarchive(uri: Uri, dest: File, progress: (Long, String) -> Unit) {
        try {
            unarchiveLibarchive(uri, dest, progress)
        } catch (e: Exception) {
            // libarchive can't read some RAR5 archives (Pokemon Decay's: its
            // quick-open header is too big for it). RARLAB's own UnRAR can.
            if (!isRar(uri) || !Unrar.available) throw e
            dest.deleteRecursively()
            val direct = if (uri.scheme == "file") uri.path?.let { File(it) }?.takeIf { it.isFile } else null
            val temp = File(cacheDir, "unrar-in.rar")
            val file = direct ?: temp.also { t ->
                contentResolver.openInputStream(uri)?.use { i -> t.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                    ?: error("can't open the file")
            }
            try {
                Unrar.unpack(file, dest, progress)
            } finally {
                if (direct == null) temp.delete()
            }
        }
    }

    private fun isRar(uri: Uri): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { s ->
            val h = ByteArray(4)
            s.read(h) == 4 && String(h, Charsets.ISO_8859_1) == "Rar!"
        } ?: false
    }.getOrDefault(false)

    private fun unarchiveLibarchive(uri: Uri, dest: File, progress: (Long, String) -> Unit) {
        dest.mkdirs()
        val root = dest.canonicalPath + File.separator
        val pfd = contentResolver.openFileDescriptor(uri, "r") ?: error("can't open the file")
        pfd.use {
            val a = me.zhanghai.android.libarchive.Archive.readNew()
            try {
                me.zhanghai.android.libarchive.Archive.readSupportFilterAll(a)
                me.zhanghai.android.libarchive.Archive.readSupportFormatAll(a)
                me.zhanghai.android.libarchive.Archive.readOpenFd(a, pfd.fd, 1L shl 16)
                val buf = java.nio.ByteBuffer.allocateDirect(1 shl 16)
                val bytes = ByteArray(1 shl 16)
                var written = 0L
                var last = 0L
                while (true) {
                    val e = me.zhanghai.android.libarchive.Archive.readNextHeader(a)
                    if (e == 0L) break
                    val raw = me.zhanghai.android.libarchive.ArchiveEntry.pathnameUtf8(e)
                        ?: me.zhanghai.android.libarchive.ArchiveEntry.pathname(e)?.let { String(it, Charsets.UTF_8) } ?: continue
                    val name = raw.replace('\\', '/')
                    val out = File(dest, name)
                    if (!out.canonicalPath.startsWith(root)) { me.zhanghai.android.libarchive.Archive.readDataSkip(a); continue }
                    val type = me.zhanghai.android.libarchive.ArchiveEntry.filetype(e) and me.zhanghai.android.libarchive.ArchiveEntry.AE_IFMT
                    if (type == me.zhanghai.android.libarchive.ArchiveEntry.AE_IFDIR) { out.mkdirs(); continue }
                    if (type != me.zhanghai.android.libarchive.ArchiveEntry.AE_IFREG) { me.zhanghai.android.libarchive.Archive.readDataSkip(a); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        while (true) {
                            buf.clear()
                            me.zhanghai.android.libarchive.Archive.readData(a, buf)
                            buf.flip()
                            val n = buf.remaining()
                            if (n <= 0) break
                            buf.get(bytes, 0, n)
                            o.write(bytes, 0, n)
                            written += n
                        }
                    }
                    if (written - last > (1 shl 20)) { last = written; progress(written, name) }
                }
            } finally {
                runCatching { me.zhanghai.android.libarchive.Archive.free(a) }
            }
        }
    }

    // Zip file names come in different text formats: today's standard
    // (UTF-8), Shift-JIS from older Japanese-made games, and the old Windows
    // format (code page 437) that Spanish and other games zipped with
    // Windows' own tool use for names like "Gráficos" ("MALFORMED" errors).
    private fun unzipAny(uri: Uri, dest: File, total: Long, progress: (Long, String) -> Unit) {
        val sets = listOf(Charsets.UTF_8, Charset.forName("Shift_JIS"),
            runCatching { Charset.forName("IBM437") }.getOrDefault(Charsets.ISO_8859_1))
        var err: Throwable? = null
        for ((i, cs) in sets.withIndex()) {
            if (i > 0) dest.deleteRecursively()
            try { unzip(uri, dest, cs, total, progress); return } catch (e: Exception) { err = e }
        }
        throw err ?: IllegalStateException("can't unpack")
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
