#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures de la refonte Blockbench des blocs hors propulseurs (docs/REFONTE_BLOCS_PLAN.md, lot A) : matières communes « se_* » et
peintres des blocs. Même niveau de patine et d'usure que les propulseurs (tools/thruster_art.py) : mêmes
palettes, mêmes aides (tools/art_common.py), textures de 32 × 32 texels (deux texels par pixel de modèle ; les uv restent en unités
de modèle 0..16) avec leurs paliers _partial et _damaged.

Matières communes (emplacements implicites « se_* » des blocs multi-cases, comme machine_panel & co) :
  se_plate   tôle gris clair SE patinée (palette LI), couture en croix au milieu, vis ; uv projetées, raccordable
  se_dark    anthracite (palette ANTH), même dessin ; fonds, cadres, creux
  se_chrome  métal brossé en rangées (stries de tour), anneau gravé tous les 8 px de modèle ; pièces fonctionnelles
  se_copper  cuivre métallique en tubes (reflet spéculaire, patine brun-rouge, vert-de-gris dans les creux), collier ; énergie
  se_hazard  hachures ambre / anthracite en biais (période 8 texels), peinture écaillée ; ports, danger
  se_grate   caillebotis : barres sur fond de vide, traverses tous les 4 px de modèle
  se_vent    persiennes dans un cadre anthracite, vis aux coins (à poser sur une face de 16 × 16 px)
  se_port    manchon de port 6 × 6 px (zone « face », 0..6) : cadre ambre biseauté, bouche 4 × 4 anthracite ;
             « collar_side » (0, 6, 6, 10) et « collar_side_v » (6, 0, 10, 6) : le collier vu de côté (lèvre ambre, chrome, anthracite)
Les matières se_* et les textures des blocs ne sont écrasées qu'avec --force : sans lui, un fichier existant est sauté (les
matières sont régénérées seulement si on les demande explicitement avec « materials --force »).
Les matières communes machine_panel, machine_panel_port, machine_frame et machine_parts (16 × 16, hydrogènes validés et siège pilote)
ne sont jamais touchées par ce script.

Blocs : l'assembleur est peint ici (rôles console, arm, rack, bench ; zones de BLOCK_ZONES["assembler"]) ; tous les autres le sont dans le
module de leur famille (FAMILIES : tools/art_<famille>.py, BLOCK_ZONES et BLOCK_ROLES de chacun). La cabine passager (art_pilotage) ne
peint que sa livrée et son siège : verrière et coque sont celles du cockpit. Les paliers des pièces rondes, que les dérivés standards ratent,
sont repris par art_retouches.corriger_paliers juste après l'écriture ; les écrans (art_ecrans) peignent eux-mêmes
leurs trois paliers. Un bloc n'écrase jamais une texture existante, sauf avec --force.
Les peintres des douze premiers blocs refaits, sauf l'assembleur, ont laissé la place à ceux des familles « pilotage » et « énergie » le
2026-12-24 ; leurs textures, orphelines, restent dans le mod.

Usage    : python -I -X utf8 tools/block_art.py textures [materials|bloc ...] [--force] [--out DOSSIER]
           sans cible : les matières, puis tous les blocs ; --force écrase les PNG existants (sinon ils sont sautés) ; --out : ailleurs que
           dans les textures du mod (comparaison, essai).
