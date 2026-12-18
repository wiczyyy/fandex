# Native-Ruby libretro core: engine-source spike

Branch `native-core` of `/home/claude/spike-core` (clone, nothing pushed). Patch: `spike/core/native-ruby-core.patch`
(apply with `git -C mkxp-z apply spike/core/native-ruby-core.patch`, pinned submodule 5cd3203).

## Update (join run)
The patch now COMPILES AND LINKS for Android arm64 in CI (`.github/workflows/native-core.yml`, run 50319301589) against the cross-built Ruby of spike/ruby. Compile fixes made: polyfill force-include (boost_assert patch), -frtti on, `#undef snprintf` after ruby.h, missing includes, a corrupted hunk in binding-mri.cpp, input-binding SDL name tables stubbed, json2rb/rb2json copied to binding/json-rb.cpp, meson option `native_ruby_link_args` for extinit.o/encinit.o/ext archives. Not run on any device.

## Status: what was run and what was not (original, before the join)

RAN (host x86_64 Linux, stock MRI 3.3.6, gcc, `spike/core/fiber-test/`):
- `fiber_test.c`: the hand-off design (retro_run -> Ruby Fiber -> Graphics.update -> back) with 8 MiB machine stack Fibers.
  Result `[9000, 100000, 1, 2, :inner_done, :after_inner, :done]`, 316 retro_run calls / 315 Graphics.update calls.
  Covered: recursion depth 9000 in the fiber, a game-made Thread, Enumerator#next, 300+ frames with GC.start while the root
  fiber is suspended, Graphics.update inside a Fiber the game created itself, Kernel#eval inside the fiber.
- `bench.c`: 200001 hand-offs at ~0.16 us each (host). Fiber switching is not a performance concern.
- `git apply --check` of the patch on the pristine pinned submodule: OK. Also OK after applying all CI engine patches
  (path-index, memory-log, audio-limiter, shader-precision, sndfile-clip, float-audio, glyph-cache, android ruby-cflags,
  android gc-env) in CI order, and in the reverse order (mine first, then the engine patches). No conflicts.
- Preprocessor `#if/#endif` balance of every edited file (both with and without `MKXPZ_RETRO_NATIVE`).

NOT RUN: **none of the C++ was compiled.** No meson, no boost/SDL/physfs/openal headers, and no NDK in this sandbox. Treat the
patch as uncompiled code: expect a round of compile errors (missing includes, signature mismatches). Not tested at all: arm64,
bionic, LibretroDroid, the real engine, any real game, the new meson wiring, `tools/native-preload-zip.py`.

## Q1. Can the libretro build use `binding/` behind `-Dnative_ruby=true`, LibretroDroid unchanged?

Yes. `src/` is already libretro-adapted and shared, and `binding/` speaks the same `Exception&` convention. LibretroDroid only
sees the libretro API (`retro_run`, `retro_load_game`, ...), which is unchanged.

Wiring (meson.build, patch): option `native_ruby` (meson_options.txt) -> `is_native_ruby = is_libretro and native_ruby`;
defines `-DMKXPZ_RETRO_NATIVE` and `-DMKXPZ_RETRO_NO_SAVE_STATES`; skips the stage1/WASI reads (orig. lines 67-90);
`subdir(is_libretro and not is_native_ruby ? 'binding-sandbox' : 'binding')` (orig. line 736); steamworks/miniffi forced off;
`binding/retro-native-stubs` replaces `binding-sandbox` on the include path; a new target section builds the core with a
`preload.zip` made by `tools/native-preload-zip.py` (the 4 `scripts/preload/*.rb`) via `embedtool`. libruby is found with
`-Dmri_version=3.3` (pkg-config) or `-Dmri_includes/-Dmri_libpath/-Dmri_library`; the other helper's cross-built libruby goes there.

What in `binding/` depends on SDL/desktop-only code and what replaces it:

