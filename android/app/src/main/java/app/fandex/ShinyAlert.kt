package app.fandex

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// The shiny alert: a see-through pink and purple glass bubble that slides in
// over the game, shimmers, bursts into sparkles and melts away into glitter
// (about 4 s), with a soft bell. The game script leaves
// fandex-companion/alert.json ({"kind":"shiny","name":...,"at":...}) when a
// shiny Pokemon is made; the game screen polls it.
object ShinyAlert {
    private var lastAt = 0L
    private var lastSeen = 0L

    // Called about every 500 ms from the game screen.
    fun poll(frame: FrameLayout, dirs: List<File>, since: Long, enabled: Boolean) {
        val f = dirs.map { File(it, "alert.json") }.filter { it.isFile }.maxByOrNull { it.lastModified() } ?: return
        val mod = f.lastModified()
        if (mod == lastSeen) return
        lastSeen = mod
        val text = runCatching { f.readText() }.getOrNull() ?: return
        val kind = Regex("\"kind\"\\s*:\\s*\"(\\w+)\"").find(text)?.groupValues?.get(1) ?: return
        if (kind != "shiny" && kind != "gift" && kind != "hatch" && kind != "save") return
        val at = Regex("\"at\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return
        if (at <= lastAt || at < since) return
        lastAt = at
        // Save now / autosave: a quiet note, not the sparkle.
        if (kind == "save") {
            val words = Regex("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(text)?.groupValues?.get(1)?.let { unesc(it) } ?: "Game saved"
            android.widget.Toast.makeText(frame.context, words, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (!enabled) return
        val name = Regex("\"name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(text)?.groupValues?.get(1)
            ?.let { unesc(it) }?.takeIf { it.isNotBlank() } ?: "Pokémon"
        // Gifts and hatched eggs come with their own words.
        val own = Regex("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(text)?.groupValues?.get(1)
            ?.let { unesc(it) }?.takeIf { it.isNotBlank() }
        show(frame, own ?: "A shiny $name appeared")
    }

    // JSON string escapes, including \uXXXX (the game script writes accents that way).
    private fun unesc(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                val nx = s[i + 1]
                if (nx == 'u' && i + 5 < s.length) {
                    val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                    if (code != null) { out.append(code.toChar()); i += 6; continue }
                }
                out.append(when (nx) { 'n' -> ' '; 't' -> ' '; else -> nx }); i += 2; continue
            }
            out.append(ch); i++
        }
        return out.toString()
    }

    fun show(frame: FrameLayout, message: String) {
        val v = AlertView(frame.context, message)
        frame.addView(v, FrameLayout.LayoutParams(-1, -1, Gravity.TOP))
        v.start { runCatching { frame.removeView(v) } }
        chime()
    }

    // A quiet three-note bell (E6, G#6, B6), made on the spot.
    private fun chime() {
        Thread {
            runCatching {
                val rate = 44100
                val notes = doubleArrayOf(1318.51, 1661.22, 1975.53)
                val step = (0.11 * rate).toInt()
                val len = step * notes.size + (0.7 * rate).toInt()
                val buf = ShortArray(len)
                for ((k, f) in notes.withIndex()) {
                    val start = k * step
                    for (i in 0 until len - start) {
                        val t = i.toDouble() / rate
                        val env = exp(-t * 6.0) * min(1.0, t * 400)
                        val s = (sin(2 * PI * f * t) + 0.3 * sin(4 * PI * f * t)) * env * 0.09
                        val j = start + i
                        buf[j] = (buf[j] + (s * Short.MAX_VALUE)).toInt().coerceIn(-32767, 32767).toShort()
                    }
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(len * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(buf, 0, len)
                track.play()
                Thread.sleep((len * 1000L / rate) + 100)
                track.release()
            }
        }.apply { isDaemon = true }.start()
    }

    private class AlertView(ctx: Context, message: String) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private fun dp(v: Float) = v * d
        private val label = "SHINY!"
        private val line = message
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xFF, 0xE0, 0xF7); textSize = dp(11f); typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = dp(17f); typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(dp(3f), 0f, dp(1f), Color.argb(90, 80, 0, 90))
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.6f) }
        private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gloss = Paint(Paint.ANTI_ALIAS_FLAG)
        private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(56, 255, 255, 255) }
        private val star = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        private val starPath = Path()
        private val pill = RectF()
        private val pillPath = Path()
        private var t = 0f // 0..1 over the whole show
        private var anim: ValueAnimator? = null
        private val colors = intArrayOf(Color.rgb(0xFF, 0xBF, 0xF2), Color.rgb(0xD9, 0xC2, 0xFF), Color.WHITE)
        // Sparkles: angle, distance (in pill sizes), size, colour, twinkle phase, glitter x/y.
        private val n = 26
        private val ang = FloatArray(n) { (it * 2.399963f) % (2 * PI.toFloat()) }
        private val dist = FloatArray(n) { 0.55f + ((it * 37) % 23) / 23f * 0.35f }
        private val size = FloatArray(n) { 3.5f + ((it * 53) % 17) / 17f * 6f }
        private val col = IntArray(n) { colors[it % 3] }
        private val phase = FloatArray(n) { ((it * 71) % 29) / 29f * 6.28f }
        private val gx = FloatArray(n) { ((it * 41) % 31) / 31f }
        private val gy = FloatArray(n) { ((it * 19) % 13) / 13f }

        init { setWillNotDraw(false); isClickable = false; isFocusable = false }

        fun start(done: () -> Unit) {
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 4200; interpolator = LinearInterpolator()
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { done() }
                })
                start()
            }
        }

        override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val textW = max(textPaint.measureText(line), labelPaint.measureText(label))
            val pw = min(w - dp(24f), textW + dp(96f))
            val ph = dp(62f)
            val left = (w - pw) / 2f
            pill.set(left, dp(18f), left + pw, dp(18f) + ph)
            fill.shader = LinearGradient(pill.left, pill.top, pill.right, pill.bottom,
                intArrayOf(Color.argb(140, 0xFF, 0x5C, 0xB8), Color.argb(128, 0xB8, 0x61, 0xFF), Color.argb(140, 0x7A, 0x5C, 0xFF)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            border.shader = LinearGradient(pill.left, 0f, pill.right, 0f,
                intArrayOf(Color.argb(240, 255, 180, 235), Color.argb(230, 255, 255, 255), Color.argb(240, 200, 170, 255)),
                null, Shader.TileMode.CLAMP)
            gloss.shader = LinearGradient(0f, pill.top, 0f, pill.top + ph * 0.55f, Color.argb(70, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            halo.shader = RadialGradient(pill.centerX(), pill.centerY(), pw * 0.62f,
                Color.argb(70, 240, 90, 215), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            pillPath.reset(); pillPath.addRoundRect(pill, ph / 2, ph / 2, Path.Direction.CW)
        }

        private fun sparkle(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Float) {
            if (a <= 0.01f || r <= 0.3f) return
            glow.shader = null
            glow.color = Color.argb((90 * a).toInt(), 255, 120, 220)
            c.drawCircle(x, y, r * 1.7f, glow)
            starPath.reset()
            starPath.moveTo(x, y - r)
            for (i in 0 until 4) {
                val an = -PI / 2 + i * PI / 2
                starPath.lineTo(x + (r * 0.2f * cos(an + PI / 4)).toFloat(), y + (r * 0.2f * sin(an + PI / 4)).toFloat())
                starPath.lineTo(x + (r * cos(an + PI / 2)).toFloat(), y + (r * sin(an + PI / 2)).toFloat())
            }
            starPath.close()
            star.color = color; star.alpha = (255 * a).toInt().coerceIn(0, 255)
            c.drawPath(starPath, star)
        }

        override fun onDraw(c: Canvas) {
            if (pill.isEmpty) return
            val ms = t * 4200f
            // Slide in (0-350 ms), stay, fade and melt (3200-4200 ms).
            val inP = min(1f, ms / 350f)
            val ease = 1f - (1f - inP) * (1f - inP)
            val fade = if (ms < 3200f) 1f else max(0f, 1f - (ms - 3200f) / 1000f)
            val dy = -dp(90f) * (1f - ease)
            c.save()
            c.translate(0f, dy)
            // Soft halo behind the bubble.
            halo.alpha = (255 * fade).toInt()
            c.drawCircle(pill.centerX(), pill.centerY(), pill.width() * 0.62f, halo)
            // The glass bubble.
            fill.alpha = (255 * fade).toInt()
            c.drawPath(pillPath, fill)
            c.save(); c.clipPath(pillPath)
            gloss.alpha = (255 * fade).toInt()
            c.drawRect(pill.left, pill.top, pill.right, pill.top + pill.height() * 0.55f, gloss)
            // Shimmer sweeps: at 0.5-1.2 s, 1.6-2.3 s and 2.6-3.3 s.
            for (s0 in floatArrayOf(500f, 1600f, 2600f)) {
                val p = (ms - s0) / 700f
                if (p in 0f..1f) {
                    val sx = pill.left - dp(40f) + (pill.width() + dp(80f)) * p
                    shine.shader = LinearGradient(sx - dp(34f), 0f, sx + dp(34f), 0f,
                        intArrayOf(Color.TRANSPARENT, Color.argb((120 * fade).toInt(), 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                    c.drawRect(sx - dp(34f), pill.top, sx + dp(34f), pill.bottom, shine)
                }
            }
            c.restore()
            border.alpha = (235 * fade).toInt()
            c.drawPath(pillPath, border)
            // Icon circle with a white sparkle.
            val cx = pill.left + pill.height() / 2
            circle.alpha = (56 * fade).toInt()
            c.drawCircle(cx, pill.centerY(), pill.height() * 0.36f, circle)
            sparkle(c, cx, pill.centerY(), dp(11f) * (0.85f + 0.15f * sin(ms / 160f)), Color.WHITE, fade)
            // Words.
            val tx = cx + pill.height() * 0.5f
            labelPaint.alpha = (255 * fade).toInt(); textPaint.alpha = (255 * fade).toInt()
            c.drawText(label, tx, pill.top + pill.height() * 0.40f, labelPaint)
            c.drawText(line, tx, pill.top + pill.height() * 0.74f, textPaint)
            // Sparkles around: twinkle, burst outward at 2.6 s, then drift down as glitter.
            val burst = if (ms < 2600f) 0f else min(1f, (ms - 2600f) / 600f)
            for (i in 0 until n) {
                val tw = 0.55f + 0.45f * sin(ms / 220f + phase[i])
                if (ms < 3200f) {
                    val k = dist[i] + burst * 0.45f
                    val x = pill.centerX() + cos(ang[i]) * pill.width() * 0.5f * k
                    val y = pill.centerY() + sin(ang[i]) * pill.height() * 1.05f * k
                    val a = (if (i < 10 || burst > 0f) tw else 0f) * min(1f, ms / 400f)
                    sparkle(c, x, y, dp(size[i]) * (1f + burst * 0.35f), col[i], a)
                } else {
                    // Glitter left where the bubble was, falling and fading.
                    val g = (ms - 3200f) / 1000f
                    val x = pill.left + gx[i] * pill.width()
                    val y = pill.top + gy[i] * pill.height() + g * dp(26f)
                    sparkle(c, x, y, dp(size[i]) * 0.45f, col[i], tw * (1f - g))
                }
            }
            c.restore()
        }
    }
}