Dépend.  : Python 3.12, Pillow.
"""
import math
import os
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)   # avec « python -I », le dossier du script n'est pas dans sys.path
from art_common import *   # noqa: E402,F401,F403
import art_armes   # noqa: E402
import art_ecrans   # noqa: E402
import art_energie   # noqa: E402
import art_gaz   # noqa: E402
import art_logique   # noqa: E402
import art_meca   # noqa: E402
import art_pilotage   # noqa: E402
import art_propulsion   # noqa: E402
import art_retouches   # noqa: E402
import art_transport   # noqa: E402
import art_vie   # noqa: E402

NS = "block_art"           # espace de noms des graines : ne change pas les textures des propulseurs ("thruster_art")
MATERIAL_PREFIX = "se"

TEXTURE_BLOCKS = ("assembler",)
# Familles de blocs peintes dans leur propre module (BLOCK_ZONES et BLOCK_ROLES de chacun, repris ici) : un fichier par famille.
FAMILIES = (art_transport, art_gaz, art_vie, art_armes, art_meca, art_logique, art_pilotage, art_energie, art_propulsion,
            art_ecrans)
TEXTURE_BLOCKS += tuple(block for family in FAMILIES for block in family.BLOCK_ROLES)


def rng(name):
    return rng_for(name, NS)


# --------------------------------------------------------------------------------------
# Matières communes
# --------------------------------------------------------------------------------------
FULL = {("mat", "full"): (0.0, 0.0, 16.0, 16.0)}
PORT_ZONES = {("port", "face"): (0.0, 0.0, 6.0, 6.0), ("port", "collar_side"): (0.0, 6.0, 6.0, 10.0),
              ("port", "collar_side_v"): (6.0, 0.0, 10.0, 6.0)}


def seam_tile(name, base, dark, light, seam_d, seam_l, screw_d, screw_l, grime=3, scuffs=4, strength=1.0):
    """Tôle en uv projetées : marbrure, couture en croix au milieu de la case (jamais sur les bords, GUIDE §5.2), vis aux coins et
    de part et d'autre du centre, patine légère (crasse diffuse, éraflures claires et sombres : pas de rouille)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, base, dark, light, 0.12)
    for i in range(N):
        t.blend(15, i, seam_d, 0.8)
        t.blend(16, i, seam_l, 0.3)
        t.blend(i, 15, seam_d, 0.8)
        t.blend(i, 16, seam_l, 0.3)
    for x, y in ((12, 12), (19, 12), (12, 19), (19, 19), (4, 3), (27, 28), (3, 27), (28, 4)):
        t.set(x, y, screw_d)
        t.blend(x + 1, y + 1, screw_l, 0.35)
    li_patina(t, r, grime=grime, scuffs=scuffs, strength=strength)
    return t


def tex_plate(name):
    """Tôle gris clair SE : le fond des caisses (palette LI)."""
    return seam_tile(name, LI_L, LI, LI_W, LI_SEAM, WHITE, shade(LI_D, 0.7), WHITE)


def tex_dark(name):
    """Anthracite : cadres, creux et fonds, même dessin que la tôle claire."""
    return seam_tile(name, ANTH, ANTH_D, ANTH_L, ANTH_DD, ANTH_L, ANTH_L, ANTH_DD, strength=0.8)


