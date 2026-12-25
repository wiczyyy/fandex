package app.fandex

import android.app.AlertDialog
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.TextView
import java.io.File

// Keeps a short report when FanDex or a game closes unexpectedly, and shows it
// the next time FanDex opens so it can be copied and sent for fixing.
class FanDexApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { CrashReport.crashFile(this).writeText(android.util.Log.getStackTraceString(error)) }
            previous?.uncaughtException(thread, error)
        }
    }
}

object CrashReport {
    fun crashFile(ctx: Context) = File(ctx.filesDir, "crash.txt")
    private fun runningFile(ctx: Context) = File(ctx.filesDir, "running.txt")

    fun gameStarted(ctx: Context, title: String) = runCatching { runningFile(ctx).writeText(title) }
    fun gameEnded(ctx: Context) = runCatching { runningFile(ctx).delete() }

    // A game that stopped drawing (the "isn't responding" pop-up): kept so the
    // next start offers a report even if the app had to be swiped away.
    private fun stuckFile(ctx: Context) = File(ctx.filesDir, "stuck.txt")
    fun markStuck(ctx: Context, title: String) = runCatching { stuckFile(ctx).writeText(title) }
    fun clearStuck(ctx: Context) = runCatching { stuckFile(ctx).delete() }

    fun note(ctx: Context, text: String) = runCatching { crashFile(ctx).appendText(text + "\n") }

    private val keep = listOf("libretro", "Libretro", "mkxp", "AndroidRuntime", "DEBUG", "linker", "dlopen", "Abort", "abort", "signal", "FanDex", "fandex.rb", "Ruby", "EGL", "GLES", "Adreno")

