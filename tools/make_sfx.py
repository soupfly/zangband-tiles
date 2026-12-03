#!/usr/bin/env python3
"""Make the game's chiptune sound effects (NES-style pulse, triangle and noise).

    python3 -I tools/make_sfx.py            # writes build/sfx/<id>-<name>.wav
    python3 -I tools/make_sfx.py --preview  # also build/sfx/preview.wav (all of them, in a row)

The number in each file name is the game's SOUND_* value (defines.h), which the
app uses to pick the file. Standard library only.
"""
import math
import os
import random
import struct
import sys
import wave

RATE = 22050
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "build", "sfx")


# ---------------------------------------------------------------- voices

def note(n):
    """MIDI note number -> Hz (69 = A4)."""
    return 440.0 * 2 ** ((n - 69) / 12.0)


def _env(i, count, v0, v1):
    v = v0 + (v1 - v0) * i / max(1, count - 1)
    return round(v * 15) / 15.0          # 16 volume steps, like the NES


def pulse(f0, f1, dur, v0=0.8, v1=0.0, duty=0.5, vib=0.0, vib_hz=12.0, curve=1.0):
    """Square wave sliding from f0 to f1 Hz. curve>1 slides slowly then fast."""
    count = int(dur * RATE)
    out, ph = [], 0.0
    for i in range(count):
        t = i / max(1, count - 1)
        f = f0 + (f1 - f0) * t ** curve
        if vib:
            f *= 1 + vib * math.sin(2 * math.pi * vib_hz * i / RATE)
        ph = (ph + f / RATE) % 1.0
        out.append((1.0 if ph < duty else -1.0) * _env(i, count, v0, v1))
    return out


def tri(f0, f1, dur, v0=1.0, v1=0.0, vib=0.0, vib_hz=8.0):
    """NES triangle: 32-step staircase."""
    count = int(dur * RATE)
    out, ph = [], 0.0
    for i in range(count):
        f = f0 + (f1 - f0) * i / max(1, count - 1)
        if vib:
            f *= 1 + vib * math.sin(2 * math.pi * vib_hz * i / RATE)
        ph = (ph + f / RATE) % 1.0
        step = int(ph * 32)
        level = step if step < 16 else 31 - step
        out.append((level / 7.5 - 1.0) * _env(i, count, v0, v1))
    return out


def noise(p0, p1, dur, v0=0.8, v1=0.0, short=False):
    """NES noise: 15-bit LFSR clocked at a rate set by the 'period' (1 = hiss .. 64 = rumble)."""
    count = int(dur * RATE)
    out, reg, acc = [], 1, 0.0
    tap = 6 if short else 1
    for i in range(count):
        p = p0 + (p1 - p0) * i / max(1, count - 1)
        acc += 1.0
        while acc >= p:
            acc -= p
            bit = (reg ^ (reg >> tap)) & 1
            reg = (reg >> 1) | (bit << 14)
        out.append((1.0 if reg & 1 else -1.0) * _env(i, count, v0, v1))
    return out


def rest(dur):
    return [0.0] * int(dur * RATE)


def seq(*parts):
    out = []
    for p in parts:
        out.extend(p)
    return out


def mix(*parts):
    """Play parts at the same time. A part can be (delay_seconds, samples)."""
    tracks = []
    for p in parts:
        if isinstance(p, tuple):
            tracks.append((int(p[0] * RATE), p[1]))
        else:
            tracks.append((0, p))
    n = max(d + len(s) for d, s in tracks)
    out = [0.0] * n
    for d, s in tracks:
        for i, v in enumerate(s):
            out[d + i] += v
    return out


def arp(notes, step, duty=0.5, v0=0.7, v1=0.3, wave="pulse", tail=0.0):
    """Notes one after another; each decays from v0 to v1. The last lasts `tail` longer."""
    out = []
    for k, n in enumerate(notes):
        d = step + (tail if k == len(notes) - 1 else 0.0)
        if n is None:
            out += rest(d)
        elif wave == "tri":
            out += tri(note(n), note(n), d, v0, v1)
        else:
            out += pulse(note(n), note(n), d, v0, v1 if k < len(notes) - 1 else 0.0, duty)
    return out


# ---------------------------------------------------------------- the sounds
# Keys are SOUND_* values from third_party/zangband/src/defines.h

C4, D4, E4, F4, G4, A4, B4 = 60, 62, 64, 65, 67, 69, 71
C5, D5, E5, F5, G5, A5, B5 = 72, 74, 76, 77, 79, 81, 83
C6, E6, G6 = 84, 88, 91

