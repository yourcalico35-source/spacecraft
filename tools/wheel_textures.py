#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures des roues de véhicules terrestres du mod « SpaceCraft » (blocs « suspension + roue »
électriques 1x1, 2x2 et 3x3).

Ce script ne redéfinit ni la palette ni les primitives : il importe tools/gen_textures.py par son chemin et
en réutilise les couleurs (INK, STEEL_*, AMBER_*, COPPER_*, LED_*) et les fonctions (machine_frame, panel,
bolt, rivet, hazard, lit_ring, shaded_disc, wear, rng_for, stage_partial, stage_damaged...).

Direction artistique (détails : DIRECTION.md)
  * pneu tout-terrain gris très foncé (rampe STEEL_0..STEEL_2 + INK) à gros crampons, jante et moyeu en acier
    clair (STEEL_3..STEEL_5), un seul point chaud : l'ambre (noyau du moyeu et valve, qui sert de repère de rotation) ;
  * carter = châssis commun du mod (machine_frame), bande cuivre = moteur (code des rotors/pistons), ambre = danger ;
  * pièces fixes : lumière haut-gauche comme partout dans le mod ; pièces tournantes (flancs de roue) : ombrage
    RADIAL, pour qu'une lumière peinte ne tourne pas avec la roue ; motifs à symétrie D4 (miroirs + quarts de tour).

Intégration (lot R1 des roues, WHEELS_DESIGN) : générateur SÉPARÉ de tools/gen_textures.py, qui ne sait produire que du 16x16
(les flancs 2x2 et 3x3 font 32x32 et 48x48). Les 14 PNG sont versionnés ; ils ne sont régénérés que par ce script, et
gen_textures.py ne les touche ni ne les efface. Les modèles qui les utilisent : tools/gen_wheel_models.py.

