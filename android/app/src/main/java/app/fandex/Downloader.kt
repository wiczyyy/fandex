package app.fandex

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import java.net.URL
import java.net.URLDecoder

// Downloads a game straight into FanDex, from the links in the catalog:
// direct files, Dropbox, Google Drive files, MediaFire files, MEGA files and
// GitHub projects. Folders and download pages still open in the browser.
object Downloader {
    private const val DESKTOP_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36 FanDex"

    class NotAGame(msg: String) : Exception(msg)
    /** The page shows its link only to a real browser (see WebResolve). */
    class NeedsBrowser(msg: String) : Exception(msg)

    // Can FanDex fetch this link itself?
    fun canFetch(url: String): Boolean {
        val u = url.lowercase()
        return when {
            "/folder" in u || "/folders/" in u || "drive.proton.me" in u -> false
            "mega.nz/file/" in u || "mega.nz/#!" in u -> true
            "pkmnfan.games/" in u -> true // the Reborn team's short links, to MEGA, MediaFire or Drive files
            "dropbox.com/scl/fi/" in u || "dropbox.com/s/" in u -> true
            "drive.google.com/file/d/" in u -> true
            "mediafire.com/file/" in u -> true
            Regex("^https://github\\.com/[^/]+/[^/?#]+/?$").matches(u) -> true
            Regex("\\.(zip|rar|7z)(\\?|$)").containsMatchIn(u) -> true
            // A file served by a download address (not a download page).
            Regex("/downloads?/.+/file$").containsMatchIn(u) -> true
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
            // MediaFire puts the link in the button's href, or hides it base64-encoded
            // in data-scrambled-url (shown by a script), depending on the page version.
            fun linkIn(page: String): String? {
                val direct = Regex("https?://download[0-9]*\\.mediafire\\.com/[^\"'\\s<>]+").find(page)?.value
                val scrambled = Regex("data-scrambled-url=\"([A-Za-z0-9+/=]+)\"").find(page)?.groupValues?.get(1)?.let {
                    runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
                }?.takeIf { it.startsWith("http") }
                return direct ?: scrambled
            }
            // Some MediaFire pages give phones (or unknown apps) a page without
            // the link; ask again the way a computer's browser would.
            // Some answer the phone's way of asking with a refusal (403), so a
            // refusal moves on to the computer's way too. The file is then
            // asked for the same way, from the page, as a browser would.
            var page = ""
            var refused: Exception? = null
            for (agent in listOf(AGENT, DESKTOP_AGENT)) {
                page = try {
                    open(u, agent).let { c -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } }
                } catch (e: NotAGame) { refused = e; continue }
                linkIn(page)?.let { fileAgent = agent; fileReferer = u; return it.replace("&amp;", "&") }
            }
            if (page.isEmpty()) refused?.let { throw NeedsBrowser(it.message ?: "refused") }
            val title = Regex("<title>([^<]{0,80})").find(page)?.groupValues?.get(1)?.trim()
            android.util.Log.w("FanDex", "MediaFire page without a link: ${title ?: "no title"} (${page.length} bytes)")
            throw NeedsBrowser("MediaFire didn't give a download link")
        }
        return u
    }

    // How the file itself is asked for, when its page needed a particular way.
    private var fileAgent: String? = null
    private var fileReferer: String? = null
    private var fileCookie: String? = null

    private fun open(url: String, agent: String = AGENT, referer: String? = null): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", agent)
            if (referer != null) c.setRequestProperty("Referer", referer)
            fileCookie?.let { c.setRequestProperty("Cookie", it) }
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
    // A link found by WebResolve: asked for with that browser's name and cookies.
    fun fetch(found: WebResolve.Found, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean): File {
        fileAgent = found.agent; fileReferer = found.referer; fileCookie = found.cookie
        try { return fetch(found.url, dir, progress, cancelled, keep = true) } finally { fileCookie = null }
    }

    fun fetch(url: String, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean, keep: Boolean = false): File {
        dir.mkdirs()
        var src = url.trim()
        // Short links: follow them first to see which site the file is on.
        if ("pkmnfan.games/" in src) src = open(src).let { c -> c.disconnect(); c.url.toString() }
        val total: Long
        val name: String
        val stream: InputStream
        val mega = megaLink(src)
        if (mega != null) {
            val m = megaOpen(mega.first, mega.second)
            total = m.size
            name = m.name.replace(Regex("[^A-Za-z0-9 ._()-]"), "_").take(100).ifBlank { "game.zip" }
            stream = m.stream
        } else {
            if (!keep) { fileAgent = null; fileReferer = null }
            val target = direct(src)
            val c = try {
                open(target, fileAgent ?: AGENT, fileReferer)
            } catch (e: NotAGame) {
                // A refusal: once more the way a computer's browser asks.
                if (fileAgent == DESKTOP_AGENT) throw e
                open(target, DESKTOP_AGENT, fileReferer)
            }
            total = c.contentLengthLong
            name = fileName(c, src)
            stream = c.inputStream
        }
        val out = File(dir, name)
        val part = File(dir, "$name.part")
        stream.use { input ->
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
        val head = part.inputStream().use { s -> ByteArray(6).also { s.read(it) } }
        val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        val isRar = String(head, 0, 4, Charsets.ISO_8859_1) == "Rar!"
        val is7z = head.contentEquals(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C))
        if (!isZip && !isRar && !is7z) { part.delete(); throw NotAGame("the link gave a web page, not a game file") }
        out.delete()
        part.renameTo(out)
        val fixed = if (isZip && !out.name.endsWith(".zip", true)) File(dir, out.name + ".zip").also { out.renameTo(it) }
            else if (isRar && !out.name.endsWith(".rar", true)) File(dir, out.name + ".rar").also { out.renameTo(it) }
            else if (is7z && !out.name.endsWith(".7z", true)) File(dir, out.name + ".7z").also { out.renameTo(it) }
            else out
        return fixed
    }

    // ---- MEGA ----
    // A MEGA file link holds the file's id and its key. MEGA hands out an address
    // for the encrypted file; it is decrypted on the way in (AES-128 in CTR mode).
    private class MegaFile(val name: String, val size: Long, val stream: InputStream)

    private fun megaLink(u: String): Pair<String, String>? {
        Regex("mega\\.nz/file/([A-Za-z0-9_-]+)#([A-Za-z0-9_-]+)").find(u)?.let { return it.groupValues[1] to it.groupValues[2] }
        Regex("mega\\.nz/#!([A-Za-z0-9_-]+)!([A-Za-z0-9_-]+)").find(u)?.let { return it.groupValues[1] to it.groupValues[2] }
        if ("mega.nz" in u) throw NotAGame("this MEGA link is a folder or has no key")
        return null
    }

    private fun b64(s: String): ByteArray =
        android.util.Base64.decode(s, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    private fun megaOpen(id: String, keyText: String): MegaFile {
        val raw = b64(keyText)
        if (raw.size != 32) throw NotAGame("the MEGA link's key is incomplete")
        val w = IntArray(8) { ByteBuffer.wrap(raw, it * 4, 4).int }
        val key = ByteBuffer.allocate(16).apply { for (i in 0..3) putInt(w[i] xor w[i + 4]) }.array()
        val iv = ByteBuffer.allocate(16).apply { putInt(w[4]); putInt(w[5]); putLong(0L) }.array()
        val api = URL("https://g.api.mega.co.nz/cs?id=" + (System.nanoTime() and 0xffffff)).openConnection() as HttpURLConnection
        api.requestMethod = "POST"
        api.doOutput = true
        api.connectTimeout = 15_000
        api.readTimeout = 30_000
        api.setRequestProperty("User-Agent", AGENT)
        api.setRequestProperty("Content-Type", "application/json")
        api.outputStream.use { it.write("[{\"a\":\"g\",\"g\":1,\"ssl\":2,\"p\":\"$id\"}]".toByteArray()) }
        val answer = api.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.trim()
        val first = if (answer.startsWith("[")) JSONArray(answer).opt(0) else answer.toIntOrNull()
        if (first is Number) throw NotAGame(when (first.toInt()) {
            -9 -> "the MEGA file was removed"
            -16 -> "MEGA blocked this file"
            -17, -18 -> "MEGA is busy right now, try again later"
            else -> "MEGA answered ${first.toInt()}"
        })
        val info = first as? org.json.JSONObject ?: throw NotAGame("MEGA gave no download address")
        val addr = info.optString("g").ifBlank { throw NotAGame("MEGA gave no download address") }
        val size = info.optLong("s", -1L)
        // The file name is in the encrypted attributes: "MEGA{\"n\":\"name.zip\"}".
        val name = runCatching {
            val c = Cipher.getInstance("AES/CBC/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
            val text = String(c.doFinal(b64(info.optString("at"))), Charsets.UTF_8).trimEnd('\u0000')
            org.json.JSONObject(text.removePrefix("MEGA")).optString("n")
        }.getOrNull().orEmpty().ifBlank { "game.zip" }
        val conn = URL(addr).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", AGENT)
        val code = conn.responseCode
        if (code == 509) throw NotAGame("MEGA's free download limit was reached, try again in a few hours")
        if (code >= 400) throw NotAGame("MEGA answered $code")
        val ctr = Cipher.getInstance("AES/CTR/NoPadding")
        ctr.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return MegaFile(name, size, CipherInputStream(conn.inputStream, ctr))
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
