# 03 - Let the phone's hardware check the game's memory accesses (OPTIONAL, not wired in)

Patch: engine-patches/proposed/03-mkxp-z-fandex-guard-pages.patch (edits binding-sandbox/wasm-rt.cpp and wasm-rt.h)
Wired into: nothing. To try it, add one `git -C mkxp-z apply ../engine-patches/proposed/03-mkxp-z-fandex-guard-pages.patch` line next to the other two in android.yml and bump CORE_VERSION or change a file in engine-patches/android.

Today: the game's memory is one malloc'd block and wasm2c puts a software check in front of every single load and store (`if (addr + size > mem->size) trap`). It also reloads the block's pointer and size from memory after nearly every store, because the generated code writes through byte pointers. When the block grows, realloc may copy it (the memory-log patch exists because that can fail on phones).

Change (Android arm64 only; every other build, including the web engine, is untouched):
- wasm-rt.h defines WASM_RT_MEMCHECK_GUARD_PAGES, which makes wasm2c's own macros drop the software check for 32-bit memory accesses.
- wasm-rt.cpp reserves 8 GiB of address space once (mmap, PROT_NONE, MAP_NORESERVE) and only makes the used part readable/writable with mprotect. Anything past the used part, or in the 4 GiB beyond, faults instead of reading. Growing the memory is a single mprotect: no copy, the pointer never moves, no momentary double memory use.
- The "capacity" number is still tracked because save states store it.

Expected gain: medium to high, the biggest single item here. Removing a compare, a branch and the size reload from every memory access is the standard reason guard pages are used (Chrome does the same on Android). For a pointer-heavy interpreter like Ruby, my guess is somewhere around 5-20% of CPU time, but I have not measured anything and it could be less because the data pointer reload remains.
Risk: medium.
- A bad access used to stop with "Sandbox error 1: OOB" in the log and now ends as a native crash (SIGSEGV) with a fault address inside the reserved range. Crash reports still symbolise through engine-symbols.txt.gz. A game stack overflow, like the earlier Pokemon Unchained one, will look different.
- If a device refuses an 8 GiB PROT_NONE reservation (very unusual; 64-bit Android allows it and Chrome relies on it), the game cannot start at all. There is no software fallback because the checks are compiled out.
- Cannot be tested without a device. It needs at least: start a game, load a save state, play a few minutes, trigger memory growth (big maps), then compare frame times against the current build.
Verified: applies cleanly with `patch`/`git apply --check` on top of or before the memory-log patch; the allocator logic (reserve, grow, replace, free, fault just past the end and in the guard region) was compiled and run in a small x86-64 test with the same mmap/mprotect calls. The generated-code side (the macro switch) could not be checked without running wasm2c, so confirm that the generated mkxp-sandbox-ruby-impl.h picks up the macro from wasm-rt.h (look for MEMCHECK_DEFAULT32 compiling to nothing).
Undo: do not apply the patch.