def tex_chrome(name):
    """Chrome brossé en rangées : reflet clair au tiers de chaque tronçon de 16 texels, anneau gravé (rangée sombre puis rangée claire)
    à la jonction, usure légère."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, CHR, CHR_D, CHR_L, 0.06)
    z = LiZone(t, "mat", "full", FULL)

    def row(j):
        m = j % 16
        if m == 15:
            return shade(CHR, 0.62)
        if m == 0:
            return mix(CHR, WHITE, 0.5)
        return ramp(((1, CHR), (4, CHR_W), (8, CHR_L), (13, CHR), (14, CHR_D)), m)
    li_brushed_rows(z, r, row, wide=False)
    li_patina(t, r, grime=2, scuffs=5, strength=0.8)
    return t


VERDIGRIS, VERDIGRIS_D = (104, 160, 132), (62, 112, 96)


def tex_copper(name):
    """Cuivre métallique de la famille des conduites des propulseurs (CU_*) : trois tubes de hauteurs inégales (11, 9 et 12 texels),
    chacun ombré comme un cylindre (bords sombres, reflet spéculaire clair en bande au tiers haut, retour de lumière chaude en bas),
    joint sombre entre les tubes, collier boulonné en travers, patine brun-rouge et un peu de vert-de-gris dans les creux."""
    r = rng(name)
    t = Tex()
    profile = ((0.0, CU_DD), (0.12, CU_D), (0.30, CU), (0.40, CU_L), (0.47, (252, 204, 150)), (0.56, CU_L), (0.74, CU),
               (0.90, CU_D), (1.0, CU_DD))
    y, joints = 0, []
    for h in (11, 9, 12):
        for j in range(h):
            row = 1.0 + r.uniform(-0.04, 0.04)
            c = ramp(profile, (j + 0.5) / h)
            for x in range(N):
                t.set(x, y + j, shade(c, row + r.uniform(-0.03, 0.03)))
        joints.append(y + h - 1)
        y += h
    for jy in joints:                                           # creux entre les tubes : sombre, un peu de vert-de-gris
        for x in range(N):
            t.blend(x, jy, CU_DD, 0.45)
            if r.random() < 0.18:
                t.blend(x, jy, VERDIGRIS_D, 0.5)
            if r.random() < 0.08:
                t.blend(x, (jy + 1) % N, VERDIGRIS, 0.35)
    for x0 in (14, 15):                                         # collier : bande plus sombre avec reflet, boulons
        for yy in range(N):
            t.blend(x0, yy, CU_DD if x0 == 14 else CU_L, 0.5 if x0 == 14 else 0.3)
    for yy in (5, 17, 26):
        t.set(15, yy, CU_L)
        t.set(16, yy + 1, CU_DD)
    for _ in range(4):
        blotch(t, r, r.uniform(0, N), r.uniform(0, N), r.uniform(2, 3.5), r.choice((RUST, RUST_D)), r.uniform(0.2, 0.35))
    for _ in range(3):
        blotch(t, r, r.uniform(0, N), r.uniform(0, N), r.uniform(3, 5), GRIME, 0.12)
    for _ in range(2):
        blotch(t, r, r.uniform(0, N), r.choice(joints), r.uniform(1.2, 2), VERDIGRIS, 0.3)
    li_patina(t, r, grime=0, scuffs=3, strength=0.8)
    return t


def tex_hazard(name):
    """Hachures ambre / anthracite en biais (bandes de 4 texels, période 8), arête claire et ombre sur chaque bande ambre, peinture
    écaillée (métal gris dessous) et crasse."""
    r = rng(name)
    t = Tex()
    for y in range(N):
        for x in range(N):
            k = (x + y) % 8
            if k < 4:
                c = AMBER_L if k == 0 else (AMBER_D if k == 3 else AMBER)
                if r.random() < 0.12:
                    c = mix(c, AMBER_D, 0.3)
            else:
                c = ANTH_DD if r.random() > 0.1 else ANTH_D
            t.set(x, y, c)
    for _ in range(12):                                         # écailles : le métal paraît
        x, y = r.randrange(N), r.randrange(N)
        for i in range(r.randint(1, 3)):
            if (x + i + y) % 8 < 4:
                t.set((x + i) % N, y, mix(CHR_D, CHR, r.random()))
    for _ in range(4):
        blotch(t, r, r.uniform(0, N), r.uniform(0, N), r.uniform(2.5, 5), GRIME, r.uniform(0.2, 0.35))
    for _ in range(2):
        streak(t, r, r.randrange(N), r.randrange(N), r.randint(4, 8), GRIME, 0.3)
    return t


def tex_grate(name):
    """Caillebotis : fond de vide, barres de 2 texels tous les 4 (arête claire sur le dessus), traverses de 2 texels tous les 8, patine."""
    r = rng(name)
    t = Tex()
    for y in range(N):
        for x in range(N):
            bar, cross = y % 4 < 2, x % 8 < 2
            if bar and cross:
                c = GRATE_L
            elif bar:
                c = GRATE_L if y % 4 == 0 else GRATE
            elif cross:
                c = GRATE if x % 8 == 0 else GRATE_D
            else:
                c = mix(GRATE_VOID, GRATE_D, 0.25) if y % 4 == 2 else GRATE_VOID
            t.set(x, y, li_grain(r, c, 0.04))
    for _ in range(4):
        blotch(t, r, r.uniform(0, N), r.uniform(0, N), r.uniform(2, 4), GRIME, 0.25)
    for _ in range(3):
        x, y = r.randrange(N), r.randrange(N)
        for i in range(r.randint(2, 4)):
            t.blend((x + i) % N, y, WHITE, 0.2)
    return t


def tex_vent(name):
    """Persiennes : cadre anthracite biseauté (2 texels), lames de 4 texels (arête claire, corps, ombre, jour sombre), vis aux coins."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.08)
    slats = (ANTH_L, ANTH, ANTH_DD, INK)
    for y in range(3, N - 3):
        c = slats[(y - 3) % 4]
        for x in range(3, N - 3):
            t.set(x, y, li_grain(r, c, 0.04))
    for i in range(N):
        t.blend(i, 0, ANTH_L, 0.8)
        t.blend(0, i, ANTH_L, 0.7)
        t.blend(i, 1, ANTH_L, 0.35)
        t.blend(1, i, ANTH_L, 0.3)
        t.blend(i, N - 1, ANTH_DD, 0.85)
        t.blend(N - 1, i, ANTH_DD, 0.8)
        t.blend(i, N - 2, ANTH_DD, 0.45)
        t.blend(N - 2, i, ANTH_DD, 0.4)
    for x, y in ((1, 1), (N - 3, 1), (1, N - 3), (N - 3, N - 3)):
        t.set(x, y, CHR_D)
        t.set(x + 1, y + 1, ANTH_DD)
    li_patina(t, r, grime=2, scuffs=3, strength=0.8)
    return t


