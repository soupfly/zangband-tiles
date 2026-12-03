# Zangband + Crawl tiles

Goal: an Android app of Zangband with tap controls and Dungeon Crawl Stone Soup tiles.

## What's here
- `downloads/` — original files as downloaded (checksums verified against Debian's .dsc)
  - `zangband/` — Zangband 2.7.5pre1 source + Debian's fixes (from Launchpad/Ubuntu)
  - `tiles/dcss-full.zip` — Dungeon Crawl Stone Soup Full tileset, CC0 (opengameart.org/content/dungeon-crawl-32x32-tiles)
- `third_party/zangband/` — unpacked source with Debian patches applied,
  EXCEPT `900_pathnames.diff` (reversed: it hard-codes /var/games, which breaks local and Android use)
- `third_party/crawl-tiles/` — the ~6000 individually named 32x32 PNGs

## Desktop build (test bed)
    cd third_party/zangband
    ./configure --with-x --without-gtk --without-tcltk
    touch configure; touch makefile src/autoconf.h   # stops make re-running autoconf (not installed)
    nice make -j2
    ./zangband -mx11            # text mode; run from this folder so it finds lib/
    ANGBAND_X11_FONT_0=12x24 ./zangband -g -t -mx11 -- -b32 -s -n1   # Crawl tiles (24x24 on screen)
  -g graphics, -t double-wide tiles, -b32 = 32x32 sheet, -s no smoothing (avoids pink edges), -n1 one window.

## Tile mapping
    python3 -I tools/make_tiles.py --install
- Builds `build/tiles/32x32.bmp` + `32x32.png` (sheet) and `graf-dvg.prf` (mapping); `--install` copies
  them into `third_party/zangband/lib`.
- `build/tiles/report.tsv` says how each monster/item/terrain/field was matched;
  `build/tiles/review-*.png` are contact sheets for checking by eye.
- Fix a bad match: add a line to `tools/overrides.txt` (e.g. `R:Smaug the Golden = monster/dragons/golden_dragon`).
  Bigger rules live in `tools/tables.py`.
- Match order for monsters: override > exact Crawl name > tail of the name > word table > default per symbol.
  People (p/h/t) without an exact match are built from Crawl paper-doll parts (base + body + weapon + hat).
  Fallback tiles get recoloured when the name has a colour word ("White jelly").
- Floors/walls get 3 tiles each (normal, remembered-dark, torch-lit) for the engine's lighting.
- Spell bolts are our own simple glow shapes in the 16 game colours (Crawl bolts don't match Zangband's 5 directions).
- Player: 11 classes x 31 races at rows 36-46 (VARIABLE_PLAYER_GRAPH), Crawl body + class gear.

## Engine changes (third_party/zangband/src)
- `z-config.h`: VARIABLE_PLAYER_GRAPH on (player tile by race/class).
- `maid-grf.c`: dark/lit floor tiles also in 32x32 mode; fixed the stale player-graph code (missing `;`, `p_ptr->rp.*`).
- `maid-x11.c`: fast colour path on TrueColor displays (sheet loaded in 3 s instead of minutes); BMP B,G,R order fix.
- `main-x11.c`: transparency check used `arg_graphics` instead of `use_graphics`.
- `wizard2.c`: debug jump (Ctrl-A j) works before the dungeon was visited.
- `zborg9.c`, `zborg8.c`, `zborg1.c`, `main.c`: borg watch mode (below).

## Watching the borg play (desktop)
    tools/watch-bot.sh            # one move every 250 ms; tools/watch-bot.sh 100 for faster
Zangband 2.7.5 ships the APW borg (zborg*.c, Ctrl-Z in game). Watch mode (`ZANG_BOT=1`, set by
the script) wraps it: `watch_inkey_hack` answers the birth screens (`*` random sex/race/class/realms,
default stat weights, a random `get_table_name` name), then starts the borg; the borg's pause per
action is `ZANG_BOT_DELAY` ms instead of `delay_factor^3`. Its "# ..." notes go through
`watch_friendly()` (skip list + plain-words table) into the thoughts window (term 1, `-n2`).
On death a line goes to `~/.angband/ZAngband/bot-runs.txt` (the user dir), the death screens are skipped and the game exits;
the script starts the next run when the log grew (no new line = the player quit, so it stops).
Savefile is `1000.Bot`, so other characters are untouched; using the borg marks it unscored.
Keys: `+`/`-` speed, any other key pauses (player has control), Ctrl-Z resumes (dungeon.c calls `borg_watch_resume`; an inkey hook cannot see keys typed while the game waits).
`ZANG_BOT_NOTES=1` prints every raw borg note to stderr (for tuning the table).
Test on Xephyr :5 with `-screen 1000x820` so both windows fit; move the pointer into the
game window first (XTest keys go where the pointer is, there is no window manager).

## Testing on the desktop without touching other windows
    Xephyr :5 -screen 1000x620 -ac -no-host-grab &      # nested X display
    (cd third_party/zangband && DISPLAY=:5 ANGBAND_X11_FONT_0=12x24 ./zangband -g -t -mx11 -- -b32 -s -n1 &)
    tools/xtest.sh shot.png 'keys{Return}{ctrl+a}'     # type into :5 and screenshot it
Debug: Ctrl-A then j (jump to level), m (map), w (light level), d (detect). Test character only.

## Android app (android/)
    tools/prepare_android_assets.sh                 # copy lib/ data + tiles-alpha.png into the app
    cd android && nice ./gradlew --offline --no-daemon assembleDebug
    # -> android/app/build/outputs/apk/debug/app-debug.apk
- C bridge: `android/app/src/main/cpp/main-android.c` (+ CMakeLists.txt that compiles third_party/zangband/src).
  The game runs on its own thread; each screen refresh copies the term buffer into a frame the Kotlin
  `GameView` draws. Taps travel (BFS over the remembered map, stops on `disturb()` via `travel_disturbed`),
  long-press describes a square, `nativeSave` saves quietly at the command prompt (on app pause).
- Kotlin: `Game.kt` (JNI), `MainActivity.kt` (action bar, menus, data install), `GameView.kt` (map/text drawing, touch).
- Android prefs: `lib/pref/pref-and.prf` (center_player, no disturb_panel), `graf-and.prf` (loads graf-dvg.prf).
- Needs build-tools 36.0.0 (AGP 9.2.1). Savefile: files/lib/save/1000.PLAYER.

## Testing the C side without a phone
    tools/jnitest/build.sh                         # desktop build of the same bridge as a JNI library
    cd tools/jnitest && javac -d classes src/com/zangtiles/*.java
    java -cp classes com.zangtiles.Harness out/libzangband.so <lib dir copy> ../../build/tiles/tiles-alpha.png <outdir> 'k:\n' shot:title tapr:-8,4 shot:walk save
Steps: k:<keys> (\e Esc, \n Enter), tap:x,y, tapr:dx,dy (relative to player), look:x,y / look:r1,r0, save, ctx, shot:name.

## How tiles plug in
- Zangband's "David Gervais" mode is a 32x32 tile mode: it loads `lib/xtra/graf/32x32.bmp`
  and the mapping `lib/pref/graf-dvg.prf`. Neither file ships with the game, so we generate both.
- Mapping lines: `R:<monster>:0xRR/0xCC`, `K:<object kind>:...`, `F:<feature>:...`, `S:...`
  where attr = 0x80 + tile row and char = 0x80 + tile column in the sheet (see `graf-new.prf` for the 16x16 version).

## Licences
- Zangband: Moria/Angband licence, which is non-free (you can't sell it). Fine for personal use.
- Crawl tiles: CC0. Do NOT mix in Denzi's tiles (CC-BY-SA).

## Phone testing (Galaxy A15, 0.2.0)

Install and drive over Wi-Fi adb: `adb connect 192.168.0.22:<port>` (the phone was already
paired; `adb pair` failed but connect worked). `adb exec-out screencap -p > x.png` for
screenshots, `adb shell input tap X Y` / `input keyevent 66` (Enter) to play.

Problems found only on the real phone, all fixed:
- seccomp kills `setregid()`: SAFE_SETUID is off on `__ANDROID__` (z-config.h).
- aapt drops dotfiles, so `.keep` never reaches the APK: AssetInstaller creates
  apex/bone/data/info/save/user itself.
- SAVEFILE_MUTABLE renamed the savefile to the character's name: off on Android (files.c),
  so it is always lib/save/1000.PLAYER.
- Saving only ran at the command prompt; now any time a character is in play.
- Bar buttons stole hardware-key focus; text menus over the map are cropped and
  spaced out to finger-sized rows; shops get Buy/Sell/Examine/Next/Leave buttons.

## 0.2.1: readable lists

- One-column lists (inventory, shops, spell lists) are reflowed by GameView.drawReflow at a
  bigger size (~9dp per character, pinch in a menu to change; saved in prefs "view"):
  label + name on the left, number columns right-aligned with their gaps evenly squeezed,
  long names wrapped. Multi-column screens (birth menus, character sheet) keep the
  80-column layout. A "1)" inside "(Page 1)" is not a label: labels count only at line start.
- Shop help lines ("You may: ESC) ...") are hidden; the buttons do the same.
- CTX_UNDER 3 = standing on a shop door -> "Enter" button (steps off and back on, using
  CTX_FREEDIR, an empty neighbour direction from the C side). There is no enter-store key.

## 0.3.0: chiptune sound effects
- `python3 -I tools/make_sfx.py [--preview]` synthesises 64 NES-style effects (pulse, triangle,
  15-bit LFSR noise, 16 volume steps) into `build/sfx/<SOUND_id>-<name>.wav`;
  `tools/prepare_android_assets.sh` copies them to `assets/sfx/`. Tweak a sound by editing its
  line in `SOUNDS` (keys are SOUND_* values from defines.h).
- Engine: the game already calls `sound()` for player hits/misses/kills, doors, potions, wands,
  shops and monster melee (via `rbm_info[].sound`). Added: `SOUND_HURT` (65, a monster's plain
  hit on you, melee1.c), `SOUND_CAST` (66, cmd5.c), and `monster_spell_sound()` in mspells1.c
  (breath / bolt / summon / heal / curse for every monster spell).
- Bridge: TERM_XTRA_SOUND -> `Game.onSound(id)` -> `Sfx.play` (SoundPool, 6 streams, same sound
  at most every 70 ms). Sound id 0 (plain messages) has no file and is ignored.
- Mute: More -> "Sound: on/off", remembered in prefs "view"/"sound".
- jnitest's Game.java logs `[snd] id` lines, handy to check which sounds an action makes.

## 0.3.1: picking things up
- With `always_pickup` on (the default), `g` means "stay WITHOUT picking up" and `,` picks up,
  so the Pick up button now sends `,`. Stepping onto an item asks "Pick up X? [y/n/k]";
  the Yes/No bar now matches any "[y/n" prompt.

## 0.3.2: corpse tiles
- The engine's `set_corpse_size()` adds 1-6 to a corpse/skeleton field's tile column by monster
  size (old tile sets had 7 corpse pictures in a row). make_tiles.py now gives both fields
  7 tiles in a row, shrinking the picture for small monsters (`CORPSE_SCALE`). Before, corpses
  showed the next tiles along the sheet, often potions.
- AssetInstaller now re-copies lib/ whenever the app's versionCode changes, so prf and help
  changes reach phones that already have the game.

## 0.3.3: spell animations
- `delay_factor` is 0 in every savefile, which skipped all bolt/ball/breath animations (the bridge
  only publishes a frame on a non-zero TERM_XTRA_DELAY). main-android.c sets it to 3 (27 ms per
  step) once a game is loaded, if it is 0.
- `print_rel()` (maid-grf.c) queued the effect tile as both the top and the terrain layer, so
  effects showed on black squares; it now keeps the terrain already on screen.
- In tile modes `spell_color()` returns Adam Bolt sheet slots (0 fire, 1 cold, 2 elec, 3 poison,
  4 acid/water, 5 disenchant, 6 light, 7 dark/nether, 8 shards, 9 sound/force, 11 plasma, 12 nexus,
  14 mana, 15 missiles), not terminal colours: `BOLT_RGB` in make_tiles.py follows that. Balls are
  full-tile flame patches so a breath reads as one cloud; bolts run edge to edge.
- Harness: `zoom:name,cols,rows[,cell]` close-up around the player, and
  `burst:name,ms,cols,rows,keys` saves every new frame while an animation plays.
  Staging scenes: Ctrl-A debug commands (`0<r_idx>\n` then Ctrl-A `n` summons a monster next to
  you, `j` jump, `e` edit stats/exp, `p` phase door, `w` light level). Wake monsters with `+<dir>`.
