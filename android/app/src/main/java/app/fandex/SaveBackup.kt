package app.fandex

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// A copy of a game's saves every time it opens, so a crash, a bad update or a
// wrong button can't cost a playthrough. Kept in the app's own storage:
// backups/<game id>/<date-time>/ (the last few only).
object SaveBackup {
    private const val KEEP = 5
    private const val MAX_FILE = 32L shl 20 // saves are small; skip anything huge

    fun dir(ctx: Context, game: Game) = File(ctx.filesDir, "backups/${game.id}")

    private fun saveFiles(root: File): List<File> =
        root.walkTopDown()
            .onEnter { it.name != "fandex-companion" }
            .filter { it.isFile && it.name != ".newest" && it.length() in 1..MAX_FILE }
            .toList()

    // Returns a short note for the log.
    fun run(ctx: Context, game: Game): String = runCatching {
        val src = Setup.savesDir(ctx, game)
        val files = saveFiles(src)
        if (files.isEmpty()) return@runCatching "no saves yet"
        val base = dir(ctx, game).apply { mkdirs() }
        // Nothing changed since the last backup: don't make another.
        val stamp = files.sumOf { it.length() } to files.maxOf { it.lastModified() }
        val last = base.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
        if (last != null) {
            val lf = saveFiles(last)
            if (lf.size == files.size && lf.sumOf { it.length() } == stamp.first &&
                File(last, ".newest").takeIf { it.isFile }?.readText()?.trim() == stamp.second.toString()
            ) return@runCatching "unchanged since ${last.name}"
        }
        val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(base, name)
        for (f in files) {
            val to = File(out, f.relativeTo(src).path)
            to.parentFile?.mkdirs()
            f.copyTo(to, overwrite = true)
            to.setLastModified(f.lastModified())
        }
        File(out, ".newest").writeText(stamp.second.toString())
        // Keep the last few.
        base.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.deleteRecursively() }
        "saved ${files.size} files as $name"
    }.getOrElse { "failed: $it" }

    // The backups, newest first: (folder, when, how many files).
    fun list(ctx: Context, game: Game): List<File> =
        dir(ctx, game).listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name } ?: emptyList()

    // Put a backup's files back (the current saves are backed up first).
    fun restore(ctx: Context, game: Game, backup: File): Boolean = runCatching {
        run(ctx, game)
        val dest = Setup.savesDir(ctx, game)
        for (f in saveFiles(backup)) {
            val to = File(dest, f.relativeTo(backup).path)
            to.parentFile?.mkdirs()
            f.copyTo(to, overwrite = true)
        }
        true
    }.getOrDefault(false)
}
