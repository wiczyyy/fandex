# Bench: play a game with the FanDex engine on a Linux PC, without a screen

Runs the native-Ruby engine (same patches as android.yml) under Mesa's software OpenGL, presses buttons from a
list and saves screenshots. First used 2026-12-28: reproduced GS Vitro #245 line for line and found the Unchained battle freeze.

Build (Ubuntu 24.04):
1. `apt-get install libidn-dev libuchardet-dev libegl-dev libgles-dev`, `pip install meson`
2. Ruby v3_3_10 from github.com/ruby/ruby + mkxp-z/syntax-transform/3.3/0*.patch + mkxp-z/libretro/ruby-compat.patch,
   configured as in android.yml (no cross flags, CFLAGS="-O2 -fPIC", without psych); `make`. If `make install` can't reach
   rubygems.org, copy include/, .ext/include/, lib/, .ext/common/, rbconfig.rb and libruby-static.a by hand.
3. mkxp-z with every patch of android.yml's new-engine step. In src/meson.build use `dependency('uchardet')`,
   `dependency('libidn')` and no libiconv; in src/util/encoding.h "UCS-4-INTERNAL" becomes "UCS-4LE" (glibc).
4. `meson setup build -Dlibretro=true -Dnative_ruby=true -Dlibretro_save_states=false -Demscripten_threaded=false -Dgfx_backend=gles`
   plus mri_includes / mri_libpath / native_ruby_link_args as in android.yml.
5. `gcc -O2 host.c -o host -I<libretro-common/include> -I<stb> -lEGL -lGLESv2 -ldl -lm`

Run: `play.sh NAME GAMEDIR fandex.rb COMMANDS` -> out/NAME (log.txt, screenshots). Commands: `run 300`, `press a 6`, `shot 01.png`.
Append bench_battle.rb to fandex.rb for three Pokemon and a wild battle on the first map (env BATTLE_AT = map frames to wait).
Not covered: Android itself, phone graphics chips, sound, touch, the second screen, speed.