def tex_port(name):
    """Manchon de port 6 × 6 px de modèle (12 × 12 texels) : cadre ambre de 2 texels biseauté (clair en haut et à gauche, sombre en bas
    et à droite), bouche 4 × 4 px (8 × 8 texels) en encre avec une ombre portée, lèvre anthracite ; collier vu de côté (lèvre ambre,
    chrome, chrome sombre, anthracite) en deux orientations ; le reste de la texture est de l'anthracite."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.1)
    f = LiZone(t, "port", "face", PORT_ZONES)

    def face(i, j):
        edge = min(i, j, f.w - 1 - i, f.h - 1 - j)
        if edge >= 2:                                          # bouche
            if edge == 2:
                return ANTH_D
            return BLACK if i <= 3 or j <= 3 else INK
        if i >= f.w - 2 or j >= f.h - 2:
            return AMBER_D
        if i < 2 or j < 2:
            return AMBER_L
        return AMBER
    f.fill(lambda i, j: li_grain(r, face(i, j), 0.02))
    rows = (AMBER, AMBER, CHR_L, CHR_L, CHR_D, CHR_D, ANTH, ANTH_DD)
    LiZone(t, "port", "collar_side", PORT_ZONES).fill(lambda i, j: li_grain(r, rows[min(j, 7)], 0.02))
    LiZone(t, "port", "collar_side_v", PORT_ZONES).fill(lambda i, j: li_grain(r, rows[min(i, 7)], 0.02))
    for _ in range(5):                                         # éraflures du cadre
        x, y = r.randrange(12), r.randrange(12)
        t.blend(x, y, CHR_L, 0.3)
    li_patina(t, r, grime=1, scuffs=2, strength=0.6)
    return t


MATERIALS = {"plate": tex_plate, "dark": tex_dark, "chrome": tex_chrome, "copper": tex_copper, "hazard": tex_hazard,
             "grate": tex_grate, "vent": tex_vent, "port": tex_port}


# --------------------------------------------------------------------------------------
# Peintres des blocs (squelettes)
# --------------------------------------------------------------------------------------
# Zones uv (unités de modèle, u0, v0, u1, v1) de l'atlas de chaque rôle, par bloc : remplies par le pilote d'après le .bbmodel
# (clé (rôle, zone), comme LARGE_ION_ZONES) ; LiZone(t, rôle, zone, BLOCK_ZONES[bloc]) donne les texels d'une zone.
BLOCK_ZONES = {block: {} for block in TEXTURE_BLOCKS}
for family in FAMILIES:
    BLOCK_ZONES.update(family.BLOCK_ZONES)


def bat_screw(z, i, j):
    """Vis de 1 px (2 × 2 texels) : tête chrome éclairée en haut à gauche."""
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        z.set(i + a, j + b, c)


def bat_chips(z, r, cells, p, k=0.5):
    """Éclats de peinture (métal clair) sur des texels d'arête, chacun avec la probabilité {@code p}."""
    for i, j in cells:
        if r.random() < p:
            z.blend(i, j, CHR_L, k)


