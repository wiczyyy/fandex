package app.fandex

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Bundle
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
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.Variable
import com.swordfish.libretrodroid.session.LibretroDroidSession
import com.swordfish.libretrodroid.session.SessionConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GameActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    private val session = LibretroDroidSession
    private lateinit var game: Game
    private lateinit var frame: FrameLayout
    private var pad: View? = null
    private var started = false
    private var created = false
    private var speed = 1
    private val prefs by lazy { getSharedPreferences("fandex-settings", MODE_PRIVATE) }
    private fun opt(name: String, def: Boolean) = prefs.getBoolean(name, def)
    private fun setOpt(name: String, v: Boolean) = prefs.edit().putBoolean(name, v).apply()
    private var autoFire = false
    private var info: TextView? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var loading: TextView
    private var attached = false
    private val held = HashSet<Int>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val id = intent.getStringExtra("id")
        game = Library.load(this).firstOrNull { it.id == id } ?: run { finish(); return }
        game.played = System.currentTimeMillis()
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
                Setup.prepare(this@GameActivity, game.screen)
                Setup.fastStart(File(game.dir))
                Setup.rubyMode(File(game.dir), filesDir)
            }
            startGame()
        }
    }

    private fun startGame() {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        // Games run at 60 frames a second. On 90/120 Hz screens, ask for 60 Hz so
        // every game frame is shown for the same time (no judder).
        val refresh = use60Hz()
        val config = SessionConfig(
            coreFilePath = File(applicationInfo.nativeLibraryDir, Setup.CORE).absolutePath,
            game = SessionConfig.GameSource.Path(game.gameIni.absolutePath),
            systemDirectory = Setup.systemDir(this).absolutePath,
            savesDirectory = Setup.savesDir(this, game).absolutePath,
            variables = arrayOf(Variable(Setup.PRELOAD_OPTION, "enabled")),
            glesVersion = if (am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000) SessionConfig.GlesVersion.GLES_3 else SessionConfig.GlesVersion.GLES_2,
            refreshRate = refresh,
        )
        val surface = SurfaceView(this)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            surface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(h: android.view.SurfaceHolder) {
                    runCatching { h.surface.setFrameRate(60f, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
                }
                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: android.view.SurfaceHolder) {}
            })
        }
        frame.addView(surface, 0, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        session.create(config)
        created = true
        // The engine reads the game's files before the first frame. For big games
        // (thousands of pictures) that can take minutes. Show the game only once
        // it has loaded, so the screen keeps responding meanwhile.
        lifecycleScope.launch {
            val slow = launch {
                kotlinx.coroutines.delay(6000)
                loading.text = "Loading ${game.title}…\n\nBig games can take a few minutes the first time."
            }
            CrashReport.loadingShown = true
            runCatching { session.getControllers() }
            CrashReport.loadingShown = false
            slow.cancel()
            if (isFinishing || isDestroyed) return@launch
            session.attach(surface)
            attached = true
            frame.removeView(loading)
        }
        lifecycleScope.launch {
            session.errors.collect { err ->
                CrashReport.note(this@GameActivity, "${game.title}: " + android.util.Log.getStackTraceString(err))
                AlertDialog.Builder(this@GameActivity)
                    .setTitle("The game stopped")
                    .setMessage("${game.title} couldn't keep running.\n\n${err.message ?: err.javaClass.simpleName}")
                    .setPositiveButton("Back to My games") { _, _ -> finish() }
                    .setCancelable(false).show()
            }
        }
        addMenuButton()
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
        if (created) {
            (getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(this)
            if (attached) session.detach()
            session.destroy()
            CrashReport.gameEnded(this)
        }
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---- Menu ----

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

    private fun addMenuButton() {
        val b = TextView(this).apply {
            text = "☰"
            textSize = 20f
            setTextColor(Color.argb(200, 255, 255, 255))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(90, 0, 0, 0)) }
            setOnClickListener { showMenu() }
            contentDescription = "Menu"
        }
        frame.addView(b, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
    }

    private fun showMenu() {
        if (!created) { finish(); return }
        session.stop()
        val wide = game.screen == "wide"
        val items = arrayOf(
            "Resume",
            "Speed: ${speed}×",
            if (wide) "Screen: original shape (restarts the game)" else "Screen: widescreen, beta (restarts the game)",
            if (pad != null) "Hide on-screen buttons" else "Show on-screen buttons",
            "Controls and display…",
            "Restart game",
            "Quit to My games",
            "Copy report for Claude",
        )
        AlertDialog.Builder(this)
            .setTitle(game.title)
            .setItems(items) { _, which ->
                when (which) {
                    1 -> { pickSpeed(); return@setItems }
                    2 -> {
                        game.screen = if (wide) "fit" else "wide"
                        Library.update(this, game)
                        recreateGame()
                        return@setItems
                    }
                    3 -> { forcePad = if (pad != null) false else true; updatePad() }
                    4 -> { showOptions(); return@setItems }
                    5 -> { confirmRestart(); return@setItems }
                    6 -> { finish(); return@setItems }
                    7 -> CrashReport.copyNow(this, game.title)
                }
                if (started) session.start()
            }
            .setOnCancelListener { if (started) session.start() }
            .show()
    }

    private fun pickSpeed() {
        val speeds = intArrayOf(1, 2, 3, 4, 6)
        AlertDialog.Builder(this)
            .setTitle("Game speed")
            .setSingleChoiceItems(speeds.map { if (it == 1) "1× (normal)" else "${it}×" }.toTypedArray(), speeds.indexOf(speed).coerceAtLeast(0)) { d, i ->
                speed = speeds[i]
                session.frameSpeed = speed
                updateInfo()
                d.dismiss()
            }
            .setOnDismissListener { if (started) session.start() }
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
        val names = arrayOf("Button vibration", "Show time, battery and speed", "Floating stick instead of D-pad", "Diagonal movement (floating stick)", "Auto-fire button")
        val keys = arrayOf("vibrate", "info", "floating", "diagonal", "autofireBtn")
        val defs = booleanArrayOf(true, false, false, false, false)
        val checked = BooleanArray(keys.size) { opt(keys[it], defs[it]) }
        AlertDialog.Builder(this)
            .setTitle("Controls and display")
            .setMultiChoiceItems(names, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Done") { _, _ ->
                keys.forEachIndexed { i, k -> setOpt(k, checked[i]) }
                if (pad != null) { frame.removeView(pad); pad = null }
                updatePad()
                updateInfo()
            }
            .setOnDismissListener { if (started) session.start() }
            .show()
    }

    // Time, battery and speed in a corner, refreshed every 20 seconds.
    private val infoTick = object : Runnable {
        override fun run() { updateInfo(); ui.postDelayed(this, 20_000) }
    }

    private fun updateInfo() {
        if (!opt("info", false)) { info?.let { frame.removeView(it) }; info = null; return }
        val v = info ?: TextView(this).apply {
            setTextColor(Color.argb(220, 255, 255, 255))
            textSize = 12f
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.argb(110, 0, 0, 0)) }
            frame.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
            info = this
        }
        val bm = getSystemService(BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        v.text = "$time  ·  🔋 $pct%" + if (speed > 1) "  ·  ${speed}×" else ""
    }

    private fun recreateGame() {
        // Save first? The game saves itself; restarting just reloads it with the new shape.
        startActivity(intent)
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
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            if (event.repeatCount == 0) session.sendKeyEvent(event.action, code)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (created && (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            session.sendMotionEvent(LibretroDroidSession.MOTION_SOURCE_DPAD, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
            session.sendMotionEvent(LibretroDroidSession.MOTION_SOURCE_ANALOG_LEFT, event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y))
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
            pad = buildPad().also { frame.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        } else if (!want && pad != null) {
            frame.removeView(pad); pad = null
        }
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
    private fun key(label: String, code: Int, size: Int = 58): TextView = TextView(this).apply {
        text = label
        textSize = if (label.length > 2) 12f else 18f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.argb(220, 255, 255, 255))
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = if (label.length > 2) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
            cornerRadius = dp(16).toFloat()
            setColor(Color.argb(70, 255, 255, 255))
            setStroke(dp(1), Color.argb(110, 255, 255, 255))
        }
        layoutParams = FrameLayout.LayoutParams(dp(size), dp(if (label.length > 2) 34 else size))
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.alpha = 0.6f; buzz(v)
                    if (autoFire && code in fireCodes) startFire(code) else session.sendKeyEvent(KeyEvent.ACTION_DOWN, code)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    if (firing.containsKey(code)) stopFire(code) else session.sendKeyEvent(KeyEvent.ACTION_UP, code)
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
            setTextColor(if (isOn()) Color.BLACK else Color.argb(220, 255, 255, 255))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (isOn()) Color.argb(220, 79, 209, 197) else Color.argb(70, 255, 255, 255))
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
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
            if (gravity and Gravity.START == Gravity.START) leftMargin = dp(x) else rightMargin = dp(x)
            bottomMargin = dp(y)
        }
        parent.addView(v)
    }

    private fun buildPad(): FrameLayout {
        val p = FrameLayout(this)
        val bl = Gravity.BOTTOM or Gravity.START
        val br = Gravity.BOTTOM or Gravity.END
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
        // Small buttons in the middle
        place(p, key("Select", KeyEvent.KEYCODE_BUTTON_SELECT, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 14)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { rightMargin = dp(84) }
        place(p, key("Start", KeyEvent.KEYCODE_BUTTON_START, 70), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 14)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { leftMargin = dp(84); rightMargin = 0 }
        place(p, key("L", KeyEvent.KEYCODE_BUTTON_L1, 58), Gravity.TOP or Gravity.START, 18, 0)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(18) }
        place(p, key("R", KeyEvent.KEYCODE_BUTTON_R1, 58), Gravity.TOP or Gravity.END, 70, 0)
        (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(18) }
        if (opt("autofireBtn", false)) {
            place(p, toggle("Auto A", { autoFire }, { autoFire = !autoFire }), Gravity.TOP or Gravity.END, 70, 0)
            (p.getChildAt(p.childCount - 1).layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(84) }
        }
        return p
    }
}
