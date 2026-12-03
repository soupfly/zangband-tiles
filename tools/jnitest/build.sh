#!/bin/bash
# Build the Android bridge + game as a desktop JNI library, for testing
# the C side without a phone.  Output: $OUT/libzangband.so
set -e
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
Z="$root/third_party/zangband/src"
OUT=${OUT:-$here/out}
mkdir -p "$OUT/obj"
JDK=/usr/lib/jvm/java-17-openjdk-amd64
srcs="$root/android/app/src/main/cpp/main-android.c"
for f in "$Z"/*.c; do
  case "$(basename "$f")" in main.c|main-*.c|maid-x11.c|readdib.c) continue;; esac
  srcs="$srcs $f"
done
for n in lapi ldebug lmem lstrlib lvm tolua_lb lauxlib ldo lobject ltable lzio tolua_rg lbaselib lfunc lparser ltests tolua_bd tolua_tm lcode lgc lstate ltm tolua_eh tolua_tt ldblib llex lstring lundump tolua_gp; do
  srcs="$srcs $Z/lua/$n.c"
done
objs=""
for s in $srcs; do
  o="$OUT/obj/$(basename "$s" .c).o"
  objs="$objs $o"
  if [ ! -f "$o" ] || [ "$s" -nt "$o" ]; then echo "cc $(basename "$s")"; fi
done > "$OUT/todo.txt"
printf '%s\n' $srcs | xargs -P2 -I{} sh -c 'o="'"$OUT"'/obj/$(basename {} .c).o"; [ -f "$o" ] && [ ! {} -nt "$o" ] || gcc -O1 -g -fPIC -w -fno-strict-aliasing -DHAVE_MKSTEMP -DHAVE_USLEEP -I"'"$here"'/stub" -I"'"$Z"'" -I"'"$Z"'/lua" -I'"$JDK"'/include -I'"$JDK"'/include/linux -c {} -o "$o"'
gcc -shared -o "$OUT/libzangband.so" $objs -lm
echo "built $OUT/libzangband.so"
