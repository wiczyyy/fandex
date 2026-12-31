package app.fandex

import java.io.File
import java.text.Normalizer
import java.util.zip.ZipFile

// Plain file work for adding, updating and restoring games (no Android in here,
// so it can be tested on its own: tests/GameFilesTest.kt).
object GameFiles {
    // ---- The game's title, from Game.ini ----

    private val TITLE = Regex("^\\s*Title\\s*=\\s*(.+?)\\s*$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))

    fun ini(dir: File): File? = dir.listFiles()?.firstOrNull { it.isFile && it.name.equals("Game.ini", true) }

    // Game.ini is UTF-8 in some games and the old Windows format in others.
    fun titleIn(bytes: ByteArray): String? {
        val text = runCatching {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse { String(bytes, charset("windows-1252")) }
        return TITLE.find(text.removePrefix("\uFEFF"))?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    }

    fun title(dir: File): String? = runCatching { ini(dir)?.readBytes()?.let { titleIn(it) } }.getOrNull()

    // "Pokémon Riviera" and "POKEMON  Riviera" are the same game.
    fun key(title: String?): String =
        Normalizer.normalize(title ?: "", Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // The title inside a .zip, without unpacking it. Null if it can't be told.
    fun titleInZip(path: String): String? = runCatching {
        ZipFile(path).use { z ->
            val e = z.entries().asSequence()
                .filter { !it.isDirectory && it.name.replace('\\', '/').substringAfterLast('/').equals("Game.ini", true) && it.size < 1 shl 16 }
                .minByOrNull { it.name.count { c -> c == '/' || c == '\\' } } ?: return@use null
            titleIn(z.getInputStream(e).use { it.readBytes() })
        }
    }.getOrNull()

    // ---- Putting a new version in place ----

    // A player's own saves lying in the game's folder: never overwritten.
    private val SAVE_FILE = Regex("^(game|save|file|auto|backup).*\\.(rxdata|rvdata2?|dat|sav)(\\.bak)?$", RegexOption.IGNORE_CASE)
    private val SAVE_DIRS = setOf("save", "saves", "savefiles", "save files")

    private class Step(val from: File, val to: File)

    // Where each new file goes. Folder and file names match whatever their
    // letter case, so "graphics" doesn't end up beside an old "Graphics".
    private fun plan(from: File, to: File, top: Boolean = true, out: MutableList<Step> = mutableListOf()): List<Step> {
        val have = to.listFiles()?.associateBy { it.name.lowercase() } ?: emptyMap()
        for (f in from.listFiles().orEmpty()) {
            val exact = File(to, f.name)
            val t = if (exact.exists()) exact else have[f.name.lowercase()] ?: exact
            if (f.isDirectory) {
                if (top && f.name.lowercase() in SAVE_DIRS && t.isDirectory) continue
                plan(f, t, false, out)
            } else if (!(top && t.isFile && SAVE_FILE.matches(f.name))) out += Step(f, t)
        }
        return out
    }

    // Moves the unpacked files over the old ones. Checks the space first, so a
    // full device is found out before anything changes. `started` is called
    // right before the first file is touched.
    fun merge(from: File, to: File, started: () -> Unit = {}) {
        val steps = plan(from, to)
        require(steps.isNotEmpty()) { "the new version is empty" }
        val probe = steps.first()
        probe.to.parentFile?.mkdirs()
        // Same storage: files are moved, which needs no extra room.
        val test = File(to, ".fandex-move").also { it.delete() }
        val mark = File(from, ".fandex-move").apply { writeText("x") }
        val canMove = mark.renameTo(test)
        test.delete(); mark.delete()
        if (!canMove) {
            val need = steps.sumOf { maxOf(0L, it.from.length() - it.to.length()) }
            require(to.usableSpace > need + (50L shl 20)) { "not enough free space: ${need / 1048576 + 50} MB needed" }
        }
        started()
        for (s in steps) {
            s.to.parentFile?.mkdirs()
            if (s.to.isDirectory) error("${s.to.name} is a folder in the old version")
            if (canMove && s.from.renameTo(s.to)) continue
            s.from.copyTo(s.to, overwrite = true)
        }
    }

    // ---- Extra files (a second part, a patch) ----

    private val GAME_FOLDERS = setOf("audio", "graphics", "data", "fonts", "plugins", "scripts", "pbs", "movies", "mods")
    private val AUDIO_FOLDERS = setOf("bgm", "bgs", "me", "se")

    // Which unpacked folder holds the extra files, and where in the game it
    // goes. Zips often wrap everything in a folder or two of their own.
    fun extrasRoot(unpacked: File, game: File): Pair<File, File>? {
        val gameFiles = game.listFiles().orEmpty().filter { it.isFile }.map { it.name.lowercase() }.toSet()
        var level = listOf(unpacked)
        repeat(4) {
            for (d in level) {
                val kids = d.listFiles().orEmpty()
                val dirs = kids.filter { it.isDirectory }.map { it.name.lowercase() }
                if (dirs.any { it in GAME_FOLDERS }) return d to game
                if (dirs.any { it in AUDIO_FOLDERS }) return d to (game.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("Audio", true) } ?: File(game, "Audio"))
                if (kids.any { it.isFile && it.name.lowercase() in gameFiles }) return d to game
            }
            level = level.flatMap { d -> d.listFiles().orEmpty().filter { it.isDirectory && it.name != "__MACOSX" } }
        }
        return null
    }

    class Extras(val files: Int, val replaces: Int, val what: List<String>)

    fun extras(from: File, to: File): Extras {
        val steps = plan(from, to)
        val what = steps.map { it.from.relativeTo(from).path }.filter { '/' in it }.map { it.substringBefore('/') }.distinct().sortedBy { it.lowercase() }
        return Extras(steps.size, steps.count { it.to.isFile }, what)
    }

    // The engine names a game's save folder after its title. If the new version
    // calls itself something else ("... v1.3"), its saves would seem to be gone,
    // so the new files keep the old title line.
    private val WINDOW = Regex("(\"windowTitle\"\\s*:\\s*\")((?:[^\"\\\\]|\\\\.)*)(\")")
    private fun json(dir: File) = dir.listFiles()?.firstOrNull { it.isFile && it.name.equals("mkxp.json", true) }
    private fun windowTitle(text: String) = text.lines().filter { !it.trim().startsWith("//") }
        .firstNotNullOfOrNull { WINDOW.find(it)?.groupValues?.get(2) }?.takeIf { it.isNotEmpty() }

    fun keepTitle(old: File, new: File) {
        val l1 = Charsets.ISO_8859_1 // byte for byte: the text format of the title must not change
        val a = ini(old)?.readBytes()?.let { String(it, l1) }
        val f = ini(new)
        val b = f?.readBytes()?.let { String(it, l1) }
        val was = a?.let { TITLE.find(it)?.groups?.get(1)?.value }
        val now = b?.let { TITLE.find(it)?.groups?.get(1) }
        if (f != null && b != null && was != null && now != null && was != now.value)
            f.writeBytes(b.replaceRange(now.range, was).toByteArray(l1))
        val oldW = json(old)?.readText(l1)?.let { windowTitle(it) }
        val jf = json(new)
        val jt = jf?.readText(l1)
        if (jf != null && jt != null && windowTitle(jt) != oldW) {
            val put = oldW ?: ""
            val live = jt.lines().any { !it.trim().startsWith("//") && WINDOW.containsMatchIn(it) }
            val out = if (live) jt.split("\n").joinToString("\n") { l ->
                if (l.trim().startsWith("//")) l else WINDOW.replace(l) { m -> m.groupValues[1] + put + m.groupValues[3] }
            } else {
                val at = jt.indexOf('{')
                if (at < 0) jt else jt.substring(0, at + 1) + "\n  \"windowTitle\": \"$put\"," + jt.substring(at + 1)
            }
            jf.writeText(out, l1)
        }
    }

    // ---- Saves ----

    // Things a game or FanDex keeps in the save folder that aren't saves (game
    // data written there by an old version would hide a newer version's own).
    private val NOT_SAVES = setOf("fandex-companion", "fandex-cache", "data", "graphics", "audio", "fonts", "pbs", "plugins")

    // A save folder looks like <id>/mkxp-z/Saves/<title>/...
    fun titleFolders(saves: File): List<File> =
        File(saves, "mkxp-z/Saves").listFiles { f -> f.isDirectory }?.toList().orEmpty()

    fun saveFiles(folder: File): List<File> =
        folder.walkTopDown()
            .onEnter { it == folder || it.name.lowercase() !in NOT_SAVES }
            .filter { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".log", true) && it.length() in 1..(32L shl 20) }
            .toList()

    // Saves of a game that is no longer in My games.
    class Old(val id: String, val folder: File, val files: List<File>, val dated: Boolean) {
        val last = files.maxOf { it.lastModified() }
        val size = files.sumOf { it.length() }
        // "pokemon-riviera-my396udq" -> pokemon riviera, and when it was added.
        val slug = id.substringBeforeLast('-')
        val name = slug.replace("pok-mon", "pokemon").split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        val added = runCatching { id.substringAfterLast('-').toLong(36) }.getOrNull()
    }

    // roots: (folder holding <id> folders, whether its files keep their dates).
    // The first place that has saves for an id wins.
    fun oldSaves(roots: List<Pair<File, Boolean>>, known: Set<String>): List<Old> {
        val out = LinkedHashMap<String, Old>()
        for ((root, dated) in roots) for (d in root.listFiles { f -> f.isDirectory }.orEmpty()) {
            if (d.name in known || d.name in out) continue
            // backups/<id>/<date>/...: the newest copy that has saves in it
            val tries = if (File(d, "mkxp-z").isDirectory) listOf(d)
                else d.listFiles { f -> f.isDirectory }.orEmpty().sortedByDescending { it.name }
            val best = tries.firstNotNullOfOrNull { t ->
                titleFolders(t).map { it to saveFiles(it) }.filter { it.second.isNotEmpty() }
                    .maxByOrNull { p -> p.second.maxOf { it.lastModified() } }
            } ?: continue
            out[d.name] = Old(d.name, best.first, best.second, dated)
        }
        return out.values.sortedByDescending { it.last }
    }

    // The letters of a title the engine keeps readable in its folder name.
    private fun plain(title: String) = title.filter { it.code in 32..126 }

    fun sameGame(o: Old, title: String): Boolean {
        val k = key(title)
        return k.isNotEmpty() && (o.folder.name.substringBeforeLast('-') == plain(title) || key(o.name) == k)
    }

    // The folder this game reads its saves from. Its name depends on how the
    // engine reads the title, so it is never guessed: the one the game already
    // made, or the old save's own when the title is the same. Null: the game
    // has to be opened once first.
    fun targetFolder(saves: File, title: String, o: Old): File? {
        val have = titleFolders(saves)
        val fits = have.filter { it.name.substringBeforeLast('-') == plain(title) }
        (fits.firstOrNull { it.name == o.folder.name } ?: fits.maxByOrNull { it.lastModified() })?.let { return it }
        if (have.size == 1) return have[0]
        if (o.folder.name.substringBeforeLast('-') == plain(title)) return File(saves, "mkxp-z/Saves/${o.folder.name}")
        return null
    }

    // Copies old saves in (the old copy stays where it is). Checks each file.
    fun bringBack(o: Old, target: File): Int {
        for (f in o.files) {
            val to = File(target, f.relativeTo(o.folder).path)
            to.parentFile?.mkdirs()
            f.copyTo(to, overwrite = true)
            check(to.length() == f.length()) { "${f.name} didn't copy" }
            to.setLastModified(f.lastModified())
        }
        return o.files.size
    }
}
