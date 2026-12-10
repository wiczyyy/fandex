package app.fandex

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// One game in My games. `dir` is the folder that holds Game.ini.
data class Game(
    val id: String,
    val title: String,
    val dir: String,
    val copied: Boolean, // true when FanDex unpacked it into its own storage
    var screen: String = "fit", // "fit" or "wide"
    var played: Long = 0,
    var catalogId: String? = null, // the matching game in the website's catalog
    var added: Long = System.currentTimeMillis(),
    var own: Boolean = false, // the player's own game: not in the catalog on purpose
) {
    val gameIni get() = File(dir, "Game.ini")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("dir", dir).put("copied", copied)
        .put("screen", screen).put("played", played)
        .put("catalogId", catalogId ?: "").put("added", added).put("own", own)

    companion object {
        fun fromJson(o: JSONObject) = Game(
            o.getString("id"), o.getString("title"), o.getString("dir"),
            o.optBoolean("copied"), o.optString("screen", "fit"), o.optLong("played"),
            o.optString("catalogId").ifEmpty { null },
            // Games added before this existed count as added now.
            o.optLong("added", 0L).takeIf { it > 0 } ?: System.currentTimeMillis(),
            o.optBoolean("own"),
        )
    }
}

object Library {
    private const val PREFS = "fandex"
    private const val KEY = "games"

    fun load(ctx: Context): MutableList<Game> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return MutableList(arr.length()) { Game.fromJson(arr.getJSONObject(it)) }
    }

    fun save(ctx: Context, games: List<Game>) {
        val arr = JSONArray()
        games.forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun update(ctx: Context, game: Game) {
        val all = load(ctx)
        val i = all.indexOfFirst { it.id == game.id }
        if (i >= 0) all[i] = game else all.add(game)
        save(ctx, all)
    }

    fun remove(ctx: Context, game: Game) {
        save(ctx, load(ctx).filter { it.id != game.id })
        if (game.copied) File(game.dir).let { d ->
            // Unpacked games live in FanDex's own folder; delete that copy.
            val root = File(ctx.filesDir, "games")
            if (d.canonicalPath.startsWith(root.canonicalPath)) {
                var top = d
                while (top.parentFile != null && top.parentFile!!.canonicalPath != root.canonicalPath) top = top.parentFile!!
                top.deleteRecursively()
            }
        }
    }

    // Find the folder holding Game.ini, at most a few levels down.
    fun findGameDir(root: File, depth: Int = 3): File? {
        if (File(root, "Game.ini").isFile) return root
        root.listFiles()?.firstOrNull { it.isFile && it.name.equals("Game.ini", true) }?.let { return root }
        if (depth == 0) return null
        root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { sub ->
            findGameDir(sub, depth - 1)?.let { return it }
        }
        return null
    }

    // The game's name from Game.ini, or the folder name.
    fun titleOf(dir: File): String {
        val ini = dir.listFiles()?.firstOrNull { it.name.equals("Game.ini", true) }
        val title = ini?.let { f ->
            runCatching {
                val bytes = f.readBytes()
                val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrDefault("")
                Regex("^\\s*Title\\s*=\\s*(.+?)\\s*$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
                    .find(text)?.groupValues?.get(1)
            }.getOrNull()
        }
        return title?.takeIf { it.isNotBlank() && !it.contains('�') } ?: dir.name
    }

    fun newId(title: String): String =
        title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "game" } +
            "-" + System.currentTimeMillis().toString(36)
}
