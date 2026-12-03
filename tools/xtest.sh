#!/bin/bash
# Test helper on the nested Xephyr display :5 (keys can't reach other windows).
#   tools/xtest.sh <out.png> [keys...]
here=$(cd "$(dirname "$0")" && pwd)
export DISPLAY=:5
out=$1; shift
[ $# -gt 0 ] && python3 -I "$here/xkeys.py" "$@"
sleep 0.8
tmp=$(mktemp --suffix=.xwd)
xwd -root -silent -out "$tmp" && python3 -I "$here/xwd2png.py" "$tmp" "$out"; rm -f "$tmp"
echo "saved $out"
