package app.fandex

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Moving a game's saves to another device. "Send saves" zips them, uploads
// the zip and shows a 6-digit code (kept on the server for 24 hours), or
// shares the zip as a file. "Get saves" downloads by code, or opens a shared
// file; the saves already here are backed up first.
object SaveTransfer {
    private const val SERVER = "https://fandex-bot.novacandywicz.workers.dev/saves"
    private const val MAX_TOTAL = 24L shl 20
    private const val MARK = "fandex-saves.txt"

    private fun saveFiles(root: File): List<File> =
        root.walkTopDown()
            .onEnter { it.name != "fandex-companion" }
            .filter { it.isFile && it.length() in 1..(32L shl 20) }
            .toList()

    fun zip(act: Activity, game: Game): ByteArray? {
        val src = Setup.savesDir(act, game)
        val files = saveFiles(src)
        if (files.isEmpty()) return null
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry(MARK)); z.write("FanDex saves\n${game.title}\n".toByteArray()); z.closeEntry()
            for (f in files) {
                z.putNextEntry(ZipEntry(f.relativeTo(src).path.replace('\\', '/')).apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // Puts the zip's files into the game's saves (after backing up what's there).
    // Returns how many files were placed, or -1 if it isn't a saves zip.
    fun unzip(act: Activity, game: Game, input: InputStream): Int {
        SaveBackup.run(act, game)
        val dest = Setup.savesDir(act, game).canonicalFile
        var n = 0
        var total = 0L
        var marked = false
        val staged = mutableListOf<Pair<File, ByteArray>>()
        ZipInputStream(input).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val bytes = z.readBytes()
                total += bytes.size
                if (total > MAX_TOTAL) return -1
                if (e.name == MARK) { marked = true; continue }
                val to = File(dest, e.name).canonicalFile
                if (!to.path.startsWith(dest.path + File.separator)) continue // stay inside the saves folder
                staged += to to bytes
            }
        }
        if (!marked || staged.isEmpty()) return -1
        for ((to, bytes) in staged) { to.parentFile?.mkdirs(); to.writeBytes(bytes); n++ }
        return n
    }

    private fun upload(data: ByteArray, game: Game): String? = runCatching {
        val c = URL(SERVER).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("Content-Type", "application/zip")
        c.setRequestProperty("x-game", game.title.filter { it.code in 32..126 }.take(80))
        c.setFixedLengthStreamingMode(data.size)
        c.outputStream.use { it.write(data) }
        if (c.responseCode != 200) return@runCatching null
        JSONObject(c.inputStream.bufferedReader().readText()).getString("code")
    }.getOrNull()

    private fun download(code: String): ByteArray? = runCatching {
        val c = URL("$SERVER/$code").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        if (c.responseCode != 200) return@runCatching null
        c.inputStream.use { it.readBytes() }
    }.getOrNull()

    // ---- Screens ----

