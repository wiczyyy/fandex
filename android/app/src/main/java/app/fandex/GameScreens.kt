package app.fandex

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

// The questions FanDex asks when a zip is a game you already have.
object UpdateScreen {
    private fun played(act: Activity, g: Game) =
        if (g.played > 0) "last played " + android.text.format.DateFormat.getMediumDateFormat(act).format(g.played) else "not played yet"

    private fun promise(g: Game) = "Your saves are backed up first, and your saves and settings stay as they are." +
        if (!g.copied) "\n\nThis changes the game's own folder on your device: ${File(g.dir).name}" else ""

    // One game with the same title, or several (each gets its own button).
    fun ask(act: Activity, same: List<Game>, update: (Game) -> Unit, separate: () -> Unit, cancel: () -> Unit) {
        val k = SaveTransfer.Kit(act)
        var picked = false
        fun pick(f: () -> Unit) { picked = true; k.dialog.dismiss(); f() }
        k.dialog.setOnDismissListener { if (!picked) cancel() }
        val one = same.singleOrNull()
        k.card.addView(k.title(if (one != null) "Update ${one.title}?" else "Update which one?"))
        k.card.addView(k.body(if (one != null) "You already have this game (${played(act, one)}). ${promise(one)}"
            else "You have this game ${same.size} times. Your saves are backed up first, and saves and settings stay as they are.", 14.5f).apply { setPadding(0, k.dp(6), 0, k.dp(16)) })
        for (g in same) {
            k.card.addView(k.button(if (one != null) "Update" else "Update ${g.title}\n${played(act, g)}", true) { pick { update(g) } })
            k.card.addView(k.gap(8))
        }
        k.card.addView(k.button("Add as separate game", false) { pick(separate) })
        k.card.addView(cancelText(act, k, "Cancel"))
        k.show()
    }

    // "Update from a zip" with a zip that says it is a different game.
    fun askOther(act: Activity, g: Game, zipTitle: String, update: () -> Unit, cancel: () -> Unit) {
        val k = SaveTransfer.Kit(act)
        var picked = false
        k.dialog.setOnDismissListener { if (!picked) cancel() }
        k.card.addView(k.title("Is this the right zip?"))
        k.card.addView(k.body("This zip is \"$zipTitle\", not \"${g.title}\". If the game only changed its name, go ahead. If it's a different game, updating would break ${g.title}.", 14.5f).apply { setPadding(0, k.dp(6), 0, k.dp(16)) })
        k.card.addView(k.button("Cancel", true) { k.dialog.dismiss() })
        k.card.addView(k.gap(8))
        k.card.addView(k.button("Update anyway", false) { picked = true; k.dialog.dismiss(); update() })
        k.show()
    }

    fun cancelText(act: Activity, k: SaveTransfer.Kit, label: String) = TextView(act).apply {
        text = label; textSize = 14f; setTextColor(k.soft); gravity = Gravity.CENTER; setPadding(0, k.dp(14), 0, k.dp(4))
        setOnClickListener { k.dialog.dismiss() }
    }
}

// "Bring back old saves": removing a game leaves its save folder behind. This
// lists those folders and copies one into a game.
object OldSavesScreen {
    private fun roots(ctx: Context) = listOf(
        File(ctx.filesDir, "saves") to true,
        File(ctx.filesDir, "backups") to true,
        File(Backup.root, "saves") to false, // these copies don't keep their dates
    )

    fun find(ctx: Context): List<GameFiles.Old> =
        GameFiles.oldSaves(roots(ctx), Library.load(ctx).map { it.id }.toSet())

    private fun date(ctx: Context, t: Long) = android.text.format.DateFormat.getMediumDateFormat(ctx).format(t)

    fun show(act: Activity, game: Game) {
        val k = SaveTransfer.Kit(act)
        k.card.addView(k.title("Bring back old saves"))
        k.card.addView(k.body("Looking…").apply { setPadding(0, k.dp(4), 0, k.dp(14)) })
        k.show()
        thread {
            val all = runCatching { find(act) }.getOrDefault(emptyList())
            val title = GameFiles.title(File(game.dir)) ?: game.title
            val (mine, rest) = all.partition { GameFiles.sameGame(it, title) || GameFiles.sameGame(it, game.title) }
            act.runOnUiThread { if (k.dialog.isShowing) list(act, k, game, title, mine, rest, false) }
        }
    }