# Assembleur (tools/maquettes/blockbench/assembler.bbmodel, fiche 01), 1×1×2 = 16 × 16 × 32 px, avant au nord : silhouette et ports
# validés gardés (tête à pupitre, cellule ouverte sous un pont roulant, mur-magasin). Le reste vient des matières se_plate (châssis),
# se_dark (noyaux, creux), se_chrome (rails, plateau tournant, outil), se_copper (bobinage, conduites), se_hazard (rive de l'établi),
# se_grate, se_vent et se_port. Zones en fenêtres à la taille des faces.
BLOCK_ZONES["assembler"] = {
    # console : façade de la tête
    ("console", "screen"): (0.0, 0.0, 5.5, 4.0),        # écran (émission 10) : pièce en cours et barre d'avancement
    ("console", "led"): (6.0, 0.0, 7.0, 1.0),           # voyant maître (émission 15)
    ("console", "led_side"): (6.0, 1.5, 7.0, 2.25),
    ("console", "stop"): (8.0, 0.0, 9.0, 1.0),          # arrêt d'urgence : dessus, flancs
    ("console", "stop_side"): (8.0, 1.5, 9.0, 2.25),
    ("console", "bezel"): (0.0, 5.0, 6.5, 10.5),        # lunette de l'écran 6,5 × 5,5 (écran devant u 0,5..6, v 0,75..4,75)
    ("console", "hatch"): (7.0, 5.0, 10.0, 8.5),        # porte de la trappe de sortie 3 × 3,5
    ("console", "keys"): (0.0, 11.0, 5.5, 13.25),       # clavier (émission 8)
    ("console", "keys_side"): (0.0, 14.0, 5.5, 14.25),
    ("console", "cabinet"): (11.0, 5.0, 14.5, 9.0),     # armoire de commande, côté cellule 3,5 × 4
    # arm : pont et bras ambre
    ("arm", "carriage"): (0.0, 0.0, 4.5, 3.25),         # chariot, quatre flancs
    ("arm", "carriage_top"): (0.0, 4.0, 4.5, 8.5),
    ("arm", "link"): (6.0, 0.0, 12.0, 2.0),             # segments du bras (u le long du bras)
    ("arm", "link_edge"): (6.0, 3.0, 12.0, 5.0),
    ("arm", "joint"): (6.0, 6.0, 8.5, 8.5),             # flasque d'une articulation (moyeu chromé)
    ("arm", "grip"): (10.0, 6.0, 12.0, 7.0),            # poignée de la trappe, embase de l'arrêt d'urgence
    # rack : mur-magasin
    ("rack", "drawer_a"): (0.0, 0.0, 3.5, 2.25),        # façades de tiroirs (étiquette ambre, étiquette bleue)
    ("rack", "drawer_b"): (4.0, 0.0, 7.5, 2.25),
    ("rack", "edge"): (0.0, 3.0, 3.5, 3.75),            # chants des tiroirs
    # bench : plateau de l'établi 11 × 13 (u = x − 2,5, v = z − 14 ; joint des cases à v = 2)
    ("bench", "top"): (0.0, 0.0, 11.0, 13.0),
}


def as_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["assembler"])


