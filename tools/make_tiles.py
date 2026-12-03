#!/usr/bin/env python3
"""Build a Zangband 32x32 tile sheet + mapping file from Dungeon Crawl tiles.

Outputs (in build/tiles/):
  32x32.bmp      the tile sheet Zangband loads (lib/xtra/graf/32x32.bmp)
  32x32.png      same sheet as PNG
  tiles-alpha.png  sheet with real transparency, used by the Android app
  graf-dvg.prf   the mapping Zangband loads in 32x32 mode (lib/pref/graf-dvg.prf)
  report.tsv     how every monster/item/terrain was matched
  review-*.png   contact sheets for checking matches by eye

Usage: python3 -I tools/make_tiles.py [--install]
  --install  also copies the sheet and mapping into third_party/zangband/lib
"""
import math
import os
import random
import re
import shutil
import sys

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import tables as T  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CRAWL = os.path.join(ROOT, 'third_party', 'crawl-tiles', 'Dungeon Crawl Stone Soup Full')
ZANG = os.path.join(ROOT, 'third_party', 'zangband')
OUT = os.path.join(ROOT, 'build', 'tiles')
OVERRIDES = os.path.join(ROOT, 'tools', 'overrides.txt')

TILE = 32
COLS = 64
KEY = (255, 0, 255)          # transparent colour; pixel (0,0) of the sheet
PLAYER_ROW0 = 36             # VARIABLE_PLAYER_GRAPH: attr 164+class -> row 36+class
PLAYER_ROWS = range(PLAYER_ROW0, PLAYER_ROW0 + 11)


# ---------------------------------------------------------------- game data
def read_info(name):
    """Parse a lib/edit/*_info.txt file into a list of dicts."""
    out, cur = [], None
    with open(os.path.join(ZANG, 'lib', 'edit', name), encoding='latin-1') as f:
        for line in f:
            line = line.rstrip('\n')
            if line.startswith('N:'):
                idx, nm = line[2:].split(':', 1)
                cur = {'idx': int(idx), 'name': nm, 'flags': set()}
                out.append(cur)
            elif cur is None:
                continue
            elif line.startswith('G:'):
                parts = line[2:].split(':')
                cur['char'] = parts[0] if parts[0] else ':'
                cur['color'] = parts[-1]
            elif line.startswith('I:') and name == 'k_info.txt':
                tv, sv = line[2:].split(':')[:2]
                cur['tval'], cur['sval'] = int(tv), int(sv)
            elif line.startswith('I:') and name == 't_info.txt':
                cur['flags'] |= {w.strip() for w in line[2:].split('|')}
            elif line.startswith('F:'):
                cur['flags'] |= {w.strip() for w in line[2:].split('|')}
    return out


# ------------------------------------------------------------- tile index
class TileIndex:
    def __init__(self, root):
        self.root = root
        self.paths = {}       # 'monster/animals/rat' -> abs path
        self.by_stem = {}     # 'rat' -> ['monster/animals/rat', ...]
        for d, _, files in os.walk(root):
            for f in files:
                if not f.endswith('.png'):
                    continue
                rel = os.path.relpath(os.path.join(d, f), root)[:-4]
                self.paths[rel] = os.path.join(d, f)
        for rel in sorted(self.paths, key=self._rank):
            for stem in self._stems(rel.split('/')[-1]):
                self.by_stem.setdefault(stem, []).append(rel)

    @staticmethod
    def _rank(rel):
        # Prefer "_new" art, then lower numbers, then shorter paths.
        return (rel.endswith('_old'), len(rel.split('/')), rel)

    @staticmethod
    def _stems(base):
        s = {base}
        b = re.sub(r'_(new|old)$', '', base)
        s.add(b)
        s.add(re.sub(r'_?\d+$', '', b))
        s.add(re.sub(r'_?\d+$', '', base))
        return s

    def resolve(self, ref, folder=''):
        """Turn a table reference into a tile path, or None."""
        if ref is None:
            return None
        if ref in self.paths:
            return ref
        for suffix in ('_new', '_1', '_0', '_1_new', '_0_new', '1'):
            if ref + suffix in self.paths:
                return ref + suffix
        if '/' in ref:
            folder, ref = ref.rsplit('/', 1)
        for rel in self.by_stem.get(ref, []):
            if rel.startswith(folder):
                return rel
        return None


