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
