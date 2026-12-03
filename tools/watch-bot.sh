#!/bin/bash
# Watch the Zangband borg play with Crawl tiles, one move every 1/4 second.
#
#   tools/watch-bot.sh [delay-ms]      (default 250)
#
# A random character is made, the borg plays it, and when it dies the run is
# written to ~/.angband/ZAngband/bot-runs.txt and a new one starts.
# Keys in the game window: + faster, - slower, any other key pauses and gives
# you control, Ctrl-Z lets the bot carry on, Ctrl-X saves and quits (stops the
# loop; the next start carries on with the same character).
#
# The bot's character is saved as "Bot", so your own savefiles are not touched.
here=$(cd "$(dirname "$0")/.." && pwd)
game=$here/third_party/zangband
log=$HOME/.angband/ZAngband/bot-runs.txt   # Zangband's user folder

export ZANG_BOT=1
export ZANG_BOT_DELAY=${1:-250}
export ANGBAND_X11_FONT_0=${ANGBAND_X11_FONT_0:-12x24}
# Thoughts window, under the game window
export ANGBAND_X11_FONT_1=${ANGBAND_X11_FONT_1:-10x20}
export ANGBAND_X11_COLS_1=${ANGBAND_X11_COLS_1:-96}
export ANGBAND_X11_ROWS_1=${ANGBAND_X11_ROWS_1:-9}
export ANGBAND_X11_AT_X_1=${ANGBAND_X11_AT_X_1:-0}
export ANGBAND_X11_AT_Y_1=${ANGBAND_X11_AT_Y_1:-620}

cd "$game" || exit 1

# First run on a fresh copy: build the game and the tile sheet
if [ ! -x zangband ] || [ src/zborg9.c -nt zangband ]; then
    echo "Building the game (a few minutes the first time)..."
    touch configure; touch makefile src/autoconf.h   # stops make re-running autoconf
    nice make -j2 >/dev/null || { echo "Build failed; run 'make' in $game to see why"; exit 1; }
fi
if [ ! -f lib/xtra/graf/32x32.bmp ]; then
    echo "Making the Crawl tile sheet..."
    python3 -I "$here/tools/make_tiles.py" --install || exit 1
fi

while true; do
    before=$(cat "$log" 2>/dev/null | wc -l)
    ./zangband -uBot -g -t -mx11 -- -b32 -s -n2
    after=$(cat "$log" 2>/dev/null | wc -l)
    # No new death logged: the window was closed or the game was quit
    [ "$after" -gt "$before" ] || break
    tail -n 1 "$log"
    sleep 1
done
echo "Runs so far are in $log"