def norm(s):
    s = s.lower().replace("'s ", ' ').replace("'", '')
    s = re.sub(r'[^a-z0-9]+', '_', s)
    return s.strip('_')


# ----------------------------------------------------------- matching
def load_overrides():
    """overrides.txt lines:  R:<name or idx> = <tile>  (also K:, F:, T:)."""
    ov = {}
    if not os.path.exists(OVERRIDES):
        return ov
    with open(OVERRIDES) as f:
        for line in f:
            line = line.split('#', 1)[0].strip()
            if not line or '=' not in line:
                continue
            key, val = (x.strip() for x in line.split('=', 1))
            kind, what = key.split(':', 1)
            ov[(kind.strip(), what.strip().lower())] = val
    return ov


def person(m, idx):
    """Build a person from Crawl paper-doll parts based on words in the name."""
    low = ' ' + m['name'].lower() + ' '
    base = 'human_male'
    if m.get('char') == 'h':
        base = 'dwarf_male'
    for words, b in T.PERSON_RACE:
        if any(w in low for w in words):
            base = b
            break
    outfit = T.PERSON_DEFAULT[m['idx'] % len(T.PERSON_DEFAULT)]
    for words, o in T.PERSON_ROLE:
        if any(w in low for w in words):
            outfit = o
            break
    layers = [idx.resolve('player/base/' + base)]
    for part, folder in zip(outfit, ('player/body', 'player/hand_right', 'player/head')):
        if part:
            r = idx.resolve(folder + '/' + part)
            if r:
                layers.append(r)
            else:
                MISSING_REFS.add(folder + '/' + part)
    return 'compose:' + '|'.join(layers)


def colour_of(name):
    for w in re.findall(r"[a-z]+", name.lower()):
        if w in T.COLOUR_WORDS:
            return T.COLOUR_WORDS[w]
    return None


def match_monster(m, idx, ov):
    rel, how = _match_monster(m, idx, ov)
    if how in ('word', 'part', 'symbol') and m.get('char') in ('p', 'h', 't'):
        return person(m, idx), 'person'
    if rel and how in ('word', 'part', 'symbol'):
        rgb = colour_of(m['name'])
        if rgb:
            return 'tint:%d,%d,%d:%s' % (rgb + (rel,)), how + '+tint'
    return rel, how


def _match_monster(m, idx, ov):
    key = ('R', m['name'].lower())
    if key in ov or ('R', str(m['idx'])) in ov:
        ref = ov.get(key) or ov[('R', str(m['idx']))]
        return idx.resolve(ref, 'monster'), 'override'
    name = m['name']
    # Uniques: "Grip, Farmer Maggot's Dog" -> try "Farmer Maggot's Dog"; "X the Y" -> "Y"
    tries = [name]
    if ',' in name:
        tries.append(name.split(',', 1)[1])
    if ' the ' in name.lower():
        tries.append(re.split(r'\bthe\b', name, flags=re.I)[-1])
    if ' of ' in name.lower():
        tries.append(re.split(r'\bof\b', name, flags=re.I)[0])
    for t in tries:
        words = norm(t).split('_')
        for i in range(len(words)):
            cand = '_'.join(words[i:])
            if not cand:
                continue
            r = idx.resolve(cand, 'monster')
            if r and 'tentacles' not in r:
                return r, 'name' if i == 0 and t == name else 'part'
            wordkey = ' '.join(words[i:])
            if wordkey in T.MONSTER_WORDS:
                r = idx.resolve(T.MONSTER_WORDS[wordkey], 'monster') or idx.resolve(T.MONSTER_WORDS[wordkey])
                if r:
                    return r, 'word'
            if wordkey.endswith('s') and wordkey[:-1] in T.MONSTER_WORDS:
                r = idx.resolve(T.MONSTER_WORDS[wordkey[:-1]], 'monster')
                if r:
                    return r, 'word'
    ref = T.MONSTER_BY_CHAR.get(m.get('char'))
    r = idx.resolve(ref, 'monster') if ref else None
    return r, 'symbol' if r else 'MISSING'


def clean_item_name(n):
    n = n.replace('& ', '').replace('~', '').strip()
    n = re.sub(r'\s+of\s+#$', '', n)
    return n.lower()