    class Kit(val act: Activity) {
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun round(fill: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
            cornerRadius = dp(r).toFloat(); setColor(fill); if (stroke != null) setStroke(dp(1), stroke)
        }
        val soft = Color.rgb(0xA5, 0x9F, 0xB3)
        val teal = Color.rgb(0x3F, 0xC8, 0xA8)
        val line = Color.argb(40, 255, 255, 255)
        val dialog = Dialog(act)
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.argb(240, 0x16, 0x12, 0x1C), 18, line)
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }
        fun title(t: String) = TextView(act).apply { text = t; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        fun body(t: String, size: Float = 13.5f, center: Boolean = false) = TextView(act).apply {
            text = t; textSize = size; setTextColor(soft); setLineSpacing(0f, 1.1f); if (center) gravity = Gravity.CENTER
        }
        fun button(label: String, main: Boolean, onTap: () -> Unit) = TextView(act).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setPadding(0, dp(13), 0, dp(13))
            background = if (main) round(Color.rgb(0x8E, 0x1E, 0x33), 26, Color.rgb(0xE0, 0x4A, 0x5E))
                else round(Color.rgb(0x28, 0x25, 0x30), 26, Color.argb(60, 255, 255, 255))
            setOnClickListener { onTap() }
        }
        fun gap(h: Int) = View(act).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }
        fun show() {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setContentView(ScrollView(act).apply { addView(card) })
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(minOf(act.resources.displayMetrics.widthPixels - dp(32), dp(420)), WindowManager.LayoutParams.WRAP_CONTENT)
            dialog.show()
        }
    }

    fun send(act: Activity, game: Game, closed: (() -> Unit)? = null) {
        val k = Kit(act)
        k.dialog.setOnDismissListener { closed?.invoke() }
        k.card.addView(k.title("Send saves"))
        k.card.addView(k.body("${game.title} · on this device"))
        val big = TextView(act).apply {
            textSize = 44f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, k.dp(22), 0, k.dp(6)); text = "······"
        }
        val spin = ProgressBar(act).apply { isIndeterminate = true }
        val note1 = k.body("Getting a code…", 14.5f, true)
        val note2 = k.body("Works for 24 hours, then it's deleted", 12.5f, true).apply { visibility = View.INVISIBLE }
        k.card.addView(big); k.card.addView(spin); k.card.addView(note1); k.card.addView(note2)
        k.card.addView(k.gap(22))
        k.card.addView(k.button("Share as a file instead", false) { shareFile(act, game) })
        k.card.addView(k.body("Quick Share, Nearby Share, Drive…", 12.5f, true).apply { setPadding(0, k.dp(8), 0, 0) })
        k.card.addView(k.gap(20))
        k.card.addView(k.button("Done", true) { k.dialog.dismiss() })
        k.show()
        Thread {
            val data = zip(act, game)
            val code = if (data == null) null else upload(data, game)
            act.runOnUiThread {
                spin.visibility = View.GONE
                when {
                    data == null -> { big.text = "—"; note1.text = "No saves for this game yet. Play it and save first." }
                    code == null -> { big.text = "—"; note1.text = "Couldn't reach FanDex's server. Check your internet, or share as a file instead." }
                    else -> {
                        big.text = code.substring(0, 3) + " " + code.substring(3)
                        note1.text = "Type this code on your other device"
                        note2.visibility = View.VISIBLE
                    }
                }
            }
        }.start()
    }

    private fun shareFile(act: Activity, game: Game) {
        val data = zip(act, game)
        if (data == null) {
            android.widget.Toast.makeText(act, "No saves for this game yet.", android.widget.Toast.LENGTH_LONG).show(); return
        }
        val dir = File(act.cacheDir, "saves-out").apply { deleteRecursively(); mkdirs() }
        val name = game.title.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "Game" } + " saves.zip"
        val f = File(dir, name).apply { writeBytes(data) }
        val uri = FileProvider.getUriForFile(act, act.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        act.startActivity(Intent.createChooser(send, "Send ${game.title} saves"))
    }

    // openFile is called when "Open a saves file" is tapped; MainActivity
    // launches the picker and hands the result to fromFile().
    private var pending: ((Uri) -> Unit)? = null

    fun fromFile(uri: Uri) { pending?.invoke(uri); pending = null }

    // after: called once saves were put in (the game restarts); closed: the
    // window was closed without that.
    fun get(act: Activity, game: Game, openFile: () -> Unit, after: (() -> Unit)? = null, closed: (() -> Unit)? = null) {
        val k = Kit(act)
        var succeeded = false
        k.dialog.setOnDismissListener { if (!succeeded) closed?.invoke() }
        k.card.addView(k.title("Get saves"))
        k.card.addView(k.body("${game.title} · from another device"))
        k.card.addView(k.gap(18))
        val field = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            textSize = 30f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            letterSpacing = 0.3f; hint = "6-digit code"; setHintTextColor(Color.argb(90, 255, 255, 255))
            background = k.round(Color.rgb(0x1A, 0x17, 0x20), 16, k.teal)
            setPadding(0, k.dp(14), 0, k.dp(14))
        }
        k.card.addView(field)
        k.card.addView(k.gap(14))
        val result = k.body("", 13.5f, true).apply { visibility = View.GONE; setPadding(0, k.dp(12), 0, 0) }
        fun done(n: Int) {
            result.visibility = View.VISIBLE
            if (n > 0) {
                result.setTextColor(k.teal)
                if (after != null) {
                    succeeded = true
                    result.text = "✓ Saves from the other device are ready — restarting the game"
                    result.postDelayed({ runCatching { k.dialog.dismiss() }; after() }, 1500)
                } else result.text = "✓ Saves from the other device are ready — tap Play to carry on"
            }
            else { result.setTextColor(Color.rgb(0xE0, 0x6A, 0x7A)); result.text = "That isn't a FanDex saves file." }
        }
        var busy = false
        val getBtn = k.button("Get saves", true) {
            val code = field.text.toString().filter { it.isDigit() }
            if (code.length != 6 || busy) { field.error = "Type the 6 numbers shown on the other device"; return@button }
            busy = true
            result.visibility = View.VISIBLE; result.setTextColor(k.soft); result.text = "Getting saves…"
            Thread {
                val data = download(code)
                val n = if (data == null) -2 else runCatching { unzip(act, game, ByteArrayInputStream(data)) }.getOrDefault(-1)
                act.runOnUiThread {
                    busy = false
                    if (n == -2) { result.setTextColor(Color.rgb(0xE0, 0x6A, 0x7A)); result.text = "No saves with that code. Check the numbers — codes stop working after 24 hours." }
                    else done(n)
                }
            }.start()
        }
        k.card.addView(getBtn)
        k.card.addView(k.body("Your saves here are backed up first, so you can always go back.").apply { setPadding(0, k.dp(14), 0, k.dp(18)) })
        k.card.addView(k.button("Open a saves file", false) {
            pending = { uri ->
                val n = runCatching { act.contentResolver.openInputStream(uri)!!.use { unzip(act, game, it) } }.getOrDefault(-1)
                done(n)
            }
            openFile()
        })
        k.card.addView(result)
        k.card.addView(k.gap(8))
        k.card.addView(TextView(act).apply {
            text = "Close"; textSize = 13f; setTextColor(k.soft); gravity = Gravity.CENTER; setPadding(0, k.dp(12), 0, k.dp(4))
            setOnClickListener { k.dialog.dismiss() }
        })
        k.show()
    }
}

