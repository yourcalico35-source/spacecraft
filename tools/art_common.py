#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Art commun des textures du mod (extrait de thruster_art.py, refonte des blocs, lot A) : palettes, aides de dessin (Tex, noise_fill,
blotch, streak, patina, li_*, LiZone, AtZone, ramp, flat_quarter), paliers _partial et _damaged, écriture des PNG.

Non-régression : la suite des appels au générateur aléatoire de thruster_art.py est inchangée (graine « thruster_art/<nom> »), les six
propulseurs régénèrent leurs PNG identiques au pixel (tools/test_block_art.py). Ne pas toucher à ces fonctions sans relancer ce test.

Usage    : importé par thruster_art.py et block_art.py (sys.path.append(HERE) : avec « python -I », le dossier du script n'y est pas).
Dépend.  : Python 3.12, Pillow.
"""
import math
import os
import random

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TEXTURES = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft", "textures", "block")
N = 32  # texels par côté

# --------------------------------------------------------------------------------------
# Palette
# --------------------------------------------------------------------------------------
GREY_L, GREY, GREY_D, GREY_DD = (196, 196, 190), (152, 153, 148), (108, 109, 106), (72, 73, 72)
IRON_L, IRON, IRON_D, IRON_DD = (120, 122, 126), (84, 86, 90), (58, 60, 64), (36, 38, 42)
RUST_L, RUST, RUST_D = (176, 108, 58), (138, 78, 42), (96, 52, 30)
GRIME = (62, 58, 52)
CU_L, CU, CU_D, CU_DD = (238, 156, 78), (198, 112, 46), (136, 70, 28), (88, 44, 18)
HAZ_Y, HAZ_K = (232, 188, 38), (34, 32, 30)
AMBER_L, AMBER, AMBER_D = (255, 210, 96), (236, 160, 40), (150, 90, 20)
RED_L, RED, RED_D = (214, 74, 56), (162, 42, 34), (100, 24, 20)
GLOW_W, GLOW_L, GLOW, GLOW_D = (255, 240, 196), (255, 186, 92), (244, 120, 40), (190, 64, 24)
ION_W, ION_L, ION, ION_D = (226, 252, 255), (128, 214, 255), (52, 150, 245), (24, 70, 170)
# Hydrogène : flamme très rougeoyante (demande du joueur), blindage jaune-ambre patiné, cloche de bronze sombre.
H2_W, H2_L, H2, H2_D = (255, 228, 150), (255, 140, 52), (226, 62, 26), (120, 20, 14)
ARMOR_L, ARMOR, ARMOR_D, ARMOR_DD = (240, 194, 82), (208, 152, 38), (156, 106, 24), (104, 68, 18)
BELL_L, BELL, BELL_D, BELL_DD = (112, 104, 96), (78, 72, 66), (54, 50, 47), (34, 32, 31)
BLACK, INK = (26, 26, 28), (14, 14, 16)


def mix(a, b, k):
    return tuple(int(round(a[i] + (b[i] - a[i]) * k)) for i in range(3))


def shade(c, k):
    return tuple(max(0, min(255, int(round(v * k)))) for v in c[:3])


class Tex:
    """Texture carrée de {@code size} texels de côté (N = 32 ; 64 pour les atlas du grand atmosphérique)."""

    def __init__(self, fill=(0, 0, 0), alpha=255, size=N):
        self.n = size
        self.px = [[(fill[0], fill[1], fill[2], alpha) for _ in range(size)] for _ in range(size)]

    def get(self, x, y):
        return self.px[y % self.n][x % self.n]

    def set(self, x, y, c, a=255):
        if 0 <= x < self.n and 0 <= y < self.n:
            self.px[y][x] = (c[0], c[1], c[2], c[3] if len(c) > 3 else a)

    def rect(self, x0, y0, x1, y1, c):
        for y in range(max(0, y0), min(self.n, y1 + 1)):
            for x in range(max(0, x0), min(self.n, x1 + 1)):
                self.set(x, y, c)

    def blend(self, x, y, c, k):
        if 0 <= x < self.n and 0 <= y < self.n:
            old = self.px[y][x]
            m = mix(old, c, k)
            self.px[y][x] = (m[0], m[1], m[2], old[3])

    def image(self):
        img = Image.new("RGBA", (self.n, self.n))
        img.putdata([p for row in self.px for p in row])
        return img


def rng_for(name, ns="thruster_art"):
    """Générateur déterministe d'une texture. {@code ns} : espace de noms de la graine (« thruster_art » pour les propulseurs : il
    ne doit jamais changer, les textures validées en dépendent ; « block_art » pour les autres blocs)."""
    return random.Random(ns + "/" + name)


def noise_fill(t, rng, base, dark, light, amount=0.18, g=4):
    """Fond marbré : bruit de valeur doux (grille 4 × 4 raccordable, interpolée) plutôt qu'un grain pixel par pixel, plus quelques
    points isolés ({@code amount} / 4) ; lisible à 32 × 32 sans effet de neige."""
    grid = [[rng.uniform(-1.0, 1.0) for _ in range(g)] for _ in range(g)]
    for y in range(t.n):
        for x in range(t.n):
            fx, fy = x * g / t.n, y * g / t.n
            x0, y0 = int(fx) % g, int(fy) % g
            x1, y1 = (x0 + 1) % g, (y0 + 1) % g
            tx, ty = fx - int(fx), fy - int(fy)
            tx, ty = tx * tx * (3 - 2 * tx), ty * ty * (3 - 2 * ty)
            k = (grid[y0][x0] * (1 - tx) + grid[y0][x1] * tx) * (1 - ty) + (grid[y1][x0] * (1 - tx) + grid[y1][x1] * tx) * ty
            c = mix(base, dark, -k * 0.45) if k < 0 else mix(base, light, k * 0.35)
            r = rng.random()
            if r < amount / 4:
                c = mix(c, dark, 0.45)
            elif r > 1.0 - amount / 6:
                c = mix(c, light, 0.4)
            t.set(x, y, c)


def blotch(t, rng, cx, cy, radius, color, strength=0.7):
    """Tache douce (rouille, crasse) ; bord bruité."""
    for y in range(int(cy - radius - 1), int(cy + radius + 2)):
        for x in range(int(cx - radius - 1), int(cx + radius + 2)):
            d = math.hypot(x - cx, y - cy) + rng.uniform(-0.8, 0.8)
            if d < radius:
                t.blend(x % t.n, y % t.n, color, strength * (1.0 - d / radius) ** 0.7)


def streak(t, rng, x, y, length, color, strength=0.45):
    """Coulure verticale (rouille qui descend)."""
    for i in range(length):
        t.blend(x % N, (y + i) % N, color, strength * (1.0 - i / length))
        if rng.random() < 0.25:
            x += rng.choice((-1, 1))


def patina(t, rng, rust=4, grime=3, streaks=3, s=1, strength=1.0):
    """Rouille, crasse et coulures ; {@code s} : échelle des motifs (2 pour un bloc agrandi deux fois, mêmes texels par unité)."""
    for _ in range(rust):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(1.5, 3.5) * s, rng.choice((RUST, RUST_D, RUST_L)),
               rng.uniform(0.3, 0.55) * strength)
    for _ in range(grime):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(3, 6) * s, GRIME, rng.uniform(0.12, 0.25) * strength)
    for _ in range(streaks):
        streak(t, rng, rng.randrange(N), rng.randrange(N), int(rng.randint(4, 8) * s), RUST_D, 0.3 * strength)


def plate_edges(t, light, dark, s=1):
    """Bords de plaque : arête claire en haut et à gauche, sombre en bas et à droite (texture raccordable par plaque)."""
    for k in range(s):
        for i in range(N):
            t.blend(i, k, light, 0.7)
            t.blend(k, i, light, 0.55)
            t.blend(i, N - 1 - k, dark, 0.7)
            t.blend(N - 1 - k, i, dark, 0.55)


def rivet(t, x, y, light, dark, s=1):
    for dy in range(2 * s):
        for dx in range(2 * s):
            k = (dx + dy) / max(1, 4 * s - 2)
            t.set(x + dx, y + dy, mix(light, dark, k))


def hazard(t, period=8, offset=0):
    for y in range(N):
        for x in range(N):
            t.set(x, y, HAZ_Y if ((x + y + offset) // (period // 2)) % 2 == 0 else HAZ_K)


def glow_ramp(d, palette):
    """Lueur radiale : blanc bleuté au centre, couleur vive, bord plus sombre (d = distance relative au rayon)."""
    w, l, c, dk = palette
    if d < 0.3:
        return mix(w, l, d / 0.3)
    if d < 0.7:
        return mix(l, c, (d - 0.3) / 0.4)
    return mix(c, dk, min(1.0, (d - 0.7) / 0.3))


def region_px(t, region, fn):
    """Remplit la zone {@code region} (unités de modèle u0, v0, u1, v1) avec fn(u, v) en unités, au centre de chaque texel."""
    u0, v0, u1, v1 = region
    for ty in range(int(v0 * 2), int(v1 * 2)):
        for tx in range(int(u0 * 2), int(u1 * 2)):
            t.set(tx, ty, fn((tx + 0.5) / 2.0, (ty + 0.5) / 2.0))


def socket(t, region, frame, frame_d, s=1):
    """Prise carrée : cadre clair, trou sombre avec ombre portée en haut à gauche ; {@code s} : échelle du dessin."""
    u0, v0, u1, v1 = region
    x0, y0, x1, y1 = int(u0 * 2), int(v0 * 2), int(u1 * 2) - 1, int(v1 * 2) - 1
    t.rect(x0, y0, x1, y1, frame)
    t.rect(x0, y1 - s + 1, x1, y1, frame_d)
    t.rect(x1 - s + 1, y0, x1, y1, frame_d)
    b = 2 * s
    t.rect(x0 + b, y0 + b, x1 - b, y1 - b, INK)
    t.rect(x0 + b, y0 + b, x1 - b, y0 + b + s - 1, BLACK)
    t.rect(x0 + b, y0 + b, x0 + b + s - 1, y1 - b, BLACK)


def slots(t, region, base, slot, vertical=False, step=2, s=1):
    u0, v0, u1, v1 = region
    x0, y0, x1, y1 = int(u0 * 2), int(v0 * 2), int(u1 * 2) - 1, int(v1 * 2) - 1
    t.rect(x0, y0, x1, y1, base)
    if vertical:
        for x in range(x0 + s, x1 - s + 1, step * s):
            t.rect(x, y0 + s, x + s - 1, y1 - s, slot)
    else:
        for y in range(y0 + s, y1 - s + 1, step * s):
            t.rect(x0 + s, y, x1 - s, y + s - 1, slot)


def mesh(t, region, base, wire):
    u0, v0, u1, v1 = region
    x0, y0, x1, y1 = int(u0 * 2), int(v0 * 2), int(u1 * 2) - 1, int(v1 * 2) - 1
    t.rect(x0, y0, x1, y1, INK)
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            if (x + y) % 3 == 0 or (x - y) % 3 == 0:
                t.set(x, y, wire)
    t.rect(x0, y0, x1, y0, base)
    t.rect(x0, y1, x1, y1, shade(base, 0.6))
    t.rect(x0, y0, x0, y1, base)
    t.rect(x1, y0, x1, y1, shade(base, 0.6))


FLAT_ZONE = (16, 16, 31, 31)     # texels du quart bas-droit (uv 8..16) : couleur unie des gradins des couronnes fermées


def flat_quarter(t, color):
    """Quart bas-droit uni (uv 8..16 × 8..16) : les faces de gradin des couronnes fermées y prennent leurs uv ; des segments voisins
    s'y recouvrent sans scintiller (même couleur partout). Les faces extérieures des segments n'en prennent jamais (u < 8)."""
    t.rect(*FLAT_ZONE, color)


def ramp(stops, x):
    if x <= stops[0][0]:
        return stops[0][1]
    for (x0, c0), (x1, c1) in zip(stops, stops[1:]):
        if x <= x1:
            return mix(c0, c1, (x - x0) / (x1 - x0))
    return stops[-1][1]


LI_W, LI_L, LI, LI_D, LI_SEAM = (234, 235, 230), (214, 216, 212), (190, 193, 192), (152, 156, 158), (110, 114, 118)
ANTH_L, ANTH, ANTH_D, ANTH_DD = (102, 106, 112), (70, 73, 78), (48, 50, 54), (30, 31, 34)
CHR_W, CHR_L, CHR, CHR_D, CHR_DD = (246, 248, 250), (206, 212, 219), (160, 167, 176), (106, 112, 122), (64, 68, 76)
WHITE = (255, 255, 255)
LI_GRIME = (118, 116, 110)


# Tables de zones uv par défaut : remplies par le module d'un bloc (thruster_art y met celles du gros ionique et des atmosphériques) ;
# un autre module passe sa propre table à {@code zones}.
DEFAULT_LI_ZONES = {}
DEFAULT_AT_ZONES = {}


def lookup_zone(zones, tex, zone):
    """Zone uv (u0, v0, u1, v1) de la clé (tex, zone) ; erreur explicite si la table est vide (jamais remplie) ou si la clé manque."""
    if not zones:
        raise KeyError("table de zones uv vide : passer zones=… ou remplir DEFAULT_LI_ZONES / DEFAULT_AT_ZONES (zone %r)" % ((tex, zone),))
    if (tex, zone) not in zones:
        raise KeyError("zone uv inconnue %r (connues pour %r : %s)" % ((tex, zone), tex, sorted(z for t, z in zones if t == tex)))
    return zones[(tex, zone)]


class LiZone:
    """Zone uv d'une texture du gros ionique (ou du petit : table {@code zones}), en texels : (i, j) relatifs au premier texel dont
    le centre est dans la zone ; un indice
    négatif compte depuis le bord droit (ou bas). Les faces d'une même zone n'en utilisent souvent qu'une partie (facettes
    plus étroites à l'arrière) : les motifs restent près du bord gauche et du milieu."""

    def __init__(self, t, tex, zone, zones=None):
        u0, v0, u1, v1 = lookup_zone(DEFAULT_LI_ZONES if zones is None else zones, tex, zone)
        self.t = t
        self.x0, self.y0 = math.ceil(2 * u0 - 0.5), math.ceil(2 * v0 - 0.5)
        self.w = math.ceil(2 * u1 - 0.5) - self.x0
        self.h = math.ceil(2 * v1 - 0.5) - self.y0

    def _at(self, i, j):
        return self.x0 + (i + self.w if i < 0 else i), self.y0 + (j + self.h if j < 0 else j)

    def get(self, i, j):
        return self.t.get(*self._at(i, j))

    def set(self, i, j, c):
        self.t.set(*self._at(i, j), c)

    def blend(self, i, j, c, k):
        self.t.blend(*self._at(i, j), c, k)

    def fill(self, fn):
        for j in range(self.h):
            for i in range(self.w):
                self.set(i, j, fn(i, j))

    def rect(self, i0, j0, i1, j1, c, k=1.0):
        x0, y0 = self._at(i0, j0)
        x1, y1 = self._at(i1, j1)
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                self.t.blend(x, y, c, k)

    def hline(self, j, c, k=1.0, i0=0, i1=-1):
        self.rect(i0, j, i1, j, c, k)

    def vline(self, i, c, k=1.0, j0=0, j1=-1):
        self.rect(i, j0, i, j1, c, k)

    def seam(self, j, dark=LI_SEAM, light=WHITE, i0=0, i1=-1):
        """Couture en travers : rangée sombre, rangée claire dessous."""
        self.hline(j, dark, 0.8, i0, i1)
        self.hline(j + 1, light, 0.35, i0, i1)

    def screw(self, i, j, dark=None, light=WHITE):
        c = self.get(i, j)
        self.set(i, j, shade(c, 0.52) if dark is None else dark)
        self.blend(i + 1, j + 1, light, 0.3)

    def diagonal(self, i, j, n, di, dark=LI_SEAM, light=WHITE):
        """Couture en biais de n texels depuis (i, j), vers le bas ; di = ±1 (sens en u)."""
        i = i + self.w if i < 0 else i                # origine ramenée au bord gauche : le tracé ne saute pas d'un bord à l'autre
        for k in range(n):
            self.blend(i + di * k, j + k, dark, 0.8)
            self.blend(i + di * k, j + k + 1, light, 0.3)


