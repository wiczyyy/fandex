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

    fun prepare(ctx: Context, screen: String) {
        val mk = File(systemDir(ctx), "mkxp-z")
        val rtp = File(mk, "RTP").apply { mkdirs() }
        val rtpFile = File(rtp, "Standard.mkxpz")
        val size = runCatching { ctx.assets.openFd("Standard.mkxpz").use { it.length } }.getOrDefault(-1L)
        if (!rtpFile.isFile || (size > 0 && rtpFile.length() != size)) {
            val tmp = File(rtp, "Standard.mkxpz.part")
            ctx.assets.open("Standard.mkxpz").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
            tmp.renameTo(rtpFile)
        }
        val preload = File(mk, "Scripts/Preload").apply { mkdirs() }
        val script = ctx.assets.open("fandex.rb").bufferedReader().readText().replace("%FANDEX_SCREEN%", screen)
        File(preload, "fandex.rb").writeText(script)
    }

    // Games with huge sprite folders (Infinite Fusion and its relatives) take
    // many minutes to index on Android storage. Games made for this engine use
    // exact file names, so switch the index off in their own settings file.
    private val hugeFolders = listOf("Graphics/CustomBattlers", "Graphics/Battlers/CustomBattlers", "Graphics/Battlers/spritesheets", "Graphics/Battlers/special")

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
}