// The "Save backups" screen: the last few copies FanDex made of a game's
// saves, each with Put back. The save from right now is copied first.
object SaveBackupScreen {
    private fun label(name: String): String {
        val fmt = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
        val d = runCatching { fmt.parse(name) }.getOrNull() ?: return name
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(d)
        val cal = java.util.Calendar.getInstance()
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        val today = day.format(cal.time)
        cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val yesterday = day.format(cal.time)
        return when (day.format(d)) {
            today -> "Today, $time"
            yesterday -> "Yesterday, $time"
            else -> java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.US).format(d) + ", $time"
        }
    }

    fun show(act: Activity, game: Game, after: (() -> Unit)? = null, closed: (() -> Unit)? = null) {
        SaveBackup.run(act, game) // so the newest copy is the save right now
        val k = SaveTransfer.Kit(act)
        var succeeded = false
        k.dialog.setOnDismissListener { if (!succeeded) closed?.invoke() }
        fun list() {
            k.card.removeAllViews()
            k.card.addView(k.title("Save backups"))
            k.card.addView(k.body("${game.title} · copied each time you play").apply { setPadding(0, k.dp(4), 0, k.dp(14)) })
            val all = SaveBackup.list(act, game)
            if (all.isEmpty()) k.card.addView(k.body("No copies yet. FanDex makes one each time you open the game, once it has a save."))
            all.forEachIndexed { i, b ->
                val row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = k.round(Color.rgb(0x1D, 0x1A, 0x24), 14, Color.argb(26, 255, 255, 255))
                    setPadding(k.dp(14), k.dp(10), k.dp(10), k.dp(10))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = k.dp(8) }
                }
                val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                words.addView(TextView(act).apply { text = label(b.name); textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
                if (i == 0) words.addView(TextView(act).apply { text = "This is your save right now"; textSize = 12.5f; setTextColor(k.teal) })
                row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                if (i > 0) row.addView(k.button("Put back", false) { confirm(b) }.apply {
                    textSize = 13f; setPadding(k.dp(16), k.dp(8), k.dp(16), k.dp(8))
                })
                k.card.addView(row)
            }
            k.card.addView(k.body("FanDex keeps the last 5 copies.", 12.5f, true).apply { setPadding(0, k.dp(8), 0, 0) })
            k.card.addView(TextView(act).apply {
                text = "Close"; textSize = 13f; setTextColor(k.soft); gravity = Gravity.CENTER; setPadding(0, k.dp(12), 0, k.dp(4))
                setOnClickListener { k.dialog.dismiss() }
            })
        }
        confirmRef = { b ->
            k.card.removeAllViews()
            k.card.addView(k.title("Put back this save?"))
            k.card.addView(k.body("${game.title} · from ${label(b.name)}").apply { setPadding(0, k.dp(4), 0, k.dp(14)) })
            k.card.addView(k.body("Your game goes back to how it was then. Your save from right now is copied first, so you can switch back any time.", 14.5f).apply { setTextColor(Color.rgb(0xE8, 0xE4, 0xEF)) })
            k.card.addView(k.gap(18))
            val done = k.body("", 14f, true).apply { visibility = View.GONE; setPadding(0, k.dp(14), 0, 0) }
            k.card.addView(k.button("Put back", true) {
                val ok = SaveBackup.restore(act, game, b)
                done.visibility = View.VISIBLE
                if (ok) {
                    done.setTextColor(k.teal)
                    if (after != null) {
                        succeeded = true
                        done.text = "✓ Your older save is back — restarting the game"
                        done.postDelayed({ runCatching { k.dialog.dismiss() }; after() }, 1500)
                    } else done.text = "✓ Your older save is back — tap Play to carry on"
                }
                else { done.setTextColor(Color.rgb(0xE0, 0x6A, 0x7A)); done.text = "Couldn't put it back. Nothing was changed." }
            })
            k.card.addView(k.gap(10))
            k.card.addView(k.button("Back to the list", false) { list() })
            k.card.addView(done)
        }
        list()
        k.show()
    }

    private var confirmRef: ((java.io.File) -> Unit)? = null
    private fun confirm(b: java.io.File) { confirmRef?.invoke(b) }
}
