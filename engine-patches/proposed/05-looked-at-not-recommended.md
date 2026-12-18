# 05 - Things looked at and left alone (and why)

- Optimisation level: already -O3 (WASI_CFLAGS, wasm-opt -O4, meson release). No gain from changing.
- LTO: wasm side uses -flto; Android native side uses ThinLTO (the Makefile.libretro says full LTO times out). 32 output files (MKXPZ_RUBY_NUM_OUTPUTS) limit inlining between files; fewer files could help a few % but risks CI timeouts or running out of memory. Untested, so not changed.
- -march/-mcpu: no flag today, so plain armv8-a. Anything above armv8.0 (armv8.2-a, cortex-a76) would crash older Cortex-A53/A73 phones. -mtune=cortex-a76 is safe but only reorders instructions; out-of-order cores hide that. Not worth a rebuild.
- -fno-plt: no effect, symbols are hidden so there is no PLT in the generated code.
- -fno-stack-protector: the NDK clang driver does not enable a stack protector by default, so nothing to remove.
- Removing the asm barriers (FORCE_READ_INT) from the generated header: only needed for guard pages; with software checks it changes almost nothing. Skipped.
- Asyncify: every Ruby build here goes through `wasm-opt --asyncify ... --pass-arg=asyncify-ignore-imports` (Ruby's configure adds it), then -O4 runs on the instrumented code. Instrumentation adds a state check around every call that could unwind, larger code, and extra work on exceptions, fibers/threads and every GC (stack scan by unwinding). It is a real cost (likely 10-30%, my estimate from how Asyncify works, not measured) but it cannot be turned off, since fibers, threads, GC stack scanning and the engine's own re-entry into Ruby all depend on it. Narrowing it with asyncify-ignore-indirect or remove-lists would corrupt the stack if a listed function ever unwinds. Not safe without a lot of testing.
- Ruby configure flags: copied from ruby.wasm, -DNDEBUG is set, no JIT, no debug assertions. Nothing to remove.
- Floating-point flags (-frounding-math etc.): left alone on purpose, they keep results identical across devices and save states.
- Profile-guided optimisation of the generated C: likely the biggest remaining compiler-side win (often 10-20% for interpreters) but needs a representative profile from a real run and a changed build pipeline. A future project, not a quick patch.