Usage    : python tools/wheel_textures.py [DOSSIER_SORTIE] [--preview CHEMIN.png]
           sans argument : écrit dans src/main/resources/assets/spacecraft/textures/block/ et la planche x8 dans
           docs/wheel_textures_preview.png (depuis n'importe quel dossier de travail). `python -I` convient aussi.
           Variable d'environnement SPACECRAFT_TOOLS : dossier qui contient gen_textures.py (par défaut : celui de ce script).
Sorties  : DOSSIER_SORTIE/*.png (14 fichiers : 3 faces de carter + 6 paliers, bande de roulement, 3 flancs, jambe).
Dépend.  : Python 3.12, Pillow.
Dépôt    : aucun fichier d'octets compilés (sys.dont_write_bytecode : pas de tools/__pycache__).
"""
import argparse
import math
import os
import sys
from functools import partial

sys.dont_write_bytecode = True      # importer gen_textures ne doit rien écrire dans le dépôt
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TOOLS_DIR = os.environ.get("SPACECRAFT_TOOLS", HERE)
DEFAULT_OUT = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft", "textures", "block")
DEFAULT_PREVIEW = os.path.join(ROOT, "docs", "wheel_textures_preview.png")
sys.path.append(TOOLS_DIR)          # append (pas insert) : rien ne peut masquer un module standard

import gen_textures as gt  # noqa: E402
from PIL import Image, ImageDraw, ImageFont  # noqa: E402

# --------------------------------------------------------------------------------------
# Palette : uniquement celle de gen_textures.py
# --------------------------------------------------------------------------------------
CLEAR = gt.CLEAR
INK = gt.INK
STEEL_0, STEEL_1, STEEL_2, STEEL_3 = gt.STEEL_0, gt.STEEL_1, gt.STEEL_2, gt.STEEL_3
STEEL_4, STEEL_5, STEEL_6 = gt.STEEL_4, gt.STEEL_5, gt.STEEL_6
WHITE = gt.WHITE
AMBER_D, AMBER, AMBER_L = gt.AMBER_D, gt.AMBER, gt.AMBER_L
COPPER_D, COPPER, COPPER_L = gt.COPPER_D, gt.COPPER, gt.COPPER_L
LED_GREEN, LED_AMBER = gt.LED_GREEN, gt.LED_AMBER

# Rampe du caoutchouc : on reste dans l'acier du mod (gris très foncé, jamais de noir pur)
RUBBER_HI = STEEL_2     # arête éclairée d'un crampon
RUBBER = STEEL_1        # corps du crampon
RUBBER_LO = STEEL_0     # fond de rainure, flanc de pneu
GROOVE = INK            # rainure profonde, contour

NB4 = ((1, 0), (-1, 0), (0, 1), (0, -1))
HOUSING = ("wheel_suspension_side", "wheel_suspension_mount", "wheel_suspension_top")


# --------------------------------------------------------------------------------------
# Toile : les primitives de gen_textures (disc, ring, each_pixel...) lisent son global SIZE (16). On le remplace
# le temps d'un dessin pour obtenir des toiles 32x32 et 48x48, puis on le rétablit (les paliers _partial et
# _damaged, eux, sont dérivés par gen_textures à SIZE = 16).
# --------------------------------------------------------------------------------------
def draw(size, fn, name):
    """Dessine fn(t, rng) sur une toile size x size ; retourne (Tex, Image). RNG seedé par le nom."""
    old = gt.SIZE
    gt.SIZE = size
    try:
        t = gt.Tex()
        fn(t, gt.rng_for("block/" + name))
        im = t.image()
    finally:
        gt.SIZE = old
    return t, im


# --------------------------------------------------------------------------------------
# Carter (16x16) : châssis machine commun + code cuivre (moteur) + ambre (danger)
# --------------------------------------------------------------------------------------
def suspension_top(t, rng):
    """Dessus / dessous : collerette cuivre (moteur) autour d'un bouchon d'acier fendu, quatre rivets."""
    gt.machine_frame(t)
    for x, y in ((3, 3), (12, 3), (3, 12), (12, 12)):
        gt.rivet(t, x, y, STEEL_5, STEEL_1)
    gt.disc(t, 7.5, 7.5, 4.4, INK)                                    # logement du bouchon
    gt.lit_ring(t, 7.5, 7.5, 3.0, 4.4, COPPER_L, COPPER, COPPER_D)    # collerette cuivre, éclairée haut-gauche
    gt.shaded_disc(t, 7.5, 7.5, 3.0, STEEL_5, STEEL_3, STEEL_1)       # bouchon bombé
    gt.hline(t, 5, 10, 7, INK)                                        # fente : ombre en haut,
    gt.hline(t, 5, 10, 8, STEEL_5)                                    # lèvre éclairée en bas
    gt.hline(t, 6, 9, 13, COPPER)                                     # plaquette de code « moteur »
    gt.wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


def suspension_side(t, rng):
    """Flanc : ailettes de refroidissement, bande cuivre rivetée (moteur), deux voyants, bande de danger."""
    gt.machine_frame(t)
    for x in range(3, 13):                       # ailettes verticales, une sur deux claire (comme les propulseurs)
        clair = x % 2 == 1
        gt.vline(t, x, 3, 6, STEEL_3 if clair else INK)
        if clair:
            t.set(x, 3, STEEL_4)
    gt.hline(t, 2, 13, 7, STEEL_1)               # ombre sous les ailettes
    gt.hline(t, 2, 13, 8, COPPER_L)              # bande moteur : lumière / corps / ombre
    gt.hline(t, 2, 13, 9, COPPER)
    gt.hline(t, 2, 13, 10, COPPER_D)
    for x in (4, 8, 11):
        t.set(x, 9, STEEL_5)
    t.set(11, 11, LED_AMBER)
    t.set(12, 11, LED_GREEN)
    gt.hazard(t, 2, 12, 13, 13)
    gt.wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


def suspension_mount(t, rng):
    """Face de montage (côté roue) : glissière verticale où coule la jambe, butées ambre, graduations de
    débattement, zones de pincement hachurées, rivets."""
    gt.machine_frame(t)
    gt.panel(t, 4, 2, 11, 13, STEEL_3, STEEL_5, STEEL_1)      # embase de glissière (8 x 12)
    gt.rect(t, 7, 3, 8, 12, INK)                              # fente centrale : la jambe y coulisse
    for x, c in ((7, AMBER), (8, AMBER_D)):                   # butées de fin de course (haut et bas)
        t.set(x, 3, c)
        t.set(x, 12, c)
    for y in (4, 6, 8, 10):                                   # graduations de débattement
        t.set(5, y, STEEL_1)
        t.set(10, y, STEEL_1)
    gt.hazard(t, 2, 6, 3, 9)                                  # zones de pincement, de part et d'autre
    gt.hazard(t, 12, 6, 13, 9)
    for x, y in ((2, 3), (12, 3), (2, 11), (12, 11)):
        gt.rivet(t, x, y, STEEL_5, STEEL_1)
    gt.wear(t, rng, 2, 2, 13, 13, 3, STEEL_2, STEEL_3)


# --------------------------------------------------------------------------------------
# Jambe de suspension (16x16) : atlas vertical, voir DIRECTION.md pour les fenêtres UV
#   x 0..3   tige chromée (4 px, pleine hauteur)       x 4..9   corps d'amortisseur (6 px, pleine hauteur)
#   x 10..15, y 0..5   couvercle du corps (6x6)        x 10..13, y 6..9   bout de tige (4x4)
#   x 10..15, y 10..15 chape basse (6x6, axe ambre : se fixe au moyeu)
# ---------------------------------------------------------------------------------------
def suspension_strut(t, rng):
    rod = (STEEL_4, STEEL_6, STEEL_5, STEEL_2)            # chrome : bord éclairé, reflet, plat, ombre
    for i, col in enumerate(rod):
        gt.vline(t, i, 0, 15, col)
    for y in (3, 11):                                     # éclats de polissage, période 8 px
        t.set(1, y, WHITE)

    body = (STEEL_4, STEEL_3, STEEL_3, STEEL_2, STEEL_1, STEEL_0)          # cylindre mat, plus sombre que la tige
    amber = (AMBER_L, AMBER, AMBER, AMBER, AMBER_D, AMBER_D)               # même cylindre, en ambre
    for i, col in enumerate(body):
        gt.vline(t, 4 + i, 0, 15, col)
    for y0 in (1, 13):                                    # deux colliers : anneau clair puis ombre
        for i, col in enumerate(body):
            t.set(4 + i, y0, gt.mix(col, WHITE, 0.30))
            t.set(4 + i, y0 + 1, gt.shade(col, 0.55))
    for i, col in enumerate(amber):                       # bande ambre (signature d'élément mobile)
        t.set(4 + i, 5, gt.mix(col, WHITE, 0.30))
        t.set(4 + i, 6, col)
        t.set(4 + i, 7, gt.shade(col, 0.70))
    gt.rivet(t, 5, 10, STEEL_5, STEEL_0)
    gt.rivet(t, 8, 10, STEEL_5, STEEL_0)

    gt.panel(t, 10, 0, 15, 5, STEEL_3, STEEL_5, STEEL_1)  # couvercle du corps : trou de passage de la tige
    gt.rect(t, 12, 2, 13, 3, INK)
    gt.panel(t, 10, 6, 13, 9, STEEL_5, STEEL_6, STEEL_3)  # bout de tige chromé
    gt.panel(t, 10, 10, 15, 15, STEEL_2, STEEL_4, STEEL_0)  # chape basse
    gt.disc(t, 12.5, 12.5, 1.6, INK)
    gt.disc(t, 12.5, 12.5, 1.0, AMBER)                    # axe ambre


# --------------------------------------------------------------------------------------
# Bande de roulement (16x16) : chevrons à gros crampons, période 8 px le long de la circonférence (axe v).
# Largeur = axe u, symétrique autour de u = 8 : on la recadre au centre (8 px pour le 1x1, 12 pour le 2x2, 16
# pour le 3x3) sans jamais étirer. Profil d'un crampon (perpendiculaire à la rainure, 8 lignes) :
#   arête éclairée, deux lignes de corps, deux lignes d'ombre, trois lignes de rainure.
# Les branches du chevron descendent de 1 px par colonne (45 deg) à partir de l'axe : le sommet (u = 7|8) pointe
# vers le haut de la texture = sens de roulement vers l'avant.
# --------------------------------------------------------------------------------------
TREAD_PROFILE = (RUBBER_HI, RUBBER, RUBBER, RUBBER_LO, RUBBER_LO, GROOVE, GROOVE, GROOVE)


def wheel_tread(t, rng):
    for y in range(16):
        for x in range(16):
            arm = int(abs(x - 7.5) - 0.5)        # 0 sur les deux colonnes centrales, 7 sur les bords
            t.set(x, y, TREAD_PROFILE[(y - arm) % 8])


# --------------------------------------------------------------------------------------
# Flanc 1x1 (16x16) : dessiné à la main (un quart 8x8 puis miroirs) : à cette taille, un motif calculé donnerait
# des pixels hésitants. Pneu : 8 crampons séparés par 8 rainures d'1 px ; jante : lèvre claire, voile, quatre
# boulons aux coins d'un moyeu 4x4 à noyau ambre 2x2 ; un pixel ambre sur la lèvre (valve) marque la rotation.
#   . vide  # encre  1 STEEL_1  3 STEEL_3  4 STEEL_4  5 STEEL_5  L AMBER_L
# --------------------------------------------------------------------------------------
QUAD_1X1 = (
    ".....###",
    "...###11",
    "..#11#11",
    ".#111#55",
    ".#115533",
    "####5331",
    "#1153354",
    "#115314L",
)
LEGEND_1X1 = {".": CLEAR, "#": INK, "1": STEEL_1, "3": STEEL_3, "4": STEEL_4, "5": STEEL_5, "L": AMBER_L}


def wheel_side_1x1(t, rng):
    for y, row in enumerate(QUAD_1X1):
        for x, ch in enumerate(row):
            c = LEGEND_1X1[ch]
            for mx, my in ((x, y), (15 - x, y), (x, 15 - y), (15 - x, 15 - y)):
                t.set(mx, my, c)
    t.set(7, 7, AMBER_L)                         # noyau ambre : reflet / corps / corps / ombre
    t.set(8, 7, AMBER)
    t.set(7, 8, AMBER)
    t.set(8, 8, AMBER_D)
    t.set(10, 4, AMBER)                          # valve : repère de rotation


# --------------------------------------------------------------------------------------
# Flancs 2x2 (32x32) et 3x3 (48x48) : calculés, à symétrie D4 par construction (on replie les coordonnées
# dans un octant avant de tester l'angle). Rayon R = 8 x k px ; de l'extérieur vers le centre :
#   contour encre 1 px -> crampons (arête S2, corps S1, rainures cernées d'encre) -> flanc de pneu S0 + nervure S1
#   -> talon encre -> lèvre de jante claire -> face de jante S3 + boulons -> voile (S1 puis S2) -> calotte S4
#   cerclée de S5 -> noyau ambre (clair au centre, sombre au bord).
# `rings` = (r_in, r_out, couleur) : un pixel est dans l'anneau si r_in < distance au centre <= r_out.
# ---------------------------------------------------------------------------------------
WHEEL_SPEC = {
    2: dict(
        lug_in=12.4, lug_n=16, duty=0.62,
        rings=((11.4, 12.4, STEEL_0), (10.4, 11.4, STEEL_1), (9.4, 10.4, INK),
               (8.4, 9.4, STEEL_5), (5.8, 8.4, STEEL_3), (4.6, 5.8, STEEL_1),
               (3.4, 4.6, STEEL_2), (2.5, 3.4, STEEL_5), (0.0, 2.5, STEEL_4)),
        amber=(1.0, 1.7, 2.3),
        bolts=6, bolt_r=7.1, bolt_phase=30.0,
        valve_deg=-60.0, valve_r=8.9,
        rivets=0, rivet_off=0.0,
    ),
    3: dict(
        lug_in=17.6, lug_n=16, duty=0.62,
        rings=((16.0, 17.6, STEEL_0), (15.0, 16.0, STEEL_1), (14.0, 15.0, STEEL_0), (13.0, 14.0, INK),
               (12.0, 13.0, STEEL_5), (11.0, 12.0, STEEL_4), (7.2, 11.0, STEEL_3), (6.2, 7.2, STEEL_1),
               (4.4, 6.2, STEEL_2), (3.4, 4.4, STEEL_5), (0.0, 3.4, STEEL_4)),
        amber=(1.0, 2.0, 2.8),
        bolts=8, bolt_r=9.1, bolt_phase=22.5,
        valve_deg=-45.0, valve_r=12.5,
        rivets=4, rivet_off=3.75,
    ),
}


def ring_color(rings, d):
    for r_in, r_out, col in rings:
        if r_in < d <= r_out:
            return col
    return STEEL_3


def wheel_side_large(t, rng, k):
    sp = WHEEL_SPEC[k]
    n = 16 * k
    c = (n - 1) / 2.0                            # centre entre deux pixels : les pixels sont centrés sur les entiers
    radius = n / 2.0

    def dist(x, y):
        return math.hypot(x - c, y - c)

    # Silhouette, contour (pixels ayant un voisin hors du disque) et seconde rangée (arête éclairée des crampons)
    inside = set((x, y) for y in range(n) for x in range(n) if dist(x, y) <= radius)
    edge = set(p for p in inside if any((p[0] + dx, p[1] + dy) not in inside for dx, dy in NB4))
    second = set(p for p in inside if p not in edge
                 and any((p[0] + dx, p[1] + dy) in edge for dx, dy in NB4))

    # Crampons : lug_n secteurs, un crampon centré sur chaque multiple de 360/lug_n degrés (axes et diagonales
    # compris : lug_n est multiple de 8). `duty` = part du secteur occupée par le crampon.
    sector = 2.0 * math.pi / sp["lug_n"]
    half_duty = sp["duty"] / 2.0

    def in_lug(x, y):
        a, b = abs(x - c), abs(y - c)
        if a < b:
            a, b = b, a                          # repli dans l'octant : symétrie D4 garantie
        s = math.atan2(b, a) / sector
        return abs(s - round(s)) <= half_duty

    lugs = set(p for p in inside if p not in edge and dist(*p) > sp["lug_in"] and in_lug(*p))

    for (x, y) in inside:
        d = dist(x, y)
        if (x, y) in edge:
            col = GROOVE
        elif d > sp["lug_in"]:
            if (x, y) in lugs:
                col = RUBBER_HI if (x, y) in second else RUBBER
            elif any((x + dx, y + dy) in lugs for dx, dy in NB4):
                col = GROOVE                     # la rainure est cernée d'encre le long de chaque crampon
            else:
                col = RUBBER_LO                  # fond de rainure
        else:
            col = ring_color(sp["rings"], d)
        t.set(x, y, col)

    # Noyau ambre du moyeu : clair au centre, sombre au bord (ombrage radial)
    core, mid, outer = sp["amber"]
    for (x, y) in inside:
        d = dist(x, y)
        if d <= core:
            t.set(x, y, AMBER_L)
        elif d <= mid:
            t.set(x, y, AMBER)
        elif d <= outer:
            t.set(x, y, AMBER_D)

    # Boulons de jante 2x2 sur la face S3. Coin haut-gauche = floor(position) : le bloc 2x2 est alors centré
    # au demi-pixel le plus proche, et les miroirs gauche/droite et haut/bas restent exacts.
    for i in range(sp["bolts"]):
        ang = math.radians(sp["bolt_phase"] + 360.0 * i / sp["bolts"])
        gt.bolt(t, int(math.floor(c + sp["bolt_r"] * math.cos(ang))),
                int(math.floor(c + sp["bolt_r"] * math.sin(ang))), STEEL_6, STEEL_4, INK)

    # Rivets du voile (3x3 seulement) : un pixel clair sur chaque diagonale
    if sp["rivets"]:
        for sx in (-1, 1):
            for sy in (-1, 1):
                t.set(int(math.floor(c + sx * sp["rivet_off"] + 0.5)),
                      int(math.floor(c + sy * sp["rivet_off"] + 0.5)), STEEL_5)

    # Valve ambre sur la lèvre : seul élément asymétrique, il rend la rotation lisible (entre deux boulons)
    ang = math.radians(sp["valve_deg"])
    gt.bolt(t, int(math.floor(c + sp["valve_r"] * math.cos(ang))),
            int(math.floor(c + sp["valve_r"] * math.sin(ang))), AMBER_L, AMBER, AMBER_D)


# --------------------------------------------------------------------------------------
# Construction de toutes les textures
# --------------------------------------------------------------------------------------
def build_textures():
    """Retourne un dict ordonné nom -> PIL.Image (RGBA)."""
    out = {}
    # Carter : trois faces, puis paliers dérivés par les fonctions mêmes de gen_textures (treillis = construction_frame)
    frame, _ = draw(16, gt.construction_frame, "construction_frame")
    for name, fn in (("wheel_suspension_side", suspension_side),
                     ("wheel_suspension_mount", suspension_mount),
                     ("wheel_suspension_top", suspension_top)):
        t, im = draw(16, fn, name)
        out[name] = im
        out[name + "_partial"] = gt.stage_partial(t, frame, name).image()
        out[name + "_damaged"] = gt.stage_damaged(t, name).image()
    # Roue et jambe (pièces animées : pas de paliers, comme piston_tube)
    out["wheel_tread"] = draw(16, wheel_tread, "wheel_tread")[1]
    out["wheel_side_1x1"] = draw(16, wheel_side_1x1, "wheel_side_1x1")[1]
    out["wheel_side_2x2"] = draw(32, partial(wheel_side_large, k=2), "wheel_side_2x2")[1]
    out["wheel_side_3x3"] = draw(48, partial(wheel_side_large, k=3), "wheel_side_3x3")[1]
    out["wheel_strut"] = draw(16, suspension_strut, "wheel_strut")[1]
    return out


def validate(images):
    """Garde-fous : tailles, alpha strictement 0/255, carter opaque, disques transparents hors du cercle."""
    sizes = {"wheel_side_2x2": 32, "wheel_side_3x3": 48}
    for name, im in images.items():
        size = sizes.get(name, 16)
        if im.size != (size, size):
            raise SystemExit(f"{name} : taille {im.size}, attendu {size}x{size}")
        alphas = set(im.getpixel((x, y))[3] for y in range(size) for x in range(size))
        if not alphas <= {0, 255}:
            raise SystemExit(f"{name} : alpha intermédiaire {sorted(alphas)} (le rendu sera en cutout)")
        # Le carter et sa version endommagée sont opaques ; le palier _partial laisse voir le treillis (ajouré).
        if (name in HOUSING or name.endswith("_damaged")) and alphas != {255}:
            raise SystemExit(f"{name} : le carter doit être opaque")
        if name.startswith("wheel_side"):
            for x, y in ((0, 0), (size - 1, 0), (0, size - 1), (size - 1, size - 1)):
                if im.getpixel((x, y))[3] != 0:
                    raise SystemExit(f"{name} : coin ({x}, {y}) non transparent")
            if im.getpixel((size // 2, size // 2))[3] != 255:
                raise SystemExit(f"{name} : centre transparent")
        if name == "wheel_tread" and alphas != {255}:
            raise SystemExit("wheel_tread : doit être opaque")


# --------------------------------------------------------------------------------------
# Planche de contact (x8, plus proche voisin, fond gris moyen)
# --------------------------------------------------------------------------------------
def build_preview(images, path):
    bg = (118, 118, 118, 255)
    text = (16, 18, 25, 255)
    font = ImageFont.load_default()
    pad, gap, title_h, label_h = 16, 16, 22, 40

    def big(im, s=8):
        return im.resize((im.width * s, im.height * s), Image.Resampling.NEAREST)

    def tread_window(x0, x1):
        """Fenêtre u de la bande de roulement, répétée deux fois en hauteur : vérifie le raccord."""
        src = images["wheel_tread"].crop((x0, 0, x1, 16))
        tile = Image.new("RGBA", (x1 - x0, 32), (0, 0, 0, 0))
        tile.paste(src, (0, 0))
        tile.paste(src, (0, 16))
        return big(tile)

    small = ("wheel_suspension_side", "wheel_suspension_mount", "wheel_suspension_top", "wheel_side_1x1",
             "wheel_side_2x2", "wheel_side_3x3", "wheel_strut", "wheel_tread")
    rows = [
        ("Carter : side, mount, top (base, _partial, _damaged), x8",
         [(n + s, big(images[n + s])) for n in HOUSING for s in ("", "_partial", "_damaged")]),
        ("Roues : flancs 1x1, 2x2, 3x3, jambe, bande de roulement, x8",
         [(n, big(images[n])) for n in ("wheel_side_1x1", "wheel_side_2x2", "wheel_side_3x3",
                                        "wheel_strut", "wheel_tread")]),
        ("Bande de roulement : fenetres u de 8, 12 et 16 px, deux repetitions, x8",
         [("tread_8px", tread_window(4, 12)), ("tread_12px", tread_window(2, 14)),
          ("tread_16px", tread_window(0, 16))]),
        ("Taille reelle x2 (lecture a distance)", [(n, big(images[n], 2)) for n in small]),
    ]

    meas = ImageDraw.Draw(Image.new("RGBA", (1, 1)))
    laid = []
    for title, items in rows:
        cells = []
        for label, im in items:
            lines = gt.wrap_label(meas, label.replace("wheel_", ""), font, max(im.width, 90))[:3]
            w = max([im.width] + [int(meas.textlength(line, font=font)) for line in lines])
            cells.append((lines, im, w))
        laid.append((title, cells))

    width = max(sum(w for _, _, w in cells) + gap * (len(cells) - 1) for _, cells in laid) + 2 * pad
    height = pad + sum(title_h + max(im.height for _, im, _ in cells) + label_h + pad for _, cells in laid)
    canvas = Image.new("RGBA", (width, height), bg)
    draw_ = ImageDraw.Draw(canvas)
    y = pad
    for title, cells in laid:
        draw_.text((pad, y + 4), title, fill=text, font=font)
        y += title_h
        x = pad
        for lines, im, w in cells:
            canvas.alpha_composite(im, (x + (w - im.width) // 2, y))
            for i, line in enumerate(lines):
                lw = int(draw_.textlength(line, font=font))
                draw_.text((x + (w - lw) // 2, y + im.height + 4 + i * 12), line, fill=text, font=font)
            x += w + gap
        y += max(im.height for _, im, _ in cells) + label_h + pad
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    canvas.convert("RGB").save(path)


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(description="Textures des roues de véhicules terrestres (SpaceCraft).")
    ap.add_argument("out_dir", nargs="?", default=DEFAULT_OUT,
                    help="dossier où écrire les PNG (créé si besoin ; défaut : textures/block du mod)")
    ap.add_argument("--preview", default=None,
                    help="chemin de la planche x8 (défaut : docs/wheel_textures_preview.png)")
    args = ap.parse_args()

    images = build_textures()
    validate(images)
    os.makedirs(args.out_dir, exist_ok=True)
    for name, im in images.items():
        im.save(os.path.join(args.out_dir, name + ".png"))
        print(f"  {name}.png  {im.width}x{im.height}")
    preview = args.preview or DEFAULT_PREVIEW
    build_preview(images, preview)
    print(f"{len(images)} textures ecrites dans {args.out_dir}")
    print(f"Planche : {preview}")


if __name__ == "__main__":
    main()
