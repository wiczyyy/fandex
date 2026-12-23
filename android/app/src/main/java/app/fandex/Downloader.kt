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

    open class NotAGame(msg: String) : Exception(msg)
    /** The page shows its link only to a real browser (see WebResolve). */
    class NeedsBrowser(msg: String) : Exception(msg)

    /** A download problem with a plain-words reason. kind/status/host go to the log (never the full address). */
    class Failure(val kind: String, val status: Int, val host: String, val plain: String) : NotAGame(plain) {
        init { android.util.Log.w("FanDex", "download failed: class=$kind status=$status host=$host") }
        /** Worth trying again (a hiccup, not a final answer from the site). */
        val transient get() = kind in setOf("TIMEOUT", "DROPPED", "SERVER", "RATE", "NO_INTERNET")
    }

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
        if ("mediafire.com/file/" in u) return mediaFireLink(u)
        return u
    }

    // How the file itself is asked for, when its page needed a particular way.
    private var fileAgent: String? = null
    private var fileReferer: String? = null
    private var fileCookie: String? = null
    private var fileCookieHost: String? = null // null: send the cookie to any host (browser-found links)

    private fun hostOf(url: String) = runCatching { URL(url).host.lowercase() }.getOrDefault("?")
    private fun isMediaFire(url: String) = hostOf(url).let { it == "mediafire.com" || it.endsWith(".mediafire.com") }

    private fun open(url: String, agent: String = AGENT, referer: String? = null, readMs: Int = 30_000,
                     from: Long = 0L, strict: Boolean = false, cookieSink: MutableList<String>? = null): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = if (strict) 20_000 else 15_000
            c.readTimeout = readMs
            c.setRequestProperty("User-Agent", agent)
            if (strict) {
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            if (referer != null) c.setRequestProperty("Referer", referer)
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val sendCookie = fileCookie
            if (sendCookie != null && (fileCookieHost == null || hostOf(u).endsWith(fileCookieHost!!))) c.setRequestProperty("Cookie", sendCookie)
            val code = try { c.responseCode } catch (e: java.io.IOException) {
                if (strict) throw classify(e, hostOf(u)) else throw e
            }
            if (cookieSink != null) c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }
                .forEach { en -> en.value.forEach { v -> cookieSink.add(v.substringBefore(';').trim()) } }
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: return c
                u = URL(URL(u), loc).toString()
                c.disconnect()
            } else {
                if (code >= 400) {
                    if (strict) throw failureForStatus(code, hostOf(u))
                    throw NotAGame("the site answered $code")
                }
                return c
            }
        }
        if (strict) throw Failure("REDIRECTS", 0, hostOf(u), "The download site kept sending FanDex around in circles (too many redirects).")
        throw NotAGame("too many redirects")
    }

    // ---- Plain-words reasons ----

    private fun failureForStatus(code: Int, host: String): Failure = when {
        code == 404 || code == 410 -> Failure("GONE", code, host, "The download site says this file is gone, or the link no longer works (answer $code). The game's page may have a new link.")
        code == 401 || code == 403 -> Failure("BLOCKED", code, host, "The download site refused FanDex (answer $code). Some sites only let a normal web browser download.")
        code == 429 -> Failure("RATE", code, host, "The download site says there have been too many requests (answer 429). Wait a few minutes, then try again.")
        code == 416 -> Failure("DROPPED", code, host, "The download could not be continued (answer 416).")
        code in 500..599 -> Failure("SERVER", code, host, "The download site is having trouble right now (answer $code). Try again later.")
        else -> Failure("HTTP", code, host, "The download site answered $code, which FanDex did not expect.")
    }

    private fun classify(e: java.io.IOException, host: String): Failure = when (e) {
        is java.net.SocketTimeoutException -> Failure("TIMEOUT", 0, host, "The download site took too long to answer. This happens with big files on a slow connection, or when the site is busy. Trying again later usually works.")
        is java.net.UnknownHostException -> Failure("NO_INTERNET", 0, host, "FanDex can't reach the download site. Check that your phone is online (Wi-Fi or mobile data) and try again.")
        is java.net.ConnectException, is java.net.NoRouteToHostException -> Failure("NO_INTERNET", 0, host, "FanDex can't reach the download site. Check that your phone is online (Wi-Fi or mobile data) and try again.")
        is javax.net.ssl.SSLException -> Failure("SSL", 0, host, "FanDex couldn't make a secure connection to the download site. Check that your phone's date and time are right, then try again.")
        else -> Failure("DROPPED", 0, host, "The connection dropped during the download. Try again; a steadier Wi-Fi connection helps with big files.")
    }

    /** The words for the "couldn't download" dialog, and a short detail line for bug reports. */
    fun explain(e: Throwable): Pair<String, String> {
        val f = when (e) {
            is Failure -> e
            is java.io.IOException -> classify(e, "?")
            else -> null
        }
        if (f != null) return f.plain to "${f.kind} / HTTP ${f.status} / ${f.host}"
        android.util.Log.w("FanDex", "download failed: class=${e.javaClass.simpleName} (${e.message})")
        return when (e) {
            is NeedsBrowser -> "The download page didn't show FanDex a download link, even when FanDex opened it like a browser. The site sometimes hides it from apps or asks for a check." to "NO_LINK"
            is NotAGame -> (e.message ?: "The link did not give a game file.") to "NOT_A_GAME"
            else -> "Something unexpected went wrong (${e.message ?: e.javaClass.simpleName})." to e.javaClass.simpleName
        }
    }

    // ---- MediaFire ----

    private fun unescape(s: String): String {
        var t = s.replace("\\u0026", "&").replace("\\/", "/").replace("&#x2F;", "/").replace("&#47;", "/")
            .replace("&#38;", "&").replace("&#x26;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        repeat(2) { t = t.replace("&amp;", "&") }
        return t
    }

    private fun attr(tag: String, name: String): String? =
        Regex("(?<![\\w-])" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(tag)
            ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.takeIf { it.isNotEmpty() }

    private fun decode64(s: String): String? = runCatching {
        String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), Charsets.UTF_8)
    }.recoverCatching {
        String(android.util.Base64.decode(s, android.util.Base64.URL_SAFE), Charsets.UTF_8)
    }.getOrNull()

    private fun goodLink(l: String?): Boolean {
        if (l == null || !l.startsWith("http", true)) return false
        val h = hostOf(l)
        val path = runCatching { URL(l).path }.getOrDefault("")
        return (h.endsWith(".mediafire.com") && h != "www.mediafire.com") && path.length > 1
    }

    /** Every plausible download address on a MediaFire page, best guess first. */
    fun mediaFireCandidates(rawPage: String): List<String> {
        val page = unescape(rawPage)
        val out = LinkedHashSet<String>()
        fun add(v: String?) { v?.trim()?.let { if (goodLink(it)) out.add(it) } }
        val tags = Regex("<(?:a|input|button)\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(page).map { it.value }.toList()
        // 1. the download button, in the several ways its tag has been written
        val buttons = tags.filter {
            Regex("id\\s*=\\s*[\"']downloadButton[\"']|aria-label\\s*=\\s*[\"']?Download|class\\s*=\\s*[\"'][^\"']*download_?[bB]utton|class\\s*=\\s*[\"'][^\"']*\\bdownload_link", RegexOption.IGNORE_CASE).containsMatchIn(it)
        }
        for (t in buttons) { attr(t, "data-scrambled-url")?.let { add(decode64(it)) }; add(attr(t, "href")) }
        // 2. a scrambled address anywhere
        for (t in tags) attr(t, "data-scrambled-url")?.let { add(decode64(it)) }
        Regex("data-scrambled-url=[\"']([A-Za-z0-9+/=_-]+)[\"']").findAll(page).forEach { add(decode64(it.groupValues[1])) }
        // 3. any address that looks like a file server
        Regex("https?://download[0-9]*\\.mediafire\\.com/[^\"'\\s<>\\\\)]+").findAll(page).forEach { add(it.value) }
        return out.toList()
    }

    private fun pageProblem(page: String): String? {
        val t = page.lowercase()
        return when {
            "invalid or deleted file" in t || "file has been removed" in t || "this file has been deleted" in t -> "GONE"
            "just a moment..." in t || "cf-chl" in t || "attention required! | cloudflare" in t -> "CHECK"
            else -> null
        }
    }

    private fun mediaFireLink(u: String): String {
        // Some MediaFire pages give phones (or unknown apps) a page without the
        // link, or refuse them (403); a refusal moves on to the computer's way
        // of asking. The file is then asked for the same way, from the page,
        // with the cookies the page set, as a browser would.
        fileAgent = null; fileReferer = null; fileCookie = null; fileCookieHost = null
        var lastPage = ""
        var failure: Failure? = null
        for (agent in listOf(AGENT, DESKTOP_AGENT)) {
            val jar = mutableListOf<String>()
            val page = try {
                open(u, agent, null, 45_000, 0L, true, jar).let { c -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } }
            } catch (e: Failure) {
                failure = e
                if (e.kind == "GONE") throw e
                continue
            } catch (e: java.io.IOException) {
                failure = classify(e, hostOf(u)); continue
            }
            lastPage = page
            val link = mediaFireCandidates(page).firstOrNull()
            if (link != null) {
                fileAgent = agent; fileReferer = u
                if (jar.isNotEmpty()) { fileCookie = jar.associate { it.substringBefore('=') to it }.values.joinToString("; "); fileCookieHost = "mediafire.com" }
                return link
            }
            if (pageProblem(page) == "GONE") throw Failure("GONE", 200, hostOf(u), "MediaFire says this file was removed or the link is not valid any more. The game's page may have a new link.")
        }
        if (lastPage.isEmpty()) {
            val f = failure ?: Failure("NO_LINK", 0, hostOf(u), "MediaFire gave FanDex no page.")
            // A refusal can be a browser check: a hidden browser may get through.
            if (f.kind == "BLOCKED" || f.kind == "RATE") throw NeedsBrowser(f.plain)
            throw f
        }
        val title = Regex("<title>([^<]{0,80})").find(lastPage)?.groupValues?.get(1)?.trim()
        android.util.Log.w("FanDex", "download failed: class=NO_LINK status=200 host=${hostOf(u)} title=${title ?: "none"} bytes=${lastPage.length} check=${pageProblem(lastPage) ?: "-"}")
        throw NeedsBrowser("MediaFire didn't give a download link")
    }

    private fun sleepCancellable(ms: Long, cancelled: () -> Boolean) {
        var left = ms
        while (left > 0 && !cancelled()) { Thread.sleep(250); left -= 250 }
    }

    // MediaFire files can be big (hundreds of MB): patient timeouts, a few
    // retries with a pause between, and a broken download carries on from where
    // it stopped when the site allows it.
    private fun fetchMediaFire(start: String, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean, keep: Boolean): File {
        // Left-over halves of earlier tries only take up room.
        dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        if (!keep) { fileAgent = null; fileReferer = null; fileCookie = null; fileCookieHost = null }
        val isPage = "mediafire.com/file/" in start.lowercase()
        var target: String? = if (isPage) null else start
        var part: File? = null
        var name = ""
        var done = 0L
        var total = -1L
        val pauses = longArrayOf(2_000, 6_000, 15_000)
        var attempt = 0
        while (true) {
            if (cancelled()) { part?.delete(); throw InterruptedException("cancelled") }
            try {
                if (target == null) target = mediaFireLink(start)
                val host = hostOf(target)
                val c: HttpURLConnection = try {
                    open(target, fileAgent ?: AGENT, fileReferer, 120_000, done, true)
                } catch (e: Failure) {
                    if (e.kind == "DROPPED" && e.status == 416) { part?.delete(); done = 0; open(target, fileAgent ?: AGENT, fileReferer, 120_000, 0L, true) }
                    else if (e.kind == "BLOCKED" && fileAgent != DESKTOP_AGENT) open(target, DESKTOP_AGENT, fileReferer, 120_000, done, true)
                    else throw e
                }
                val ctype = c.contentType.orEmpty().lowercase()
                if (ctype.startsWith("text/html")) {
                    val status = c.responseCode
                    c.disconnect()
                    // A stale or one-use link comes back as a page: a fresh one may work.
                    if (isPage && attempt == 0) { target = null; attempt++; continue }
                    if (!keep && isPage) throw NeedsBrowser("MediaFire sent a web page, not the file")
                    throw Failure("HTML_PAGE", status, host, "The download site sent a web page instead of the game file. Its link may have expired or the site wants a check in a browser.")
                }
                val resumed = done > 0 && c.responseCode == 206
                if (done > 0 && !resumed) { done = 0 }
                total = if (resumed) {
                    Regex("/(\\d+)\\s*$").find(c.getHeaderField("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                        ?: c.contentLengthLong.let { if (it > 0) it + done else -1L }
                } else c.contentLengthLong
                if (name.isEmpty()) name = fileName(c, start)
                val p = part ?: File(dir, "$name.part").also { part = it }
                if (total > 0 && dir.usableSpace < total - done + 32L * 1048576)
                    throw Failure("SPACE", 0, host, "There isn't enough free space on your phone for this download. It needs about ${total / 1048576 + 32} MB free; ${dir.usableSpace / 1048576} MB is free. Free up some space and try again.")
                try {
                    c.inputStream.use { input ->
                        java.io.FileOutputStream(p, resumed).use { o ->
                            val buf = ByteArray(1 shl 16)
                            var last = done
                            while (true) {
                                if (cancelled()) { p.delete(); throw InterruptedException("cancelled") }
                                val n = input.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                done += n
                                if (done - last > (1 shl 18)) { last = done; progress(done, total) }
                            }
                            progress(done, total)
                        }
                    }
                } catch (e: java.io.IOException) {
                    // what arrived stays: the next try carries on from here
                    throw classify(e, host)
                }
                if (total > 0 && done < total) throw Failure("DROPPED", 0, host, "The download stopped early (${done / 1048576} of ${total / 1048576} MB). Try again; a steadier connection helps with big files.")
                return finishArchive(dir, name, File(dir, name), p)
            } catch (e: Failure) {
                // Space, gone and refused answers are final; hiccups are tried again.
                if (!e.transient || attempt >= pauses.size) { part?.delete(); throw e }
                android.util.Log.w("FanDex", "download retry ${attempt + 1}: class=${e.kind} status=${e.status} host=${e.host} have=${done / 1048576}MB")
                sleepCancellable(pauses[attempt], cancelled)
                attempt++
                // A server error or refusal means the old link may be dead: ask the page again.
                if (isPage && e.kind != "TIMEOUT" && e.kind != "DROPPED") target = null
            }
        }
    }

    private fun finishArchive(dir: File, name: String, out: File, part: File): File {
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


    // Downloads to dir and returns the file. Checks that it really is an
    // archive (a .zip or .rar), not a web page.
    // A link found by WebResolve: asked for with that browser's name and cookies.
    fun fetch(found: WebResolve.Found, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean): File {
        fileAgent = found.agent; fileReferer = found.referer; fileCookie = found.cookie; fileCookieHost = null
        try { return fetch(found.url, dir, progress, cancelled, keep = true) } finally { fileCookie = null; fileCookieHost = null }
    }

    fun fetch(url: String, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean, keep: Boolean = false): File {
        dir.mkdirs()
        var src = url.trim()
        // Short links: follow them first to see which site the file is on.
        if ("pkmnfan.games/" in src) src = open(src).let { c -> c.disconnect(); c.url.toString() }
        if (isMediaFire(src)) return fetchMediaFire(src, dir, progress, cancelled, keep)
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
            if (!keep) { fileAgent = null; fileReferer = null; fileCookie = null; fileCookieHost = null }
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
        return finishArchive(dir, name, out, part)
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
