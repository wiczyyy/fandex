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
            var url = URL(req.getString("url"))
            var hops = 0
            while (true) {
                val c = url.openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.instanceFollowRedirects = false
                c.requestMethod = req.optString("method", "GET")
                c.setRequestProperty("User-Agent", "FanDex (mkxp-z HTTPLite)")
                if (upload != null) {
                    c.doOutput = true
                    req.optString("contentType").takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Content-Type", it) }
                    c.outputStream.use { it.write(upload) }
                }
                status = c.responseCode
                // Follow redirects, including http -> https, which Java won't by itself.
                if (status in 300..399 && hops < 8) {
                    val next = c.getHeaderField("Location")
                    if (next != null) { url = URL(url, next); hops++; c.disconnect(); continue }
                }
                c.headerFields.forEach { (k, v) -> if (k != null && v.isNotEmpty()) headers.put(k, v.last()) }
                body = (if (status >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
                c.disconnect()
                break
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
}

// Where the game engine writes: each game gets its own folder under its save
// folder, named after the game's title.
object GameFolders {
    fun writeDirs(savesDir: File): List<File> =
        File(savesDir, "mkxp-z/Saves").listFiles { f -> f.isDirectory }?.toList() ?: emptyList()
}
