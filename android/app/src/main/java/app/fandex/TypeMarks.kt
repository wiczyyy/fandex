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


    // The 18 regular types: Daniel Motta's Pokemon type icons (Sketch App
    // Sources), as path data in a 1 x 1 square: M move, L line, C curve, Z close.
    private val pack: Map<String, String> = mapOf(
        "bug" to "M0.7910 0.2646 C0.7910 0.2646 0.9334 0.3775 0.9334 0.6167 C0.9334 0.8560 0.6872 1.0000 0.6872 1.0000 C0.6872 1.0000 0.5696 0.8812 0.5407 0.7306 C0.5118 0.5801 0.5834 0.4129 0.5834 0.4129 C0.5834 0.4129 0.6615 0.3859 0.6984 0.3596 C0.7352 0.3333 0.7910 0.2646 0.7910 0.2646 Z M0.2090 0.2646 C0.2090 0.2646 0.2648 0.3333 0.3016 0.3596 C0.3385 0.3859 0.4166 0.4129 0.4166 0.4129 C0.4166 0.4129 0.4882 0.5801 0.4593 0.7306 C0.4304 0.8812 0.3128 1.0000 0.3128 1.0000 C0.3128 1.0000 0.0666 0.8560 0.0666 0.6167 C0.0666 0.3775 0.2090 0.2646 0.2090 0.2646 Z M0.2732 0.2225 C0.2732 0.2225 0.3080 0.2003 0.3595 0.1813 L0.2776 0.0836 C0.2611 0.0640 0.2637 0.0347 0.2833 0.0182 C0.3029 0.0017 0.3322 0.0043 0.3487 0.0239 L0.4535 0.1488 C0.4556 0.1513 0.4574 0.1540 0.4589 0.1567 C0.4712 0.1553 0.4837 0.1545 0.4964 0.1545 C0.5142 0.1545 0.5320 0.1558 0.5493 0.1581 C0.5502 0.1565 0.5512 0.1549 0.5523 0.1534 L0.6458 0.0198 C0.6605 -0.0012 0.6894 -0.0063 0.7104 0.0084 C0.7314 0.0231 0.7365 0.0521 0.7218 0.0731 L0.6466 0.1805 C0.6955 0.1961 0.7288 0.2130 0.7288 0.2130 C0.7288 0.2130 0.6474 0.3530 0.5093 0.3530 C0.3713 0.3530 0.2732 0.2225 0.2732 0.2225 Z",
        "dark" to "M0.3649 1.0000 C0.2820 1.0000 0.2039 0.9798 0.1351 0.9442 C0.3399 0.9361 0.5038 0.7403 0.5038 0.5000 C0.5038 0.2597 0.3399 0.0639 0.1351 0.0558 C0.2039 0.0202 0.2820 0.0000 0.3649 0.0000 C0.6410 0.0000 0.8649 0.2239 0.8649 0.5000 C0.8649 0.7761 0.6410 1.0000 0.3649 1.0000 Z",
        "dragon" to "M0.5287 1.0000 C0.3443 1.0000 0.1884 0.8804 0.1376 0.7162 C0.1364 0.7109 0.1353 0.7056 0.1347 0.7006 C0.1294 0.6622 0.1294 0.6356 0.1425 0.6404 C0.1497 0.6430 0.1641 0.6907 0.1858 0.7299 C0.2032 0.7616 0.2290 0.7867 0.2319 0.7851 C0.2341 0.7840 0.2281 0.7747 0.2202 0.7626 C0.2152 0.7547 0.2093 0.7457 0.2043 0.7368 C0.1937 0.7178 0.1865 0.6981 0.1960 0.6956 C0.2040 0.6935 0.2182 0.7111 0.2352 0.7323 C0.2429 0.7419 0.2513 0.7523 0.2599 0.7619 C0.2823 0.7868 0.3088 0.8047 0.3126 0.8028 C0.3158 0.8012 0.3095 0.7918 0.3017 0.7801 C0.2978 0.7744 0.2936 0.7681 0.2900 0.7619 L0.2893 0.7609 C0.2807 0.7463 0.2737 0.7343 0.2809 0.7299 C0.2901 0.7244 0.3095 0.7429 0.3258 0.7584 C0.3377 0.7697 0.3479 0.7795 0.3511 0.7768 C0.3541 0.7743 0.3521 0.7681 0.3500 0.7615 C0.3470 0.7517 0.3436 0.7410 0.3552 0.7394 C0.3592 0.7389 0.3656 0.7424 0.3753 0.7477 C0.3816 0.7512 0.3892 0.7554 0.3985 0.7598 C0.4269 0.7809 0.4622 0.7933 0.5005 0.7933 C0.5939 0.7933 0.6696 0.7193 0.6696 0.6280 C0.6696 0.5593 0.6267 0.5003 0.5657 0.4754 C0.5610 0.4850 0.5553 0.4937 0.5485 0.4978 C0.5286 0.5100 0.5316 0.5062 0.4991 0.5128 C0.4666 0.5193 0.1034 0.6027 0.1034 0.6027 C0.1034 0.6027 0.0764 0.6053 0.0652 0.5938 C0.0540 0.5824 0.0855 0.5260 0.0855 0.5260 C0.0855 0.5260 0.1830 0.3500 0.2102 0.3235 C0.2218 0.3123 0.3157 0.2499 0.4123 0.1657 C0.4437 0.1384 0.4991 0.0870 0.5321 0.0459 C0.5486 0.0253 0.5549 0.0000 0.5795 0.0000 C0.6127 0.0000 0.6084 0.0386 0.6061 0.0594 C0.6059 0.0608 0.6057 0.0622 0.6056 0.0635 C0.6036 0.0827 0.5665 0.1726 0.5665 0.1726 C0.5665 0.1726 0.5613 0.1922 0.5610 0.2021 C0.7716 0.2183 0.9372 0.3904 0.9372 0.6005 C0.9372 0.8211 0.7543 1.0000 0.5287 1.0000 Z M0.2399 0.4535 C0.2399 0.4535 0.3000 0.4572 0.3331 0.4258 C0.3662 0.3943 0.3586 0.3407 0.3586 0.3407 C0.3586 0.3407 0.3112 0.3722 0.2917 0.3907 C0.2722 0.4093 0.2399 0.4535 0.2399 0.4535 Z",
        "electric" to "M0.2976 0.0000 L0.6506 0.0000 L0.8125 0.5229 L0.5769 0.5229 L0.7125 1.0000 L0.1875 0.3019 L0.4020 0.3019 Z",
        "fairy" to "M0.3612 0.7462 L0.2001 0.7929 L0.2468 0.6350 L0.0000 0.5000 L0.2489 0.3639 L0.2001 0.1991 L0.3649 0.2469 L0.5000 0.0000 L0.6351 0.2469 L0.7999 0.1991 L0.7511 0.3639 L1.0000 0.5000 L0.7532 0.6350 L0.7999 0.7929 L0.6388 0.7462 L0.5000 1.0000 Z M0.4388 0.5638 L0.5013 0.6781 L0.5638 0.5638 L0.6781 0.5013 L0.5638 0.4388 L0.5013 0.3245 L0.4388 0.4388 L0.3245 0.5013 Z",
        "fighting" to "M0.5000 1.0000 C0.2423 1.0000 0.0333 0.8097 0.0333 0.5750 C0.0333 0.4617 0.0820 0.3588 0.1614 0.2826 C0.1612 0.3930 0.1630 0.5072 0.1716 0.5053 C0.1947 0.5000 0.1767 0.1579 0.1725 0.0831 C0.1846 0.0354 0.2278 0.0000 0.2794 0.0000 C0.3182 0.0000 0.3524 0.0201 0.3720 0.0504 C0.3750 0.0501 0.3781 0.0500 0.3812 0.0500 C0.3884 0.0500 0.3954 0.0507 0.4021 0.0520 C0.4223 0.0303 0.4511 0.0167 0.4830 0.0167 C0.5285 0.0167 0.5675 0.0441 0.5844 0.0833 L0.5848 0.0833 C0.5927 0.0833 0.6003 0.0842 0.6077 0.0857 C0.6254 0.0737 0.6467 0.0667 0.6697 0.0667 C0.7174 0.0667 0.7580 0.0969 0.7734 0.1393 C0.7818 0.1421 0.7897 0.1460 0.7970 0.1507 C0.8141 0.1397 0.8345 0.1333 0.8564 0.1333 C0.9173 0.1333 0.9667 0.1827 0.9667 0.2436 L0.9667 0.6051 C0.9667 0.6168 0.9648 0.6281 0.9615 0.6387 C0.9277 0.8432 0.7339 1.0000 0.5000 1.0000 Z",
        "fire" to "M0.6767 0.6342 C0.6767 0.6342 0.6593 0.7099 0.6321 0.7378 C0.6089 0.7617 0.5805 0.7782 0.5398 0.7826 C0.5731 0.7664 0.5960 0.7327 0.5960 0.6937 C0.5960 0.6389 0.5509 0.5945 0.4952 0.5945 C0.4395 0.5945 0.3944 0.6389 0.3944 0.6937 C0.3944 0.7086 0.3977 0.7228 0.4038 0.7355 C0.3689 0.7078 0.3635 0.6633 0.3635 0.6633 C0.3635 0.6633 0.3246 0.8247 0.4317 0.9007 C0.5389 0.9766 0.7488 0.9114 0.7488 0.9114 C0.7488 0.9114 0.4484 1.1227 0.2258 0.8927 C0.0340 0.6945 0.1757 0.4336 0.1757 0.4336 C0.1757 0.4336 0.1696 0.4578 0.1696 0.4859 C0.1696 0.5140 0.1849 0.5354 0.1849 0.5354 C0.1849 0.5354 0.2303 0.4396 0.2657 0.4006 C0.3249 0.3354 0.4107 0.2920 0.4444 0.2543 C0.5250 0.1642 0.4756 0.0000 0.4756 0.0000 C0.4756 0.0000 0.5664 0.0801 0.5918 0.1836 C0.6015 0.2230 0.5953 0.2679 0.5897 0.3080 C0.5807 0.3732 0.5734 0.4258 0.6386 0.4224 C0.7440 0.4169 0.6524 0.2543 0.6524 0.2543 C0.6524 0.2543 0.8916 0.3800 0.8737 0.5999 C0.8558 0.8197 0.6123 0.8697 0.6123 0.8697 C0.6123 0.8697 0.6760 0.8174 0.6883 0.7723 C0.7007 0.7271 0.6767 0.6342 0.6767 0.6342 Z",
        "flying" to "M0.3490 0.9333 C0.1563 0.9333 0.0000 0.7923 0.0000 0.6184 C0.0000 0.4445 0.1571 0.3106 0.3490 0.2955 C0.4762 0.2856 0.6526 0.2396 0.8524 0.1519 C0.9008 0.1307 1.0000 0.0667 1.0000 0.0667 C1.0000 0.0667 0.9834 0.1923 0.8828 0.2629 C0.8214 0.3060 0.7683 0.3448 0.7071 0.3744 C0.5893 0.4315 0.4782 0.4621 0.4782 0.4751 C0.4782 0.4812 0.6044 0.4676 0.7428 0.4226 C0.8011 0.4036 0.8976 0.3462 0.8976 0.3462 C0.8976 0.3462 0.8738 0.4383 0.7860 0.4918 C0.5994 0.6055 0.4651 0.6310 0.4651 0.6361 C0.4651 0.6384 0.5460 0.6408 0.6378 0.6184 C0.6834 0.6073 0.7736 0.5635 0.7736 0.5635 C0.7736 0.5635 0.7489 0.6298 0.6954 0.6611 C0.6023 0.7156 0.4745 0.7623 0.4715 0.7710 C0.4662 0.7866 0.5957 0.7550 0.6496 0.7419 C0.6639 0.7384 0.6729 0.7362 0.6727 0.7365 C0.6210 0.8519 0.4955 0.9333 0.3490 0.9333 Z",
        "ghost" to "M0.4920 0.9965 C0.2183 0.9605 0.0000 0.7604 0.0000 0.4898 C0.0000 0.2193 0.2239 0.0000 0.5000 0.0000 C0.7761 0.0000 1.0000 0.2193 1.0000 0.4898 C1.0000 0.6157 0.9516 0.7304 0.8720 0.8172 C0.8504 0.8407 0.8800 0.8572 0.9102 0.8740 C0.9397 0.8905 0.9697 0.9072 0.9523 0.9311 C0.9331 0.9574 0.8289 0.9910 0.7206 0.9965 C0.6304 1.0012 0.5271 1.0012 0.4920 0.9965 Z M0.3516 0.5052 C0.3947 0.5052 0.4297 0.4709 0.4297 0.4286 L0.3814 0.4286 C0.3442 0.4286 0.3139 0.3991 0.3125 0.3623 C0.2892 0.3755 0.2734 0.4003 0.2734 0.4286 C0.2734 0.4709 0.3084 0.5052 0.3516 0.5052 Z M0.6328 0.5052 C0.6760 0.5052 0.7109 0.4709 0.7109 0.4286 C0.7109 0.4003 0.6952 0.3755 0.6718 0.3623 C0.6705 0.3991 0.6402 0.4286 0.6030 0.4286 L0.5547 0.4286 C0.5547 0.4709 0.5897 0.5052 0.6328 0.5052 Z",
        "grass" to "M0.1754 0.8621 C-0.0085 0.6782 -0.0085 0.3801 0.1754 0.1962 C0.3593 0.0123 0.9452 0.0000 0.9452 0.0000 C0.9452 0.0000 1.0252 0.6782 0.8413 0.8621 C0.6780 1.0254 0.4246 1.0437 0.2411 0.9169 L0.3889 0.7355 L0.6253 0.6845 L0.4323 0.6652 L0.5549 0.5403 L0.6945 0.5098 L0.5841 0.4771 L0.6945 0.2780 L0.5375 0.4541 L0.4769 0.3685 L0.4983 0.5098 L0.3889 0.6330 L0.3382 0.4771 L0.3382 0.6845 L0.1860 0.8723 C0.1824 0.8690 0.1789 0.8656 0.1754 0.8621 Z",
        "ground" to "M0.2198 0.8596 L0.4753 0.1376 L0.7483 0.1376 L1.0000 0.8596 Z M0.0000 0.8624 L0.1903 0.3542 L0.3563 0.3542 L0.1723 0.8624 Z",
        "ice" to "M0.7644 0.9345 L0.5161 0.8115 L0.5224 0.5434 L0.7569 0.6596 Z M0.2453 0.9370 L0.2422 0.6598 L0.4839 0.5438 L0.4869 0.8055 Z M0.7577 0.0642 L0.7608 0.3413 L0.5191 0.4573 L0.5161 0.1957 Z M0.2367 0.0630 L0.4851 0.1860 L0.4788 0.4541 L0.2443 0.3379 Z M1.0000 0.5009 L0.7607 0.6377 L0.5213 0.5006 L0.7606 0.3749 Z M0.4787 0.5009 L0.2394 0.6377 L0.0000 0.5006 L0.2393 0.3749 Z",
        "normal" to "M0.5000 1.0000 C0.2239 1.0000 0.0000 0.7761 0.0000 0.5000 C0.0000 0.2239 0.2239 0.0000 0.5000 0.0000 C0.7761 0.0000 1.0000 0.2239 1.0000 0.5000 C1.0000 0.7761 0.7761 1.0000 0.5000 1.0000 Z M0.5000 0.7857 C0.6578 0.7857 0.7857 0.6578 0.7857 0.5000 C0.7857 0.3422 0.6578 0.2143 0.5000 0.2143 C0.3422 0.2143 0.2143 0.3422 0.2143 0.5000 C0.2143 0.6578 0.3422 0.7857 0.5000 0.7857 Z",
        "poison" to "M0.5000 1.0000 C0.4528 1.0000 0.4114 0.9666 0.3882 0.9165 C0.3649 0.9666 0.3235 1.0000 0.2763 1.0000 C0.2036 1.0000 0.1447 0.9210 0.1447 0.8235 C0.1447 0.8009 0.1479 0.7794 0.1536 0.7596 C0.0589 0.6793 0.0000 0.5664 0.0000 0.4413 C0.0000 0.1976 0.2239 0.0000 0.5000 0.0000 C0.7761 0.0000 1.0000 0.1976 1.0000 0.4413 C1.0000 0.5710 0.9366 0.6877 0.8356 0.7685 C0.8398 0.7858 0.8421 0.8043 0.8421 0.8235 C0.8421 0.9210 0.7832 1.0000 0.7105 1.0000 C0.6675 1.0000 0.6293 0.9723 0.6053 0.9294 C0.5813 0.9723 0.5430 1.0000 0.5000 1.0000 Z M0.4934 0.6741 C0.6569 0.6741 0.7895 0.5738 0.7895 0.4501 C0.7895 0.3263 0.6569 0.2260 0.4934 0.2260 C0.3299 0.2260 0.1974 0.3263 0.1974 0.4501 C0.1974 0.5738 0.3299 0.6741 0.4934 0.6741 Z",
        "psychic" to "M0.8911 0.8305 C0.8911 0.8305 0.9221 0.8032 0.9344 0.8251 C0.9468 0.8471 0.9153 0.8752 0.9153 0.8752 C0.9153 0.8752 0.7750 1.0077 0.5463 0.9997 C0.3175 0.9916 0.0469 0.8364 0.0362 0.5512 C0.0254 0.2661 0.1939 0.0288 0.4653 0.0028 C0.7367 -0.0232 0.9643 0.1347 0.9643 0.3976 C0.9643 0.6604 0.8217 0.7641 0.6785 0.7957 C0.5353 0.8274 0.3532 0.7394 0.3279 0.5873 C0.3026 0.4353 0.3600 0.2931 0.5008 0.2753 C0.6416 0.2576 0.7218 0.3454 0.7367 0.4281 C0.7516 0.5107 0.7004 0.5942 0.5924 0.5961 C0.4844 0.5981 0.4712 0.4861 0.4712 0.4861 C0.4712 0.4861 0.4780 0.4281 0.5140 0.4281 C0.5375 0.4281 0.5364 0.4495 0.5354 0.4681 C0.5349 0.4781 0.5345 0.4872 0.5378 0.4919 C0.5474 0.5052 0.5499 0.5179 0.5751 0.5179 C0.6002 0.5179 0.6304 0.5040 0.6304 0.4651 C0.6304 0.4263 0.6122 0.3810 0.5593 0.3810 C0.5063 0.3810 0.4482 0.4063 0.4482 0.4781 C0.4482 0.5499 0.4812 0.6279 0.5924 0.6279 C0.7036 0.6279 0.7750 0.5396 0.7750 0.4385 C0.7750 0.3375 0.6877 0.2070 0.5539 0.2070 C0.4200 0.2070 0.2221 0.2679 0.2221 0.5354 C0.2221 0.6482 0.3236 0.8581 0.5140 0.8898 C0.7650 0.9317 0.8911 0.8305 0.8911 0.8305 Z",
        "rock" to "M0.0000 0.7253 L0.0000 0.5023 L0.3261 0.1089 L0.7583 0.1089 L0.7059 0.4601 L0.2184 0.7967 Z M0.3091 0.8148 L0.7247 0.5304 L0.8314 0.6892 L0.5474 0.8929 Z M0.7720 0.4788 L0.8357 0.1071 L0.8564 0.1071 L1.0000 0.5617 L0.8938 0.6447 Z",
        "steel" to "M0.0000 0.5002 L0.2518 0.0700 L0.7509 0.0700 L1.0000 0.5002 L0.7509 0.9300 L0.2518 0.9300 Z M0.5001 0.7315 C0.6280 0.7315 0.7316 0.6279 0.7316 0.5000 C0.7316 0.3721 0.6280 0.2685 0.5001 0.2685 C0.3722 0.2685 0.2685 0.3721 0.2685 0.5000 C0.2685 0.6279 0.3722 0.7315 0.5001 0.7315 Z",
        "water" to "M0.5000 1.0000 C0.3210 1.0000 0.1758 0.8554 0.1758 0.6770 C0.1758 0.4987 0.5000 0.0000 0.5000 0.0000 C0.5000 0.0000 0.8242 0.4987 0.8242 0.6770 C0.8242 0.8554 0.6790 1.0000 0.5000 1.0000 Z M0.3096 0.6782 C0.3096 0.6782 0.2815 0.8605 0.4460 0.8965 C0.6105 0.9325 0.7043 0.8072 0.7043 0.8072 C0.7043 0.8072 0.5725 0.8595 0.4635 0.8239 C0.3545 0.7882 0.3096 0.6782 0.3096 0.6782 Z",
    )

    private fun fromData(d: String) = Glyph { p ->
        val t = d.split(' ')
        var i = 0
        fun f() = t[i++].toFloat()
        while (i < t.size) {
            val tok = t[i]
            when {
                tok.startsWith("M") -> { i++; val x = tok.substring(1).toFloat(); p.moveTo(x, f()) }
                tok.startsWith("L") -> { i++; val x = tok.substring(1).toFloat(); p.lineTo(x, f()) }
                tok.startsWith("C") -> { i++; val x1 = tok.substring(1).toFloat(); val y1 = f(); val x2 = f(); val y2 = f(); val x = f(); val y = f(); p.cubicTo(x1, y1, x2, y2, x, y) }
                tok == "Z" -> { i++; p.close() }
                else -> i++
            }
        }
    }

    private val packGlyphs: Map<String, Glyph> by lazy { pack.mapValues { fromData(it.value) } }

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
        packGlyphs[t]?.let { return it }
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
