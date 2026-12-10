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
}