    // The crash itself, plus the engine messages just before it. The top of a
    // native crash names the cause, so it is kept even when the log is long.
    private fun crashLog(): String {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "5000"))
        val lines = p.inputStream.bufferedReader().readLines()
        val start = lines.indexOfLast { it.contains("*** *** ***") || it.contains("Fatal signal") || it.contains("FATAL EXCEPTION") }
        if (start < 0) return lines.filter { l -> keep.any { l.contains(it) } }.takeLast(120).joinToString("\n")
        // Also keep any warning or error from the crashed process itself, whatever its tag
        // (a Ruby or system message just before the end can name the cause).
        val pid = Regex("\\((\\s*\\d+)\\)").find(lines[start])?.groupValues?.get(1)?.trim()
        val before = lines.subList(maxOf(0, start - 400), start).filter { l ->
            !l.contains("InsetsController") && (keep.any { l.contains(it) } || (pid != null && l.contains("($pid)") && Regex("\\s[EFW]/").containsMatchIn(l)))
        }.takeLast(80)
        // Everything the system wrote about the death: the crash dump ("DEBUG"), the dump helper, the tombstone
        // service and the process manager's note. A "Fatal signal 16384 (?)" with none of these after it means the
        // dump never ran (see rubyCrashSummary).
        val after = lines.subList(start, lines.size).filter { l ->
            l.contains("F/DEBUG") || l.contains("AndroidRuntime") || l.contains("Fatal signal") || l.contains("crash_dump") ||
                l.contains("tombstoned") || l.contains("Tombstone") || l.contains("F/libc") || (l.contains("ActivityManager") && l.contains(":game"))
        }.take(90)
        return (before + listOf("----- crash -----") + after).joinToString("\n")
    }

    private fun lastExit(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val e = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() ?: return ""
        val name = when (e.reason) {
            android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "the process ended itself with exit()"
            android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${e.status}"
            android.app.ApplicationExitInfo.REASON_CRASH -> "Java crash"
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
            else -> ""
        }
        return "reason ${e.reason}${if (name.isNotEmpty()) " ($name)" else ""}, status ${e.status}, ${e.description ?: ""}"
    }

    // From the in-game menu: what the engine is doing right now, no crash needed.
    var loadingShown = false

    // The engine's own messages, saved by the player library (see the
    // LibretroDroid patch): works even where the system log can't be read.
    fun engineLog(ctx: Context): String = runCatching {
        val f = File(ctx.filesDir, "engine-log.txt")
        if (!f.isFile) "" else f.readLines().filter { !it.contains("fluidsynth") }.takeLast(120).joinToString("\n")
    }.getOrDefault("")

    // New engine: when the game's Ruby crashes (segmentation fault and the like) it writes its own
    // report, with the game script and line, to its standard error. fandex.rb points that at this file.
    fun rubyReport(ctx: Context): String = runCatching {
        val f = File(ctx.filesDir, "ruby-stderr.txt")
        val text = if (f.isFile) f.readText().removePrefix("FanDex: engine standard error starts here\n").trim() else ""
        if (text.isBlank()) "" else (text.take(6000) + scriptExcerpt(ctx, text))
    }.getOrDefault("")

    // "425:Walker QR:49: [BUG] Segmentation fault at 0x..." -> script "425:Walker QR", line 49.
    private val bugLine = Regex("^(\\d+:[^\\r\\n]*?):(\\d+): \\[BUG\\] ([^\\r\\n]*)", RegexOption.MULTILINE)

    // The lines of the crashing game script around the line Ruby named. fandex.rb keeps the source of the
    // script that is running in last-script.rb, so the report shows the code, not just a number.
    private fun scriptExcerpt(ctx: Context, report: String): String = runCatching {
        val m = bugLine.find(report) ?: return ""
        val name = m.groupValues[1]
        val line = m.groupValues[2].toInt()
        val f = File(ctx.filesDir, "last-script.rb")
        if (!f.isFile) return "\n(the game script's source was not saved)\n"
        val all = f.readLines()
        val head = all.firstOrNull()?.removePrefix("# ") ?: ""
        if (head != name) return "\n(the saved script is \"$head\", not \"$name\"; no source shown)\n"
        val src = all.drop(1)
        val from = maxOf(1, line - 8)
        val to = minOf(src.size, line + 4)
        buildString {
            append("\nGame script $name, lines $from-$to (crash on line $line, marked >>):\n")
            for (n in from..to) append(if (n == line) ">> " else "   ").append(n).append(": ").append(src[n - 1].take(220)).append('\n')
        }
    }.getOrDefault("")

    // One line for the top of a report: what Ruby says crashed it, where.
    fun rubyCrashSummary(ctx: Context): String = runCatching {
        val f = File(ctx.filesDir, "ruby-stderr.txt")
        if (!f.isFile) return ""
        val m = bugLine.find(f.readText()) ?: return ""
        "The game's Ruby crashed: ${m.groupValues[3]} in script ${m.groupValues[1]}, line ${m.groupValues[2]}. " +
            "(A system log line \"Fatal signal 16384 (?), code 0 (SI_USER)\" is just how Android reports this: Ruby hands its own crash on with the wrong arguments.)"
    }.getOrDefault("")

    // New engine: fandex.rb keeps the last few Ruby steps (script being evaluated, first frame,
    // scene changes) in this small file as it goes, so a crash with no Ruby backtrace still shows
    // how far the game got.
    fun rubyPosition(ctx: Context): String = runCatching {
        val f = File(ctx.filesDir, "ruby-position.txt")
        if (f.isFile) f.readText().trim().take(1200) else ""
    }.getOrDefault("")

    fun copyNow(ctx: Context, title: String) {
        Reporter.copy(ctx, menuReport(ctx, title))
    }

    // What the engine is doing right now (from the in-game menu).
    fun menuReport(ctx: Context, title: String, notes: String = ""): String {
        val log = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "5000"))
            p.inputStream.bufferedReader().readLines()
                .filter { l -> keep.any { l.contains(it) } && !l.contains("InsetsController") && !l.contains("RETRO_ENVIRONMENT_GET_VARIABLE") && !l.contains("Variable requested") && !l.contains("was designed for mkxp-z") && !l.contains("Essentials may not work properly") }
                .takeLast(200).joinToString("\n")
        }.getOrDefault("")
        val mem = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            "free memory ${mi.availMem / 1048576} MB of ${mi.totalMem / 1048576} MB"
        }.getOrDefault("")
        val report = buildString {
            append("FanDex ${runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()}")
            append(" · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n")
            append("Game: $title (report from menu, $mem)\n")
            append("Fast start: ${Setup.lastFastStart}\n")
            append("Game engine: ${Setup.lastEngine}\n")
            append("Ruby mode: ${Setup.lastRubyMode}\n")
            append("Loading screen still up: ${loadingShown}\n")
            append("\nEngine:\n${engineLog(ctx).ifBlank { "(no engine messages yet)" }}\n")
            rubyPosition(ctx).takeIf { it.isNotBlank() }?.let { append("\nLast Ruby position (newest last):\n$it\n") }
            rubyReport(ctx).takeIf { it.isNotBlank() }?.let { append("\nRuby's own report (the game's Ruby wrote this):\n$it\n") }
            append("\nLog:\n${log.ifBlank { "(the app couldn't read its log)" }}\n")
            if (notes.isNotBlank()) append("\nGame scripts (screen and map lines):\n").append(notes.take(30000)).append("\n")
        }
        return report
    }

    // Called when the library screen opens.
    fun showIfAny(ctx: Context) {
        val crash = crashFile(ctx).takeIf { it.isFile }?.readText()
        val stuck = stuckFile(ctx).takeIf { it.isFile }?.readText()
        val game = runningFile(ctx).takeIf { it.isFile }?.readText() ?: stuck
        stuckFile(ctx).delete()
        if (crash == null && game == null) return
        // Closed on purpose (swiped away from recent apps, etc.): not a crash,
        // unless the game had frozen first.
        if (crash == null && stuck == null && Build.VERSION.SDK_INT >= 30) {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val ei = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() }.getOrNull()
            val r = ei?.reason
            // The new engine's game process ends itself with a kill signal (reason SIGNALED, status 9) when a game
            // is closed; a real native crash is a different signal. A game that exits itself with an error code
            // (status other than 0) is a crash too.
            val ownKill = r == android.app.ApplicationExitInfo.REASON_SIGNALED && ei?.status == 9
            if (r == android.app.ApplicationExitInfo.REASON_USER_REQUESTED || (r == android.app.ApplicationExitInfo.REASON_EXIT_SELF && (ei?.status ?: 0) == 0) || ownKill) {
                runningFile(ctx).delete()
                return
            }
        }
        val log = runCatching { crashLog() }.getOrDefault("")
        val exit = runCatching { lastExit(ctx) }.getOrDefault("")
        val report = buildString {
            append("FanDex ${runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()}")
            append(" · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n")
            if (game != null) append("Game: $game\n")
            if (exit.isNotBlank()) append("Exit: $exit\n")
            rubyCrashSummary(ctx).takeIf { it.isNotBlank() }?.let { append("Cause: $it\n") }
            runCatching { File(ctx.filesDir, "engine.txt").takeIf { it.isFile }?.readText() }.getOrNull()?.let { append("Game engine: $it\n") }
            if (crash != null) append("\n$crash\n")
            engineLog(ctx).takeIf { it.isNotBlank() }?.let { append("\nEngine:\n$it\n") }
            rubyPosition(ctx).takeIf { it.isNotBlank() }?.let { append("\nLast Ruby position (newest last; 'running' = it died inside this):\n$it\n") }
            rubyReport(ctx).takeIf { it.isNotBlank() }?.let { append("\nRuby's own report (the game's Ruby wrote this):\n$it\n") }
            if (log.isNotBlank()) append("\nLog:\n$log\n")
        }
        crashFile(ctx).delete()
        runningFile(ctx).delete()
        runCatching { File(ctx.filesDir, "ruby-stderr.txt").delete() }
        runCatching { File(ctx.filesDir, "last-script.rb").delete() }
        runCatching { File(ctx.filesDir, "ruby-position.txt").delete() }
        val name = game ?: "FanDex"
        if (ctx is android.app.Activity) {
            Reporter.ask(ctx, name, if (stuck != null) "$name froze last time." else "$name closed unexpectedly.", report, trigger = if (stuck != null) "stuck" else "crash")
            return
        }
        val view = TextView(ctx).apply {
            text = report.take(12000)
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(40, 20, 40, 0)
        }
        AlertDialog.Builder(ctx)
            .setTitle("$name closed unexpectedly")
            .setView(android.widget.ScrollView(ctx).apply { addView(view) })
            .setPositiveButton("Copy report") { _, _ -> Reporter.copy(ctx, report) }
            .setNegativeButton("Close", null)
            .show()
    }
}
