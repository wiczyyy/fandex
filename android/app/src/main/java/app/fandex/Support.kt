package app.fandex

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

// "Made by Wiczy": who makes FanDex and where to find or support them.
// Opened from the library (heart button or the logo) and the game menu.
object Support {
    const val DISCORD = "https://discord.gg/pKJjTNTxz"
    const val KOFI = "https://ko-fi.com/wiczyy"
    const val PATREON = "https://www.patreon.com/c/FanDex"
    const val GITHUB = "https://github.com/wiczyyy/fandex"

    // Patreon is kept here but hidden for now: flip this when it is time to show it.
    private const val SHOW_PATREON = false

    fun show(act: Activity, onClose: (() -> Unit)? = null) {
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun round(fill: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
            cornerRadius = dp(r).toFloat(); setColor(fill); if (stroke != null) setStroke(dp(1), stroke)
        }
        val soft = Color.rgb(0xA5, 0x9F, 0xB3)
        val red = Color.rgb(0xC8, 0x24, 0x3A)
        val dlg = Dialog(act)
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.argb(225, 0x16, 0x12, 0x1C), 18, Color.argb(40, 255, 255, 255))
            setPadding(dp(16), dp(16), dp(16), dp(14))
        }
        val top = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(android.widget.ImageView(act).apply { setImageResource(R.drawable.fandex_logo) }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) })
        val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        words.addView(TextView(act).apply { text = "Made by Wiczy"; textSize = 17f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
        val ver = runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull()
        if (ver != null) words.addView(TextView(act).apply { text = "FanDex $ver"; textSize = 11.5f; setTextColor(soft) })
        words.addView(TextView(act).apply {
            text = "Built by one fan, for every fan game player. Come hang out or help keep it going."
            textSize = 12.5f; setTextColor(soft); setPadding(0, dp(2), 0, 0)
        })
        top.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(top)
        val grid = GridLayout(act).apply { columnCount = 2; setPadding(0, dp(12), 0, 0) }
        fun button(label: String, fill: GradientDrawable, url: String, wide: Boolean = false) {
            val b = TextView(act).apply {
                text = label; textSize = 14f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER; setPadding(0, dp(13), 0, dp(13)); background = fill
                foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), null, round(Color.WHITE, 12))
                setOnClickListener { runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
            }
            grid.addView(b, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, if (wide) 2 else 1, 1f)).apply {
                width = 0; setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        button("Discord", round(Color.rgb(0x58, 0x65, 0xF2), 12), DISCORD)
        button("Ko-fi", round(red, 12), KOFI)
        if (SHOW_PATREON) button("Patreon", round(Color.rgb(0x3B, 0x18, 0x20), 12, red), PATREON)
        // With Patreon hidden, GitHub takes the whole last row instead of sitting alone.
        button("GitHub", round(Color.argb(22, 255, 255, 255), 12, Color.argb(36, 255, 255, 255)), GITHUB, wide = !SHOW_PATREON)
        card.addView(grid)
        card.addView(TextView(act).apply {
            text = "How FanDex works  →"; textSize = 13.5f; setTextColor(Color.rgb(0x7E, 0xE6, 0xD2)); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(2))
            setOnClickListener { dlg.dismiss(); Welcome.show(act) }
        })
        card.addView(TextView(act).apply {
            text = "FanDex is a fan project, not affiliated with Nintendo, Game Freak or The Pokémon Company."
            textSize = 11f; setTextColor(soft); gravity = Gravity.CENTER; setPadding(dp(4), dp(10), dp(4), 0)
        })
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setContentView(card)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf((act.resources.displayMetrics.widthPixels * 0.92f).toInt(), dp(440)), WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.4f)
        }
        dlg.setOnDismissListener { onClose?.invoke() }
        dlg.show()
    }
}
