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

    fun note(ctx: Context, text: String) = runCatching { crashFile(ctx).appendText(text + "\n") }

    // Called when the library screen opens.
    fun showIfAny(ctx: Context) {
        val crash = crashFile(ctx).takeIf { it.isFile }?.readText()
        val game = runningFile(ctx).takeIf { it.isFile }?.readText()
        if (crash == null && game == null) return
        val log = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "600"))
            p.inputStream.bufferedReader().readLines()
                .filter { l -> listOf("libretro", "mkxp", "LibretroDroid", "AndroidRuntime", "DEBUG", "FATAL", "fandex", "linker", "dlopen", "crash", "Abort", "signal").any { l.contains(it, true) } }
                .takeLast(150).joinToString("\n")
        }.getOrDefault("")
        val report = buildString {
            append("FanDex ${runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()}")
            append(" · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n")
            if (game != null) append("Game: $game\n")
            if (crash != null) append("\n$crash\n")
            if (log.isNotBlank()) append("\nLog:\n$log\n")
        }
        crashFile(ctx).delete()
        runningFile(ctx).delete()
        val view = TextView(ctx).apply {
            text = report.take(6000)
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(40, 20, 40, 0)
        }
        AlertDialog.Builder(ctx)
            .setTitle(if (game != null) "$game closed unexpectedly" else "FanDex closed unexpectedly")
            .setMessage("Copy this report and send it to Claude so it can be fixed.")
            .setView(android.widget.ScrollView(ctx).apply { addView(view) })
            .setPositiveButton("Copy report") { _, _ ->
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("FanDex report", report))
                android.widget.Toast.makeText(ctx, "Report copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