    private fun list(act: Activity, k: SaveTransfer.Kit, game: Game, title: String, mine: List<GameFiles.Old>, rest: List<GameFiles.Old>, others: Boolean) {
        k.card.removeAllViews()
        k.card.addView(k.title("Bring back old saves"))
        k.card.addView(k.body(when {
            others -> "Saves from other games you removed. They only work in the game they came from."
            mine.isNotEmpty() -> "Saves from copies of ${game.title} you removed."
            else -> "There are no saves left from removed copies of ${game.title}."
        }).apply { setPadding(0, k.dp(4), 0, k.dp(14)) })
        for (o in if (others) rest else mine) {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = k.round(Color.rgb(0x1D, 0x1A, 0x24), 14, Color.argb(26, 255, 255, 255))
                setPadding(k.dp(14), k.dp(10), k.dp(10), k.dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = k.dp(8) }
            }
            val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            words.addView(TextView(act).apply { text = if (others) o.name else if (o.dated) "Last saved ${date(act, o.last)}" else "From FanDex's backup folder"; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
            val bits = listOfNotNull(if (others && o.dated) "last saved ${date(act, o.last)}" else null, o.added?.let { "game added ${date(act, it)}" },
                "${o.files.size} file${if (o.files.size == 1) "" else "s"}, ${maxOf(1, o.size / 1024)} KB")
            words.addView(TextView(act).apply { text = bits.joinToString(" · "); textSize = 12.5f; setTextColor(k.soft) })
            row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(k.button("Bring back", false) { confirm(act, k, game, title, o) { list(act, k, game, title, mine, rest, others) } }.apply {
                textSize = 13f; setPadding(k.dp(16), k.dp(8), k.dp(16), k.dp(8))
            })
            k.card.addView(row)
        }
        if (rest.isNotEmpty()) k.card.addView(k.button(if (others) "Back" else "Saves from other removed games (${rest.size})", false) { list(act, k, game, title, mine, rest, !others) }.apply { textSize = 13.5f })
        k.card.addView(UpdateScreen.cancelText(act, k, "Close"))
    }

    private fun confirm(act: Activity, k: SaveTransfer.Kit, game: Game, title: String, o: GameFiles.Old, back: () -> Unit) {
        k.card.removeAllViews()
        val saves = Setup.savesDir(act, game)
        val target = GameFiles.targetFolder(saves, title, o)
        if (target == null) {
            k.card.addView(k.title("Open the game once first"))
            k.card.addView(k.body("Start ${game.title}, wait for its title screen, then close it and come back here. FanDex then knows where this game keeps its saves.", 14.5f).apply { setPadding(0, k.dp(6), 0, k.dp(16)) })
            k.card.addView(k.button("OK", true, back))
            return
        }
        val now = GameFiles.titleFolders(saves).sumOf { GameFiles.saveFiles(it).size }
        k.card.addView(k.title("Bring back this save?"))
        k.card.addView(k.body((if (o.dated) "Last saved ${date(act, o.last)}" else "From FanDex's backup folder") + " · into ${game.title}").apply { setPadding(0, k.dp(4), 0, k.dp(14)) })
        k.card.addView(k.body(if (now > 0) "This replaces the save ${game.title} has now. FanDex copies that one first, so you can switch back in Save backups."
            else "${game.title} has no save yet, so nothing gets replaced.", 14.5f).apply { setTextColor(Color.rgb(0xE8, 0xE4, 0xEF)) })
        k.card.addView(k.gap(18))
        val done = k.body("", 14f, true).apply { visibility = View.GONE; setPadding(0, k.dp(14), 0, 0) }
        var busy = false
        val go = k.button("Bring back", true) {
            if (busy) return@button
            busy = true
            thread {
                // No copy of the current save, no restore.
                val note = SaveBackup.run(act, game)
                val ok = !note.startsWith("failed") && runCatching { GameFiles.bringBack(o, target) }.isSuccess
                android.util.Log.i("FanDex", "Old saves ${o.id} into ${game.id}: backup $note, " + if (ok) "brought back" else "not brought back")
                act.runOnUiThread {
                    done.visibility = View.VISIBLE
                    done.setTextColor(if (ok) k.teal else Color.rgb(0xFF, 0x8A, 0x9A))
                    done.text = if (ok) "✓ Your save is back. Tap Play to carry on." else "That didn't work. Your current save is unchanged or in Save backups, and the old one is still here."
                }
            }
        }
        k.card.addView(go)
        k.card.addView(done)
        k.card.addView(TextView(act).apply {
            text = "Back"; textSize = 14f; setTextColor(k.soft); gravity = Gravity.CENTER; setPadding(0, k.dp(14), 0, k.dp(4))
            setOnClickListener { back() }
        })
    }
}
