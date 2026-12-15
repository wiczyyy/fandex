package app.fandex

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// The first-run welcome for people who tap "I'm new": the two Android
// switches FanDex needs, each with a button that opens the right setting and a
// tick once it's on, then three short cards on how FanDex works. It can be
// opened again from the About screen.
object Welcome {
    private var dlg: Dialog? = null
    private var refreshNow: (() -> Unit)? = null

    private fun canReadGames() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    // Called from MainActivity.onResume: the user may have just come back from
    // a settings screen with a switch turned on.
    fun refresh() { refreshNow?.invoke() }

    fun show(act: Activity, startAtTutorial: Boolean = false) {
        dlg?.dismiss()
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun round(fill: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
            cornerRadius = dp(r).toFloat(); setColor(fill); if (stroke != null) setStroke(dp(1), stroke)
        }
        val soft = Color.rgb(0xA5, 0x9F, 0xB3)
        val red = Color.rgb(0xC8, 0x24, 0x3A)
        val teal = Color.rgb(0x3F, 0xC8, 0xA8)
        val line = Color.argb(40, 255, 255, 255)
        val dialog = Dialog(act)
        dlg = dialog
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = TypeMarks.withMark(round(Color.argb(235, 0x16, 0x12, 0x1C), 18, line), null, 0, dp(18).toFloat())
            setPadding(dp(18), dp(18), dp(18), dp(14))
        }
        val scroll = ScrollView(act).apply { addView(card) }
        fun title(t: String) = TextView(act).apply { text = t; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        fun body(t: String, size: Float = 13.5f) = TextView(act).apply { text = t; textSize = size; setTextColor(soft); setLineSpacing(0f, 1.1f) }
        fun bigButton(label: String, onTap: () -> Unit) = TextView(act).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14))
            background = TypeMarks.withMark(round(Color.rgb(0x8E, 0x1E, 0x33), 26, Color.rgb(0xE0, 0x4A, 0x5E)), null, 0, dp(26).toFloat())
            setOnClickListener { onTap() }
        }
        fun link(label: String, onTap: () -> Unit) = TextView(act).apply {
            text = label; textSize = 13f; setTextColor(soft); gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4))
            setOnClickListener { onTap() }
        }

        fun showTutorial() {
            refreshNow = null
            card.removeAllViews()
            card.addView(title("How FanDex works"))
            card.addView(body("Three steps from download to playing.").apply { setPadding(0, dp(4), 0, dp(14)) })
            val steps = listOf(
                "Find a game" to "Open Browse. Every game shows where to download it from its maker, and whether it's tested in FanDex.",
                "Add it" to "Back in My games, tap the red folder (a game folder) or the zip button (.zip, .rar or .7z). Downloads are picked up automatically.",
                "Play" to "Tap Play. The companion shows your party, map and what characters said. The ☰ button opens the menu: button look, reports and more. Your saves are backed up each time you play (game options › Save backups)."
            )
            steps.forEachIndexed { i, (h, t) ->
                val row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = TypeMarks.withMark(round(Color.argb(30, 255, 255, 255), 16, line), null, 0, dp(16).toFloat())
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                }
                row.addView(TextView(act).apply {
                    text = "${i + 1}"; textSize = 18f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(0x8E, 0x1E, 0x33)); setStroke(dp(2), Color.rgb(0xE0, 0x4A, 0x5E)) }
                }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(14) })
                val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                words.addView(TextView(act).apply { text = h; textSize = 17f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
                words.addView(body(t).apply { setPadding(0, dp(4), 0, 0) })
                row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
            card.addView(bigButton("Let's play") { dialog.dismiss() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            card.addView(body("You can open this again any time from the ♥ About screen.", 12f).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) })
            scroll.scrollTo(0, 0)
        }

        fun showChecklist() {
            card.removeAllViews()
            card.addView(title("Welcome to FanDex"))
            card.addView(body("Two quick switches and you're ready to play. Each one opens the right Android setting; come back here when it's on.").apply { setPadding(0, dp(6), 0, dp(14)) })
            data class Item(val head: String, val text: String, val done: () -> Boolean, val open: () -> Unit)
            val items = listOf(
                Item("Let FanDex read your games", "So it can open games from their folders and keep backups of your saves.", ::canReadGames) {
                    runCatching {
                        act.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${act.packageName}")))
                    }.onFailure { runCatching { act.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                },
                Item("Let FanDex update itself", "So new versions install with one tap. Android calls this \"Install unknown apps\".", { Updater.canInstall(act) }) {
                    Updater.askToAllowInstalls(act)
                }
            )
            val rows = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            card.addView(rows)
            val count = TextView(act).apply { textSize = 14f; setTextColor(teal); typeface = Typeface.DEFAULT_BOLD; setPadding(dp(2), dp(4), 0, dp(12)) }
            card.addView(count)
            fun fill() {
                rows.removeAllViews()
                var done = 0
                for (it in items) {
                    val on = runCatching { it.done() }.getOrDefault(false)
                    if (on) done++
                    val row = LinearLayout(act).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        background = TypeMarks.withMark(round(Color.argb(30, 255, 255, 255), 16, if (on) teal else line), null, 0, dp(16).toFloat())
                        setPadding(dp(14), dp(14), dp(12), dp(14))
                    }
                    row.addView(TextView(act).apply {
                        text = if (on) "✓" else ""; textSize = 17f; setTextColor(Color.rgb(0x10, 0x1A, 0x18)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            if (on) setColor(teal) else { setColor(Color.TRANSPARENT); setStroke(dp(2), soft) }
                        }
                    }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(12) })
                    val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                    words.addView(TextView(act).apply { text = it.head; textSize = 16f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
                    words.addView(body(it.text, 12.5f).apply { setPadding(0, dp(3), 0, 0) })
                    row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                    if (on) {
                        row.addView(TextView(act).apply { text = "✓ On"; textSize = 14f; setTextColor(teal); typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8), 0, dp(4), 0) })
                    } else {
                        row.addView(TextView(act).apply {
                            text = "Allow"; textSize = 14f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                            setPadding(dp(16), dp(9), dp(16), dp(9))
                            background = TypeMarks.withMark(round(Color.rgb(0x8E, 0x1E, 0x33), 20, Color.rgb(0xE0, 0x4A, 0x5E)), null, 0, dp(20).toFloat())
                            setOnClickListener { _ -> it.open() }
                        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                    }
                    rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                }
                count.text = if (done == items.size) "All set!" else "$done of ${items.size} done"
            }
            fill()
            refreshNow = { fill() }
            card.addView(bigButton("Next: how FanDex works  →") { showTutorial() })
            card.addView(link("Skip for now") { dialog.dismiss() })
        }

        if (startAtTutorial) showTutorial() else showChecklist()
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf((act.resources.displayMetrics.widthPixels * 0.94f).toInt(), dp(480)), WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.55f)
        }
        dialog.setOnDismissListener { if (dlg === dialog) { dlg = null; refreshNow = null } }
        dialog.show()
    }
}
