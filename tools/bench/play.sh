#!/bin/bash
# play.sh NAME GAMEDIR fandex.rb CMDS  -> out/NAME/{log.txt,*.png}
B=/home/claude/bench; O=$B/out/$1; rm -rf $O; mkdir -p $O/saves $O/sys $O/files; cp -rs $B/sys/mkxp-z $O/sys/ ; rm -f $O/sys/mkxp-z/Scripts/Preload/fandex.rb
sed -e "s|%FANDEX_SCREEN%|${SCREEN:-fit}|;s|%FANDEX_STILL_TILES%|no|;s|%FANDEX_PLATFORM%|android|;s|%FANDEX_MAP_OPT%|yes|;s|%FANDEX_FILES%|$O/files|" $3 > $O/sys/mkxp-z/Scripts/Preload/fandex.rb
G="$2/Game.ini"; mkdir -p "$2/fandex-companion"; cp $4 $O/cmds; sed -i "s|shot |shot $O/|" $O/cmds
[ -n "$SAVE" ] && cp -r "$SAVE" $O/saves/
cd $O; timeout ${T:-240} $B/host $B/mk/build/mkxp-z_libretro.so "$G" $O/sys $O/saves $O/cmds > log.txt 2>&1; echo "exit $?"; cat $O/files/ruby-stderr.txt >> $O/log.txt 2>/dev/null; grep -E "Error|Excep|undefined|\[BUG\]|exited|threw" $O/log.txt | grep -v "fluidsynth\|ParserError" | sort | uniq -c | head -15 | cut -c1-200