| Place | Dependency | Replacement in patch |
|---|---|---|
| binding-mri.cpp includes, `showMsg` | SDL msgbox via `eThread()` | `mkxp_native::show_message` (retro log + OSD) |
| binding-mri.cpp System.* (`mkxpDataDirectory`, `Platform`, `IsMac`...`UserLanguage`, `UserName`, `PowerState`, `CpuCount`, `SystemMemory`, `SettingsMenu`, `SetTitle`) | SDL_cpuinfo/power/filesystem, `mkxp_sys::` | libretro environment calls and constants mirroring the sandbox values (platform "libretro", linux true, libretro true, nproc 1, memory 0) |
| `mkxpLaunch/AddPath/RemovePath` | SDL / mounting | raise "not supported in libretro builds" like binding-sandbox.cpp:832-859 |
| `processReset`, `runCustomScript` | `rb_eval_string` (illegal inside a Fiber) and SDL file read | `rb_protect`+`rb_funcall` of `Audio.__reset__`/`Graphics.__reset__`; PhysFS read via `read_virtual_file` |
| `mriBindingExecute` (orig. line 1327, blocking: ruby_init ... ruby_cleanup) | owns the whole life of Ruby | split into `mkxp_mri_retro_setup()` + `mkxp_mri_retro_main()`; `ruby_sysinit/ruby_init/ruby_cleanup` moved to binding/retro-native.cpp; `$:` is rebuilt from the extracted stdlib dir |
| filesystem-binding.cpp `FileInt` | `SDL_RWops`, `FileSystem::openReadRaw` (compiled out in retro, filesystem.cpp:738) | in-memory file; `Marshal.load` path tries the real FS, falls back to PhysFS via `read_virtual_file` |
| input-binding.cpp | `<SDL_joystick.h>`, `eThread().getControllerConnected()/lockText()` | `Input::getControllerConnected()`; lock is a no-op (single thread). `input.h` already supplies the SDL enum shims for retro |
| graphics-binding.cpp | `drop_gvl_guard` and calling `wait/fadeout/transition/play_movie` in one go | per-frame loops with `yield_frame()` exactly like binding-sandbox/graphics-binding.cpp (`start=stop=i`); `rgss_stop` likewise |
| `shState->fileSystem()/input()/audio()` | not defined in retro SharedState | defined in sharedstate.cpp from `mkxp_retro::fs/input/audio` |
| audio-binding.cpp | only `shState->audio()` | covered by the accessor above (no source change) |
| `http-binding.cpp`, `miniffi*`, `cusl*` | desktop only | not compiled; `Win32API` stub class raising RuntimeError like the sandbox |
| src/ in retro | `core.h` includes `sandbox.h` (stage1-generated header), every display .cpp includes `sandbox-serial-*.h`, `wasm-types.h` defines `ANYARGS` (clashes with Ruby) | `core.h` guarded; `binding/retro-native-stubs/` provides 19 empty `sandbox-serial-*.h` and a `wasm-types.h` without `ANYARGS` |
| src/audio/audio.cpp (~419), filesystem.cpp (~851) | `mkxp_retro::sandbox` | `mkxp_native::get_movie_from_audio_thread()`; default cwd `/Game` |

## Q2. Running the blocking RGSS main loop under `retro_run`

Simplest design that works (proven on host): run the game's Ruby in a Ruby Fiber **on the thread that calls `retro_run`**.
- First `retro_run` after `init_shared_state`: `chdir(game_dir)`, `ruby_sysinit`, `RUBY_INIT_STACK`, `ruby_init`, `mkxp_mri_retro_setup()`,
  create the fiber from Ruby (`Fiber.new { __fandex_game_main__ }`; creating it from C outside a Ruby frame crashes, and `rb_eval_string`
  inside a C-started fiber fails with "Can't eval on top of Fiber or Thread").
- Every `retro_run`: `rb_fiber_transfer` into the game. `Graphics.update` draws (in libretro `Graphics::update` already calls
  `redrawScreen`), remembers `rb_fiber_current()` as the resume target, and transfers back to the root. Then `retro_run`
  calls `video_refresh` as before. Transfer (not resume/yield) is required so a game-made Fiber that calls `Graphics.update` is
  not swallowed.
- Why not a Ruby Thread: GL calls happen all over the Ruby side (Bitmap.new, blt), so the EGL context would have to move
  between threads every frame (about 4 `eglMakeCurrent`, fragile on Android). The fiber stays on the GL thread.
- Input/audio: unchanged. `Input.update` runs on the same thread inside the fiber, using the state `retro_run` polled just
  before the transfer. Audio runs on its existing thread (`Audio::render`).
- Stack: Ruby calls `pthread_getattr_np` in `ruby_init_stack`, so init must happen on the `retro_run` thread (done lazily).
  Fiber stacks: env `RUBY_FIBER_MACHINE_STACK_SIZE=8 MiB`, `RUBY_FIBER_VM_STACK_SIZE=2 MiB`, `RUBY_GC_*` (values of the android gc-env patch)
  set with `setenv(...,0)` in `prepare_environment()`. `HOME` = data dir, `RUBYOPT` cleared, `RUBYLIB` unset.
- Shutdown: Ruby cannot be re-initialised in-process. `deinit_sandbox` only drops flags and the movie pointer; Ruby is
  abandoned. **The app must run the game in its own Android process and kill it when the session ends** (GameActivity has no
  `android:process` today and only calls `killProcess` when stuck).
- Reset (`retro_reset`): soft reset. Sets a flag; the next `Graphics.update`/`rgss_stop` raises `RGSSReset`, the existing
  `runRMXPScripts` loop catches it and calls `processReset`. No process restart needed.
- Errors: `rb_protect` around each transfer; script errors are shown by the existing `showExc` (OSD message) and `run_frame()`
  returns false so `retro_run` can tell the frontend to stop. Clean exit / `SystemExit` returns true.
- Save states: option `libretro_save_states` -> `-DMKXPZ_RETRO_NO_SAVE_STATES` (meson.build 78) -> `retro_serialize_size()` returns 0
  (core.cpp 1691). `retro_serialize/unserialize` live in `sandbox-serial-core.h`; in native mode core.cpp defines them returning false.
  The app must hide/disable save-state UI for native cores. Cheats and `retro_get_memory_*` are stubbed.
