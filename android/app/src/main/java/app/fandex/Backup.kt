package app.fandex

import android.content.Context
import android.os.Build
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Saves, My games and settings live inside the app, so uninstalling FanDex
// deletes them. Keep a copy in a FanDex folder on the device's storage, and
// offer to bring it back after a reinstall.
object Backup {
    fun hasAccess() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    val root get() = File(Environment.getExternalStorageDirectory(), "FanDex/Backup")

    fun exists() = File(root, "library.json").isFile

    fun backup(ctx: Context): Boolean = runCatching {
        if (!hasAccess()) return false
        val dir = root.apply { mkdirs() }
        File(ctx.filesDir, "saves").takeIf { it.isDirectory }?.copyRecursively(File(dir, "saves"), overwrite = true)
        File(ctx.filesDir, "icons").takeIf { it.isDirectory }?.copyRecursively(File(dir, "icons"), overwrite = true)
        val games = ctx.getSharedPreferences("fandex", Context.MODE_PRIVATE).getString("games", "[]") ?: "[]"
        File(dir, "library.json").writeText(games)
        val settings = JSONObject()
        for ((k, v) in ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE).all) {
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; else -> "s" }
            settings.put(k, JSONArray().put(t).put(v.toString()))
        }
        File(dir, "settings.json").writeText(settings.toString())
        File(dir, "README.txt").writeText("FanDex keeps a copy of your saves, game list and settings here, so they survive reinstalling the app.\n")
        true
    }.getOrDefault(false)

    // Brings back the backup. Returns how many games came back and how many
    // were left out because their folder is gone (games FanDex unpacked itself
    // are deleted with the app and need adding again).
    fun restore(ctx: Context): Pair<Int, Int> {
        val dir = root
        File(dir, "saves").takeIf { it.isDirectory }?.copyRecursively(File(ctx.filesDir, "saves"), overwrite = true)
        File(dir, "icons").takeIf { it.isDirectory }?.copyRecursively(File(ctx.filesDir, "icons"), overwrite = true)
        val arr = runCatching { JSONArray(File(dir, "library.json").readText()) }.getOrDefault(JSONArray())
        val have = Library.load(ctx)
        var back = 0
        var missing = 0
        for (i in 0 until arr.length()) {
            val g = runCatching { Game.fromJson(arr.getJSONObject(i)) }.getOrNull() ?: continue
            if (have.any { it.id == g.id }) continue
            if (g.gameIni.parentFile?.isDirectory == true) { have.add(g); back++ } else missing++
        }
        Library.save(ctx, have)
        runCatching {
            val s = JSONObject(File(dir, "settings.json").readText())
            val e = ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE).edit()
            for (k in s.keys()) {
                val a = s.getJSONArray(k)
                val v = a.getString(1)
                when (a.getString(0)) {
                    "b" -> e.putBoolean(k, v.toBoolean())
                    "i" -> e.putInt(k, v.toInt())
                    "l" -> e.putLong(k, v.toLong())
                    "f" -> e.putFloat(k, v.toFloat())
                    else -> e.putString(k, v)
                }
            }
            e.apply()
        }
        return back to missing
    }
}
