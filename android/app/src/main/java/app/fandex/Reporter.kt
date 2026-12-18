package app.fandex

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Sends player reports to the developer. They go to a small relay (see
// report-worker/worker.js) that files them as GitHub issues. Where the relay
// lives is read from the website, so it can move without a new app version.
object Reporter {
    private const val ENDPOINT_FILE = "https://playfandex.com/report-endpoint.txt"
    @Volatile private var endpoint: String? = null

    private fun version(ctx: Context) =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    // A fixed amount of plain work on one core, best of three, so a slow phone
    // can be told from a throttled one without any game running. Then the
    // clock speed of each core right after it (now / highest, in MHz) and the
    // phone's own heat level.
    private fun speedTest(ctx: Context): String {
        var sink = 0L
        var best = Long.MAX_VALUE
        repeat(3) {
            val t = System.nanoTime()
            var x = 88172645463325252L
            var s = 0L
            for (i in 0 until 12_000_000) {
                x = x xor (x shl 13); x = x xor (x ushr 7); x = x xor (x shl 17)
                s += x and 0xff
            }
            sink += s
            val ms = (System.nanoTime() - t) / 1_000_000
            if (ms < best) best = ms
        }
        val out = StringBuilder("one-core test $best ms (lower is faster)")
        if (sink == 42L) out.append(" ")
        runCatching {
            val n = Runtime.getRuntime().availableProcessors()
            val clocks = (0 until n).map { i ->
                val d = "/sys/devices/system/cpu/cpu$i/cpufreq/"
                val cur = File(d + "scaling_cur_freq").readText().trim().toLong() / 1000
                val max = File(d + "cpuinfo_max_freq").readText().trim().toLong() / 1000
                "$cur/$max"
            }
            out.append(", clocks ").append(clocks.joinToString(" "))
        }.onFailure { out.append(", clocks not readable") }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val names = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
            val st = pm.currentThermalStatus
            out.append(", heat ").append(names.getOrElse(st) { st.toString() })
        }
        return out.toString()
    }

    fun device(): String = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"

    // Things that tell a fast phone from a slow one.
    fun deviceDetails(ctx: Context): String = buildString {
        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            append("Memory: ${mi.totalMem / 1048576} MB (free ${mi.availMem / 1048576} MB)")
            if (am.isLowRamDevice) append(", low-memory phone")
            append("\n")
        }
        append("Processor cores: ${Runtime.getRuntime().availableProcessors()}")
        if (Build.VERSION.SDK_INT >= 31) append(", chip ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
        else append(", board ${Build.HARDWARE}")
        append("\n")
        runCatching { append("Phone speed: ${speedTest(ctx)}\n") }
        runCatching {
            val m = ctx.resources.displayMetrics
            append("Screen: ${m.widthPixels}x${m.heightPixels}")
        }
    }

    private fun findEndpoint(): String? {
        endpoint?.let { return it }
        val e = runCatching {
            val c = URL(ENDPOINT_FILE).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.useCaches = false
            c.inputStream.bufferedReader().readText().trim().lines().firstOrNull { it.startsWith("https://") }
        }.getOrNull()
        endpoint = e
        return e
    }

    // Returns true when the report reached the developer.
    fun post(ctx: Context, kind: String, game: String, text: String, details: String, log: String, trigger: String = "menu"): Boolean {
        val url = findEndpoint() ?: return false
        val body = JSONObject()
            .put("app", "FanDex").put("kind", kind).put("where", "app")
            .put("version", version(ctx)).put("device", device())
            .put("game", game).put("text", text).put("details", details)
            .put("log", log).put("trigger", trigger)
            .toString().toByteArray()
        return runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body) }
            c.responseCode in 200..299
        }.getOrDefault(false)
    }

    // The report window: what went wrong (optional), then Send.
    // `intro` explains why it popped up (crash, stuck, error), or is null when
    // the player opened it themselves. `then` runs after the window closes.
    fun ask(act: Activity, game: String, intro: String?, log: String, extra: String = "", trigger: String = "menu", then: (() -> Unit)? = null) {
        val pad = (16 * act.resources.displayMetrics.density).toInt()
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        box.addView(TextView(act).apply {
            text = (intro?.let { "$it\n\n" } ?: "") +
                "Sending this helps fix it. It includes your phone model, the game's name and FanDex's log for this game. No saves, names or personal files."
            textSize = 14f
        })
        val note = EditText(act).apply {
            hint = "What happened? (optional)"
            minLines = 2
            maxLines = 6
        }
        box.addView(note)
        val withLog = CheckBox(act).apply { text = "Include the log (helps the most)"; isChecked = true }
        box.addView(withLog)
        AlertDialog.Builder(act)
            .setTitle(if (intro == null) "Send a report" else "Send this to the developer?")
            .setView(box)
            .setPositiveButton("Send") { _, _ ->
                val text = note.text.toString().trim()
                val details = (deviceDetails(act) + "\n" + extra).trim()
                val logText = if (withLog.isChecked) log else ""
                Toast.makeText(act, "Sending…", Toast.LENGTH_SHORT).show()
                Thread {
                    val ok = post(act, "report", game, text, details, logText, trigger)
                    act.runOnUiThread {
                        if (ok) {
                            Toast.makeText(act, "Report sent. Thank you!", Toast.LENGTH_LONG).show()
                            then?.invoke()
                        } else if (!act.isFinishing && !act.isDestroyed) {
                            AlertDialog.Builder(act)
                                .setTitle("Couldn't send the report")
                                .setMessage("Check your internet connection and try again, or copy the report to send it another way.")
                                .setPositiveButton("Copy report") { _, _ ->
                                    copy(act, "FanDex ${version(act)} · ${device()}\nGame: $game\n$text\n\n$details\n\n$logText")
                                    then?.invoke()
                                }
                                .setNegativeButton("Close") { _, _ -> then?.invoke() }
                                .show()
                        } else then?.invoke()
                    }
                }.start()
            }
            .setNegativeButton("Not now") { _, _ -> then?.invoke() }
            .setOnCancelListener { then?.invoke() }
            .show()
            // Slide up with the keyboard instead of re-fitting the window on
            // every keyboard frame (it jumped around while typing).
            .also { it.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN) }
    }

    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("FanDex report", text))
        Toast.makeText(ctx, "Report copied", Toast.LENGTH_SHORT).show()
    }

    // Weaker phones (little memory or few processor cores) start with the
    // lighter settings: frame skipping on and animated map tiles off. Done once,
    // so the player's own choices are kept afterwards.
    fun isSlowPhone(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        am.isLowRamDevice || mi.totalMem < 3L * 1024 * 1024 * 1024 || Runtime.getRuntime().availableProcessors() <= 4
    }.getOrDefault(false)

    fun lightModeForSlowPhones(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("lightChecked", false)) return
        val e = p.edit().putBoolean("lightChecked", true)
        if (isSlowPhone(ctx)) {
            if (!p.contains("perf")) e.putBoolean("perf", true)
            if (!p.contains("animTiles")) e.putBoolean("animTiles", false)
            if (!p.contains("mapOpt")) e.putBoolean("mapOpt", true)
            android.util.Log.i("FanDex", "Slower phone: lighter settings switched on")
        }
        e.apply()
    }

    // ----- Speed summaries (only for players who said yes) -----

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE)

    fun pendingSpeedCheck(act: Activity) {
        val p = prefs(act)
        val g = p.getString("pendingSpeedGame", null) ?: return
        val m = p.getFloat("pendingSpeedMin", 0f).toDouble()
        p.edit().remove("pendingSpeedGame").remove("pendingSpeedMin").apply()
        runCatching { afterGame(act, g, m) }
    }

    // Called when a game closes. Reads the speed lines the game script wrote
    // to the engine log and, if the game ran slowly, offers or sends a summary.
    fun afterGame(act: Activity, game: String, minutes: Double) {
        if (minutes < 3) return
        val lines = runCatching { File(act.filesDir, "engine-log.txt").readLines() }.getOrDefault(emptyList())
        val speed = lines.filter { it.contains("Speed: ") }
        if (speed.isEmpty()) return
        val fps = speed.mapNotNull { Regex("Speed: (\\d+) fps").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val slowFrames = lines.count { it.contains("Slow frame:") }
        val avg = if (fps.isEmpty()) 0 else fps.sum() / fps.size
        val low = fps.minOrNull() ?: 0
        // Most Essentials games aim for 40 or 60 fps.
        val target = if (fps.any { it > 45 }) 60 else 40
        val slow = avg < target * 0.85 || slowFrames >= 5
        if (!slow) return
        val p = prefs(act)
        val day = System.currentTimeMillis() / 86_400_000L
        val key = "speedSent." + game.hashCode()
        if (p.getLong(key, -1) == day) return
        val details = buildString {
            append("Played ${"%.0f".format(minutes)} min\n")
            append("Frame rate: about $avg fps on average, lowest $low (game aims for $target)\n")
            append("Slow frames (game stopped): $slowFrames\n")
            append(deviceDetails(act)).append("\n")
            append("Settings: ${settingsSummary(act)}${if (isSlowPhone(act)) " (slower phone: lighter settings by default)" else ""}\n")
            append("Last speed lines:\n")
            speed.takeLast(4).forEach { append("  ").append(it.removePrefix("I ").trim()).append("\n") }
            lines.filter { it.contains("Slow frame:") }.takeLast(3).forEach { append("  ").append(it.removePrefix("I ").trim()).append("\n") }
        }
        val send = {
            p.edit().putLong(key, day).apply()
            Thread { post(act, "speed", game, "", details, "") }.start()
        }
        when (p.getString("speedShare", "ask")) {
            "yes" -> send()
            "no" -> {}
            else -> if (!act.isFinishing && !act.isDestroyed) {
                AlertDialog.Builder(act)
                    .setTitle("Help make FanDex faster?")
                    .setMessage("$game ran a bit slowly on this phone. FanDex can send a short speed summary when that happens: your phone model, its memory and processor, the game and how fast it ran. Nothing else.\n\nIt helps tune FanDex for phones like yours. You can change this later in Controls and display.")
                    .setPositiveButton("Yes, send them") { _, _ -> p.edit().putString("speedShare", "yes").apply(); send() }
                    .setNegativeButton("No thanks") { _, _ -> p.edit().putString("speedShare", "no").apply() }
                    .show()
            }
        }
    }

    private fun settingsSummary(ctx: Context): String {
        val p = prefs(ctx)
        val on = listOf("perf" to "performance mode", "mapOpt" to "map optimization", "animTiles" to "animated tiles")
            .map { (k, name) -> "$name " + if (p.getBoolean(k, k != "perf")) "on" else "off" }
        return on.joinToString(", ")
    }
}
