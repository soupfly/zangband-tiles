#!/bin/bash
# Copy the game data (lib/) and the tile sheet into the Android app's assets.
# Run after changing anything in third_party/zangband/lib or the tiles:
#   tools/prepare_android_assets.sh
set -e
root=$(cd "$(dirname "$0")/.." && pwd)
src="$root/third_party/zangband/lib"
dst="$root/android/app/src/main/assets"

rm -rf "$dst/lib"
mkdir -p "$dst/lib"
# Only what the game reads; no sounds, music, X11 fonts or the BMP tile sheets.
for d in edit file help pref script; do
    cp -r "$src/$d" "$dst/lib/$d"
done
# Empty folders the game writes into (keep them in the APK with a marker file)
for d in apex bone data info save user; do
    mkdir -p "$dst/lib/$d"
    touch "$dst/lib/$d/.keep"
done
find "$dst/lib" \( -name 'makefile*' -o -name '*.raw' -o -name '*~' \) -delete

cp "$root/build/tiles/tiles-alpha.png" "$dst/tiles.png"

# Chiptune sound effects (made by tools/make_sfx.py)
rm -rf "$dst/sfx"
mkdir -p "$dst/sfx"
cp "$root"/build/sfx/[0-9]*.wav "$dst/sfx/"
du -sh "$dst"
