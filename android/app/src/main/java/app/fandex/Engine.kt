package app.fandex

import android.content.Context
import java.io.File

// Which game engine runs a game. The "new" engine runs the game's Ruby natively (much faster loading and
// menus, runs in its own process, no save states); the "old" one runs it inside a sandbox and is kept for
// anything the new one can't do and as a per-game switch ("Engine" in a game's options).
object Engine {
    const val NATIVE_CORE = "libmkxp-z_native.so"

    fun available(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, NATIVE_CORE).isFile

    private fun key(game: Game) = "engine.${game.id}"

    // What a game uses when it has no choice of its own. Flipped to true when the new engine is rolled out to everyone.
    const val DEFAULT_NATIVE = true

    // The new engine's game runs in its own process and can change this setting; MULTI_PROCESS makes Android re-read the file when another process changed it.
    @Suppress("DEPRECATION")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("fandex-settings", Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS)

    fun useNative(ctx: Context, game: Game): Boolean =
        available(ctx) && prefs(ctx).getString(key(game), if (DEFAULT_NATIVE) "new" else "old") == "new"

    fun setNative(ctx: Context, game: Game, native: Boolean) {
        prefs(ctx).edit().putString(key(game), if (native) "new" else "old").commit()
    }

    fun activity(ctx: Context, game: Game): Class<*> = if (useNative(ctx, game)) NativeGameActivity::class.java else GameActivity::class.java
}

// The new engine's game screen: its own process (Ruby can only be started once per process, so the process
// is ended when the game closes).
class NativeGameActivity : GameActivity() {
    override val nativeEngine get() = true
}