- Places changed: core.cpp (`retro_run` ~1528/1637, `retro_reset` 1524, `retro_load_game` 1712 and its `context_reset` object loop at 1726,
  `init_sandbox` 461/502), core.h, sharedstate.cpp, audio.cpp, filesystem.cpp, binding-mri.cpp, binding/retro-native.{h,cpp}.

## Q3. FanDex things that live only in the sandbox binding

Port status in the patch:
- `site/src/fandex.rb` preload (installed by Setup.kt to `<system>/mkxp-z/Scripts/Preload/fandex.rb`, enabled by a core option, read via the
  PhysFS virtual `/System/Scripts/Preload/`): the same path is read by `mkxp_native::read_virtual_file`; no change expected.
- `HTTPLite`: fandex.rb defines its own stand-in only if `::HTTPLite.respond_to?(:get)` is false. The sandbox has no HTTP binding, so the native
  `http-binding.cpp` is **deliberately not built/registered**; otherwise the app's HttpBridge would be bypassed.
- `System.*` calls used by fandex.rb (`game_title`, `puts`, `file_exist?`, platform checks): mirrored with the sandbox values, see Q1.
  `System.data_directory` returns the libretro save subdir, which keeps Essentials saves where they are.
- `Win32API`/MiniFFI: stub `Win32API` raising "Win32API is not supported in libretro builds of mkxp-z" (as sandbox); MiniFFI off.
- Syntax transform: needs the libruby built with `syntax-transform/3.3/*.patch` (37 patches) and `libretro/ruby-compat.patch`
  (no public/private enforcement, superclass-mismatch tolerance, sprintf). The `mkxp_set_syntax_transform_*` hooks in `mriBindingInit`
  compile only under `MKXPZ_HAVE_SYNTAX_TRANSFORM_PATCHES`: the other helper's libruby must define it (or the core build must add it).
  Without these patches many fan games fail on 1.8-isms. This is the largest correctness dependency on the libruby build.
- Memory-log patch: touches only `binding-sandbox/wasm-rt.cpp`; nothing to port (native uses malloc). A native equivalent would be
  mallinfo logging if wanted.
- gc-env patch: ported as env vars in `prepare_environment()`.
- Static extensions: libruby needs zlib, stringio, strscan, etc. linked in (Makefile `RUBY_EXTS`); stdlib is extracted by the app to
  `<system>/mkxp-z/ruby/lib/ruby/3.3.0` (replaces the wasm `dist.zip` mounted at /Dist).
- App side (not in this patch): unpacked game folders only (archive games are rejected with an OSD message because Ruby `File` needs a real
  cwd); saves written by Ruby `File` APIs go to the game dir; one process per game session; companion lookup (`Companion.kt`, `HttpBridge.kt`)
  unchanged; hide save states.

## Q4. Estimate, risks, first milestone

Estimate (focused work by one person who can build on a device; includes the toolchain-dependent debugging):
- Compile-clean core + libruby linked, boots to the title screen of one simple game on a device: 3-5 days after the libruby
  cross-compile exists (expect most of this to be fixing compile/link errors and the first crashes).
- Essentials-based fan games running with fandex.rb, audio, input, reset, movies, GL context loss handling: +1-2 weeks.
- App changes (separate process + kill, stdlib extraction, hiding save states, folder-only games, save migration) and QA over the catalog: +1 week.
- Total to parity-ish for most games: roughly 3-4 weeks; long tail (rgssad games, odd Ruby extensions) beyond that.

Main risks:
1. Never compiled. Real error count unknown.
2. libruby build for Android (compat + syntax-transform patches, static exts, `ruby_init` thread affinity). Depends on the other helper.
3. Assumption that LibretroDroid always calls `retro_run` from one thread (needed for `ruby_init_stack`/GL). Unverified.
4. GL context loss/recreate: the sandbox loop over `sb()->objects` that rebuilds GL resources has no native equivalent yet (logs a TODO).
   Android backgrounding will lose textures without it. This is probably the biggest functional gap after boot.
5. No save states, no in-process restart, abandoned Ruby on exit (process kill required), archives unsupported, background Ruby threads
   run only while the game fiber runs, case-insensitive path handling is left to fandex.rb.
6. Loss of the sandbox's safety (a game bug can crash the whole app process), and wasm determinism.

Smallest first milestone (what the patch targets): `meson setup -Dlibretro=true -Dnative_ruby=true -Dmri_includes=... -Dmri_libpath=... -Dmri_library=ruby-static`
builds `mkxp-z_libretro.so`; load an unpacked, plain RGSS game folder in RetroArch/LibretroDroid; Ruby inits, Scripts.rxdata runs, title
screen renders, Input moves the cursor. No audio check, no reset, no FanDex preload at first.

## Files
- `native-ruby-core.patch`: everything (36 files, includes new files). `git -C mkxp-z apply` it.
- `fiber-test/`: host proof programs and binaries.
