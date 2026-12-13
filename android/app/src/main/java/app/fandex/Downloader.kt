package app.fandex

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

// Downloads a game straight into FanDex, from the links in the catalog:
// direct files, Dropbox, Google Drive files, MediaFire files and GitHub
// projects. Folders, MEGA and other sites still open in the browser.
object Downloader {
    private const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36 FanDex"

    class NotAGame(msg: String) : Exception(msg)

    // Can FanDex fetch this link itself?
    fun canFetch(url: String): Boolean {
        val u = url.lowercase()
        return when {
            "mega.nz" in u || "/folder" in u || "/folders/" in u || "drive.proton.me" in u -> false
            "dropbox.com/scl/fi/" in u || "dropbox.com/s/" in u -> true
            "drive.google.com/file/d/" in u -> true
            "mediafire.com/file/" in u -> true
            Regex("^https://github\\.com/[^/]+/[^/?#]+/?$").matches(u) -> true
            Regex("\\.zip(\\?|$)").containsMatchIn(u) -> true
            "/download" in u || "/downloads/" in u -> true
            else -> false
        }
    }

    // Turn a share link into the address of the file itself.
    private fun direct(url: String): String {
        val u = url.trim()
        Regex("drive\\.google\\.com/file/d/([^/?#]+)").find(u)?.let {
            return "https://drive.usercontent.google.com/download?id=${it.groupValues[1]}&export=download&confirm=t"
        }
        if ("dropbox.com" in u) {
            return when {
                Regex("[?&]dl=0").containsMatchIn(u) -> u.replace(Regex("([?&])dl=0"), "$1dl=1")
                "dl=1" in u -> u
                "?" in u -> "$u&dl=1"
                else -> "$u?dl=1"
            }
        }
        Regex("^https://github\\.com/([^/]+)/([^/?#]+)/?$").find(u)?.let {
            return "https://github.com/${it.groupValues[1]}/${it.groupValues[2]}/archive/HEAD.zip"
        }
        if ("mediafire.com/file/" in u) {
            val page = open(u).let { c -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } }
            // MediaFire puts the link in the button's href, or hides it base64-encoded
            // in data-scrambled-url (shown by a script), depending on the page version.
            val direct = Regex("https?://download[0-9]*\\.mediafire\\.com/[^\"'\\s<>]+").find(page)?.value
            val scrambled = Regex("data-scrambled-url=\"([A-Za-z0-9+/=]+)\"").find(page)?.groupValues?.get(1)?.let {
                runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
            }?.takeIf { it.startsWith("http") }
            val link = direct ?: scrambled ?: throw NotAGame("MediaFire didn't give a download link")
            return link.replace("&amp;", "&")
        }
        return u
    }

    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", AGENT)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: return c
                u = URL(URL(u), loc).toString()
                c.disconnect()
            } else {
                if (code >= 400) throw NotAGame("the site answered $code")
                return c
            }
        }
        throw NotAGame("too many redirects")
    }

    // Downloads to dir and returns the file. Checks that it really is an
    // archive (a .zip or .rar), not a web page.
    fun fetch(url: String, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean): File {
        dir.mkdirs()
        val c = open(direct(url))
        val total = c.contentLengthLong
        val name = fileName(c, url)
        val out = File(dir, name)
        val part = File(dir, "$name.part")
        c.inputStream.use { input ->
            part.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                var last = 0L
                while (true) {
                    if (cancelled()) { part.delete(); throw InterruptedException("cancelled") }
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    if (done - last > (1 shl 18)) { last = done; progress(done, total) }
                }
                progress(done, total)
            }
        }
        val head = part.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
        val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        val isRar = String(head, Charsets.ISO_8859_1) == "Rar!"
        if (!isZip && !isRar) { part.delete(); throw NotAGame("the link gave a web page, not a game file") }
        out.delete()
        part.renameTo(out)
        val fixed = if (isZip && !out.name.endsWith(".zip", true)) File(dir, out.name + ".zip").also { out.renameTo(it) }
            else if (isRar && !out.name.endsWith(".rar", true)) File(dir, out.name + ".rar").also { out.renameTo(it) }
            else out
        return fixed
    }

    private fun fileName(c: HttpURLConnection, url: String): String {
        val cd = c.getHeaderField("Content-Disposition").orEmpty()
        val fromHeader = Regex("filename\\*=UTF-8''([^;]+)").find(cd)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
            ?: Regex("filename=\"?([^\";]+)\"?").find(cd)?.groupValues?.get(1)
        val fromUrl = c.url.path.substringAfterLast('/').takeIf { it.contains('.') }
        val raw = fromHeader ?: fromUrl ?: "game.zip"
        return raw.replace(Regex("[^A-Za-z0-9 ._()-]"), "_").take(100).ifBlank { "game.zip" }
    }
}
