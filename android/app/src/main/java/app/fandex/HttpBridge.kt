package app.fandex

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// Downloads for games (mkxp-z's HTTPLite). The game's engine can't reach the
// internet, so FanDex's game script leaves request notes in the game's
// "fandex-http" folder; this downloads each one and leaves the answer there.
class HttpBridge(gameDir: File, private val savesDir: File) {
    // The companion's folder: the game reads that one reliably.
    private val dir = File(gameDir, "fandex-companion")

    // The game engine writes into its save folder, not the game's own folder
    // (saves/<game>/mkxp-z/Saves/<title>/...), so look in both.
    private fun dirs(): List<File> = listOf(dir) + GameFolders.writeDirs(savesDir).map { File(it, "fandex-companion").apply { mkdirs() } }
    private val pool = Executors.newFixedThreadPool(4)
    private val taken = HashSet<String>()
    private var logged = 0
    @Volatile private var running = false

    fun start() {
        runCatching {
            dir.mkdirs()
            dir.listFiles()?.forEach { if (it.name.startsWith("req-") || it.name.startsWith("res-")) it.delete() } // leftovers from last time
            File(dir, ".nomedia").createNewFile()
        }
        if (!dir.isDirectory) return
        runCatching { GameFolders.writeDirs(savesDir).forEach { w -> File(w, "fandex-companion").listFiles()?.forEach { if (it.name.startsWith("req-") || it.name.startsWith("res-")) it.delete() } } }
        running = true
        Thread({
            var n = 0L
            while (running) {
                runCatching {
                    val ds = dirs()
                    if (n++ % 2000 == 0L) android.util.Log.i("FanDex", "Downloads: watching " + ds.joinToString { it.absolutePath.substringAfter("files/") + "(" + (it.list()?.take(4)?.joinToString(" ") ?: "-") + ")" })
                    for (d in ds) d.listFiles { f -> f.name.startsWith("req-") && f.name.endsWith(".json") }?.forEach { f ->
                        if (synchronized(taken) { taken.add(f.absolutePath) }) {
                            if (logged++ < 20) android.util.Log.i("FanDex", "Download request " + f.name + " in " + d.absolutePath.substringAfter("files/"))
                            pool.execute { handle(f) }
                        }
                    }
                }.onFailure { android.util.Log.w("FanDex", "Downloads: " + it) }
                Thread.sleep(15)
            }
        }, "fandex-http").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        pool.shutdownNow()
    }

    private fun handle(note: File) {
        val dir = note.parentFile ?: return
        // A note still being written: try again shortly.
        if (runCatching { JSONObject(note.readText()) }.isFailure) {
            Thread.sleep(30)
            if (runCatching { JSONObject(note.readText()) }.isFailure) { synchronized(taken) { taken.remove(note.absolutePath) }; return }
        }
        var id = note.name.removePrefix("req-").removeSuffix(".json")
        var status = 0
        var body = ByteArray(0)
        val headers = JSONObject()
        runCatching {
            val req = JSONObject(note.readText())
            id = req.optString("id", id)
            note.delete()
            val sent = File(dir, "req-$id.body")
            val upload = if (req.optBoolean("hasBody") && sent.isFile) sent.readBytes() else null
            sent.delete()
            val method = req.optString("method", "GET")
            val link = req.getString("url")
            // Files the game fetches at every start (news, settings, the Pokédex
            // text) are answered from the copy saved last time, at once, and
            // refreshed in the background for next time. Waiting for them froze
            // the game for seconds while loading. Pictures aren't kept: the game
            // saves those itself.
            val cacheable = method == "GET" && upload == null && !Regex("\\.(png|gif|jpe?g|bmp)(\\?.*)?$", RegexOption.IGNORE_CASE).containsMatchIn(link)
            val cached = if (cacheable) cacheFile(link) else null
            if (cached != null && cached.isFile && System.currentTimeMillis() - cached.lastModified() < 7L * 24 * 3600 * 1000) {
                status = 200
                body = cached.readBytes()
                pool.execute { runCatching { val r = fetch(method, link, null, ""); if (r.first == 200) saveCache(cached, r.third) } }
                android.util.Log.i("FanDex", "Download $id answered from the saved copy")
            } else {
                val r = fetch(method, link, upload, req.optString("contentType"))
                status = r.first
                r.second.forEach { (k, v) -> headers.put(k, v) }
                body = r.third
                if (cached != null && status == 200) saveCache(cached, body)
            }
        }
        runCatching {
            File(dir, "res-$id.bin").writeBytes(body)
            val tmp = File(dir, "res-$id.json.tmp")
            tmp.writeText(JSONObject().put("status", status).put("headers", headers).toString())
            tmp.renameTo(File(dir, "res-$id.json"))
            android.util.Log.i("FanDex", "Download answered $id: $status, ${body.size} bytes")
        }
    }

    private val cacheDir by lazy { File(savesDir, "fandex-cache").apply { mkdirs() } }

    private fun cacheFile(link: String): File {
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(link.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(cacheDir, h)
    }

    private fun saveCache(f: File, data: ByteArray) {
        if (data.size > 8 * 1024 * 1024) return
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(data)
        tmp.renameTo(f)
    }

    private fun fetch(method: String, link: String, upload: ByteArray?, contentType: String): Triple<Int, Map<String, String>, ByteArray> {
        var url = URL(link)
        var hops = 0
        while (true) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "FanDex (mkxp-z HTTPLite)")
            if (upload != null) {
                c.doOutput = true
                contentType.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Content-Type", it) }
                c.outputStream.use { it.write(upload) }
            }
            val status = c.responseCode
            // Follow redirects, including http -> https, which Java won't by itself.
            if (status in 300..399 && hops < 8) {
                val next = c.getHeaderField("Location")
                if (next != null) { url = URL(url, next); hops++; c.disconnect(); continue }
            }
            val headers = HashMap<String, String>()
            c.headerFields.forEach { (k, v) -> if (k != null && v.isNotEmpty()) headers[k] = v.last() }
            val body = (if (status >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            c.disconnect()
            return Triple(status, headers, body)
        }
    }
}

// Where the game engine writes: each game gets its own folder under its save
// folder, named after the game's title.
object GameFolders {
    fun writeDirs(savesDir: File): List<File> =
        File(savesDir, "mkxp-z/Saves").listFiles { f -> f.isDirectory }?.toList() ?: emptyList()
}
