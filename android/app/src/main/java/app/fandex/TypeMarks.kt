package app.fandex

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// A big, faint symbol of a Pokémon or move type, tucked into a card's right
// corner and cut off by its rounded edge, so it reads as part of the
// background. FanDex's own simple symbols (not the games' official icons).
// Types a game adds itself get a symbol picked from a spare set by the type's
// name, so the same type always looks the same.
object TypeMarks {
    // A symbol: drawn in a 1 x 1 square; stroke > 0 draws lines that wide.
    class Glyph(val stroke: Float = 0f, val build: (Path) -> Unit)

    private fun circle(p: Path, x: Float, y: Float, r: Float) = p.addCircle(x, y, r, Path.Direction.CW)
    private fun poly(p: Path, vararg xy: Float) {
        p.moveTo(xy[0], xy[1]); var i = 2
        while (i < xy.size) { p.lineTo(xy[i], xy[i + 1]); i += 2 }
        p.close()
    }
    private fun star(p: Path, points: Int, outer: Float, inner: Float, cx: Float = .5f, cy: Float = .5f, turn: Double = -PI / 2) {
        for (i in 0 until points * 2) {
            val r = if (i % 2 == 0) outer else inner
            val a = turn + i * PI / points
            val x = cx + (r * cos(a)).toFloat(); val y = cy + (r * sin(a)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
    }

    private val flame = Glyph { p ->
        p.moveTo(.5f, .04f)
        p.cubicTo(.62f, .28f, .9f, .42f, .86f, .68f)
        p.cubicTo(.83f, .88f, .67f, .97f, .5f, .97f)
        p.cubicTo(.3f, .97f, .14f, .85f, .14f, .64f)
        p.cubicTo(.14f, .46f, .3f, .36f, .34f, .2f)
        p.cubicTo(.42f, .32f, .44f, .4f, .42f, .5f)
        p.cubicTo(.5f, .36f, .52f, .22f, .5f, .04f)
        p.close()
        // the cooler middle
        p.moveTo(.5f, .55f)
        p.cubicTo(.6f, .66f, .66f, .74f, .64f, .82f)
        p.cubicTo(.62f, .9f, .38f, .9f, .36f, .82f)
        p.cubicTo(.34f, .72f, .44f, .66f, .5f, .55f)
        p.close()
    }

    private val known: Map<String, Glyph> = mapOf(
        "normal" to Glyph { p -> circle(p, .5f, .5f, .42f); circle(p, .5f, .5f, .2f) },
        "fire" to flame,
        "water" to Glyph { p ->
            p.moveTo(.5f, .04f)
            p.cubicTo(.6f, .26f, .86f, .48f, .86f, .66f)
            p.cubicTo(.86f, .86f, .7f, .97f, .5f, .97f)
            p.cubicTo(.3f, .97f, .14f, .86f, .14f, .66f)
            p.cubicTo(.14f, .48f, .4f, .26f, .5f, .04f)
            p.close()
            circle(p, .38f, .68f, .07f)
        },
        "grass" to Glyph { p ->
            p.moveTo(.12f, .9f)
            p.cubicTo(.1f, .45f, .4f, .12f, .92f, .08f)
            p.cubicTo(.9f, .6f, .58f, .9f, .12f, .9f)
            p.close()
            p.moveTo(.2f, .82f); p.lineTo(.8f, .2f); p.lineTo(.77f, .17f); p.lineTo(.17f, .79f); p.close()
        },
        "electric" to Glyph { p -> poly(p, .6f, .02f, .18f, .56f, .46f, .56f, .36f, .98f, .84f, .4f, .54f, .4f, .66f, .02f) },
        "ice" to Glyph(.07f) { p ->
            for (k in 0 until 3) {
                val a = k * PI / 3
                val dx = (.44 * cos(a)).toFloat(); val dy = (.44 * sin(a)).toFloat()
                p.moveTo(.5f - dx, .5f - dy); p.lineTo(.5f + dx, .5f + dy)
                for (s in listOf(-1, 1)) {
                    val ex = .5f + s * dx * .7f; val ey = .5f + s * dy * .7f
                    val b1 = a + PI / 4 * s; val b2 = a - PI / 4 * s
                    p.moveTo(ex, ey); p.lineTo(ex + s * (.13 * cos(b1)).toFloat(), ey + s * (.13 * sin(b1)).toFloat())
                    p.moveTo(ex, ey); p.lineTo(ex + s * (.13 * cos(b2)).toFloat(), ey + s * (.13 * sin(b2)).toFloat())
                }
            }
        },
        "fighting" to Glyph { p -> star(p, 8, .48f, .26f) },
        "poison" to Glyph { p -> circle(p, .36f, .64f, .25f); circle(p, .72f, .32f, .16f); circle(p, .78f, .78f, .1f) },
        "ground" to Glyph { p ->
            poly(p, .04f, .9f, .4f, .3f, .58f, .58f, .7f, .44f, .96f, .9f)
            p.moveTo(.2f, .9f); p.lineTo(.8f, .9f); p.lineTo(.74f, .8f); p.lineTo(.26f, .8f); p.close()
        },
        "flying" to Glyph { p ->
            for (k in 0 until 4) {
                val y = .2f + k * .17f; val len = .82f - k * .13f
                p.addRoundRect(RectF(.1f, y, .1f + len, y + .12f), .06f, .06f, Path.Direction.CW)
            }
        },
        "psychic" to Glyph { p ->
            p.moveTo(.04f, .5f); p.quadTo(.5f, .04f, .96f, .5f); p.quadTo(.5f, .96f, .04f, .5f); p.close()
            circle(p, .5f, .5f, .17f)
            circle(p, .5f, .5f, .07f)
        },
        "bug" to Glyph { p ->
            p.addOval(RectF(.24f, .3f, .76f, .96f), Path.Direction.CW)
            p.addRect(RectF(.485f, .34f, .515f, .94f), Path.Direction.CW)
            circle(p, .5f, .24f, .12f)
            p.moveTo(.42f, .16f); p.lineTo(.26f, .02f); p.lineTo(.24f, .05f); p.lineTo(.4f, .19f); p.close()
            p.moveTo(.58f, .16f); p.lineTo(.74f, .02f); p.lineTo(.76f, .05f); p.lineTo(.6f, .19f); p.close()
        },
        "rock" to Glyph { p ->
            poly(p, .2f, .2f, .62f, .06f, .94f, .4f, .82f, .9f, .3f, .96f, .06f, .58f)
            poly(p, .3f, .3f, .6f, .2f, .74f, .44f, .46f, .54f)
        },
        "ghost" to Glyph { p ->
            p.moveTo(.14f, .96f); p.lineTo(.14f, .44f)
            p.cubicTo(.14f, .1f, .86f, .1f, .86f, .44f)
            p.lineTo(.86f, .96f); p.lineTo(.74f, .84f); p.lineTo(.62f, .96f); p.lineTo(.5f, .84f); p.lineTo(.38f, .96f); p.lineTo(.26f, .84f); p.close()
            p.addOval(RectF(.3f, .36f, .42f, .54f), Path.Direction.CW)
            p.addOval(RectF(.58f, .36f, .7f, .54f), Path.Direction.CW)
        },
        "dragon" to Glyph { p ->
            for (k in 0 until 3) {
                val x = .14f + k * .26f
                p.moveTo(x, .96f); p.quadTo(x + .02f, .4f, x + .34f, .04f); p.quadTo(x + .14f, .44f, x + .16f, .96f); p.close()
            }
        },
        "dark" to Glyph { p ->
            val moon = Path().apply { addCircle(.48f, .5f, .44f, Path.Direction.CW) }
            moon.op(Path().apply { addCircle(.66f, .4f, .38f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
            p.addPath(moon)
        },
        "steel" to Glyph { p -> star(p, 6, .46f, .46f, turn = 0.0); circle(p, .5f, .5f, .19f) },
        "fairy" to Glyph { p -> star(p, 4, .48f, .12f); star(p, 4, .14f, .04f, .84f, .18f) },
        // Fan games' common extra types
        "sound" to Glyph(.07f) { p ->
            for (k in 0 until 3) { val r = .2f + k * .16f; p.addArc(RectF(.1f - r, .5f - r, .1f + r, .5f + r), -50f, 100f) }
            p.addCircle(.1f, .5f, .05f, Path.Direction.CW)
        },
        "light" to Glyph { p ->
            circle(p, .5f, .5f, .2f)
            for (k in 0 until 8) {
                val a = k * PI / 4
                val x1 = .5f + (.28 * cos(a)).toFloat(); val y1 = .5f + (.28 * sin(a)).toFloat()
                val x2 = .5f + (.46 * cos(a)).toFloat(); val y2 = .5f + (.46 * sin(a)).toFloat()
                val nx = (.035 * -sin(a)).toFloat(); val ny = (.035 * cos(a)).toFloat()
                poly(p, x1 + nx, y1 + ny, x2, y2, x1 - nx, y1 - ny)
            }
        },
        "cosmic" to Glyph { p ->
            circle(p, .5f, .5f, .24f)
            p.addOval(RectF(.04f, .4f, .96f, .6f), Path.Direction.CW)
            p.addOval(RectF(.14f, .45f, .86f, .55f), Path.Direction.CW)
        },
        "shadow" to Glyph(.08f) { p -> spiral(p) },
    )

    private fun spiral(p: Path) {
        var first = true
        for (i in 0..60) {
            val t = i / 60.0 * 4 * PI
            val r = .05 + .4 * i / 60.0
            val x = .5f + (r * cos(t)).toFloat(); val y = .5f + (r * sin(t)).toFloat()
            if (first) { p.moveTo(x, y); first = false } else p.lineTo(x, y)
        }
    }

    // For any other type: picked by name, so it never changes.
    private val spare: List<Glyph> = listOf(
        Glyph(.08f) { p -> spiral(p) },
        Glyph { p -> star(p, 5, .48f, .2f) },
        Glyph(.08f) { p -> for (k in 0 until 3) { val y = .3f + k * .2f; p.moveTo(.06f, y); p.cubicTo(.3f, y - .14f, .4f, y + .14f, .62f, y); p.cubicTo(.76f, y - .08f, .86f, y - .06f, .94f, y) } },
        Glyph { p -> poly(p, .5f, .02f, .92f, .5f, .5f, .98f, .08f, .5f); poly(p, .5f, .3f, .7f, .5f, .5f, .7f, .3f, .5f) },
        Glyph { p -> circle(p, .5f, .5f, .44f); circle(p, .5f, .5f, .3f); circle(p, .5f, .5f, .1f) },
        Glyph { p -> poly(p, .5f, .02f, .8f, .3f, .7f, .98f, .3f, .98f, .2f, .3f) },
        Glyph(.06f) { p -> p.addOval(RectF(.06f, .3f, .94f, .7f), Path.Direction.CW); p.addOval(RectF(.3f, .06f, .7f, .94f), Path.Direction.CW); p.addCircle(.5f, .5f, .08f, Path.Direction.CW) },
        Glyph { p -> poly(p, .06f, .82f, .06f, .3f, .3f, .55f, .5f, .14f, .7f, .55f, .94f, .3f, .94f, .82f) },
        Glyph { p -> poly(p, .5f, .04f, .96f, .9f, .04f, .9f); poly(p, .5f, .4f, .7f, .78f, .3f, .78f) },
        Glyph { p -> poly(p, .5f, .04f, .9f, .72f, .1f, .72f); poly(p, .5f, .96f, .1f, .28f, .9f, .28f) },
    )

    fun glyph(type: String?): Glyph? {
        val t = type?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" && it != "???" && it != "qmarks" } ?: return null
        known[t]?.let { return it }
        val h = t.fold(7) { a, ch -> a * 31 + ch.code }
        return spare[Math.floorMod(h, spare.size)]
    }

    // The symbol as a background layer for a card with rounded corners.
    class Mark(private val glyph: Glyph, color: Int, private val radius: Float, alpha: Int = 52) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; this.alpha = alpha
            if (glyph.stroke > 0f) { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        }
        private val path = Path().apply { fillType = Path.FillType.EVEN_ODD; glyph.build(this) }
        private val clip = Path()
        private val m = android.graphics.Matrix()

        override fun draw(c: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            // Grows with the card: on the tall open card it's a big, artistic
            // backdrop (a little smaller than it would grow on its own).
            val size = minOf(b.height() * 1.25f, b.width() * 0.6f)
            clip.reset(); clip.addRoundRect(RectF(b), radius, radius, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            m.reset(); m.setScale(size, size); m.postTranslate(b.right - size * 0.72f, b.top - size * 0.12f)
            val drawn = Path(path).apply { transform(m) }
            if (glyph.stroke > 0f) paint.strokeWidth = glyph.stroke * size
            c.drawPath(drawn, paint)
            c.restore()
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf; invalidateSelf() }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    // Glass: a soft light reflection fading down from the top, a thin bright
    // rim along the top edge and a faint diagonal shine.
    class Glass(private val radius: Float, private val rim: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clip = Path()
        override fun draw(c: Canvas) {
            val b = RectF(bounds)
            if (b.isEmpty) return
            clip.reset(); clip.addRoundRect(b, radius, radius, Path.Direction.CW)
            c.save(); c.clipPath(clip)
            // Reflection: at most the top 120 dp-ish, so tall cards keep it near the top.
            val reach = minOf(b.height() * 0.5f, radius * 9f)
            paint.style = Paint.Style.FILL
            paint.shader = android.graphics.LinearGradient(0f, b.top, 0f, b.top + reach,
                android.graphics.Color.argb(44, 255, 255, 255), android.graphics.Color.argb(0, 255, 255, 255), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(b.left, b.top, b.right, b.top + reach, paint)
            // Diagonal shine
            val h = minOf(b.height(), b.width() * 0.6f)
            val band = Path().apply {
                moveTo(b.left + b.width() * 0.55f, b.top); lineTo(b.left + b.width() * 0.66f, b.top)
                lineTo(b.left + b.width() * 0.66f - h * 0.75f, b.top + h); lineTo(b.left + b.width() * 0.55f - h * 0.75f, b.top + h); close()
            }
            paint.shader = android.graphics.LinearGradient(0f, b.top, 0f, b.top + h,
                android.graphics.Color.argb(20, 255, 255, 255), android.graphics.Color.argb(0, 255, 255, 255), android.graphics.Shader.TileMode.CLAMP)
            c.drawPath(band, paint)
            // Bright rim along the top, fading down the sides
            paint.style = Paint.Style.STROKE; paint.strokeWidth = rim
            paint.shader = android.graphics.LinearGradient(0f, b.top, 0f, b.top + radius * 2.2f,
                android.graphics.Color.argb(130, 255, 255, 255), android.graphics.Color.argb(0, 255, 255, 255), android.graphics.Shader.TileMode.CLAMP)
            val r = RectF(b.left + rim / 2, b.top + rim / 2, b.right - rim / 2, b.bottom - rim / 2)
            c.drawRoundRect(r, radius, radius, paint)
            paint.shader = null; paint.style = Paint.Style.FILL
            c.restore()
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    // A card background with the type's symbol blended in, under glass.
    fun withMark(base: Drawable, type: String?, color: Int, radius: Float, rim: Float = radius / 9f): Drawable {
        val layers = mutableListOf(base)
        glyph(type)?.let { layers += Mark(it, color, radius) }
        layers += Glass(radius, rim)
        return android.graphics.drawable.LayerDrawable(layers.toTypedArray())
    }
}
