# Native-core test APK: what the app needs (join of spike/ruby + spike/core)

CI: `.github/workflows/native-core.yml` (jobs ruby, core, rtp, apk). Artifacts: `native-core-so` (libmkxp-z_libretro_android.so + ruby-stdlib-3.3.0.zip), `FanDex-native-test-apk` (debug-signed with the repo's public test key, applicationId `app.fandex.native`, installs next to the real FanDex).

## How the app starts a game today (unchanged parts)
- `Setup.CORE = "libmkxp-z_libretro_android.so"` is loaded by LibretroDroid from `applicationInfo.nativeLibraryDir` (GameActivity.startGame -> SessionConfig.coreFilePath). The native core has the same file name, so jniLibs just holds the new .so (android.yml's libc++_shared copy is not needed: the new core has no NEEDED beyond libc/libm/libdl).
- The game is `SessionConfig.GameSource.Path(game.gameIni)` (a real unpacked folder, FanDex unpacks archives at import), system dir = `<filesDir>/system`, saves dir = `<filesDir>/saves/<id>`.
- `Setup.prepare()` writes RTP to `<system>/mkxp-z/RTP/Standard.mkxpz` and `fandex.rb` to `<system>/mkxp-z/Scripts/Preload/` (enabled by the core option mkxp-z_preload-<hex>). Unchanged: the native core reads the same PhysFS /System path.

## Changes (spike/app/native-app.patch, applied by CI to android/)
1. `Setup.extractRubyStdlib`: unzip asset `ruby-stdlib-3.3.0.zip` to `<system>/mkxp-z/ruby/lib/ruby/3.3.0` (what binding-mri.cpp puts on `$:`), once (size marker).
2. Manifest: `GameActivity` gets `android:process=":game"` (one Ruby per process).
3. `GameActivity.onDestroy`: kill the process at the end (start the replacement activity first if a restart was asked). Ruby cannot be re-initialised.
4. `applicationIdSuffix ".native"`, label "FanDex Native Test" so it does not touch the real app's data.
5. Save states: GameActivity has no save-state UI, so nothing to hide; the core reports serialize size 0.
6. Not done: UnRAR lib (build without it, libarchive only), release signing, publishing.

## Known gaps
- GL context loss on pause/resume has no native handling (the sandbox loop that rebuilds GL objects is a TODO in core.cpp); going to the home screen and back probably blanks textures.
- Saves: Ruby `File` writes into the game folder, not `<saves>/mkxp-z/Saves/...` as the sandbox did; no migration, and SaveBackup/companion only look at the old place.
- Games using encrypted archives (Game.rgssad/.rgss3a) are read through PhysFS, which Ruby `File`/`load` cannot see.
- One game per process; after closing a game the :game process is killed.
- Nothing has been run on a device. Compile and link only.

## Status after device tests (native-test-10 .. 12, World Frontier on AYN Thor)
Boots, reaches character select and plays; Ruby test 16 ms (sandbox 113 ms), game scripts 7-9 ms/frame. Fixed on the way: virtual `require_relative` for /System preload scripts, Ruby compat patch (no private enforcement), $stdout/$stderr to the libretro log, `Input.*ex?` integer codes are scancodes (as in the sandbox binding), not Windows virtual keys (that made Enter/0x28 act as Down and vice versa).
Remaining known gaps: GL context loss on pause/resume (textures), saves are written into the game folder (not <saves>/mkxp-z/Saves; no migration), games with encrypted archives (rgssad/rgss3a) are not readable by Ruby File/load, no save states, one game per process (:game process is killed on close), UnRAR not bundled in the test APK.
- merged main again (NilClass#eval delegate for RGSS1 games)
- 2026-12-18: picture-copy cache off natively, picture-file log
- merged main (fandex.rb picture change); rebuild
- merged main: HM7 flat fallback
- merged main: ensure-retry fix
- merged main: key trace
- merged main: play time guard
- merged main: picture trace
- merged main: Insurgence getstate
- merged main: file char guard
- native syntax-transform patch (old-Ruby compatibility mode now applied natively; Pokémon Z starter fix)
- merged main: key change log
- merged main: menu close fix
- merged main: one button one key
- merged main: picture src_rect fix
- merged main: trace without pixel read
- merged main: face window trace
- merged main: face window layout trace
- merged main: face redraw experiment
- merged main: sprite y test
- merged main: face pixel check
- merged main: face file check
- merged main: face direct load
- merged main: face diagnostics
- merged main: face reset guard
- merged main: face reload
- merged main: clean-up counts; GC tuning step
- merged main: IOError guard, native syntax retry; prelude require_relative fix
- merged main: widescreen menu fix
- merged main: widescreen battle backdrop fix
- merged main: crash prompt on self-exit with error
- native patch: a self-exit with an error code now offers a crash report
- merged main (revert of crash tweak)
- merged main: Reborn terrain_tag arity, battle animation guard
- merged main: exit trace
- merged main: crash log keeps process errors