def match_item(k, idx, ov):
    nm = clean_item_name(k['name'])
    if ('K', nm) in ov or ('K', str(k['idx'])) in ov:
        return idx.resolve(ov.get(('K', nm)) or ov[('K', str(k['idx']))], 'item'), 'override'
    if nm in T.ITEM_NAMES:
        r = idx.resolve(T.ITEM_NAMES[nm])
        if r:
            return r, 'table'
    folder = T.ITEM_FOLDER.get(k.get('tval'))
    if folder:
        r = idx.resolve(norm(nm), folder)
        if r:
            return r, 'name'
    if k.get('tval') in T.BOOKS:
        r = idx.resolve('item/book/' + T.BOOKS[k['tval']][min(k.get('sval', 0), 3)])
        if r:
            return r, 'book'
        MISSING_REFS.add('item/book/' + T.BOOKS[k['tval']][min(k.get('sval', 0), 3)])
    if k.get('tval') in (40, 45, 55, 65, 66, 70, 75):
        return None, 'flavor'   # drawn through the flavour slots
    if k.get('tval') == 80 and k.get('sval', 99) < 32:
        pass
    ref = T.ITEM_BY_TVAL.get(k.get('tval'))
    r = idx.resolve(ref) if ref else None
    return r, 'type' if r else 'MISSING'


def match_table(name, table, idx, ov, kind):
    if (kind, name.lower()) in ov:
        return idx.resolve(ov[(kind, name.lower())]), 'override'
    low = name.lower()
    for key in sorted(table, key=len, reverse=True):
        if key in low:
            return table[key], 'table'
    return None, 'MISSING'


# ----------------------------------------------------------- drawing
_cache = {}


def load(rel):
    """Load a tile. rel may also be 'compose:a|b|c' (layers) or 'tint:r,g,b:rel'."""
    if rel not in _cache:
        if rel.startswith('compose:'):
            img = Image.new('RGBA', (TILE, TILE))
            for part in rel[8:].split('|'):
                img.alpha_composite(load(part))
        elif rel.startswith('tint:'):
            _, rgb, src = rel.split(':', 2)
            img = tint(load(src), tuple(int(v) for v in rgb.split(',')))
        else:
            img = Image.open(IDX.paths[rel]).convert('RGBA')
        _cache[rel] = img
    return _cache[rel]


def tint(img, rgb):
    """Recolour a tile toward rgb, keeping its shading."""
    out = img.copy()
    px = out.load()
    tr, tg, tb = rgb
    for y in range(out.height):
        for x in range(out.width):
            r, g, b, a = px[x, y]
            if not a:
                continue
            lum = (0.3 * r + 0.59 * g + 0.11 * b) / 160.0
            nr, ng, nb = (min(255, int(c * lum)) for c in (tr, tg, tb))
            px[x, y] = (int(nr * 0.8 + r * 0.2), int(ng * 0.8 + g * 0.2), int(nb * 0.8 + b * 0.2), a)
    return out


# Corpse size (field.lua corpse_type: 0 = dragons .. 6 = ants, bats, rats) -> scale
CORPSE_SCALE = [1.0, 1.0, 0.95, 0.85, 0.75, 0.65, 0.55]


