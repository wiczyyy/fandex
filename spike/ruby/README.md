# Native MRI Ruby for Android arm64: toolchain spike

Result: WORKS. Ruby 3.3.10 (the same version and the same syntax-transform/3.3 patches the libretro/wasm build uses) cross-compiles in GitHub Actions to a static `libruby-static.a` for aarch64-linux-android24 with NDK r27 (the runner's default; the android.yml "ndk/26.*" lookup finds nothing there and falls back to ANDROID_NDK_HOME, so the real build uses it too). The whole job takes about 2.5 minutes (Ruby build itself ~50 s).

Run: https://github.com/wiczyyy/fandex/actions/runs/50239110544
Artifact: `ruby-3.3.10-android-arm64-static` (~40 MB): `Dist/` (make install output: lib/libruby-static.a, include/, lib/ruby/3.3.0 stdlib + rbconfig), `staticlibs/` (ext/*.a, libenc.a, libtrans.a, extinit.o, encinit.o), rbconfig.rb, config.log, smoke-static.

## Versions
- mkxp-z native binding (`binding-mri.cpp`) is written against `RAPI_MAJOR/MINOR` macros, meson option `mri_version` defaults to 3.1 (desktop builds use the mkxp-z/ruby fork, branch mkxp-z-3.1.3). The libretro sandbox uses upstream ruby v3_3_10 + `syntax-transform/3.3/*.patch` (+ wasm-only compat patches). Native binding supports >= 3.1 paths up to at least 3.3 (`RAPI_FULL >= 310` etc); 3.4 is only handled by the sandbox patch `ruby-compat-3.4.patch`. We chose 3.3.10 so game-script behaviour matches the current sandboxed core.
- The 37 syntax-transform patches apply cleanly to 3.3.10 with `git apply` (these are what make old RGSS-style scripts parse).

## Flags that worked
```
configure --prefix=/Dist --host=aarch64-linux-android --with-baseruby=<host ruby 3.3>
  --disable-shared --enable-install-static-library --with-static-linked-ext
  --with-ext=cgi/escape,continuation,coverage,date,digest/bubblebabble,digest,digest/md5,digest/rmd160,digest/sha1,digest/sha2,etc,fcntl,fiber,json,json/generator,json/parser,nkf,objspace,pathname,psych,racc/cparse,rbconfig/sizeof,ripper,stringio,strscan,monitor,zlib,io/wait,socket
  --with-libyaml-dir=<deps> --with-zlib-dir=<deps>   # zlib 1.3.1 + libyaml 0.2.5 cross-built static
  --disable-rubygems --disable-install-doc --disable-jit-support --without-gmp --disable-rpath
  CC=aarch64-linux-android24-clang CFLAGS="-O3 -fPIC -include spike/ruby/android24-compat.h" (+ NDK llvm-ar/ranlib/nm/strip)
  ac_cv_header_langinfo_h=no ac_cv_func_nl_langinfo=no ac_cv_func_lgamma_r=no ac_cv_func_memcmp_working=yes
```
(The ext list is the libretro one minus bigdecimal, which is a bundled gem in 3.3. No openssl/readline/dbm.)

## Problems hit (all fixed)
1. `qemu-user-static` has no apt candidate on the ubuntu-latest (26.04) runner: use `qemu-user`.
2. API 24 bionic lacks `nl_langinfo` (API 26): disable langinfo via autoconf cache vars.
3. API 24 bionic lacks `lgamma_r`: `ac_cv_func_lgamma_r=no` (ruby has a fallback).
4. pwd/grp enumeration (`setpwent/endpwent/getpwent/setgrent/endgrent/getgrent`) only declared at API 26: stubs in `android24-compat.h`, force-included. That header must `#define _GNU_SOURCE` first, otherwise the early include hides `pipe2` and others.
5. Cross-compile makes configure assume memcmp is broken, so Ruby compiled its own `missing/memcmp.c` which collides with libc and would be slow. `ac_cv_func_memcmp_working=yes` fixes it. NOTE: configure still builds missing/ `crypt.o explicit_bzero.o setproctitle.o addr2line.o` (harmless, seen in the Makefile MISSING list).
6. `libruby-static.a` contains DUMMY `Init_ext`/`Init_enc` (dmyext/dmyenc). The real ones are `ext/extinit.o` and `enc/encinit.o` in the build dir, and the extension archives are NOT installed by `make install`. The final link must be `extinit.o encinit.o --start-group libruby-static.a <all ext/*.a enc/*.a> libyaml.a libz.a --end-group -lm -ldl` (no -lpthread on bionic, no -lcrypt needed). Without them every `require 'zlib'` etc. fails with LoadError. The artifact ships these in `staticlibs/`.
7. Smoke-test only: running a static bionic exe under qemu-user needs a 64-byte aligned TLS segment; NDK uses emulated TLS below API 29, so the test file adds a native-TLS `aligned(64)` variable (`-fno-emulated-tls`). Irrelevant for the real core, which is a normal dynamic `.so`.

## Smoke test (what was verified)
`spike/ruby/smoke.c` is cross-compiled and statically linked, then executed under `qemu-aarch64` with the same startup sequence as `binding-mri.cpp` (`ruby_sysinit`, `ruby_init`, `ruby_options`, `ruby_run_node`). Output: `2` (1+1), `3.3.10 aarch64-linux-android-android`, and `require` succeeds for zlib stringio strscan date json psych digest pathname etc monitor io/wait socket ripper objspace coverage cgi/escape fcntl continuation; Zlib.crc32, StringScanner, YAML load, SHA256 and Marshal round-trip all give correct results. Stdlib .rb files were supplied via RUBYLIB from the install dir.

## Benchmark (rough, NOT comparable with wasm)
`bench.rb` is the FanDex.ruby_bench loop. Native x86_64 Ruby 3.3.14 on the CI runner: about 5 ms best of 3. Not run on arm64 or under qemu (emulation timings would be meaningless), so we have no phone number yet and no wasm number from this job.

## NOT verified
- Nothing ran on a real Android device (only qemu-user on x86_64). Dynamic bionic loading, `dlopen` of the final core, and real-device speed are untested.
- Not linked into mkxp-z / the libretro core. Open questions for the next step: building mkxp-z's `binding-mri.cpp` as a libretro core for android with this Ruby (meson `mri_includes/mri_libpath/mri_library`), the libretro Makefile's sandbox assumptions, and shipping the stdlib (`Dist/lib/ruby/3.3.0`, ~ a few MB zipped, like the existing dist.zip) alongside.
- Only the stock sandbox patches that matter natively were applied (syntax-transform). `ruby-prng-time.patch` and the sandbox compat patches were intentionally not applied.
- No 32-bit arm / x86_64 Android targets, no 3.1 or 3.4 builds.
- Static `-fPIC` archive is meant to be linked into a shared libretro core (`-Wl,--exclude-libs` may be wanted to avoid symbol clashes with the engine).
