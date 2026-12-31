import app.fandex.GameFiles
import java.io.File
import java.util.zip.*
fun ok(n: String, c: Boolean) { println((if (c) "ok   " else "FAIL ") + n); if (!c) System.exit(1) }
fun w(f: File, s: String, cs: java.nio.charset.Charset = Charsets.UTF_8) { f.parentFile.mkdirs(); f.writeBytes(s.toByteArray(cs)) }
fun main() {
    val r = File("/tmp/gft").apply { deleteRecursively(); mkdirs() }
    val cp = charset("windows-1252")
    ok("title utf-8", GameFiles.titleIn("[Game]\r\nLibrary=x\r\nTitle=Pokémon Riviera\r\n".toByteArray()) == "Pokémon Riviera")
    ok("title old windows format", GameFiles.titleIn("[Game]\r\nTitle=Pokémon Riviera\r\n".toByteArray(cp)) == "Pokémon Riviera")
    ok("accents, case and spaces don't matter", GameFiles.key("Pokémon  RIVIERA") == GameFiles.key("Pokemon Riviera"))
    ok("different games differ", GameFiles.key("Pokemon Riviera") != GameFiles.key("Pokemon Riviera 2"))
    val z = File(r, "Pokemon Riviera (1).zip")
    ZipOutputStream(z.outputStream()).use { o -> for ((n, t) in listOf("Riv/tools/Game.ini" to "Title=Wrong", "Riv/Game.ini" to "Title=Pokémon Riviera")) { o.putNextEntry(ZipEntry(n)); o.write(t.toByteArray(cp)); o.closeEntry() } }
    ok("title read from zip, not its file name", GameFiles.titleInZip(z.path) == "Pokémon Riviera")
    ok("not a zip gives nothing", GameFiles.titleInZip(File(r, "x.rar").apply { writeText("Rar!") }.path) == null)
    // update
    val old = File(r, "games/old"); val new = File(r, "games/new")
    w(File(old, "Game.ini"), "[Game]\r\nTitle=Pokémon Riviera\r\nScripts=a\r\n", cp); w(File(old, "Graphics/a.png"), "old"); w(File(old, "Graphics/mine.png"), "keep"); w(File(old, "Game.rxdata"), "MY SAVE")
    w(File(new, "Game.ini"), "[Game]\r\nTitle=Pokémon Riviera v1.3\r\nScripts=b\r\n"); w(File(new, "graphics/a.png"), "new"); w(File(new, "graphics/b.png"), "new"); w(File(new, "Game.rxdata"), "DEV SAVE")
    w(File(new, "mkxp.json"), "{\n  // \"windowTitle\": \"no\",\n  \"windowTitle\": \"Riviera v1.3\"\n}")
    GameFiles.keepTitle(old, new)
    var started = false
    GameFiles.merge(new, old) { started = true }
    ok("title line kept byte for byte, rest is new", File(old, "Game.ini").readBytes().contentEquals("[Game]\r\nTitle=Pokémon Riviera\r\nScripts=b\r\n".toByteArray(cp)))
    ok("window title no longer renames the saves", File(old, "mkxp.json").readText().contains("\n  \"windowTitle\": \"\"") && File(old, "mkxp.json").readText().contains("// \"windowTitle\": \"no\""))
    ok("files replaced in the old folder, whatever the case", File(old, "Graphics/a.png").readText() == "new" && File(old, "Graphics/b.png").isFile && !File(old, "graphics").exists())
    ok("extra files stay", File(old, "Graphics/mine.png").readText() == "keep")
    ok("a save in the game folder isn't overwritten", File(old, "Game.rxdata").readText() == "MY SAVE")
    ok("told before it started; no leftovers", started && !File(old, ".fandex-move").exists())
    // other storage: copied, not moved
    val shm = File("/dev/shm/gft").apply { deleteRecursively(); mkdirs() }
    w(File(new, "Data/x"), "2"); GameFiles.merge(new, shm)
    ok("works across storages", File(shm, "Data/x").readText() == "2")
    // old saves
    val s = File(r, "saves"); val sub = "Pokmon Riviera-xra9808k"
    fun sv(id: String, t: String, name: String, text: String, at: Long) { val f = File(s, "$id/mkxp-z/Saves/$t/$name"); w(f, text); f.setLastModified(at) }
    sv("pokemon-riviera-my396udq", sub, "Game.rxdata", "current", 5000000)
    sv("pokemon-riviera-mxaaaaaa", sub, "Game.rxdata", "MY OLD RUN", 4000000); sv("pokemon-riviera-mxaaaaaa", sub, "Data/Scripts.dat", "old data", 4000000)
    sv("pokemon-riviera-mxaaaaaa", sub, "fandex-companion/view.json", "{}", 4000000)
    sv("pokemon-riviera-mxbbbbbb", sub, "fandex-companion/view.json", "{}", 4000000)
    sv("pokemon-z-mxcccccc", "Pokemon Z-", "Game.rxdata", "z", 3000000)
    w(File(r, "backups/pokemon-riviera-mxdddddd/20261212-101010/mkxp-z/Saves/$sub/Game.rxdata"), "from backup")
    w(File(r, "backups/pokemon-riviera-mxaaaaaa/20261212-101010/mkxp-z/Saves/$sub/Game.rxdata"), "older")
    val list = GameFiles.oldSaves(listOf(s to true, File(r, "backups") to true), setOf("pokemon-riviera-my396udq"))
    ok("finds removed games only, skips empty ones", list.map { it.id }.toSet() == setOf("pokemon-riviera-mxaaaaaa", "pokemon-z-mxcccccc", "pokemon-riviera-mxdddddd"))
    val o = list.first { it.id.endsWith("aaaaaa") }
    ok("live saves win over copies; game data left out", o.files.map { it.readText() } == listOf("MY OLD RUN"))
    ok("same game told by title", GameFiles.sameGame(o, "Pokémon Riviera") && !GameFiles.sameGame(list.first { it.id.startsWith("pokemon-z") }, "Pokémon Riviera"))
    val mine = File(s, "pokemon-riviera-my396udq")
    val t = GameFiles.targetFolder(mine, "Pokémon Riviera", o)!!
    GameFiles.bringBack(o, t)
    ok("save lands where the game reads it, with its date", File(mine, "mkxp-z/Saves/$sub/Game.rxdata").let { it.readText() == "MY OLD RUN" && it.lastModified() == 4000000L })
    ok("the old copy is still there", o.files[0].isFile)
    ok("never opened, same title: old folder name", GameFiles.targetFolder(File(s, "fresh"), "Pokémon Riviera", o)?.name == sub)
    ok("never opened, other title: asks to open it first", GameFiles.targetFolder(File(s, "fresh"), "Pokemon Z", o) == null)
    println("ALL OK")

    // ---- extra files ----
    val g = File(r, "xg"); w(File(g, "Game.ini"), "[Game]\nTitle=X\n"); w(File(g, "Graphics/a.png"), "old"); w(File(g, "Game.rxdata"), "mysave"); w(File(g, "Data/Map1.rxdata"), "m")
    val p2 = File(r, "p2"); w(File(p2, "wrap/Audio/BGM/t.ogg"), "t"); w(File(p2, "wrap/graphics/A.png"), "new"); w(File(p2, "wrap/Game.rxdata"), "theirs")
    val (from, to) = GameFiles.extrasRoot(p2, g)!!
    ok("extras: wrapped zip found", from == File(p2, "wrap") && to == g)
    val x = GameFiles.extras(from, to)
    ok("extras: counts", x.files == 2 && x.replaces == 1 && x.what == listOf("Audio", "graphics"))
    GameFiles.merge(from, to)
    ok("extras: files in, save kept", File(g, "Audio/BGM/t.ogg").isFile && File(g, "Graphics/a.png").readText() == "new" && File(g, "Game.rxdata").readText() == "mysave")
    val au = File(r, "au"); w(File(au, "SE/b.ogg"), "b")
    ok("extras: bare audio folders go into Audio", GameFiles.extrasRoot(au, g)!!.second == File(g, "Audio"))
    val no = File(r, "no"); w(File(no, "photos/cat.jpg"), "c")
    ok("extras: a zip of something else is refused", GameFiles.extrasRoot(no, g) == null)
}