def as_console(name):
    """Façade de la tête : écran bleu (vue éclatée de la pièce, barre d'avancement ambre), clavier bleu du kit de survie, porte de
    trappe claire à fente, voyant maître vert, arrêt d'urgence rouge, armoire de commande côté cellule."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    s = as_zone(t, "console", "screen")                 # 11 × 8
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.25 if (i + j) % 4 == 0 else 0.05))
    for i in range(1, 6):                               # pièce en cours : plateau, bobinage hachuré, arbre
        s.set(i, 5, SCREEN_L)
    for j in (3, 4):
        for i in range(1, 6):
            s.set(i, j, AMBER if (i + j) % 2 else AMBER_D)
    s.set(3, 1, SCREEN_G)
    s.set(3, 2, SCREEN_G)
    for j, n in ((1, 3), (3, 2), (5, 3)):               # liste de production, une ligne sur deux
        for i in range(7, 7 + n):
            s.set(i, j, SCREEN_L if j != 1 else SCREEN_G)
    for i in range(1, 10):                              # avancement
        s.set(i, 7, AMBER_L if i < 6 else SCREEN)
    led = as_zone(t, "console", "led")
    led.fill(lambda i, j: mix(LED_G, WHITE, 0.45) if (i, j) == (0, 0) else (LED_G if i + j < 2 else shade(LED_G, 0.85)))
    as_zone(t, "console", "led_side").fill(lambda i, j: LED_G_D)
    st = as_zone(t, "console", "stop")
    st.fill(lambda i, j: RED_L if i + j < 1 else RED)
    as_zone(t, "console", "stop_side").fill(lambda i, j: RED if j == 0 else RED_D)
    b = as_zone(t, "console", "bezel")                  # 13 × 11
    b.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    b.hline(0, ANTH_L, 0.8)
    b.vline(0, ANTH_L, 0.4)
    b.hline(-1, ANTH_DD, 0.7)
    b.vline(-1, ANTH_DD, 0.5)
    for i, c in ((8, LED_Y), (10, LED_G)):
        b.set(i, 10, c)
    h = as_zone(t, "console", "hatch")                  # 6 × 7
    li_plate(h, r, LI)
    h.rect(1, 1, 4, 2, ANTH_DD, 1.0)
    h.hline(2, LI_D, 0.6, 1, 4)
    h.set(1, 5, LI_SEAM)
    h.set(4, 5, LI_SEAM)
    k = as_zone(t, "console", "keys")                   # 11 × 5
    k.fill(lambda i, j: ION_D if j in (0, 4) or i in (0, 10) else (ION_L if (i + j) % 2 else ION))
    k.rect(3, 3, 7, 3, ION_W, 0.7)
    as_zone(t, "console", "keys_side").fill(lambda i, j: ANTH_DD)
    c = as_zone(t, "console", "cabinet")                # 7 × 8
    li_plate(c, r, LI)
    c.rect(1, 1, 5, 3, ANTH_D, 1.0)
    for i, col in ((1, LED_G), (3, LED_Y), (5, LED_R)):
        c.set(i, 2, col)
    c.hline(5, LI_SEAM, 0.6, 1, 5)
    c.set(5, 6, CHR_D)
    return t


def as_amber(z, r, chips=0.14):
    z.fill(lambda i, j: li_grain(r, AMBER, 0.05))
    z.hline(0, AMBER_L, 0.75)
    z.hline(-1, AMBER_D, 0.7)
    z.vline(-1, AMBER_D, 0.35)
    bat_chips(z, r, [(i, j) for i in range(z.w) for j in range(z.h) if i in (0, z.w - 1) or j in (0, z.h - 1)], chips, 0.5)


def as_arm(name):
    """Pont et bras : peinture ambre écaillée aux arêtes, hachures sur le bas du chariot, articulations anthracite à moyeu chromé."""
    r = rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    ca = as_zone(t, "arm", "carriage")                  # 9 × 6,5
    as_amber(ca, r)
    for j in (4, 5):
        for i in range(ca.w):
            if (i + j) % 4 < 2:
                ca.set(i, j, HAZ_K)
    bat_screw(ca, 1, 1)
    bat_screw(ca, ca.w - 3, 1)
    ct = as_zone(t, "arm", "carriage_top")
    as_amber(ct, r)
    ln = as_zone(t, "arm", "link")                      # 12 × 4
    as_amber(ln, r)
    ln.rect(3, 1, 8, 2, AMBER_D, 0.55)                  # évidement du longeron
    ln.hline(1, AMBER_D, 0.5, 3, 8)
    le = as_zone(t, "arm", "link_edge")
    as_amber(le, r, 0.1)
    jo = as_zone(t, "arm", "joint")                     # 5 × 5
    jo.fill(lambda i, j: li_grain(r, ANTH if 0 < i < 4 and 0 < j < 4 else ANTH_D, 0.05))
    jo.rect(1, 1, 3, 3, CHR, 1.0)
    jo.set(1, 1, CHR_W)
    jo.set(2, 2, ANTH_DD)
    jo.set(3, 3, CHR_D)
    as_amber(as_zone(t, "arm", "grip"), r, 0.05)
    return t


def as_rack(name):
    """Mur-magasin : tiroirs gris clair à poignée chromée et porte-étiquette (ambre ou bleu)."""
    r = rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    for zone, tag in (("drawer_a", AMBER), ("drawer_b", ION)):   # 7 × 4,5
        z = as_zone(t, "rack", zone)
        z.fill(lambda i, j: li_grain(r, LI_D, 0.04))
        z.hline(0, LI_L, 0.8)
        z.vline(0, LI_L, 0.4)
        z.vline(-1, LI_SEAM, 0.7)
        z.hline(-1, LI_SEAM, 0.8)
        z.rect(2, 1, 4, 1, tag, 1.0)
        z.rect(2, 3, 4, 3, CHR_DD, 1.0)
        z.rect(2, 2, 4, 2, CHR_W, 0.9)
    e = as_zone(t, "rack", "edge")
    e.fill(lambda i, j: li_grain(r, LI if j == 0 else LI_SEAM, 0.04))
    return t


def as_bench(name):
    """Plateau de l'établi : acier usiné, deux rainures en T, graduations, auréole de soudure sous le plateau tournant. Rien ne marque
    la rangée du joint des cases (v = 2)."""
    r = rng(name)
    t = Tex(AL_D)
    z = as_zone(t, "bench", "top")                      # 22 × 26
    z.fill(lambda i, j: li_grain(r, mix(AL_D, AL, 0.35), 0.05))
    for i in (4, 17):
        z.vline(i, ANTH_DD, 1.0, 1, 24)
        z.vline(i + 1, AL_L, 0.5, 1, 24)
    z.hline(-1, AL_DD, 0.7)
    z.vline(0, AL_L, 0.6)
    z.vline(-1, AL_DD, 0.6)
    for j in range(2, 25, 3):
        z.set(1, j, AL_DD)
        z.set(20, j, AL_DD)
    for i in range(z.w):                                # chaleur autour du plateau (centre x = 8, z = 19)
        for j in range(z.h):
            d = math.hypot(i + 0.5 - 11, j + 0.5 - 10)
            if 6.5 < d < 9.0 and i not in (4, 17):
                z.blend(i, j, RUST_D, 0.28 * (9.0 - d) / 2.5)
    li_patina(t, r, grime=2, scuffs=4, strength=0.5)
    return t


def roles_assembler():
    """Assembleur 1×1×2 (zones de BLOCK_ZONES["assembler"]). Rôles : « console » (écran, clavier, trappe, voyant, arrêt d'urgence,
    armoire), « arm » (chariot et bras ambre), « rack » (tiroirs du mur-magasin), « bench » (plateau de l'établi). Aucun nom repris
    des textures en service (assembler_head, assembler_cell)."""
    return {"console": as_console, "arm": as_arm, "rack": as_rack, "bench": as_bench}


SCREEN_D, SCREEN, SCREEN_L, SCREEN_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)   # écran (gen_textures)


BLOCK_ROLES = {"assembler": roles_assembler}
for family in FAMILIES:
    BLOCK_ROLES.update(family.BLOCK_ROLES)


def texture_set(block):
    """Rôles {nom de rôle : fonction(nom de fichier) -> Tex} d'un bloc, ou des matières communes (« materials »)."""
    if block == "materials":
        return dict(MATERIALS)
    if block in BLOCK_ROLES:
        return BLOCK_ROLES[block]()
    raise SystemExit("cible inconnue : %s (materials, %s)" % (block, ", ".join(TEXTURE_BLOCKS)))


def write_textures(block, force=False, out_dir=None):
    """Écrit les textures d'une cible dans {@code out_dir} (défaut : celles du mod), paliers des pièces rondes repris compris."""
    if block in art_ecrans.BLOCS:       # paliers peints par le module, jamais les dérivés standards de write_set
        done = not force and os.path.exists(os.path.join(out_dir or TEXTURES, block + "_cadre.png"))
        print("%s : %s" % (block, "existe déjà, sauté (--force pour l'écraser)" if done
                           else "%d textures écrites" % art_ecrans.ecrire(out_dir or TEXTURES, (block,))))
        return
    prefix = MATERIAL_PREFIX if block == "materials" else block
    count, sizes = write_set(prefix, texture_set(block), NS, out_dir=out_dir, overwrite=force)
    if count:
        art_retouches.corriger_paliers(block, out_dir or TEXTURES)
    print("%s : %d textures écrites (%s texels de côté)%s" % (block, count, " et ".join(str(n) for n in sorted(sizes)),
                                                              " dans " + out_dir if out_dir else ""))


def main(argv):
    if not argv or argv[0] != "textures":
        raise SystemExit(__doc__)
    args, out_dir = [], None
    it = iter(argv[1:])
    for a in it:
        if a == "--out":
            out_dir = next(it, None)
            if not out_dir:
                raise SystemExit("--out : dossier attendu")
        else:
            args.append(a)
    force = "--force" in args
    for target in [a for a in args if a != "--force"] or ["materials"] + list(TEXTURE_BLOCKS):
        write_textures(target, force, out_dir)


if __name__ == "__main__":
    main(sys.argv[1:])
