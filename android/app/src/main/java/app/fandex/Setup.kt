package app.fandex

import android.content.Context
import java.io.File

// Files the game engine needs: the RPG Maker XP run time package (graphics and
// sounds many games rely on) and FanDex's compatibility script.
object Setup {
    const val CORE = "libmkxp-z_libretro_android.so"

    // Core option that switches on a preload script: "mkxp-z_preload-" + hex of its file name.
    private fun preloadOption(file: String) =
        "mkxp-z_preload-" + file.toByteArray().joinToString("") { "%02x".format(it) }

    val PRELOAD_OPTION = preloadOption("fandex.rb")

    fun systemDir(ctx: Context) = File(ctx.filesDir, "system")
    fun savesDir(ctx: Context, game: Game) = File(ctx.filesDir, "saves/${game.id}").apply { mkdirs() }

    fun prepare(ctx: Context, screen: String, still: Boolean = false, mapOpt: Boolean = true, native: Boolean = false) {
        val mk = File(systemDir(ctx), "mkxp-z")
        val rtp = File(mk, "RTP").apply { mkdirs() }
        val rtpFile = File(rtp, "Standard.mkxpz")
        val size = runCatching { ctx.assets.openFd("Standard.mkxpz").use { it.length } }.getOrDefault(-1L)
        if (!rtpFile.isFile || (size > 0 && rtpFile.length() != size)) {
            val tmp = File(rtp, "Standard.mkxpz.part")
            ctx.assets.open("Standard.mkxpz").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
            tmp.renameTo(rtpFile)
        }
        if (native) extractRubyStdlib(ctx, mk)
        val preload = File(mk, "Scripts/Preload").apply { mkdirs() }
        val script = ctx.assets.open("fandex.rb").bufferedReader().readText().replace("%FANDEX_SCREEN%", screen).replace("%FANDEX_STILL_TILES%", if (still) "yes" else "no").replace("%FANDEX_PLATFORM%", "android").replace("%FANDEX_MAP_OPT%", if (mapOpt) "yes" else "no")
            // New engine only: where Ruby's own crash report goes (see fandex.rb, capture_ruby_report).
            .replace("%FANDEX_FILES%", if (native) ctx.filesDir.absolutePath else "")
        File(preload, "fandex.rb").writeText(script)
    }

