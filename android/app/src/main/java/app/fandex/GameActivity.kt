package app.fandex

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Bundle
import android.text.Editable
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.Variable
import com.swordfish.libretrodroid.session.LibretroDroidSession
import com.swordfish.libretrodroid.session.SessionConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

open class GameActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    // True in NativeGameActivity (the new engine).
    protected open val nativeEngine: Boolean get() = false

    private val session = LibretroDroidSession
    private lateinit var game: Game
    private lateinit var frame: FrameLayout
    private var pad: View? = null
    private var started = false
    private var created = false
    private var speed = 1f
    private var fastSpeed = 2f
    private var keyboard: Keyboard? = null
    private var toolbar: android.widget.LinearLayout? = null
    private var editing = false
    private var editBar: View? = null
    private var muted = false
    private var http: HttpBridge? = null
    private var companion: CompanionPanel? = null
    private var companionHost: View? = null // portrait split: the panel with its drag handle
    private var gameSurface: SurfaceView? = null
    private var lastSurfaceSize: Pair<Int, Int>? = null

    private fun refitSurface() {
        val sv = gameSurface ?: return
        ui.removeCallbacks(refitNow)
        // Turning the screen resizes the game area several times in a row
        // (turn, companion, buttons); re-fit once, after it settles.
        ui.postDelayed(refitNow, 350)
    }

    // Hand the player a brand-new drawing surface instead of the same one
    // again: letting go of a surface finishes a moment later, and taking the
    // same one back before that failed on some phones ("already connected"),
    // which froze the picture for up to 20 seconds after turning the screen.
    private val refitNow = Runnable {
        val old = gameSurface ?: return@Runnable
        if (!attached || isFinishing) return@Runnable
        runCatching { session.detach() }
        val fresh = makeGameSurface()
        val idx = frame.indexOfChild(old).coerceAtLeast(0)
        frame.addView(fresh, idx, FrameLayout.LayoutParams(old.layoutParams as FrameLayout.LayoutParams))
        frame.removeView(old)
        gameSurface = fresh
        lastSurfaceSize = null
        runCatching { session.attach(fresh) }
    }

    private var surfaceRate = 60f

    private fun makeGameSurface(): SurfaceView = SurfaceView(this).also { surface ->
        surface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(h: android.view.SurfaceHolder) {
                if (android.os.Build.VERSION.SDK_INT >= 30)
                    runCatching { h.surface.setFrameRate(surfaceRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
            }
            // The screen turned or the game area was resized (portrait split):
            // give the player a new surface so it re-fits the picture.
            override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {
                if (!attached || surface !== gameSurface) return
                val size = w to hh
                if (lastSurfaceSize != null && lastSurfaceSize != size) refitSurface()
                lastSurfaceSize = size
            }
            override fun surfaceDestroyed(h: android.view.SurfaceHolder) {}
        })
    }
    private val prefs by lazy { getSharedPreferences("fandex-settings", MODE_PRIVATE) }
    private fun opt(name: String, def: Boolean) = prefs.getBoolean(name, def)
    private fun setOpt(name: String, v: Boolean) = prefs.edit().putBoolean(name, v).apply()

    // Gameplay switches (Settings > Gameplay), kept for each game and handed to
    // the game script in fandex-companion/gameplay.json.
    private fun gopt(name: String) = prefs.getBoolean("$name.${game.id}", false)
    private fun setGopt(name: String, v: Boolean) { prefs.edit().putBoolean("$name.${game.id}", v).apply(); writeGameplay() }
    // Shiny odds (0 = the game's own) and the shiny alert, also per game.
    private fun shinyOdds() = prefs.getInt("shinyOdds.${game.id}", 0)
    private fun shinyAlertOn() = prefs.getBoolean("shinyAlert.${game.id}", true)
    private fun shinyOddsLabel(n: Int) = if (n <= 0) "Game's own" else "1 in ${String.format(java.util.Locale.US, "%,d", n)}"
    private fun pickShinyOdds() {
        val values = intArrayOf(0, 1024, 512, 128, 32)
        val names = arrayOf("Game's own (usually 1 in 4,096)", "1 in 1,024", "1 in 512", "1 in 128", "1 in 32")
        var back = false
        AlertDialog.Builder(this)
            .setTitle("Shiny odds")
            .setSingleChoiceItems(names, values.indexOf(shinyOdds()).coerceAtLeast(0)) { d, i ->
                prefs.edit().putInt("shinyOdds.${game.id}", values[i]).apply()
                writeGameplay()
                back = true
                d.dismiss()
            }
            .setNegativeButton("Back") { _, _ -> back = true }
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (back) showMenu() else if (started) session.start() }
            .show()
    }

    // The shiny alert over the game: the script leaves alert.json in the
    // companion folder; looked at twice a second.
    private val shinyWatch = object : Runnable {
        override fun run() {
            runCatching {
                val dirs = listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(this@GameActivity, game)).map { File(it, "fandex-companion") }
                ShinyAlert.poll(frame, dirs, playStart, shinyAlertOn())
            }
            ui.postDelayed(this, 500)
        }
    }

    private fun companionDirs() =
        listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(this, game)).map { File(it, "fandex-companion") }

    // ---- Game keys (Settings > Tools): a game's extra keyboard keys ----
    private var pinView: View? = null
    private fun keyTap(k: GameKeys.Key) {
        val c = GameKeys.code(k.key) ?: return
        ui.postDelayed({
            session.sendKeyboardEvent(true, c, 0)
            ui.postDelayed({ session.sendKeyboardEvent(false, c, 0) }, 150)
        }, 350)
    }
    private fun refreshPins() {
        pinView?.let { frame.removeView(it) }
        pinView = GameKeys.pinBar(this, GameKeys.pins(prefs, game.id), prefs.getInt("padAlpha", 100) / 100f) { k, down ->
            GameKeys.code(k.key)?.let { session.sendKeyboardEvent(down, it, 0) }
        }
        pinView?.let { frame.addView(it, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12) }) }
        toolbar?.bringToFront(); keyboard?.bringToFront(); editBar?.bringToFront()
    }
    private fun showGameKeys() {
        Thread {
            val keys = GameKeys.load(companionDirs())
            ui.post {
                if (isFinishing) return@post
                GameKeys.show(this, prefs, game.id, game.title, keys, press = { keyTap(it) },
                    pinsChanged = { refreshPins() }, closed = { if (started && !isFinishing) session.start() })
            }
        }.start()
    }

    // Autosave every N minutes (0 = off), per game.
    private fun autoSave() = prefs.getInt("autoSave.${game.id}", 0)
    private fun autoSaveLabel(n: Int) = if (n <= 0) "Off" else "Every $n min"
    private fun pickAutoSave() {
        val values = intArrayOf(0, 5, 10, 15, 30)
        val names = arrayOf("Off", "Every 5 minutes", "Every 10 minutes", "Every 15 minutes", "Every 30 minutes")
        var back = false
        AlertDialog.Builder(this)
            .setTitle("Autosave")
            .setSingleChoiceItems(names, values.indexOf(autoSave()).coerceAtLeast(0)) { d, i ->
                prefs.edit().putInt("autoSave.${game.id}", values[i]).apply()
                writeGameplay()
                back = true
                d.dismiss()
            }
            .setNegativeButton("Back") { _, _ -> back = true }
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (back) showMenu() else if (started) session.start() }
            .show()
    }
    private fun saveNow() {
        val json = "{\"id\":${System.currentTimeMillis()}}"
        Thread { companionDirs().forEach { d -> runCatching { d.mkdirs(); File(d, "save.json").writeText(json) } } }.start()
    }

    private fun writeGameplay() {
        val json = "{\"wildOff\":${gopt("wildOff")},\"noHms\":${gopt("noHms")},\"runIndoors\":${gopt("runIndoors")}," +
            "\"shinyOdds\":${shinyOdds()},\"shinyAlert\":${shinyAlertOn()},\"autoSave\":${autoSave()}}"
        Thread {
            val dirs = listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(this, game)).map { File(it, "fandex-companion") }
            dirs.forEach { d -> runCatching { d.mkdirs(); File(d, "gameplay.json").writeText(json) } }
        }.start()
    }

    // A saves file picked from Settings > Tools > Get saves.
    private val pickSaves = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SaveTransfer.fromFile(uri)
    }
    private var autoFire = false
    private var info: TextView? = null
    private var infoBox: View? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var loading: TextView
    private var attached = false
    private val held = HashSet<Int>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    // On-screen button size, from the settings (60%–160%).
    private fun pd(v: Int) = (v * resources.displayMetrics.density * padScale() / 100f).toInt()

    // Button size is kept apart for upright and sideways; upright starts a bit
    // smaller, so the game and the companion both get their full size.
    private fun padScaleKey() = if (upright()) "padScaleP" else "padScale"
    private fun padScale() = prefs.getInt(padScaleKey(), if (upright()) 80 else 100)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        watchUiThread()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        if (opt("portrait", false)) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        val id = intent.getStringExtra("id")
        game = Library.load(this).firstOrNull { it.id == id } ?: run { finish(); return }
        // A home-screen shortcut opens this (old engine) screen; pass it on to the new engine's when that is the one to use.
        if (!nativeEngine && Engine.useNative(this, game)) {
            startActivity(Intent(this, NativeGameActivity::class.java).putExtras(intent))
            finish()
            return
        }
        game.played = System.currentTimeMillis()
        fastSpeed = prefs.getFloat("fastSpeed", 2f)
        Library.update(this, game)
        CrashReport.gameStarted(this, game.title)

        frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        loading = TextView(this).apply {
            text = "Starting ${game.title}…"
            setTextColor(Color.rgb(200, 200, 210))
            textSize = 16f
            gravity = Gravity.CENTER
        }
        frame.addView(loading, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = showMenu()
        })

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                Setup.prepare(this@GameActivity, game.screen, still = !opt("animTiles", true), mapOpt = opt("mapOpt", true), native = nativeEngine)
                http = HttpBridge(File(game.dir), Setup.savesDir(this@GameActivity, game)).also { it.start() }
                // The companion panel's folder: the game script writes there only if it exists.
                runCatching {
                    val c = File(game.dir, "fandex-companion")
                    c.mkdirs()
                    c.listFiles()?.forEach { if (it.isFile && !it.name.startsWith(".")) it.delete() }
                    File(c, ".nomedia").createNewFile()
                    // The engine writes into its save folder: clear last time's there too.
                    GameFolders.writeDirs(Setup.savesDir(this@GameActivity, game)).forEach { w ->
                        File(w, "fandex-companion").listFiles()?.forEach { if (it.isFile && it.name.endsWith(".json")) it.delete() }
                    }
                }
                Setup.fastStart(File(game.dir))
                Thread { Setup.writeNameIndex(File(game.dir)) }.apply { isDaemon = true }.start()
                Setup.rubyMode(File(game.dir), filesDir)
            }
            startGame(pickRefresh())
        }
    }

    // For the report: buttons reach the game through the app's main thread, so
    // if that thread is busy (drawing the companion, say), the game gets the
    // press late. Note every time it was busy for a quarter second or more.
    private var uiStalls = 0
    private fun watchUiThread() {
        var last = 0L
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                if (last != 0L) {
                    val ms = (t - last) / 1_000_000
                    if (ms >= 250 && uiStalls++ < 40)
                        android.util.Log.i("FanDex", "App busy for $ms ms (buttons wait meanwhile)")
                }
                last = t
                if (!isFinishing) android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        android.view.Choreographer.getInstance().postFrameCallback(cb)
    }

    // When the game quits from its own menu, the engine asks to shut down:
    // close the game (otherwise the screen went black and the music played on).
    private val quitWatch = object : Runnable {
        override fun run() {
            if (isFinishing) return
            if (runCatching { com.swordfish.libretrodroid.LibretroDroid.takeShutdownRequest() }.getOrDefault(false)) {
                android.util.Log.i("FanDex", "The game quit; closing it")
                val err = gameError()
                if (retryOldRuby(err)) return
                if (err != null) {
                    Reporter.ask(this@GameActivity, game.title, "${game.title} ran into an error and closed:\n$err",
                        CrashReport.menuReport(this@GameActivity, game.title, scriptsNote()), trigger = "error") { finish() }
                } else finish()
                return
            }
            // The engine stops on a syntax error without asking to close:
            // look for one in the first minute.
            if (System.currentTimeMillis() - watchStart < 60_000 && retryOldRuby(gameError())) return
            checkStuck()
            window.decorView.postDelayed(this, 500)
        }
    }

    private val watchStart = System.currentTimeMillis()

    // Old games (Ruby 1.8 era, like GS Vitro) use syntax today's Ruby refuses
    // ("when 0:"). The engine can translate it: switch that on for this game
    // and start it again, once.
    // While the companion reads a line aloud, the game plays at a third of its volume.
    private fun duckSound(on: Boolean) {
        val gain = prefs.getFloat("gain", -1f)
        // Below 1 the engine turns the game down (eased, so no click).
        runCatching { session.setAudioGain(if (on) (if (gain > 0f) minOf(gain, 1f) else 1f) * 0.25f else gain) }
    }

    private fun retryOldRuby(err: String?): Boolean {
        val oldKey = "oldRuby.${game.id}"
        if (err == null || "SyntaxError" !in err || prefs.getBoolean(oldKey, false)) return false
        // Only this run's log (not one left from the last game).
        if (File(filesDir, "engine-log.txt").lastModified() < watchStart) return false
        android.util.Log.i("FanDex", "Old Ruby syntax: restarting with the engine's compatibility mode")
        prefs.edit().putBoolean(oldKey, true).commit()
        Toast.makeText(this, "Older game: starting it again in compatibility mode", Toast.LENGTH_LONG).show()
        recreateGame()
        return true
    }

    // The game's own error message, if it stopped because of one.
    private fun gameError(): String? = runCatching {
        val lines = File(filesDir, "engine-log.txt").readLines()
        val i = lines.indexOfFirst { it.contains("[mkxp-z exception]") || it.contains("Game threw an exception") }
        if (i < 0) null else lines.drop(i).filter { it.contains("[mkxp-z exception]") }.take(3)
            .joinToString("\n") { it.substringAfter("[mkxp-z exception]").trim() }
            // The native engine words it differently ("Script '...' line N: SyntaxError occurred.")
            // and prints Ruby's own report just before it ("... in `first': wrong number of
            // arguments (ArgumentError)" plus "from ..." lines): quote that.
            .ifBlank { nativeError(lines, i) }
    }.getOrNull()

    private fun nativeError(lines: List<String>, at: Int): String {
        val head = lines.take(at + 1).indexOfLast { Regex("\\((\\w+(::\\w+)*)\\)\\s*$").containsMatchIn(it) && it.contains(": ") }
        if (head >= 0) {
            val t = lines.drop(head).take(4).joinToString("\n") { it.substringAfter("] ").trim() }
            return t.take(500)
        }
        return lines.lastOrNull { it.contains("SyntaxError") }?.substringAfter("] ")?.trim()?.take(200) ?: "(no details)"
    }

    // A game that stops drawing for a long time (frozen, or stuck on a black
    // screen) gets a window offering to send a report.
    private var stuckFrames = -1L
    private var stuckSince = 0L
    private var stuckLimit = 90_000L
    private var stuckHinted = false
    private var stuckAsked = false
    private val playStart = System.currentTimeMillis()

    private fun checkStuck() {
        if (!attached || !started || stuckAsked) return
        val now = System.currentTimeMillis()
        val f = runCatching { com.swordfish.libretrodroid.LibretroDroid.frameCount() }.getOrDefault(-1L)
        // Menus and other windows pause the game on purpose, so they don't count.
        if (f != stuckFrames || !hasWindowFocus() || f <= 0) {
            if (f != stuckFrames && stuckMarked) { stuckMarked = false; CrashReport.clearStuck(this) }
            stuckFrames = f; stuckSince = now; stuckHinted = false; return
        }
        // A short note first: many games pause while loading a map or a save.
        if (!stuckHinted && now - stuckSince >= 15_000L) {
            stuckHinted = true
            Toast.makeText(this, "Still loading… Some games take a while here. Hang on.", Toast.LENGTH_LONG).show()
        }
        if (now - stuckSince < stuckLimit) return
        stuckAsked = true
        stuckMarked = true
        CrashReport.markStuck(this, game.title)
        android.util.Log.w("FanDex", "The game drew nothing for ${(now - stuckSince) / 1000} s")
        AlertDialog.Builder(this)
            .setTitle("${game.title} isn't responding")
            .setMessage("The game hasn't drawn anything for ${(now - stuckSince) / 1000} seconds.\n\nSome games take a long time to load a new game, a save or a big map, especially the first time or on slower phones. If it's loading, it will carry on by itself. If it stays stuck, send a report so it can be fixed.")
            .setPositiveButton("Keep waiting") { _, _ -> stuckLimit += 90_000L; stuckSince = System.currentTimeMillis(); stuckAsked = false }
            .setNeutralButton("Send report") { _, _ ->
                Reporter.ask(this, game.title, "${game.title} stopped responding.", CrashReport.menuReport(this, game.title, scriptsNote()), trigger = "stuck") {
                    stuckLimit += 90_000L; stuckSince = System.currentTimeMillis(); stuckAsked = false
                }
            }
            .setNegativeButton("Quit") { _, _ -> quitStuck() }
            .setCancelable(false)
            .show()
    }

    // A frozen game can't shut down normally (closing waits for the engine,
    // which is stuck), so FanDex closes itself fully a moment later.
    private var stuckMarked = false
    private fun quitStuck() {
        // Don't wait for the engine at all: it keeps running flat out (and the
        // music keeps looping) while it's stuck, and waiting froze the phone.
        // Leave the report note, take FanDex off the screen and stop it now.
        CrashReport.markStuck(this, game.title)
        runCatching { session.setAudioGain(0f) }
        runCatching { finishAndRemoveTask() }
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun startGame(refresh: Float) {
        writeGameplay()
        ui.removeCallbacks(shinyWatch); ui.postDelayed(shinyWatch, 1500)
        refreshPins()
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        runCatching { com.swordfish.libretrodroid.LibretroDroid.takeShutdownRequest() } // clear a leftover from last time
        window.decorView.postDelayed(quitWatch, 2000)
        // A copy of this game's saves each time it opens (see SaveBackup).
        Thread({ android.util.Log.i("FanDex", "Save backup: " + SaveBackup.run(applicationContext, game)) }, "fandex-backup").start()
        Setup.lastEngine = if (nativeEngine) "new (native Ruby)" else "old (sandbox)"
        runCatching { File(filesDir, "engine.txt").writeText(Setup.lastEngine) }   // the crash report is built in the other process
        val config = SessionConfig(
            coreFilePath = File(applicationInfo.nativeLibraryDir, if (nativeEngine) Engine.NATIVE_CORE else Setup.CORE).absolutePath,
            game = SessionConfig.GameSource.Path(game.gameIni.absolutePath),
            systemDirectory = Setup.systemDir(this).absolutePath,
            savesDirectory = Setup.savesDir(this, game).absolutePath,
            variables = arrayOf(
                Variable(Setup.PRELOAD_OPTION, "enabled"),
                Variable("mkxp-z_frameSkip", if (opt("perf", false)) "enabled" else "disabled"),
                // JoiPlay's speed trick: skip a slow driver workaround most phones don't need.
                // Performance mode used to turn the driver workaround off too, but on some
                // screens (AYN Thor) that leaves old text behind in menus.
                Variable("mkxp-z_subImageFix", "default"),
                // Games that need it get the engine's old-Ruby syntax translation.
                Variable("mkxp-z_syntaxTransform", if (prefs.getBoolean("oldRuby.${game.id}", false)) "2" else "inherit"),
            ),
            glesVersion = if (am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000) SessionConfig.GlesVersion.GLES_3 else SessionConfig.GlesVersion.GLES_2,
            refreshRate = refresh,
            // Portrait: the game at the top, buttons below it.
            viewportAlignment = if (opt("portrait", false)) com.swordfish.libretrodroid.ViewportAlignment.TOP else com.swordfish.libretrodroid.ViewportAlignment.CENTER,
            // A soft, blurred copy of the game fills the bars at the sides.
            immersiveMode = if (opt("blurbg", false)) com.swordfish.libretrodroid.ImmersiveMode() else null,
        )
        surfaceRate = refresh
        val surface = makeGameSurface()
        frame.addView(surface, 0, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        gameSurface = surface
        // A game closed a moment ago can still hold the engine; let it go first.
        runCatching { session.create(config) }.onFailure {
            if (it !is IllegalStateException) throw it
            runCatching { session.destroy() }
            session.create(config)
        }
        created = true
        // The engine reads the game's files before the first frame. For big games
        // (thousands of pictures) that can take minutes. Show the game only once
        // it has loaded, so the screen keeps responding meanwhile.
        lifecycleScope.launch {
            val slow = launch {
                kotlinx.coroutines.delay(6000)
                loading.text = "Loading ${game.title}…\n\nBig games can take a few minutes the first time, and some games also pause for a while when you start a new game or load a save. That is normal."
            }
            CrashReport.loadingShown = true
            runCatching { session.getControllers() }
            CrashReport.loadingShown = false
            slow.cancel()
            if (isFinishing || isDestroyed) return@launch
            session.attach(surface)
            lastSurfaceSize = surface.width to surface.height
            attached = true
            runCatching { session.setAudioGain(prefs.getFloat("gain", -1f)) }
            frame.removeView(loading)
            applyStretch()
        }
        lifecycleScope.launch {
            session.errors.collect { err ->
                CrashReport.note(this@GameActivity, "${game.title}: " + android.util.Log.getStackTraceString(err))
                AlertDialog.Builder(this@GameActivity)
                    .setTitle("The game stopped")
                    .setMessage("${game.title} couldn't keep running.\n\n${err.message ?: err.javaClass.simpleName}")
                    .setPositiveButton("Back to My games") { _, _ -> finish() }
                    .setNeutralButton("Send report") { _, _ ->
                        Reporter.ask(this@GameActivity, game.title, "${game.title} couldn't keep running.", CrashReport.menuReport(this@GameActivity, game.title, scriptsNote()), trigger = "error") { finish() }
                    }
                    .setCancelable(false).show()
            }
        }
        addToolbar()
        // Two screens: the companion opens on the other one by itself.
        if (opt("companionSecond", true) && secondDisplay() != null) { showOnSecondScreen(); paintToolbar() }
        ui.post(infoTick)
        (getSystemService(Context.INPUT_SERVICE) as InputManager).registerInputDeviceListener(this, null)
        updatePad()
        if (started) session.start()
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (created) session.start()
    }

    override fun onStop() {
        started = false
        if (created) session.stop()
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { second?.dismiss() }; second = null
        if (created) {
            (getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(this)
            if (attached) session.detach()
            session.destroy()
            CrashReport.gameEnded(this)
            // The library checks how fast it ran (see Reporter.afterGame).
            prefs.edit().putString("pendingSpeedGame", game.title)
                .putFloat("pendingSpeedMin", ((System.currentTimeMillis() - playStart) / 60000.0).toFloat()).commit()
        }
        ui.removeCallbacksAndMessages(null)
        android.view.Choreographer.getInstance().removeFrameCallback(pacer)
        http?.stop()
        super.onDestroy()
        if (restartAfterClose) {
            val again = Intent(applicationContext, this@GameActivity.javaClass).putExtras(intent)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val app = applicationContext
            if (nativeEngine) {
                runCatching { app.startActivity(again) }
            } else {
                // The engine shuts down on its own thread; give it a moment.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ app.startActivity(again) }, 900)
            }
        }
        // The new engine's Ruby can't be started a second time in one process, and the game runs in its own
        // process (see the manifest), so that process goes away when the game closes.
        if (nativeEngine) android.os.Process.killProcess(android.os.Process.myPid())
    }

    // ---- Menu ----

    // Smooth motion: many Pokémon Essentials games (Infinite Fusion among them)
    // run at 40 frames a second. On a 60 Hz screen those frames show for
    // 2, 1, 2, 1 screen refreshes, which judders. At 120 Hz every frame shows
    // for exactly 3 (and a 60 fps game for exactly 2), so the screen is switched
    // to 120 Hz when it has that mode, and the engine is told to keep time at
    // that rate. If the screen doesn't actually switch, 60 Hz is used as before
    // (telling the engine 120 on a 60 Hz screen would run the game at half speed).
    @Suppress("DEPRECATION")
    private suspend fun pickRefresh(): Float {
        // Off for now: at 120 Hz Infinite Fusion froze on a black screen after
        // loading (Dec 2026), and the engine rounds 1/120 s down, so a 40 fps game
        // would show at 30. Needs an engine fix before it can come back.
        if (false && opt("hz120", false)) {
            val d = windowManager.defaultDisplay
            val cur = d.mode
            val m = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight && it.refreshRate in 119f..121f }
                .minByOrNull { Math.abs(it.refreshRate - 120f) }
            if (m != null) {
                window.attributes = window.attributes.also { it.preferredDisplayModeId = m.modeId }
                for (i in 0 until 30) {
                    if (windowManager.defaultDisplay.refreshRate in 119f..121f) {
                        android.util.Log.i("FanDex", "Screen: 120 Hz (smooth motion)")
                        return m.refreshRate
                    }
                    kotlinx.coroutines.delay(50)
                }
                android.util.Log.i("FanDex", "Screen: didn't switch to 120 Hz, using 60 Hz")
            }
        }
        val r = use60Hz()
        android.util.Log.i("FanDex", "Screen: $r Hz")
        return r
    }

    // Games run at 60 frames a second. On 90/120 Hz screens, ask for 60 Hz so
    // every game frame is shown for the same time.
    @Suppress("DEPRECATION")
    private fun use60Hz(): Float {
        val d = windowManager.defaultDisplay
        val cur = d.mode
        val m = d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight && it.refreshRate in 59f..61f }
            .minByOrNull { Math.abs(it.refreshRate - 60f) }
        if (m != null) window.attributes = window.attributes.also { it.preferredDisplayModeId = m.modeId }
        // Pacing is the same at 60 either way; this lets the engine lock to the screen.
        return m?.refreshRate ?: if (d.refreshRate > 61f) 60f else d.refreshRate
    }

    // ---- Speed ----
    // Whole speeds (2×, 3×) run that many game frames per screen frame.
    // In-between speeds (1.5×) mix 1 and 2 frames so they average out.
    private var speedAcc = 0f
    private val pacer = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (speed % 1f == 0f) return
            speedAcc += speed
            val n = speedAcc.toInt().coerceAtLeast(1)
            speedAcc -= n
            session.frameSpeed = n
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun setSpeed(v: Float) {
        speed = v
        android.view.Choreographer.getInstance().removeFrameCallback(pacer)
        speedAcc = 0f
        if (v % 1f == 0f) session.frameSpeed = v.toInt()
        else android.view.Choreographer.getInstance().postFrameCallback(pacer)
        updateInfo()
        paintToolbar()
    }

    // Performance mode: when the game can't keep up (busy cutscenes), skip
    // drawing some frames instead of slowing the game down.
    private fun setPerformance(on: Boolean) {
        setOpt("perf", on)
        lifecycleScope.launch {
            runCatching { session.updateVariables(Variable("mkxp-z_frameSkip", if (on) "enabled" else "disabled")) }
        }
        Toast.makeText(this, if (on) "Performance mode on. Fully applies next time you start the game." else "Performance mode off. Fully applies next time you start the game.", Toast.LENGTH_LONG).show()
    }

    // Cheats for Pokémon Essentials games. The app holds F13 and taps a
    // number key; FanDex's game script does the rest.
    // Touch battle: hold F13, tap the number-pad key for the move or action, let go.
    private fun touchKey(code: Int) {
        ui.post {
            session.sendKeyboardEvent(true, 294, 0)
            session.sendKeyboardEvent(true, code, 0)
            ui.postDelayed({
                session.sendKeyboardEvent(false, code, 0)
                session.sendKeyboardEvent(false, 294, 0)
            }, 90)
        }
    }

    private fun showCheats() {
        val names = arrayOf("Heal party", "Get items (balls, Rare Candies, Full Restores)", "Level up party (+1)", "Walk through walls (on/off)", "Add 10,000 money")
        var back = false
        AlertDialog.Builder(this)
            .setTitle("Cheats")
            .setItems(names) { _, i ->
                val digit = '1'.code + i
                ui.postDelayed({
                    session.sendKeyboardEvent(true, 294, 0)
                    session.sendKeyboardEvent(true, digit, 0)
                    ui.postDelayed({
                        session.sendKeyboardEvent(false, digit, 0)
                        session.sendKeyboardEvent(false, 294, 0)
                        Toast.makeText(this, "${names[i].substringBefore(" (")}: done", Toast.LENGTH_SHORT).show()
                    }, 250)
                }, 400)
            }
            .setNegativeButton("Back") { _, _ -> back = true }
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (back) showMenu() else if (started) session.start() }
            .show()
    }

    private fun speedLabel(v: Float) = if (v % 1f == 0f) "${v.toInt()}×" else "${v}×"

    // ---- Quick buttons: a slim bar on the right that tucks away ----

    private fun glass(radius: Int = 14, alpha: Int = 150) = TypeMarks.withMark(GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(Color.argb(alpha, 30, 28, 38))
        setStroke(dp(1), Color.argb(70, 255, 255, 255))
    }, null, 0, dp(radius).toFloat(), rim = dp(1).toFloat() * 1.5f)

    private val toolButtons = HashMap<String, TextView>()
    // The same quick buttons, kept for the upright button panel (see buildUprightPad).
    private class ToolSpec(val label: String, val desc: String, val onLong: (() -> Unit)?, val onTap: () -> Unit)
    private val toolSpecs = LinkedHashMap<String, ToolSpec>()
    private val padTools = HashMap<String, TextView>()
    private var companionBack: View? = null
    private var companionFitWithPad = false

    private fun addToolbar() {
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = glass(22)
        }
        fun tool(id: String, label: String, desc: String, onLong: (() -> Unit)? = null, onTap: () -> Unit) {
            toolSpecs[id] = ToolSpec(label, desc, onLong, onTap)
            val t = TextView(this).apply {
                text = label
                textSize = 17f
                gravity = Gravity.CENTER
                contentDescription = desc
                setTextColor(Color.WHITE)
                setOnClickListener { buzz(it); onTap() }
                if (onLong != null) setOnLongClickListener { buzz(it); onLong(); true }
            }
            toolButtons[id] = t
            bar.addView(t, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(0, dp(2), 0, dp(2)) })
        }
        tool("menu", "☰", "Menu") { showMenu() }
        tool("keys", "⌨", "Keyboard") { toggleKeyboard() }
        tool("dex", "◧", "Companion: live map and party") { toggleCompanion() }
        tool("fast", "»", "Fast forward (hold to pick the speed)", onLong = { session.stop(); pickSpeed() }) {
            setSpeed(if (speed == 1f) fastSpeed else 1f)
        }
        tool("pad", "◎", "Show or hide on-screen buttons") { forcePad = pad == null; updatePad(); paintToolbar() }
        tool("edit", "✥", "Move on-screen buttons") { startEditing() }
        tool("hide", "›", "Tuck the bar away") { setToolbarOpen(!opt("toolbarOpen", true)) }
        toolbar = bar
        frame.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(8), 0) })
        setToolbarOpen(opt("toolbarOpen", true))
    }

    // Upright with the companion docked, the quick buttons lie flat in the
    // strip between the game and the companion (flatTop = that strip's top),
    // so they cover neither. Otherwise: the slim column at the right edge.
    private fun placeToolbar(flatTop: Int? = null) {
        val bar = toolbar ?: return
        val flat = flatTop != null
        bar.orientation = if (flat) android.widget.LinearLayout.HORIZONTAL else android.widget.LinearLayout.VERTICAL
        bar.setPadding(dp(4), if (flat) dp(1) else dp(4), dp(4), if (flat) dp(1) else dp(4))
        for (i in 0 until bar.childCount) {
            val v = bar.getChildAt(i)
            (v.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let {
                if (flat) it.setMargins(dp(2), 0, dp(2), 0) else it.setMargins(0, dp(2), 0, dp(2))
                v.layoutParams = it
            }
        }
        bar.layoutParams = if (flat)
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, flatTop!! + dp(2), dp(8), 0) }
        else
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(8), 0) }
    }

    private fun setToolbarOpen(open: Boolean) {
        setOpt("toolbarOpen", open)
        for ((id, v) in toolButtons) if (id != "hide") v.visibility = if (open) View.VISIBLE else View.GONE
        toolButtons["hide"]?.text = if (open) "›" else "‹"
        toolbar?.background = if (open) glass(22) else glass(22, 90)
        paintToolbar()
    }

    private fun paintToolbar() {
        fun lit(id: String, on: Boolean) {
            toolButtons[id]?.apply {
                setTextColor(Color.WHITE)
                // Same red as the companion's tab bar: dark red with a red outline.
                background = if (on) TypeMarks.withMark(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(200, 0x6E, 0x1A, 0x2C)); setStroke(dp(1), Color.argb(230, 0xE8, 0x46, 0x5F)) }, null, 0, dp(20).toFloat(), rim = dp(1).toFloat() * 1.5f) else null
            }
            padTools[id]?.background = padToolBox(on)
        }
        lit("keys", keyboard != null)
        lit("dex", companion != null || second != null)
        lit("fast", speed != 1f)
        lit("pad", pad != null)
        lit("edit", editing)
        toolButtons["fast"]?.text = if (speed != 1f) speedLabel(speed) else "»"
        toolButtons["fast"]?.textSize = if (speed != 1f) 12f else 17f
        padTools["fast"]?.text = if (speed != 1f) speedLabel(speed) else "»"
        syncToolbar()
    }

    private fun padToolBox(on: Boolean) = TypeMarks.withMark(GradientDrawable().apply {
        cornerRadius = pd(10).toFloat()
        if (on) { setColor(Color.argb(200, 0x6E, 0x1A, 0x2C)); setStroke(dp(1), Color.argb(230, 0xE8, 0x46, 0x5F)) }
        else { setColor(Color.argb(150, 40, 38, 50)); setStroke(dp(1), Color.argb(80, 255, 255, 255)) }
    }, null, 0, pd(10).toFloat(), rim = dp(1).toFloat() * 1.5f)

    // Upright with the on-screen buttons shown, the quick buttons live in the
    // middle of the button panel; the floating bar comes back otherwise.
    // (While typing the button panel is hidden, so the bar must come back:
    // it holds the keyboard button that closes the keyboard.)
    private fun toolsInPad() = padTools.isNotEmpty() && pad != null && pad?.visibility == View.VISIBLE && keyboard == null && upright()

    private fun syncToolbar() {
        toolbar?.visibility = if (toolsInPad()) View.GONE else View.VISIBLE
    }

    // ---- Companion panel (live map and party) ----

    // ---- Second screen (AYN Thor and other dual-screen devices) ----

    private var second: android.app.Presentation? = null

    private fun secondDisplay(): android.view.Display? {
        val dm = getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        @Suppress("DEPRECATION") val mine = windowManager.defaultDisplay.displayId
        return dm.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull { it.displayId != mine }
            ?: dm.displays.firstOrNull { it.displayId != mine && it.state != android.view.Display.STATE_OFF }
    }

    // The companion fills the other screen. It never takes the controller: the
    // game keeps the buttons, the companion only takes taps.
    private fun showOnSecondScreen(): Boolean {
        val d = secondDisplay() ?: return false
        return runCatching {
            val pres = object : android.app.Presentation(this, d) {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    CompanionColors.configure(this@GameActivity, File(game.dir))
                    val holder = FrameLayout(context).apply { setBackgroundColor(CompanionColors.SCREEN) }
                    val m = (8 * context.resources.displayMetrics.density).toInt()
                    holder.addView(CompanionPanel(context, File(game.dir), Setup.savesDir(this@GameActivity, game)).also { it.touch = ::touchKey; it.duck = ::duckSound; it.saveNow = ::saveNow },
                        FrameLayout.LayoutParams(-1, -1).apply { setMargins(m, m, m, m) })
                    setContentView(holder)
                }
            }
            pres.show()
            second = pres
            true
        }.getOrElse { false }
    }

    private fun toggleCompanion() {
        second?.let { runCatching { it.dismiss() }; second = null; setOpt("companionSecond", false); paintToolbar(); return }
        if (companion == null && secondDisplay() != null && showOnSecondScreen()) { setOpt("companionSecond", true); paintToolbar(); return }
        val c = companion
        if (c != null) {
            val host = companionHost
            if (host != null) {
                frame.removeView(host); companionHost = null
                companionBack?.let { frame.removeView(it) }; companionBack = null
                gameSurface?.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
                placeToolbar()
            } else {
                c.animate().translationX(c.width.toFloat() + dp(80)).alpha(0f).setDuration(180)
                    .withEndAction { frame.removeView(c) }.start()
            }
            companion = null
        } else {
            CompanionColors.configure(this, File(game.dir))
            val p = CompanionPanel(this, File(game.dir), Setup.savesDir(this, game)).also { it.touch = ::touchKey; it.duck = ::duckSound; it.saveNow = ::saveNow }
            val dm = resources.displayMetrics
            val portrait = dm.heightPixels > dm.widthPixels
            if (portrait) {
                dockCompanion(p)
                companion = p
                toolbar?.bringToFront(); paintToolbar()
                return
            }
            val lp = if (portrait)
                FrameLayout.LayoutParams(-1, (dm.heightPixels * 0.42f).toInt(), Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(10)) }
            else
                FrameLayout.LayoutParams(minOf(dp(340), (dm.widthPixels * 0.42f).toInt()), -1, Gravity.END).apply { setMargins(0, dp(10), dp(64), dp(10)) }
            frame.addView(p, lp)
            p.translationX = if (portrait) 0f else dp(360).toFloat()
            p.translationY = if (portrait) dp(300).toFloat() else 0f
            p.alpha = 0f
            p.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(200).start()
            companion = p
        }
        toolbar?.bringToFront()
        paintToolbar()
    }

    // Portrait, one screen (like PokeDaisy): the game on top, the companion in
    // the middle and the on-screen buttons below. Drag the handle to give the
    // game or the companion more room; the split is remembered.
    private fun dockCompanion(p: CompanionPanel) {
        val dm = resources.displayMetrics
        // The real height of the play area: the system's figure can leave out
        // the bars, which pushed the companion up and left a gap above the buttons.
        // (Right after turning the phone the frame may still have the old shape.)
        val fresh = frame.height > 0 && (frame.height > frame.width) == (dm.heightPixels > dm.widthPixels)
        val screenH = if (fresh) frame.height else dm.heightPixels
        val width = if (fresh) frame.width else dm.widthPixels
        // Right down to the L / Select / Start / R row (its top: pd(204 + 34)
        // plus the lift off the gesture bar), with a small gap.
        // Right down to the L / Select / Start / R row, with a small gap.
        val padTop = if (pad != null) screenH - pd(220) - dp(12) - dp(8) else screenH - dp(8)
        // The strip between game and companion: the drag handle, plus the quick
        // buttons when they aren't in the button panel.
        companionFitWithPad = pad != null
        val barInStrip = toolbar != null && !toolsInPad()
        val handleH = if (barInStrip) dp(46) else dp(22)
        // The game at its own shape, full width.
        val gameDefault = (width * (if (game.screen == "wide") 9f / 16f else 3f / 4f)).toInt()
        fun clamp(v: Int) = v.coerceIn(screenH / 5, maxOf(screenH / 5, padTop - handleH - dp(150)))
        var split = clamp(prefs.getInt("splitTop2", gameDefault))
        val host = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val handle = FrameLayout(this).apply {
            addView(View(this@GameActivity).apply {
                background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(Color.argb(150, 255, 255, 255)) }
            }, FrameLayout.LayoutParams(dp(46), dp(5), if (barInStrip) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER).apply {
                if (barInStrip) marginStart = dp(28)
            })
        }
        host.addView(handle, android.widget.LinearLayout.LayoutParams(-1, handleH))
        host.addView(p, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        fun layout() {
            gameSurface?.layoutParams = FrameLayout.LayoutParams(-1, split, Gravity.TOP)
            host.layoutParams = FrameLayout.LayoutParams(-1, padTop - split, Gravity.TOP).apply {
                topMargin = split; leftMargin = dp(6); rightMargin = dp(6)
            }
            companionBack?.layoutParams = FrameLayout.LayoutParams(-1, screenH - split, Gravity.TOP).apply { topMargin = split }
            if (barInStrip) placeToolbar(split)
        }
        var startY = 0f
        var startSplit = split
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = e.rawY; startSplit = split }
                MotionEvent.ACTION_MOVE -> { split = clamp(startSplit + (e.rawY - startY).toInt()); layout() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> prefs.edit().putInt("splitTop2", split).apply()
            }
            true
        }
        // One panel under the game, in the companion's colour, behind the
        // companion and the buttons (like PokeDaisy's bottom screen).
        companionBack?.let { frame.removeView(it) }
        companionBack = View(this).apply { setBackgroundColor(Color.rgb(17, 16, 22)) }
        frame.addView(companionBack, frame.indexOfChild(gameSurface) + 1, FrameLayout.LayoutParams(-1, screenH - split, Gravity.TOP).apply { topMargin = split })
        frame.addView(host, FrameLayout.LayoutParams(-1, padTop - split, Gravity.TOP).apply { topMargin = split })
        layout()
        companionHost = host
    }

    // The game script's note about the screen and map lines in the game's own
    // scripts (see fandex.rb), added to reports.
    private fun scriptsNote(): String = runCatching {
        (listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(this, game)).map { File(it, "fandex-companion") })
            .map { File(it, "scripts-note.txt") }.filter { it.isFile }.maxByOrNull { it.lastModified() }?.readText() ?: ""
    }.getOrDefault("") + gameErrorLog()

    // Many games (Essentials) write the full text of an error they caught to
    // errorlog.txt in their save folder, while the engine log only shows the
    // title of the message box. Add the newest part of it to reports.
    private fun gameErrorLog(): String = runCatching {
        val f = (listOf(File(game.dir.toString())) + GameFolders.writeDirs(Setup.savesDir(this, game)))
            .map { File(it, "errorlog.txt") }.filter { it.isFile }.maxByOrNull { it.lastModified() } ?: return@runCatching ""
        val text = f.readText().takeLast(4000)
        "\n== The game's own error log (errorlog.txt, newest part) ==\n$text\n"
    }.getOrDefault("")

    // ---- On-screen keyboard ----

    // Tells the game script whether keys should type letters (FanDex keyboard
    // open, or a real keyboard in use). Without it, a controller's A (the Z
    // key to the game) would type a Z on name screens.
    private var realKeyboard = false
    private fun setTyping(on: Boolean) {
        Thread {
            val dirs = listOf(File(game.dir, "fandex-companion")) + GameFolders.writeDirs(Setup.savesDir(this, game)).map { File(it, "fandex-companion") }
            dirs.forEach { d -> runCatching { d.mkdirs(); File(d, "typing.json").writeText("{\"on\":$on}") } }
        }.start()
    }

    // The keyboard's size: nearly the full width on an upright phone (the
    // old 78% made keys narrow and squashed), and only as tall as keys of a
    // comfortable shape need, never more than about half the screen.
    private fun keyboardParams(): FrameLayout.LayoutParams {
        val m = resources.displayMetrics
        val w = (m.widthPixels * (if (upright()) 0.97f else 0.78f)).toInt()
        val keyW = w / 13.5f
        val h = minOf((m.heightPixels * 0.46f).toInt(), (keyW * 1.25f * 5 + dp(24)).toInt())
        return FrameLayout.LayoutParams(w, h, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(if (upright()) 16 else 10) }
    }

    private fun toggleKeyboard() {
        val k = keyboard
        if (k != null) {
            k.releaseAll(); frame.removeView(k); keyboard = null
            if (!realKeyboard) setTyping(false)
            pad?.visibility = View.VISIBLE
        } else {
            val kb = Keyboard(this, { down, code, ch -> session.sendKeyboardEvent(down, code, ch) }, ::buzz)
            frame.addView(kb, keyboardParams())
            keyboard = kb
            setTyping(true)
            // The touch buttons sit where the keyboard goes; hide them while
            // typing so a tap only ever presses the key you see.
            pad?.visibility = View.GONE
        }
        toolbar?.bringToFront()
        paintToolbar()
    }

    // The game menu: a see-through glass panel in the companion's colours.
    // Quick actions on top, then toggles grouped by what they change; a toggle
    // that's on glows red. Changes apply straight away where they can.
    private fun showMenu() {
        if (!created) { finish(); return }
        session.stop()
        val dlg = android.app.Dialog(this)
        var handedOff = false // another window took over (it restarts the game when it closes)
        fun handOff(f: () -> Unit) { handedOff = true; dlg.dismiss(); f() }
        val red = Color.rgb(0xC8, 0x24, 0x3A)
        val soft = Color.rgb(0xA5, 0x9F, 0xB3)
        fun round(fill: Int, stroke: Int, r: Int = 11) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(fill); setStroke(dp(1), stroke) }
        fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        val panel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = round(Color.argb(215, 0x16, 0x12, 0x1C), Color.argb(40, 255, 255, 255), 18)
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val head = android.widget.LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(game.title, 16f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("✕", 18f, soft).apply { setPadding(dp(12), 0, dp(4), 0); setOnClickListener { dlg.dismiss() } })
        panel.addView(head)
        // Quick actions
        val quick = android.widget.LinearLayout(this).apply { setPadding(0, dp(10), 0, dp(4)) }
        fun action(t: String, color: Int, f: () -> Unit) {
            quick.addView(label(t, 13f, color, true).apply {
                gravity = Gravity.CENTER; maxLines = 1
                background = round(Color.argb(18, 255, 255, 255), Color.argb(26, 255, 255, 255), 10)
                setPadding(dp(2), dp(11), dp(2), dp(11))
                foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, round(Color.WHITE, Color.WHITE, 10))
                setOnClickListener { f() }
            }, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        }
        // Quit sits far from the ✕ (Resume is under it), and needs a second tap.
        var quitArmed = false
        action("Quit", Color.rgb(0xFF, 0x8A, 0x9A)) {}
        val quitBtn = quick.getChildAt(quick.childCount - 1) as TextView
        quitBtn.setOnClickListener {
            if (quitArmed) { handedOff = true; dlg.dismiss(); finish(); return@setOnClickListener }
            quitArmed = true
            quitBtn.text = "Sure?"
            quitBtn.background = round(Color.rgb(0x3B, 0x18, 0x20), red, 10)
            buzz(quitBtn)
            quitBtn.postDelayed({
                quitArmed = false; quitBtn.text = "Quit"
                quitBtn.background = round(Color.argb(18, 255, 255, 255), Color.argb(26, 255, 255, 255), 10)
            }, 3000)
        }
        action("Report", Color.WHITE) { handOff { Reporter.ask(this, game.title, null, CrashReport.menuReport(this, game.title, scriptsNote()), extra = "Sent from the game menu") { if (started && !isFinishing) session.start() } } }
        action("Restart", Color.WHITE) { handOff { confirmRestart() } }
        action("Resume", Color.WHITE) { dlg.dismiss() }
        panel.addView(quick)

        // ---- Settings: a search field, the groups, and the chosen group's tiles ----
        val groups = listOf("Gameplay", "Tools", "Screen", "Sound", "Controls", "Companion", "Speed", "About")
        var group = prefs.getString("settingsGroup", "Gameplay")?.takeIf { it in groups } ?: "Gameplay"
        var query = ""
        val search = android.widget.EditText(this).apply {
            hint = "Search settings"; setHintTextColor(soft); setTextColor(Color.WHITE); textSize = 14f
            setSingleLine(true)
            background = round(Color.argb(18, 255, 255, 255), Color.argb(40, 255, 255, 255), 20)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            // No focus until tapped: a controller keeps working the menu, and the
            // keyboard only opens when the field is touched.
            isFocusable = false; isFocusableInTouchMode = false
            setOnClickListener {
                isFocusable = true; isFocusableInTouchMode = true; requestFocus()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
        panel.addView(search, android.widget.LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(3), dp(8), dp(3), dp(4)) })

        val dmw = resources.displayMetrics
        val wide = dmw.widthPixels > dmw.heightPixels && dmw.widthPixels / dmw.density >= 600
        val content = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val pickers = ArrayList<Pair<String, TextView>>()
        fun paintPickers() {
            for ((g, v) in pickers) {
                val sel = g == group && query.isEmpty()
                v.setTextColor(if (sel) Color.WHITE else Color.argb(200, 255, 255, 255))
                v.typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                v.background = if (sel) round(Color.rgb(0x3B, 0x18, 0x20), red, 18) else round(Color.argb(16, 255, 255, 255), Color.argb(26, 255, 255, 255), 18)
            }
        }
        var fill: () -> Unit = {}
        fun picker(g: String) = label(g, 13f, Color.WHITE).apply {
            maxLines = 1; gravity = if (wide) Gravity.CENTER_VERTICAL else Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                group = g; prefs.edit().putString("settingsGroup", g).apply()
                if (query.isNotEmpty()) search.setText("") else { paintPickers(); fill() }
                buzz(it)
            }
            pickers.add(g to this)
        }
        if (wide) {
            val side = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            for (g in groups) side.addView(picker(g), android.widget.LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(3), 0, dp(3)) })
            val body = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            body.addView(side, android.widget.LinearLayout.LayoutParams(dp(130), -2).apply { setMargins(dp(3), dp(6), dp(6), 0) })
            body.addView(content, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            panel.addView(body)
        } else {
            val chips = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            for (g in groups) chips.addView(picker(g), android.widget.LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), 0, dp(3), 0) })
            panel.addView(android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; addView(chips)
            }, android.widget.LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(2)) })
            panel.addView(content)
        }

        // Which tiles show: the chosen group's, or (while searching) every tile
        // whose name or note matches, under its group's name.
        var curGroup = ""
        var secStarted = false
        var shown = 0
        fun section(t: String) { curGroup = t; secStarted = false }
        // Two tiles per row, equal widths (text is cut short rather than
        // pushing the panel wider than the screen).
        var block: android.widget.LinearLayout? = null
        var rowNow: android.widget.LinearLayout? = null
        fun newGrid() {
            block = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            content.addView(block)
            rowNow = null
        }
        fun visible(name: String, note: String?): Boolean {
            val ok = if (query.isEmpty()) curGroup == group
                     else name.contains(query, true) || (note?.contains(query, true) == true) || curGroup.contains(query, true)
            if (!ok) return false
            if (!secStarted) {
                secStarted = true
                if (query.isNotEmpty() || !wide) content.addView(label(curGroup.uppercase(), 11f, soft, true).apply { letterSpacing = 0.06f; setPadding(dp(3), dp(12), 0, dp(6)) })
                else content.addView(View(this), android.widget.LinearLayout.LayoutParams(1, dp(6)))
                newGrid()
            }
            shown++
            return true
        }
        fun cell(v: View) {
            var r = rowNow
            if (r == null || r.childCount >= 2) {
                r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; weightSum = 2f }
                block!!.addView(r, android.widget.LinearLayout.LayoutParams(-1, -2))
                rowNow = r
            }
            r.addView(v, android.widget.LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        // A toggle tile: a light on the left and the name; red glow when on.
        fun toggle(name: String, note: String?, isOn: () -> Boolean, flip: (Boolean) -> Unit) {
            if (!visible(name, note)) return
            val dot = View(this)
            val text = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            text.addView(label(name, 13f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (note != null) text.addView(label(note, 10f, soft).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            val tile = android.widget.LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(11), dp(10), dp(10), dp(10)); minimumHeight = dp(48)
                addView(dot, android.widget.LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(10) })
                addView(text, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            }
            fun paint() {
                val on = isOn()
                tile.background = if (on) android.graphics.drawable.LayerDrawable(arrayOf(
                    round(Color.argb(70, 0xC8, 0x24, 0x3A), Color.argb(0, 0, 0, 0), 13).apply { setStroke(dp(4), Color.argb(55, 0xC8, 0x24, 0x3A)) },
                    round(Color.argb(230, 0x3B, 0x18, 0x20), red, 11))).apply { setLayerInset(1, dp(2), dp(2), dp(2), dp(2)) }
                    else android.graphics.drawable.InsetDrawable(round(Color.argb(16, 255, 255, 255), Color.argb(26, 255, 255, 255), 11), dp(2))
                // A new background resets the padding: put it back so the light
                // and the words stay inside the tile.
                tile.setPadding(dp(13), dp(10), dp(10), dp(10))
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (on) Color.rgb(0xFF, 0x5A, 0x6E) else Color.argb(70, 255, 255, 255))
                    if (on) setStroke(dp(2), Color.argb(90, 0xFF, 0x5A, 0x6E))
                }
            }
            paint()
            tile.setOnClickListener { flip(!isOn()); paint(); buzz(it) }
            cell(tile)
        }
        // A row that opens a choice or another window.
        fun row(name: String, value: String, note: String?, f: () -> Unit) {
            if (!visible(name, note)) return
            val words = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            words.addView(label(name, 13f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (note != null) words.addView(label(note, 10f, soft).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            val r = android.widget.LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48)
                background = android.graphics.drawable.InsetDrawable(round(Color.argb(16, 255, 255, 255), Color.argb(26, 255, 255, 255), 11), dp(2))
                setPadding(dp(14), dp(10), dp(14), dp(10))
                addView(words, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                addView(label(value, 13f, Color.rgb(0xFF, 0x8A, 0x9A), true).apply { setPadding(dp(8), 0, 0, 0) })
                setOnClickListener { f() }
            }
            cell(r)
        }
        val later = "Applies next start"
        fun nextStart() = Toast.makeText(this, "This applies the next time you start the game.", Toast.LENGTH_SHORT).show()
        // Back in the game after a tools window closes without restarting it.
        val resume: () -> Unit = { if (started && !isFinishing) session.start() }

        fill = {
            content.removeAllViews(); block = null; rowNow = null; shown = 0

            section("Gameplay")
            toggle("Wild Pokémon", "Off stops random wild battles", { !gopt("wildOff") }) { v -> setGopt("wildOff", !v) }
            toggle("No HMs needed", "Field moves work without the move", { gopt("noHms") }) { v -> setGopt("noHms", v) }
            toggle("Run indoors", "Running shoes inside buildings too", { gopt("runIndoors") }) { v -> setGopt("runIndoors", v) }
            row("Shiny odds", shinyOddsLabel(shinyOdds()), "How often wild Pokémon are shiny") { handOff { pickShinyOdds() } }
            toggle("Shiny alert", "A sparkle and a chime when one appears", { shinyAlertOn() }) { v ->
                prefs.edit().putBoolean("shinyAlert.${game.id}", v).apply(); writeGameplay()
            }
            toggle("Damage estimates", "On battle moves · a guide", { prefs.getBoolean("dmgPreview", true) }) { v ->
                prefs.edit().putBoolean("dmgPreview", v).apply()
            }
            row("Fast-forward speed", speedLabel(speed), "How fast » runs the game") { handOff { pickSpeed() } }
            row("Cheats", "›", "Heal, items, level up, money") { handOff { showCheats() } }

            section("Tools")
            row("Save now", "›", "Saves on the map, no menu needed") {
                dlg.dismiss()
                saveNow()
            }
            row("Autosave", autoSaveLabel(autoSave()), "Saves every few minutes on the map") { handOff { pickAutoSave() } }
            row("Game keys", "›", "The game's extra keys, like F5") { handOff { showGameKeys() } }
            row("Open the PC", "›", "Your boxes, from anywhere") {
                dlg.dismiss()
                ui.postDelayed({
                    session.sendKeyboardEvent(true, 294, 0)
                    session.sendKeyboardEvent(true, '6'.code, 0)
                    ui.postDelayed({
                        session.sendKeyboardEvent(false, '6'.code, 0)
                        session.sendKeyboardEvent(false, 294, 0)
                    }, 250)
                }, 400)
            }
            row("Send saves", "›", "A code or a file for another device") { handOff { SaveTransfer.send(this, game, closed = resume) } }
            row("Get saves", "›", "Restarts the game after") {
                handOff {
                    SaveTransfer.get(this, game, { pickSaves.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        after = { recreateGame() }, closed = resume)
                }
            }
            row("Save backups", "›", "Restarts the game after putting one back") {
                handOff { SaveBackupScreen.show(this, game, after = { recreateGame() }, closed = resume) }
            }
            row("Pokémon editor", "›", "Nickname, level, nature, IVs, EVs, shiny") { handOff { PokemonEditor.show(this, game, resume) } }

            section("Screen")
            toggle("Portrait", "Turns right away", { opt("portrait", false) }) { v ->
                setOpt("portrait", v)
                requestedOrientation = if (v) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                session.viewportAlignment = if (v) com.swordfish.libretrodroid.ViewportAlignment.TOP else com.swordfish.libretrodroid.ViewportAlignment.CENTER
            }
            toggle("Widescreen", "Restarts the game", { game.screen == "wide" }) { v ->
                game.screen = if (v) "wide" else "fit"
                Library.update(this, game)
                handedOff = true; dlg.dismiss(); recreateGame()
            }
            toggle("Stretch", "Fills the screen, changes the shape", { opt("stretch", false) }) { v -> setOpt("stretch", v); applyStretch() }
            toggle("Blurred sides", later, { opt("blurbg", false) }) { v -> setOpt("blurbg", v); nextStart() }
            toggle("Time and battery", "Shown over the game", { opt("info", false) }) { v -> setOpt("info", v); updateInfo() }

            section("Sound")
            toggle("Mute", "No sound", { muted }) { v -> muted = v; session.audioEnabled = !v }
            row("Volume", prefs.getFloat("gain", -1f).let { if (it < 0) "Auto" else "${(it * 100).toInt()}%" }, "Boost quiet games") { handOff { pickVolume() } }

            section("Controls")
            toggle("On-screen buttons", "Touch controls on the screen", { pad != null }) { v -> forcePad = v; updatePad(); paintToolbar() }
            row("Button size", "›", "Size and look of the buttons") { handOff { showButtonLook() } }
            toggle("Vibration", "Buzz on button presses", { opt("vibrate", true) }) { v -> setOpt("vibrate", v) }
            toggle("Floating stick", "Drag anywhere on the left", { opt("floating", false) }) { v -> setOpt("floating", v); rebuildPad() }
            toggle("Diagonals", "For the floating stick", { opt("diagonal", false) }) { v -> setOpt("diagonal", v); rebuildPad() }
            toggle("Auto-fire button", "Presses A again and again", { opt("autofireBtn", false) }) { v -> setOpt("autofireBtn", v); rebuildPad() }

            section("Companion")
            row("Companion look", "›", "Colours and style") { handOff { showCompanionLook() } }

            section("Speed")
            toggle("Performance", "Skips frames when behind", { opt("perf", false) }) { v -> setPerformance(v) }
            toggle("Map optimization", later, { opt("mapOpt", true) }) { v -> setOpt("mapOpt", v); nextStart() }
            toggle("Animated tiles", later, { opt("animTiles", true) }) { v -> setOpt("animTiles", v); nextStart() }
            if (Engine.available(this)) toggle("New engine (faster)", later, { Engine.useNative(this, game) }) { v -> Engine.setNative(this, game, v); nextStart() }

            section("About")
            row("Support FanDex", "›", "Help keep FanDex going") { handOff { Support.show(this) { if (started && !isFinishing) session.start() } } }
            toggle("Speed reports", "Help tune slow phones", { prefs.getString("speedShare", "ask") == "yes" }) { v ->
                prefs.edit().putString("speedShare", if (v) "yes" else "no").apply()
            }

            if (shown == 0) content.addView(label("Nothing matches \"$query\"", 13f, soft).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(10)) },
                android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; paintPickers(); fill() }
        })
        paintPickers()
        fill()
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        panel.addView(label("FanDex $ver · Made by Wiczy", 11.5f, soft).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, 0)
        }, android.widget.LinearLayout.LayoutParams(-1, -2))

        val dm = resources.displayMetrics
        // The panel takes the window's width exactly: left to size itself, long
        // tile text made it wider than a phone held upright (cut off on the right).
        val scroll = android.widget.ScrollView(this).apply {
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            isVerticalScrollBarEnabled = false
        }
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dlg.setContentView(scroll)
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(menuWidth(), WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.35f)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = dp(14) }
            }
        }
        dlg.setOnDismissListener { menuDlg = null; if (!handedOff && started && !isFinishing) session.start() }
        menuDlg = dlg
        dlg.show()
    }

    // The open game menu, refitted when the phone turns.
    private var menuDlg: android.app.Dialog? = null
    private fun menuWidth() = minOf((resources.displayMetrics.widthPixels * 0.94f).toInt(), dp(520))

    // Volume boost: many games are quiet on phones. Peaks are rounded off, so
    // louder doesn't crackle.
    private fun pickVolume() {
        // Auto (-1): quiet games are brought up to an even level, loud ones left alone.
        val steps = floatArrayOf(-1f, 1f, 1.5f, 1.75f, 2f, 2.5f, 3f)
        val cur = steps.indexOfFirst { it == prefs.getFloat("gain", -1f) }.coerceAtLeast(0)
        var back = false
        AlertDialog.Builder(this).setTitle("Volume")
            .setSingleChoiceItems(steps.map { if (it < 0) "Auto (evens out quiet games)" else "${(it * 100).toInt()}%" + if (it == 1f) " (as the game plays it)" else "" }.toTypedArray(), cur) { d, i ->
                prefs.edit().putFloat("gain", steps[i]).apply()
                session.setAudioGain(steps[i]); d.dismiss()
            }
            .setNegativeButton("Back") { _, _ -> back = true }
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (back) showMenu() else if (started) session.start() }
            .show()
    }

    private fun pickSpeed() {
        val speeds = floatArrayOf(1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f)
        val cur = speeds.indexOfFirst { it == speed }.coerceAtLeast(0)
        var back = false
        AlertDialog.Builder(this)
            .setTitle("Game speed")
            .setSingleChoiceItems(speeds.map { if (it == 1f) "1× (normal)" else speedLabel(it) }.toTypedArray(), cur) { d, i ->
                if (speeds[i] != 1f) { fastSpeed = speeds[i]; prefs.edit().putFloat("fastSpeed", fastSpeed).apply() }
                setSpeed(speeds[i])
                d.dismiss()
            }
            .setNegativeButton("Back") { _, _ -> back = true }
            .setPositiveButton("Close", null)
            .setOnDismissListener { if (back) showMenu() else if (started) session.start() }
            .show()
    }

    private fun confirmRestart() {
        AlertDialog.Builder(this)
            .setTitle("Restart ${game.title}?")
            .setMessage("Anything since your last in-game save will be lost.")
            .setPositiveButton("Restart") { _, _ -> recreateGame() }
            .setNegativeButton("Cancel") { _, _ -> if (started) session.start() }
            .setOnCancelListener { if (started) session.start() }
            .show()
    }

    private fun showOptions() {
        val names = arrayOf("Button vibration", "Show time, battery and speed", "Floating stick instead of D-pad", "Diagonal movement (floating stick)", "Auto-fire button",
            "Stretch the picture to fill the screen", "Portrait mode (game on top, buttons below)", "Blurred game picture in the side bars", "Animated map tiles (turn off for less lag)",
            "Map optimization (far-away characters wait; turn off if a game acts oddly)",
            "Send a speed summary to the developer when a game runs slowly")
        val keys = arrayOf("vibrate", "info", "floating", "diagonal", "autofireBtn", "stretch", "portrait", "blurbg", "animTiles", "mapOpt", "speedShareOn")
        val defs = booleanArrayOf(true, false, false, false, false, false, false, false, true, true, false)
        setOpt("speedShareOn", prefs.getString("speedShare", "ask") == "yes")
        val checked = BooleanArray(keys.size) { opt(keys[it], defs[it]) }
        AlertDialog.Builder(this)
            .setTitle("Controls and display")
            .setMultiChoiceItems(names, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Done") { _, _ ->
                val before = booleanArrayOf(opt("blurbg", false), opt("animTiles", true), opt("mapOpt", true))
                keys.forEachIndexed { i, k -> setOpt(k, checked[i]) }
                prefs.edit().putString("speedShare", if (opt("speedShareOn", false)) "yes" else if (prefs.getString("speedShare", "ask") == "ask") "ask" else "no").apply()
                requestedOrientation = if (opt("portrait", false)) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                session.viewportAlignment = if (opt("portrait", false)) com.swordfish.libretrodroid.ViewportAlignment.TOP else com.swordfish.libretrodroid.ViewportAlignment.CENTER
                applyStretch()
                rebuildPad()
                updateInfo()
                if (before[0] != opt("blurbg", false) || before[1] != opt("animTiles", true) || before[2] != opt("mapOpt", true))
                    Toast.makeText(this, "Background, map-tile and map optimization changes apply the next time you start the game.", Toast.LENGTH_LONG).show()
            }
            .setNeutralButton("Button size…") { _, _ -> showButtonLook() }
            .setNegativeButton("Companion look…") { _, _ -> showCompanionLook() }
            .setOnDismissListener { if (started) session.start() }
            .show()
    }

    // The companion's look: OLED black and retro text.
    private fun showCompanionLook() {
        val names = arrayOf("OLED black (deep black, more contrast)", "Retro text (the game's own font when it has one)")
        val checked = booleanArrayOf(opt("companionOled", false), prefs.getString("companionFont", "clean") == "retro")
        AlertDialog.Builder(this)
            .setTitle("Companion look")
            .setMultiChoiceItems(names, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Done") { _, _ ->
                setOpt("companionOled", checked[0])
                prefs.edit().putString("companionFont", if (checked[1]) "retro" else "clean").apply()
                // Reopen the companion so it picks up the new look.
                if (second != null) { runCatching { second?.dismiss() }; second = null; showOnSecondScreen() }
                else if (companion != null) { toggleCompanion(); toggleCompanion() }
                paintToolbar()
            }
            .setOnDismissListener { if (started) session.start() }
            .show()
    }

    // Stretch: use the screen's shape for the picture (landscape only).
    private fun applyStretch() {
        val dm = resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels
        session.setAspectOverride(if (opt("stretch", false) && landscape) dm.widthPixels.toFloat() / dm.heightPixels else 0f)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        ui.post {
            applyStretch(); rebuildPad(); if (companion != null) { toggleCompanion(); toggleCompanion() }
            // Once the new shape is laid out, fit the companion to it exactly.
            ui.postDelayed({ if (companionHost != null) { toggleCompanion(); toggleCompanion() } }, 450)
            keyboard?.layoutParams = keyboardParams()
            menuDlg?.window?.setLayout(menuWidth(), WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun rebuildPad() {
        if (pad != null) { frame.removeView(pad); pad = null }
        updatePad()
        // The companion sits just above the buttons: fit it to their new size.
        if (companionHost != null) { toggleCompanion(); toggleCompanion() }
        toolbar?.bringToFront()
        keyboard?.bringToFront()
        editBar?.bringToFront()
    }

    // Size and see-through of the on-screen buttons, with live preview.
    private fun showButtonLook() {
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun slider(title: String, key: String, min: Int, max: Int, def: Int, apply: () -> Unit) {
            val label = TextView(this).apply { textSize = 14f }
            fun show(v: Int) { label.text = "$title: $v%" }
            show(prefs.getInt(key, def))
            val bar = android.widget.SeekBar(this).apply {
                this.max = max - min
                progress = prefs.getInt(key, def) - min
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: android.widget.SeekBar, p: Int, user: Boolean) {
                        prefs.edit().putInt(key, p + min).apply(); show(p + min); apply()
                    }
                    override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
                })
            }
            box.addView(label); box.addView(bar)
        }
        slider("Button size", padScaleKey(), 60, 160, if (upright()) 80 else 100) { rebuildPad() }
        slider("Buttons visible", "padAlpha", 15, 100, 100) { pad?.alpha = prefs.getInt("padAlpha", 100) / 100f }
        AlertDialog.Builder(this)
            .setTitle("On-screen buttons")
            .setView(box)
            .setPositiveButton("Done", null)
            .setNeutralButton("Reset") { _, _ -> prefs.edit().remove(padScaleKey()).remove("padAlpha").apply(); rebuildPad() }
            .setOnDismissListener { if (started) session.start() }
            .show()
    }

    // ---- Moving the on-screen buttons ----

    private fun startEditing() {
        if (editing || editBar != null) { stopEditing(); return }
        if (pad == null) { forcePad = true; updatePad() }
        editing = true
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(6), dp(6))
            background = glass(22, 200)
            tag = "editBar"
            addView(TextView(this@GameActivity).apply { text = "Drag to move · tap to change"; setTextColor(Color.WHITE); textSize = 13f })
            fun act(label: String, f: () -> Unit) = addView(TextView(this@GameActivity).apply {
                text = label; setTextColor(Color.WHITE); textSize = 13f; setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.rgb(0x3B, 0x18, 0x20)); setStroke(dp(1), Color.rgb(0xC8, 0x24, 0x3A)) }
                setOnClickListener { f() }
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            act("+ Button") {
                pickAction("New button") { action, label ->
                    val xid = "x" + System.currentTimeMillis().toString(36)
                    prefs.edit().putString("extras", (extraIds() + xid).joinToString(","))
                        .putString("map.$xid", action).putString("map.$xid.label", label).apply()
                    rebuildPad()
                }
            }
            act("Reset") {
                val e = prefs.edit(); prefs.all.keys.filter { it.startsWith(posPrefix()) }.forEach { e.remove(it) }; e.apply()
                rebuildPad()
            }
            act("Done") { stopEditing() }
        }
        editBar = bar
        frame.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })
        paintToolbar()
    }

    private fun extraIds(): List<String> =
        (prefs.getString("extras", "") ?: "").split(",").filter { it.isNotBlank() }

    // In move mode, tapping a button (without dragging) lets you change it.
    private fun editButton(id: String) {
        val extra = id in extraIds()
        val items = mutableListOf("Change what it does…")
        if (prefs.contains("map.$id") && !extra) items.add("Back to its usual job")
        if (extra) items.add("Remove this button")
        AlertDialog.Builder(this)
            .setTitle("Button")
            .setItems(items.toTypedArray()) { _, i ->
                when (items[i]) {
                    "Change what it does…" -> pickAction("This button presses…") { action, label ->
                        prefs.edit().putString("map.$id", action).putString("map.$id.label", label).apply()
                        rebuildPad()
                    }
                    "Back to its usual job" -> { prefs.edit().remove("map.$id").remove("map.$id.label").apply(); rebuildPad() }
                    "Remove this button" -> {
                        prefs.edit().putString("extras", extraIds().filter { it != id }.joinToString(","))
                            .remove("map.$id").remove("map.$id.label").remove("pos.$id.x").remove("pos.$id.y").apply()
                        rebuildPad()
                    }
                }
            }.show()
    }

    // Choose a controller button or a keyboard key. Gives "p:code" (controller)
    // or "k:code" (keyboard) and a short label.
    private fun pickAction(title: String, done: (String, String) -> Unit) {
        val pad = listOf(
            "A" to KeyEvent.KEYCODE_BUTTON_A, "B" to KeyEvent.KEYCODE_BUTTON_B, "X" to KeyEvent.KEYCODE_BUTTON_X,
            "Y" to KeyEvent.KEYCODE_BUTTON_Y, "L" to KeyEvent.KEYCODE_BUTTON_L1, "R" to KeyEvent.KEYCODE_BUTTON_R1,
            "L2" to KeyEvent.KEYCODE_BUTTON_L2, "R2" to KeyEvent.KEYCODE_BUTTON_R2,
            "Select" to KeyEvent.KEYCODE_BUTTON_SELECT, "Start" to KeyEvent.KEYCODE_BUTTON_START,
            "▲" to KeyEvent.KEYCODE_DPAD_UP, "▼" to KeyEvent.KEYCODE_DPAD_DOWN,
            "◀" to KeyEvent.KEYCODE_DPAD_LEFT, "▶" to KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        val keys = listOf("Enter" to 13, "Esc" to 27, "Space" to 32, "Backspace" to 8, "Tab" to 9,
            "Shift" to 304, "Ctrl" to 306, "Alt" to 308) +
            (1..12).map { "F$it" to (281 + it) } +
            ('A'..'Z').map { it.toString() to it.lowercaseChar().code } +
            ('0'..'9').map { it.toString() to it.code }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(arrayOf("A controller button", "A keyboard key")) { _, which ->
                val list = if (which == 0) pad else keys
                AlertDialog.Builder(this)
                    .setTitle(if (which == 0) "Controller button" else "Keyboard key")
                    .setItems(list.map { it.first }.toTypedArray()) { _, i ->
                        val (label, c) = list[i]
                        done((if (which == 0) "p:" else "k:") + c, label)
                    }.show()
            }.show()
    }

    private fun stopEditing() {
        editing = false
        // Remove every edit bar, in case more than one got opened.
        for (i in frame.childCount - 1 downTo 0) if (frame.getChildAt(i).tag == "editBar") frame.removeViewAt(i)
        editBar = null
        paintToolbar()
    }

    // Saved moves are kept as offsets (in dp) from each button's usual place.
    // Buttons moved by the player are remembered separately for an upright
    // and a sideways screen, since each has its own layout.
    private fun upright() = resources.displayMetrics.heightPixels > resources.displayMetrics.widthPixels
    private fun posPrefix() = if (upright()) "posU." else "pos."

    private fun applySavedPos(v: View, id: String) {
        val d = resources.displayMetrics.density
        v.translationX = prefs.getFloat("${posPrefix()}$id.x", 0f) * d
        v.translationY = prefs.getFloat("${posPrefix()}$id.y", 0f) * d
    }

    private fun savePos(v: View, id: String) {
        val d = resources.displayMetrics.density
        prefs.edit().putFloat("${posPrefix()}$id.x", v.translationX / d).putFloat("${posPrefix()}$id.y", v.translationY / d).apply()
    }

    // Time, battery and speed in a corner, refreshed every 20 seconds.
    private val infoTick = object : Runnable {
        override fun run() { updateInfo(); ui.postDelayed(this, 20_000) }
    }

    // Time, battery and speed: a small pill in the top-left corner (over the
    // black bar), with a tab to tuck it away, like the quick-button bar.
    private var infoText: TextView? = null
    private var infoTab: TextView? = null

    private fun updateInfo() {
        if (!opt("info", false)) { infoBox?.let { frame.removeView(it) }; infoBox = null; info = null; return }
        if (info == null) {
            val box = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(2), dp(4), dp(2))
                background = glass(16)
            }
            val text = TextView(this).apply {
                setTextColor(Color.argb(230, 255, 255, 255))
                textSize = 12f
                setPadding(dp(8), dp(4), dp(4), dp(4))
            }
            val tab = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                setOnClickListener { buzz(it); setOpt("infoOpen", !opt("infoOpen", true)); updateInfo() }
            }
            box.addView(text)
            box.addView(tab, android.widget.LinearLayout.LayoutParams(dp(30), dp(30)))
            frame.addView(box, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { topMargin = dp(10); leftMargin = dp(8) })
            info = TextView(this).also { /* marker */ }
            infoBox = box; infoText = text; infoTab = tab
        }
        val open = opt("infoOpen", true)
        infoText?.visibility = if (open) View.VISIBLE else View.GONE
        infoTab?.text = if (open) "‹" else "›"
        val bm = getSystemService(BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        infoText?.text = "$time  ·  🔋 $pct%" + if (speed != 1f) "  ·  ${speedLabel(speed)}" else ""
    }

    // Restart: close this game completely first, then open it again. Opening the
    // new one straight away ran two copies of the engine side by side for a
    // moment, and the new one often froze.
    private var restartAfterClose = false

    private fun recreateGame() {
        restartAfterClose = true
        Toast.makeText(this, "Restarting ${game.title}…", Toast.LENGTH_SHORT).show()
        finish()
    }

    // ---- Controllers and keys ----

    private fun isPadKey(event: KeyEvent) =
        (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            KeyEvent.isGamepadButton(event.keyCode)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!created) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK && !isPadKey(event)) return super.dispatchKeyEvent(event)
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) held.add(code) else if (event.action == KeyEvent.ACTION_UP) held.remove(code)
        // Menu from a controller: the guide/home button, or Select + Start together.
        if (event.action == KeyEvent.ACTION_DOWN && (code == KeyEvent.KEYCODE_BUTTON_MODE ||
                (held.contains(KeyEvent.KEYCODE_BUTTON_SELECT) && held.contains(KeyEvent.KEYCODE_BUTTON_START)))) {
            held.clear()
            showMenu()
            return true
        }
        // A controller button set to one of the game's keys (Game keys).
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            GameKeys.bound(prefs, game.id, code)?.let { k ->
                if (event.repeatCount == 0) GameKeys.code(k)?.let { session.sendKeyboardEvent(event.action == KeyEvent.ACTION_DOWN, it, 0) }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            if (event.repeatCount == 0) {
                session.sendKeyEvent(event.action, code)
                if (!isPadKey(event)) retroKey(code)?.let {
                    if (!realKeyboard && event.device?.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) { realKeyboard = true; setTyping(true) }
                    session.sendKeyboardEvent(event.action == KeyEvent.ACTION_DOWN, it, event.unicodeChar)
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // A real keyboard's keys, as the keyboard codes the engine reads.
    private fun retroKey(code: Int): Int? = when (code) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 'a'.code + (code - KeyEvent.KEYCODE_A)
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0'.code + (code - KeyEvent.KEYCODE_0)
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 282 + (code - KeyEvent.KEYCODE_F1)
        KeyEvent.KEYCODE_SPACE -> 32
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 13
        KeyEvent.KEYCODE_DEL -> 8
        KeyEvent.KEYCODE_FORWARD_DEL -> 127
        KeyEvent.KEYCODE_ESCAPE -> 27
        KeyEvent.KEYCODE_TAB -> 9
        KeyEvent.KEYCODE_SHIFT_LEFT -> 304
        KeyEvent.KEYCODE_SHIFT_RIGHT -> 303
        KeyEvent.KEYCODE_CTRL_LEFT -> 306
        KeyEvent.KEYCODE_ALT_LEFT -> 308
        KeyEvent.KEYCODE_CAPS_LOCK -> 301
        KeyEvent.KEYCODE_MINUS -> 45
        KeyEvent.KEYCODE_EQUALS -> 61
        KeyEvent.KEYCODE_LEFT_BRACKET -> 91
        KeyEvent.KEYCODE_RIGHT_BRACKET -> 93
        KeyEvent.KEYCODE_BACKSLASH -> 92
        KeyEvent.KEYCODE_SEMICOLON -> 59
        KeyEvent.KEYCODE_APOSTROPHE -> 39
        KeyEvent.KEYCODE_GRAVE -> 96
        KeyEvent.KEYCODE_COMMA -> 44
        KeyEvent.KEYCODE_PERIOD -> 46
        KeyEvent.KEYCODE_SLASH -> 47
        KeyEvent.KEYCODE_DPAD_UP -> 273
        KeyEvent.KEYCODE_DPAD_DOWN -> 274
        KeyEvent.KEYCODE_DPAD_RIGHT -> 275
        KeyEvent.KEYCODE_DPAD_LEFT -> 276
        else -> null
    }

    // The left stick moves like the D-pad (games here only read the D-pad).
    private val stickHeld = HashSet<Int>()
    private fun stickToDpad(x: Float, y: Float) {
        val want = HashSet<Int>()
        if (x > 0.5f) want.add(KeyEvent.KEYCODE_DPAD_RIGHT)
        if (x < -0.5f) want.add(KeyEvent.KEYCODE_DPAD_LEFT)
        if (y > 0.5f) want.add(KeyEvent.KEYCODE_DPAD_DOWN)
        if (y < -0.5f) want.add(KeyEvent.KEYCODE_DPAD_UP)
        for (k in stickHeld.toList()) if (k !in want) { stickHeld.remove(k); session.sendKeyEvent(KeyEvent.ACTION_UP, k) }
        for (k in want) if (stickHeld.add(k)) session.sendKeyEvent(KeyEvent.ACTION_DOWN, k)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (created && (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            session.sendMotionEvent(LibretroDroidSession.MOTION_SOURCE_DPAD, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
            session.sendMotionEvent(LibretroDroidSession.MOTION_SOURCE_ANALOG_LEFT, event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y))
            stickToDpad(event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y))
            session.sendMotionEvent(LibretroDroidSession.MOTION_SOURCE_ANALOG_RIGHT, event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ))
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    // ---- On-screen buttons, shown when no controller is connected ----

    private var forcePad: Boolean? = null

    private fun controllerConnected() = InputDevice.getDeviceIds().any { id ->
        val d = InputDevice.getDevice(id) ?: return@any false
        !d.isVirtual && ((d.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (d.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
    }

    private fun updatePad() {
        val want = forcePad ?: !controllerConnected()
        if (want && pad == null) {
            pad = buildPad().also {
                it.alpha = prefs.getInt("padAlpha", 100) / 100f
                if (keyboard != null) it.visibility = View.GONE
                frame.addView(it, FrameLayout.LayoutParams(-1, -1))
                toolbar?.bringToFront(); keyboard?.bringToFront(); editBar?.bringToFront()
            }
        } else if (!want && pad != null) {
            frame.removeView(pad); pad = null
        }
        paintToolbar()
        // Buttons shown or hidden: the companion fits to the new space (and
        // the quick buttons move between the button panel and the strip).
        if (companionHost != null && (pad != null) != companionFitWithPad) { toggleCompanion(); toggleCompanion() }
    }

    override fun onInputDeviceAdded(deviceId: Int) = updatePad()
    override fun onInputDeviceRemoved(deviceId: Int) = updatePad()
    override fun onInputDeviceChanged(deviceId: Int) {}

    private fun buzz(v: View) {
        if (opt("vibrate", true)) v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    private val fireCodes = setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
    private val firing = HashMap<Int, Runnable>()

    // Auto-fire: while on, holding A/B/X/Y presses it again and again.
    private fun startFire(code: Int) {
        var down = false
        val r = object : Runnable {
            override fun run() {
                down = !down
                session.sendKeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code)
                ui.postDelayed(this, 60)
            }
        }
        firing[code] = r
        ui.post(r)
    }

    private fun stopFire(code: Int) {
        firing.remove(code)?.let { ui.removeCallbacks(it) }
        session.sendKeyEvent(KeyEvent.ACTION_UP, code)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun key(label: String, code: Int, size: Int = 58, id: String = "k$code", pill: Boolean = false, square: Boolean = false): TextView = TextView(this).apply {
        val shown = prefs.getString("map.$id.label", null) ?: label
        val wide = shown.length > 2 || pill
        text = shown
        textSize = (if (shown.length > 2) 12f else if (pill) 15f else 18f) * padScale() / 100f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.argb(230, 255, 255, 255))
        gravity = Gravity.CENTER
        // Glass keys, like the companion: soft top reflection and a bright rim;
        // red glass while pressed.
        val round = !(wide || square)
        val r = if (round) pd(size) / 2f else pd(if (square) 10 else 17).toFloat()
        fun keyFace(down: Boolean) = TypeMarks.withMark(GradientDrawable().apply {
            shape = if (round) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            cornerRadius = r
            if (down) { setColor(Color.argb(190, 0x8A, 0x1E, 0x34)); setStroke(dp(2), Color.argb(230, 0xE8, 0x46, 0x5F)) }
            else { setColor(Color.argb(150, 40, 38, 50)); setStroke(dp(1), Color.argb(80, 255, 255, 255)) }
        }, null, 0, r, rim = dp(1).toFloat() * 1.5f)
        val faceUp = keyFace(false); val faceDown = keyFace(true)
        background = faceUp
        layoutParams = if (square) FrameLayout.LayoutParams(pd(size), pd(size))
            else FrameLayout.LayoutParams(pd(if (wide) maxOf(size, 70) else size), pd(if (wide) 34 else size))
        applySavedPos(this, id)
        var sx = 0f; var sy = 0f; var tx = 0f; var ty = 0f
        setOnTouchListener { v, e ->
            if (editing) {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; tx = v.translationX; ty = v.translationY; v.alpha = 0.7f }
                    MotionEvent.ACTION_MOVE -> { v.translationX = tx + e.rawX - sx; v.translationY = ty + e.rawY - sy }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.alpha = 1f
                        val moved = Math.abs(e.rawX - sx) + Math.abs(e.rawY - sy)
                        if (moved < dp(8) && e.actionMasked == MotionEvent.ACTION_UP) editButton(id) else savePos(v, id)
                    }
                }
                return@setOnTouchListener true
            }
            // What this button does: its own button, or what the player chose.
            val act = prefs.getString("map.$id", null)
            val kb = act?.startsWith("k:") == true
            val c = act?.substring(2)?.toIntOrNull() ?: code
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.background = faceDown; buzz(v)
                    when {
                        kb -> session.sendKeyboardEvent(true, c, 0)
                        autoFire && c in fireCodes -> startFire(c)
                        else -> session.sendKeyEvent(KeyEvent.ACTION_DOWN, c)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.background = faceUp
                    when {
                        kb -> session.sendKeyboardEvent(false, c, 0)
                        firing.containsKey(c) -> stopFire(c)
                        else -> session.sendKeyEvent(KeyEvent.ACTION_UP, c)
                    }
                }
            }
            true
        }
    }

    // A toggle button (not a game key), e.g. auto-fire on/off.
    private fun toggle(label: String, isOn: () -> Boolean, flip: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = FrameLayout.LayoutParams(dp(58), dp(34))
        fun paint() {
            setTextColor(if (isOn()) Color.WHITE else Color.argb(220, 255, 255, 255))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (isOn()) Color.rgb(0x3B, 0x18, 0x20) else Color.argb(70, 255, 255, 255))
                setStroke(dp(1), if (isOn()) Color.rgb(0xC8, 0x24, 0x3A) else Color.argb(110, 255, 255, 255))
            }
        }
        paint()
        setOnClickListener { buzz(it); flip(); paint() }
    }

    // Floating stick: touch anywhere on the left side and drag to move.
    @SuppressLint("ClickableViewAccessibility")
    private fun floatingStick(): View {
        val dirs = intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        val pressed = HashSet<Int>()
        val ring = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(40, 255, 255, 255)); setStroke(dp(2), Color.argb(120, 255, 255, 255)) }
            visibility = View.INVISIBLE
        }
        val area = FrameLayout(this)
        area.addView(ring, FrameLayout.LayoutParams(dp(110), dp(110)))
        var ox = 0f; var oy = 0f
        fun setKeys(want: Set<Int>) {
            for (k in dirs) {
                if (k in want && k !in pressed) { pressed.add(k); session.sendKeyEvent(KeyEvent.ACTION_DOWN, k) }
                if (k !in want && k in pressed) { pressed.remove(k); session.sendKeyEvent(KeyEvent.ACTION_UP, k) }
            }
        }
        area.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ox = e.x; oy = e.y
                    ring.x = ox - dp(55); ring.y = oy - dp(55); ring.visibility = View.VISIBLE
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - ox; val dy = e.y - oy
                    val want = HashSet<Int>()
                    if (Math.hypot(dx.toDouble(), dy.toDouble()) > dp(18)) {
                        if (opt("diagonal", false)) {
                            val a = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble()))
                            if (a > -67.5 && a < 67.5) want.add(KeyEvent.KEYCODE_DPAD_RIGHT)
                            if (a > 112.5 || a < -112.5) want.add(KeyEvent.KEYCODE_DPAD_LEFT)
                            if (a > 22.5 && a < 157.5) want.add(KeyEvent.KEYCODE_DPAD_DOWN)
                            if (a < -22.5 && a > -157.5) want.add(KeyEvent.KEYCODE_DPAD_UP)
                        } else if (Math.abs(dx) > Math.abs(dy)) {
                            want.add(if (dx > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
                        } else {
                            want.add(if (dy > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
                        }
                    }
                    if (want != pressed) { if (want.isNotEmpty()) buzz(area); setKeys(want) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { ring.visibility = View.INVISIBLE; setKeys(emptySet()) }
            }
            true
        }
        return area
    }

    private fun place(parent: FrameLayout, v: View, gravity: Int, x: Int, y: Int) {
        (v.layoutParams as FrameLayout.LayoutParams).apply {
            this.gravity = gravity
            if (gravity and Gravity.START == Gravity.START) leftMargin = pd(x) else rightMargin = pd(x)
            bottomMargin = pd(y)
            // Keep top buttons below the time/battery pill.
            if (gravity and Gravity.TOP == Gravity.TOP) topMargin = dp(50)
        }
        parent.addView(v)
    }

    private fun buildPad(): FrameLayout {
        val p = FrameLayout(this)
        val bl = Gravity.BOTTOM or Gravity.START
        val br = Gravity.BOTTOM or Gravity.END
        padTools.clear()
        if (upright()) { buildUprightPad(p); return p }
        if (opt("floating", false)) {
            // Left 40% of the screen is the stick; buttons sit on top of it.
            val w = (resources.displayMetrics.widthPixels * 0.4f).toInt()
            p.addView(floatingStick(), FrameLayout.LayoutParams(w, -1, Gravity.START))
        } else {
            place(p, key("▲", KeyEvent.KEYCODE_DPAD_UP), bl, 76, 134)
            place(p, key("▼", KeyEvent.KEYCODE_DPAD_DOWN), bl, 76, 18)
            place(p, key("◀", KeyEvent.KEYCODE_DPAD_LEFT), bl, 18, 76)
            place(p, key("▶", KeyEvent.KEYCODE_DPAD_RIGHT), bl, 134, 76)
        }
        // Face buttons
        place(p, key("A", KeyEvent.KEYCODE_BUTTON_A), br, 18, 76)
        place(p, key("B", KeyEvent.KEYCODE_BUTTON_B), br, 76, 18)
        place(p, key("X", KeyEvent.KEYCODE_BUTTON_X), br, 76, 134)
        place(p, key("Y", KeyEvent.KEYCODE_BUTTON_Y), br, 134, 76)
        if (upright()) {
            // Upright phone: the D-pad and A/B/X/Y take the whole width, so L,
            // Select, Start and R get their own row just above them instead of
            // sitting on the game screen or on top of the D-pad.
            place(p, key("L", KeyEvent.KEYCODE_BUTTON_L1, 70, pill = true), bl, 18, 204)
            place(p, key("R", KeyEvent.KEYCODE_BUTTON_R1, 70, pill = true), br, 18, 204)
            place(p, key("Select", KeyEvent.KEYCODE_BUTTON_SELECT, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 204)
            (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { rightMargin = pd(84) }
            place(p, key("Start", KeyEvent.KEYCODE_BUTTON_START, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 204)
            (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { leftMargin = pd(84); rightMargin = 0 }
            if (opt("autofireBtn", false)) {
                place(p, toggle("Auto A", { autoFire }, { autoFire = !autoFire }), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 96)
            }
            addExtras(p)
            // Lift everything a little off the bottom edge, clear of the
            // phone's gesture bar.
            for (i in 0 until p.childCount) (p.getChildAt(i).layoutParams as? FrameLayout.LayoutParams)?.let {
                if (it.gravity and Gravity.BOTTOM == Gravity.BOTTOM) it.bottomMargin += dp(12)
            }
            return p
        }
        // Small buttons in the middle
        place(p, key("Select", KeyEvent.KEYCODE_BUTTON_SELECT, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 14)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { rightMargin = dp(84) }
        place(p, key("Start", KeyEvent.KEYCODE_BUTTON_START, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 14)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { leftMargin = dp(84); rightMargin = 0 }
        place(p, key("L", KeyEvent.KEYCODE_BUTTON_L1, 58), Gravity.TOP or Gravity.START, 18, 0)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(56) }
        place(p, key("R", KeyEvent.KEYCODE_BUTTON_R1, 58), Gravity.TOP or Gravity.END, 70, 0)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(18) }
        if (opt("autofireBtn", false)) {
            place(p, toggle("Auto A", { autoFire }, { autoFire = !autoFire }), Gravity.TOP or Gravity.END, 70, 0)
            (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(84) }
        }
        addExtras(p)
        return p
    }

    // Buttons the player added (start in the middle; move them with ✥).
    // Upright phone, like PokeDaisy: a tight cross D-pad on the left, A/B/X/Y
    // close together on the right, L and R in the top corners with Select and
    // Start between, and FanDex's quick buttons in the middle. Sizes are in
    // pd() (Button size), so the whole panel grows or shrinks together.
    private fun buildUprightPad(p: FrameLayout) {
        val bl = Gravity.BOTTOM or Gravity.START
        val br = Gravity.BOTTOM or Gravity.END
        val mid = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        if (opt("floating", false)) {
            val w = (resources.displayMetrics.widthPixels * 0.4f).toInt()
            p.addView(floatingStick(), FrameLayout.LayoutParams(w, -1, Gravity.START))
        } else {
            p.addView(View(this).apply {
                background = GradientDrawable().apply { cornerRadius = pd(4).toFloat(); setColor(Color.argb(80, 18, 20, 28)) }
            }, FrameLayout.LayoutParams(pd(50), pd(50), bl).apply { leftMargin = pd(68); bottomMargin = pd(68) })
            place(p, key("▲", KeyEvent.KEYCODE_DPAD_UP, 50, square = true), bl, 68, 118)
            place(p, key("▼", KeyEvent.KEYCODE_DPAD_DOWN, 50, square = true), bl, 68, 18)
            place(p, key("◀", KeyEvent.KEYCODE_DPAD_LEFT, 50, square = true), bl, 18, 68)
            place(p, key("▶", KeyEvent.KEYCODE_DPAD_RIGHT, 50, square = true), bl, 118, 68)
        }
        place(p, key("A", KeyEvent.KEYCODE_BUTTON_A, 50), br, 18, 68)
        place(p, key("B", KeyEvent.KEYCODE_BUTTON_B, 50), br, 68, 18)
        place(p, key("X", KeyEvent.KEYCODE_BUTTON_X, 50), br, 68, 118)
        place(p, key("Y", KeyEvent.KEYCODE_BUTTON_Y, 50), br, 118, 68)
        place(p, key("L", KeyEvent.KEYCODE_BUTTON_L1, 70, pill = true), bl, 18, 186)
        place(p, key("R", KeyEvent.KEYCODE_BUTTON_R1, 70, pill = true), br, 18, 186)
        place(p, key("Select", KeyEvent.KEYCODE_BUTTON_SELECT, 70), mid, 0, 186)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { rightMargin = pd(80) }
        place(p, key("Start", KeyEvent.KEYCODE_BUTTON_START, 70), mid, 0, 186)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { leftMargin = pd(80); rightMargin = 0 }
        // Quick buttons: two columns, three rows.
        val grid = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val ids = listOf("menu", "keys", "fast", "dex", "pad", "edit").filter { toolSpecs.containsKey(it) }
        for (row in ids.chunked(2)) {
            val r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            for (id in row) {
                val spec = toolSpecs.getValue(id)
                r.addView(TextView(this).apply {
                    text = spec.label
                    textSize = 16f * padScale() / 100f + 2f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    contentDescription = spec.desc
                    background = padToolBox(false)
                    setOnClickListener { buzz(it); spec.onTap() }
                    spec.onLong?.let { l -> setOnLongClickListener { buzz(it); l(); true } }
                    padTools[id] = this
                }, android.widget.LinearLayout.LayoutParams(pd(48), pd(38)).apply { setMargins(pd(3), pd(3), pd(3), pd(3)) })
            }
            grid.addView(r)
        }
        p.addView(grid, FrameLayout.LayoutParams(-2, -2, mid).apply { bottomMargin = pd(18) })
        if (opt("autofireBtn", false)) {
            place(p, toggle("Auto A", { autoFire }, { autoFire = !autoFire }), mid, 0, 150)
        }
        addExtras(p)
        // Lift everything a little off the bottom edge, clear of the gesture bar.
        for (i in 0 until p.childCount) (p.getChildAt(i).layoutParams as? FrameLayout.LayoutParams)?.let {
            if (it.gravity and Gravity.BOTTOM == Gravity.BOTTOM) it.bottomMargin += dp(12)
        }
    }

    private fun addExtras(p: FrameLayout) {
        for (xid in extraIds()) {
            val label = prefs.getString("map.$xid.label", "?") ?: "?"
            val v = key(label, 0, 58, xid)
            (v.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.CENTER
            p.addView(v)
        }
    }
}