def li_patina(t, rng, grime=3, scuffs=4, strength=1.0):
    """Patine légère : crasse diffuse, quelques rayures claires ou sombres (pas de rouille)."""
    for _ in range(grime):
        blotch(t, rng, rng.uniform(0, t.n), rng.uniform(0, t.n), rng.uniform(2.5, 5.0), LI_GRIME,
               rng.uniform(0.06, 0.12) * strength)
    for _ in range(scuffs):
        x, y = rng.randrange(t.n), rng.randrange(t.n)
        c, k = (WHITE, 0.25) if rng.random() < 0.5 else ((60, 60, 62), 0.18)
        for i in range(rng.randint(2, 4)):
            t.blend((x + i) % t.n, (y + (i if rng.random() < 0.4 else 0)) % t.n, c, k * strength)


def li_grain(rng, c, amount=0.03):
    return shade(c, 1.0 + rng.uniform(-amount, amount))


def li_tile(name, base, dark, light, seam_d, seam_l, screw_d, screw_l):
    """Tôle en uv projetées : couture en croix au milieu de la case (u, v = 8 : axe du bloc et quarts symétriques, jamais sur les
    bords de case, GUIDE §5.2), deux coutures en biais (plaques chanfreinées de l'image 3), vis, patine légère."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, base, dark, light, 0.12)
    for i in range(N):
        t.blend(15, i, seam_d, 0.8)
        t.blend(16, i, seam_l, 0.3)
        t.blend(i, 15, seam_d, 0.8)
        t.blend(i, 16, seam_l, 0.3)
    for k in range(6):                                       # chevrons : quart haut gauche, quart bas droit
        for (x, y) in ((3 + k, 10 - k), (28 - k, 21 + k)):
            t.blend(x, y, seam_d, 0.75)
            t.blend(x, y + 1, seam_l, 0.25)
    for x in range(0, 3):
        t.blend(x, 10, seam_d, 0.75)
        t.blend(x, 11, seam_l, 0.25)
    for x in range(9, 15):
        t.blend(x, 5, seam_d, 0.75)
        t.blend(x, 6, seam_l, 0.25)
    for x in range(29, 32):
        t.blend(x, 26, seam_d, 0.75)
        t.blend(x, 27, seam_l, 0.25)
    for x in range(17, 23):
        t.blend(x, 21, seam_d, 0.75)
        t.blend(x, 22, seam_l, 0.25)
    for x, y in ((12, 12), (19, 12), (12, 19), (19, 19), (4, 3), (27, 28), (3, 27), (28, 4)):
        t.set(x, y, screw_d)
        t.blend(x + 1, y + 1, screw_l, 0.35)
    li_patina(t, rng)
    return t


def li_plate(z, rng, base, edge_k=0.86):
    """Fond d'une facette : grain, bords en u un peu plus sombres (joint entre facettes), couture en travers au milieu (v = 7)."""
    z.fill(lambda i, j: li_grain(rng, base))
    z.vline(0, shade(base, edge_k), 1.0)
    z.seam(14, dark=shade(base, 0.58))


