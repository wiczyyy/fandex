# 01 - Two compiler flags for the game Ruby's C code (Android only)

Patch: engine-patches/android/mkxp-z-fandex-android-ruby-cflags.patch (edits mkxp-z/meson.build, the `ruby` static library only)
Wired into: .github/workflows/android.yml ("Add FanDex Android-only speed patches")

What: adds `-fno-math-errno -fomit-frame-pointer` to the c_args of the library that holds the wasm2c-generated Ruby (mkxp-sandbox-ruby_N.c), only when building for Android with clang.

Why it can only help a little:
- The build already uses -O3 (meson buildtype=release), ThinLTO on android-arm64, hidden symbol visibility and -fPIC. Those are the right settings; nothing big is left in plain flags.
- -fno-math-errno lets clang turn sqrt/floor/etc. into single instructions instead of "instruction plus a check that may call libm". wasm never reads errno, so results are identical.
- The NDK clang keeps frame pointers in non-leaf functions by default; the generated code is full of such functions. Dropping them frees one register and a store pair per call. Crash reports use unwind tables, not frame pointers, so symbolising is unaffected.

Expected gain: low (about 0-3%, a guess; not measured).
Risk: very low. Cannot change results: no fast-math flags, floating-point contraction untouched.
Undo: remove the two lines from android.yml (or delete the patch).
Verified: `git apply --check` against the mkxp-z submodule; the flags are accepted by clang 18 for aarch64-linux-android. Not built with NDK 26.
