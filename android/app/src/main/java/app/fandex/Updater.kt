package app.fandex

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// FanDex updating itself: checks the newest release on GitHub, downloads it,
// and hands it to Android's installer (Android always asks the player to
// confirm an install from outside the Play Store).
object Updater {
    private const val LATEST = "https://api.github.com/repos/wiczyyy/fandex/releases/latest"

    data class Release(val code: Int, val name: String, val apk: String, val notes: String)

    fun current(ctx: Context): Int =
        runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0)).toInt() }.getOrDefault(0)

    // The newest release, if it's newer than this copy of FanDex.
    fun check(ctx: Context): Release? = runCatching {
        val c = URL(LATEST).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        val j = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        val tag = j.optString("tag_name") // app-0.1.<n>
        val code = tag.substringAfterLast('.').toIntOrNull() ?: return null
        val assets = j.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url") ?: return null
        if (code <= current(ctx)) return null
        Release(code, tag.removePrefix("app-"), apk, j.optString("body"))
    }.getOrNull()

    fun download(ctx: Context, r: Release, progress: (Long, Long) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "FanDex-${r.name}.apk")
        var u = r.apk
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            if (c.responseCode in 300..399 && hops++ < 8) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
            break
        }
        val total = c.contentLengthLong
        c.inputStream.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n); done += n
                    progress(done, total)
                }
            }
        }
        return out
    }

    // Android needs FanDex to be allowed to install apps (asked once).
    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun askToAllowInstalls(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
        }
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

// FanDex Plus: the paid extras. Free for everyone while Plus is being built;
// the unlock comes once the Patreon is set up.
object Plus {
    fun on(@Suppress("UNUSED_PARAMETER") ctx: Context) = true
}
