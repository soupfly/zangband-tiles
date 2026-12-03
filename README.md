# Zangband Tiles

The classic roguelike **Zangband** (2.7.5pre1) for Android phones, with tap controls,
32×32 graphics from the **Dungeon Crawl Stone Soup** tile set, and chiptune sound effects.

<p>
  <img src="docs/town.png" width="240" alt="The town on a phone">
  <img src="docs/dungeon.png" width="240" alt="A dungeon corridor">
  <img src="docs/shop.png" width="240" alt="A shop's item list">
</p>

## Epic moments

<p>
  <img src="docs/surrounded.png" width="240" alt="Surrounded by Smaug, a Balrog and two great dragons">
  <img src="docs/smaug-fire.png" width="240" alt="Smaug the Golden breathing fire">
  <img src="docs/lightning.png" width="240" alt="A great storm wyrm's lightning breath">
</p>

*Surrounded by Smaug, a Balrog and two great dragons; Smaug the Golden breathes fire;
a great storm wyrm unleashes its lightning.* Breath, bolts and balls are animated in the
spell's colour (staged on the desktop test harness with debug commands).

**New to Zangband?** Read the [player's guide](docs/GUIDE.md): controls, making a character,
the town, the dungeons and how to stay alive, all the way to the Serpent of Chaos.

## Features

- **Graphics:** every monster, item, terrain type and trap is drawn with a Crawl tile (about
  6,000 to choose from), matched by name by `tools/make_tiles.py`. People without an exact match
  are built from Crawl's paper-doll parts, and your character's tile follows race and class.
- **Tap controls:**
  - tap a square to walk there; travel stops when a monster shows up
  - long-press to look at something
  - tap yourself for a menu of what you can do here
  - tap an inventory or shop line for that item's actions
- **Context buttons:** the bottom bar changes with the situation (Go down, Open, Pick up, Enter,
  Yes/No, Buy/Sell…), and **More** lists every other command.
- **Readable menus:** inventory, shop and spell lists are laid out in large text sized for a
  phone. Pinch to change the text size.
- **Chiptune sound:** 64 NES-style effects for fighting, monster attacks and spells, magic,
  items, doors, shops, level-ups and death, all made by `tools/make_sfx.py`. Mute it in More.
- **Saves itself** whenever you leave the app.
- A hardware keyboard works too, using Zangband's normal keys.

## Watch a bot play (Linux desktop)

```bash
tools/watch-bot.sh        # one move every 1/4 second; tools/watch-bot.sh 100 is faster
```

Zangband's built-in borg plays a random character with the Crawl tiles: it shops, explores,
fights, rests and recalls on its own. A second window shows what it's thinking ("Shooting at the
Small kobold", "Resting to heal"). When it dies, a line is added to
`~/.angband/ZAngband/bot-runs.txt` and a new character starts. In the game window, **+** and **-**
change the speed, any other key pauses it and gives you control, and **Ctrl-Z** lets it carry on.
Build the desktop game first (see [NOTES.md](NOTES.md)). The bot plays as "Bot", so your own
characters aren't touched.

## Install

Build the APK as shown below, then install it on the phone with
`adb install app-debug.apk`, or copy the file to the phone, open it and allow installing.
It needs Android 8.0 or newer on a 64-bit ARM phone.

## Building

You need the Android SDK with NDK 27.3 and CMake 3.22, build-tools 36, JDK 17, Python 3 and Pillow.

```bash
# 1. Match Zangband's monsters/items to Crawl tiles (builds build/tiles/ and lib/pref/graf-dvg.prf)
python3 -I tools/make_tiles.py --install

# 2. Make the sound effects (build/sfx/)
python3 -I tools/make_sfx.py

# 3. Copy the game data, tile sheet and sounds into the app
tools/prepare_android_assets.sh

# 4. Build
cd android && ./gradlew assembleDebug
# -> android/app/build/outputs/apk/debug/app-debug.apk
```

Everything needed is in the repo: `third_party/crawl-tiles/` holds the individual PNGs
from the "Dungeon Crawl Stone Soup Full" set on OpenGameArt.

## How it works

| Part | Where |
|---|---|
| Zangband engine (C), with Debian's fixes and a few changes for tiles, sound and Android | `third_party/zangband/src` |
| JNI bridge: runs the game on its own thread, hands screen frames and sounds to Kotlin, takes keys and taps | `android/app/src/main/cpp/main-android.c` |
| App: drawing, touch, the action bar, menus, sound | `android/app/src/main/java/com/zangtiles/` |
| Tile matcher (name tables, overrides, paper dolls, lighting variants) | `tools/make_tiles.py`, `tools/tables.py`, `tools/overrides.txt` |
| Sound synthesiser (pulse, triangle and noise channels, standard library only) | `tools/make_sfx.py` |
| Desktop test harness for the C side (no phone needed) | `tools/jnitest/` |

The game also runs on a Linux desktop with the same tiles:

<img src="docs/desktop.png" width="480" alt="Zangband on the desktop with Crawl tiles">

[NOTES.md](NOTES.md) has the full working notes: desktop build, how tiles plug into the
engine, every engine change, testing tips and known gotchas.

### Fixing a tile

If a monster or item has the wrong picture, add a line to `tools/overrides.txt`, for example

```
R:Smaug the Golden = monster/dragons/golden_dragon
```

then repeat steps 1, 3 and 4 above. `build/tiles/report.tsv` shows how every name was matched,
and `build/tiles/review-*.png` are contact sheets for checking by eye.

## Credits and licences

- **Zangband** © Robert A. Koeneke, James E. Wilson, Ben Harrison, Steven Fuerst, Robert Ruehlmann,
  Tim Baker and many others, under the Zangband/Angband licence, which allows free
  redistribution but **not for profit**. See `third_party/debian/copyright`. Debian's packaging
  fixes are included.
- **Lua 4** (bundled with Zangband) © TeCGraf, PUC-Rio, under the Lua licence.
- **Dungeon Crawl Stone Soup tiles**: CC0 (public domain), from
  [OpenGameArt](https://opengameart.org/content/dungeon-crawl-32x32-tiles). See
  `third_party/crawl-tiles/*/LICENSE.txt`.
- The Android app, tools and sound effects in this repo are new work made for this port.

This app is free and must stay that way under the Zangband licence.