    // New engine only: the Ruby standard library (asset ruby-stdlib-3.3.0.zip) goes to
    // <system>/mkxp-z/ruby/lib/ruby/3.3.0, where the engine puts it on Ruby's load path.
    fun extractRubyStdlib(ctx: Context, mk: File) {
        val dest = File(mk, "ruby/lib/ruby/3.3.0")
        val size = runCatching { ctx.assets.openFd("ruby-stdlib-3.3.0.zip").use { it.length } }.getOrDefault(-1L)
        val marker = File(mk, "ruby/stdlib.size")
        if (size > 0 && dest.isDirectory && marker.isFile && marker.readText().trim() == size.toString()) return
        dest.deleteRecursively()
        dest.mkdirs()
        java.util.zip.ZipInputStream(ctx.assets.open("ruby-stdlib-3.3.0.zip").buffered(1 shl 16)).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val out = File(dest, e.name)
                if (!out.canonicalPath.startsWith(dest.canonicalPath + File.separator)) { e = zin.nextEntry; continue }
                if (e.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zin.copyTo(it, 1 shl 16) }
                }
                e = zin.nextEntry
            }
        }
        marker.writeText(size.toString())
        android.util.Log.i("FanDex", "Ruby stdlib extracted to $dest")
    }

    // Games with huge sprite folders (Infinite Fusion and its relatives) take
    // many minutes to index on Android storage. Games made for this engine use
    // exact file names, so switch the index off in their own settings file.
    private val hugeFolders = listOf("Graphics/CustomBattlers", "Graphics/Battlers/CustomBattlers", "Graphics/Battlers/spritesheets", "Graphics/Battlers/special")

    // A list of the game's folders and file names, so the game script can match
    // file names whatever their letter case without reading folders itself
    // (reading a folder from inside the engine takes about a second each).
    // Huge sprite folders are left out: their files are always named exactly.
    fun writeNameIndex(gameDir: File) {
        runCatching {
            val out = StringBuilder()
            val skip = hugeFolders.map { it.lowercase() }.toSet() + setOf("fandex-companion")
            fun walk(dir: File, rel: String, depth: Int) {
                val names = dir.list() ?: return
                if (names.size > 4000) return
                out.append(if (rel.isEmpty()) "." else rel)
                names.forEach { out.append('\t').append(it) }
                out.append('\n')
                if (depth >= 6) return
                names.forEach { n ->
                    val r = if (rel.isEmpty()) n else "$rel/$n"
                    if (r.lowercase() in skip) return@forEach
                    val f = File(dir, n)
                    if (f.isDirectory) walk(f, r, depth + 1)
                }
            }
            walk(gameDir, "", 0)
            val c = File(gameDir, "fandex-companion").apply { mkdirs() }
            val tmp = File(c, ".names.tmp")
            tmp.writeText(out.toString())
            tmp.renameTo(File(c, ".names"))
            android.util.Log.i("FanDex", "Name index: ${out.length / 1024} KB")
        }
    }

    var lastFastStart = "not run"

    private fun note(msg: String) {
        lastFastStart = msg
        android.util.Log.i("FanDex", "fast start: $msg")
    }

    fun fastStart(gameDir: File): Boolean {
        val huge = hugeFolders.firstOrNull { File(gameDir, it).isDirectory }
        if (huge == null) {
            note("not needed (no huge sprite folder in ${gameDir.name}; has Graphics: ${File(gameDir, "Graphics").list()?.take(12)?.joinToString(",")})")
            return false
        }
        val conf = File(gameDir, "mkxp.json")
        return runCatching {
            if (!conf.isFile) {
                // No settings file: make one with the same old-Ruby mode the engine
                // uses for games without one, plus the faster start.
                // syntaxTransform 2: the engine only does this by itself when a game
                // has no mkxp.json, and older games need it ("when 0:").
                conf.writeText("{\n  \"pathCache\": false,\n  \"syntaxTransform\": 2\n}\n")
                note("created mkxp.json ($huge)")
                return@runCatching true
            }
            val text = conf.readText()
            // Only real settings count; lines starting with // are comments.
            val live = Regex("(?m)^(?!\\s*//)(.*?)\"pathCache\"\\s*:\\s*(true|false)")
            val updated = if (live.containsMatchIn(text)) {
                live.replace(text) { m -> m.groupValues[1] + "\"pathCache\": false" }
            } else {
                val brace = text.indexOf('{')
                if (brace < 0) return@runCatching false
                text.substring(0, brace + 1) + "\n  \"pathCache\": false," + text.substring(brace + 1)
            }
            if (updated != text) {
                val backup = File(gameDir, "mkxp.json.fandex-backup")
                if (!backup.exists()) conf.copyTo(backup)
                conf.writeText(updated)
            }
            val check = conf.readText().lines().filter { it.contains("pathCache") }.joinToString(" | ") { it.trim() }
            note("file index off ($huge); settings now: $check")
            true
        }.getOrElse { e ->
            note("failed: $e")
            false
        }
    }

    var lastRubyMode = "not checked"
    var lastEngine = "old (sandbox)"

    // Old-Ruby compatibility suits old games (they ship RPG Maker's own RGSS
    // runtime) and breaks modern ones made for this engine (they ship its Ruby).
    fun rubyMode(gameDir: File, filesDir: File? = null) {
        val names = gameDir.list()?.map { it.lowercase() } ?: emptyList()
        // Modern games: ship this engine's Ruby, or keep their scripts as loose
        // .rb files (Data/Scripts, as Infinite Fusion does). These win over an
        // old RGSS runtime file, which some modern games still ship.
        val looseRb = listOf("Data/Scripts", "Scripts").any { d ->
            File(gameDir, d).walkTopDown().maxDepth(2).any { it.isFile && it.name.endsWith(".rb", true) }
        }
        val modernSigns = names.any { Regex("ruby\\d+.*\\.dll$").containsMatchIn(it) } || looseRb
        // Safety net: the last start of this game stopped on a syntax error
        // while old-Ruby mode was on.
        val lastRun = runCatching { File(filesDir, "engine-log.txt").readText() }.getOrDefault("")
        val failedInOldMode = lastRun.contains(gameDir.name) && lastRun.contains("Compatibility mode") &&
            (lastRun.contains("syntax error") || lastRun.contains("SyntaxError") ||
                // Old-Ruby mode can also crash the engine outright on a modern
                // game's scripts (Desolation on a Retroid Pocket Duo Lite).
                lastRun.contains("Sandbox trap"))
        val modern = modernSigns || failedInOldMode
        val old = !modern && names.any { Regex("^rgss\\d.*\\.dll$").matches(it) }
        val want = when { modern -> 0; old -> 2; else -> null }
        if (want == null) { lastRubyMode = "unknown game type, engine default"; return }
        val conf = File(gameDir, "mkxp.json")
        runCatching {
            val key = Regex("(?m)^(?!\\s*//)(.*?)\"syntaxTransform\"\\s*:\\s*-?\\d+")
            if (!conf.isFile) {
                conf.writeText("{\n  \"syntaxTransform\": $want\n}\n")
            } else {
                val text = conf.readText()
                val m = key.find(text)
                val updated = when {
                    m == null -> { val b = text.indexOf('{'); if (b < 0) return@runCatching; text.substring(0, b + 1) + "\n  \"syntaxTransform\": $want," + text.substring(b + 1) }
                    // Only switch FanDex's own old-Ruby default; keep a developer's 0/1.
                    m.value.trimEnd().endsWith("2") && want == 0 -> key.replace(text) { it.groupValues[1] + "\"syntaxTransform\": 0" }
                    else -> text
                }
                if (updated != text) {
                    val backup = File(gameDir, "mkxp.json.fandex-backup")
                    if (!backup.exists()) conf.copyTo(backup)
                    conf.writeText(updated)
                }
            }
            lastRubyMode = if (modern) "modern game, old-Ruby compatibility off" else "old game, old-Ruby compatibility on"
        }.onFailure { lastRubyMode = "could not set: $it" }
    }
}