def li_edge(z, rng, top, body):
    """Bandeau des bouts (épaisseur des plaques, 2 px) : arête extérieure claire, tranche, pied sombre."""
    z.fill(lambda i, j: li_grain(rng, top if j == 0 else (body if j < z.h - 1 else shade(body, 0.8)), 0.02))


def li_brushed_rows(z, rng, color_at, wide=True):
    """Métal brossé en rangées : couleur color_at(j) par rangée, variation par rangée (stries de tour), grain fin ; {@code wide} :
    milieu des segments un peu plus clair (galbe entre deux arêtes)."""
    rows = [1.0 + rng.uniform(-0.05, 0.05) for _ in range(z.h)]

    def px(i, j):
        k = rows[j] + rng.uniform(-0.02, 0.02)
        if wide and z.w > 3:
            m = abs((i + 0.5) / z.w - 0.5) * 2.0
            k *= 1.04 - 0.1 * m * m
        return shade(color_at(j), k)
    z.fill(px)


AL_W, AL_L, AL, AL_D, AL_DD = (226, 229, 232), (198, 202, 207), (168, 173, 179), (130, 135, 142), (90, 94, 100)
AT_RED, AT_RED_D = (184, 50, 42), (118, 32, 28)
AT_LED, AT_LED_D = (126, 236, 146), (40, 84, 54)
TI_W, TI_L, TI, TI_D = (234, 238, 242), (188, 194, 202), (146, 153, 162), (100, 106, 115)