def corpse_sizes(img):
    """7 keyed tiles: the corpse drawn smaller for smaller monsters, sitting on the floor."""
    out = []
    for k in CORPSE_SCALE:
        n = max(8, round(TILE * k))
        small = img.resize((n, n), Image.LANCZOS) if n != TILE else img
        t = Image.new('RGBA', (TILE, TILE))
        t.alpha_composite(small, ((TILE - n) // 2, TILE - n - (TILE - n) // 4))
        out.append(keyed(t))
    return out


def keyed(img):
    """RGBA -> RGB with the transparency colour where alpha is low."""
    out = Image.new('RGB', img.size, KEY)
    px, src = out.load(), img.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = src[x, y]
            if a >= 128:
                if (r, g, b) == KEY:
                    r = 254
                px[x, y] = (r, g, b)
    return out


def flat(img, base=None):
    """Opaque terrain: tile over its base tile (or black)."""
    out = load(base).copy() if base else Image.new('RGBA', (TILE, TILE), (0, 0, 0, 255))
    out.alpha_composite(img)
    out = out.convert('RGB')
    px = out.load()
    for y in range(TILE):
        for x in range(TILE):
            if px[x, y] == KEY:
                px[x, y] = (254, 0, 254)
    return out


def darken(img):
    out = ImageEnhance.Brightness(img).enhance(0.42)
    return ImageEnhance.Color(out).enhance(0.6)


def torchlit(img):
    out = ImageEnhance.Brightness(img).enhance(1.12)
    warm = Image.new('RGB', img.size, (255, 200, 120))
    return Image.blend(out, warm, 0.12)


# Spell effect colours. In tile modes spells1.c spell_color() returns slots that follow
# the old Adam Bolt sheet (0 fire, 1 cold, 3 poison...), not terminal colours; chaos and
# nuke use mh_attr(), which returns terminal colours, so the spare slots stay colourful.
BOLT_RGB = [
    (255, 110, 20),   # 0 fire, meteor, hellfire
    (190, 230, 255),  # 1 cold, ice
    (255, 235, 70),   # 2 lightning
    (90, 220, 60),    # 3 poison
    (60, 160, 255),   # 4 acid, water
    (200, 90, 255),   # 5 disenchant, disintegrate
    (255, 250, 190),  # 6 light
    (130, 40, 170),   # 7 dark, nether, death ray
    (175, 120, 70),   # 8 shards
    (225, 225, 235),  # 9 sound, force, time, psi
    (220, 60, 230),   # 10 (violet)
    (255, 170, 110),  # 11 plasma
    (235, 60, 140),   # 12 nexus
    (120, 255, 120),  # 13 (light green)
    (130, 150, 255),  # 14 mana
    (215, 205, 175),  # 15 missiles, arrows, rockets
]


def bolt(color, kind):
    """A simple glowing bolt / ball in a Zangband spell colour (our own art)."""
    big = Image.new('RGBA', (TILE * 4, TILE * 4), (0, 0, 0, 0))
    d = ImageDraw.Draw(big)
    c = 64
    if kind == '*':
        # A square of flickering energy that fills the tile, so neighbouring
        # squares merge into one cloud (balls and breath)
        rnd = random.Random(hash(color) & 0xffff)
        light = tuple(min(255, v + 120) for v in color)
        dark = tuple(int(v * 0.55) for v in color)
        px = big.load()
        for y in range(0, 128, 4):
            for x in range(0, 128, 4):
                r = rnd.random()
                col = light if r > 0.8 else (color if r > 0.3 else dark)
                for yy in range(y, y + 4):
                    for xx in range(x, x + 4):
                        px[xx, yy] = col + (235,)
        d.ellipse((c - 30, c - 30, c + 30, c + 30), fill=light + (200,))
        big = big.filter(ImageFilter.GaussianBlur(5))
        return keyed(big.resize((TILE, TILE), Image.LANCZOS))
    else:
        # Lines run past the tile edges so a bolt's squares join up
        ends = {'|': ((c, -20), (c, 148)), '-': ((-20, c), (148, c)),
                '/': ((-20, 148), (148, -20)), '\\': ((-20, -20), (148, 148))}[kind]
        for width, fill in ((44, color + (150,)), (24, color + (235,)), (10, (255, 255, 255, 235))):
            d.line(ends, fill=fill, width=width)
    big = big.filter(ImageFilter.GaussianBlur(2))
    return keyed(big.resize((TILE, TILE), Image.LANCZOS))


def player_tile(race, cls):
    base = IDX.resolve('player/base/' + T.PLAYER_RACE[race])
    img = load(base).copy() if base else Image.new('RGBA', (TILE, TILE))
    for part, folder in zip(T.PLAYER_CLASS[cls], ('player/body', 'player/hand_right', 'player/head')):
        r = IDX.resolve(folder + '/' + part) if part else None
        if part and not r:
            MISSING_REFS.add(folder + '/' + part)
        if r:
            img.alpha_composite(load(r))
    return keyed(img)


# ----------------------------------------------------------- sheet layout
class Sheet:
    def __init__(self):
        self.tiles = {}          # (row, col) -> RGB image
        self.next = 1            # slot 0 is the blank key tile
        self.dedupe = {}

    def _free(self, n):
        while True:
            row, col = divmod(self.next, COLS)
            if row in PLAYER_ROWS or col + n > COLS:
                self.next = (row + 1) * COLS
                continue
            self.next += n
            return row, col

    def add(self, key, make, n=1):
        """Place n consecutive tiles made by make() -> list; return (attr, char)."""
        if key in self.dedupe:
            return self.dedupe[key]
        imgs = make()
        row, col = self._free(n)
        for i, im in enumerate(imgs):
            self.tiles[(row, col + i)] = im
        ac = (0x80 + row, 0x80 + col)
        self.dedupe[key] = ac
        return ac

    def put(self, row, col, img):
        self.tiles[(row, col)] = img

    def image(self):
        rows = max(r for r, _ in self.tiles) + 1
        im = Image.new('RGB', (COLS * TILE, rows * TILE), KEY)
        for (r, c), t in self.tiles.items():
            im.paste(t, (c * TILE, r * TILE))
        return im


# ----------------------------------------------------------- main
IDX = None
MISSING_REFS = set()


def main():
    global IDX
    IDX = TileIndex(CRAWL)
    ov = load_overrides()
    os.makedirs(OUT, exist_ok=True)
    sheet = Sheet()
    prf = ['# graf-dvg.prf -- Zangband 32x32 mode using Dungeon Crawl Stone Soup tiles (CC0).',
           '# Generated by tools/make_tiles.py -- edit tools/tables.py or tools/overrides.txt instead.', '']
    report = []
    review = {}   # category -> list of (label, tile image)

    def obj_tile(rel):
        return sheet.add(('obj', rel), lambda: [keyed(load(rel))])

    def terrain_tiles(rel, base, lit):
        b = IDX.resolve(T.BASES.get(base, base)) if base else None
        n = 3 if lit else 1

        def make():
            im = flat(load(rel), b)
            return [im, darken(im), torchlit(im)][:n]
        return sheet.add(('ter', rel, b, n), make, n)

    # Monsters
    prf.append('##### Monsters #####')
    for m in read_info('r_info.txt'):
        if m['idx'] == 0:
            rel, how = IDX.resolve('player/base/human_male'), 'player'
        else:
            rel, how = match_monster(m, IDX, ov)
        report.append(('R', m['idx'], m['name'], m.get('char', ''), how, rel or ''))
        if rel:
            a, c = obj_tile(rel)
            prf.append(f"R:{m['idx']}:0x{a:02X}/0x{c:02X}")
            review.setdefault('monsters', []).append((m['name'], load(rel)))

    # Items
    prf.append('')
    prf.append('##### Objects #####')
    for k in read_info('k_info.txt'):
        if k['idx'] == 0:
            continue
        rel, how = match_item(k, IDX, ov)
        report.append(('K', k['idx'], k['name'], str(k.get('tval', '')), how, rel or ''))
        if rel:
            a, c = obj_tile(rel)
            prf.append(f"K:{k['idx']}:0x{a:02X}/0x{c:02X}")
            review.setdefault('items', []).append((clean_item_name(k['name']), load(rel)))

    # Terrain
    prf.append('')
    prf.append('##### Terrain #####')
    for f in read_info('f_info.txt'):
        ref, how = match_table(f['name'], T.FEATURE, IDX, ov, 'F')
        base = None
        if isinstance(ref, tuple):
            ref, base = ref
        rel = IDX.resolve(ref) if ref else None
        if ref and not rel:
            MISSING_REFS.add(ref)
        report.append(('F', f['idx'], f['name'], '', how, rel or ''))
        if rel:
            a, c = terrain_tiles(rel, base, 'USE_TRANS' in f['flags'])
            prf.append(f"F:{f['idx']}:0x{a:02X}/0x{c:02X}")
            review.setdefault('terrain', []).append((f['name'], flat(load(rel), IDX.resolve(T.BASES.get(base, base)) if base else None)))

    # Fields (traps, runes, locked doors, shop entrances, corpses)
    prf.append('')
    prf.append('##### Fields #####')
    for t in read_info('t_info.txt'):
        ref, how = match_table(t['name'], T.FIELD, IDX, ov, 'T')
        rel = IDX.resolve(ref) if ref else None
        if ref and not rel:
            MISSING_REFS.add(ref)
        report.append(('T', t['idx'], t['name'], '', how, rel or ''))
        if not rel:
            continue
        if 'FEAT' in t['flags']:
            a, c = terrain_tiles(rel, 'floor', 'TRANS' in t['flags'])
        elif t['name'] in ('corpse', 'skeleton'):
            # set_corpse_size() (fields.c) adds 1-6 to the tile column by the
            # monster's size, so these need 7 tiles in a row: base + 6 sizes.
            a, c = sheet.add(('corpse', rel), lambda r=rel: corpse_sizes(load(r)), 7)
        else:
            a, c = obj_tile(rel)
        prf.append(f"T:{t['idx']}:0x{a:02X}/0x{c:02X}")
        review.setdefault('fields', []).append((t['name'], load(rel)))

    # Flavoured items (amulets, rings, staffs, wands, rods, scrolls, potions, mushrooms)
    prf.append('')
    prf.append('##### Flavours (unidentified looks, by colour) #####')
    for base, (folder, names) in sorted(T.FLAVOR.items()):
        for i, nm in enumerate(names):
            ref = nm if '/' in nm else f'item/{folder}/{nm}'
            rel = IDX.resolve(ref)
            if not rel:
                MISSING_REFS.add(ref)
                continue
            a, c = obj_tile(rel)
            prf.append(f"S:0x{base + i:02X}:0x{a:02X}/0x{c:02X}")
            review.setdefault('flavours', []).append((f'{folder} {i}', load(rel)))

    # Spell bolts: 0x30 ball, 0x40 |, 0x50 -, 0x60 /, 0x70 \ ; +colour
    prf.append('')
    prf.append('##### Spell effects #####')
    for base, kind in ((0x30, '*'), (0x40, '|'), (0x50, '-'), (0x60, '/'), (0x70, '\\')):
        for col in range(16):
            a, c = sheet.add(('bolt', kind, col), lambda: [bolt(BOLT_RGB[col], kind)])
            prf.append(f"S:0x{base + col:02X}:0x{a:02X}/0x{c:02X}")

    # Player: fixed block for VARIABLE_PLAYER_GRAPH (row 36+class, column race)
    for cls in range(11):
        for race in range(31):
            sheet.put(PLAYER_ROW0 + cls, race, player_tile(race, cls))

    # Write outputs
    img = sheet.image()
    img.save(os.path.join(OUT, '32x32.bmp'))
    img.save(os.path.join(OUT, '32x32.png'), optimize=True)
    # Same sheet with real transparency for the Android app
    rgba = img.convert('RGBA')
    px = rgba.load()
    for y in range(rgba.height):
        for x in range(rgba.width):
            if px[x, y][:3] == KEY:
                px[x, y] = (0, 0, 0, 0)
    rgba.save(os.path.join(OUT, 'tiles-alpha.png'), optimize=True)
    with open(os.path.join(OUT, 'graf-dvg.prf'), 'w') as f:
        f.write('\n'.join(prf) + '\n')
    with open(os.path.join(OUT, 'report.tsv'), 'w') as f:
        f.write('kind\tidx\tname\tsymbol/tval\thow\ttile\n')
        for r in report:
            f.write('\t'.join(str(x) for x in r) + '\n')
    for cat, items in review.items():
        contact_sheet(items, os.path.join(OUT, f'review-{cat}.png'))

    # Summary
    from collections import Counter
    print(f'sheet {img.width}x{img.height}, {len(sheet.tiles)} tiles')
    for kind in 'RKFT':
        c = Counter(r[4] for r in report if r[0] == kind)
        print(kind, dict(c))
    if MISSING_REFS:
        print('missing tile references:', ', '.join(sorted(MISSING_REFS)))

    if '--install' in sys.argv:
        shutil.copy(os.path.join(OUT, '32x32.bmp'), os.path.join(ZANG, 'lib', 'xtra', 'graf', '32x32.bmp'))
        shutil.copy(os.path.join(OUT, 'graf-dvg.prf'), os.path.join(ZANG, 'lib', 'pref', 'graf-dvg.prf'))
        print('installed into', ZANG)


def contact_sheet(items, path, per_row=12):
    """Grid of tiles with their Zangband names, for checking by eye."""
    cw, ch = 96, 52
    rows = math.ceil(len(items) / per_row)
    im = Image.new('RGB', (per_row * cw, rows * ch), (24, 24, 24))
    d = ImageDraw.Draw(im)
    for i, (label, tile) in enumerate(items):
        x, y = (i % per_row) * cw, (i // per_row) * ch
        im.paste(tile, (x + 32, y + 2), tile if tile.mode == 'RGBA' else None)
        d.text((x + 2, y + 36), label[:16], fill=(220, 220, 220))
    im.save(path)


if __name__ == '__main__':
    main()
