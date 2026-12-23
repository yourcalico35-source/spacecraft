#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Générateur déterministe des textures 16x16 du mod « SpaceCraft » (modid spacecraft).

Direction artistique : industriel « hard-surface » spatial, lisible en pixel art.
  * grandes masses de couleur, contour sombre 1 px, reflet 1 px en haut à gauche,
    ombre en bas à droite (une seule lumière, venant du haut-gauche) ;
  * un châssis acier commun à toutes les machines, équerres et bandes jaune ambre
    (codes industriels), LED d'état ; seule la face avant porte la fonction ;
  * pas de dégradé lisse ni de bruit uniforme : motifs construits (panneaux, joints,
    rivets, lames) et usure ponctuelle tirée d'un RNG seedé par le nom de la texture.

Tous les visuels sont originaux (aucun asset copié). Identifiants : docs/CONTENT.md.

Usage    : python tools/gen_textures.py   (fonctionne depuis n'importe quel dossier)
Sorties  : src/main/resources/assets/spacecraft/textures/{block,item}/*.png
           src/main/resources/assets/spacecraft/textures/environment/*.png (ciel de l'espace :
           Soleil, halo, atmosphère, nuages et Terre de repli ; dégradés lisses, plus grands)
           docs/textures_preview.png (planche x6 pour relecture visuelle)
           src/main/resources/assets/spacecraft/textures/particle/*.png (8x8, blanches à alpha : la couleur vient de la
           particule ; effets de poussée, THRUSTER_EFFECTS_DESIGN §4.3) ; seules : python tools/gen_textures.py --particles
           src/main/resources/assets/spacecraft/textures/block/connected/*.png (tuiles des textures connectées : armures et
           vitre, complètes et endommagées) ; seules : python tools/gen_textures.py --connected
Dépend.  : Python 3.12, Pillow.
"""
import hashlib
import math
import os
import random
from functools import partial

from PIL import Image, ImageDraw, ImageFont

# --------------------------------------------------------------------------------------
# Chemins (calculés depuis ce fichier : le script marche d'où qu'on le lance)
# --------------------------------------------------------------------------------------
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft", "textures")
BLOCK_DIR = os.path.join(TEX_DIR, "block")
CONNECTED_DIR = os.path.join(BLOCK_DIR, "connected")
ITEM_DIR = os.path.join(TEX_DIR, "item")
ENV_DIR = os.path.join(TEX_DIR, "environment")
PARTICLE_DIR = os.path.join(TEX_DIR, "particle")
PREVIEW_PATH = os.path.join(ROOT, "docs", "textures_preview.png")
SIZE = 16


def rgba(r, g, b, a=255):
    return (int(r), int(g), int(b), int(a))


# --------------------------------------------------------------------------------------
# Palette (limitée et nommée). Toute couleur utilisée plus bas vient d'ici ou en dérive
# par mix()/shade().
# --------------------------------------------------------------------------------------
CLEAR = (0, 0, 0, 0)
INK = rgba(16, 18, 25)            # contour général : noir bleuté, jamais noir pur

# Acier : rampe de 7 valeurs, légèrement froide
STEEL_0 = rgba(35, 39, 48)
STEEL_1 = rgba(54, 60, 71)
STEEL_2 = rgba(78, 86, 98)
STEEL_3 = rgba(106, 115, 127)
STEEL_4 = rgba(140, 149, 159)
STEEL_5 = rgba(177, 184, 192)
STEEL_6 = rgba(214, 219, 224)
WHITE = rgba(242, 245, 247)

# Accent industriel : jaune ambre
AMBER_D = rgba(150, 90, 18)
AMBER = rgba(230, 158, 32)
AMBER_L = rgba(255, 206, 96)

# LED d'état
LED_GREEN = rgba(98, 238, 116)
LED_GREEN_D = rgba(30, 98, 52)
LED_AMBER = rgba(255, 184, 46)
LED_RED = rgba(244, 66, 54)

# Écrans
SCREEN_D = rgba(11, 30, 48)
SCREEN = rgba(25, 80, 120)
SCREEN_L = rgba(84, 184, 226)
SCREEN_G = rgba(178, 240, 255)

# Verre translucide (window_block) ; hublots opaques teintés des anciennes textures 16 × 16 (portes coulissantes, porte de hangar). Le vitrage translucide
# du cockpit (GUIDE_STYLE §6.5) est peint par tools/block_art.py, mêmes CANOPY_*.
GLASS = rgba(98, 206, 226, 104)
GLASS_L = rgba(206, 248, 255, 156)
GLASS_D = rgba(44, 126, 156, 124)
CANOPY_D = rgba(16, 50, 66)
CANOPY = rgba(36, 98, 120)
CANOPY_L = rgba(120, 206, 228)

# Ionique (cyan lumineux)
ION_D = rgba(18, 84, 138)
ION = rgba(62, 212, 255)
ION_L = rgba(206, 250, 255)

# Chaleur / tuyères
FIRE_D = rgba(128, 34, 18)
FIRE = rgba(224, 94, 28)
FIRE_L = rgba(255, 174, 62)
FIRE_W = rgba(255, 238, 188)

COPPER_D = rgba(104, 46, 24)
COPPER = rgba(178, 94, 46)
COPPER_L = rgba(230, 148, 90)

GOLD_D = rgba(134, 94, 18)
GOLD = rgba(214, 170, 48)
GOLD_L = rgba(255, 228, 128)

VIOLET_D = rgba(58, 28, 106)
VIOLET = rgba(128, 68, 208)
VIOLET_L = rgba(198, 158, 255)

PCB_D = rgba(18, 66, 38)
PCB = rgba(38, 118, 60)
PCB_L = rgba(108, 198, 108)
CHIP = rgba(26, 28, 33)

SOLAR_D = rgba(14, 20, 54)
SOLAR = rgba(30, 44, 104)
SOLAR_L = rgba(78, 108, 186)
SOLAR_LINE = rgba(132, 152, 196)

# Codes de fonction (sarcelle médical : on évite volontairement la croix rouge, emblème protégé)
MED_D = rgba(16, 112, 92)
MED = rgba(44, 196, 158)
MED_L = rgba(150, 240, 212)

# Codes gaz (inspirés des codes couleur de bouteilles : O2 bleu, H2 rouge)
OXY_D = rgba(28, 82, 156)
OXY = rgba(70, 150, 236)
OXY_L = rgba(170, 214, 255)
H2_D = rgba(120, 22, 26)
H2 = rgba(206, 46, 44)
H2_L = rgba(250, 120, 104)

URAN = rgba(88, 204, 40)          # code fonction « nucléaire » (flancs des réacteurs)

ICE_D = rgba(128, 182, 206)
ICE = rgba(196, 232, 244)
ICE_L = rgba(240, 252, 255)

# Ombre portée des inclusions de minerai (opaque : l'overlay sera rendu en cutout)
ORE_SHADOW = rgba(40, 40, 46)

# Métaux : d = sombre, m = moyen, l = clair, g = éclat ; style = forme des inclusions
METALS = {
    "nickel": dict(d=rgba(76, 90, 78), m=rgba(132, 150, 128), l=rgba(186, 202, 178),
                   g=rgba(228, 238, 220), style="flakes"),
    "silicon": dict(d=rgba(50, 60, 84), m=rgba(96, 116, 148), l=rgba(150, 174, 208),
                    g=rgba(216, 232, 252), style="crystals"),
    "cobalt": dict(d=rgba(16, 28, 92), m=rgba(34, 64, 172), l=rgba(78, 120, 232),
                   g=rgba(168, 198, 255), style="veins"),
    "magnesium": dict(d=rgba(150, 144, 164), m=rgba(214, 208, 222), l=rgba(244, 240, 250),
                      g=rgba(255, 232, 246), style="nodules"),
    "silver": dict(d=rgba(98, 104, 114), m=rgba(172, 178, 188), l=rgba(222, 228, 234),
                   g=rgba(255, 255, 255), style="wires"),
    "platinum": dict(d=rgba(88, 100, 124), m=rgba(170, 184, 206), l=rgba(220, 230, 246),
                     g=rgba(255, 255, 255), style="shards"),
    "uranium": dict(d=rgba(32, 92, 20), m=rgba(90, 204, 40), l=rgba(170, 255, 84),
                    g=rgba(234, 255, 188), style="glow"),
}

# Tas de poudre / gravier : (clair, moyen, sombre, grain)
POWDER_MG = (rgba(250, 248, 252), rgba(220, 216, 228), rgba(166, 162, 180), rgba(238, 214, 236))
GRAVEL = (rgba(170, 168, 162), rgba(126, 124, 120), rgba(84, 82, 80), rgba(58, 56, 54))


# --------------------------------------------------------------------------------------
# Toile et primitives
# --------------------------------------------------------------------------------------
class Tex:
    """Toile 16x16 RGBA ; les écritures hors limites sont ignorées (pas d'IndexError)."""
    __slots__ = ("px",)

    def __init__(self, fill=CLEAR):
        self.px = [fill] * (SIZE * SIZE)

    def get(self, x, y):
        x, y = int(x), int(y)
        if 0 <= x < SIZE and 0 <= y < SIZE:
            return self.px[y * SIZE + x]
        return CLEAR

    def set(self, x, y, c):
        x, y = int(x), int(y)
        if 0 <= x < SIZE and 0 <= y < SIZE:
            self.px[y * SIZE + x] = c

    def opaque(self, x, y):
        return self.get(x, y)[3] > 0

    def image(self):
        for i, c in enumerate(self.px):
            if len(c) != 4 or any(not isinstance(v, int) or v < 0 or v > 255 for v in c):
                raise ValueError(f"pixel invalide {c!r} en ({i % SIZE}, {i // SIZE})")
        im = Image.new("RGBA", (SIZE, SIZE))
        im.putdata(self.px)
        return im


def clamp8(v):
    return 0 if v < 0 else 255 if v > 255 else int(round(v))


def shade(c, f):
    """Multiplie la luminosité (f < 1 assombrit), conserve l'alpha."""
    return (clamp8(c[0] * f), clamp8(c[1] * f), clamp8(c[2] * f), c[3])


def mix(a, b, k):
    """Interpolation a -> b (k dans [0, 1]), alpha compris."""
    return tuple(clamp8(a[i] + (b[i] - a[i]) * k) for i in range(4))


def each_pixel():
    for y in range(SIZE):
        for x in range(SIZE):
            yield x, y


def rect(t, x0, y0, x1, y1, c):
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            t.set(x, y, c)


def hline(t, x0, x1, y, c):
    for x in range(x0, x1 + 1):
        t.set(x, y, c)


def vline(t, x, y0, y1, c):
    for y in range(y0, y1 + 1):
        t.set(x, y, c)


def box(t, x0, y0, x1, y1, c):
    hline(t, x0, x1, y0, c)
    hline(t, x0, x1, y1, c)
    vline(t, x0, y0, y1, c)
    vline(t, x1, y0, y1, c)


def bevel(t, x0, y0, x1, y1, light, dark):
    """Relief : arêtes haut/gauche claires, bas/droite sombres (coins opposés laissés au ton de base)."""
    hline(t, x0, x1 - 1, y0, light)
    vline(t, x0, y0, y1 - 1, light)
    hline(t, x0 + 1, x1, y1, dark)
    vline(t, x1, y0 + 1, y1, dark)


def panel(t, x0, y0, x1, y1, base, light, dark):
    rect(t, x0, y0, x1, y1, base)
    bevel(t, x0, y0, x1, y1, light, dark)


def inset(t, x0, y0, x1, y1, fill, shadow=INK, lip=STEEL_3):
    """Creux : ombre en haut/gauche, lèvre éclairée en bas/droite."""
    rect(t, x0, y0, x1, y1, fill)
    hline(t, x0, x1, y0, shadow)
    vline(t, x0, y0, y1, shadow)
    hline(t, x0 + 1, x1, y1, lip)
    vline(t, x1, y0 + 1, y1, lip)


def line(t, x0, y0, x1, y1, c):
    """Segment de Bresenham (extrémités incluses)."""
    x0, y0, x1, y1 = int(x0), int(y0), int(x1), int(y1)
    dx, dy = abs(x1 - x0), -abs(y1 - y0)
    sx = 1 if x0 < x1 else -1
    sy = 1 if y0 < y1 else -1
    err = dx + dy
    while True:
        t.set(x0, y0, c)
        if x0 == x1 and y0 == y1:
            break
        e2 = 2 * err
        if e2 >= dy:
            err += dy
            x0 += sx
        if e2 <= dx:
            err += dx
            y0 += sy


def disc(t, cx, cy, r, c):
    for x, y in each_pixel():
        if (x - cx) ** 2 + (y - cy) ** 2 <= r * r:
            t.set(x, y, c)


def ring(t, cx, cy, r0, r1, c):
    for x, y in each_pixel():
        d2 = (x - cx) ** 2 + (y - cy) ** 2
        if r0 * r0 < d2 <= r1 * r1:
            t.set(x, y, c)


def lit_ring(t, cx, cy, r0, r1, light, mid, dark, concave=False, cut=0.38):
    """Anneau éclairé du haut-gauche (bombé) ou du bas-droite (creux, concave=True).
    r0 <= 0 donne un disque plein."""
    inner = r0 * r0 if r0 > 0 else -1.0
    for x, y in each_pixel():
        dx, dy = x - cx, y - cy
        d2 = dx * dx + dy * dy
        if inner < d2 <= r1 * r1:
            d = math.sqrt(d2) or 1.0
            k = -(dx + dy) / (d * math.sqrt(2))
            if concave:
                k = -k
            t.set(x, y, light if k > cut else dark if k < -cut else mid)


def shaded_disc(t, cx, cy, r, light, mid, dark, lo=-0.3, hi=0.35):
    """Volume sphérique en 3 aplats (pas de dégradé)."""
    for x, y in each_pixel():
        dx, dy = x - cx, y - cy
        if dx * dx + dy * dy <= r * r:
            k = (dx + dy) / (r * math.sqrt(2))
            t.set(x, y, light if k < lo else dark if k > hi else mid)


def outline(t, color=INK, exterior_only=True):
    """Contour 1 px posé sur les pixels transparents voisins (4-connexité) d'un pixel opaque.
    exterior_only : les trous fermés (treillis, tore...) restent transparents."""
    exterior = None
    if exterior_only:
        exterior = set()
        stack = [(x, y) for x in range(SIZE) for y in (0, SIZE - 1)]
        stack += [(x, y) for y in range(SIZE) for x in (0, SIZE - 1)]
        while stack:
            x, y = stack.pop()
            if not (0 <= x < SIZE and 0 <= y < SIZE) or (x, y) in exterior or t.opaque(x, y):
                continue
            exterior.add((x, y))
            stack.extend(((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)))
    targets = []
    for x, y in each_pixel():
        if t.opaque(x, y) or (exterior is not None and (x, y) not in exterior):
            continue
        if t.opaque(x + 1, y) or t.opaque(x - 1, y) or t.opaque(x, y + 1) or t.opaque(x, y - 1):
            targets.append((x, y))
    for x, y in targets:
        t.set(x, y, color)


def rng_for(name):
    """RNG reproductible dérivé du nom (hashlib : hash() de Python est salé à chaque exécution). Le préfixe « spaceeng: » est la
    graine historique (nom du mod avant le renommage en SpaceCraft) : les textures validées en dépendent, ne pas le renommer."""
    h = hashlib.sha256(("spaceeng:" + name).encode("utf-8")).digest()
    return random.Random(int.from_bytes(h[:8], "big"))


def wear(t, rng, x0, y0, x1, y1, n, base, alt):
    """Usure ponctuelle : au plus n pixels de couleur `base` deviennent `alt` (jamais de bruit global)."""
    for _ in range(n):
        x, y = rng.randint(x0, x1), rng.randint(y0, y1)
        if t.get(x, y) == base:
            t.set(x, y, alt)


def hazard(t, x0, y0, x1, y1, a=AMBER, b=INK, period=4, flip=False):
    """Rayures de danger diagonales ambre / encre."""
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            k = (x - y) if flip else (x + y)
            t.set(x, y, a if (k % period) < period // 2 else b)


def rivet(t, x, y, head=STEEL_5, shadow=STEEL_0):
    t.set(x, y, head)
    t.set(x + 1, y + 1, shadow)


def bolt(t, x, y, light=STEEL_5, mid=STEEL_3, dark=STEEL_0):
    """Boulon 2x2."""
    t.set(x, y, light)
    t.set(x + 1, y, mid)
    t.set(x, y + 1, mid)
    t.set(x + 1, y + 1, dark)


def stencil(t, x, y, rows, c=INK):
    """Petit pochoir : '#' = pixel posé."""
    for j, row in enumerate(rows):
        for i, ch in enumerate(row):
            if ch == "#":
                t.set(x + i, y + j, c)


# --------------------------------------------------------------------------------------
# Briques communes (châssis, grilles, écrans, jauges...)
# --------------------------------------------------------------------------------------
def vent(t, x0, y0, x1, y1, slat=STEEL_3):
    """Grille d'aération : fond encre, lames claires une ligne sur deux."""
    rect(t, x0, y0, x1, y1, INK)
    for y in range(y0 + 1, y1, 2):
        hline(t, x0 + 1, x1 - 1, y, slat)
        t.set(x0 + 1, y, mix(slat, WHITE, 0.25))


def screen(t, rng, x0, y0, x1, y1):
    """Petit écran : lignes de texte de longueur tirée au sort, reflet en haut à droite."""
    rect(t, x0, y0, x1, y1, SCREEN_D)
    box(t, x0, y0, x1, y1, INK)
    for y in range(y0 + 1, y1):
        if (y - y0) % 2 == 1:
            n = rng.randint(1, max(1, x1 - x0 - 2))
            hline(t, x0 + 1, x0 + n, y, SCREEN_L)
    t.set(x1 - 1, y0 + 1, SCREEN_G)


def gauge_v(t, x0, y0, x1, y1, level, on=LED_GREEN, off=LED_GREEN_D, seg=2):
    """Jauge verticale segmentée, remplie depuis le bas (level dans [0, 1])."""
    rect(t, x0, y0, x1, y1, INK)
    segs = []
    y = y1 - 1
    while y - (seg - 1) >= y0 + 1:
        segs.append((y - seg + 1, y))
        y -= seg + 1
    lit = round(level * len(segs))
    for i, (a, b) in enumerate(segs):
        rect(t, x0 + 1, a, x1 - 1, b, on if i < lit else off)
        if i < lit:
            hline(t, x0 + 1, x1 - 1, a, mix(on, WHITE, 0.45))


def corner_brackets(t, lo=1, hi=14):
    """Équerres ambre en L aux quatre coins du châssis : la signature de la famille machine."""
    for cx, cy, sx, sy in ((lo, lo, 1, 1), (hi, lo, -1, 1), (lo, hi, 1, -1), (hi, hi, -1, -1)):
        t.set(cx + sx, cy, AMBER)
        t.set(cx, cy + sy, AMBER)
        if (sx, sy) == (1, 1):
            t.set(cx, cy, AMBER_L)
        elif (sx, sy) == (-1, -1):
            t.set(cx, cy, AMBER_D)
        else:
            t.set(cx, cy, AMBER)


def machine_frame(t, base=STEEL_2):
    """Châssis commun : joint sombre, chant biseauté, équerres ambre. Intérieur utile : 2..13."""
    rect(t, 0, 0, 15, 15, base)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    corner_brackets(t)


def machine_front_base(t, fill=STEEL_1):
    """Face avant : châssis + logement en creux. Zone de fonction : 3..12."""
    machine_frame(t)
    inset(t, 2, 2, 13, 13, fill)


def id_plate(t, x0, y0, x1, y1, tag):
    """Plaque d'identification à la couleur de la fonction."""
    rect(t, x0, y0, x1, y1, tag)
    hline(t, x0, x1, y0, mix(tag, WHITE, 0.35))
    t.set(x1, y1, shade(tag, 0.65))


def machine_side(t, rng, tag=None):
    """Flanc commun : grille d'aération, rivet, plaque d'identification, LED, bande de danger."""
    machine_frame(t)
    vent(t, 3, 3, 12, 7)
    hline(t, 3, 12, 8, STEEL_3)
    rivet(t, 3, 9, STEEL_5, STEEL_1)
    if tag is not None:
        id_plate(t, 6, 9, 9, 10, tag)
    t.set(11, 9, LED_GREEN)
    hazard(t, 2, 11, 13, 12)
    wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


def dish(t, cx, cy, accent):
    """Parabole / émetteur vu de dessus."""
    lit_ring(t, cx, cy, 3.4, 4.8, STEEL_5, STEEL_4, STEEL_2)
    lit_ring(t, cx, cy, 1.2, 3.4, STEEL_4, STEEL_3, STEEL_1, concave=True)
    disc(t, cx, cy, 1.2, accent)


def machine_top(t, rng, style="hatch", tag=None):
    """Dessus commun : 4 rivets + un élément central selon `style`."""
    machine_frame(t)
    for x, y in ((3, 3), (12, 3), (3, 12), (12, 12)):
        rivet(t, x, y, STEEL_5, STEEL_1)
    if style == "hatch":
        box(t, 4, 4, 11, 11, INK)
        panel(t, 5, 5, 10, 10, STEEL_3, STEEL_5, STEEL_1)
        hline(t, 6, 9, 7, INK)
        hline(t, 6, 9, 8, AMBER)
    elif style == "vent":
        vent(t, 4, 5, 11, 9)
        hline(t, 4, 11, 10, STEEL_3)
    elif style == "fan":
        lit_ring(t, 7.5, 7.5, 3.7, 4.8, STEEL_4, STEEL_3, STEEL_1)
        disc(t, 7.5, 7.5, 3.7, INK)
        for x, y in each_pixel():
            dx, dy = x - 7.5, y - 7.5
            d = math.hypot(dx, dy)
            if 1.2 < d <= 3.7:
                a = (math.atan2(dy, dx) + 0.5 * d) % (math.pi / 2)
                if a < 0.7:
                    t.set(x, y, STEEL_4 if a < 0.25 else STEEL_3)
        disc(t, 7.5, 7.5, 1.2, STEEL_5)
        t.set(7, 7, STEEL_6)
    elif style == "exhaust":
        for cx in (4.5, 10.5):
            lit_ring(t, cx, 7.5, 1.2, 2.4, STEEL_5, STEEL_3, STEEL_1)
            disc(t, cx, 7.5, 1.2, INK)
    elif style == "dish":
        dish(t, 7.5, 7.5, tag if tag is not None else STEEL_5)
    elif style == "lens":
        lit_ring(t, 7.5, 7.5, 3.0, 4.4, STEEL_5, STEEL_3, STEEL_1)
        shaded_disc(t, 7.5, 7.5, 3.0, AMBER_L, AMBER, AMBER_D)
        t.set(6, 6, WHITE)
    else:
        raise ValueError(f"style de dessus inconnu : {style}")
    if tag is not None and style != "dish":
        hline(t, 6, 9, 13, tag)


def corrugated(t, x0, y0, x1, y1, period=3, vertical=True):
    """Tôle ondulée : arête claire, plat, creux sombre."""
    span = range(x0, x1 + 1) if vertical else range(y0, y1 + 1)
    for v in span:
        k = (v - (x0 if vertical else y0)) % period
        c = STEEL_3 if k == 0 else STEEL_1 if k == period - 1 else STEEL_2
        if vertical:
            vline(t, v, y0, y1, c)
        else:
            hline(t, x0, x1, v, c)


def solar_grid(t, x0, y0, cols, rows, cell, sheen):
    """Cellules photovoltaïques bleu nuit sur quadrillage clair ; `sheen` = sommes x+y du reflet."""
    w = cols * (cell + 1) + 1
    h = rows * (cell + 1) + 1
    x1, y1 = x0 + w - 1, y0 + h - 1
    rect(t, x0, y0, x1, y1, SOLAR_LINE)
    for j in range(rows):
        for i in range(cols):
            cx0 = x0 + 1 + i * (cell + 1)
            cy0 = y0 + 1 + j * (cell + 1)
            for y in range(cy0, cy0 + cell):
                for x in range(cx0, cx0 + cell):
                    t.set(x, y, SOLAR_L if (x + y) in sheen else SOLAR)
            t.set(cx0 + cell - 1, cy0 + cell - 1, SOLAR_D)
    box(t, x0, y0, x1, y1, STEEL_3)
    hline(t, x0, x1 - 1, y0, STEEL_5)
    vline(t, x0, y0, y1 - 1, STEEL_5)
    hline(t, x0 + 1, x1, y1, STEEL_1)
    vline(t, x1, y0 + 1, y1, STEEL_1)


# --------------------------------------------------------------------------------------
# Minerais : overlays transparents (inclusions seules), posés sur stone ou deepslate
# Rôles : d = sombre, m = moyen, l = clair, g = éclat.  Alpha strictement 0 ou 255.
# --------------------------------------------------------------------------------------
FLAKES = [
    [(0, 0, "l"), (1, 0, "m"), (1, 1, "d")],
    [(0, 0, "l"), (1, 0, "m"), (2, 0, "m"), (2, 1, "d")],
    [(1, 0, "l"), (0, 1, "l"), (1, 1, "m"), (2, 1, "d")],
    [(0, 0, "g"), (0, 1, "m"), (1, 1, "d")],
]
CRYSTALS = [
    [(0, 0, "g"), (0, 1, "l"), (1, 1, "m"), (0, 2, "l"), (1, 2, "m"), (0, 3, "m"), (1, 3, "d")],
    [(3, 0, "g"), (2, 1, "l"), (3, 1, "m"), (1, 2, "l"), (2, 2, "m"), (0, 3, "l"), (1, 3, "d")],
    [(0, 0, "g"), (0, 1, "l"), (1, 1, "m"), (1, 2, "l"), (2, 2, "m"), (2, 3, "m"), (3, 3, "d")],
    [(1, 0, "g"), (0, 1, "l"), (1, 1, "m"), (2, 1, "d"), (3, 2, "g"), (3, 3, "m"), (4, 3, "d")],
]
NODULES = [
    [(1, 0, "l"), (0, 1, "l"), (1, 1, "g"), (2, 1, "m"), (1, 2, "d")],
    [(1, 0, "l"), (2, 0, "m"), (0, 1, "l"), (1, 1, "g"), (2, 1, "m"), (3, 1, "d"),
     (1, 2, "m"), (2, 2, "d")],
    [(0, 0, "l"), (1, 0, "m"), (0, 1, "m"), (1, 1, "d")],
]
SHARDS = [
    [(0, 0, "l"), (1, 0, "l"), (0, 1, "m"), (1, 1, "m"), (2, 1, "d"), (1, 2, "d")],
    [(1, 0, "l"), (0, 1, "l"), (1, 1, "m"), (2, 1, "m"), (2, 2, "d")],
    [(0, 0, "l"), (1, 0, "m"), (1, 1, "d")],
]
SPARKLE = [(1, 0, "l"), (0, 1, "l"), (1, 1, "g"), (2, 1, "l"), (1, 2, "l")]


def place_templates(t, rng, pal, templates, count, occupied, tries=400):
    """Pose `count` motifs sans contact entre eux, dans 1..13 (l'ombre tombe en 14 au pire)."""
    placed = 0
    for _ in range(tries):
        if placed >= count:
            break
        tpl = templates[rng.randrange(len(templates))]
        w = max(p[0] for p in tpl)
        h = max(p[1] for p in tpl)
        ox, oy = rng.randint(1, 13 - w), rng.randint(1, 13 - h)
        cells = [(ox + dx, oy + dy, role) for dx, dy, role in tpl]
        if any((x + i, y + j) in occupied
               for x, y, _ in cells for i in (-1, 0, 1) for j in (-1, 0, 1)):
            continue
        for x, y, role in cells:
            t.set(x, y, pal[role])
            occupied.add((x, y))
        placed += 1


def vein(t, rng, pal, occupied, length, thick):
    """Veine en marche aléatoire, globalement vers la droite."""
    x, y = rng.randint(2, 6), rng.randint(2, 11)
    for _ in range(40):
        if (x, y) not in occupied:
            break
        x, y = rng.randint(2, 6), rng.randint(2, 11)
    for i in range(length):
        t.set(x, y, pal["l"] if i % 4 == 0 else pal["m"])
        occupied.add((x, y))
        if thick:
            t.set(x, y + 1, pal["d"])
            occupied.add((x, y + 1))
        if rng.random() < 0.8:
            x += 1
        y += rng.choice((-1, 0, 0, 1))
        x = min(max(x, 1), 13)
        y = min(max(y, 1), 12)


def ore_shadow(t):
    """Ombre opaque d'1 px à droite et sous chaque inclusion (lisible sur stone et deepslate)."""
    targets = [(x, y) for x, y in each_pixel()
               if not t.opaque(x, y) and (t.opaque(x - 1, y) or t.opaque(x, y - 1))]
    for x, y in targets:
        t.set(x, y, ORE_SHADOW)


def ore_overlay(t, rng, metal):
    pal = METALS[metal]
    style = pal["style"]
    occ = set()
    if style == "flakes":            # nickel : paillettes
        place_templates(t, rng, pal, FLAKES, 7, occ)
    elif style == "crystals":        # silicium : prismes anguleux
        place_templates(t, rng, pal, CRYSTALS, 4, occ)
        place_templates(t, rng, pal, FLAKES[:1], 2, occ)
    elif style == "veins":           # cobalt : veines épaisses + nodules
        for _ in range(2):
            vein(t, rng, pal, occ, rng.randint(8, 11), True)
        place_templates(t, rng, pal, NODULES[2:], 2, occ)
    elif style == "nodules":         # magnésium : nodules nacrés
        place_templates(t, rng, pal, NODULES, 5, occ)
    elif style == "wires":           # argent natif : fils fins
        for _ in range(3):
            vein(t, rng, pal, occ, rng.randint(4, 6), False)
        place_templates(t, rng, pal, NODULES[2:], 2, occ)
    elif style == "shards":          # platine : éclats + étincelles
        place_templates(t, rng, pal, SHARDS, 4, occ)
        place_templates(t, rng, pal, [SPARKLE], 2, occ)
    elif style == "glow":            # uranium : veine fine + nodules lumineux
        vein(t, rng, pal, occ, rng.randint(7, 10), False)
        place_templates(t, rng, pal, NODULES[:2], 3, occ)
    else:
        raise ValueError(f"style de minerai inconnu : {style}")
    ore_shadow(t)


# --------------------------------------------------------------------------------------
# Blocs de construction
# --------------------------------------------------------------------------------------
def light_armor_block(t, rng):
    """Panneau gris clair, découpe asymétrique à joints fins, nuances d'un seul cran."""
    base = STEEL_5
    rect(t, 0, 0, 15, 15, base)
    rect(t, 1, 1, 4, 9, mix(STEEL_5, STEEL_6, 0.3))        # panneau haut-gauche, un ton plus clair
    rect(t, 1, 12, 14, 14, mix(STEEL_5, STEEL_4, 0.25))    # panneau bas, un ton plus sombre
    hline(t, 1, 14, 10, STEEL_3)                            # joint horizontal (ombre puis lumière)
    hline(t, 1, 14, 11, STEEL_6)
    vline(t, 5, 1, 9, STEEL_3)                              # joint vertical
    vline(t, 6, 1, 9, STEEL_6)
    hline(t, 0, 15, 0, STEEL_6)                             # chants : joint fin entre blocs voisins
    vline(t, 0, 0, 15, STEEL_6)
    hline(t, 0, 15, 15, STEEL_3)
    vline(t, 15, 0, 15, STEEL_3)
    t.set(15, 0, STEEL_4)
    t.set(0, 15, STEEL_4)
    for x, y in ((13, 2), (13, 8), (2, 13), (13, 13)):     # fixations discrètes
        t.set(x, y, STEEL_4)
    wear(t, rng, 7, 1, 14, 9, 4, base, mix(STEEL_5, STEEL_4, 0.5))


def heavy_plate(t, x0, y0, x1, y1):
    """Plaque épaisse : double biseau + chanfreins."""
    rect(t, x0, y0, x1, y1, STEEL_2)
    bevel(t, x0, y0, x1, y1, STEEL_3, STEEL_0)
    bevel(t, x0 + 1, y0 + 1, x1 - 1, y1 - 1, mix(STEEL_2, STEEL_3, 0.5), STEEL_1)
    for x, y in ((x0, y0), (x1, y0), (x0, y1), (x1, y1)):
        t.set(x, y, STEEL_0)


def heavy_armor_block(t, rng):
    """Acier sombre, plaques épaisses décalées façon appareil de briques, rivets."""
    rect(t, 0, 0, 15, 15, STEEL_0)
    heavy_plate(t, 1, 1, 14, 7)
    heavy_plate(t, 1, 8, 8, 14)
    heavy_plate(t, 9, 8, 14, 14)
    for x, y in ((3, 4), (7, 4), (11, 4), (3, 11), (5, 11), (11, 11)):
        rivet(t, x, y, STEEL_4, STEEL_0)
    wear(t, rng, 3, 3, 12, 12, 5, STEEL_2, STEEL_1)


def window_block(t, rng):
    """Cadre acier opaque + vitre cyan translucide (alpha 104) avec deux reflets."""
    rect(t, 0, 0, 15, 15, GLASS)
    hline(t, 3, 13, 13, GLASS_D)
    vline(t, 13, 3, 13, GLASS_D)
    for x, y in each_pixel():
        if 2 <= x <= 13 and 2 <= y <= 13:
            s = x + y
            if (s in (10, 11) and 3 <= x <= 8) or (s == 14 and 6 <= x <= 9):
                t.set(x, y, GLASS_L)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_5, STEEL_2)
    for cx, cy, sx, sy in ((2, 2, 1, 1), (13, 2, -1, 1), (2, 13, 1, -1), (13, 13, -1, -1)):
        c = STEEL_4 if sy == 1 else STEEL_3
        t.set(cx, cy, c)
        t.set(cx + sx, cy, c)
        t.set(cx, cy + sy, c)


# --------------------------------------------------------------------------------------
# Machines P1 : faces avant (la fonction), flancs et dessus communs
# --------------------------------------------------------------------------------------
def solar_panel_top(t, rng):
    solar_grid(t, 0, 0, 3, 3, 4, {6, 7, 19})


def solar_panel_side(t, rng):
    """Chant du panneau en haut, structure porteuse en croisillons, embase à rayures."""
    rect(t, 0, 0, 15, 15, INK)
    hline(t, 0, 15, 0, STEEL_0)
    hline(t, 0, 15, 1, STEEL_5)
    hline(t, 0, 15, 2, SOLAR)
    hline(t, 0, 15, 3, STEEL_1)
    line(t, 4, 4, 11, 11, STEEL_2)
    line(t, 11, 4, 4, 11, STEEL_2)
    for x0 in (1, 12):
        vline(t, x0, 4, 11, STEEL_4)
        vline(t, x0 + 1, 4, 11, STEEL_2)
    hline(t, 0, 15, 12, STEEL_4)
    hazard(t, 0, 13, 15, 13)
    hline(t, 0, 15, 14, STEEL_1)
    hline(t, 0, 15, 15, STEEL_0)
    vline(t, 0, 0, 15, STEEL_0)
    vline(t, 15, 0, 15, STEEL_0)


def solar_panel_bottom(t, rng):
    """Dessous : plaque, croisillons de rigidité, platine de fixation centrale."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    line(t, 2, 3, 12, 13, STEEL_1)
    line(t, 2, 2, 13, 13, STEEL_3)
    line(t, 13, 3, 3, 13, STEEL_1)
    line(t, 13, 2, 2, 13, STEEL_3)
    lit_ring(t, 7.5, 7.5, 1.0, 2.3, STEEL_5, STEEL_4, STEEL_1)
    disc(t, 7.5, 7.5, 1.0, STEEL_0)
    for x, y in ((3, 7), (12, 7)):
        rivet(t, x, y, STEEL_5, STEEL_0)


# --------------------------------------------------------------------------------------
# Variantes avancées : textures de base recolorées (cellules solaires violettes à contacts dorés).
# --------------------------------------------------------------------------------------
SOLAR_ADV_D = rgba(26, 12, 56)
SOLAR_ADV = rgba(58, 30, 120)
SOLAR_ADV_L = rgba(126, 90, 214)
SOLAR_ADV_LINE = rgba(158, 142, 204)
ADVANCED_SOLAR = {SOLAR_D: SOLAR_ADV_D, SOLAR: SOLAR_ADV, SOLAR_L: SOLAR_ADV_L, SOLAR_LINE: SOLAR_ADV_LINE, AMBER: GOLD}


def recolor(t, mapping, keep=None):
    """Remplace des couleurs exactes de la palette ; `keep` = rectangle (x0, y0, x1, y1) laissé intact."""
    for x, y in each_pixel():
        if keep is not None and keep[0] <= x <= keep[2] and keep[1] <= y <= keep[3]:
            continue
        c = t.get(x, y)
        if c in mapping:
            t.set(x, y, mapping[c])


def advanced_solar_panel_top(t, rng):
    """Même découpe que le panneau de base, cellules violettes parcourues d'un collecteur doré."""
    solar_grid(t, 0, 0, 3, 3, 4, {6, 7, 19})
    recolor(t, ADVANCED_SOLAR)
    for j in range(3):
        for i in range(3):
            vline(t, 1 + i * 5 + 1, 1 + j * 5, 1 + j * 5 + 3, GOLD_D)


def advanced_solar_panel_side(t, rng):
    solar_panel_side(t, rng)
    recolor(t, ADVANCED_SOLAR)


def small_cargo_front(t, rng):
    """Double porte, bande de danger horizontale, poignées."""
    machine_front_base(t, STEEL_2)
    hazard(t, 3, 7, 12, 8)
    vline(t, 7, 3, 12, INK)
    vline(t, 8, 3, 12, STEEL_3)
    for x in (6, 9):
        vline(t, x, 10, 11, STEEL_5)
    t.set(4, 10, STEEL_4)
    t.set(11, 10, STEEL_4)
    t.set(11, 4, LED_GREEN)


def large_cargo_front(t, rng):
    """Portes en tôle ondulée, tiges de verrouillage, bandeau de danger."""
    machine_front_base(t, STEEL_2)
    corrugated(t, 3, 5, 12, 12)
    hazard(t, 3, 3, 12, 4)
    vline(t, 7, 5, 12, INK)
    vline(t, 8, 5, 12, STEEL_4)
    for x in (5, 10):
        vline(t, x, 5, 12, STEEL_5)
        vline(t, x + 1, 5, 12, STEEL_1)
    for x, y in ((4, 6), (6, 6), (9, 6), (11, 6), (4, 11), (6, 11), (9, 11), (11, 11)):
        t.set(x, y, STEEL_0)
    t.set(6, 9, AMBER)
    t.set(9, 9, AMBER)
    t.set(6, 8, AMBER_L)
    t.set(9, 8, AMBER_L)


def cargo_side(t, rng, large=False):
    """Flanc en tôle ondulée + plaque d'identification ambre au pochoir."""
    machine_frame(t)
    corrugated(t, 2, 2, 13, 13, 4 if large else 3)
    if large:
        hazard(t, 2, 11, 13, 12)
        panel(t, 5, 4, 10, 7, AMBER, AMBER_L, AMBER_D)
        stencil(t, 6, 5, ["##.#", "#.##"])
    else:
        panel(t, 5, 6, 10, 9, AMBER, AMBER_L, AMBER_D)
        stencil(t, 6, 7, ["#.##", "##.."])
    corner_brackets(t)


def large_cargo_top(t, rng):
    """Toit nervuré, quatre pièces de coin de levage, bande ambre centrale."""
    machine_frame(t)
    corrugated(t, 2, 2, 13, 13, 3, vertical=False)
    hline(t, 2, 13, 7, AMBER)
    hline(t, 2, 13, 8, AMBER_D)
    for x, y in ((2, 2), (12, 2), (2, 12), (12, 12)):
        rect(t, x, y, x + 1, y + 1, STEEL_4)
        t.set(x + 1, y + 1, INK)
    corner_brackets(t)


def conveyor_tube(t, rng):
    """Tube : enveloppe acier, bouche centrale cerclée d'ambre, rouleaux."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    panel(t, 4, 4, 11, 11, AMBER, AMBER_L, AMBER_D)
    inset(t, 5, 5, 10, 10, STEEL_0, INK, STEEL_2)
    for y in (6, 8):
        hline(t, 6, 9, y, STEEL_2)
        t.set(6, y, STEEL_3)
    for x, y in ((2, 2), (12, 2), (2, 12), (12, 12)):
        rivet(t, x, y, STEEL_5, STEEL_1)


def conveyor_junction(t, rng):
    """Jonction : châssis machine, grande bouche ambre, moyeu de tri."""
    machine_frame(t)
    panel(t, 3, 3, 12, 12, AMBER, AMBER_L, AMBER_D)
    inset(t, 4, 4, 11, 11, STEEL_0, INK, STEEL_2)
    for y in (6, 9):
        hline(t, 5, 10, y, STEEL_2)
        t.set(5, y, STEEL_3)
    rect(t, 7, 7, 8, 8, STEEL_4)
    t.set(7, 7, STEEL_6)
    t.set(8, 8, STEEL_2)


# --------------------------------------------------------------------------------------
# Vaisseaux (P2) : gyroscope, train d'atterrissage (cockpit : modèle Blockbench, tools/block_art.py, refonte M8)
# --------------------------------------------------------------------------------------
def gyroscope_top(t, rng):
    """Rotor vu de dessus : jante éclairée, trois repères d'équilibrage ambre, moyeu."""
    machine_frame(t)
    disc(t, 7.5, 7.5, 6.2, INK)
    lit_ring(t, 7.5, 7.5, 5.2, 6.2, STEEL_4, STEEL_3, STEEL_1)
    lit_ring(t, 7.5, 7.5, 2.6, 4.4, STEEL_5, STEEL_4, STEEL_2)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        if 2.6 < math.hypot(dx, dy) <= 4.4:
            a = math.atan2(dy, dx)
            for k in range(3):
                ak = -math.pi / 2 + k * 2 * math.pi / 3
                if abs((a - ak + math.pi) % (2 * math.pi) - math.pi) < 0.3:
                    t.set(x, y, AMBER)
    disc(t, 7.5, 7.5, 2.6, STEEL_1)
    disc(t, 7.5, 7.5, 1.0, AMBER_L)


def gyroscope_side(t, rng):
    """Fenêtre sur la tranche du rotor (traînées de vitesse), axe, bande de danger."""
    machine_frame(t)
    vline(t, 7, 2, 11, STEEL_5)
    vline(t, 8, 2, 11, STEEL_2)
    inset(t, 3, 4, 12, 10, INK, INK, STEEL_3)
    hline(t, 4, 11, 6, STEEL_5)
    hline(t, 4, 11, 7, STEEL_4)
    hline(t, 4, 11, 8, STEEL_2)
    for x in range(4, 12):
        if (x * 2) % 5 == 0:
            t.set(x, 6, STEEL_6)
            t.set(x + 1, 7, STEEL_6)
    t.set(5, 7, AMBER)
    hazard(t, 2, 12, 13, 13)
    t.set(12, 2, LED_GREEN)


def landing_gear_front(t, rng):
    """Patin magnétique : cadre à rayures de danger, semelle striée, voyant de verrouillage."""
    machine_frame(t)
    hazard(t, 2, 2, 13, 13)
    box(t, 4, 4, 11, 11, INK)
    for y in range(5, 11):
        hline(t, 5, 10, y, STEEL_1 if y % 2 else STEEL_0)
    rect(t, 7, 7, 8, 8, LED_AMBER)
    t.set(7, 7, AMBER_L)
    t.set(8, 8, AMBER_D)
    corner_brackets(t)


def landing_gear_side(t, rng):
    """Vérin hydraulique : corps cylindrique, tige chromée, semelle à rayures."""
    machine_frame(t)
    cols = {5: STEEL_4, 6: STEEL_5, 7: STEEL_4, 8: STEEL_3, 9: STEEL_2, 10: STEEL_1}
    for x, c in cols.items():
        vline(t, x, 2, 6, c)
    hline(t, 4, 11, 7, STEEL_1)
    for y in range(8, 11):
        t.set(7, y, STEEL_6)
        t.set(8, y, STEEL_4)
    hazard(t, 2, 11, 13, 12)
    hline(t, 2, 13, 13, STEEL_1)
    rivet(t, 3, 3, STEEL_5, STEEL_1)
    rivet(t, 12, 3, STEEL_5, STEEL_1)


# --------------------------------------------------------------------------------------
# Survie / espace (P5-P7)
# --------------------------------------------------------------------------------------
def medical_room_front(t, rng):
    """Logement clair, croix sarcelle, moniteur cardiaque."""
    machine_front_base(t, STEEL_5)
    rect(t, 7, 3, 8, 6, MED)
    rect(t, 5, 4, 10, 5, MED)
    t.set(7, 3, MED_L)
    hline(t, 5, 6, 4, MED_L)
    t.set(8, 6, MED_D)
    hline(t, 9, 10, 5, MED_D)
    rect(t, 3, 8, 12, 12, SCREEN_D)
    box(t, 3, 8, 12, 12, INK)
    for x, y in ((4, 10), (5, 10), (6, 10), (7, 9), (8, 11), (9, 10), (10, 10), (11, 10)):
        t.set(x, y, LED_GREEN)
    t.set(12, 3, LED_GREEN)


def gas_column(t, x0, y0, x1, y1, light, mid, dark, level_y, bubbles):
    """Colonne vitrée de gaz : vide sombre en haut, gaz + bulles en bas."""
    rect(t, x0, y0, x1, y1, INK)
    rect(t, x0 + 1, y0 + 1, x1 - 1, y1 - 1, mix(INK, dark, 0.5))
    rect(t, x0 + 1, level_y, x1 - 1, y1 - 1, mid)
    vline(t, x1 - 1, level_y, y1 - 1, dark)
    hline(t, x0 + 1, x1 - 1, level_y, light)
    for bx, by in bubbles:
        t.set(bx, by, light)


def oxygen_hydrogen_generator_front(t, rng):
    """Bloc de glace au centre, électrolyseur, colonnes O2 (bleu) et H2 (rouge)."""
    machine_front_base(t, STEEL_1)
    gas_column(t, 3, 3, 6, 12, OXY_L, OXY, OXY_D, 6, [(4, 9), (5, 11)])
    gas_column(t, 9, 3, 12, 12, H2_L, H2, H2_D, 7, [(10, 9), (11, 11)])
    rect(t, 7, 3, 8, 5, ICE)
    t.set(7, 3, ICE_L)
    t.set(8, 5, ICE_D)
    vline(t, 7, 6, 12, STEEL_4)
    vline(t, 8, 6, 12, STEEL_2)
    hline(t, 7, 8, 9, AMBER)


TANK_COLS = {4: STEEL_5, 5: STEEL_6, 6: STEEL_5, 7: STEEL_5, 8: STEEL_5, 9: STEEL_4, 10: STEEL_4, 11: STEEL_3}


def tank_face(t, rng, band, gauge):
    """Réservoir vertical dans sa cage ; bande de couleur du gaz ; manomètre en façade."""
    light, mid, dark = band
    machine_frame(t)
    inset(t, 2, 2, 13, 13, INK, INK, STEEL_1)
    vline(t, 3, 3, 12, STEEL_3)
    vline(t, 12, 3, 12, STEEL_2)
    for x, c in TANK_COLS.items():
        inner = 5 <= x <= 10
        vline(t, x, 3 if inner else 4, 12 if inner else 11, c)
    for x in range(4, 12):
        c = light if x <= 5 else dark if x >= 10 else mid
        t.set(x, 7, c)
        t.set(x, 8, c)
    if gauge:
        rect(t, 7, 4, 8, 5, WHITE)
        t.set(8, 4, INK)
        t.set(8, 5, STEEL_3)
    else:
        rect(t, 6, 10, 9, 11, AMBER)
        stencil(t, 6, 10, ["#.#.", ".#.#"], AMBER_D)


def tank_top(t, rng, band):
    """Dôme du réservoir et volant de vanne à la couleur du gaz."""
    light, mid, dark = band
    machine_frame(t)
    disc(t, 7.5, 7.5, 5.4, INK)
    lit_ring(t, 7.5, 7.5, 2.6, 5.2, STEEL_6, STEEL_5, STEEL_3)
    lit_ring(t, 7.5, 7.5, 1.0, 2.6, light, mid, dark)
    for x, y in ((6, 6), (9, 6), (6, 9), (9, 9)):
        t.set(x, y, INK)
    disc(t, 7.5, 7.5, 1.0, STEEL_2)


def hydrogen_engine_front(t, rng):
    """Radiateur à lames, conduite H2 rouge avec raccords, voyants."""
    machine_front_base(t, STEEL_1)
    for y in range(3, 9):
        hline(t, 3, 12, y, INK if y % 2 else STEEL_3)
        if not y % 2:
            t.set(3, y, STEEL_4)
    hline(t, 3, 12, 10, H2)
    hline(t, 3, 12, 11, H2_D)
    t.set(3, 10, H2_L)
    for x in (5, 10):
        vline(t, x, 10, 11, STEEL_4)
        t.set(x, 9, STEEL_3)
    t.set(10, 12, LED_AMBER)
    t.set(12, 12, LED_GREEN)


def gravity_generator_front(t, rng):
    """Sphère violette au centre d'un anneau de champ en tirets."""
    machine_front_base(t, INK)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        if 3.4 < math.hypot(dx, dy) <= 4.7 and 3 <= x <= 12 and 3 <= y <= 12:
            seg = int((math.atan2(dy, dx) + math.pi) / (math.pi / 6)) % 2
            t.set(x, y, VIOLET if seg == 0 else VIOLET_D)
    shaded_disc(t, 7.5, 7.5, 2.7, VIOLET_L, VIOLET, VIOLET_D)
    t.set(6, 6, WHITE)


def air_vent_front(t, rng):
    """Bouche ronde à volets, voyant O2."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 4.7, INK)
    lit_ring(t, 7.5, 7.5, 3.7, 4.7, STEEL_4, STEEL_3, STEEL_1)
    for y in range(SIZE):
        if y % 2:
            continue
        xs = [x for x in range(SIZE) if math.hypot(x - 7.5, y - 7.5) <= 3.7]
        for x in xs:
            t.set(x, y, STEEL_3)
        if xs:
            t.set(xs[0], y, STEEL_5)
    t.set(12, 3, OXY_L)


def sliding_door_front(t, rng):
    """Deux vantaux biseautés, hublots, rayures de danger, voyants d'ouverture."""
    rect(t, 0, 0, 15, 15, STEEL_3)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 7, 14, STEEL_5, STEEL_1)
    bevel(t, 8, 1, 14, 14, STEEL_5, STEEL_1)
    for x0 in (4, 10):
        rect(t, x0, 3, x0 + 1, 6, CANOPY_D)
        t.set(x0, 3, CANOPY_L)
        t.set(x0 + 1, 6, CANOPY)
    hazard(t, 2, 10, 6, 11)
    hazard(t, 9, 10, 13, 11, flip=True)
    t.set(6, 8, LED_GREEN)
    t.set(9, 8, LED_GREEN)


def sliding_door_side(t, rng):
    """Chant de l'encadrement : rails et fente de coulissement."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    vline(t, 7, 1, 14, INK)
    vline(t, 8, 1, 14, STEEL_0)
    vline(t, 6, 1, 14, STEEL_4)
    vline(t, 9, 1, 14, STEEL_4)
    hazard(t, 2, 2, 5, 3)
    hazard(t, 10, 12, 13, 13)


def sliding_door_top(t, rng):
    """Dessus : rail horizontal à galets."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    hline(t, 1, 14, 7, INK)
    hline(t, 1, 14, 8, STEEL_0)
    for x in (3, 7, 11):
        t.set(x, 7, STEEL_4)
    for x, y in ((3, 3), (12, 3), (3, 11), (12, 11)):
        rivet(t, x, y, STEEL_5, STEEL_1)


class HalfView:
    """Moitié d'une toile 16x32 (porte de 2 blocs, P7_DESIGN §9.6) : y de 0 à 31, seules les lignes de la moitié choisie
    (0-15 pour le haut, 16-31 pour le bas) sont écrites dans la texture 16x16 ; le dessin franchit la jonction sans couture."""
    __slots__ = ("t", "offset")

    def __init__(self, t, half):
        self.t = t
        self.offset = 0 if half == "upper" else SIZE

    def get(self, x, y):
        return self.t.get(x, y - self.offset) if self.offset <= y < self.offset + SIZE else CLEAR

    def set(self, x, y, c):
        if self.offset <= y < self.offset + SIZE:
            self.t.set(x, y - self.offset, c)


def tall_sliding_door_front(c):
    """Panneau de la porte de 2 blocs (16x32) : deux vantaux biseautés sur toute la hauteur, longs hublots en haut, voyants
    à hauteur de main, rainure et rayures de danger en bas ; encadrement continu, aucune ligne à la jonction des blocs."""
    tall = 2 * SIZE - 1
    rect(c, 0, 0, 15, tall, STEEL_3)
    box(c, 0, 0, 15, tall, STEEL_0)
    bevel(c, 1, 1, 7, tall - 1, STEEL_5, STEEL_1)
    bevel(c, 8, 1, 14, tall - 1, STEEL_5, STEEL_1)
    for x0 in (4, 10):
        # Hublot étroit et haut, reflet en haut, lèvre en bas.
        rect(c, x0, 4, x0 + 1, 12, CANOPY_D)
        vline(c, x0, 4, 7, CANOPY)
        c.set(x0, 4, CANOPY_L)
        c.set(x0 + 1, 12, CANOPY)
        hline(c, x0, x0 + 1, 13, STEEL_1)
    # Voyants d'ouverture près du joint des vantaux, à hauteur de main (haut du bloc du bas).
    c.set(6, 18, LED_GREEN)
    c.set(9, 18, LED_GREEN)
    c.set(6, 19, LED_GREEN_D)
    c.set(9, 19, LED_GREEN_D)
    # Rainure de renfort, puis plinthe à rayures de danger.
    hline(c, 2, 6, 22, STEEL_1)
    hline(c, 9, 13, 22, STEEL_1)
    hline(c, 2, 6, 23, STEEL_4)
    hline(c, 9, 13, 23, STEEL_4)
    hazard(c, 2, 26, 6, 27)
    hazard(c, 9, 26, 13, 27, flip=True)


def sliding_door_front_tall(t, rng, half):
    tall_sliding_door_front(HalfView(t, half))


def tall_sliding_door_side(c):
    """Chant de la porte de 2 blocs (16x32) : rails et fente de coulissement continus, repères de danger aux deux bouts."""
    tall = 2 * SIZE - 1
    rect(c, 0, 0, 15, tall, STEEL_2)
    box(c, 0, 0, 15, tall, STEEL_0)
    bevel(c, 1, 1, 14, tall - 1, STEEL_4, STEEL_1)
    vline(c, 7, 1, tall - 1, INK)
    vline(c, 8, 1, tall - 1, STEEL_0)
    vline(c, 6, 1, tall - 1, STEEL_4)
    vline(c, 9, 1, tall - 1, STEEL_4)
    hazard(c, 2, 2, 5, 3)
    hazard(c, 10, tall - 3, 13, tall - 2)


def sliding_door_side_tall(t, rng, half):
    tall_sliding_door_side(HalfView(t, half))


def sliding_door_item(t, rng):
    """Icône de la porte de 2 blocs entière : encadrement, deux vantaux, hublots, voyants, plinthe rayée."""
    rect(t, 3, 0, 12, 15, STEEL_3)
    box(t, 3, 0, 12, 15, STEEL_0)
    bevel(t, 4, 1, 7, 14, STEEL_5, STEEL_1)
    bevel(t, 8, 1, 11, 14, STEEL_5, STEEL_1)
    for x in (5, 10):
        vline(t, x, 2, 6, CANOPY_D)
        t.set(x, 2, CANOPY_L)
    t.set(6, 8, LED_GREEN)
    t.set(9, 8, LED_GREEN)
    hazard(t, 5, 11, 6, 12)
    hazard(t, 9, 11, 10, 12, flip=True)


def hangar_door_front(t, rng):
    """Rideau à lames horizontales (porte de hangar) : lames biseautées, fentes sombres, bord inférieur rayé, voyant."""
    rect(t, 0, 0, 15, 15, STEEL_3)
    for y0 in range(0, 13, 3):
        hline(t, 0, 15, y0, STEEL_5)
        hline(t, 0, 15, y0 + 1, STEEL_3)
        hline(t, 0, 15, y0 + 2, STEEL_1)
    for y0 in range(2, 13, 3):
        t.set(3, y0, INK)
        t.set(12, y0, INK)
    hazard(t, 0, 14, 15, 15)
    vline(t, 0, 0, 13, STEEL_2)
    vline(t, 15, 0, 13, STEEL_0)
    t.set(8, 7, LED_AMBER)


def hangar_door_side(t, rng):
    """Chant du rideau : tranche des lames dans le rail latéral."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    for y0 in range(0, 13, 3):
        hline(t, 1, 14, y0, STEEL_4)
        hline(t, 1, 14, y0 + 2, STEEL_0)
    vline(t, 6, 0, 15, INK)
    vline(t, 9, 0, 15, INK)
    hazard(t, 0, 14, 15, 15)


def hangar_door_top(t, rng):
    """Dessus et dessous du rideau : lame de bout avec joint d'étanchéité."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    hline(t, 1, 14, 7, INK)
    hline(t, 1, 14, 8, INK)
    for x in (2, 6, 10, 13):
        t.set(x, 7, STEEL_1)


def hangar_door_housing(t, rng):
    """Caisson d'enroulement : tôle rivetée, fente du rideau, feu de manœuvre."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    hline(t, 1, 14, 12, INK)
    hline(t, 1, 14, 13, STEEL_0)
    hazard(t, 2, 3, 6, 4)
    hazard(t, 9, 3, 13, 4, flip=True)
    for x, y in ((2, 7), (13, 7)):
        rivet(t, x, y, STEEL_5, STEEL_0)
    t.set(7, 8, LED_AMBER)
    t.set(8, 8, LED_RED)


def hangar_shutter_front(t, rng):
    """Caisson de la porte de hangar, faces de la normale : carter riveté de l'enrouleur, bande à rayures de danger au-dessus
    de la fente de sortie (bas de la texture = côté du rideau), feu de manœuvre ambre."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    # Carter de l'enrouleur : tôle bombée, joint central.
    panel(t, 2, 2, 13, 9, STEEL_3, STEEL_5, STEEL_1)
    hline(t, 3, 12, 5, STEEL_4)
    hline(t, 3, 12, 6, STEEL_2)
    for x, y in ((3, 3), (12, 3), (3, 8), (12, 8)):
        rivet(t, x, y, STEEL_5, STEEL_1)
    t.set(7, 3, LED_AMBER)
    t.set(8, 3, AMBER_D)
    # Bande de danger, puis lèvre de la fente.
    hazard(t, 1, 11, 14, 13)
    hline(t, 1, 14, 10, STEEL_0)
    hline(t, 1, 14, 14, INK)


def hangar_shutter_side(t, rng):
    """Caisson, faces de la largeur : flasque du moteur d'enroulement (moyeu boulonné), repères de danger aux coins bas."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    lit_ring(t, 7.5, 6.5, 2.2, 4.6, STEEL_5, STEEL_3, STEEL_1)
    shaded_disc(t, 7.5, 6.5, 2.0, STEEL_4, STEEL_2, STEEL_0)
    t.set(7, 6, INK)
    t.set(8, 7, INK)
    for x, y in ((2, 2), (12, 2)):
        bolt(t, x, y)
    hazard(t, 1, 12, 4, 13)
    hazard(t, 11, 12, 14, 13, flip=True)
    hline(t, 1, 14, 14, INK)


def hangar_shutter_top(t, rng):
    """Caisson, face du support : platine de fixation boulonnée, nervures."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    panel(t, 3, 3, 12, 12, STEEL_3, STEEL_4, STEEL_1)
    hline(t, 4, 11, 7, STEEL_1)
    hline(t, 4, 11, 8, STEEL_4)
    for x, y in ((1, 1), (13, 1), (1, 13), (13, 13)):
        bolt(t, x, y)


def hangar_shutter_slot(t, rng):
    """Caisson, face de sortie : fente du rideau sur toute la largeur (lignes 6 à 9, au droit du panneau), brosses
    d'étanchéité, rayures de danger de part et d'autre."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    hazard(t, 1, 2, 14, 3)
    hazard(t, 1, 12, 14, 13, flip=True)
    rect(t, 0, 5, 15, 10, STEEL_1)
    rect(t, 0, 6, 15, 9, INK)
    for x in range(0, 16, 2):
        t.set(x, 6, STEEL_0)
        t.set(x + 1, 9, STEEL_0)
    hline(t, 0, 15, 5, STEEL_4)
    hline(t, 0, 15, 10, STEEL_0)


def hangar_shutter_curtain(t, rng):
    """Rideau : lames d'acier horizontales d'une période de 4 px (un rideau qui se déroule par quarts de case montre toujours
    des lames entières, sans saut entre deux cases) : arête claire, corps, ombre, rainure ; verrous de vent aux bouts, guides
    latéraux."""
    for y0 in range(0, SIZE, 4):
        hline(t, 0, 15, y0, STEEL_6)
        hline(t, 0, 15, y0 + 1, STEEL_4)
        hline(t, 0, 15, y0 + 2, STEEL_3)
        hline(t, 0, 15, y0 + 3, STEEL_1)
        for x in (2, 13):
            t.set(x, y0 + 1, STEEL_2)
            t.set(x, y0 + 2, STEEL_1)
    vline(t, 0, 0, 15, STEEL_2)
    vline(t, 15, 0, 15, STEEL_2)


def hangar_shutter_curtain_edge(t, rng):
    """Chant et dessus du rideau : tranches des lames (même période de 4 px) ; la ligne 3 (rainure) sert de joint entre deux
    cases entièrement déroulées."""
    for y0 in range(0, SIZE, 4):
        hline(t, 0, 15, y0, STEEL_5)
        hline(t, 0, 15, y0 + 1, STEEL_3)
        hline(t, 0, 15, y0 + 2, STEEL_2)
        hline(t, 0, 15, y0 + 3, STEEL_0)


def hangar_shutter_seal(t, rng):
    """Barre de joint au bord mobile du rideau : rayures de danger ambre et encre (dessus et dessous), lisière en caoutchouc."""
    hazard(t, 0, 0, 15, 15)
    hline(t, 0, 15, 5, STEEL_0)
    hline(t, 0, 15, 10, STEEL_0)


def hangar_shutter_item(t, rng):
    """Icône : caisson à rayures de danger et rideau à lames à demi déroulé."""
    rect(t, 1, 1, 14, 5, STEEL_2)
    box(t, 1, 1, 14, 5, STEEL_0)
    hline(t, 2, 13, 2, STEEL_4)
    hazard(t, 2, 3, 13, 4)
    t.set(12, 2, LED_AMBER)
    for y0 in range(6, 13, 2):
        hline(t, 3, 12, y0, STEEL_5)
        hline(t, 3, 12, y0 + 1, STEEL_1)
    vline(t, 2, 6, 13, STEEL_0)
    vline(t, 13, 6, 13, STEEL_0)
    hazard(t, 3, 14, 12, 14)
    hline(t, 2, 13, 15, INK)


def antenna_front(t, rng):
    """Écran sombre : mât à feu rouge et ondes radio cyan."""
    machine_front_base(t, SCREEN_D)
    for r0, r1, c in ((1.6, 2.4, ION_L), (3.3, 4.1, ION), (5.0, 5.8, ION_D)):
        for x, y in each_pixel():
            dx, dy = x - 5, y - 6
            d = math.hypot(dx, dy)
            if (r0 < d <= r1 and dx > 0.5 and abs(dy) <= dx * 1.3 + 0.5
                    and 3 <= x <= 12 and 3 <= y <= 12):
                t.set(x, y, c)
    vline(t, 5, 7, 12, STEEL_4)
    t.set(4, 12, STEEL_3)
    t.set(6, 12, STEEL_3)
    t.set(5, 6, LED_RED)


def antenna_side(t, rng):
    """Treillis porteur : montants, croisillons, balisage ambre."""
    machine_frame(t)
    rect(t, 2, 2, 13, 13, INK)
    for (ax, ay), (bx, by) in (((4, 3), (11, 7)), ((4, 7), (11, 3)),
                               ((4, 8), (11, 12)), ((4, 12), (11, 8))):
        line(t, ax, ay, bx, by, STEEL_3)
    vline(t, 2, 2, 13, STEEL_5)
    vline(t, 3, 2, 13, STEEL_3)
    vline(t, 12, 2, 13, STEEL_4)
    vline(t, 13, 2, 13, STEEL_2)
    for y in (7, 8):
        for x in (2, 3, 12, 13):
            t.set(x, y, AMBER if y == 7 else AMBER_D)


def beacon_front(t, rng):
    """Optique de balise ambre/blanc sous cage."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 5.0, mix(STEEL_1, AMBER, 0.3))
    disc(t, 7.5, 7.5, 4.4, AMBER_D)
    disc(t, 7.5, 7.5, 3.6, AMBER)
    disc(t, 7.5, 7.5, 2.4, AMBER_L)
    disc(t, 7.5, 7.5, 1.0, WHITE)
    for x, y in each_pixel():
        if math.hypot(x - 7.5, y - 7.5) <= 4.4 and (x in (5, 10) or y in (5, 10)):
            t.set(x, y, STEEL_2)


# --------------------------------------------------------------------------------------
# Interactions entre grilles (P8, lot B) : connecteur, bloc de fusion, plaque magnétique
# --------------------------------------------------------------------------------------
def connector_front(t, rng, state="unlinked"):
    """Port annulaire : collerette biseautée, quatre verrous, anneau d'état (acier, ambre prêt, vert verrouillé)."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 5.2, INK)
    lit_ring(t, 7.5, 7.5, 4.0, 5.2, STEEL_5, STEEL_3, STEEL_1)
    light, mid, dark = {
        "unlinked": (STEEL_4, STEEL_2, STEEL_0),
        "ready": (AMBER_L, AMBER, AMBER_D),
        "locked": (mix(LED_GREEN, WHITE, 0.35), LED_GREEN, LED_GREEN_D),
    }[state]
    lit_ring(t, 7.5, 7.5, 2.9, 4.0, light, mid, dark, concave=True)
    disc(t, 7.5, 7.5, 2.9, INK)
    disc(t, 7.5, 7.5, 1.7, STEEL_1)
    t.set(7, 7, STEEL_3)
    # Verrous aux quatre points cardinaux de la collerette.
    for x, y in ((7, 2), (8, 2), (7, 13), (8, 13), (2, 7), (2, 8), (13, 7), (13, 8)):
        t.set(x, y, STEEL_5 if state == "unlinked" else mid)
    if state == "locked":
        for x, y in ((7, 3), (8, 3), (7, 12), (8, 12), (3, 7), (3, 8), (12, 7), (12, 8)):
            t.set(x, y, dark)


def connector_side(t, rng, state="unlinked"):
    """Flanc : bride de convoyeur (accès des tubes), bande de danger côté port, voyant d'état (éteint, ambre, vert).

    Le port est caché une fois deux connecteurs face à face : le voyant du flanc rend l'état lisible de l'extérieur."""
    machine_frame(t)
    box(t, 4, 4, 11, 11, INK)
    panel(t, 5, 5, 10, 10, STEEL_3, STEEL_5, STEEL_1)
    disc(t, 7.5, 7.5, 1.8, INK)
    t.set(7, 7, STEEL_2)
    for x, y in ((5, 5), (10, 5), (5, 10), (10, 10)):
        rivet(t, x, y, STEEL_5, STEEL_1)
    hazard(t, 2, 2, 13, 3)
    wear(t, rng, 2, 4, 13, 13, 3, STEEL_2, STEEL_3)
    light, mid, dark = {
        "unlinked": (STEEL_2, STEEL_1, STEEL_0),
        "ready": (AMBER_L, LED_AMBER, AMBER_D),
        "locked": (mix(LED_GREEN, WHITE, 0.4), LED_GREEN, LED_GREEN_D),
    }[state]
    rect(t, 6, 12, 9, 13, INK)
    hline(t, 7, 8, 12, light)
    hline(t, 7, 8, 13, mid)
    t.set(6, 13, dark)
    t.set(9, 13, dark)


def merge_block_front(t, rng, active=False):
    """Plaque d'accouplement : chevron d'alignement, plots aux coins ; allumé pendant l'alignement."""
    machine_front_base(t, STEEL_1 if not active else mix(STEEL_1, GOLD_D, 0.35))
    on, mid, off = (GOLD_L, GOLD, GOLD_D) if active else (STEEL_5, STEEL_3, STEEL_0)
    # Chevron pointé vers le haut (sens d'alignement des deux blocs).
    for i in range(5):
        t.set(7 - i, 4 + i, on)
        t.set(8 + i, 4 + i, on)
        t.set(7 - i, 5 + i, mid)
        t.set(8 + i, 5 + i, mid)
    vline(t, 7, 7, 11, off if not active else mid)
    vline(t, 8, 7, 11, off if not active else mid)
    for x, y in ((3, 11), (12, 11), (3, 12), (12, 12)):
        t.set(x, y, on)
    if active:
        t.set(7, 4, WHITE)
        t.set(8, 4, WHITE)


def magnetic_plate_front(t, rng):
    """Semelle magnétique : bobines concentriques sombres, liseré de danger, voyant de verrouillage."""
    rect(t, 0, 0, 15, 15, STEEL_1)
    box(t, 0, 0, 15, 15, STEEL_0)
    hazard(t, 1, 1, 14, 2)
    hazard(t, 1, 13, 14, 14, flip=True)
    for r, c in ((5.4, STEEL_0), (4.4, STEEL_2), (3.4, STEEL_0), (2.4, STEEL_2), (1.4, STEEL_0)):
        disc(t, 7.5, 7.5, r, c)
    t.set(7, 7, LED_AMBER)
    t.set(8, 8, AMBER_D)
    wear(t, rng, 1, 3, 14, 12, 3, STEEL_1, STEEL_2)


def magnetic_plate_side(t, rng):
    """Chant de la semelle et fût : acier strié, rivets."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    for y in range(2, 14, 3):
        hline(t, 1, 14, y, STEEL_3)
        hline(t, 1, 14, y + 1, STEEL_1)
    for x, y in ((2, 2), (13, 2), (2, 13), (13, 13)):
        rivet(t, x, y, STEEL_5, STEEL_1)
    wear(t, rng, 1, 1, 14, 14, 3, STEEL_2, STEEL_3)


# --------------------------------------------------------------------------------------
# Logique (P9, lot 2) : minuterie, capteur, contrôleur d'événements, panneau de boutons, lampe
# --------------------------------------------------------------------------------------
DIGIT_ROWS = {
    "0": ("###", "#.#", "#.#", "#.#", "###"),
    "5": ("###", "#..", "###", "..#", "###"),
    "3": ("###", "..#", "###", "..#", "###"),
}


def digits(t, x, y, text, on, off):
    """Chiffres à segments 3x5 (allumés `on`, segments éteints `off` en fond)."""
    for i, ch in enumerate(text):
        rows = DIGIT_ROWS[ch]
        for j, row in enumerate(rows):
            for k, px in enumerate(row):
                t.set(x + i * 4 + k, y + j, on if px == "#" else off)


def timer_block_front(t, rng, on=False):
    """Afficheur de décompte à segments sur écran sombre, anneau de progression ; ambre allumé pendant le décompte."""
    machine_front_base(t, SCREEN_D)
    lit, dim = (AMBER_L, mix(SCREEN_D, AMBER_D, 0.25)) if on else (mix(SCREEN_L, STEEL_3, 0.5), mix(SCREEN_D, STEEL_1, 0.25))
    digits(t, 3, 4, "0", lit, dim)
    digits(t, 9, 4, "5", lit, dim)
    # Deux-points entre les chiffres, puis barre de progression.
    t.set(7, 5, lit)
    t.set(7, 7, lit)
    rect(t, 3, 11, 12, 12, INK)
    filled = 6 if on else 0
    hline(t, 4, 4 + filled, 11, AMBER if on else STEEL_1)
    hline(t, 4 + filled + 1, 11, 11, STEEL_1)
    t.set(12, 3, LED_GREEN if on else LED_GREEN_D)


def sensor_front(t, rng, active=False):
    """Œil de détection : lentille sombre sous collerette, arcs de balayage (cyan actifs, éteints sinon)."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 5.4, INK)
    lit_ring(t, 7.5, 7.5, 4.3, 5.4, STEEL_5, STEEL_3, STEEL_1)
    arc, arc_d = (ION_L, ION) if active else (STEEL_3, STEEL_2)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        d = math.hypot(dx, dy)
        if 2.6 < d <= 3.6 and dy < -0.5 and abs(dx) <= 3.4:
            t.set(x, y, arc)
        elif 2.6 < d <= 3.6 and dy > 0.5 and abs(dx) <= 3.4:
            t.set(x, y, arc_d)
    shaded_disc(t, 7.5, 7.5, 1.9, ION_L if active else STEEL_4, ION if active else STEEL_2, ION_D if active else STEEL_0)
    t.set(7, 7, WHITE if active else STEEL_5)
    t.set(12, 12, LED_GREEN if active else LED_GREEN_D)


def event_controller_front(t, rng, active=False):
    """Écran à courbe et seuil en tirets : la courbe franchit le seuil (ambre) quand la condition est remplie."""
    machine_front_base(t, SCREEN_D)
    for x in range(3, 13, 2):
        t.set(x, 7, AMBER_D if not active else AMBER)
    curve = [11, 11, 10, 10, 9, 8, 7, 6, 5, 5] if active else [11, 11, 10, 10, 10, 9, 9, 9, 10, 10]
    for i, y in enumerate(curve):
        x = 3 + i
        t.set(x, y, SCREEN_G if not active or y > 7 else AMBER_L)
        if y < 12:
            t.set(x, y + 1, SCREEN)
    t.set(12, 3, LED_AMBER if active else LED_GREEN_D)


# Coins haut-gauche des quatre boutons (4 × 4 pixels) : 1 en haut à gauche, 2 en haut à droite, 3 et 4 en bas. La détection
# du bouton appuyé lit la même disposition (ButtonPanelLayout, côté Java) : les garder ensemble.
BUTTON_PANEL_CORNERS = ((3, 3), (9, 3), (3, 9), (9, 9))


def button_panel_front(t, rng, lit=None):
    """Quatre boutons en relief séparés par une croix ; lit = indice du bouton appuyé : enfoncé et allumé, lui seul."""
    machine_front_base(t, STEEL_1)
    vline(t, 7, 3, 12, STEEL_0)
    vline(t, 8, 3, 12, STEEL_2)
    hline(t, 3, 12, 7, STEEL_0)
    hline(t, 3, 12, 8, STEEL_2)
    for i, (x0, y0) in enumerate(BUTTON_PANEL_CORNERS):
        x1, y1 = x0 + 3, y0 + 3
        if i == lit:
            # Enfoncé : ombre en haut et à gauche, lèvre éclairée en bas et à droite, cœur ambre lumineux.
            rect(t, x0, y0, x1, y1, AMBER)
            hline(t, x0, x1, y0, AMBER_D)
            vline(t, x0, y0, y1, AMBER_D)
            hline(t, x0 + 1, x1, y1, AMBER_L)
            vline(t, x1, y0 + 1, y1, AMBER_L)
            rect(t, x0 + 1, y0 + 1, x0 + 2, y0 + 2, AMBER_L)
            t.set(x0 + 1, y0 + 1, mix(AMBER_L, WHITE, 0.6))
        else:
            # Au repos : chapeau d'acier en relief, voyant éteint.
            rect(t, x0, y0, x1, y1, STEEL_3)
            hline(t, x0, x1 - 1, y0, STEEL_5)
            vline(t, x0, y0, y1 - 1, STEEL_5)
            hline(t, x0 + 1, x1, y1, STEEL_2)
            vline(t, x1, y0 + 1, y1, STEEL_2)
            rect(t, x0 + 1, y0 + 1, x0 + 2, y0 + 2, STEEL_4)
            t.set(x0 + 1, y0 + 1, AMBER_D)


def interior_light(t, rng, on=False):
    """Plafonnier : cadre acier, diffuseur à lamelles (blanc chaud allumé, gris éteint)."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    base, hi, lo = (rgba(255, 244, 214), WHITE, rgba(238, 214, 160)) if on else (STEEL_4, STEEL_5, STEEL_3)
    rect(t, 3, 3, 12, 12, base)
    box(t, 2, 2, 13, 13, INK)
    for y in range(4, 12, 3):
        hline(t, 3, 12, y, lo)
    hline(t, 3, 12, 3, hi)
    for x, y in ((1, 1), (14, 1), (1, 14), (14, 14)):
        t.set(x, y, STEEL_5)


# --------------------------------------------------------------------------------------
# Bloc programmable (P9, lot 6) : écran de code
# --------------------------------------------------------------------------------------
def programmable_block_front(t, rng, on=False):
    """Écran de code : lignes indentées (mots-clés ambre, fonctions cyan, nombres verts), curseur ; éteint, lignes ternes."""
    machine_front_base(t, SCREEN_D)
    if on:
        palette = {"kw": AMBER_L, "fn": SCREEN_L, "txt": STEEL_5, "num": LED_GREEN}
    else:
        dim = mix(SCREEN_D, STEEL_2, 0.45)
        palette = {"kw": dim, "fn": dim, "txt": mix(SCREEN_D, STEEL_2, 0.3), "num": dim}
    # (ligne, indentation, segments (longueur, couleur)) : « if get(…) then », « act(…) », « echo(1) », « end ».
    rows = [
        (4, 0, [(2, "kw"), (4, "fn")]),
        (6, 1, [(3, "fn"), (3, "txt")]),
        (8, 1, [(3, "fn"), (1, "num")]),
        (10, 0, [(3, "kw")]),
    ]
    for y, indent, segments in rows:
        x = 3 + 2 * indent
        for length, kind in segments:
            hline(t, x, min(12, x + length - 1), y, palette[kind])
            x += length + 1
    if on:
        vline(t, 7, 10, 10, WHITE)
    # Barre d'état : voyant vert allumé quand le programme est prêt.
    hline(t, 3, 12, 12, INK)
    t.set(3, 12, LED_GREEN if on else LED_GREEN_D)
    hline(t, 5, 7, 12, SCREEN if on else STEEL_1)


# --------------------------------------------------------------------------------------
# Outils de vaisseau (P9, lot 3) : foreuse, soudeuse, meuleuse
# Face avant = tête de travail ; flancs symétriques gauche/droite (les deux flancs et le dessus/dessous partagent la
# texture) ; arrière = platine de convoyeur. Couleur de fonction : ambre (foreuse), cyan (soudeuse), rouge (meuleuse).
# --------------------------------------------------------------------------------------
TOOL_TAG = {
    "drill": (AMBER_L, AMBER, AMBER_D),
    "welder": (ION_L, ION, ION_D),
    "grinder": (H2_L, H2, H2_D),
}


def _px(v):
    """Coordonnée réelle (centre de l'image en 7,5) vers indice de pixel."""
    return int(math.floor(v + 0.5))


def ship_drill_front(t, rng):
    """Tête de forage de face : couronne de huit picots ambrés, cône à cannelures en spirale, pointe en carbure."""
    machine_frame(t)
    disc(t, 7.5, 7.5, 6.7, INK)
    lit_ring(t, 7.5, 7.5, 5.7, 6.7, STEEL_5, STEEL_3, STEEL_1)
    # Quatre cannelures larges qui s'enroulent vers la pointe : arête éclairée, gorge sombre, flanc en dégradé.
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        d = math.hypot(dx, dy)
        if 1.5 < d <= 5.7:
            a = (math.atan2(dy, dx) + 0.32 * d) % (math.pi / 2)
            if a < 0.3:
                t.set(x, y, STEEL_6)
            elif a < 0.75:
                t.set(x, y, STEEL_1)
            else:
                t.set(x, y, STEEL_4 if d < 3.4 else STEEL_3)
    for k in range(8):
        a = k * math.pi / 4 + math.pi / 8
        px, py = _px(7.5 + 6.2 * math.cos(a)), _px(7.5 + 6.2 * math.sin(a))
        t.set(px, py, AMBER_L if py < 8 else AMBER)
    disc(t, 7.5, 7.5, 1.5, COPPER_D)
    disc(t, 7.5, 7.5, 1.0, COPPER_L)
    t.set(7, 7, WHITE)


def ship_welder_front(t, rng):
    """Trois buses de soudure en triangle dans un logement sombre, flamme bleu-blanc au bout, bandeau de danger."""
    machine_front_base(t, STEEL_0)
    hazard(t, 3, 3, 12, 3)
    for cx, cy in ((4.5, 9.5), (10.5, 9.5), (7.5, 6.0)):
        lit_ring(t, cx, cy, 0.8, 1.7, COPPER_L, COPPER, COPPER_D)
        disc(t, cx, cy, 0.8, ION)
    for x, y in ((4, 9), (10, 9), (7, 5)):
        t.set(x, y, ION_L)
    t.set(7, 6, WHITE)
    hline(t, 4, 11, 12, STEEL_2)
    t.set(7, 12, LED_GREEN)


def ship_grinder_front(t, rng):
    """Disque de meulage à seize dents, carter ambré sur la moitié haute, moyeu boulonné."""
    machine_front_base(t, STEEL_1)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        d = math.hypot(dx, dy)
        if 5.6 < d <= 6.6 and dy < -0.5:
            t.set(x, y, AMBER if dx < 1.0 else AMBER_D)
    disc(t, 7.5, 7.5, 5.6, STEEL_2)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        d = math.hypot(dx, dy)
        if 4.6 < d <= 5.6 and int((math.atan2(dy, dx) + math.pi) / (math.pi / 8)) % 2 == 0:
            t.set(x, y, STEEL_5 if dy < 0 else STEEL_4)
        elif 1.8 < d <= 4.6:
            t.set(x, y, STEEL_4 if dx + dy < 0 else STEEL_3)
    lit_ring(t, 7.5, 7.5, 2.6, 3.2, STEEL_5, STEEL_3, STEEL_1)
    disc(t, 7.5, 7.5, 1.8, STEEL_1)
    for x, y in ((7, 6), (9, 7), (8, 9), (6, 8)):
        t.set(x, y, STEEL_5)
    t.set(7, 7, H2)
    t.set(8, 8, H2_D)


def ship_tool_side(t, rng, kind):
    """Carter d'outil : ailettes de refroidissement, bandeau à la couleur de l'outil, plaque d'identification, rivets."""
    machine_frame(t)
    light, mid, dark = TOOL_TAG[kind]
    vent(t, 3, 3, 12, 6)
    hline(t, 2, 13, 8, mid)
    hline(t, 2, 13, 9, dark)
    for x in (4, 7, 8, 11):
        t.set(x, 8, light)
    rivet(t, 3, 11, STEEL_5, STEEL_1)
    rivet(t, 12, 11, STEEL_5, STEEL_1)
    id_plate(t, 6, 11, 9, 12, mid)
    wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


def ship_tool_back(t, rng, kind):
    """Platine de fixation : quatre boulons, port de convoyeur carré à la couleur de l'outil."""
    machine_frame(t)
    light, mid, dark = TOOL_TAG[kind]
    inset(t, 3, 3, 12, 12, STEEL_2, STEEL_1, STEEL_3)
    for x, y in ((4, 4), (10, 4), (4, 10), (10, 10)):
        bolt(t, x, y)
    box(t, 6, 6, 9, 9, INK)
    rect(t, 7, 7, 8, 8, mid)
    t.set(7, 7, light)
    t.set(8, 8, dark)


# --------------------------------------------------------------------------------------
# Projecteur de plans (P9, lot 5) : lentille d'émission et cube filaire holographique
# --------------------------------------------------------------------------------------
def projector_front(t, rng, active=False):
    """Lentille d'émission sous collerette ; cube filaire projeté (cyan allumé pendant la projection, éteint sinon)."""
    machine_front_base(t, STEEL_0)
    disc(t, 7.5, 7.5, 6.6, INK)
    lit_ring(t, 7.5, 7.5, 5.5, 6.6, STEEL_5, STEEL_3, STEEL_1)
    glass, glass_d = (mix(SCREEN_D, ION_D, 0.5), SCREEN_D) if active else (STEEL_1, STEEL_0)
    disc(t, 7.5, 7.5, 5.5, glass_d)
    disc(t, 7.5, 7.5, 4.2, glass)
    edge, edge_far = (ION_L, ION) if active else (STEEL_3, STEEL_2)
    # Cube filaire en perspective cavalière : face arrière (pâle) décalée en haut à droite de la face avant.
    box(t, 6, 4, 10, 8, edge_far)
    box(t, 4, 6, 8, 10, edge)
    for (x0, y0), (x1, y1) in (((4, 6), (6, 4)), ((8, 6), (10, 4)), ((8, 10), (10, 8))):
        t.set((x0 + x1) // 2, (y0 + y1) // 2, edge_far)
    if active:
        t.set(4, 6, WHITE)
        t.set(5, 5, ION_L)
    t.set(12, 12, LED_GREEN if active else LED_GREEN_D)
    t.set(3, 12, AMBER)


# --------------------------------------------------------------------------------------
# Sous-grilles mécaniques (P9, lot 1) : rotor, charnière, piston et leurs têtes
# Code couleur : cuivre (moteur) pour les bases, ambre pour les têtes (pièce mobile).
# --------------------------------------------------------------------------------------
JOINT_TAG = {"rotor": COPPER, "hinge": COPPER, "piston": COPPER}


def joint_bolt_circle(t, cx, cy, r, n, light=STEEL_5, dark=STEEL_1):
    """Couronne de n boulons (repères de calage) autour de (cx, cy)."""
    for i in range(n):
        a = 2.0 * math.pi * i / n + math.pi / n
        x = round(cx + r * math.cos(a))
        y = round(cy + r * math.sin(a))
        t.set(x, y, light)
        if 0 <= x + 1 < 16 and 0 <= y + 1 < 16:
            t.set(x + 1, y + 1, dark)


def rotor_front(t, rng):
    """Plateau tournant vu de face : jante éclairée, couronne de boulons, moyeu cuivre, repère de zéro ambre."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 6.0, INK)
    lit_ring(t, 7.5, 7.5, 4.6, 6.0, STEEL_5, STEEL_3, STEEL_1)
    disc(t, 7.5, 7.5, 4.6, STEEL_2)
    joint_bolt_circle(t, 7.5, 7.5, 3.6, 6)
    lit_ring(t, 7.5, 7.5, 1.2, 2.2, COPPER_L, COPPER, COPPER_D)
    disc(t, 7.5, 7.5, 1.2, INK)
    vline(t, 7, 1, 2, AMBER)
    vline(t, 8, 1, 2, AMBER_D)


def joint_side(t, rng, kind):
    """Flanc d'une base : carter, bande moteur cuivrée, ailettes, bande de danger côté tête."""
    machine_frame(t)
    hazard(t, 2, 2, 13, 3)
    for x in range(3, 13):
        c = STEEL_3 if x % 2 == 1 else INK
        vline(t, x, 5, 7, c)
    hline(t, 2, 13, 9, COPPER_L)
    hline(t, 2, 13, 10, COPPER)
    hline(t, 2, 13, 11, COPPER_D)
    for x in (4, 8, 11):
        t.set(x, 10, STEEL_5)
    if kind == "piston":
        # Repères de course gravés.
        for x in (3, 6, 9, 12):
            t.set(x, 12, STEEL_5)
    t.set(12, 6, LED_GREEN)
    wear(t, rng, 2, 4, 13, 13, 3, STEEL_2, STEEL_3)


def joint_back(t, rng, kind):
    """Platine arrière : quatre boulons, bride de convoyeur (la base est un nœud du réseau), plaque cuivre."""
    machine_frame(t)
    inset(t, 3, 3, 12, 12, STEEL_2, STEEL_1, STEEL_3)
    for x, y in ((4, 4), (10, 4), (4, 10), (10, 10)):
        bolt(t, x, y)
    box(t, 5, 5, 10, 10, INK)
    panel(t, 6, 6, 9, 9, STEEL_3, STEEL_5, STEEL_1)
    disc(t, 7.5, 7.5, 1.0, INK)
    id_plate(t, 6, 12, 9, 12, JOINT_TAG[kind])


def hinge_front(t, rng):
    """Charnière vue de face : chape à deux flasques, axe transversal ambre, butées."""
    machine_front_base(t, STEEL_1)
    rect(t, 3, 3, 4, 12, STEEL_4)
    rect(t, 11, 3, 12, 12, STEEL_4)
    vline(t, 3, 3, 12, STEEL_5)
    vline(t, 12, 3, 12, STEEL_2)
    rect(t, 5, 6, 10, 9, INK)
    hline(t, 3, 12, 7, AMBER)
    hline(t, 3, 12, 8, AMBER_D)
    for x in (3, 12):
        t.set(x, 7, AMBER_L)
    for x, y in ((6, 4), (9, 4), (6, 11), (9, 11)):
        t.set(x, y, LED_AMBER)


def piston_front(t, rng):
    """Piston vu de face : alésage du tube, joint cuivré, quatre boulons."""
    machine_front_base(t, STEEL_1)
    disc(t, 7.5, 7.5, 4.8, INK)
    lit_ring(t, 7.5, 7.5, 3.6, 4.8, COPPER_L, COPPER, COPPER_D)
    lit_ring(t, 7.5, 7.5, 2.0, 3.6, STEEL_6, STEEL_4, STEEL_2)
    disc(t, 7.5, 7.5, 2.0, STEEL_1)
    t.set(7, 7, STEEL_3)
    for x, y in ((3, 3), (12, 3), (3, 12), (12, 12)):
        bolt(t, x, y)


def joint_head_front(t, rng, kind):
    """Dessus d'une tête (face où l'on construit) : plateau ambré, grille de fixation, coins renforcés."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    inset(t, 2, 2, 13, 13, STEEL_3, STEEL_1, STEEL_4)
    for x in (4, 7, 8, 11):
        vline(t, x, 3, 12, STEEL_2)
    for y in (4, 7, 8, 11):
        hline(t, 3, 12, y, STEEL_2)
    for x, y in ((2, 2), (13, 2), (2, 13), (13, 13)):
        t.set(x, y, AMBER)
    if kind == "rotor":
        ring(t, 7.5, 7.5, 2.0, 2.8, AMBER_D)
    elif kind == "hinge":
        hline(t, 3, 12, 14, AMBER)
    else:
        disc(t, 7.5, 7.5, 1.6, AMBER_D)
    wear(t, rng, 2, 2, 13, 13, 4, STEEL_3, STEEL_2)


def joint_head_back(t, rng, kind):
    """Dessous d'une tête (contre la base) : roulement ou rotule, couronne de boulons."""
    machine_frame(t, STEEL_1)
    if kind == "piston":
        disc(t, 7.5, 7.5, 3.6, INK)
        lit_ring(t, 7.5, 7.5, 2.0, 3.6, STEEL_6, STEEL_4, STEEL_2)
        disc(t, 7.5, 7.5, 2.0, AMBER_D)
    else:
        disc(t, 7.5, 7.5, 5.6, INK)
        lit_ring(t, 7.5, 7.5, 4.2, 5.6, STEEL_5, STEEL_3, STEEL_1, concave=True)
        disc(t, 7.5, 7.5, 4.2, STEEL_2)
        joint_bolt_circle(t, 7.5, 7.5, 3.2, 6, AMBER_L, AMBER_D)
        disc(t, 7.5, 7.5, 1.4, INK)


def joint_head_side(t, rng, kind):
    """Chant d'une tête : bande de danger mobile, bandeau ambre, rivets."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    hazard(t, 1, 1, 14, 3, flip=True)
    hline(t, 1, 14, 5, AMBER)
    hline(t, 1, 14, 6, AMBER_D)
    for y in range(8, 14, 3):
        hline(t, 1, 14, y, STEEL_3)
        hline(t, 1, 14, y + 1, STEEL_1)
    for x, y in ((2, 8), (13, 8), (2, 13), (13, 13)):
        rivet(t, x, y, STEEL_5, STEEL_1)
    if kind == "hinge":
        disc(t, 7.5, 10.5, 2.4, INK)
        lit_ring(t, 7.5, 10.5, 1.2, 2.4, AMBER_L, AMBER, AMBER_D)
    wear(t, rng, 1, 7, 14, 14, 3, STEEL_2, STEEL_3)


def piston_tube(t, rng):
    """Tube de piston (pièce animée, sans palier) : acier poli, reflets longitudinaux, bagues tous les 8 pixels."""
    for x in range(16):
        c = (STEEL_3, STEEL_4, STEEL_5, STEEL_6, STEEL_5, STEEL_4, STEEL_3, STEEL_2,
             STEEL_3, STEEL_4, STEEL_5, STEEL_6, STEEL_5, STEEL_4, STEEL_3, STEEL_2)[x]
        vline(t, x, 0, 15, c)
    for y in (0, 8):
        hline(t, 0, 15, y, STEEL_1)
        hline(t, 0, 15, y + 1, COPPER_D)


# --------------------------------------------------------------------------------------
# Armes (P9, lot 4) : gatling, lance-missiles, tourelle ; tête de tourelle et missile (blocs internes de rendu)
# --------------------------------------------------------------------------------------
WEAPON_TAG = (rgba(246, 112, 86), rgba(200, 58, 44), rgba(118, 30, 26))
BRASS_L = rgba(250, 214, 120)
BRASS = rgba(212, 162, 64)
BRASS_D = rgba(138, 96, 32)
OLIVE_L = rgba(132, 140, 92)
OLIVE = rgba(92, 100, 62)
OLIVE_D = rgba(58, 64, 40)


def gatling_gun_front(t, rng):
    """Bouche de gatling : six canons en couronne (lèvre claire, âme noire) autour d'un moyeu, carénage biseauté, repère rouge."""
    machine_front_base(t, STEEL_0)
    lit_ring(t, 7.5, 7.5, 5.6, 6.5, STEEL_5, STEEL_3, STEEL_1)
    disc(t, 7.5, 7.5, 5.6, INK)
    for k in range(6):
        a = k * math.pi / 3
        cx, cy = 7.5 + 3.5 * math.cos(a), 7.5 + 3.5 * math.sin(a)
        lit_ring(t, cx, cy, 0.0, 1.5, STEEL_6, STEEL_4, STEEL_2)
        t.set(_px(cx), _px(cy), INK)
    lit_ring(t, 7.5, 7.5, 0.0, 1.0, STEEL_4, STEEL_3, STEEL_1)
    light, mid, dark = WEAPON_TAG
    for x, y, c in ((3, 3, light), (4, 3, mid), (3, 4, mid), (12, 12, dark)):
        t.set(x, y, c)


def missile_launcher_front(t, rng):
    """Bouche du lance-missiles : quatre tubes en carré, ogives rouges à reflet, cloisons sombres."""
    machine_front_base(t, STEEL_0)
    light, mid, dark = WEAPON_TAG
    for cx, cy in ((5.0, 5.0), (10.0, 5.0), (5.0, 10.0), (10.0, 10.0)):
        lit_ring(t, cx, cy, 1.5, 2.6, STEEL_5, STEEL_3, STEEL_1)
        shaded_disc(t, cx, cy, 1.5, light, mid, dark)
        t.set(int(cx - 1), int(cy - 1), WHITE)
    hline(t, 3, 12, 7, INK)
    vline(t, 7, 3, 12, INK)
    t.set(7, 7, STEEL_4)


def weapon_side(t, rng, kind):
    """Carter d'arme : bandeau rouge, glissière d'alimentation (cartouches laiton ou ogives), rivets, aération."""
    machine_frame(t)
    light, mid, dark = WEAPON_TAG
    vent(t, 3, 3, 12, 5)
    hline(t, 2, 13, 7, mid)
    hline(t, 2, 13, 8, dark)
    for x in (3, 6, 9, 12):
        t.set(x, 7, light)
    inset(t, 3, 10, 12, 12, STEEL_0)
    if kind == "missile":
        for x in (4, 8):
            hline(t, x, x + 2, 11, STEEL_6)
            t.set(x + 3, 11, mid)
    elif kind == "missile_turret":
        for x in (4, 8):
            hline(t, x, x + 2, 11, STEEL_6)
            t.set(x + 3, 11, mid)
        t.set(12, 9, AMBER_L)
    elif kind == "turret":
        for x in range(4, 12, 2):
            t.set(x, 11, BRASS)
            t.set(x + 1, 11, BRASS_D)
        t.set(12, 9, LED_GREEN)
    else:
        for x in range(4, 12, 2):
            t.set(x, 11, BRASS_L)
            t.set(x + 1, 11, BRASS)
    rivet(t, 2, 9, STEEL_5, STEEL_1)
    rivet(t, 12, 9, STEEL_5, STEEL_1)
    wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


def weapon_back(t, rng, kind):
    """Platine arrière : quatre boulons, port de convoyeur (munitions) à repère rouge."""
    machine_frame(t)
    light, mid, dark = WEAPON_TAG
    inset(t, 3, 3, 12, 12, STEEL_2, STEEL_1, STEEL_3)
    for x, y in ((4, 4), (10, 4), (4, 10), (10, 10)):
        bolt(t, x, y)
    box(t, 6, 6, 9, 9, INK)
    missiles = kind in ("missile", "missile_turret")
    rect(t, 7, 7, 8, 8, BRASS if not missiles else mid)
    t.set(7, 7, BRASS_L if not missiles else light)
    t.set(8, 8, dark)


def gatling_turret_front(t, rng):
    """Monture de la tourelle : couronne d'orientation lisse à huit boulons, puits central sombre, repères de visée rouges."""
    machine_frame(t, STEEL_1)
    lit_ring(t, 7.5, 7.5, 4.4, 6.6, STEEL_5, STEEL_4, STEEL_2)
    for k in range(8):
        a = k * math.pi / 4 + math.pi / 8
        t.set(_px(7.5 + 5.5 * math.cos(a)), _px(7.5 + 5.5 * math.sin(a)), STEEL_1)
    lit_ring(t, 7.5, 7.5, 2.4, 4.4, STEEL_3, STEEL_2, STEEL_0, concave=True)
    disc(t, 7.5, 7.5, 2.4, INK)
    light, mid, dark = WEAPON_TAG
    for x, y in ((7, 1), (8, 1), (7, 14), (8, 14)):
        t.set(x, y, mid)
    t.set(7, 7, dark)


def turret_head_front(t, rng):
    """Masque de la tête : blindage sombre, viseur à lentille rouge, fentes d'éjection."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    light, mid, dark = WEAPON_TAG
    inset(t, 5, 2, 10, 6, STEEL_0)
    shaded_disc(t, 7.5, 4.0, 1.6, light, mid, dark)
    t.set(7, 3, WHITE)
    for y in (9, 11, 13):
        hline(t, 3, 12, y, STEEL_0)
        hline(t, 3, 12, y - 1, STEEL_3)


def turret_head_side(t, rng):
    """Flanc de la tête : plaques de blindage biseautées, bande rouge, rivets ; sert aussi aux canons."""
    rect(t, 0, 0, 15, 15, STEEL_3)
    box(t, 0, 0, 15, 15, STEEL_0)
    panel(t, 1, 1, 7, 14, STEEL_3, STEEL_5, STEEL_1)
    panel(t, 8, 1, 14, 14, STEEL_3, STEEL_5, STEEL_1)
    light, mid, dark = WEAPON_TAG
    hline(t, 1, 14, 6, mid)
    hline(t, 1, 14, 7, dark)
    for x, y in ((3, 3), (11, 3), (3, 11), (11, 11)):
        rivet(t, x, y, STEEL_6, STEEL_1)
    wear(t, rng, 1, 1, 14, 14, 3, STEEL_3, STEEL_4)


def turret_head_back(t, rng):
    """Arrière de la tête : grille d'aération du mécanisme, trappe de chargement."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    box(t, 0, 0, 15, 15, STEEL_0)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_1)
    vent(t, 3, 2, 12, 8)
    panel(t, 4, 10, 11, 13, STEEL_3, STEEL_5, STEEL_1)
    hline(t, 6, 9, 11, BRASS)


def missile_body(t, rng):
    """Missile (bloc interne de rendu) : fuselage blanc à bande rouge, ogive rouge (haut), ailerons sombres, tuyère (bas)."""
    light, mid, dark = WEAPON_TAG
    rect(t, 0, 0, 15, 15, rgba(226, 230, 234))
    for x in range(16):
        vline(t, x, 0, 15, rgba(240, 243, 246) if x < 6 else rgba(226, 230, 234) if x < 11 else rgba(186, 192, 200))
    rect(t, 0, 0, 15, 3, mid)
    hline(t, 0, 15, 0, light)
    rect(t, 0, 7, 15, 8, mid)
    rect(t, 0, 12, 15, 15, STEEL_1)
    hline(t, 0, 15, 12, STEEL_3)
    for x in (2, 6, 10, 14):
        vline(t, x, 13, 15, INK)


def missile_turret_front(t, rng):
    """Monture de la tourelle lance-missiles : couronne à six boulons clairs, puits sombre à réticule rouge, repères ambre."""
    machine_frame(t, STEEL_1)
    lit_ring(t, 7.5, 7.5, 4.6, 6.7, STEEL_4, STEEL_3, STEEL_1)
    for k in range(6):
        a = k * math.pi / 3 + math.pi / 6
        t.set(_px(7.5 + 5.6 * math.cos(a)), _px(7.5 + 5.6 * math.sin(a)), STEEL_6)
    lit_ring(t, 7.5, 7.5, 2.6, 4.6, STEEL_3, STEEL_2, STEEL_0, concave=True)
    disc(t, 7.5, 7.5, 2.6, INK)
    light, mid, dark = WEAPON_TAG
    hline(t, 6, 9, 7, dark)
    vline(t, 7, 6, 9, dark)
    t.set(7, 7, light)
    for x, y, dx, dy in ((2, 7, 0, 1), (13, 7, 0, 1), (7, 2, 1, 0), (7, 13, 1, 0)):
        t.set(x, y, AMBER)
        t.set(x + dx, y + dy, AMBER_D)


def _missile_mouth(t, x0, y0):
    """Bouche de tube chargée (4 x 4) : lèvre éclairée en haut à gauche, sombre en bas à droite, âme noire, ogive rouge au fond."""
    light, mid, dark = WEAPON_TAG
    rect(t, x0, y0, x0 + 3, y0 + 3, STEEL_2)
    hline(t, x0, x0 + 2, y0, STEEL_5)
    vline(t, x0, y0, y0 + 2, STEEL_4)
    hline(t, x0 + 1, x0 + 3, y0 + 3, STEEL_0)
    vline(t, x0 + 3, y0 + 1, y0 + 3, STEEL_0)
    rect(t, x0 + 1, y0 + 1, x0 + 2, y0 + 2, INK)
    t.set(x0 + 2, y0 + 2, dark)
    t.set(x0 + 1, y0 + 1, shade(mid, 0.8))


def missile_turret_head_front(t, rng):
    """Face du caisson lance-missiles : plaque biseautée derrière les six tubes jointifs (2 rangées de 3), autodirecteur à lentille
    rouge au-dessus, bande de danger sous les tubes ; en bas à droite, la bouche de tube chargée que montrent les six tubes en relief."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    # Autodirecteur (dessus du caisson) : boîtier sombre, lentille rouge.
    light, mid, dark = WEAPON_TAG
    rect(t, 6, 1, 9, 2, STEEL_0)
    shaded_disc(t, 7.5, 1.5, 1.1, light, mid, dark)
    t.set(7, 1, WHITE)
    # Caisson : plaque biseautée, alvéoles des tubes (colonnes 3-5, 6-9, 10-12 ; rangées 4-6 et 8-10).
    panel(t, 2, 3, 13, 11, STEEL_3, STEEL_5, STEEL_1)
    rect(t, 3, 4, 12, 10, STEEL_0)
    hazard(t, 3, 11, 12, 11)
    for x, y in ((2, 3), (13, 3), (2, 11), (13, 11)):
        t.set(x, y, STEEL_1)
    _missile_mouth(t, 12, 12)


def missile_turret_head_side(t, rng):
    """Flanc du caisson : plaques de blindage, bande rouge, chevrons de missile ; métal des tubes et des tourillons dans les coins
    du bas."""
    rect(t, 0, 0, 15, 15, STEEL_3)
    # Boîtier de l'autodirecteur (flancs) : haut de la texture.
    rect(t, 3, 0, 7, 1, STEEL_1)
    hline(t, 3, 7, 0, STEEL_4)
    panel(t, 2, 2, 7, 13, STEEL_3, STEEL_5, STEEL_1)
    panel(t, 8, 2, 13, 13, STEEL_3, STEEL_5, STEEL_1)
    light, mid, dark = WEAPON_TAG
    hline(t, 2, 13, 7, mid)
    hline(t, 2, 13, 8, dark)
    for x in (4, 10):
        t.set(x, 5, light)
        t.set(x + 1, 4, light)
        t.set(x + 1, 6, mid)
        t.set(x + 2, 5, mid)
    for x, y in ((3, 3), (12, 3), (3, 12), (12, 12)):
        rivet(t, x, y, STEEL_6, STEEL_1)
    wear(t, rng, 2, 2, 13, 13, 3, STEEL_3, STEEL_4)
    # Tubes (flancs, dessus, dessous) : fûts d'acier sombre cerclés.
    rect(t, 0, 12, 1, 15, STEEL_2)
    rect(t, 0, 14, 3, 15, STEEL_2)
    hline(t, 0, 3, 14, STEEL_3)
    vline(t, 0, 12, 15, STEEL_3)
    t.set(1, 13, STEEL_1)
    t.set(2, 15, STEEL_1)
    # Tourillons : acier usiné.
    rect(t, 14, 12, 15, 14, STEEL_2)
    vline(t, 14, 12, 14, STEEL_4)


def missile_turret_head_back(t, rng):
    """Arrière du caisson : deux grilles d'échappement des tubes, trappe de rechargement à repère rouge ; bout de tourillon boulonné."""
    rect(t, 0, 0, 15, 15, STEEL_2)
    rect(t, 6, 1, 9, 2, STEEL_1)
    hline(t, 6, 9, 1, STEEL_3)
    panel(t, 2, 3, 13, 11, STEEL_2, STEEL_4, STEEL_0)
    vent(t, 3, 4, 7, 8)
    vent(t, 8, 4, 12, 8)
    light, mid, dark = WEAPON_TAG
    rect(t, 5, 9, 10, 10, STEEL_3)
    hline(t, 5, 10, 9, STEEL_5)
    t.set(7, 10, mid)
    t.set(8, 10, dark)
    rect(t, 12, 13, 14, 15, STEEL_3)
    bolt(t, 13, 14)


def gatling_ammo(t, rng):
    """Caisse de munitions : coffre olive à poignée, bande de cartouches laiton qui dépasse, pochoir."""
    rect(t, 2, 6, 13, 13, OLIVE)
    bevel(t, 2, 6, 13, 13, OLIVE_L, OLIVE_D)
    hline(t, 2, 13, 7, OLIVE_D)
    rect(t, 6, 4, 9, 5, STEEL_3)
    hline(t, 6, 9, 4, STEEL_5)
    for x in range(3, 12, 2):
        vline(t, x, 2, 5, BRASS)
        t.set(x, 1, BRASS_L)
        t.set(x + 1, 3, BRASS_D)
    stencil(t, 5, 9, ("#.#.#", "#.#.#", ".#.#."), rgba(220, 210, 160))
    outline(t)


def missile_item(t, rng):
    """Missile en diagonale : ogive rouge en haut à droite, fuselage blanc, ailerons et tuyère en bas à gauche."""
    light, mid, dark = WEAPON_TAG
    for i in range(3, 13):
        x, y = i, 15 - i
        t.set(x, y, rgba(236, 240, 244))
        t.set(x + 1, y, rgba(196, 202, 210))
        t.set(x, y - 1, WHITE)
    for x, y in ((12, 3), (13, 2), (13, 3), (12, 2), (14, 1)):
        t.set(x, y, mid)
    t.set(13, 1, light)
    t.set(14, 2, dark)
    for x, y in ((7, 8), (8, 7)):
        t.set(x, y, mid)
    for x, y in ((2, 11), (2, 12), (3, 14), (4, 14), (1, 12), (3, 13)):
        t.set(x, y, STEEL_1)
    t.set(2, 13, FIRE_L)
    t.set(1, 14, FIRE)
    outline(t)


# --------------------------------------------------------------------------------------
# Items : matières premières et produits raffinés (fond transparent, contour encre)
# --------------------------------------------------------------------------------------
def raw_ore(t, rng, metal):
    """Trois pépites brutes en volume (3 aplats), éclat, piqûres ponctuelles."""
    pal = METALS[metal]
    lumps = [(7.2 + rng.uniform(-0.4, 0.4), 7.0 + rng.uniform(-0.4, 0.4), 3.6),
             (11.0 + rng.uniform(-0.4, 0.4), 10.6 + rng.uniform(-0.4, 0.4), 2.4),
             (4.4 + rng.uniform(-0.4, 0.4), 11.0 + rng.uniform(-0.4, 0.4), 2.2)]
    for cx, cy, r in sorted(lumps, key=lambda lump: lump[1]):
        shaded_disc(t, cx, cy, r, pal["l"], pal["m"], pal["d"], lo=-0.35, hi=0.4)
        t.set(round(cx - r * 0.5), round(cy - r * 0.5), pal["g"])
    wear(t, rng, 2, 2, 13, 13, 5, pal["m"], pal["d"])
    if pal["style"] in ("shards", "glow", "wires"):
        wear(t, rng, 3, 3, 12, 12, 4, pal["m"], pal["g"])
    outline(t)


def ingot(t, rng, metal):
    """Lingot trapézoïdal vu de trois quarts : dessus clair, arête éclatante, face, poinçon."""
    pal = METALS[metal]
    hline(t, 5, 10, 4, pal["l"])
    hline(t, 4, 11, 5, pal["l"])
    hline(t, 3, 12, 6, pal["g"])
    for y in (7, 8, 9):
        hline(t, 2, 13, y, pal["m"])
    hline(t, 2, 13, 10, pal["d"])
    hline(t, 3, 12, 11, pal["d"])
    vline(t, 2, 7, 9, pal["l"])
    vline(t, 13, 7, 10, pal["d"])
    t.set(11, 5, pal["m"])
    t.set(12, 6, pal["m"])
    t.set(6, 4, pal["g"])
    t.set(7, 8, pal["d"])
    t.set(8, 8, pal["d"])
    if metal == "uranium":
        t.set(5, 8, pal["l"])
        t.set(10, 9, pal["l"])
    outline(t)


def silicon_wafer(t, rng):
    """Galette ronde à méplat, bandes irisées diagonales, quadrillage de puces."""
    irid = [rgba(74, 62, 146), rgba(56, 108, 192), rgba(54, 168, 182),
            rgba(118, 190, 118), rgba(204, 182, 108), rgba(172, 108, 170)]
    for x, y in each_pixel():
        d = math.hypot(x - 7.5, y - 7.5)
        if d <= 6.4 and y <= 12:
            c = irid[int((x - y + 16) / 3.2) % len(irid)]
            if x % 3 == 1 or y % 3 == 1:
                c = shade(c, 0.72)
            if d > 5.4:
                c = shade(c, 0.85)
            t.set(x, y, c)
    t.set(4, 4, WHITE)
    t.set(5, 3, mix(WHITE, irid[1], 0.4))
    outline(t)


def heap(t, rng, pal, pebbles):
    """Tas conique éclairé à gauche ; grains (poudre) ou galets (gravier)."""
    light, mid, dark, grain = pal
    apex_x, apex_y, base_y = 7.5, 5, 13
    for y in range(apex_y, base_y + 1):
        half = 1.0 + (y - apex_y) * 0.7
        for x in range(SIZE):
            dx = x - apex_x
            if abs(dx) <= half:
                k = dx / max(half, 1.0)
                c = light if k < -0.35 else dark if k > 0.45 else mid
                if y == base_y:
                    c = shade(c, 0.85)
                t.set(x, y, c)
    if pebbles:
        for _ in range(7):
            x, y = rng.randint(3, 11), rng.randint(8, 12)
            if t.opaque(x, y) and t.opaque(x + 1, y + 1):
                t.set(x, y, light)
                t.set(x + 1, y, mid)
                t.set(x + 1, y + 1, grain)
    else:
        wear(t, rng, 2, 6, 13, 13, 9, mid, grain)
        wear(t, rng, 2, 6, 13, 13, 4, light, WHITE)
    outline(t)


# --------------------------------------------------------------------------------------
# Items : les 20 composants
# --------------------------------------------------------------------------------------
def steel_plate(t, rng):
    """Plaque d'acier : double biseau, coins chanfreinés, 4 rivets, reflet diagonal."""
    rect(t, 2, 2, 13, 13, STEEL_3)
    bevel(t, 2, 2, 13, 13, STEEL_5, STEEL_1)
    bevel(t, 3, 3, 12, 12, STEEL_4, STEEL_2)
    for x, y in ((2, 2), (13, 2), (2, 13), (13, 13)):
        t.set(x, y, CLEAR)
    for x, y in ((4, 4), (10, 4), (4, 10), (10, 10)):
        rivet(t, x, y, STEEL_6, STEEL_1)
    for i in range(4):
        t.set(6 + i, 9 - i, STEEL_4)
    outline(t)


def interior_plate(t, rng):
    """Plaque intérieure : plus fine et plus claire, deux perçages."""
    rect(t, 2, 4, 13, 11, STEEL_5)
    bevel(t, 2, 4, 13, 11, STEEL_6, STEEL_3)
    for x in (4, 11):
        t.set(x, 7, STEEL_2)
        t.set(x, 8, STEEL_6)
    hline(t, 6, 9, 6, WHITE)
    t.set(10, 9, STEEL_4)
    outline(t)


def construction_component(t, rng):
    """Équerre ambre en L percée + bloc d'acier boulonné."""
    rect(t, 2, 3, 5, 13, AMBER)
    rect(t, 2, 10, 13, 13, AMBER)
    vline(t, 2, 3, 12, AMBER_L)
    hline(t, 2, 4, 3, AMBER_L)
    hline(t, 6, 12, 10, AMBER_L)
    vline(t, 5, 4, 9, AMBER_D)
    vline(t, 13, 11, 13, AMBER_D)
    hline(t, 3, 13, 13, AMBER_D)
    for x, y in ((4, 5), (4, 8), (8, 12), (11, 12)):
        t.set(x, y, INK)
    panel(t, 7, 2, 13, 8, STEEL_3, STEEL_5, STEEL_1)
    bolt(t, 9, 4)
    hline(t, 8, 12, 7, STEEL_2)
    outline(t)


def metal_grid(t, rng):
    """Treillis : cadre biseauté et maille diagonale ajourée."""
    box(t, 2, 2, 13, 13, STEEL_4)
    hline(t, 2, 12, 2, STEEL_5)
    vline(t, 2, 2, 12, STEEL_5)
    hline(t, 3, 13, 13, STEEL_2)
    vline(t, 13, 3, 13, STEEL_2)
    box(t, 3, 3, 12, 12, STEEL_3)
    for x, y in each_pixel():
        if 4 <= x <= 11 and 4 <= y <= 11:
            if (x + y) % 3 == 0:
                t.set(x, y, STEEL_4)
            elif (x - y) % 3 == 0:
                t.set(x, y, STEEL_2)
    outline(t)


def girder(t, rng):
    """Poutre en I extrudée : profil en face, profondeur vers le haut-droite."""
    def mask(x, y):
        if 2 <= x <= 10 and (5 <= y <= 6 or 12 <= y <= 13):
            return True
        return 5 <= x <= 7 and 7 <= y <= 11

    for k in (3, 2, 1):
        for x, y in each_pixel():
            if mask(x, y):
                if not mask(x, y - 1):
                    c = STEEL_4
                elif not mask(x + 1, y):
                    c = STEEL_1
                else:
                    c = STEEL_2
                t.set(x + k, y - k, c)
    for x, y in each_pixel():
        if mask(x, y):
            if not mask(x - 1, y) or not mask(x, y - 1):
                c = STEEL_5
            elif not mask(x + 1, y) or not mask(x, y + 1):
                c = STEEL_2
            else:
                c = STEEL_3
            t.set(x, y, c)
    outline(t)


def tube(t, x0, y0, x1, y1, r, bore, bands=()):
    """Cylindre le long d'un segment, ombré en 4 bandes ; bouche ouverte à l'extrémité (x1, y1)."""
    vx, vy = x1 - x0, y1 - y0
    length = math.hypot(vx, vy)
    ux, uy = vx / length, vy / length
    nx, ny = -uy, ux
    for x, y in each_pixel():
        px, py = x - x0, y - y0
        s = px * ux + py * uy
        q = px * nx + py * ny
        if -0.3 <= s <= length and abs(q) <= r:
            if q < -0.55 * r:
                c = STEEL_4
            elif q < -0.1 * r:
                c = STEEL_6
            elif q <= 0.45 * r:
                c = STEEL_4
            else:
                c = STEEL_2
            if any(abs(s - b * length) < 0.6 for b in bands):
                c = shade(c, 0.8)
            t.set(x, y, c)
    lit_ring(t, x1, y1, bore, r, STEEL_5, STEEL_3, STEEL_2, concave=True)
    disc(t, x1, y1, bore, INK)


def small_steel_tube(t, rng):
    tube(t, 3, 12, 12, 3, 1.6, 0.7)
    outline(t)


def large_steel_tube(t, rng):
    tube(t, 4, 11, 10.5, 4.5, 3.3, 2.0, bands=(0.3, 0.65))
    outline(t)


def motor(t, rng):
    """Moteur : carter acier, bobinage cuivre strié, arbre, pattes."""
    rect(t, 2, 4, 11, 12, STEEL_3)
    bevel(t, 2, 4, 11, 12, STEEL_5, STEEL_1)
    for y in range(5, 12):
        base = COPPER_L if y == 5 else COPPER_D if y >= 10 else COPPER
        for x in range(4, 10):
            t.set(x, y, shade(base, 0.75) if x % 2 else base)
    rect(t, 12, 7, 14, 8, STEEL_5)
    hline(t, 12, 14, 8, STEEL_3)
    hline(t, 3, 4, 13, STEEL_2)
    hline(t, 9, 10, 13, STEEL_2)
    outline(t)


def computer(t, rng):
    """Puce verte : boîtier PCB, broches dorées, die noir, pistes."""
    for p in (4, 6, 9, 11):
        t.set(p, 2, GOLD)
        t.set(p, 13, GOLD_D)
        t.set(2, p, GOLD)
        t.set(13, p, GOLD_D)
    rect(t, 3, 3, 12, 12, PCB)
    bevel(t, 3, 3, 12, 12, PCB_L, PCB_D)
    for x, y in ((4, 4), (11, 4), (4, 11), (11, 11)):
        t.set(x, y, PCB_L)
    hline(t, 4, 5, 7, PCB_L)
    hline(t, 10, 11, 8, PCB_L)
    rect(t, 6, 6, 9, 9, CHIP)
    hline(t, 6, 8, 6, STEEL_2)
    t.set(6, 6, STEEL_4)
    outline(t)


def display(t, rng):
    """Écran : cadre fin, dalle bleue avec reflet diagonal, petit pied."""
    rect(t, 1, 3, 14, 12, STEEL_2)
    bevel(t, 1, 3, 14, 12, STEEL_4, STEEL_0)
    for x, y in each_pixel():
        if 2 <= x <= 13 and 4 <= y <= 11:
            s = x + y
            c = SCREEN_D if s > 16 else SCREEN
            if s in (9, 10):
                c = SCREEN_L
            t.set(x, y, c)
    t.set(3, 5, SCREEN_G)
    hline(t, 7, 8, 13, STEEL_3)
    hline(t, 5, 10, 14, STEEL_2)
    outline(t)


def bulletproof_glass(t, rng):
    """Vitre épaisse cyan : tranche visible en haut et à droite, reflets francs."""
    edge_top = rgba(150, 226, 240, 235)
    edge_side = rgba(40, 118, 140, 235)
    for k in (2, 1):
        hline(t, 2 + k, 11 + k, 4 - k, edge_top)
        vline(t, 11 + k, 4 - k, 13 - k, edge_side)
    rect(t, 2, 4, 11, 13, rgba(104, 206, 228, 196))
    bevel(t, 2, 4, 11, 13, rgba(206, 246, 255, 225), rgba(46, 136, 160, 225))
    for x, y in each_pixel():
        if 3 <= x <= 10 and 5 <= y <= 12 and (x + y in (11, 12) or x + y == 16):
            t.set(x, y, rgba(234, 252, 255, 235))
    outline(t)


def power_cell(t, rng):
    """Pile : borne, collier ambre, fenêtre de charge verte."""
    cols = {4: STEEL_3, 5: STEEL_5, 6: STEEL_3, 7: STEEL_3, 8: STEEL_3, 9: STEEL_2,
            10: STEEL_2, 11: STEEL_1}
    for x, c in cols.items():
        vline(t, x, 4, 13, c)
    rect(t, 6, 2, 9, 3, STEEL_5)
    t.set(9, 3, STEEL_3)
    t.set(6, 2, STEEL_6)
    hline(t, 4, 11, 5, AMBER)
    t.set(5, 5, AMBER_L)
    hline(t, 10, 11, 5, AMBER_D)
    rect(t, 6, 7, 9, 12, INK)
    for y, c in ((8, LED_GREEN_D), (10, LED_GREEN), (11, LED_GREEN)):
        hline(t, 7, 8, y, c)
    t.set(7, 10, mix(LED_GREEN, WHITE, 0.45))
    outline(t)


def solar_cell(t, rng):
    """Module de cellules bleu nuit quadrillées + languette de connexion."""
    solar_grid(t, 1, 3, 3, 2, 3, {8, 9, 16})
    vline(t, 14, 6, 8, STEEL_3)
    t.set(14, 6, STEEL_5)
    outline(t)


def reactor_component(t, rng):
    """Module de combustible : carter rond repéré ambre, cœur orangé incandescent."""
    lit_ring(t, 7.5, 7.5, 4.3, 6.3, STEEL_5, STEEL_3, STEEL_1)
    ring(t, 7.5, 7.5, 3.6, 4.3, INK)
    disc(t, 7.5, 7.5, 3.6, FIRE)
    disc(t, 7.5, 7.5, 2.4, FIRE_L)
    disc(t, 7.5, 7.5, 1.1, FIRE_W)
    for x, y in ((7, 2), (8, 2), (7, 13), (8, 13), (2, 7), (2, 8), (13, 7), (13, 8)):
        t.set(x, y, AMBER)
    outline(t)


def thruster_component(t, rng):
    """Tuyère de profil : chambre, col, divergent évasé, lueur à la sortie."""
    spans = {2: (5, 10), 3: (5, 10), 4: (5, 10), 5: (5, 10), 6: (6, 9), 7: (6, 9),
             8: (5, 10), 9: (4, 11), 10: (4, 11), 11: (3, 12), 12: (2, 13), 13: (2, 13)}
    for x, (a, b) in spans.items():
        for y in range(a, b + 1):
            if y == a:
                c = STEEL_5
            elif y == a + 1:
                c = STEEL_4
            elif y == b:
                c = STEEL_1
            elif y == b - 1:
                c = STEEL_2
            else:
                c = STEEL_3
            t.set(x, y, c)
    vline(t, 4, 5, 10, AMBER)
    t.set(4, 5, AMBER_L)
    t.set(4, 10, AMBER_D)
    vline(t, 2, 6, 9, STEEL_2)
    vline(t, 12, 4, 11, FIRE_D)
    vline(t, 13, 4, 11, FIRE)
    vline(t, 13, 6, 9, FIRE_L)
    outline(t)


def gravity_component(t, rng):
    """Sphère violette en 3 aplats, éclat, anneau de confinement acier incliné."""
    shaded_disc(t, 7.5, 7.5, 5.6, VIOLET_L, VIOLET, VIOLET_D, lo=-0.45, hi=0.3)
    t.set(5, 4, WHITE)
    t.set(4, 5, VIOLET_L)
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        if abs(dy - 0.35 * dx) < 0.7 and math.hypot(dx, dy) <= 7.0:
            t.set(x, y, STEEL_5 if dx < 0 else STEEL_3)
    outline(t)


def medical_component(t, rng):
    """Boîtier blanc à poignée, croix sarcelle."""
    rect(t, 2, 4, 13, 13, STEEL_6)
    hline(t, 3, 12, 4, WHITE)
    vline(t, 13, 5, 12, STEEL_4)
    hline(t, 3, 12, 13, STEEL_4)
    for x, y in ((2, 4), (13, 4), (2, 13), (13, 13)):
        t.set(x, y, CLEAR)
    hline(t, 5, 10, 2, STEEL_3)
    t.set(5, 3, STEEL_3)
    t.set(10, 3, STEEL_3)
    rect(t, 7, 6, 8, 11, MED)
    rect(t, 5, 8, 10, 9, MED)
    t.set(7, 6, MED_L)
    hline(t, 5, 6, 8, MED_L)
    t.set(8, 11, MED_D)
    hline(t, 9, 10, 9, MED_D)
    outline(t)


def radio_component(t, rng):
    """Boîtier émetteur, antenne à feu rouge, ondes cyan."""
    rect(t, 2, 9, 10, 13, STEEL_3)
    bevel(t, 2, 9, 10, 13, STEEL_5, STEEL_1)
    for x in (4, 6):
        vline(t, x, 11, 12, STEEL_1)
    t.set(8, 11, LED_GREEN)
    vline(t, 7, 4, 8, STEEL_4)
    t.set(7, 3, LED_RED)
    for r0, r1, c in ((1.4, 2.2, ION_L), (3.4, 4.3, ION)):
        for x, y in each_pixel():
            dx, dy = x - 7, y - 3.5
            d = math.hypot(dx, dy)
            if r0 < d <= r1 and dx > 0.5 and abs(dy) <= dx + 0.5 and 1 <= y <= 8:
                t.set(x, y, c)
    outline(t)


def detector_component(t, rng):
    """Capteur : boîtier, objectif cerclé, lentille bleue à reflets, voyant."""
    rect(t, 2, 5, 13, 12, STEEL_2)
    bevel(t, 2, 5, 13, 12, STEEL_4, STEEL_0)
    rect(t, 4, 3, 7, 4, STEEL_3)
    hline(t, 4, 6, 3, STEEL_5)
    lit_ring(t, 7.5, 8.5, 2.6, 3.6, STEEL_5, STEEL_4, STEEL_1)
    shaded_disc(t, 7.5, 8.5, 2.6, rgba(64, 112, 204), rgba(34, 46, 120), rgba(20, 22, 66))
    t.set(6, 7, WHITE)
    t.set(9, 10, ION)
    t.set(12, 6, LED_RED)
    outline(t)


def superconductor(t, rng):
    """Bobine torique dorée : spires alternées, ombre interne, trou central ajouré."""
    for x, y in each_pixel():
        dx, dy = x - 7.5, y - 7.5
        d = math.hypot(dx, dy)
        if 2.6 < d <= 6.3:
            k = -(dx + dy) / (d * math.sqrt(2))
            c = GOLD_L if k > 0.35 else GOLD_D if k < -0.35 else GOLD
            if d < 3.5 and k > 0:
                c = GOLD_D
            if int((math.atan2(dy, dx) + math.pi) / (2 * math.pi) * 18) % 2:
                c = shade(c, 0.78)
            t.set(x, y, c)
        elif 1.7 < d <= 2.6:
            t.set(x, y, INK)
    outline(t)


# --------------------------------------------------------------------------------------
# Items : outils
# --------------------------------------------------------------------------------------
def tool_body(t, accent=AMBER):
    """Corps d'outil à poignée pistolet (commun soudeuse / meuleuse / foreuse)."""
    rect(t, 2, 5, 9, 9, STEEL_3)
    bevel(t, 2, 5, 9, 9, STEEL_5, STEEL_1)
    hline(t, 3, 8, 7, accent)
    t.set(3, 6, STEEL_6)
    for y, x0 in ((10, 3), (11, 3), (12, 2), (13, 2)):
        hline(t, x0, x0 + 2, y, STEEL_1)
        t.set(x0, y, STEEL_2)
    t.set(6, 10, STEEL_2)


def welder(t, rng):
    tool_body(t)
    rect(t, 4, 3, 7, 4, STEEL_4)
    t.set(4, 3, STEEL_6)
    rect(t, 10, 6, 11, 8, STEEL_4)
    t.set(10, 6, STEEL_5)
    t.set(11, 8, STEEL_2)
    t.set(12, 7, STEEL_5)
    t.set(13, 7, WHITE)
    t.set(14, 7, ION_L)
    t.set(13, 6, ION)
    t.set(13, 8, ION)
    outline(t)


def grinder(t, rng):
    tool_body(t)
    cx, cy = 11.0, 7.5
    for x, y in each_pixel():
        dx, dy = x - cx, y - cy
        d = math.hypot(dx, dy)
        if 3.3 < d <= 4.0 and dy < 0:
            t.set(x, y, AMBER if dx < 1 else AMBER_D)
    shaded_disc(t, cx, cy, 3.3, STEEL_6, STEEL_4, STEEL_2)
    for x, y in each_pixel():
        dx, dy = x - cx, y - cy
        d = math.hypot(dx, dy)
        if 2.5 < d <= 3.3 and int((math.atan2(dy, dx) + math.pi) / (math.pi / 6)) % 2:
            t.set(x, y, STEEL_3)
    disc(t, cx, cy, 1.0, STEEL_1)
    outline(t)


def hand_drill(t, rng):
    tool_body(t)
    rect(t, 10, 5, 11, 9, STEEL_2)
    vline(t, 10, 5, 9, STEEL_4)
    hline(t, 10, 11, 7, AMBER)
    for x, (a, b) in {12: (6, 8), 13: (6, 8), 14: (7, 7)}.items():
        for y in range(a, b + 1):
            t.set(x, y, STEEL_6 if (x + y) % 2 == 0 else STEEL_3)
    outline(t)


def gas_bottle(t, rng, band):
    """Bouteille : corps clair cylindrique, ogive + bande à la couleur du gaz, robinet."""
    light, mid, dark = band
    cols = {5: STEEL_4, 6: STEEL_6, 7: STEEL_5, 8: STEEL_5, 9: STEEL_4, 10: STEEL_3}
    for x, c in cols.items():
        vline(t, x, 5, 13, c)
    hline(t, 6, 9, 4, mid)
    t.set(6, 4, light)
    for x in range(5, 11):
        c = light if x == 6 else dark if x >= 9 else mid
        vline(t, x, 5, 7, c)
    hline(t, 5, 10, 13, STEEL_3)
    hline(t, 7, 8, 3, STEEL_3)
    hline(t, 7, 8, 2, STEEL_4)
    hline(t, 6, 9, 1, mid)
    t.set(6, 1, light)
    outline(t)


def grid_converter(t, rng):
    """Tablette d'assemblage : cadre ambre, écran à grille de blocs, boutons assembler/désassembler."""
    rect(t, 3, 1, 12, 14, AMBER)
    bevel(t, 3, 1, 12, 14, AMBER_L, AMBER_D)
    rect(t, 4, 2, 11, 9, SCREEN_D)
    for bx, by in ((5, 3), (8, 3), (5, 6), (8, 6)):
        rect(t, bx, by, bx + 1, by + 1, SCREEN_L)
        t.set(bx, by, SCREEN_G)
    rect(t, 8, 6, 9, 7, AMBER_L)
    hline(t, 5, 6, 11, LED_GREEN)
    hline(t, 9, 10, 11, LED_RED)
    hline(t, 4, 11, 13, AMBER_D)
    outline(t)


def blueprint(t, rng):
    """Feuille de plan bleue roulée en haut : quadrillage blanc, silhouette de vaisseau, coin corné."""
    paper, paper_d, paper_l = rgba(36, 92, 168), rgba(22, 58, 116), rgba(70, 136, 210)
    rect(t, 2, 3, 13, 14, paper)
    # Rouleau en haut.
    hline(t, 2, 13, 2, paper_l)
    hline(t, 2, 13, 3, paper_d)
    t.set(1, 2, paper_d)
    t.set(14, 2, paper_d)
    for x in range(4, 13, 3):
        vline(t, x, 5, 12, mix(paper, WHITE, 0.28))
    for y in range(6, 13, 3):
        hline(t, 3, 12, y, mix(paper, WHITE, 0.28))
    # Silhouette de vaisseau (coque, cockpit, tuyères).
    hline(t, 5, 10, 9, WHITE)
    hline(t, 6, 11, 8, WHITE)
    t.set(11, 9, WHITE)
    t.set(10, 7, SCREEN_G)
    t.set(4, 8, AMBER_L)
    t.set(4, 9, AMBER)
    # Coin corné.
    t.set(13, 14, CLEAR)
    t.set(12, 14, paper_d)
    t.set(13, 13, paper_d)
    outline(t)


def construction_tool(t, rng):
    """Projecteur de construction : socle, faisceau, cube filaire holographique."""
    rect(t, 3, 11, 12, 13, STEEL_3)
    bevel(t, 3, 11, 12, 13, STEEL_5, STEEL_1)
    hline(t, 4, 11, 12, AMBER)
    t.set(11, 12, LED_GREEN)
    hline(t, 7, 8, 10, ION_L)
    box(t, 6, 2, 11, 7, ION_D)
    box(t, 4, 4, 9, 9, ION)
    t.set(5, 3, ION)
    t.set(10, 3, ION_D)
    t.set(10, 8, ION_D)
    t.set(4, 4, ION_L)
    outline(t)


# --------------------------------------------------------------------------------------
# Paliers de construction (P4) : treillis, puis textures dérivées « partiel » et « endommagé »
# de chaque texture de bloc (overlays de minerai exceptés), déterministes. Elles gardent la
# forme de chaque modèle (le modèle du palier reprend celui du bloc avec ces textures).
# --------------------------------------------------------------------------------------
SCORCH = rgba(38, 26, 20)
CRACK = rgba(18, 16, 20)


def construction_frame(t, rng):
    """Squelette : poutre périphérique en acier, croisillons en X, goussets, soudures ambre ; centre ajouré (cutout)."""
    # Poutre périphérique de 2 px : chant sombre, face éclairée en haut à gauche.
    box(t, 0, 0, 15, 15, STEEL_1)
    bevel(t, 1, 1, 14, 14, STEEL_4, STEEL_2)
    # Croisillons en X (2 px de large, arête claire au-dessus).
    for i in range(2, 14):
        t.set(i, i, STEEL_3)
        t.set(i + 1 if i < 13 else i, i, STEEL_2)
        t.set(15 - i, i, STEEL_3)
        t.set(15 - i - 1 if i < 13 else 15 - i, i, STEEL_2)
    for i in range(3, 13):
        t.set(i, i - 1, STEEL_4)
        t.set(15 - i, i - 1, STEEL_4)
    # Goussets dans les coins et noeud central rivé.
    for cx, cy, sx, sy in ((2, 2, 1, 1), (13, 2, -1, 1), (2, 13, 1, -1), (13, 13, -1, -1)):
        t.set(cx + sx, cy, STEEL_3)
        t.set(cx, cy + sy, STEEL_3)
    rect(t, 7, 7, 8, 8, STEEL_3)
    t.set(7, 7, STEEL_5)
    t.set(8, 8, STEEL_1)
    # Points de soudure ambre au milieu des poutres.
    for x, y in ((7, 1), (8, 1), (1, 7), (1, 8), (14, 7), (14, 8), (7, 14), (8, 14)):
        t.set(x, y, AMBER_D)
    t.set(7, 1, AMBER)
    t.set(1, 7, AMBER)


# Paires de quadrants (8x8) conservés sur une texture partielle : deux panneaux posés, deux manquants.
PARTIAL_PATTERNS = ((0, 3), (1, 2), (0, 1), (2, 3), (0, 2), (1, 3))


def stage_partial(base, frame, name):
    """Deux quadrants de la texture d'origine, le treillis (ajouré) dans les deux autres ; lèvre sombre au bord des
    panneaux posés qui donnent sur le vide (épaisseur de tôle)."""
    rng = rng_for("partial/" + name)
    kept = PARTIAL_PATTERNS[rng.randrange(len(PARTIAL_PATTERNS))]
    t = Tex()

    def quadrant(x, y):
        return (1 if x >= 8 else 0) + (2 if y >= 8 else 0)

    for x, y in each_pixel():
        t.set(x, y, base.get(x, y) if quadrant(x, y) in kept else frame.get(x, y))
    for x, y in each_pixel():
        if quadrant(x, y) not in kept:
            continue
        c = base.get(x, y)
        if c[3] == 0:
            continue
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nx, ny = x + dx, y + dy
            if 0 <= nx < SIZE and 0 <= ny < SIZE and quadrant(nx, ny) not in kept:
                t.set(x, y, shade(c, 0.62))
                break
    return t


def stage_damaged(base, name):
    """Texture d'origine bosselée, brûlée et fissurée ; alpha d'origine conservé (opaque pour un bloc plein)."""
    rng = rng_for("damaged/" + name)
    t = Tex()
    for x, y in each_pixel():
        t.set(x, y, base.get(x, y))
    # Brûlures : 2 ou 3 taches, plus sombres au centre, teintées de suie.
    for _ in range(rng.randint(2, 3)):
        cx, cy, r = rng.randint(2, 13), rng.randint(2, 13), rng.choice((2.0, 2.5, 3.0))
        for x, y in each_pixel():
            c = t.get(x, y)
            d = math.hypot(x - cx, y - cy)
            if c[3] and d <= r:
                k = 0.45 + 0.4 * (d / r)
                burnt = mix(shade(c, k), SCORCH, 0.3)
                t.set(x, y, (burnt[0], burnt[1], burnt[2], c[3]))
    # Bosse : creux de 2 px de rayon, ombre en haut à gauche, lumière en bas à droite.
    cx, cy = rng.randint(4, 11), rng.randint(4, 11)
    for x, y in each_pixel():
        c = t.get(x, y)
        dx, dy = x - cx, y - cy
        if c[3] and dx * dx + dy * dy <= 5:
            k = 0.7 if dx + dy < 0 else 1.25 if dx + dy > 0 else 0.9
            t.set(x, y, shade(c, k))
    # Fissures : marches aléatoires de 5 à 9 px.
    for _ in range(rng.randint(1, 2)):
        x, y = rng.randint(1, 14), rng.randint(1, 14)
        for _ in range(rng.randint(5, 9)):
            c = t.get(x, y)
            if c[3]:
                t.set(x, y, (CRACK[0], CRACK[1], CRACK[2], max(c[3], 220)))
            x = min(14, max(1, x + rng.choice((-1, 0, 1))))
            y = min(14, max(1, y + rng.choice((0, 1))))
    # Rayures : métal mis à nu.
    for _ in range(2):
        x, y = rng.randint(2, 12), rng.randint(2, 13)
        for i in range(rng.randint(2, 3)):
            c = t.get(x + i, y)
            if c[3]:
                t.set(x + i, y, (STEEL_6[0], STEEL_6[1], STEEL_6[2], c[3]))
    return t


STATE_VARIANTS = ("_idle", "_ready", "_locked", "_active", "_on", "_lit")
# Textures de pièces animées (P9) : jamais sur un bloc posé, donc sans paliers.
NO_STAGE = {"piston_tube"}
# Textures de blocs internes de rendu (P9, lot 4 : têtes de tourelle, missile) : jamais posés, donc sans paliers.
NO_STAGE_PREFIXES = ("gatling_turret_head_", "missile_turret_head_", "missile_body")


def derive_stage_textures(entries):
    """Textures « _partial » et « _damaged » de chaque texture de bloc générée (sauf overlays et treillis)."""
    frame = next(tex for kind, name, tex in entries if kind == "block" and name == "construction_frame")
    derived = []
    for kind, name, tex in entries:
        # Variantes d'état d'un bloc complet (_idle, P8 : _ready, _locked, _active ; P9 : _on, _lit) : pas de paliers propres
        # (les paliers sont communs aux états).
        # Variantes numérotées (panneau de boutons : _lit_0 à _lit_3, un bouton allumé chacune) : de même.
        numbered = name.rstrip("0123456789").endswith(tuple(variant + "_" for variant in STATE_VARIANTS))
        if (kind != "block" or name == "construction_frame" or name.endswith("_overlay") or name.endswith(STATE_VARIANTS) or numbered
                or name in NO_STAGE or name.startswith(NO_STAGE_PREFIXES)):
            continue
        derived.append(("stage", name + "_partial", stage_partial(tex, frame, name)))
        derived.append(("stage", name + "_damaged", stage_damaged(tex, name)))
    return derived


# --------------------------------------------------------------------------------------
# Textures connectées (armure légère, armure lourde, vitre blindée) : une grande surface se lit d'un seul tenant, bordure sur les
# seuls bords libres. 47 tuiles par texture, une par combinaison utile de voisins ; numéro = rang du masque trié, le même que
# ConnectedTiles (Java) : les deux tables doivent rester identiques (ConnectedTilesTest relit les images).
# Les blocs partiels et squelettes, l'objet, l'aperçu et l'ancienne pente gardent les textures ci-dessus.
# --------------------------------------------------------------------------------------
# Bits du masque, dans le sens des aiguilles d'une montre : 1 = la surface continue de ce côté ou à ce coin.
TOP, TOP_RIGHT, RIGHT, BOTTOM_RIGHT, BOTTOM, BOTTOM_LEFT, LEFT, TOP_LEFT = (1 << i for i in range(8))
CONNECTED_CORNERS = ((TOP_RIGHT, TOP | RIGHT), (BOTTOM_RIGHT, RIGHT | BOTTOM), (BOTTOM_LEFT, BOTTOM | LEFT), (TOP_LEFT, LEFT | TOP))


def connected_masks():
    """Masques utiles, triés : un coin ne compte que si ses deux côtés continuent (47 cas)."""
    return [m for m in range(256) if all(not m & corner or m & sides == sides for corner, sides in CONNECTED_CORNERS)]


def connected_edge(mask, x, y, depth):
    """Trait de bordure du pixel : (rang depuis le bord libre, côté « t », « l », « b » ou « r »), ou None au-delà de ``depth`` pixels.

    Bord libre : le trait suit le côté (haut et gauche l'emportent dans les angles). Coin intérieur (les deux côtés continuent,
    pas la case du coin) : le trait vertical de la case voisine descend jusqu'à l'angle, l'horizontal de l'autre l'y rejoint ;
    chacun garde sa couleur, sans trou ni pixel manquant."""
    r, b = SIZE - 1 - x, SIZE - 1 - y
    for rank in range(depth):
        for side, bit, distance in (("t", TOP, y), ("l", LEFT, x), ("b", BOTTOM, b), ("r", RIGHT, r)):
            if not mask & bit and distance == rank:
                return rank, side
    for corner, sides, dx, dy, across, along, diagonal in (
            (TOP_LEFT, TOP | LEFT, x, y, "l", "t", "t"), (TOP_RIGHT, TOP | RIGHT, r, y, "r", "t", "t"),
            (BOTTOM_LEFT, BOTTOM | LEFT, x, b, "l", "b", "l"), (BOTTOM_RIGHT, BOTTOM | RIGHT, r, b, "r", "b", "b")):
        rank = max(dx, dy)
        if mask & sides == sides and not mask & corner and rank < depth:
            return rank, diagonal if dx == dy else across if dx == rank else along
    return None


def connected_light_armor(t, mask):
    """Tôle gris clair unie : chant de 1 px sur les bords libres, un rivet dans leurs angles, deux nuances à peine visibles."""
    faint, pale = mix(STEEL_5, STEEL_4, 0.3), mix(STEEL_5, mix(STEEL_5, STEEL_6, 0.3), 0.5)
    for x, y in each_pixel():
        c = faint if (x, y) in ((9, 4), (10, 4), (4, 11)) else pale if (x, y) in ((6, 7), (7, 7), (12, 12)) else STEEL_5
        edge = connected_edge(mask, x, y, 3)
        if edge and edge[0] == 0:
            c = STEEL_6 if edge[1] in "tl" else STEEL_3
        elif edge and edge[0] == 2 and x in (2, 13) and y in (2, 13):
            c = STEEL_4
        t.set(x, y, c)


def connected_heavy_armor(t, mask):
    """Plaque d'acier sombre unie : double biseau de 3 px et rivets le long des bords libres."""
    worn = mix(STEEL_2, STEEL_1, 0.5)
    lit = (STEEL_0, STEEL_3, mix(STEEL_2, STEEL_3, 0.5))
    dim = (STEEL_0, STEEL_0, STEEL_1)
    for x, y in each_pixel():
        c = STEEL_2
        edge = connected_edge(mask, x, y, 6)
        if edge and edge[0] < 3:
            c = (lit if edge[1] in "tl" else dim)[edge[0]]
        elif (x, y) in ((7, 6), (8, 6), (3, 12)) and not (edge and edge[0] == 3):
            c = worn  # jamais collée au biseau : elle s'y lirait comme un pixel de travers
        elif edge and x in (4, 11) and y in (4, 11):
            c = STEEL_4
        t.set(x, y, c)


def connected_window(t, mask):
    """Vitre d'un seul tenant : cadre d'acier de 2 px sur les bords libres, un reflet dans l'angle haut gauche de la baie."""
    glint = not mask & (TOP | LEFT)
    for x, y in each_pixel():
        s = x + y
        c = GLASS_L if glint and ((s in (12, 13) and 4 <= x <= 9) or (s == 17 and 7 <= x <= 11)) else GLASS
        edge = connected_edge(mask, x, y, 2)
        if edge:
            c = STEEL_0 if edge[0] == 0 else STEEL_5 if edge[1] in "tl" else STEEL_2
        t.set(x, y, c)


CONNECTED = (("light_armor_block", connected_light_armor), ("heavy_armor_block", connected_heavy_armor), ("window_block", connected_window))


def neutral_glass(t):
    """Vitre à peindre : la même, sans son bleu et plus claire, pour que la teinte du jeu y donne la couleur choisie."""
    result = Tex()
    light = 245 / (0.299 * GLASS[0] + 0.587 * GLASS[1] + 0.114 * GLASS[2])
    for x, y in each_pixel():
        c = t.get(x, y)
        value = clamp8((0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]) * (light if c[3] < 255 else 1.15))
        result.set(x, y, (value, value, value, c[3]))
    return result


def generate_connected():
    """Tuiles ``<texture>_NN.png`` et ``<texture>_damaged_NN.png``, plus ``window_block_painted…`` (vitre à teinter). Les dégâts d'une texture sont tirés de son nom : les mêmes pour ses
    47 tuiles (et pour la texture de l'objet), ils ne sautent donc pas quand un voisin apparaît ou disparaît."""
    os.makedirs(CONNECTED_DIR, exist_ok=True)
    masks = connected_masks()
    for name, fn in CONNECTED:
        for index, mask in enumerate(masks):
            t = Tex()
            fn(t, mask)
            t.image().save(os.path.join(CONNECTED_DIR, f"{name}_{index:02d}.png"))
            damaged = stage_damaged(t, name)
            damaged.image().save(os.path.join(CONNECTED_DIR, f"{name}_damaged_{index:02d}.png"))
            if fn is connected_window:
                neutral_glass(t).image().save(os.path.join(CONNECTED_DIR, f"{name}_painted_{index:02d}.png"))
                neutral_glass(damaged).image().save(os.path.join(CONNECTED_DIR, f"{name}_painted_damaged_{index:02d}.png"))
    print(f"{2 * (len(CONNECTED) + 1) * len(masks)} tuiles connectées : " + os.path.relpath(CONNECTED_DIR, ROOT).replace(os.sep, "/"))


# --------------------------------------------------------------------------------------
# Table déclarative : (dossier, nom de fichier, fonction de dessin fn(t, rng))
# Identifiants : docs/CONTENT.md (+ overlays de minerai <metal>_ore_overlay).
# --------------------------------------------------------------------------------------
def B(name, fn, **kw):
    return ("block", name, partial(fn, **kw) if kw else fn)


def I(name, fn, **kw):  # noqa: E743 (nom court volontaire, symétrique de B)
    return ("item", name, partial(fn, **kw) if kw else fn)


ORE_METALS = ("nickel", "silicon", "cobalt", "magnesium", "silver", "platinum", "uranium")
INGOT_METALS = ("nickel", "cobalt", "silver", "platinum", "uranium")
O2_BAND = (OXY_L, OXY, OXY_D)
H2_BAND = (H2_L, H2, H2_D)

TEXTURES = (
    [B(f"{m}_ore_overlay", ore_overlay, metal=m) for m in ORE_METALS]
    + [
        # Construction (P1) ; treillis des squelettes (P4)
        B("construction_frame", construction_frame),
        B("light_armor_block", light_armor_block),
        B("heavy_armor_block", heavy_armor_block),
        B("window_block", window_block),
        # Machines et logistique (P1). Kit de survie, batteries, réacteurs et raffinerie : modèles Blockbench (tools/block_art.py,
        # REFONTE_BLOCS_PLAN) ; assembleur : modèle en relief (tools/relief_textures.py, fiche 01).
        B("solar_panel_top", solar_panel_top),
        B("solar_panel_side", solar_panel_side),
        B("solar_panel_bottom", solar_panel_bottom),
        B("advanced_solar_panel_top", advanced_solar_panel_top),
        B("advanced_solar_panel_side", advanced_solar_panel_side),
        B("small_cargo_container_front", small_cargo_front),
        B("small_cargo_container_side", cargo_side, large=False),
        B("small_cargo_container_top", machine_top, style="hatch"),
        B("large_cargo_container_front", large_cargo_front),
        B("large_cargo_container_side", cargo_side, large=True),
        B("large_cargo_container_top", large_cargo_top),
        B("conveyor_tube", conveyor_tube),
        B("conveyor_junction", conveyor_junction),
        # Vaisseaux (P2) ; cockpit : modèle Blockbench (tools/block_art.py, refonte M8)
        B("gyroscope_side", gyroscope_side),
        B("gyroscope_top", gyroscope_top),
        B("landing_gear_front", landing_gear_front),
        B("landing_gear_side", landing_gear_side),
        # Survie / espace (P5-P7) : front / side / top
        B("medical_room_front", medical_room_front),
        B("medical_room_side", machine_side, tag=MED),
        B("medical_room_top", machine_top, style="hatch", tag=MED),
        B("oxygen_hydrogen_generator_front", oxygen_hydrogen_generator_front),
        B("oxygen_hydrogen_generator_side", machine_side, tag=ICE),
        B("oxygen_hydrogen_generator_top", machine_top, style="vent", tag=ICE),
        B("oxygen_tank_front", tank_face, band=O2_BAND, gauge=True),
        B("oxygen_tank_side", tank_face, band=O2_BAND, gauge=False),
        B("oxygen_tank_top", tank_top, band=O2_BAND),
        B("hydrogen_tank_front", tank_face, band=H2_BAND, gauge=True),
        B("hydrogen_tank_side", tank_face, band=H2_BAND, gauge=False),
        B("hydrogen_tank_top", tank_top, band=H2_BAND),
        B("hydrogen_engine_front", hydrogen_engine_front),
        B("hydrogen_engine_side", machine_side, tag=H2),
        B("hydrogen_engine_top", machine_top, style="exhaust", tag=H2),
        B("gravity_generator_front", gravity_generator_front),
        B("gravity_generator_side", machine_side, tag=VIOLET),
        B("gravity_generator_top", machine_top, style="dish", tag=VIOLET),
        B("air_vent_front", air_vent_front),
        B("air_vent_side", machine_side, tag=OXY),
        B("air_vent_top", machine_top, style="fan", tag=OXY),
        B("sliding_door_front", sliding_door_front),
        B("sliding_door_side", sliding_door_side),
        B("sliding_door_top", sliding_door_top),
        # Porte de 2 blocs (P7_DESIGN §9.6) : panneau et chant dessinés d'un seul tenant sur 16x32, coupés en deux textures.
        B("sliding_door_front_upper", sliding_door_front_tall, half="upper"),
        B("sliding_door_front_lower", sliding_door_front_tall, half="lower"),
        B("sliding_door_side_upper", sliding_door_side_tall, half="upper"),
        B("sliding_door_side_lower", sliding_door_side_tall, half="lower"),
        B("hangar_door_front", hangar_door_front),
        B("hangar_door_side", hangar_door_side),
        B("hangar_door_top", hangar_door_top),
        B("hangar_door_housing", hangar_door_housing),
        # Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : caisson et rideau.
        B("hangar_shutter_front", hangar_shutter_front),
        B("hangar_shutter_side", hangar_shutter_side),
        B("hangar_shutter_top", hangar_shutter_top),
        B("hangar_shutter_slot", hangar_shutter_slot),
        B("hangar_shutter_curtain", hangar_shutter_curtain),
        B("hangar_shutter_curtain_edge", hangar_shutter_curtain_edge),
        B("hangar_shutter_seal", hangar_shutter_seal),
        B("antenna_front", antenna_front),
        B("antenna_side", antenna_side),
        B("antenna_top", machine_top, style="dish", tag=ION),
        B("beacon_front", beacon_front),
        B("beacon_side", machine_side, tag=AMBER_L),
        B("beacon_top", machine_top, style="lens"),
        # Interactions entre grilles (P8, lot B)
        B("connector_front", connector_front, state="unlinked"),
        B("connector_front_ready", connector_front, state="ready"),
        B("connector_front_locked", connector_front, state="locked"),
        B("connector_side", connector_side, state="unlinked"),
        B("connector_side_ready", connector_side, state="ready"),
        B("connector_side_locked", connector_side, state="locked"),
        B("connector_top", machine_top, style="hatch", tag=AMBER),
        B("merge_block_front", merge_block_front, active=False),
        B("merge_block_front_active", merge_block_front, active=True),
        B("merge_block_side", machine_side, tag=GOLD),
        B("merge_block_top", machine_top, style="vent", tag=GOLD),
        B("magnetic_plate_front", magnetic_plate_front),
        B("magnetic_plate_side", magnetic_plate_side),
        # Logique (P9, lot 2)
        B("timer_block_front", timer_block_front, on=False),
        B("timer_block_front_on", timer_block_front, on=True),
        B("timer_block_side", machine_side, tag=AMBER),
        B("timer_block_top", machine_top, style="hatch", tag=AMBER),
        B("sensor_front", sensor_front, active=False),
        B("sensor_front_active", sensor_front, active=True),
        B("sensor_side", machine_side, tag=ION),
        B("sensor_top", machine_top, style="lens"),
        B("event_controller_front", event_controller_front, active=False),
        B("event_controller_front_active", event_controller_front, active=True),
        B("event_controller_side", machine_side, tag=SCREEN_L),
        B("event_controller_top", machine_top, style="vent", tag=SCREEN_L),
        B("button_panel_front", button_panel_front),
        B("button_panel_front_lit_0", button_panel_front, lit=0),
        B("button_panel_front_lit_1", button_panel_front, lit=1),
        B("button_panel_front_lit_2", button_panel_front, lit=2),
        B("button_panel_front_lit_3", button_panel_front, lit=3),
        B("button_panel_side", machine_side, tag=AMBER_L),
        B("button_panel_top", machine_top, style="hatch", tag=AMBER_L),
        B("interior_light", interior_light, on=False),
        B("interior_light_on", interior_light, on=True),
        # Outils de vaisseau (P9, lot 3)
        B("ship_drill_front", ship_drill_front),
        B("ship_drill_side", ship_tool_side, kind="drill"),
        B("ship_drill_back", ship_tool_back, kind="drill"),
        B("ship_welder_front", ship_welder_front),
        B("ship_welder_side", ship_tool_side, kind="welder"),
        B("ship_welder_back", ship_tool_back, kind="welder"),
        B("ship_grinder_front", ship_grinder_front),
        B("ship_grinder_side", ship_tool_side, kind="grinder"),
        B("ship_grinder_back", ship_tool_back, kind="grinder"),
        # Projecteur de plans (P9, lot 5)
        B("projector_front", projector_front, active=False),
        B("projector_front_active", projector_front, active=True),
        B("projector_side", machine_side, tag=ION),
        B("projector_top", machine_top, style="lens", tag=ION),
        # Sous-grilles mécaniques (P9, lot 1) : bases, têtes (blocs sans objet) et tube de piston (pièce animée, sans palier)
        B("rotor_front", rotor_front),
        B("rotor_side", joint_side, kind="rotor"),
        B("rotor_back", joint_back, kind="rotor"),
        B("hinge_front", hinge_front),
        B("hinge_side", joint_side, kind="hinge"),
        B("hinge_back", joint_back, kind="hinge"),
        B("piston_front", piston_front),
        B("piston_side", joint_side, kind="piston"),
        B("piston_back", joint_back, kind="piston"),
        B("rotor_head_front", joint_head_front, kind="rotor"),
        B("rotor_head_side", joint_head_side, kind="rotor"),
        B("rotor_head_back", joint_head_back, kind="rotor"),
        B("hinge_head_front", joint_head_front, kind="hinge"),
        B("hinge_head_side", joint_head_side, kind="hinge"),
        B("hinge_head_back", joint_head_back, kind="hinge"),
        B("piston_head_front", joint_head_front, kind="piston"),
        B("piston_head_side", joint_head_side, kind="piston"),
        B("piston_head_back", joint_head_back, kind="piston"),
        B("piston_tube", piston_tube),
        # Bloc programmable (P9, lot 6)
        B("programmable_block_front", programmable_block_front, on=False),
        B("programmable_block_front_on", programmable_block_front, on=True),
        B("programmable_block_side", machine_side, tag=VIOLET_L),
        B("programmable_block_top", machine_top, style="vent", tag=VIOLET_L),
        # Armes (P9, lot 4) ; la tête de tourelle et le missile sont des blocs internes de rendu (pas de paliers)
        B("gatling_gun_front", gatling_gun_front),
        B("gatling_gun_side", weapon_side, kind="gatling"),
        B("gatling_gun_back", weapon_back, kind="gatling"),
        B("missile_launcher_front", missile_launcher_front),
        B("missile_launcher_side", weapon_side, kind="missile"),
        B("missile_launcher_back", weapon_back, kind="missile"),
        B("gatling_turret_front", gatling_turret_front),
        B("gatling_turret_side", weapon_side, kind="turret"),
        B("gatling_turret_back", weapon_back, kind="turret"),
        B("gatling_turret_head_front", turret_head_front),
        B("gatling_turret_head_side", turret_head_side),
        B("gatling_turret_head_back", turret_head_back),
        B("missile_body", missile_body),
        # Tourelle lance-missiles (2026-10-22) : socle, et tête à six tubes (bloc interne de rendu, pas de paliers)
        B("missile_turret_front", missile_turret_front),
        B("missile_turret_side", weapon_side, kind="missile_turret"),
        B("missile_turret_back", weapon_back, kind="missile_turret"),
        B("missile_turret_head_front", missile_turret_head_front),
        B("missile_turret_head_side", missile_turret_head_side),
        B("missile_turret_head_back", missile_turret_head_back),
    ]
    + [I(f"raw_{m}", raw_ore, metal=m) for m in ORE_METALS]
    + [I(f"{m}_ingot", ingot, metal=m) for m in INGOT_METALS]
    + [
        I("silicon_wafer", silicon_wafer),
        I("magnesium_powder", heap, pal=POWDER_MG, pebbles=False),
        I("refined_gravel", heap, pal=GRAVEL, pebbles=True),
        # Composants (P1)
        I("steel_plate", steel_plate),
        I("interior_plate", interior_plate),
        I("construction_component", construction_component),
        I("metal_grid", metal_grid),
        I("girder", girder),
        I("small_steel_tube", small_steel_tube),
        I("large_steel_tube", large_steel_tube),
        I("motor", motor),
        I("computer", computer),
        I("display", display),
        I("bulletproof_glass", bulletproof_glass),
        I("power_cell", power_cell),
        I("solar_cell", solar_cell),
        I("reactor_component", reactor_component),
        I("thruster_component", thruster_component),
        I("gravity_component", gravity_component),
        I("medical_component", medical_component),
        I("radio_component", radio_component),
        I("detector_component", detector_component),
        I("superconductor", superconductor),
        # Outils (P2, P4/P5)
        I("grid_converter", grid_converter),
        I("welder", welder),
        I("grinder", grinder),
        I("hand_drill", hand_drill),
        I("oxygen_bottle", gas_bottle, band=O2_BAND),
        I("hydrogen_bottle", gas_bottle, band=H2_BAND),
        I("construction_tool", construction_tool),
        # Plan (P9, lot 5)
        I("blueprint", blueprint),
        I("sliding_door", sliding_door_item),
        I("hangar_shutter", hangar_shutter_item),
        # Munitions (P9, lot 4)
        I("gatling_ammo", gatling_ammo),
        I("missile", missile_item),
    ]
)


# --------------------------------------------------------------------------------------
# Blocs de minerai brut (raw_<métal>_block, demande du 2026-12-22) : pépites serrées, dans l'esprit des blocs de fer, d'or et
# de cuivre bruts de Minecraft, aux couleurs de l'objet raw_<métal>.png (METALS). Dessin, table et absence de paliers : tout est ici.
# --------------------------------------------------------------------------------------
# Part des pixels de chaque ton, du creux à l'éclat : même contraste pour les sept métaux, quelle que soit la disposition.
RAW_BLOCK_SHARES = (0.08, 0.17, 0.22, 0.23, 0.16, 0.105, 0.035)
# Styles de métal à pépites anguleuses (les autres sont rondes).
RAW_BLOCK_FACETED = ("flakes", "crystals", "shards")


def raw_block(t, rng, metal, count=14, tries=8):
    """
    `count` pépites ovales, penchées, de tailles inégales, posées sur un tore : la tuile se raccorde sans couture. Chaque pixel
    appartient à la pépite la plus proche ; il est éclairé selon sa distance au reflet (en haut à gauche de la pépite) et
    assombri dans les creux, surtout du côté de l'ombre. Les pixels, triés par clarté, se partagent ensuite les sept tons.
    """
    pal = METALS[metal]
    d, m, l, g = pal["d"], pal["m"], pal["l"], pal["g"]
    tones = (shade(d, 0.74), d, mix(d, m, 0.5), m, mix(m, l, 0.55), l, g)
    facet = 0.6 if pal["style"] in RAW_BLOCK_FACETED else 0.0

    def wrap(delta):
        return (delta + SIZE / 2) % SIZE - SIZE / 2

    def reach(dx, dy, angle, stretch, size):
        """Distance au centre dans le repère de la pépite (ovale, plus ou moins anguleuse)."""
        u = (dx * math.cos(angle) + dy * math.sin(angle)) / stretch
        v = (dy * math.cos(angle) - dx * math.sin(angle)) * stretch
        return ((1 - facet) * math.hypot(u, v) + facet * 0.75 * (abs(u) + abs(v))) / size

    # Centres espacés sans former de grille : le plus isolé de quelques tirages.
    centers = []
    while len(centers) < count:
        spots = [(rng.uniform(0, SIZE), rng.uniform(0, SIZE)) for _ in range(tries)]
        centers.append(max(spots, key=lambda s: min(
            (math.hypot(wrap(s[0] - cx), wrap(s[1] - cy)) for cx, cy in centers), default=0.0)))
    nuggets = [(cx, cy, (math.radians(rng.uniform(-70, -10)), rng.uniform(1.05, 1.3), rng.uniform(0.85, 1.15)),
                rng.uniform(-0.07, 0.07)) for cx, cy in centers]

    light = {}
    for x, y in each_pixel():
        near = []
        for cx, cy, shape, tone in nuggets:
            dx, dy = wrap(x + 0.5 - cx), wrap(y + 0.5 - cy)
            near.append((reach(dx, dy, *shape), dx, dy, tone, reach(dx + 0.9, dy + 1.0, *shape)))
        near.sort()
        r, dx, dy, tone, glint = near[0]
        crevice = max(0.0, 1.0 - (near[1][0] - r) / 0.9)
        light[(x, y)] = 0.9 + tone - 0.13 * glint - 0.055 * (dx + dy) - 0.32 * crevice * (1.0 if dx + dy > 0 else 0.55)
    order = sorted(light, key=lambda p: (light[p], p))
    done, end = 0, 0.0
    for tone, share in zip(tones, RAW_BLOCK_SHARES):
        end += share * len(order)
        while done < len(order) and done < round(end):
            t.set(*order[done], tone)
            done += 1


TEXTURES += [B(f"raw_{m}_block", raw_block, metal=m) for m in ORE_METALS]
# Blocs simples, jamais soudés ni abîmés par paliers : ni « _partial » ni « _damaged ».
NO_STAGE.update(f"raw_{m}_block" for m in ORE_METALS)


# --------------------------------------------------------------------------------------
# Ciel de l'espace (P6c, étape 8) : textures/environment/*.png, plus grandes que 16x16.
# Ici, des dégradés lisses : ce sont des astres vus de loin, pas des blocs en pixel art.
# Tout est calculé (bruit de valeur périodique, dégradés radiaux), rien n'est copié.
# --------------------------------------------------------------------------------------
# Couleurs des catégories de biomes : les mêmes que EarthBiomeCategory (Java), pour que la
# texture de repli ressemble à la vraie carte.
EARTH_DEEP = (20, 55, 102)
EARTH_OCEAN = (31, 85, 150)
EARTH_SHALLOW = (45, 109, 180)
EARTH_BEACH = (217, 203, 147)
EARTH_PLAINS = (120, 166, 77)
EARTH_FOREST = (58, 120, 51)
EARTH_DESERT = (225, 197, 130)
EARTH_PEAK = (142, 137, 131)
EARTH_SNOW = (221, 229, 234)


def lerp_color(a, b, k):
    k = 0.0 if k < 0.0 else 1.0 if k > 1.0 else k
    return tuple(a[i] + (b[i] - a[i]) * k for i in range(len(a)))


def ramp(stops, k):
    """Dégradé par paliers [(position, couleur)], positions croissantes."""
    if k <= stops[0][0]:
        return stops[0][1]
    for (k0, c0), (k1, c1) in zip(stops, stops[1:]):
        if k <= k1:
            return lerp_color(c0, c1, (k - k0) / (k1 - k0))
    return stops[-1][1]


def smoothstep(e0, e1, x):
    t = (x - e0) / (e1 - e0)
    t = 0.0 if t < 0.0 else 1.0 if t > 1.0 else t
    return t * t * (3.0 - 2.0 * t)


class PeriodicNoise:
    """Bruit de valeur 2D périodique (période `period` cellules), somme d'octaves : raccord sans couture."""

    def __init__(self, rng, period, octaves=5, persistence=0.5):
        self.layers = []
        amplitude = 1.0
        total = 0.0
        p = period
        for _ in range(octaves):
            grid = [[rng.random() for _ in range(p)] for _ in range(p)]
            self.layers.append((p, grid, amplitude))
            total += amplitude
            amplitude *= persistence
            p *= 2
        self.total = total

    def __call__(self, u, v):
        """u, v dans [0 ; 1[ (périodiques) ; rend une valeur dans [0 ; 1]."""
        value = 0.0
        for p, grid, amplitude in self.layers:
            x = (u % 1.0) * p
            y = (v % 1.0) * p
            x0 = int(x)
            y0 = int(y)
            fx = x - x0
            fy = y - y0
            fx = fx * fx * (3.0 - 2.0 * fx)
            fy = fy * fy * (3.0 - 2.0 * fy)
            x1 = (x0 + 1) % p
            y1 = (y0 + 1) % p
            x0 %= p
            y0 %= p
            top = grid[y0][x0] + (grid[y0][x1] - grid[y0][x0]) * fx
            bottom = grid[y1][x0] + (grid[y1][x1] - grid[y1][x0]) * fx
            value += (top + (bottom - top) * fy) * amplitude
        return value / self.total


def rgba_px(c, a=255):
    return (clamp8(c[0]), clamp8(c[1]), clamp8(c[2]), clamp8(a))


def sun_face(size=64):
    """Face du Soleil cube : coeur blanc-jaune, puis jaune, orange, bords orange-rouge ; granulation légère."""
    rng = rng_for("environment/sun_face")
    noise = PeriodicNoise(rng, 8, octaves=3)
    stops = [(0.0, (255, 255, 246)), (0.42, (255, 246, 196)), (0.7, (255, 204, 104)),
             (0.94, (247, 134, 52)), (1.18, (218, 76, 34)), (1.42, (186, 44, 24))]
    im = Image.new("RGBA", (size, size))
    px = im.load()
    for y in range(size):
        for x in range(size):
            u = (x + 0.5) / size * 2.0 - 1.0
            v = (y + 0.5) / size * 2.0 - 1.0
            r = math.sqrt(u * u + v * v)
            c = ramp(stops, r)
            grain = (noise((x + 0.5) / size, (y + 0.5) / size) - 0.5) * 22.0
            px[x, y] = rgba_px((c[0] + grain * 0.4, c[1] + grain, c[2] + grain * 0.6))
    return im


def sun_halo(size=128):
    """Halo du Soleil (mélange additif) : intensité dans l'alpha, décroissance douce, nulle au bord du disque."""
    im = Image.new("RGBA", (size, size))
    px = im.load()
    for y in range(size):
        for x in range(size):
            u = (x + 0.5) / size * 2.0 - 1.0
            v = (y + 0.5) / size * 2.0 - 1.0
            r = math.sqrt(u * u + v * v)
            if r >= 1.0:
                px[x, y] = (0, 0, 0, 0)
                continue
            falloff = (1.0 - r) ** 1.9
            core = math.exp(-r * r * 24.0)
            alpha = min(1.0, falloff * 0.95 + core * 0.7)
            c = lerp_color((255, 236, 190), (255, 150, 72), r)
            px[x, y] = rgba_px(c, alpha * 255.0)
    return im


def earth_atmosphere(size=128):
    """
    Couche d'atmosphère d'une face (mélange additif, teinte donnée par le jeu) : légère au centre, forte vers le bord, puis
    nulle au bord même (les 3 % extérieurs) : la frange qui dépasse de la Terre s'estompe vers l'espace au lieu de finir net.
    """
    im = Image.new("RGBA", (size, size))
    px = im.load()
    for y in range(size):
        for x in range(size):
            u = abs((x + 0.5) / size * 2.0 - 1.0)
            v = abs((y + 0.5) / size * 2.0 - 1.0)
            edge = max(u, v)
            soft = math.sqrt(u * u + v * v) / math.sqrt(2.0)
            rise = 0.15 + 0.85 * (0.75 * (edge / 0.97) ** 6 + 0.25 * soft ** 3) if edge < 0.97 else 1.0
            fade = 1.0 - smoothstep(0.97, 1.0, edge)
            alpha = min(1.0, rise) * fade
            px[x, y] = rgba_px((255, 255, 255), alpha * 255.0)
    return im


def earth_clouds(size=256):
    """Nuages, motif périodique (répété sur les faces avec un décalage par face) : blanc, alpha seuillé et adouci."""
    rng = rng_for("environment/earth_clouds")
    noise = PeriodicNoise(rng, 4, octaves=6, persistence=0.55)
    streaks = PeriodicNoise(rng, 2, octaves=3)
    im = Image.new("RGBA", (size, size))
    px = im.load()
    for y in range(size):
        for x in range(size):
            u = (x + 0.5) / size
            v = (y + 0.5) / size
            # Bandes étirées en u : les nuages s'allongent comme sous des vents dominants.
            n = noise(u + 0.15 * streaks(u, v), v * 1.0)
            cover = smoothstep(0.50, 0.70, n)
            if cover <= 0.0:
                px[x, y] = (255, 255, 255, 0)
                continue
            shade = 238.0 + 14.0 * smoothstep(0.6, 0.9, n)
            px[x, y] = rgba_px((shade, shade + 2.0, shade + 4.0), cover * 225.0)
    return im


def earth_fallback(cell=256):
    """
    Terre de repli (avant l'arrivée de la carte calculée par le serveur) : atlas 3x2 des faces dans l'ordre
    dessus, est, ouest / sud, nord, dessous ; continents de bruit aux couleurs des catégories de biomes.
    """
    rng = rng_for("environment/earth_fallback")
    im = Image.new("RGBA", (cell * 3, cell * 2))
    px = im.load()
    for face in range(6):
        noise = PeriodicNoise(rng, 3, octaves=6, persistence=0.52)
        moisture = PeriodicNoise(rng, 2, octaves=4)
        ox = (face % 3) * cell
        oy = (face // 3) * cell
        for y in range(cell):
            for x in range(cell):
                u = (x + 0.5) / cell
                v = (y + 0.5) / cell
                h = noise(u, v)
                if h < 0.5:
                    c = lerp_color(EARTH_DEEP, EARTH_OCEAN, smoothstep(0.30, 0.47, h))
                    c = lerp_color(c, EARTH_SHALLOW, smoothstep(0.47, 0.5, h))
                elif h < 0.515:
                    c = EARTH_BEACH
                else:
                    m = moisture(u, v)
                    c = lerp_color(EARTH_DESERT, EARTH_PLAINS, smoothstep(0.35, 0.5, m))
                    c = lerp_color(c, EARTH_FOREST, smoothstep(0.52, 0.66, m))
                    c = lerp_color(c, EARTH_PEAK, smoothstep(0.66, 0.74, h))
                    c = lerp_color(c, EARTH_SNOW, smoothstep(0.76, 0.82, h))
                px[ox + x, oy + y] = rgba_px(c)
    return im


ENVIRONMENT = [
    ("sun_face", sun_face),
    ("sun_halo", sun_halo),
    ("earth_atmosphere", earth_atmosphere),
    ("earth_clouds", earth_clouds),
    ("earth_fallback", earth_fallback),
]


def generate_environment():
    os.makedirs(ENV_DIR, exist_ok=True)
    for name, fn in ENVIRONMENT:
        path = os.path.join(ENV_DIR, name + ".png")
        fn().save(path)
        print("  " + os.path.relpath(path, ROOT).replace(os.sep, "/"))
    print(f"{len(ENVIRONMENT)} textures du ciel generees")


# --------------------------------------------------------------------------------------
# Planche de prévisualisation (x6, plus proche voisin, damier gris pour la transparence)
# --------------------------------------------------------------------------------------
PREVIEW_SCALE = 6
PREVIEW_COLS = 10
PREVIEW_BG = (20, 22, 28, 255)
PREVIEW_TEXT = (214, 219, 224, 255)
PREVIEW_TITLE = (255, 206, 96, 255)


def wrap_label(draw, name, font, max_w):
    """Coupe un identifiant sur les '_' pour tenir dans max_w pixels."""
    lines, cur = [], ""
    for part in name.split("_"):
        cand = part if not cur else cur + "_" + part
        if not cur or draw.textlength(cand, font=font) <= max_w:
            cur = cand
        else:
            lines.append(cur)
            cur = part
    if cur:
        lines.append(cur)
    return lines


def make_checker(tile, step=12):
    """Damier aux gris de la pierre (~122) et du deepslate (~80) : juge les overlays sur les deux."""
    im = Image.new("RGBA", (tile, tile), (122, 122, 122, 255))
    d = ImageDraw.Draw(im)
    for y in range(0, tile, step):
        for x in range(0, tile, step):
            if (x // step + y // step) % 2:
                d.rectangle([x, y, x + step - 1, y + step - 1], fill=(80, 80, 86, 255))
    return im


def build_preview(entries):
    tile = SIZE * PREVIEW_SCALE
    cell_w = tile + 56
    cell_h = tile + 42
    pad, title_h = 16, 26
    font = ImageFont.load_default()
    titles = {"block": "textures/block", "stage": "textures/block (paliers P4 : _partial, _damaged)", "item": "textures/item"}
    sections = [(titles[kind], [e for e in entries if e[0] == kind]) for kind in ("block", "stage", "item")]
    height = pad
    for _, items in sections:
        height += title_h + max(1, math.ceil(len(items) / PREVIEW_COLS)) * cell_h + pad
    width = pad * 2 + PREVIEW_COLS * cell_w
    sheet = Image.new("RGBA", (width, height), PREVIEW_BG)
    draw = ImageDraw.Draw(sheet)
    checker = make_checker(tile)
    y = pad
    for title, items in sections:
        draw.text((pad, y + 6), f"{title}   ({len(items)})", fill=PREVIEW_TITLE, font=font)
        y += title_h
        for i, (_, name, tex) in enumerate(items):
            cx = pad + (i % PREVIEW_COLS) * cell_w
            cy = y + (i // PREVIEW_COLS) * cell_h
            ox = cx + (cell_w - tile) // 2
            sheet.paste(checker, (ox, cy))
            big = tex.image().resize((tile, tile), Image.Resampling.NEAREST)
            sheet.alpha_composite(big, (ox, cy))
            for k, text in enumerate(wrap_label(draw, name, font, cell_w - 6)[:3]):
                tw = draw.textlength(text, font=font)
                draw.text((int(cx + (cell_w - tw) / 2), cy + tile + 3 + k * 12), text,
                          fill=PREVIEW_TEXT, font=font)
        y += max(1, math.ceil(len(items) / PREVIEW_COLS)) * cell_h + pad
    sheet.convert("RGB").save(PREVIEW_PATH)


# --------------------------------------------------------------------------------------
# Particules des propulseurs (THRUSTER_EFFECTS_DESIGN §4.3)
# --------------------------------------------------------------------------------------
def particle_ion_spark():
    """Étincelle ionique : étoile à quatre branches, cœur plein 2x2, branches qui s'effacent (électrique, nette)."""
    im = Image.new("RGBA", (8, 8), (0, 0, 0, 0))
    px = im.load()
    arm = {0: 255, 1: 205, 2: 125, 3: 55}
    for y in range(8):
        for x in range(8):
            # Distance de la case au cœur 2x2 le long de chaque axe (0 dans le cœur).
            dx = max(0, 3 - x, x - 4)
            dy = max(0, 3 - y, y - 4)
            if dx == 0 or dy == 0:
                a = arm.get(max(dx, dy), 0)
            elif dx == 1 and dy == 1:
                a = 80
            else:
                a = 0
            if a:
                px[x, y] = (255, 255, 255, a)
    return im


def particle_hydrogen_ember():
    """Braise d'hydrogène : point rond et doux, cœur plein, bord qui s'éteint (incandescent)."""
    im = Image.new("RGBA", (8, 8), (0, 0, 0, 0))
    px = im.load()
    for y in range(8):
        for x in range(8):
            r = math.hypot(x - 3.5, y - 3.5)
            a = max(0.0, min(1.0, 1.25 - r / 3.2)) ** 1.6
            if a > 0.04:
                px[x, y] = (255, 255, 255, int(round(a * 255)))
    return im


def generate_particles():
    os.makedirs(PARTICLE_DIR, exist_ok=True)
    for name, fn in (("ion_spark", particle_ion_spark), ("hydrogen_ember", particle_hydrogen_ember)):
        path = os.path.join(PARTICLE_DIR, name + ".png")
        fn().save(path)
        print("  " + os.path.relpath(path, ROOT).replace(os.sep, "/"))


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def main():
    import sys
    if "--particles" in sys.argv[1:]:
        generate_particles()
        return
    if "--connected" in sys.argv[1:]:
        generate_connected()
        return
    for d in (BLOCK_DIR, ITEM_DIR, os.path.dirname(PREVIEW_PATH)):
        os.makedirs(d, exist_ok=True)
    seen = set()
    entries = []
    for kind, name, fn in TEXTURES:
        if (kind, name) in seen:
            raise SystemExit(f"identifiant en double : {kind}/{name}")
        seen.add((kind, name))
        t = Tex()
        fn(t, rng_for(f"{kind}/{name}"))
        try:
            im = t.image()
        except ValueError as exc:
            raise SystemExit(f"{kind}/{name} : {exc}")
        path = os.path.join(BLOCK_DIR if kind == "block" else ITEM_DIR, name + ".png")
        im.save(path)
        entries.append((kind, name, t))
        print("  " + os.path.relpath(path, ROOT).replace(os.sep, "/"))
    stages = derive_stage_textures(entries)
    for kind, name, t in stages:
        if ("block", name) in seen:
            raise SystemExit(f"texture derivee en conflit : block/{name}")
        try:
            im = t.image()
        except ValueError as exc:
            raise SystemExit(f"block/{name} : {exc}")
        im.save(os.path.join(BLOCK_DIR, name + ".png"))
    entries.extend(stages)
    build_preview(entries)
    n_block = sum(1 for e in entries if e[0] == "block")
    n_stage = len(stages)
    print(f"{len(entries)} textures generees ({n_block} block, {n_stage} paliers, {len(entries) - n_block - n_stage} item)")
    print("Planche : " + os.path.relpath(PREVIEW_PATH, ROOT).replace(os.sep, "/"))
    generate_connected()
    generate_environment()
    generate_particles()


if __name__ == "__main__":
    main()