class AtZone(LiZone):
    """Zone uv d'une texture atmosphérique (32 ou 64 texels de côté), à {@code q} texels par unité uv : comme {@link LiZone}, mais
    tous les texels touchés par la zone en font partie (le dernier, vu en partie, prend le motif du bord). Les motifs se placent
    en unités uv relatives au coin de la zone ({@link #box}, {@link #band}, {@link #v}) : même dessin aux deux résolutions ; les
    traits restent d'un texel."""

    def __init__(self, t, tex, zone, zones=None):
        self.u0, self.v0, u1, v1 = lookup_zone(DEFAULT_AT_ZONES if zones is None else zones, tex, zone)
        self.t, self.q = t, t.n // 16
        self.x0, self.y0 = math.ceil(self.q * self.u0 - 0.5), math.ceil(self.q * self.v0 - 0.5)
        self.w = math.ceil(self.q * u1 - 1e-6) - self.x0
        self.h = math.ceil(self.q * v1 - 1e-6) - self.y0

    def i(self, u):
        """Colonne du texel qui contient {@code u} (unités uv depuis le bord gauche de la zone)."""
        return int(math.floor((self.u0 + u) * self.q + 1e-6)) - self.x0

    def j(self, v):
        """Rangée du texel qui contient {@code v} (unités uv depuis le haut de la zone)."""
        return int(math.floor((self.v0 + v) * self.q + 1e-6)) - self.y0

    def u(self, i):
        return (self.x0 + i + 0.5) / self.q - self.u0

    def v(self, j):
        """Centre de la rangée j en unités uv depuis le haut de la zone."""
        return (self.y0 + j + 0.5) / self.q - self.v0

    def box(self, u0, v0, u1, v1, c, k=1.0):
        i0, j0 = self.i(u0), self.j(v0)
        self.rect(i0, j0, max(i0, self.i(u1 - 1e-3)), max(j0, self.j(v1 - 1e-3)), c, k)

    def band(self, v0, v1, c, k=1.0):
        """Bande en travers sur toute la largeur."""
        j0 = self.j(v0)
        self.rect(0, j0, self.w - 1, max(j0, self.j(v1 - 1e-3)), c, k)


