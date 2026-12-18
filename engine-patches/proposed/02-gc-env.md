# 02 - Start Ruby's garbage collector bigger so it runs less often (Android only)

Patch: engine-patches/android/mkxp-z-fandex-gc-env.patch (edits mkxp-z/binding-sandbox/wasi.cpp: the environment the game Ruby sees)
Wired into: .github/workflows/android.yml

What: gives the game Ruby these environment variables (today it only has HOME):
- RUBY_GC_HEAP_0_INIT_SLOTS=250000 (about 10 MB of 40-byte object slots; Ruby's default is 10000)
- RUBY_GC_HEAP_1_INIT_SLOTS=60000 (about 5 MB of 80-byte slots; default 10000)
- RUBY_GC_MALLOC_LIMIT=32 MB (default 16 MB), RUBY_GC_MALLOC_LIMIT_MAX=64 MB (default 32 MB)
- RUBY_GC_OLDMALLOC_LIMIT=32 MB (default 16 MB)
Names and defaults checked against Ruby 3.3.10 gc.c (the version this engine builds).

Why: on this engine every garbage collection has to unwind and rewind the whole wasm call stack (Asyncify) to find roots, and a game that loads maps or builds many objects pays for many collections while the heap grows from a tiny start. Fewer, later collections means less of that.

Expected gain: unknown, low to medium. It only helps as much as garbage collection costs. The app already logs this: the FanDex frame log shows "memory clean-up N s" and a gc_ms figure. If that is under about 3% of frame time in Pokemon World Frontier / Unbreakable Ties, this patch will not matter; if it is 10%+, it will.
Cost: about 15 MB more memory in use at start, and up to about 32 MB more garbage allowed before a collection. The existing memory-log patch shows memory growth failures are a real concern on small phones, so the numbers are deliberately modest.
Risk: low. Garbage-collection timing is not observable by well-behaved scripts. A game that calls GC.start itself is unaffected.
Undo: remove the second `git apply` line from android.yml.
Verified: `git apply --check` only. Whether the variables are picked up depends on wasi-libc reading them through environ_get, which this file already implements; not run on a device.
