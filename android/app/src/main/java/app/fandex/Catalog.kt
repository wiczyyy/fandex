package app.fandex

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// One game from the website's list (site/scripts/catalog.mjs writes it).
data class CatGame(
    val id: String,
    val name: String,
    val by: String,
    val engine: String,
    val status: String,
    val ver: String,
    val upd: String?,
    val rel: String?,
    val blurb: String,
    val link: String,
    val src: String,
    val dl: List<Pair<String, String>>,
    val plays: Boolean,
    // Patches that go on top of the base game, in order.
    val patch: List<Pair<String, String>> = emptyList(),
    // Set when the game only installs through its own launcher program.
    val launcher: String? = null,
    val tested: Pair<String, String>?,
    val cover: String?,
)

object Catalog {
    const val URL_LIST = "https://playfandex.com/catalog.json"
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "catalog.json")

    private fun parse(text: String): List<CatGame> {
        val arr = JSONObject(text).getJSONArray("games")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val dl = o.optJSONArray("dl")
            val pa = o.optJSONArray("patch")
            val t = o.optJSONObject("tested")
            CatGame(
                id = o.getString("id"),
                name = o.getString("name"),
                by = o.optString("by"),
                engine = o.optString("engine"),
                status = o.optString("status"),
                ver = o.optString("ver"),
                upd = o.optString("upd").takeIf { it.isNotEmpty() && it != "null" },
                rel = o.optString("rel").takeIf { it.isNotEmpty() && it != "null" },
                blurb = o.optString("blurb"),
                link = o.optString("link"),
                src = o.optString("src"),
                dl = (0 until (dl?.length() ?: 0)).map { j -> dl!!.getJSONArray(j).let { it.getString(0) to it.getString(1) } },
                plays = o.optBoolean("plays"),
                patch = (0 until (pa?.length() ?: 0)).map { j -> pa!!.getJSONArray(j).let { it.getString(0) to it.getString(1) } },
                launcher = o.optString("launcher").takeIf { it.isNotEmpty() && it != "null" },
                tested = t?.let { it.optString("result") to it.optString("note") },
                cover = o.optString("cover").takeIf { it.isNotEmpty() && it != "null" },
            )
        }
    }

    // The saved copy (instant), or nothing if the list was never fetched.
    fun cached(ctx: Context): List<CatGame> =
        runCatching { parse(cacheFile(ctx).readText()) }.getOrDefault(emptyList())

    // Backup copies of the list. The list itself names its backups ("mirrors"),
    // and the app remembers them, so if the main website ever goes away the app
    // keeps finding the list at a backup address.
    private val BUILT_IN_MIRRORS = listOf<String>()
    private fun mirrorFile(ctx: Context) = File(ctx.filesDir, "catalog-mirrors.txt")

    private fun addresses(ctx: Context): List<String> {
        val saved = runCatching { mirrorFile(ctx).readLines() }.getOrDefault(emptyList())
        return (listOf(URL_LIST) + BUILT_IN_MIRRORS + saved).map { it.trim() }.filter { it.startsWith("https://") }.distinct()
    }

    // Fetch the latest list (the website first, then any backup) and keep a copy.
    fun fetch(ctx: Context): List<CatGame>? {
        for (address in addresses(ctx)) {
            val list = runCatching {
                val c = URL(address).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000
                c.readTimeout = 20_000
                val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                val list = parse(text)
                cacheFile(ctx).writeText(text)
                runCatching {
                    val m = JSONObject(text).optJSONArray("mirrors")
                    if (m != null && m.length() > 0) mirrorFile(ctx).writeText((0 until m.length()).joinToString("\n") { m.getString(it) })
                }
                list
            }.getOrNull()
            if (list != null) return list
        }
        return null
    }

    // ---- Cover pictures: memory and disk cache ----
    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun coverNow(url: String): Bitmap? = mem.get(url)

    fun cover(ctx: Context, url: String): Bitmap? {
        mem.get(url)?.let { return it }
        val f = File(ctx.cacheDir, "covers/" + url.hashCode().toUInt().toString(16))
        val bytes = if (f.isFile) f.readBytes() else runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            c.inputStream.use { it.readBytes() }.also { f.parentFile!!.mkdirs(); f.writeBytes(it) }
        }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        mem.put(url, bmp)
        return bmp
    }
}