def at_brushed(z, rng, stops, wide=True):
    """Aluminium brossé en rangées (stries de tour) : couleur ramp(stops, v) au centre de chaque rangée (v en unités uv)."""
    li_brushed_rows(z, rng, lambda j: ramp(stops, z.v(j)), wide)


FRAME16 = None


def frame32(n=N):
    """Cadre de construction agrandi à {@code n} texels de côté (plus proche voisin)."""
    global FRAME16
    if FRAME16 is None:
        FRAME16 = Image.open(os.path.join(TEXTURES, "construction_frame.png")).convert("RGBA")
    return FRAME16.resize((n, n), Image.NEAREST)


def stage_partial(t, name, ns="thruster_art"):
    rng = rng_for("partial/" + name, ns)
    kept = ((0, 3), (1, 2), (0, 1), (2, 3), (0, 2), (1, 3))[rng.randrange(6)]
    n = t.n
    frame = frame32(n)
    out = Tex(size=n)
    for y in range(n):
        for x in range(n):
            q = (1 if x >= n // 2 else 0) + (2 if y >= n // 2 else 0)
            if q in kept:
                out.set(x, y, t.get(x, y))
            else:
                out.set(x, y, frame.getpixel((x, y)))
    return out


def stage_damaged(t, name, ns="thruster_art"):
    """Brûlures, fissures et éraflures ; positions et tailles × n / 32 pour une texture de n texels (mêmes tirages)."""
    rng = rng_for("damaged/" + name, ns)
    n = t.n
    s = n // N
    out = Tex(size=n)
    for y in range(n):
        for x in range(n):
            out.set(x, y, t.get(x, y))
    for _ in range(rng.randint(2, 4)):
        blotch(out, rng, rng.uniform(3, N - 3) * s, rng.uniform(3, N - 3) * s, rng.uniform(3, 6) * s, (40, 28, 22), 0.7)
    for _ in range(rng.randint(2, 3)):
        x, y = rng.randint(2, N - 3) * s, rng.randint(2, N - 3) * s
        for _ in range(rng.randint(8, 16) * s):
            out.set(x, y, (24, 22, 22))
            x = min(n - 2, max(1, x + rng.choice((-1, 0, 1))))
            y = min(n - 2, max(1, y + rng.choice((0, 1))))
    for _ in range(3):
        x, y = rng.randint(2, N - 8) * s, rng.randint(2, N - 3) * s
        for i in range(rng.randint(3, 6) * s):
            out.set(x + i, y, (214, 214, 210))
    return out


# --------------------------------------------------------------------------------------
# Palettes de la refonte des blocs (lot A3)
# --------------------------------------------------------------------------------------
# Livrée A du kit de survie : beige de l'image du joueur, désaturé et assombri (luminance ≈ 65-70 %, contre ≈ 75 % pour LI et ≈ 28 %
# pour l'anthracite) ; l'ombre SAND_D (≈ 51 %) et le fond SAND_DD (≈ 36 %) gardent la même teinte.
SAND_W, SAND_L, SAND, SAND_D, SAND_DD = (214, 205, 182), (194, 184, 160), (176, 166, 142), (136, 127, 106), (94, 87, 72)
# Code de fonction nucléaire (réacteurs) : le vert URAN de gen_textures (88, 204, 40), patiné pour une texture 32 × 32.
URAN_W, URAN_L, URAN, URAN_D, URAN_DD = (226, 250, 196), (156, 228, 96), (88, 204, 40), (52, 124, 28), (28, 66, 20)
# Voyants : le vert est AT_LED (propulseurs atmosphériques), les autres suivent la même logique (clair vif + ombre sombre).
LED_G, LED_G_D = AT_LED, AT_LED_D
LED_R, LED_R_D = (240, 74, 60), (96, 28, 26)
LED_Y, LED_Y_D = (255, 196, 64), (120, 84, 20)
LED_B, LED_B_D = ION_L, ION_D
# Caillebotis : barres d'acier galvanisé sur un fond de vide (ce qu'on voit à travers).
GRATE_L, GRATE, GRATE_D, GRATE_VOID = (150, 155, 162), (104, 109, 116), (66, 70, 76), (20, 21, 24)


# --------------------------------------------------------------------------------------
# Écriture
# --------------------------------------------------------------------------------------
def write_set(prefix, roles, ns="thruster_art", out_dir=None, overwrite=True):
    """Écrit pour chaque rôle {@code roles[role](nom) -> Tex} les trois PNG {@code <prefix>_<role>}, {@code _partial} et {@code _damaged}
    dans {@code out_dir} (dossier des textures de blocs par défaut). {@code overwrite=False} : un rôle dont un des trois fichiers existe
    déjà est sauté (jamais d'écrasement). Renvoie (nombre de fichiers écrits, tailles utilisées)."""
    out_dir = out_dir or TEXTURES
    os.makedirs(out_dir, exist_ok=True)
    count = 0
    sizes = set()
    for role, fn in roles.items():
        name = prefix + "_" + role
        paths = [os.path.join(out_dir, name + suffix + ".png") for suffix in ("", "_partial", "_damaged")]
        if not overwrite and any(os.path.exists(p) for p in paths):
            print("%s : existe déjà, sauté (--force pour l'écraser)" % name)
            continue
        t = fn(name)
        t.image().save(paths[0])
        stage_partial(t, name, ns).image().save(paths[1])
        stage_damaged(t, name, ns).image().save(paths[2])
        count += 3
        sizes.add(t.n)
    return count, sizes