SOUNDS = {
    # --- the player fights
    1: ("hit", lambda: mix(noise(3, 12, 0.07, 0.9, 0), pulse(420, 110, 0.09, 0.8, 0, 0.5))),
    2: ("miss", lambda: mix(noise(1, 2, 0.08, 0.35, 0), pulse(900, 1500, 0.06, 0.25, 0, 0.125))),
    5: ("kill", lambda: seq(mix(noise(4, 30, 0.12, 1, 0), pulse(300, 60, 0.12, 0.7, 0)),
                            arp([G5, C5], 0.05, 0.25, 0.5, 0.2))),
    30: ("kill-undead", lambda: seq(mix(noise(2, 20, 0.12, 0.9, 0, short=True), pulse(600, 90, 0.14, 0.6, 0, 0.125)),
                                    arp([E5, B4], 0.05, 0.125, 0.5, 0.2))),
    31: ("kill-unique", lambda: seq(mix(noise(4, 40, 0.18, 1, 0), pulse(300, 50, 0.18, 0.7, 0)),
                                    arp([C5, E5, G5, C6], 0.06, 0.5, 0.6, 0.4, tail=0.15))),
    10: ("shoot", lambda: mix(noise(1, 6, 0.1, 0.6, 0), pulse(1400, 500, 0.1, 0.4, 0, 0.25))),
    15: ("hit-wall", lambda: mix(noise(20, 50, 0.08, 0.9, 0), tri(110, 60, 0.08, 1, 0))),
    59: ("monster-pain", lambda: pulse(900, 500, 0.1, 0.5, 0.1, 0.25, vib=0.06, vib_hz=30)),
    3: ("monster-flees", lambda: arp([E5, C5, A4, F4], 0.035, 0.25, 0.45, 0.2)),

    # --- monsters attack you
    65: ("hurt", lambda: mix(noise(10, 40, 0.13, 1, 0), pulse(240, 70, 0.14, 0.8, 0, 0.5))),
    35: ("bite", lambda: seq(mix(noise(2, 8, 0.04, 0.9, 0), pulse(700, 250, 0.04, 0.6, 0, 0.25)), rest(0.03),
                             mix(noise(2, 8, 0.05, 0.9, 0), pulse(650, 200, 0.05, 0.6, 0, 0.25)))),
    36: ("claw", lambda: seq(noise(1, 3, 0.035, 0.7, 0), rest(0.015), noise(1, 3, 0.035, 0.7, 0),
                             rest(0.015), noise(1, 4, 0.05, 0.7, 0))),
    44: ("touch", lambda: pulse(500, 700, 0.08, 0.4, 0, 0.125, vib=0.05)),
    45: ("sting", lambda: mix(pulse(1800, 3200, 0.07, 0.5, 0, 0.125), noise(1, 1, 0.03, 0.3, 0))),
    46: ("crush", lambda: mix(noise(30, 64, 0.3, 1, 0), pulse(160, 40, 0.3, 0.7, 0, 0.5, curve=0.5))),
    47: ("slime", lambda: pulse(180, 90, 0.22, 0.6, 0, 0.5, vib=0.25, vib_hz=18)),
    48: ("wail", lambda: pulse(900, 400, 0.5, 0.5, 0, 0.25, vib=0.04, vib_hz=7)),
    61: ("moan", lambda: pulse(300, 200, 0.4, 0.5, 0, 0.5, vib=0.05, vib_hz=6)),
    62: ("show", lambda: arp([C5, None, C5, F5], 0.05, 0.25, 0.4, 0.2)),
    56: ("monster-wakes", lambda: arp([B5, E6], 0.04, 0.125, 0.4, 0.3)),
    64: ("explode", lambda: mix(noise(8, 64, 0.55, 1, 0), tri(120, 40, 0.4, 1, 0))),

    # --- monster spells
    37: ("monster-spell", lambda: arp([E5, C5, A4], 0.05, 0.125, 0.4, 0.2, tail=0.05)),
    38: ("summon", lambda: mix(arp([A4, C5, D5 + 1, A5], 0.07, 0.25, 0.45, 0.25, tail=0.15),
                              tri(note(45), note(45), 0.43, 0.8, 0, vib=0.03))),
    39: ("breath", lambda: mix(noise(3, 24, 0.55, 1, 0.1), noise(40, 64, 0.55, 0.5, 0))),
    40: ("bolt", lambda: mix(noise(1, 10, 0.25, 0.6, 0), pulse(1200, 150, 0.25, 0.5, 0, 0.25))),
    41: ("monster-heals", lambda: arp([A4, C5, E5], 0.06, 0.5, 0.35, 0.15, wave="tri", tail=0.06)),
    42: ("monster-curse", lambda: pulse(140, 100, 0.35, 0.6, 0, 0.5, vib=0.08, vib_hz=14)),
    43: ("evil", lambda: mix(pulse(note(40), note(40), 0.6, 0.45, 0, 0.5),
                            pulse(note(46), note(46), 0.6, 0.35, 0, 0.25, vib=0.01),
                            tri(note(28), note(28), 0.6, 1, 0))),
    14: ("teleport-other", lambda: pulse(2200, 200, 0.3, 0.5, 0, 0.25, vib=0.1, vib_hz=40)),
    29: ("rocket", lambda: seq(mix(noise(1, 6, 0.2, 0.5, 0.8), pulse(300, 1200, 0.2, 0.3, 0.3, 0.125)),
                               mix(noise(8, 64, 0.45, 1, 0), tri(110, 40, 0.35, 1, 0)))),

    # --- your magic and items
    66: ("cast", lambda: mix(arp([C5, E5, G5, C6], 0.035, 0.125, 0.4, 0.2),
                            (0.1, pulse(800, 2000, 0.15, 0.35, 0, 0.25, vib=0.05, vib_hz=30)))),
    12: ("zap", lambda: pulse(1600, 300, 0.2, 0.55, 0, 0.125, vib=0.08, vib_hz=35)),
    55: ("fail", lambda: seq(pulse(220, 200, 0.1, 0.55, 0.4, 0.5), pulse(160, 110, 0.18, 0.55, 0, 0.5))),
    54: ("cant", lambda: pulse(110, 110, 0.1, 0.5, 0.3, 0.5)),
    8: ("study", lambda: arp([C6, G5, E6, C6, G6], 0.04, 0.125, 0.4, 0.2, tail=0.05)),
    11: ("quaff", lambda: seq(tri(250, 450, 0.06, 1, 0.3), rest(0.03), tri(280, 500, 0.06, 1, 0.3),
                              rest(0.03), tri(320, 600, 0.08, 1, 0))),
    16: ("eat", lambda: seq(noise(6, 14, 0.06, 0.7, 0), rest(0.05), noise(6, 14, 0.06, 0.7, 0))),
    25: ("read-scroll", lambda: seq(noise(1, 2, 0.1, 0.25, 0.1), arp([G5, C6, E6], 0.05, 0.125, 0.35, 0.15))),
    9: ("teleport", lambda: pulse(200, 2400, 0.35, 0.5, 0.1, 0.25, vib=0.12, vib_hz=40, curve=1.5)),
    24: ("teleport-level", lambda: seq(pulse(150, 1500, 0.3, 0.5, 0.2, 0.5, vib=0.1, vib_hz=30),
                                       pulse(300, 3000, 0.3, 0.4, 0, 0.25, vib=0.1, vib_hz=40))),
    33: ("heal", lambda: arp([C5, E5, G5], 0.06, 0.5, 0.35, 0.15, wave="tri", tail=0.06)),
    34: ("full-heal", lambda: arp([C5, E5, G5, C6, E6], 0.06, 0.5, 0.35, 0.15, wave="tri", tail=0.1)),
    57: ("invulnerable", lambda: mix(arp([C6, G6, C6, G6, C6, G6], 0.045, 0.125, 0.35, 0.2),
                                    tri(note(48), note(60), 0.27, 0.8, 0))),

    # --- moving about
    22: ("open-door", lambda: mix(pulse(140, 280, 0.2, 0.35, 0.1, 0.25, vib=0.08, vib_hz=20), noise(30, 30, 0.05, 0.3, 0))),
    23: ("close-door", lambda: mix(noise(25, 60, 0.1, 1, 0), tri(90, 50, 0.1, 1, 0))),
    21: ("dig", lambda: seq(mix(noise(1, 3, 0.05, 0.7, 0, short=True), pulse(1800, 1700, 0.07, 0.4, 0, 0.125)),
                            rest(0.06), mix(noise(1, 3, 0.05, 0.7, 0, short=True), pulse(1700, 1600, 0.07, 0.4, 0, 0.125)))),
    4: ("drop", lambda: mix(tri(200, 90, 0.06, 1, 0), noise(12, 30, 0.04, 0.4, 0))),
    58: ("fall", lambda: seq(pulse(1000, 60, 0.6, 0.5, 0.3, 0.5, curve=0.6), mix(noise(30, 64, 0.15, 1, 0), tri(80, 40, 0.15, 1, 0)))),
    28: ("warning", lambda: seq(*([pulse(note(B5), note(B5), 0.07, 0.4, 0.4, 0.25),
                                   pulse(note(F5), note(F5), 0.07, 0.4, 0.4, 0.25)] * 2))),

    # --- shops
    17: ("shopkeeper-happy", lambda: arp([C5, G5], 0.06, 0.5, 0.35, 0.2)),
    18: ("shopkeeper-ok", lambda: arp([E5, E5], 0.06, 0.5, 0.3, 0.2)),
    19: ("shopkeeper-grumpy", lambda: arp([E5, C5], 0.07, 0.5, 0.3, 0.2)),
    20: ("shopkeeper-angry", lambda: pulse(130, 100, 0.2, 0.45, 0, 0.5, vib=0.1, vib_hz=20)),
    26: ("buy", lambda: arp([B5, E6], 0.06, 0.5, 0.5, 0.3, tail=0.15)),
    27: ("sell", lambda: arp([E6, B5, E6], 0.05, 0.5, 0.45, 0.3, tail=0.1)),

    # --- your items get wrecked
    50: ("burnt", lambda: mix(noise(1, 4, 0.3, 0.5, 0), pulse(300, 900, 0.2, 0.2, 0, 0.125, vib=0.2))),
    51: ("dissolved", lambda: noise(2, 2, 0.3, 0.45, 0, short=True)),
    52: ("zapped", lambda: seq(*([noise(1, 1, 0.025, 0.7, 0), rest(0.02)] * 4))),
    53: ("shattered", lambda: mix(noise(1, 2, 0.15, 0.6, 0, short=True), pulse(2600, 2000, 0.12, 0.3, 0, 0.125))),
    60: ("destroyed", lambda: noise(6, 30, 0.15, 0.7, 0)),

    # --- big moments
    6: ("level-up", lambda: mix(arp([C5, E5, G5, C6, G5, C6, E6], 0.07, 0.5, 0.55, 0.3, tail=0.25),
                               arp([C4 - 12, C4 - 12, G4 - 12, C4], 0.14, 0.5, 0.9, 0.5, wave="tri", tail=0.25))),
    7: ("death", lambda: mix(arp([G4, F4 + 1, F4, E4], 0.3, 0.5, 0.5, 0.3, tail=0.5),
                            arp([C4 - 12, B4 - 24, A4 - 24 + 1, A4 - 24], 0.3, 0.5, 0.9, 0.6, wave="tri", tail=0.5))),
    32: ("quest-done", lambda: mix(arp([G4, C5, E5, G5, None, E5, G5], 0.09, 0.5, 0.55, 0.35, tail=0.3),
                                  arp([C4 - 12, None, C4 - 12, None, G4 - 24, None, C4 - 12], 0.09, 0.5, 0.9, 0.5, wave="tri", tail=0.3))),
    49: ("winner", lambda: mix(arp([C5, C5, C5, C5, G4 + 1, A4 + 1, C5, None, A4 + 1, C5], 0.11, 0.5, 0.55, 0.35, tail=0.5),
                              arp([C4 - 12] * 4 + [G4 - 24 + 1, A4 - 24 + 1, C4 - 12, None, A4 - 24 + 1, C4 - 12], 0.11, 0.5, 0.9, 0.5, wave="tri", tail=0.5))),
}


# ---------------------------------------------------------------- output

def finish(samples):
    peak = max(1e-9, max(abs(v) for v in samples))
    gain = 0.7 / peak if peak > 0.7 else 1.0
    fade = int(0.004 * RATE)
    out = []
    for i, v in enumerate(samples):
        if i >= len(samples) - fade:
            v *= (len(samples) - i) / fade
        out.append(int(max(-1.0, min(1.0, v * gain)) * 32767))
    return out


def write_wav(path, samples):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(struct.pack("<%dh" % len(samples), *samples))


def main():
    random.seed(1)
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".wav"):
            os.remove(os.path.join(OUT, f))
    preview = []
    for sid in sorted(SOUNDS):
        name, make = SOUNDS[sid]
        s = finish(make())
        write_wav(os.path.join(OUT, "%d-%s.wav" % (sid, name)), s)
        preview += s + [0] * int(0.35 * RATE)
    if "--preview" in sys.argv:
        write_wav(os.path.join(OUT, "preview.wav"), preview)
    print("%d sounds in %s" % (len(SOUNDS), OUT))


if __name__ == "__main__":
    main()
