#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures de la refonte Blockbench des blocs hors propulseurs (docs/REFONTE_BLOCS_PLAN.md, lot A) : matières communes « se_* » et
squelettes des peintres des douze blocs. Même niveau de patine et d'usure que les propulseurs (tools/thruster_art.py) : mêmes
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

Blocs : TEXTURE_BLOCKS liste les douze blocs refaits ou nouveaux. Le kit de survie est peint (rôles paint, drum, screen, sign ; livrées A et B de
KIT_LIVERIES, zones de BLOCK_ZONES["survival_kit"]), la batterie aussi (rôles casing, flank, gauge, lid ; zones de
BLOCK_ZONES["battery"] ; fichiers battery_<rôle>, qui ne reprennent aucun nom des anciennes textures battery_cells, _front, _side,
_top ; pas de rôle « frame » ni « panel » : ce sont les emplacements communs implicites machine_frame et machine_panel), et la
batterie avancée (rôles casing, flank, gauge, lid, spine ; zones de BLOCK_ZONES["advanced_battery"] ; fichiers
advanced_battery_<rôle>, qui remplacent les anciennes advanced_battery_cells, _front, _side, _top), et le petit réacteur (rôles casing,
vessel, uranium, console ; zones de BLOCK_ZONES["small_reactor"] ; fichiers small_reactor_<rôle>, qui remplacent les
anciennes small_reactor_core, _front, _front_idle, _side, _top), le gros réacteur (rôles cradle, sphere, uranium, console ; zones de
BLOCK_ZONES["large_reactor"] ; remplace les anciennes large_reactor_front, _front_idle, _side, _top), la raffinerie (rôles vessel,
casing, hearth, console ; zones de BLOCK_ZONES["refinery"] ; remplace les anciennes refinery_tank, _furnace, _parts) et le cockpit (rôles canopy, mass, seat, console ;
zones de BLOCK_ZONES["cockpit"] ; vitrage translucide ; remplace les anciennes cockpit_back, _front, _side, _top), ainsi que le
trieur de convoyeurs, bloc nouveau (rôles casing, bay, ports ; zones de BLOCK_ZONES["conveyor_sorter"] ; cage gris clair à bandes de
sens verte et ambre, fond de baie en grille de filtre à peigne ambre, chevrons polis, manchon de sortie vert ; aucune ancienne
texture), la commande à distance, bloc nouveau (rôles casing, console, dish ; zones de BLOCK_ZONES["remote_control"] ; caisson gris
clair bas, baie à écran de liaison et barres de signal, parabole chromée sur étriers ambre) et la caméra, bloc nouveau (rôles
housing, optics ; zones de BLOCK_ZONES["camera"] ; fût gris clair à casquette, bague chromée crantée, lentille bleu nuit à reflets,
télémètre, rotule ambre), et la cabine passager, bloc nouveau (rôles seat, console, dans les zones du cockpit, dont elle partage
le vitrage et la tôle ; capitonnage bleu, liseré bleu, écran sans instruments, pictogramme de passager). Le peintre de
l'assembleur n'est encore qu'un squelette documenté (aucun rôle) que le pilote Blockbench complète au fil de la modélisation du bloc
(table de zones uv de BLOCK_ZONES, une fonction par rôle). Un bloc n'écrase jamais une texture existante, sauf avec --force (les anciennes textures 16 × 16 restaient en
service jusqu'à l'installation ; celles des sept blocs installés, devenues orphelines, sont supprimées).

Usage    : python -I -X utf8 tools/block_art.py textures [materials|bloc ...] [--force]
           sans cible : les matières, puis les douze blocs ; --force écrase les PNG existants (sinon ils sont sautés).
           python -I -X utf8 tools/block_art.py textures survival_kit --livree A --out DOSSIER [--force]
           autre livrée du kit, hors du dépôt seulement (la B, choisie par le joueur, va par défaut dans les textures du mod).
Dépend.  : Python 3.12, Pillow.
"""
import math
import os
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)   # avec « python -I », le dossier du script n'est pas dans sys.path
from art_common import *   # noqa: E402,F401,F403

NS = "block_art"           # espace de noms des graines : ne change pas les textures des propulseurs ("thruster_art")
MATERIAL_PREFIX = "se"

TEXTURE_BLOCKS = ("survival_kit", "battery", "advanced_battery", "small_reactor", "large_reactor", "assembler", "refinery", "cockpit",
                  "passenger_cabin", "conveyor_sorter", "remote_control", "camera")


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
# Livrées du kit de survie : la même modélisation, seule la palette des panneaux peints change (plan, §3 « Kit beige »). Seuls les
# panneaux (tambours, montants, colonne, embase) prennent la livrée ; tuyaux, boulons, creux, manchons et écran viennent des se_*.
# « flange » : tranche des jantes (bord des disques de tambour) ; « ring » : bague peinte autour du moyeu (sous le manchon de port).
KIT_LIVERIES = {
    "A": {"w": SAND_W, "l": SAND_L, "base": SAND, "d": SAND_D, "dd": SAND_DD,        # beige, fidèle à l'image (option)
          "flange": SAND_D, "ring": AMBER},
    "B": {"w": LI_W, "l": LI_L, "base": LI, "d": LI_D, "dd": LI_SEAM,                # gris SE, accents ambre (tranches, bague)
          "flange": AMBER, "ring": AMBER},
}
KIT_DEFAULT_LIVERY = "B"   # choisie par le joueur, seule commitée dans src/main/resources (la A : --livree A --out DOSSIER, hors dépôt)

# Zones uv (unités de modèle, u0, v0, u1, v1) de l'atlas de chaque rôle, par bloc : remplies par le pilote d'après le .bbmodel
# (clé (rôle, zone), comme LARGE_ION_ZONES) ; LiZone(t, rôle, zone, BLOCK_ZONES[bloc]) donne les texels d'une zone.
BLOCK_ZONES = {block: {} for block in TEXTURE_BLOCKS}

# Kit de survie (tools/maquettes/blockbench/survival_kit.bbmodel). « paint » est en uv projetées (toute la tuile). Tambours : couronnes
# fermées de 16 facettes (8 boîtes) dont les faces de bout se superposent. Disque extérieur (zone « flank ») : bandes radiales unies
# en travers, ne variant qu'avec la distance au moyeu ; deux boîtes voisines y seraient en désaccord d'au plus un texel aux bords des
# bandes (la coordonnée le long d'une boîte n'est le rayon que sur son axe), d'où les boîtes impaires allongées de 0,01 px vers
# l'extérieur (deux plans : deux boîtes d'un même plan ne se recouvrent qu'à moins de 3,3 px du moyeu, sombre ou sous le manchon).
# Faces de bout tournées vers les gorges (zone « groove ») : unies, donc coplanaires sans scintillement. Les deux zones sont posées en
# rotation 90 dans la moitié droite, que le palier partiel de survival_kit_drum garde entière (quadrants 1 et 3), et aucune brûlure
# du palier endommagé n'y tombe (test_block_art).
KIT_FLANK_R = 6.2841       # rayon des jantes (px de modèle) : centre de la zone « flank » en v
BLOCK_ZONES["survival_kit"] = {
    ("drum", "rim"): (0.0, 0.0, 1.5, 2.5),                 # facette de jante (0,5, 1 ou 1,01 px de large × 2,5 px)
    ("drum", "core"): (1.0, 3.0, 4.0, 5.25),               # facette du fût en creux, entre les jantes (3 × 2,25 px)
    ("drum", "groove"): (11.0, 0.0, 13.5, 2 * KIT_FLANK_R),  # faces de bout des jantes dans les gorges : tranche unie
    ("drum", "flank"): (13.5, 0.0, 16.0, 2 * KIT_FLANK_R),  # disques extérieurs, unis en travers, bandes selon |v − R|
    ("screen", "display"): (0.0, 0.0, 4.0, 2.5),           # écran 4 × 2,5 px (émission 10)
    ("screen", "keys"): (0.0, 3.0, 3.0, 4.0),              # dessus du clavier 3 × 1 px (émission 8)
    ("screen", "key_edge"): (0.0, 4.5, 3.0, 4.75),         # chant avant du clavier
    ("screen", "key_side"): (3.0, 4.5, 4.0, 4.75),         # chants latéraux du clavier
    ("sign", "plate"): (0.0, 0.0, 5.0, 2.0),               # plaque 5 × 2 px : croix rouge seule, pseudo-lettrage
}
KIT_CREAM, KIT_CREAM_D, KIT_LETTER = (222, 214, 192), (178, 170, 150), (62, 58, 52)


def kit_paint(lv):
    """Panneaux peints en livrée (uv projetées) : tôle marbrée, couture en croix au milieu de la case et vis (comme se_plate), éclats
    de peinture qui laissent voir le métal (plus nombreux sur le pourtour de la tuile, c'est-à-dire les arêtes des pièces qui
    touchent les bords de case : embase, socle), crasse plus forte vers le bas des faces latérales (v haut = y bas)."""
    def paint(name):
        t = seam_tile(name, lv["base"], lv["d"], lv["l"], lv["dd"], lv["w"], shade(lv["dd"], 0.8), lv["w"], grime=3, scuffs=5)
        r = rng(name + "/usure")
        for _ in range(9):                                     # éclats : métal clair, ombre du bord de peinture dessous
            x, y = r.randrange(N), r.randrange(N)
            t.blend(x, y, CHR_L, 0.75)
            if r.random() < 0.5:
                t.blend(x + 1, y, CHR, 0.55)
            t.blend(x, y + 1, lv["dd"], 0.35)
        for i in range(N):                                     # pourtour usé
            for x, y in ((i, 0), (i, N - 1), (0, i), (N - 1, i)):
                if r.random() < 0.28:
                    t.blend(x, y, CHR_L, 0.45)
        for y in range(N - 7, N):                              # crasse au pied des faces
            k = 0.035 * (y - (N - 8))
            for x in range(N):
                t.blend(x, y, GRIME, k * r.uniform(0.6, 1.0))
        return t
    return paint


def kit_drum(lv):
    """Tambours : facettes des jantes claires (arêtes de facette usées vers le métal : la couronne montre ses 16 arêtes), fût en
    creux sombre et encrassé, disques extérieurs unis en travers en bandes radiales (moyeu sombre sous le manchon, bague ambre peinte,
    disque en livrée, tranche « flange »), faces de bout des gorges unies en « flange ». Texels hors zones : teinte du disque."""
    def drum(name):
        r = rng(name)
        t = Tex(lv["base"])
        zones = BLOCK_ZONES["survival_kit"]
        rim = AtZone(t, "drum", "rim", zones)
        edge = mix(lv["w"], CHR_L, 0.45)

        def rim_px(i, j):
            if j == 0 or j == rim.h - 1:                       # arêtes entre facettes, symétriques (faces nord et sud inversées)
                return li_grain(r, edge, 0.03)
            return li_grain(r, lv["l"] if j != rim.h // 2 else mix(lv["l"], lv["w"], 0.4), 0.03)
        rim.fill(rim_px)
        core = AtZone(t, "drum", "core", zones)
        dirt = mix(lv["d"], GRIME, 0.35)

        def core_px(i, j):
            c = mix(lv["dd"], dirt, 0.5)
            if j == 0 or j == core.h - 1:                      # fond du creux, contre les jantes
                c = mix(c, GRIME, 0.3)
            return li_grain(r, c, 0.05)
        core.fill(core_px)
        for _ in range(3):
            core.blend(r.randrange(core.w), r.randrange(core.h), GRIME, 0.5)
        flank = AtZone(t, "drum", "flank", zones)
        centre = int(2 * KIT_FLANK_R)                          # rangée du moyeu (12) : bandes symétriques au texel près, sinon
        bands = {8: mix(lv["ring"], AMBER_D, 0.45), 9: lv["ring"], 10: lv["base"], 11: lv["base"], 12: lv["flange"]}

        def band(j):                                           # deux boîtes voisines verraient une bague de rayon différent
            k = min(abs(j - centre), 12)                       # rangées de 0,5 px : k ≈ 2 × distance au moyeu
            return bands.get(k, mix(ANTH, lv["dd"], 0.3))      # k ≤ 7 : moyeu sombre, sous le manchon et autour de ses coins
        flank.fill(lambda i, j: band(j))
        AtZone(t, "drum", "groove", zones).fill(lambda i, j: lv["flange"])   # sans grain : les faces superposées restent identiques
        return t
    return drum


def kit_screen(name):
    """Écran holo bleu (émission 10) : fond ION sombre à lignes de balayage, deux anneaux lumineux côte à côte à cœur blanc (les deux
    hologrammes ronds de l'image), filet clair en haut ; clavier bleu (émission 8) à touches en quinconce ; chants sombres. Teintes
    retenues (aucun blanc pur hors des deux cœurs) pour que l'émission ne bave pas."""
    r = rng(name)
    t = Tex(ION_D)
    zones = BLOCK_ZONES["survival_kit"]
    d = AtZone(t, "screen", "display", zones)
    ring = {(0, 0): ION, (1, 0): ION_L, (2, 0): ION, (0, 1): ION_L, (1, 1): ION_W, (2, 1): ION_L, (0, 2): ION, (1, 2): ION_L, (2, 2): ION}

    def disp(i, j):
        c = mix(ION_D, ION, 0.35) if j % 2 == 0 else ION_D
        if j == 0:
            c = mix(ION, ION_L, 0.3)
        for ox in (0, d.w - 3):
            if ox <= i < ox + 3 and 1 <= j < 4:
                c = ring[(i - ox, j - 1)]
        if 3 <= i <= 4 and j == 2:                             # trait entre les deux anneaux
            c = mix(ION_D, ION_L, 0.45)
        return li_grain(r, c, 0.02)
    d.fill(disp)
    k = AtZone(t, "screen", "keys", zones)
    k.fill(lambda i, j: li_grain(r, ION_L if (i + j) % 2 == 0 else mix(ION, ION_D, 0.5), 0.02))
    for zone in ("key_edge", "key_side"):
        AtZone(t, "screen", zone, zones).fill(lambda i, j: mix(ION_D, INK, 0.3))
    return t


def kit_sign(name):
    """Plaque crème : croix rouge seule (4 × 4 texels, branches de 2, ombre en bas à droite), pseudo-lettrage de part et d'autre
    (« SURVIVAL KIT » illisible à 16 px : deux lignes d'encre moyenne, la seconde plus courte, qui se lisent comme du texte et non
    comme des trous), arête claire en haut, sombre en bas, patine légère."""
    r = rng(name)
    t = Tex(KIT_CREAM)
    p = AtZone(t, "sign", "plate", BLOCK_ZONES["survival_kit"])
    p.fill(lambda i, j: li_grain(r, KIT_CREAM, 0.03))
    p.hline(0, WHITE, 0.35)
    p.hline(p.h - 1, KIT_CREAM_D, 0.6)
    ink, ink_l = mix(KIT_LETTER, KIT_CREAM, 0.2), mix(KIT_LETTER, KIT_CREAM, 0.5)
    letters = {(0, 1): ink, (1, 1): ink_l, (2, 1): ink, (0, 2): ink_l, (1, 2): ink_l,      # à gauche de la croix
               (7, 1): ink, (8, 1): ink_l, (9, 1): ink, (7, 2): ink_l, (8, 2): ink_l}      # à droite
    for (i, j), c in letters.items():
        p.set(i, j, li_grain(r, c, 0.04))
    cx = p.w // 2 - 1                                          # croix centrée : colonnes cx, cx + 1 ; rangées 1 et 2
    for j in range(p.h):
        for i in (cx, cx + 1):
            p.set(i, j, AT_RED)
    for i in range(cx - 1, cx + 3):
        for j in (1, 2):
            p.set(i, j, AT_RED)
    for i, j in ((cx + 1, p.h - 1), (cx + 2, 2)):
        p.set(i, j, AT_RED_D)
    for _ in range(2):                                         # taches de crasse hors de la croix (qui reste nette)
        i = r.randrange(p.w - 4)
        p.blend(i if i < cx - 1 else i + 4, r.randrange(p.h), LI_GRIME, 0.3)
    return t


def roles_survival_kit(livery=KIT_DEFAULT_LIVERY):
    """Kit de survie 1×1×1, livrée B (gris SE, accents ambre, celle du dépôt) ou A (beige), KIT_LIVERIES : même modèle, seule la
    palette de « paint » et « drum » change (mêmes graines). Rôles : « paint » (contreforts, colonne, embase, chapeau ; uv projetées), « drum » (jantes,
    fût, disques), « screen » (écran holo, émission 10 ; clavier, émission 8), « sign » (plaque à croix rouge seule). Le reste vient
    des matières communes telles quelles : se_chrome (tuyaux, bouteilles, boulons, poignées), se_dark (creux, lunette, berceaux,
    bouches, tablette), se_port (manchons), se_vent (dos de la colonne), se_grate (couronne)."""
    lv = KIT_LIVERIES[livery]
    return {"paint": kit_paint(lv), "drum": kit_drum(lv), "screen": kit_screen, "sign": kit_sign}


# Batterie (tools/maquettes/blockbench/battery.bbmodel, dessus plat). Flancs : u écran = 16 − h sur les quatre faces (u = 0 à gauche
# du spectateur), v = 0 en haut. « lid » : u = x − 2, v = z − 2 (avant, au nord, en haut de la zone). Toutes les petites zones (moins
# de 8 px) tiennent dans un quadrant (le palier partiel ne les coupe pas).
BLOCK_ZONES["battery"] = {
    # casing : coins renforcés 3 × 3 (2 px de haut), montants 1,5 × 1,5, lisses 1 × 2 ; gris clair
    ("casing", "cap"): (0.0, 0.0, 3.0, 3.0),             # dessus des coins hauts, dessous des coins bas (au ras de l'enveloppe)
    ("casing", "inner_cap"): (3.5, 0.0, 6.5, 3.0),       # dessus des coins bas, dessous des coins hauts (dans la gorge)
    ("casing", "side"): (0.0, 3.5, 3.0, 5.5),            # faces extérieures des coins (3 × 2)
    ("casing", "inner"): (3.5, 3.5, 6.5, 5.5),           # faces intérieures des coins (3 × 2)
    ("casing", "post_in"): (12.5, 0.0, 14.0, 12.0),      # montants : joues dans la gorge 1,5 × 12
    ("casing", "post_out"): (14.5, 0.0, 16.0, 12.0),     # montants : faces extérieures (arêtes verticales du cube) 1,5 × 12
    ("casing", "rail_cap"): (0.0, 10.0, 10.0, 12.0),     # lisses : dessus (le haut du bloc pour les hautes) et dessous, 10 × 2
    ("casing", "rail_in"): (0.0, 12.5, 10.0, 13.5),      # lisses basses : face arrière 10 × 1 (vue de dessous)
    ("casing", "rail_out"): (0.0, 14.0, 10.0, 15.0),     # lisses : face extérieure 10 × 1
    # flank : grand panneau de flanc 12 × 13 (troué par la fenêtre de jauge : colonnes 6..17, rangées 4..21) et ses chants
    ("flank", "face"): (0.0, 0.0, 12.0, 13.0),
    ("flank", "edge_v"): (12.5, 0.0, 13.5, 13.0),       # chants latéraux 1 × 13, dans la gorge
    ("flank", "edge_h"): (0.0, 13.5, 12.0, 14.5),       # chants haut et bas 12 × 1 (fenêtres contiguës)
    # gauge : vitre 6 × 9 (segments éteints peints ; visible en colonnes 1..10, rangées 1..16 sous le sertissage), sertissage
    # aluminium à lèvre de 0,5 px, segments allumés (émission 10)
    ("gauge", "glass"): (0.0, 0.0, 6.0, 9.0),
    ("gauge", "bez_v_front"): (6.5, 0.0, 7.0, 9.0),     # montants du sertissage : face 0,5 × 9
    ("gauge", "bez_v_out"): (7.5, 0.0, 8.5, 9.0),       # flanc extérieur 1 × 9 (lèvre de 0,5 px au-dessus du panneau)
    ("gauge", "bez_v_in"): (9.0, 0.0, 10.0, 9.0),       # paroi de la fenêtre 1 × 9
    ("gauge", "bez_end"): (10.5, 0.0, 11.0, 1.0),       # bouts des montants 0,5 × 1
    ("gauge", "bez_h_front"): (10.5, 1.5, 15.5, 2.0),   # traverses : face 5 × 0,5
    ("gauge", "bez_h_out"): (10.5, 2.5, 15.5, 3.5),     # lèvre 5 × 1
    ("gauge", "bez_h_in"): (10.5, 4.0, 15.5, 5.0),      # paroi 5 × 1
    ("gauge", "lit"): (0.0, 10.0, 4.0, 12.0),           # segment allumé 4 × 2
    ("gauge", "lit_cap"): (0.0, 12.5, 4.0, 13.5),       # dessus et dessous 4 × 1
    ("gauge", "lit_side"): (4.5, 10.0, 5.5, 12.0),      # flancs 1 × 2
    # lid : couvercle plat 12 × 12 (cinq morceaux autour des alvéoles 4 × 4 de 0,5 px de fond : + en x 3..7, − en x 9..13, z 6..10)
    ("lid", "lid"): (0.0, 0.0, 12.0, 12.0),
    ("lid", "well"): (0.0, 12.5, 10.0, 14.5),           # parois des alvéoles 10 × 2 (seul le haut, 0,5 px, dépasse de la bague)
    ("lid", "ring_pos"): (12.0, 0.0, 16.0, 4.0),        # bague isolante + au fond de l'alvéole (4 × 4, plot au centre)
    ("lid", "ring_neg"): (12.0, 4.0, 16.0, 8.0),        # bague isolante −
    ("lid", "post_top"): (12.0, 9.0, 14.0, 11.0),       # plot cuivre 2 × 2, au ras du dessus
    ("lid", "post_side"): (12.0, 11.5, 14.0, 12.0),     # flancs du plot 2 × 0,5 (dans l'alvéole)
}
BAT_GLASS, BAT_GLASS_L = (30, 36, 42), (44, 52, 60)
BAT_SEG_OFF, BAT_SEG_OFF_D = (42, 66, 52), (30, 44, 36)
BAT_LIT_L, BAT_LIT_EDGE = (164, 244, 178), (96, 200, 116)
BAT_SEGMENTS = ((2, 6), (7, 11), (12, 16))   # rangées des trois segments sur la vitre (colonnes 2..9) : charge 3, 2, 1 de haut en bas
BAT_WELLS = ((2, 9), (14, 21))               # colonnes des alvéoles + et − dans la zone « lid » (rangées 8..15)
BAT_WELL_ROWS = (8, 15)
BAT_BRIDGE = (10, 13)                        # colonnes du morceau entre les bornes (bandeau de danger)


def bat_screw(z, i, j):
    """Vis de 1 px (2 × 2 texels) : tête chrome éclairée en haut à gauche."""
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        z.set(i + a, j + b, c)


def bat_tint(z, color, k):
    """Teinte une zone vers {@code color} en gardant le marbré du fond."""
    z.fill(lambda i, j: mix(z.get(i, j), color, k))


def bat_chips(z, r, cells, p, k=0.5):
    """Éclats de peinture (métal clair) sur des texels d'arête, chacun avec la probabilité {@code p}."""
    for i, j in cells:
        if r.random() < p:
            z.blend(i, j, CHR_L, k)


def bat_casing(name):
    """Cadre gris clair : coins à chapeau biseauté (clair au nord-ouest, même sens sur les quatre coins) et vis au centre, montants
    à chants éclairés et éclats le long des arêtes verticales du cube, lisses à bords longs éclairés, joues à l'ombre dans la gorge ;
    crasse légère au pied des montants."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    zones = BLOCK_ZONES["battery"]

    def zone(n):
        return AtZone(t, "casing", n, zones)
    bat_tint(zone("inner_cap"), LI_D, 0.45)
    bat_tint(zone("post_in"), LI_D, 0.6)
    bat_tint(zone("rail_in"), LI_D, 0.7)
    post = zone("post_out")
    post.fill(lambda i, j: post.get(i, j) if i == 1 else mix(post.get(i, j), LI_L, 0.5))
    for j in range(post.h - 5, post.h):
        post.hline(j, GRIME, 0.03 * (j - post.h + 6))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    cap = zone("cap")
    cap.hline(0, LI_W, 0.55)
    cap.vline(0, LI_W, 0.45)
    cap.hline(-1, LI_D, 0.5)
    cap.vline(-1, LI_D, 0.4)
    bat_screw(cap, 2, 2)
    side = zone("side")
    side.hline(0, LI_W, 0.5)
    side.hline(-1, LI_D, 0.35)
    bat_chips(side, r, [(i, j) for i in (0, side.w - 1) for j in range(side.h)], 0.35)
    zone("inner").hline(0, LI_L, 0.4)
    bat_chips(post, r, [(i, j) for i in (0, post.w - 1) for j in range(post.h)], 0.16, 0.55)
    rc = zone("rail_cap")
    rc.hline(0, LI_L, 0.5)
    rc.hline(-1, LI_L, 0.5)
    bat_chips(rc, r, [(i, j) for i in range(rc.w) for j in (0, rc.h - 1)], 0.1)
    ro = zone("rail_out")
    ro.hline(0, LI_W, 0.5)
    bat_chips(ro, r, [(i, 0) for i in range(ro.w)], 0.12)
    return t


def bat_flank(name):
    """Grand panneau de flanc gris clair SE : arête haute et gauche éclairées, bas et droite plus sombres, ombre de la lèvre du
    sertissage sous et à droite de la fenêtre, quatre vis d'angle, petite grille de trois fentes dans chaque bande latérale, voyants
    de mode peints au-dessus de la fenêtre (vert auto, jaune recharge, bleu décharge ; statiques, D7), crasse légère vers le bas ;
    chants anthracite dans la gorge."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.06)
    zones = BLOCK_ZONES["battery"]
    for zn in ("edge_v", "edge_h"):
        e = AtZone(t, "flank", zn, zones)
        e.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    f = AtZone(t, "flank", "face", zones)            # 24 × 26 texels
    for j in range(f.h - 8, f.h):                    # crasse au pied du panneau
        for i in range(f.w):
            f.blend(i, j, GRIME, 0.022 * (j - f.h + 9) * r.uniform(0.6, 1.0))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    f.hline(0, LI_W, 0.6)
    f.vline(0, LI_W, 0.5)
    f.hline(-1, LI_D, 0.35)
    f.vline(-1, LI_D, 0.3)
    f.hline(22, LI_D, 0.3, 6, 18)                    # ombre de la lèvre du sertissage (colonnes 6..17, rangées 4..21)
    f.vline(18, LI_D, 0.25, 5, 22)
    bat_chips(f, r, [(i, j) for i in range(f.w) for j in (0, f.h - 1)] + [(i, j) for i in (0, f.w - 1) for j in range(f.h)], 0.06)
    for i, j in ((2, 3), (20, 3), (2, 21), (20, 21)):
        bat_screw(f, i, j)
    for j in (10, 12, 14):                           # fentes : jour sombre, arête claire dessous
        for i in list(range(2, 5)) + list(range(19, 22)):
            f.set(i, j, LI_D)
            f.set(i, j + 1, LI_W)
    for i in range(7, 17):                           # boîtier des voyants, rangées 1 et 2
        for j in (1, 2):
            f.set(i, j, ANTH_D)
    for i0, c in ((8, LED_G), (11, LED_Y), (14, LED_B)):
        for (a, b), k in (((0, 0), mix(c, WHITE, 0.35)), ((1, 0), c), ((0, 1), c), ((1, 1), shade(c, 0.8))):
            f.set(i0 + a, 1 + b, k)
    return t


def bat_gauge(name):
    """Jauge : vitre sombre (plus claire en haut) où les trois segments éteints sont peints en vert très sombre cerné, sertissage
    d'aluminium brossé (faces avant claires, parois de la fenêtre à l'ombre), segments allumés verts à reflet doux (émission 10)."""
    r = rng(name)
    t = Tex(AL)
    zones = BLOCK_ZONES["battery"]
    for zn, base in (("bez_v_front", AL_L), ("bez_h_front", AL_W), ("bez_v_out", AL), ("bez_h_out", AL), ("bez_v_in", AL_D),
                     ("bez_h_in", AL_D), ("bez_end", AL)):
        li_brushed_rows(AtZone(t, "gauge", zn, zones), r, lambda j, b=base: b)
    li_patina(t, r, grime=1, scuffs=2, strength=0.5)
    g = AtZone(t, "gauge", "glass", zones)           # 12 × 18 texels
    g.fill(lambda i, j: li_grain(r, mix(BAT_GLASS_L, BAT_GLASS, min(1.0, j / 6.0)), 0.04))
    for j0, j1 in BAT_SEGMENTS:
        for j in range(j0, j1):
            for i in range(2, 10):
                edge = j in (j0, j1 - 1) or i in (2, 9)
                g.set(i, j, li_grain(r, BAT_SEG_OFF_D if edge else BAT_SEG_OFF, 0.04))
    lit = AtZone(t, "gauge", "lit", zones)           # 8 × 4 texels
    lit.fill(lambda i, j: li_grain(r, BAT_LIT_L if j == 1 and 0 < i < lit.w - 1 else LED_G, 0.02))
    for zn in ("lit_cap", "lit_side"):
        AtZone(t, "gauge", zn, zones).fill(lambda i, j: li_grain(r, BAT_LIT_EDGE, 0.02))
    return t


def bat_lid(name):
    """Couvercle plat gris clair, propre : joint sombre sur tout son pourtour (contre les lisses et les coins), lèvre claire au bord
    des alvéoles, bandeau de danger peint sur le morceau entre les bornes, repères de polarité devant les alvéoles (+ rouge, −
    anthracite) ; parois d'alvéole anthracite, bague isolante rouge (+) ou anthracite (−) ombrée contre la paroi, plot cuivre poli."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.05)
    zones = BLOCK_ZONES["battery"]
    lid = AtZone(t, "lid", "lid", zones)             # 24 × 24 texels : i = 2 (x − 2), j = 2 (z − 2)
    li_patina(t, r, grime=2, scuffs=2, strength=0.5)

    def well(i, j):
        return any(a <= i <= b for a, b in BAT_WELLS) and BAT_WELL_ROWS[0] <= j <= BAT_WELL_ROWS[1]

    def solid(i, j):
        if not (0 <= i < lid.w and 0 <= j < lid.h):
            return False
        corner = (i < 2 or i >= lid.w - 2) and (j < 2 or j >= lid.h - 2)
        return not corner and not well(i, j)
    for j in range(lid.h):
        for i in range(lid.w):
            if not solid(i, j):
                continue
            around = ((i - 1, j), (i + 1, j), (i, j - 1), (i, j + 1))
            if any(not solid(a, b) and not well(a, b) for a, b in around):
                lid.blend(i, j, LI_SEAM, 0.75)
            elif any(well(a, b) for a, b in around) and not BAT_BRIDGE[0] <= i <= BAT_BRIDGE[1]:
                lid.blend(i, j, LI_W, 0.55)
    for j in range(BAT_WELL_ROWS[0], BAT_WELL_ROWS[1] + 1):
        for i in range(BAT_BRIDGE[0], BAT_BRIDGE[1] + 1):
            lid.set(i, j, li_grain(r, HAZ_K if ((i + j) // 2) % 2 else HAZ_Y, 0.03))
    for _ in range(2):                               # écailles du bandeau
        lid.blend(r.randint(*BAT_BRIDGE), r.randint(*BAT_WELL_ROWS), LI_L, 0.5)
    for i, j in ((5, 3), (6, 3), (7, 3), (6, 2), (6, 4)):
        lid.set(i, j, AT_RED)
    for i in (16, 17, 18):
        lid.set(i, 3, ANTH)
    w = AtZone(t, "lid", "well", zones)              # 20 × 4 texels : lèvre (seule visible), puis caché sous la bague
    rows = (mix(ANTH, ANTH_L, 0.5), ANTH_D, ANTH_DD, ANTH_DD)
    w.fill(lambda i, j: li_grain(r, rows[j], 0.04))
    for zn, base, dark, light in (("ring_pos", AT_RED, AT_RED_D, RED_L), ("ring_neg", ANTH, ANTH_DD, ANTH_L)):
        z = AtZone(t, "lid", zn, zones)              # 8 × 8 texels : couronne de 2 texels autour du plot (centre caché)

        def ring(i, j, z=z, base=base, dark=dark):
            e = min(i, j, z.w - 1 - i, z.h - 1 - j)
            return li_grain(r, mix(base, dark, 0.45) if e == 0 else (base if e == 1 else dark), 0.03)
        z.fill(ring)
        for i, j in ((1, 1), (2, 1), (1, 2)):
            z.blend(i, j, light, 0.35)
    cu_w = mix(CU_L, WHITE, 0.4)
    top = ((CU_L, CU_L, CU_L, CU), (CU_L, cu_w, CU, CU_D), (CU_L, CU, CU, CU_D), (CU, CU_D, CU_D, CU_DD))
    AtZone(t, "lid", "post_top", zones).fill(lambda i, j: top[j][i])
    AtZone(t, "lid", "post_side", zones).fill(lambda i, j: li_grain(r, mix(CU_L, CU, 0.3) if j == 0 else CU_D, 0.03))
    return t


def roles_battery():
    """Batterie 1×1×1, dessus plat (zones de BLOCK_ZONES["battery"]). Rôles : « casing » (coins, montants, lisses), « flank » (grand
    panneau de flanc, vis, grille, voyants de mode peints), « gauge » (vitre et segments éteints, sertissage aluminium, segments
    allumés en émission 10), « lid » (couvercle, alvéoles, bagues isolantes, plots cuivre). Le reste vient des matières communes :
    se_dark (noyau, fond des gorges), se_vent (dessous)."""
    return {"casing": bat_casing, "flank": bat_flank, "gauge": bat_gauge, "lid": bat_lid}


# Batterie avancée (tools/maquettes/blockbench/advanced_battery.bbmodel), 2×2×2 = 32 px, dessus plat. Flancs : s = position écran
# depuis le bord gauche du flanc (s = 32 − h sur les quatre faces), y ; les morceaux sont coupés aux plans de joint (x, y, z = 16) et
# prennent des fenêtres contiguës ou en miroir (uv inversées) : aucun raccord visible. « lid » : u = x − 3, v = z − 3 (quart nord-ouest,
# les trois autres en miroir). Toutes les petites zones (moins de 8 px) tiennent dans un quadrant (le palier partiel ne les coupe pas).
BLOCK_ZONES["advanced_battery"] = {
    # casing : coins renforcés 5 × 5 × 4, montants 3 × 3, lisses 3 × 3 ; gris clair, comme la batterie
    ("casing", "cap"): (0.0, 0.0, 5.0, 5.0),            # dessus des coins hauts, dessous des coins bas (au ras de l'enveloppe)
    ("casing", "inner_cap"): (0.0, 8.0, 5.0, 13.0),     # dessous des coins hauts, dessus des coins bas (dans la gorge)
    ("casing", "side"): (8.0, 0.0, 13.0, 4.0),          # faces extérieures des coins (5 × 4)
    ("casing", "inner"): (8.0, 4.0, 13.0, 8.0),         # faces intérieures des coins (5 × 4)
    ("casing", "post_out"): (5.0, 0.0, 8.0, 12.0),      # montants : faces extérieures 3 × 12 (deux morceaux par montant)
    ("casing", "post_in"): (13.0, 0.0, 16.0, 12.0),     # montants : joues dans la gorge ; lisses basses : face arrière (vue de dessous)
    ("casing", "rail_out"): (5.0, 13.0, 16.0, 16.0),    # lisses : face extérieure 11 × 3
    # flank : panneau 25 × 25 du flanc (s et y 3,5..28,5), en retrait de 2 px, troué par les jauges (s 5..11 et 21..27) et la
    # colonne (s 14..18) entre y = 8 et 24 : bandeaux haut et bas sur toute la largeur, quatre bandes entre eux
    ("flank", "band_high"): (0.0, 0.0, 12.5, 4.5),      # bandeau haut (y 24..28,5), moitié gauche ; la droite en miroir (plaque centrée)
    ("flank", "band_low_l"): (0.0, 5.0, 12.5, 9.5),     # bandeau bas (y 3,5..8), moitié gauche : plaque signalétique
    ("flank", "band_low_r"): (0.0, 10.0, 12.5, 14.5),   # moitié droite, à la suite (raccord exact au joint) : plaque d'avertissement
    ("flank", "edge"): (0.0, 15.0, 12.5, 16.0),         # chants du panneau dans la gorge (anthracite), 12,5 × 1
    ("flank", "strip_out"): (13.0, 0.0, 14.5, 8.0),     # bandes latérales 1,5 × 8 (s 3,5..5, v = 0 en y = 24 ; droite et bas en miroir)
    ("flank", "strip_in"): (13.0, 8.0, 16.0, 16.0),     # bandes de part et d'autre de la colonne 3 × 8 (u = 0 contre la jauge)
    # gauge : demi-vitre haute (v = 0 en y = 24, la basse en miroir), sertissage aluminium à lèvre de 0,5 px, segments allumés
    # (émission 10), bagues isolantes et plots cuivre des bornes (moitiés nord ; les sud en miroir)
    ("gauge", "glass"): (0.0, 0.0, 6.0, 8.0),
    ("gauge", "bez_v_front"): (6.5, 0.0, 7.0, 8.0),     # montants du sertissage : face 0,5 × 8
    ("gauge", "bez_v_out"): (7.0, 0.0, 8.0, 8.0),       # flanc extérieur 1 × 8 (lèvre de 0,5 px au-dessus du panneau)
    ("gauge", "bez_v_in"): (8.5, 0.0, 9.5, 8.0),        # paroi de la fenêtre 1 × 8
    ("gauge", "bez_end"): (10.5, 0.0, 11.5, 1.0),       # bouts des montants
    ("gauge", "bez_h_front"): (10.5, 1.5, 15.5, 2.0),   # traverses : face 5 × 0,5
    ("gauge", "bez_h_out"): (10.5, 2.5, 15.5, 3.5),     # lèvre 5 × 1
    ("gauge", "bez_h_in"): (10.5, 4.0, 15.5, 5.0),      # paroi 5 × 1
    ("gauge", "lit"): (0.0, 8.5, 4.0, 11.5),            # segment allumé 4 × 3 (le 2, coupé au joint, en fenêtres contiguës)
    ("gauge", "lit_cap"): (0.0, 12.0, 4.0, 13.0),       # dessus et dessous 4 × 1
    ("gauge", "lit_side"): (4.5, 8.5, 5.5, 11.5),       # flancs 1 × 3
    ("gauge", "post_top"): (0.0, 13.5, 4.0, 15.5),      # demi-plot cuivre 4 × 2 (v = 0 au bord nord, 2 au joint)
    ("gauge", "post_side"): (4.0, 13.5, 8.0, 14.5),     # flancs du plot 4 × 1
    ("gauge", "ring_pos"): (8.0, 8.0, 16.0, 12.0),      # demi-bague isolante + (8 × 4, v = 0 au bord nord de l'alvéole)
    ("gauge", "ring_neg"): (8.0, 12.0, 16.0, 16.0),     # demi-bague isolante −
    # lid : couvercle (quart nord-ouest, x et z 3..16) troué par l'alvéole + (x 6..14, z 12..16), parois des alvéoles, dessus des lisses
    ("lid", "lid"): (0.0, 0.0, 13.0, 13.0),
    ("lid", "well"): (0.0, 13.5, 13.0, 15.5),           # parois des alvéoles 13 × 2 (seul le haut, 1 px, dépasse de la bague)
    ("lid", "rail_cap"): (13.0, 0.0, 16.0, 11.0),       # lisses : dessus et dessous 3 × 11 (pourtour du dessus pour les hautes)
    # spine : colonne de commande 4 × 16 en saillie de 1 px (s 14..18, y 8..24), à cheval sur le joint vertical : moitié haute
    # (y 16..24 : voyants de mode, bande bleu ION) et basse (y 8..16 : fentes), fenêtres contiguës en u ; flancs, bouts
    ("spine", "hi"): (0.0, 0.0, 4.0, 8.0),
    ("spine", "lo"): (4.0, 0.0, 8.0, 8.0),
    ("spine", "side"): (8.0, 0.0, 10.0, 8.0),
    ("spine", "end"): (0.0, 8.5, 4.0, 10.5),
    ("spine", "plate"): (10.0, 0.0, 14.0, 8.0),         # pièce à hachures entre les bornes (dessus, x 14..18, z 12..20), sans miroir
}
ADV_GLASS_SEGS = ((3, 9, True), (13, 16, False))   # rangées des segments éteints sur la demi-vitre (colonnes 2..9) : le 3 entier
                                                    # (y 19,5..22,5), le haut du 2 (y 16..17,5 ; bord bas au joint, sans cerne)
ADV_LID_NOTCH = 4                                   # quart du couvercle : coin du bloc en i, j < 4 (x, z < 5)
ADV_LID_WELL = ((6, 21), (18, 25))                  # alvéole + : colonnes et rangées du quart (x 6..14, z 12..16)
ADV_LID_LINE = (4, 14)                              # ligne de sécurité peinte autour des bornes : colonne (x = 5) et rangée (z = 10)


def adv_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["advanced_battery"])


def adv_casing(name):
    """Cadre lourd gris clair (famille de la batterie) : chapeaux de coin biseautés (clair au nord-ouest, même sens sur les huit
    coins) à une seule vis adoucie au centre, faces de coin et montants à arêtes éclairées et éclats, lisses à arête haute claire,
    joues et faces arrière à l'ombre dans la gorge."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    bat_tint(adv_zone(t, "casing", "inner_cap"), LI_D, 0.45)
    bat_tint(adv_zone(t, "casing", "inner"), LI_D, 0.2)
    bat_tint(adv_zone(t, "casing", "post_in"), LI_D, 0.6)
    post = adv_zone(t, "casing", "post_out")            # 6 × 24 texels, uniforme en long (les deux morceaux d'un montant)
    post.fill(lambda i, j: mix(post.get(i, j), LI_L, 0.5) if i in (0, post.w - 1) else post.get(i, j))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    cap = adv_zone(t, "casing", "cap")                  # 10 × 10
    cap.hline(0, LI_W, 0.55)
    cap.vline(0, LI_W, 0.45)
    cap.hline(1, LI_W, 0.2, 1)
    cap.hline(-1, LI_D, 0.5)
    cap.vline(-1, LI_D, 0.4)
    for i, j in ((3, 3), (4, 3), (5, 3), (6, 3), (3, 4), (3, 5), (3, 6), (6, 6)):   # cuvette légère autour de la vis
        cap.blend(i, j, LI_D, 0.18)
    for (a, b), c, k in (((0, 0), CHR_L, 0.55), ((1, 0), CHR, 0.55), ((0, 1), CHR, 0.55), ((1, 1), CHR_D, 0.5)):
        cap.blend(4 + a, 4 + b, c, k)                   # vis adoucie (fondue dans la tôle)
    bat_chips(cap, r, [(i, j) for i in range(cap.w) for j in (0, cap.h - 1)] + [(i, j) for i in (0, cap.w - 1) for j in range(cap.h)],
              0.1, 0.45)
    side = adv_zone(t, "casing", "side")                # 10 × 8
    side.hline(0, LI_W, 0.5)
    side.hline(-1, LI_D, 0.35)
    bat_chips(side, r, [(i, j) for i in (0, side.w - 1) for j in range(side.h)], 0.3)
    adv_zone(t, "casing", "inner").hline(0, LI_L, 0.4)
    bat_chips(post, r, [(i, j) for i in (0, post.w - 1) for j in range(post.h)], 0.07, 0.5)
    ro = adv_zone(t, "casing", "rail_out")              # 22 × 6
    ro.hline(0, LI_W, 0.5)
    ro.hline(-1, LI_D, 0.3)
    bat_chips(ro, r, [(i, 0) for i in range(ro.w)], 0.05)
    return t


def adv_flank(name):
    """Grand panneau de flanc gris clair, en trois registres : bandeau haut à plaque de marquage centrée (anthracite, lignes de
    texte simulées, liseré bleu ION aux bouts), registre des instruments (bandes à petite grille de part et d'autre de la colonne,
    filet d'ombre le long des jauges et de la colonne), bandeau bas à plaque signalétique (logo, deux lignes) sous la jauge gauche
    et plaque d'avertissement (hachures noires et jaunes) sous la jauge droite ; coutures de panneautage au bord des bandeaux, quatre vis d'angle,
    arêtes éclairées, éclats, crasse au pied ; chants anthracite dans la gorge."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.06)
    adv_zone(t, "flank", "edge").fill(lambda i, j: li_grain(r, ANTH, 0.04))
    hi = adv_zone(t, "flank", "band_high")              # 25 × 9 : s 3,5..16, j = 0 en y = 28,5
    lo_l = adv_zone(t, "flank", "band_low_l")           # 25 × 9 : s 3,5..16, j = 0 en y = 8
    lo_r = adv_zone(t, "flank", "band_low_r")           # 25 × 9 : s 16..28,5
    so = adv_zone(t, "flank", "strip_out")              # 3 × 16 : s 3,5..5, j = 0 en y = 24
    si = adv_zone(t, "flank", "strip_in")               # 6 × 16 : s 11..14, i = 0 contre la jauge

    def low(i, j, c, k=1.0):                            # bandeau bas d'un seul tenant : i = 0..49 (s 3,5..28,5)
        (lo_l if i < 25 else lo_r).blend(i % 25, j, c, k)

    for j in range(9):                                  # crasse au pied du panneau
        for i in range(50):
            low(i, j, GRIME, 0.02 * j * r.uniform(0.6, 1.0))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    hi.hline(0, LI_W, 0.6)                              # arêtes : haut et côtés éclairés, bas plus sombre
    hi.vline(0, LI_W, 0.5)
    so.vline(0, LI_W, 0.5)
    lo_l.vline(0, LI_W, 0.5)
    lo_r.vline(-1, LI_W, 0.45)
    for z in (lo_l, lo_r):
        z.hline(-1, LI_D, 0.35)
    hi.hline(7, LI_SEAM, 0.55)                          # coutures de panneautage : bas du bandeau haut, haut du bandeau bas
    hi.hline(8, WHITE, 0.25)
    for i in range(50):
        low(i, 0, LI_SEAM, 0.55)
        low(i, 1, WHITE, 0.22)
    so.vline(-1, LI_D, 0.22)                            # filets d'ombre le long des jauges et de la colonne
    si.vline(0, LI_D, 0.22)
    si.vline(-1, LI_D, 0.26)
    for j in (2, 4, 6):                                 # petites grilles en tête des bandes centrales (en pied par le miroir)
        for i in range(1, 5):
            si.set(i, j, LI_D)
            si.set(i, j + 1, LI_W)
    bat_chips(hi, r, [(i, 0) for i in range(hi.w)] + [(0, j) for j in range(hi.h)], 0.08)
    bat_chips(so, r, [(0, j) for j in range(so.h)], 0.08)
    for z in (lo_l, lo_r):
        bat_chips(z, r, [(i, z.h - 1) for i in range(z.w)], 0.08)
    for _ in range(5):                                  # éclats épars sur les bandeaux
        z = (hi, lo_l, lo_r)[r.randrange(3)]
        z.blend(r.randrange(2, z.w - 2), r.randrange(2, z.h - 2), LI_W, 0.4)
    bat_screw(hi, 2, 2)                                 # vis d'angle (les deux du haut par le miroir)
    bat_screw(lo_l, 2, 5)
    bat_screw(lo_r, 21, 5)
    for i in range(13, 25):                             # plaque de marquage centrée (s 10..22, y 25,5..27,5 ; moitié droite en miroir)
        for j in range(2, 6):
            edge = j == 2 or i == 13
            hi.set(i, j, li_grain(r, ANTH_L if edge else ANTH, 0.03))
    hi.hline(6, LI_D, 0.4, 13, 24)
    for i in (14, 15):
        for j in (3, 4):
            hi.set(i, j, ION if j == 3 else ION_D)
    for i in (17, 18, 19, 21, 22, 23):
        hi.set(i, 3, mix(ANTH, LI_L, 0.55))
    for i in (17, 18, 20, 21):
        hi.set(i, 4, mix(ANTH, LI_L, 0.35))
    for i in range(4, 15):                              # plaque signalétique d'aluminium (s 5,5..11, y 4..7, sous la jauge gauche) :
        for j in range(2, 8):                           # logo carré bleu ION, ligne de titre, ligne de texte
            edge = j in (2, 7) or i in (4, 14)
            low(i, j, li_grain(r, AL_D if edge else AL_L, 0.03))
    low(14, 7, AL_DD, 0.25)                             # ombre au coin
    for (i, j), c in (((6, 3), ION), ((7, 3), ION), ((6, 4), ION_D), ((7, 4), ION_D)):
        low(i, j, c)
    for i in range(9, 13):
        low(i, 3, AL_DD, 0.5)
    for i in range(6, 12):
        low(i, 5, AL_DD, 0.34)
    for a in range(11):                                 # plaque d'avertissement en miroir de la signalétique (s 21..26,5, y 4..7,
        for b in range(6):                              # sous la jauge droite) : hachures en biais de 2 texels, cerne noir
            border = a in (0, 10) or b in (0, 5)
            c = HAZ_K if border or (a + b) % 4 >= 2 else HAZ_Y
            lo_r.set(10 + a, 2 + b, li_grain(r, c, 0.04))
    lo_r.blend(20, 7, LI_L, 0.4)                        # usure au coin
    return t


def adv_gauge(name):
    """Jauges : vitre sombre (plus claire vers le sertissage) où les segments éteints sont peints en vert très sombre cerné,
    sertissage d'aluminium brossé, segments allumés verts à reflet doux (émission 10) ; bornes : bague isolante rouge (+) ou
    anthracite (−) à repère de polarité clair, ombrée contre la paroi et autour du plot, plot cuivre poli à goujon sombre au centre."""
    r = rng(name)
    t = Tex(AL)
    for zn, base in (("bez_v_front", AL_L), ("bez_h_front", AL_W), ("bez_v_out", AL), ("bez_h_out", AL), ("bez_v_in", AL_D),
                     ("bez_h_in", AL_D), ("bez_end", AL)):
        li_brushed_rows(adv_zone(t, "gauge", zn), r, lambda j, b=base: b)
    li_patina(t, r, grime=1, scuffs=2, strength=0.5)
    g = adv_zone(t, "gauge", "glass")                   # 12 × 16 texels
    g.fill(lambda i, j: li_grain(r, mix(BAT_GLASS_L, BAT_GLASS, min(1.0, j / 5.0)), 0.04))
    for j0, j1, closed in ADV_GLASS_SEGS:
        for j in range(j0, j1):
            for i in range(2, 10):
                edge = j == j0 or (closed and j == j1 - 1) or i in (2, 9)
                g.set(i, j, li_grain(r, BAT_SEG_OFF_D if edge else BAT_SEG_OFF, 0.04))
    lit = adv_zone(t, "gauge", "lit")                   # 8 × 6 texels
    lit.fill(lambda i, j: li_grain(r, BAT_LIT_L if j == 1 and 0 < i < lit.w - 1 else LED_G, 0.02))
    for zn in ("lit_cap", "lit_side"):
        adv_zone(t, "gauge", zn).fill(lambda i, j: li_grain(r, BAT_LIT_EDGE, 0.02))
    for zn, base, dark, light, plus in (("ring_pos", AT_RED, AT_RED_D, RED_L, True), ("ring_neg", ANTH, ANTH_DD, ANTH_L, False)):
        z = adv_zone(t, "gauge", zn)                    # 16 × 8 : x 6..14, z 12..16 (le plot couvre i 4..11, j 4..7)

        def ring(i, j, z=z, base=base, dark=dark):
            if min(i, j, z.w - 1 - i) == 0:
                return li_grain(r, mix(base, dark, 0.55), 0.03)
            near_post = 3 <= i <= 12 and j >= 3 and not (4 <= i <= 11 and j >= 4)
            return li_grain(r, mix(base, dark, 0.4) if near_post else base, 0.03)
        z.fill(ring)
        z.blend(1, 1, light, 0.35)
        z.blend(2, 1, light, 0.25)
        mark = mix(base, LI_W, 0.75)                    # repère de polarité devant le plot (et derrière, par le miroir)
        for i in range(6, 10):
            z.set(i, 2, mark)
        if plus:
            for j in (1, 3):
                z.set(7, j, mark)
                z.set(8, j, mark)
    cu_w = mix(CU_L, WHITE, 0.4)

    def post(i, j):                                     # 8 × 4 : j = 0 au bord nord du plot, j = 3 au joint (goujon au centre)
        if j == 0:
            return mix(CU, CU_D, 0.3)
        if j == 3 and 3 <= i <= 4:
            return CU_DD
        return cu_w if (i, j) == (1, 1) else ramp(((0, CU_L), (3.5, CU), (7, CU_D)), i)
    adv_zone(t, "gauge", "post_top").fill(lambda i, j: li_grain(r, post(i, j), 0.02))
    adv_zone(t, "gauge", "post_side").fill(lambda i, j: li_grain(r, mix(CU_L, CU, 0.3) if j == 0 else CU_D, 0.03))
    return t


def adv_lid(name):
    """Couvercle plat gris clair, propre : joint sombre sur tout son pourtour (contre les lisses et les coins), une vis par quart,
    ligne de sécurité jaune en tirets autour des bornes, lèvre claire au bord des alvéoles (la pièce à hachures entre les bornes est
    peinte avec la colonne, zone « plate ») ; parois d'alvéole anthracite ; dessus des lisses dans le gris du cadre, arêtes claires."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.05)
    lid = adv_zone(t, "lid", "lid")                     # 26 × 26 : i = 2 (x − 3), j = 2 (z − 3)
    li_patina(t, r, grime=2, scuffs=2, strength=0.5)
    (wi0, wi1), (wj0, wj1) = ADV_LID_WELL

    def well(i, j):
        return wi0 <= i <= wi1 and wj0 <= j <= wj1

    def solid(i, j):
        i, j = (51 - i if i > 25 else i), (51 - j if j > 25 else j)   # au-delà du joint : le quart voisin, en miroir
        if i < 0 or j < 0:
            return False
        return not (i < ADV_LID_NOTCH and j < ADV_LID_NOTCH) and not well(i, j)
    for j in range(lid.h):
        for i in range(lid.w):
            if not solid(i, j):
                continue
            around = ((i - 1, j), (i + 1, j), (i, j - 1), (i, j + 1))
            if any(not solid(a, b) and not well(a, b) for a, b in around):
                lid.blend(i, j, LI_SEAM, 0.75)
            elif any(well(a, b) for a, b in around):
                lid.blend(i, j, LI_W, 0.55)
    li, lj = ADV_LID_LINE
    for i in range(li, lid.w):                          # ligne de sécurité (tirets), en L dans le quart : rectangle par le miroir
        if (i - li) % 3 != 2:
            lid.blend(i, lj, HAZ_Y, 0.7)
    for j in range(lj, lid.h):
        if (j - lj) % 3 != 2:
            lid.blend(li, j, HAZ_Y, 0.7)
    for _ in range(2):                                  # écailles de la ligne
        lid.blend(r.randint(li, lid.w - 1), lj, LI_L, 0.5)
    bat_screw(lid, 8, 8)
    w = adv_zone(t, "lid", "well")                      # 26 × 4 : lèvre et paroi visibles, puis caché sous la bague
    rows = (mix(ANTH, ANTH_L, 0.5), ANTH_D, ANTH_DD, ANTH_DD)
    w.fill(lambda i, j: li_grain(r, rows[j], 0.04))
    rc = adv_zone(t, "lid", "rail_cap")                 # 6 × 22 : gris du cadre, arêtes longues claires
    rc.fill(lambda i, j: li_grain(r, mix(LI, LI_L, 0.15), 0.05))
    rc.vline(0, LI_W, 0.45)
    rc.vline(-1, LI_L, 0.45)
    bat_chips(rc, r, [(i, j) for i in (0, rc.w - 1) for j in range(rc.h)], 0.1)
    return t


def adv_spine(name):
    """Colonne de commande gris clair en saillie : arête gauche claire, droite sombre ; en tête, boîtier des voyants de mode peints
    (vert auto, jaune recharge, bleu décharge ; statiques, D7), puis la bande bleu ION qui distingue la batterie avancée, des fentes
    jusqu'en pied et une petite vis ; flancs à l'ombre, bouts à arête claire. La même feuille porte la pièce à hachures du dessus,
    entre les bornes (zone « plate », d'un seul tenant : les hachures restent en biais)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.05)
    hi, lo = adv_zone(t, "spine", "hi"), adv_zone(t, "spine", "lo")   # 8 × 16 chacune : colonne de 8 × 32 texels (y 24 → 8)
    li_patina(t, r, grime=1, scuffs=2, strength=0.5)

    def put(i, j, c, k=1.0):
        (hi if j < 16 else lo).blend(i, j % 16, c, k)
    for j in range(32):
        put(0, j, LI_W, 0.45)
        put(7, j, LI_D, 0.45)
    for i in range(8):
        put(i, 0, LI_W, 0.4)
        put(i, 31, LI_D, 0.45)
    for i in range(1, 7):                               # boîtier des voyants
        for j in (2, 3, 4, 5):
            put(i, j, ANTH_D)
    for i0, c in ((1, LED_G), (3, LED_Y), (5, LED_B)):
        for (a, b), k in (((0, 0), mix(c, WHITE, 0.35)), ((1, 0), c), ((0, 1), c), ((1, 1), shade(c, 0.8))):
            put(i0 + a, 3 + b, k)
    for i in range(1, 7):                               # bande bleu ION
        put(i, 7, ION_L)
        put(i, 8, ION)
        put(i, 9, ION_D)
    for j in range(12, 28, 2):                          # fentes
        for i in range(2, 6):
            put(i, j, ANTH)
            put(i, j + 1, LI_W, 0.5)
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        put(3 + a, 29 + b, c)
    sd = adv_zone(t, "spine", "side")
    bat_tint(sd, LI_D, 0.45)
    sd.vline(0, LI_L, 0.3)
    adv_zone(t, "spine", "end").hline(0, LI_W, 0.4)
    plate = adv_zone(t, "spine", "plate")               # 8 × 16 : i = 2 (x − 14), j = 2 (z − 12) ; hachures en biais d'un tenant
    plate.fill(lambda i, j: li_grain(r, HAZ_Y if ((i + j) // 2) % 2 else HAZ_K, 0.03))
    for _ in range(3):                                  # écailles
        plate.blend(r.randrange(plate.w), r.randrange(plate.h), LI_L, 0.45)
    return t


def roles_advanced_battery():
    """Batterie avancée 2×2×2 (grande sœur de la batterie ; zones de BLOCK_ZONES["advanced_battery"]). Rôles : « casing » (coins,
    montants, faces des lisses), « flank » (panneau de flanc : bandeaux, plaques de marquage et d'avertissement, bandes, chants),
    « gauge » (vitres et segments éteints, sertissages aluminium, segments allumés en émission 10, bagues et plots des bornes),
    « lid » (couvercle, alvéoles, dessus des lisses), « spine » (colonne de commande : voyants de mode, bande bleu ION, fentes). Le
    reste vient des matières communes : se_dark (noyau, fond des gorges), se_vent (dessous). Segments verts comme la batterie."""
    return {"casing": adv_casing, "flank": adv_flank, "gauge": adv_gauge, "lid": adv_lid, "spine": adv_spine}


# Petit réacteur (tools/maquettes/blockbench/small_reactor.bbmodel), 2×2×2 = 32 px : cuve à 16 pans dans une cage de quatre piliers.
# Les pièces de la cuve sont décrites face au nord (u écran depuis le bord gauche de la pièce, v depuis le haut) puis portées à leur
# angle ; les pièces droites coupées aux joints prennent des fenêtres contiguës (vitre, pupitre, moyeu) ou en miroir (poutres, plateau).
# Coque (« shell ») : morceau haut v = 27,5 − y, morceau bas v = 26 − y (rangées 20..22 vues par les deux : unies, sans cerclage). Le
# socle, les cadres des grilles (se_plate en uv projetées) et les goussets (se_dark) viennent des matières communes.
BLOCK_ZONES["small_reactor"] = {
    # casing : cage gris clair SE ; piliers 5 × 32 (deux morceaux en miroir vertical : v = 0 au bout, 16 au joint), poutres de la
    # couronne 11 × 3 × 4 en deux morceaux en miroir (u = 0 au pilier), chapeaux des piliers (dessus et pieds)
    ("casing", "post"): (0.0, 0.0, 5.0, 16.0),
    ("casing", "beam_out"): (5.0, 0.0, 16.0, 3.0),      # face extérieure des poutres
    ("casing", "beam_in"): (5.0, 3.0, 16.0, 6.0),       # face intérieure (côté cuve)
    ("casing", "beam_top"): (5.0, 6.0, 16.0, 10.0),     # dessus et dessous (v = 0 à l'arête extérieure)
    ("casing", "cap"): (11.0, 11.0, 16.0, 16.0),        # chapeaux 5 × 5
    # vessel : cuve en acier brossé plus sombre que la cage, deux cerclages ; parois des fentes et ailettes en acier sombre ;
    # couvercle (plateau en quarts en miroir, coins du couvercle à 16 pans) ; bague, bride et chants du couvercle en acier sombre boulonné
    ("vessel", "shell"): (0.0, 0.0, 6.0, 16.0),         # pans de la coque, montants, appui et linteau des fentes
    ("vessel", "wall"): (6.0, 0.0, 8.0, 16.0),          # parois des fentes (u = 0 à la lèvre), ailettes (u = 0 à l'arête extérieure)
    ("vessel", "lid"): (8.0, 0.0, 15.0, 7.0),           # quarts du plateau (coin extérieur en 0, 0), dessus des coins du couvercle
    ("vessel", "rim"): (8.0, 8.0, 15.0, 10.0),          # fronts de la bague et de la bride, chants du couvercle, du plateau, du moyeu
    ("vessel", "rim_cap"): (8.0, 10.5, 15.0, 12.5),     # dessus et dessous de la bague et de la bride (v = 0 à l'extérieur)
    # uranium : vitres des quatre fentes 3 × 11,5 (deux colonnes, morceaux haut et bas en fenêtres contiguës)
    ("uranium", "off"): (0.0, 0.0, 3.0, 11.5),          # repos : vitre sombre teintée bleu-vert, barres de combustible devinées
    ("uranium", "on"): (4.0, 0.0, 7.0, 11.5),           # marche : bleu-vert vif (émission 15, sans ombrage)
    # console : pupitre 13 × 7 × 1,5 sans écran (u = 22,5 − x), bouton d'arrêt 2 × 2, trèfle de radiation du moyeu (8 × 8, u = x − 12,
    # v = z − 12 : un morceau par quart, fenêtres contiguës)
    ("console", "body"): (0.0, 0.0, 13.0, 7.0),
    ("console", "side"): (13.5, 0.0, 15.0, 7.0),        # flancs du pupitre (u = 0 en façade)
    ("console", "cap"): (0.0, 8.0, 6.5, 9.5),           # dessus et dessous, deux moitiés en miroir (v = 0 en façade)
    ("console", "button"): (0.0, 10.0, 2.0, 12.0),
    ("console", "button_side"): (2.5, 10.0, 4.5, 12.0),
    ("console", "hub"): (8.0, 8.0, 16.0, 16.0),
}
SR_STEEL_W, SR_STEEL_L, SR_STEEL, SR_STEEL_D, SR_STEEL_DD = (204, 210, 216), (172, 178, 186), (146, 152, 160), (112, 118, 126), (78, 82, 90)
# Lueur d'uranium bleu-vert (choix du joueur) : nettement à l'écart du vert des batteries (teinte ≈ 177° contre ≈ 131°).
SR_TEAL_W, SR_TEAL_L, SR_TEAL, SR_TEAL_D, SR_TEAL_DD = (220, 255, 250), (128, 242, 232), (44, 208, 200), (20, 126, 132), (10, 62, 70)
SR_GLASS_L, SR_GLASS, SR_GLASS_D = (56, 104, 106), (24, 62, 68), (11, 33, 39)
SR_OCHRE_L, SR_OCHRE, SR_OCHRE_D = (206, 164, 82), (180, 136, 58), (124, 92, 40)
SR_SHELL_BANDS = (14, 23)       # rangées hautes des deux cerclages sur la coque (y 20,5..19,5 sur le morceau haut, 14,5..13,5 sur le bas)
SR_BUTTON = (3, 3)              # coin du bouton d'arrêt sur le pupitre (texels : u 1,5, v 1,5 ; x 21..19, y 7..5)


def sr_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["small_reactor"])


def sr_casing(name):
    """Cage gris clair SE (famille du kit et des batteries) : piliers à arêtes éclairées sur leurs deux bords (zone partagée par les
    faces des deux orientations), gorge de collier près des bouts, vis, joint de panneau au milieu (y = 16) ; poutres à arête haute
    claire, ombre contre les piliers, quatre vis ; faces intérieures et dessous à l'ombre ; chapeaux biseautés à vis adoucie."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    post = sr_zone(t, "casing", "post")                 # 10 × 32 : j = 0 au bout du pilier, 31 au joint
    bo, bi, bt = sr_zone(t, "casing", "beam_out"), sr_zone(t, "casing", "beam_in"), sr_zone(t, "casing", "beam_top")   # 22 × 6, 6, 8
    bat_tint(bi, LI_D, 0.35)
    bt.fill(lambda i, j: mix(bt.get(i, j), LI_L, 0.3))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    for i in (0, post.w - 1):
        post.vline(i, LI_W, 0.45)
    post.hline(3, LI_SEAM, 0.55)                        # gorge du collier, à 1,5 px du bout
    post.hline(4, WHITE, 0.25)
    post.hline(-1, LI_SEAM, 0.5)                        # joint de panneau (les deux morceaux : 1 px)
    bat_screw(post, 4, 7)
    bat_chips(post, r, [(i, j) for i in (0, post.w - 1) for j in range(post.h)], 0.07, 0.5)
    bo.hline(0, LI_W, 0.55)
    bo.hline(-1, LI_D, 0.35)
    bo.vline(0, LI_D, 0.3)                              # ombre contre le pilier
    bat_screw(bo, 3, 2)
    bat_screw(bo, 16, 2)
    bat_chips(bo, r, [(i, 0) for i in range(bo.w)], 0.08)
    bi.hline(0, LI_L, 0.4)
    bi.hline(-1, LI_D, 0.4)
    bt.hline(0, LI_W, 0.5)
    bt.hline(-1, LI_D, 0.35)
    bt.vline(0, LI_D, 0.25)
    bat_chips(bt, r, [(i, 0) for i in range(bt.w)], 0.1)
    cap = sr_zone(t, "casing", "cap")                   # 10 × 10, comme les coins de la batterie avancée
    cap.hline(0, LI_W, 0.55)
    cap.vline(0, LI_W, 0.45)
    cap.hline(-1, LI_D, 0.5)
    cap.vline(-1, LI_D, 0.4)
    for (a, b), c, k in (((0, 0), CHR_L, 0.55), ((1, 0), CHR, 0.55), ((0, 1), CHR, 0.55), ((1, 1), CHR_D, 0.5)):
        cap.blend(4 + a, 4 + b, c, k)
    bat_chips(cap, r, [(i, j) for i in range(cap.w) for j in (0, cap.h - 1)] + [(i, j) for i in (0, cap.w - 1) for j in range(cap.h)],
              0.1, 0.45)
    return t


def sr_vessel(name):
    """Cuve en acier brossé un peu plus sombre que la cage, en rangées de tour : arête claire et arête sombre de chaque pan (les 16 pans
    se lisent), deux cerclages boulonnés (interrompus par les fentes : la vitre est devant) ; parois des fentes et ailettes en acier
    sombre à arête claire ; couvercle clair brossé, arêtes extérieures éclairées, une vis par coin ; bague, bride et chants en acier
    sombre boulonné (deux boulons par pan), dessus à arête extérieure claire."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, SR_STEEL, SR_STEEL_D, SR_STEEL_L, 0.05)
    shell = sr_zone(t, "vessel", "shell")               # 12 × 32 (le pan n'en montre que 11,15 texels)
    li_brushed_rows(shell, r, lambda j: SR_STEEL)
    wall = sr_zone(t, "vessel", "wall")                 # 4 × 32
    wall.fill(lambda i, j: li_grain(r, (mix(SR_STEEL_D, SR_STEEL_DD, 0.4), SR_STEEL_DD, SR_STEEL_DD, ANTH)[i], 0.04))
    lid = sr_zone(t, "vessel", "lid")                   # 14 × 14
    li_brushed_rows(lid, r, lambda j: mix(SR_STEEL_L, LI_L, 0.5), wide=False)
    rim, rc = sr_zone(t, "vessel", "rim"), sr_zone(t, "vessel", "rim_cap")   # 14 × 4 chacune
    rim.fill(lambda i, j: li_grain(r, (mix(SR_STEEL_D, SR_STEEL, 0.4), SR_STEEL_DD, SR_STEEL_DD, ANTH)[j], 0.04))
    rc.fill(lambda i, j: li_grain(r, (SR_STEEL_D, SR_STEEL_DD, SR_STEEL_DD, mix(SR_STEEL_DD, ANTH, 0.5))[j], 0.04))
    for j in range(27, 32):                             # pied de la coque, au-dessus de la bague : un peu de crasse
        shell.hline(j, GRIME, 0.03 * (j - 26))
    li_patina(t, r, grime=2, scuffs=3, strength=0.5)
    shell.vline(0, SR_STEEL_W, 0.35)                    # arêtes des pans
    shell.vline(10, SR_STEEL_D, 0.3)
    shell.vline(11, SR_STEEL_D, 0.45)
    for j0 in SR_SHELL_BANDS:                           # cerclages : dessus clair, dessous sombre, boulons
        shell.hline(j0, SR_STEEL_W, 0.4)
        shell.hline(j0 + 1, SR_STEEL_DD, 0.6)
        for i in (2, 8):
            shell.set(i, j0, CHR_L)
            shell.set(i, j0 + 1, CHR_D)
    lid.hline(0, SR_STEEL_W, 0.45)
    lid.vline(0, SR_STEEL_W, 0.3)
    bat_screw(lid, 3, 3)
    for i in range(2, 4):
        rim.blend(i, 1, CHR_L, 0.7)
        rim.blend(i + 7, 1, CHR_L, 0.7)
        rim.blend(i, 2, CHR_D, 0.6)
        rim.blend(i + 7, 2, CHR_D, 0.6)
    bat_chips(rim, r, [(i, 0) for i in range(rim.w)], 0.08, 0.4)
    return t


def sr_uranium(name):
    """Vitres des fentes. Repos : verre sombre teinté bleu-vert, deux barres de combustible devinées, reflets en biais, pied un peu sale.
    Marche : bleu-vert vif à cœur presque blanc, barres en ombre, scintillements (émission 15 sans ombrage, posée par la maquette)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, SR_GLASS, SR_GLASS_D, SR_GLASS_L, 0.05)
    off = sr_zone(t, "uranium", "off")                  # 6 × 23 : i = 0 au bord gauche (vu de face), j = 0 en haut (y 24,5)
    cols = (mix(SR_GLASS, SR_GLASS_L, 0.5), SR_GLASS_D, SR_GLASS, mix(SR_GLASS, SR_TEAL_DD, 0.35), SR_GLASS_D, SR_GLASS)
    off.fill(lambda i, j: li_grain(r, cols[i], 0.05))
    for j0 in (2, 12):                                  # reflets en biais
        for i in range(off.w):
            off.blend(i, j0 + off.w - 1 - i, SR_GLASS_L, 0.55)
    for j in range(19, 23):
        off.hline(j, GRIME, 0.06 * (j - 18))
    on = sr_zone(t, "uranium", "on")
    prof = (SR_TEAL, mix(SR_TEAL, SR_TEAL_D, 0.45), SR_TEAL_L, mix(SR_TEAL_L, SR_TEAL_W, 0.6), mix(SR_TEAL, SR_TEAL_D, 0.45), SR_TEAL)

    def glow(i, j):
        k = 1.0 - 0.08 * abs(j - 11) / 11.0              # un peu plus vif à mi-hauteur
        return shade(li_grain(r, prof[i], 0.03), k)
    on.fill(glow)
    for _ in range(7):                                  # scintillements hors des barres
        on.blend(r.choice((0, 2, 3, 5)), r.randrange(on.h), SR_TEAL_W, 0.7)
    return t


def sr_console(name):
    """Pupitre anthracite sans écran : fine bande à hachures ocre au bord haut de la façade (seul marquage de danger avec le trèfle),
    bouton d'arrêt rouge dans une cuvette sombre, étiquette claire dessous, plaque signalétique d'aluminium (logo bleu-vert, deux
    lignes) comme les batteries, vis, crasse au pied ; flancs et chants à l'ombre ; bouton rouge bombé à reflet. Moyeu du couvercle :
    trèfle de radiation gris foncé sur disque clair, discret."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    body = sr_zone(t, "console", "body")                # 26 × 14 : i = 0 au bout est (x 22,5), j = 0 en haut (y 8,5)
    hub = sr_zone(t, "console", "hub")                  # 16 × 16 : i = 2 (x − 12), j = 2 (z − 12)
    hub.fill(lambda i, j: li_grain(r, LI_L, 0.04))
    for j in range(12, 14):
        body.hline(j, GRIME, 0.08 * (j - 11))
    li_patina(t, r, grime=1, scuffs=2, strength=0.5)
    for i in range(body.w):                             # bande à hachures ocre, 1 px, en biais
        for j in (0, 1):
            ochre = ((i + j) // 2) % 2 == 0
            body.set(i, j, li_grain(r, (SR_OCHRE_L if j == 0 else SR_OCHRE) if ochre else ANTH_DD, 0.04))
    body.hline(2, ANTH_DD, 0.4)
    body.vline(0, ANTH_L, 0.35, 2)
    body.vline(-1, ANTH_DD, 0.4, 2)
    body.hline(-1, ANTH_DD, 0.4)
    bi, bj = SR_BUTTON                                  # cuvette du bouton (4 × 4 texels) et étiquette dessous
    for i in range(bi - 1, bi + 5):
        for j in range(bj - 1, bj + 5):
            if i in (bi - 1, bi + 4) or j in (bj - 1, bj + 4):
                body.set(i, j, li_grain(r, ANTH_DD, 0.03))
    body.hline(bj + 4, ANTH_L, 0.35, bi - 1, bi + 4)
    for i in range(bi - 2, bi + 6):
        for j in (9, 10, 11):
            edge = j in (9, 11) or i in (bi - 2, bi + 5)
            body.set(i, j, li_grain(r, AL_D if edge else AL_L, 0.03))
    for i in (bi - 1, bi, bi + 2, bi + 3, bi + 4):
        body.blend(i, 10, AL_DD, 0.55)
    for i in range(16, 24):                             # plaque signalétique (x 14,5..10,5, y 6,5..3,5)
        for j in range(4, 10):
            edge = j in (4, 9) or i in (16, 23)
            body.set(i, j, li_grain(r, AL_D if edge else AL_L, 0.03))
    body.blend(23, 9, AL_DD, 0.25)
    for (i, j), c in (((17, 5), SR_TEAL), ((18, 5), SR_TEAL), ((17, 6), SR_TEAL_D), ((18, 6), SR_TEAL_D)):
        body.set(i, j, c)
    for i in range(20, 23):
        body.blend(i, 5, AL_DD, 0.5)
    for i in range(17, 23):
        body.blend(i, 7, AL_DD, 0.34)
    bat_screw(body, 24, 3)
    bat_screw(body, 24, 10)
    sd = sr_zone(t, "console", "side")
    bat_tint(sd, ANTH_D, 0.4)
    sd.vline(0, ANTH_L, 0.3)
    cap = sr_zone(t, "console", "cap")
    cap.hline(0, ANTH_L, 0.45)
    btn = sr_zone(t, "console", "button")               # 4 × 4 : bouton bombé
    btn.fill(lambda i, j: li_grain(r, AT_RED if 0 < i + j < 6 else (RED_L if i + j == 0 else AT_RED_D), 0.03))
    btn.set(0, 0, mix(RED_L, WHITE, 0.35))
    btn.set(1, 0, RED_L)
    btn.set(0, 1, RED_L)
    bs = sr_zone(t, "console", "button_side")
    bs.fill(lambda i, j: li_grain(r, AT_RED_D if j else AT_RED, 0.03))

    def trefoil(i, j):                                  # centre au milieu du moyeu, une pale vers le nord (haut de la texture)
        dx, dy = i + 0.5 - 8.0, 8.0 - (j + 0.5)
        d = math.hypot(dx, dy)
        if d <= 1.6:
            return True
        a = math.degrees(math.atan2(dy, dx)) % 360.0
        return 2.4 <= d <= 6.0 and any(abs((a - c + 180.0) % 360.0 - 180.0) <= 30.0 for c in (90.0, 210.0, 330.0))
    for j in range(hub.h):
        for i in range(hub.w):
            d = math.hypot(i + 0.5 - 8.0, j + 0.5 - 8.0)
            if trefoil(i, j):
                hub.set(i, j, li_grain(r, mix(ANTH, ANTH_L, 0.5), 0.03))
            elif d > 7.4:
                hub.blend(i, j, LI_D, 0.35)             # disque clair, coins un peu plus sombres
    hub.hline(0, LI_W, 0.3)
    hub.vline(0, LI_W, 0.25)
    return t


def roles_small_reactor():
    """Petit réacteur 2×2×2 (zones de BLOCK_ZONES["small_reactor"]). Rôles : « casing » (cage gris clair SE : piliers, poutres de la
    couronne, chapeaux), « vessel » (cuve d'acier brossé à cerclages, parois des fentes et ailettes, couvercle, bague, bride),
    « uranium » (vitres des fentes : repos sombre, marche bleu-vert en émission 15 ; le nom évite l'ancienne small_reactor_core),
    « console » (pupitre sans écran, bande ocre, bouton d'arrêt, plaque signalétique, trèfle du moyeu). Le reste vient des matières
    communes : se_plate (socle, cadres des grilles), se_dark (goussets), se_vent (grilles, dessous), se_port, se_chrome (conduits),
    se_copper (barres du couvercle)."""
    return {"casing": sr_casing, "vessel": sr_vessel, "uranium": sr_uranium, "console": sr_console}


# Gros réacteur (tools/maquettes/blockbench/large_reactor.bbmodel), 3×3×3 = 48 px : sphère de 96 pans tangents sur un berceau bas.
# Pans de la sphère (R 20,5, 16 méridiens, 6 bandes de 22,5°) : la partie visible de chaque pan est un trapèze, étroit côté pôle
# (demi-largeurs LR_BANDS). Une zone par bande, mais deux zones de pan ne tiennent jamais dans une même tuile de 16 (8,36 + 7,73 px) :
# la bande 2 (|lat| 33,75°) est dans l'atlas du pupitre (console). Face extérieure centrée dans sa zone, v = 0 côté pôle (miroir en v
# pour l'hémisphère sud) : joints de méridien dessinés au bord du trapèze (sombre à gauche, clair à droite), joint de bande clair
# côté pôle, sombre et rivé côté équateur. Flancs et bouts des pans : bande « rim » couleur de coque (pas de dents aux coudes).
# Zones unies (« *_flat », exactement d'une couleur aux trois paliers) : dessus des barres superposées des calottes et du couvercle,
# gradins des lèvres de la frette ; posées en uv étirée (pièces tournées : check ne contrôle pas l'étirement), en colonnes de 8 texels
# dans un quadrant que le palier partiel garde (sphere : quadrants 0 et 3 ; uranium : 0 et 2), hors des brûlures et fissures du
# palier endommagé (test_block_art). Le reste vient des matières communes : se_plate (platine, pieds, colonnes, selles, manchons),
# se_grate (passerelle, marches), se_chrome (conduits, colliers, poignée), se_dark (dessus et dos du pupitre), se_port.
BLOCK_ZONES["large_reactor"] = {
    # cradle : berceau gris clair SE ; bandes raccordables en u (uv projetées par case le long des longerons, joint au milieu)
    ("cradle", "beam_side"): (0.0, 0.0, 16.0, 4.0),     # faces des longerons (v = 0 en haut)
    ("cradle", "beam_top"): (0.0, 4.0, 16.0, 7.0),      # dessus des longerons (v = 0 à l'arête extérieure)
    ("cradle", "trim"): (0.0, 7.0, 16.0, 8.0),          # chants de la passerelle et des marches, main courante, bouts des limons
    ("cradle", "hazard"): (0.0, 8.0, 16.0, 9.0),        # chant avant de la passerelle : fine bande à hachures ocre
    ("cradle", "arm"): (0.0, 9.0, 15.0, 11.5),          # bras à 45° (u le long du bras)
    ("cradle", "stringer"): (0.0, 11.5, 13.0, 13.0),    # limons de l'escalier
    ("cradle", "arm_end"): (13.5, 11.5, 16.0, 14.0),    # bout bas des bras
    ("cradle", "post"): (0.0, 13.0, 7.0, 14.5),         # poteaux et montants (u le long de la hauteur, v = 0 en haut)
    # sphere : bandes 1 et 3 de la coque, rive des pans, calottes, trou d'homme et plaque du trèfle
    ("sphere", "band1"): (0.0, 0.0, 8.5, 8.5),          # |lat| 11,25°
    ("sphere", "band3"): (8.5, 0.0, 14.5, 8.5),         # |lat| 56,25°
    ("sphere", "rim"): (14.5, 0.0, 16.0, 8.5),          # flancs (u = épaisseur) et bouts (uv tournée) des pans
    ("sphere", "trefoil"): (0.0, 8.5, 7.5, 16.0),       # plaque du trèfle de radiation sur le couvercle (u = x − 20,25, v = z − 20,25)
    ("sphere", "cap_side"): (8.0, 8.5, 11.5, 10.5),     # rives des calottes (polygone de 16)
    ("sphere", "neck"): (8.0, 11.5, 10.0, 14.0),        # col du trou d'homme
    ("sphere", "cover_side"): (8.0, 10.5, 10.5, 11.5),  # chant du couvercle
    ("sphere", "cap_flat"): (12.0, 8.5, 16.0, 12.0),    # uni : dessus (et dessous) des barres des calottes
    ("sphere", "hatch_flat"): (12.0, 12.0, 16.0, 16.0), # uni : dessus et dessous des barres du couvercle
    # uranium : la frette entière (lèvres boulonnées, anneau de lueur) et le voyant vert du pupitre
    ("uranium", "glow_off"): (0.0, 0.0, 8.5, 4.5),      # repos : vitre sombre teintée bleu-vert
    ("uranium", "glow_on"): (0.0, 4.5, 8.5, 9.0),       # marche : bleu-vert vif (émission 15, sans ombrage)
    ("uranium", "lip_face"): (0.0, 9.0, 9.0, 10.5),     # face extérieure des lèvres (segment centré, trois boulons)
    ("uranium", "lip_flat"): (0.0, 12.0, 4.0, 16.0),    # uni : gradins des lèvres (dessus, dessous)
    ("uranium", "lamp_off"): (9.5, 0.0, 11.5, 2.0),     # voyant vert éteint (face, flancs, dessus et dessous en fenêtres)
    ("uranium", "lamp_on"): (12.0, 0.0, 14.0, 2.0),     # voyant vert allumé
    # console : pupitre anthracite (façade, flancs), voyants ambre et rouge, et la bande 2 de la coque
    ("console", "amber"): (0.0, 0.0, 2.0, 2.0),
    ("console", "red"): (2.5, 0.0, 4.5, 2.0),
    ("console", "band2"): (8.0, 0.0, 16.0, 8.5),        # |lat| 33,75°
    ("console", "body"): (0.0, 8.5, 10.0, 15.5),        # façade 10 × 7 (u = 29 − x, v = 20 − y)
    ("console", "side"): (10.5, 8.5, 13.5, 15.5),       # flancs (u = 0 en façade)
}
LR_UNIFORM = (("sphere", "cap_flat"), ("sphere", "hatch_flat"), ("uranium", "lip_flat"))
LR_R, LR_OV = 20.5, 0.05                                # rayon des pans, recouvrement des bandes (par arête)
LR_TAN, LR_COS = math.tan(math.radians(11.25)), math.cos(math.radians(11.25))
LR_BANDS = {1: (11.25, ("sphere", "band1")), 2: (33.75, ("console", "band2")), 3: (56.25, ("sphere", "band3"))}
LR_STEEL_W, LR_STEEL_L, LR_STEEL, LR_STEEL_D, LR_STEEL_DD = (222, 227, 232), (190, 196, 204), (164, 170, 178), (124, 130, 139), (86, 91, 99)
LR_CAP_W, LR_CAP = (228, 231, 235), (196, 201, 207)
LR_HATCH_L, LR_HATCH, LR_HATCH_D = (114, 119, 126), (84, 88, 95), (58, 61, 67)
LR_LIP_FLAT = (92, 97, 105)


def lr_band_box(abs_lat):
    """Largeur et hauteur de la boîte d'un pan de la bande |lat| (géométrie de la forme validée, gen_lr.py)."""
    rho_wide = LR_R / LR_COS * math.cos(math.radians(abs_lat - 11.25))
    return math.ceil((2 * rho_wide * LR_TAN + 0.04) * 100) / 100, 2 * LR_R * LR_TAN + 2 * LR_OV


def lr_band_trapezoid(abs_lat):
    """Demi-largeurs de la partie visible d'un pan, côté pôle et côté équateur (intersection avec les pans voisins)."""
    k = LR_R / LR_COS * LR_TAN
    return k * math.cos(math.radians(abs_lat + 11.25)), k * math.cos(math.radians(abs_lat - 11.25))


def lr_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["large_reactor"])


def lr_band(t, r, abs_lat):
    """Pans d'une bande de la sphère : acier brossé en rangées de latitude, galbe léger, joints de méridien au bord exact du trapèze
    visible (sombre à gauche, clair à droite : un joint fin entre deux pans), joint de bande clair côté pôle, sombre et rivé côté
    équateur. Hors du trapèze (caché sous les pans voisins) : le même acier, sans joint."""
    role, name = next(key for lat, key in LR_BANDS.values() if lat == abs_lat)
    z = lr_zone(t, role, name)
    u0, v0, u1, v1 = BLOCK_ZONES["large_reactor"][(role, name)]
    wz, hz = u1 - u0, v1 - v0
    _, h = lr_band_box(abs_lat)
    hw_n, hw_w = lr_band_trapezoid(abs_lat)
    vp = (hz - h) / 2 + LR_OV
    hv = 2 * LR_R * LR_TAN
    rows = [1.0 + r.uniform(-0.035, 0.035) for _ in range(z.h)]
    for j in range(z.h):
        tt = min(1.0, max(0.0, (z.v(j) - vp) / hv))
        hw = hw_n + (hw_w - hw_n) * tt
        for i in range(z.w):
            du = z.u(i) - wz / 2
            m = min(1.0, abs(du) / hw)
            c = shade(LR_STEEL, rows[j] * (1.03 - 0.07 * m * m) + r.uniform(-0.012, 0.012))
            dl, dr = du + hw, hw - du
            if 0 <= dl < 0.5:
                c = mix(c, LR_STEEL_DD, 0.4)
            elif 0.5 <= dl < 1.0:
                c = mix(c, LR_STEEL_D, 0.1)
            if 0 <= dr < 0.5:
                c = mix(c, LR_STEEL_W, 0.3)
            z.set(i, j, c)
    jp, je = z.j(vp + 0.01), z.j(vp + hv - 0.01)
    z.hline(jp, LR_STEEL_W, 0.28)
    z.hline(je, LR_STEEL_DD, 0.42)
    k = 0
    while True:                                         # rivets du joint équatorial, tous les 2 px depuis l'axe du pan
        placed = False
        for s in ((1,) if k == 0 else (1, -1)):
            du = s * 2.0 * k
            if abs(du) < hw_w - 0.75:
                i = z.i(wz / 2 + du)
                z.blend(i, je - 1, LR_STEEL_W, 0.45)
                z.blend(i, je, LR_STEEL_L, 0.35)
                placed = True
        if not placed and k:
            break
        k += 1


def lr_trefoil(z, r, cx, cy, radius, blade, hub, color):
    """Trèfle de radiation (une pale vers le nord, haut de la zone) dans un disque déjà peint ; unités uv depuis le coin de la zone."""
    for j in range(z.h):
        for i in range(z.w):
            dx, dy = z.u(i) - cx, cy - z.v(j)
            d = math.hypot(dx, dy)
            a = math.degrees(math.atan2(dy, dx)) % 360.0
            if d <= hub or (blade[0] <= d <= blade[1]
                            and any(abs((a - c + 180.0) % 360.0 - 180.0) <= 30.0 for c in (90.0, 210.0, 330.0))):
                z.set(i, j, li_grain(r, color, 0.03))


def lr_cradle(name):
    """Berceau gris clair SE (famille du kit, des batteries et de la cage du petit réacteur). Longerons : arête haute claire, pied à
    l'ombre, joint de panneau au milieu de la case, vis tous les 4 px (raccord exact d'une case à l'autre) ; dessus à arête extérieure
    claire. Chants et main courante éclairés en haut ; chant avant de la passerelle en fine bande à hachures ocre (seul marquage du
    berceau) ; bras et limons à arêtes éclairées, vis aux bouts des bras ; poteaux et montants."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    li_patina(t, r, grime=2, scuffs=3, strength=0.5)
    bs, bt = lr_zone(t, "cradle", "beam_side"), lr_zone(t, "cradle", "beam_top")     # 32 × 8, 32 × 6
    bs.hline(0, LI_W, 0.5)
    bs.hline(1, LI_W, 0.15)
    bs.hline(-1, LI_D, 0.45)
    bs.hline(-2, GRIME, 0.08)
    for z in (bs, bt):
        z.vline(15, LI_SEAM, 0.5)
        z.vline(16, WHITE, 0.22)
    for i in (3, 11, 19, 27):
        bat_screw(bs, i, 3)
    bat_chips(bs, r, [(i, 0) for i in range(bs.w)], 0.08, 0.45)
    bt.hline(0, LI_W, 0.5)
    bt.hline(-1, LI_D, 0.35)
    for i in (7, 23):
        bat_screw(bt, i, 2)
    bat_chips(bt, r, [(i, 0) for i in range(bt.w)], 0.08, 0.45)
    tr = lr_zone(t, "cradle", "trim")                   # 32 × 2
    tr.hline(0, LI_W, 0.4)
    tr.hline(1, LI_D, 0.2)
    hz = lr_zone(t, "cradle", "hazard")                 # 32 × 2 : période de 8 texels (raccord exact entre cases)
    hz.fill(lambda i, j: li_grain(r, (SR_OCHRE_L if j == 0 else SR_OCHRE) if (i + j) % 8 < 4 else ANTH_DD, 0.04))
    arm = lr_zone(t, "cradle", "arm")                   # 30 × 5
    arm.hline(0, LI_W, 0.5)
    arm.hline(-1, LI_D, 0.4)
    for i in (2, 26):
        bat_screw(arm, i, 1)
    bat_chips(arm, r, [(i, 0) for i in range(arm.w)], 0.07, 0.45)
    st = lr_zone(t, "cradle", "stringer")               # 26 × 3
    st.hline(0, LI_W, 0.45)
    st.hline(-1, LI_D, 0.4)
    end = lr_zone(t, "cradle", "arm_end")               # 5 × 5
    end.hline(0, LI_W, 0.45)
    end.vline(0, LI_W, 0.35)
    end.hline(-1, LI_D, 0.45)
    end.vline(-1, LI_D, 0.35)
    end.set(2, 2, CHR_L)
    end.set(3, 3, CHR_D)
    post = lr_zone(t, "cradle", "post")                 # 14 × 3 : i = 0 en haut
    post.hline(0, LI_W, 0.4)
    post.hline(-1, LI_D, 0.35)
    post.vline(0, LI_W, 0.3)
    return t


def lr_sphere(name):
    """Coque de la sphère : bandes 1 et 3 (lr_band), rive des pans couleur de coque ; calottes plates en acier clair (rive éclairée en
    haut, ombre au pied ; dessus uni) ; trou d'homme en acier sombre (col ombré, chant du couvercle éclairé, dessus uni) ; plaque du
    trèfle : disque clair à liseré sombre, trèfle gris foncé (une pale au nord), coins de la couleur du couvercle."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LR_STEEL, LR_STEEL_D, LR_STEEL_L, 0.05)
    lr_band(t, r, 11.25)
    lr_band(t, r, 56.25)
    rim = lr_zone(t, "sphere", "rim")
    rim.fill(lambda i, j: li_grain(r, LR_STEEL, 0.02))
    li_patina(t, r, grime=2, scuffs=2, strength=0.35)
    cs = lr_zone(t, "sphere", "cap_side")               # 7 × 4
    cs.fill(lambda i, j: li_grain(r, (LR_CAP_W, LR_CAP, LR_CAP, LR_STEEL_D)[j], 0.02))
    neck = lr_zone(t, "sphere", "neck")                 # 4 × 5
    neck.fill(lambda i, j: li_grain(r, LR_HATCH_L if j == 0 else (LR_HATCH_D if j == neck.h - 1 else LR_HATCH), 0.03))
    cv = lr_zone(t, "sphere", "cover_side")             # 5 × 2
    cv.fill(lambda i, j: li_grain(r, LR_HATCH_L if j == 0 else LR_HATCH_D, 0.03))
    tf = lr_zone(t, "sphere", "trefoil")                # 15 × 15 : centre (3,75 ; 3,75)
    for j in range(tf.h):
        for i in range(tf.w):
            d = math.hypot(tf.u(i) - 3.75, tf.v(j) - 3.75)
            tf.set(i, j, LR_HATCH if d > 3.45 else li_grain(r, LR_HATCH_D if d > 3.0 else LI_L, 0.03))
    lr_trefoil(tf, r, 3.75, 3.75, 3.0, (1.1, 2.7), 0.7, mix(ANTH, ANTH_L, 0.45))
    for key, color in ((("sphere", "cap_flat"), LR_CAP), (("sphere", "hatch_flat"), LR_HATCH)):   # zones unies en dernier
        lr_zone(t, *key).fill(lambda i, j, c=color: c)
    return t


def lr_uranium(name):
    """La frette : lueur au repos (vitre sombre teintée bleu-vert, barres devinées tous les 2 px, reflets en biais), en marche
    (bleu-vert vif à cœur clair, barres en ombre, scintillements ; émission 15 sans ombrage posée par la maquette), lèvres d'acier sombre
    boulonnées (trois boulons par segment, arête haute claire), gradins des lèvres unis ; voyant vert du pupitre éteint et allumé."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, SR_GLASS, SR_GLASS_D, SR_GLASS_L, 0.05)
    off = lr_zone(t, "uranium", "glow_off")             # 17 × 9 : j = 0 en haut (y 26,1)
    off.fill(lambda i, j: li_grain(r, mix(SR_GLASS, SR_GLASS_D, 0.55) if i % 4 == 1 else
                                   (mix(SR_GLASS, SR_TEAL_DD, 0.3) if i % 4 == 3 else SR_GLASS), 0.05))
    for j0 in (-6, 4):                                  # reflets en biais (rangées hors de la zone ignorées)
        for i in range(off.w):
            j = j0 + (off.w - 1 - i) // 2
            if 0 <= j < off.h:
                off.blend(i, j, SR_GLASS_L, 0.5)
    off.hline(0, SR_GLASS_D, 0.4)
    off.hline(-1, SR_GLASS_D, 0.5)
    on = lr_zone(t, "uranium", "glow_on")
    prof = (SR_TEAL_D, SR_TEAL, SR_TEAL_L, mix(SR_TEAL_L, SR_TEAL_W, 0.55), mix(SR_TEAL_L, SR_TEAL_W, 0.7),
            mix(SR_TEAL_L, SR_TEAL_W, 0.55), SR_TEAL_L, SR_TEAL, SR_TEAL_D)

    def glow(i, j):
        c = prof[min(j, len(prof) - 1)]
        return li_grain(r, mix(c, SR_TEAL_D, 0.28) if i % 4 == 1 else c, 0.03)
    on.fill(glow)
    for _ in range(8):
        on.blend(r.choice([i for i in range(on.w) if i % 4 != 1]), r.randrange(2, on.h - 2), SR_TEAL_W, 0.6)
    lf = lr_zone(t, "uranium", "lip_face")              # 18 × 3 : segment de 8,78 px centré dans 9
    lf.fill(lambda i, j: li_grain(r, (mix(SR_STEEL_D, SR_STEEL, 0.5), SR_STEEL_D, SR_STEEL_DD)[j], 0.03))
    for u in (1.6, 4.5, 7.4):
        i = lf.i(u)
        lf.set(i, 1, CHR_L)
        lf.set(i, 2, mix(CHR_D, SR_STEEL_DD, 0.4))
    bat_chips(lf, r, [(i, 0) for i in range(lf.w)], 0.08, 0.35)
    for key, lit in ((("uranium", "lamp_off"), False), (("uranium", "lamp_on"), True)):
        z = lr_zone(t, *key)                            # 4 × 4
        z.fill(lambda i, j, lit=lit: li_grain(r, (LED_G if lit else LED_G_D) if j < 3 else (LED_G_D if lit else ANTH_DD), 0.03))
        z.set(0, 0, mix(LED_G, WHITE, 0.6) if lit else mix(LED_G_D, LED_G, 0.35))
    lr_zone(t, "uranium", "lip_flat").fill(lambda i, j: LR_LIP_FLAT)
    return t


def lr_console(name):
    """Pupitre anthracite en façade : bandeau sombre derrière les trois voyants, petit trèfle de radiation (gris foncé sur disque
    clair), plaque signalétique d'aluminium (logo bleu-vert, deux lignes), vis, crasse au pied ; flancs à l'ombre, arête avant claire ;
    voyants ambre et rouge (fixes). Bande 2 de la coque de la sphère (lr_band : même acier que l'atlas « sphere »)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    lr_band(t, r, 33.75)
    body = lr_zone(t, "console", "body")                # 20 × 14 : i = 0 à x = 29 (gauche vu du nord), j = 0 en haut (y 20)
    for j in range(11, 14):
        body.hline(j, GRIME, 0.07 * (j - 10))
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    body.rect(1, 0, 18, 3, ANTH_DD, 0.55)               # bandeau des voyants (x 28,5..20, y 20..18,4)
    body.hline(4, ANTH_L, 0.3, 1, 18)
    body.hline(0, ANTH_L, 0.35)
    body.vline(0, ANTH_L, 0.3)
    body.vline(-1, ANTH_DD, 0.4)
    body.hline(-1, ANTH_DD, 0.4)
    for j in range(body.h):                             # petit trèfle sous le voyant rouge : disque clair à liseré (rayon 2 px)
        for i in range(body.w):
            d = math.hypot(body.u(i) - 2.5, body.v(j) - 4.5)
            if d <= 2.05:
                body.set(i, j, li_grain(r, LI_D if d > 1.75 else LI_L, 0.03))
    lr_trefoil(body, r, 2.5, 4.5, 1.75, (0.8, 1.75), 0.45, mix(ANTH, ANTH_L, 0.4))
    for i in range(11, 19):                             # plaque signalétique (u 5,5..9,5, v 3..5,5)
        for j in range(6, 11):
            edge = j in (6, 10) or i in (11, 18)
            body.set(i, j, li_grain(r, AL_D if edge else AL_L, 0.03))
    for (i, j), c in (((12, 7), SR_TEAL), ((13, 7), SR_TEAL), ((12, 8), SR_TEAL_D), ((13, 8), SR_TEAL_D)):
        body.set(i, j, c)
    for i in range(15, 18):
        body.blend(i, 7, AL_DD, 0.5)
    for i in range(12, 18):
        body.blend(i, 9, AL_DD, 0.34)
    bat_screw(body, 11, 11)                             # vis sous les coins de la plaque
    bat_screw(body, 17, 11)
    sd = lr_zone(t, "console", "side")                  # 6 × 14 : i = 0 en façade
    bat_tint(sd, ANTH_D, 0.4)
    sd.vline(0, ANTH_L, 0.35)
    sd.hline(0, ANTH_L, 0.25)
    for key, (hi, base, lo) in ((("console", "amber"), (AMBER_L, AMBER, AMBER_D)), (("console", "red"), (LED_R, RED, RED_D))):
        z = lr_zone(t, *key)                            # 4 × 4 : face, flancs, dessus et dessous en fenêtres
        z.fill(lambda i, j, b=base, lo=lo: li_grain(r, lo if j == 3 or i == 3 else b, 0.03))
        z.set(0, 0, mix(hi, WHITE, 0.4))
        z.set(1, 0, hi)
    return t


def roles_large_reactor():
    """Gros réacteur 3×3×3 (zones de BLOCK_ZONES["large_reactor"]). Rôles : « cradle » (berceau gris clair SE : longerons, chants,
    hachures ocre du chant avant de la passerelle, bras, limons, poteaux), « sphere » (coque d'acier brossé : bandes 1 et 3, rive des
    pans, calottes, trou d'homme, plaque du trèfle), « uranium » (la frette : lueur au repos et en marche, lèvres boulonnées, gradins
    unis ; voyant vert), « console » (pupitre, voyants ambre et rouge, et la bande 2 de la coque, faute de place). Aucun nom d'ancienne
    texture (large_reactor_front, _front_idle, _side, _top)."""
    return {"cradle": lr_cradle, "sphere": lr_sphere, "uranium": lr_uranium, "console": lr_console}


def roles_assembler():
    """Assembleur 1×1×2 (silhouette validée conservée). Rôles prévus : « head » (tête), « cell » (corps), « belt » (tapis), « screen »
    (écran 10) et « keys » (clavier 8). Détails et patine refaits au niveau des propulseurs."""
    return {}


# Raffinerie (tools/maquettes/blockbench/refinery.bbmodel), 2×4×2 = 32 × 64 × 32 px : silhouette et ports validés gardés (fiche 02).
# Cuve ronde en gradins (bras A, B, C) et cuvette de la trémie en uv projetées : la tuile « vessel » entière, une virole par moitié de
# case, coutures au milieu et aux quarts de la case, jamais sur un bord (GUIDE §5.2 ; les bords de case y = 16, 32 et 48 sont sous les
# cerclages). Le reste en fenêtres de zones à la taille des faces (pièces coupées aux plans de joint par la maquette). Lueur du four :
# « melt_hot » (état active : émission 13 sans ombrage, posée par la maquette) et « melt_cold » (repos), aux mêmes bornes. Les deux
# fontes prennent 10 × 16 de l'atlas « hearth » : le linteau, le dessous chaud de la bouche et le cuivre lisse des conduites d'angle
# sont dans l'atlas du pupitre (console). Matières communes : se_plate (socle, embase, paroi ouest, couronne), se_dark (pieds, rebords,
# manchons, cadres), se_chrome (collecteur, lames, fût, soupape, poignée), se_vent (grilles), se_port.
BLOCK_ZONES["refinery"] = {
    # vessel : acier de cuve brossé, la tuile entière en uv projetées
    ("vessel", "plate"): (0.0, 0.0, 16.0, 16.0),
    # casing : gris clair SE
    ("casing", "plinth"): (0.0, 0.0, 16.0, 4.0),        # plinthe hachurée du socle (bande : u projetée, v = 0 en haut) ; seuil (14 × 2 à (1, 1))
    ("casing", "hoop"): (0.0, 4.0, 16.0, 7.0),          # cerclages (bande, v = 0 en haut) : 2 px aux joints y = 32 et 48, 3 px au pied
    ("casing", "nameplate"): (0.0, 8.0, 8.0, 13.0),     # plaque signalétique de la façade (u = 20 − x, v = 39 − y)
    ("casing", "hatch"): (8.0, 7.0, 16.0, 16.0),        # trou d'homme du dos (u = x − 12, v = 44 − y) ; centre du couvercle (4 ; 4,5)
    # hearth : bouche de fonte
    ("hearth", "melt_cold"): (0.0, 0.0, 10.0, 8.0),     # repos : bain figé (fonte u = 21 − x, v = 27 − y ; fentes u = 14 − z, v = 28 − y)
    ("hearth", "melt_hot"): (0.0, 8.0, 10.0, 16.0),     # marche : bain en fusion (émission 13, sans ombrage)
    ("hearth", "jamb_front"): (10.0, 0.0, 12.0, 8.0),   # face avant des jambages (2 px) et des barreaux (1 px, colonnes 0..1)
    ("hearth", "jamb_outer"): (12.0, 0.0, 14.0, 8.0),   # flancs extérieurs des jambages
    ("hearth", "jamb_inner"): (14.0, 0.0, 16.0, 8.0),   # flancs intérieurs des jambages et des barreaux : couleurs de revenu
    # console : pupitre anthracite ; linteau, dessous chaud et cuivre des conduites (faute de place dans « hearth »)
    ("console", "panel"): (0.0, 0.0, 9.0, 8.5),         # façade du pupitre (u = 13 − x, v = 12,5 − y ; voyants devant u 0..3,5, v 1,25..2)
    ("console", "lamp_off"): (10.0, 0.0, 11.0, 1.0),    # voyant vert éteint (repos ; face, flancs, dessus et dessous en fenêtres)
    ("console", "lamp_amber"): (11.5, 0.0, 12.5, 1.0),  # voyants ambre et rouge : peints, fixes, non émissifs
    ("console", "lamp_red"): (13.0, 0.0, 14.0, 1.0),
    ("console", "lamp_on"): (14.5, 0.0, 15.5, 1.0),     # voyant vert allumé (état active : émission 15, sans ombrage)
    ("console", "flue"): (10.0, 2.0, 16.0, 8.0),        # dessus du bord de la cheminée (u = x − 19, v = z − 6)
    ("console", "lintel"): (0.0, 9.0, 16.0, 12.0),      # face avant du linteau (u = 24 − x, v = 30 − y ; bouche sous u 3..13)
    ("console", "warm_under"): (0.0, 12.0, 16.0, 14.0), # dessous du linteau, dessus du seuil : couleurs de revenu
    ("console", "pipe"): (0.0, 14.0, 16.0, 16.0),       # cuivre lisse des conduites (fenêtre tournée de 90° : u le long du tube)
}
RF_TEMPER = ((0.0, (84, 96, 136)), (0.35, (114, 82, 112)), (0.7, (152, 104, 66)), (1.0, (180, 142, 86)))   # bleu, pourpre, bronze, paille
RF_SOOT, RF_BRICK, RF_MORTAR = (24, 21, 20), (62, 46, 40), (36, 30, 28)
RF_SLAG_L, RF_SLAG, RF_SLAG_D = (112, 104, 98), (72, 64, 60), (40, 36, 34)
RF_CU_HI = (252, 204, 150)


def rf_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["refinery"])


def rf_vessel(name):
    """Acier de cuve brossé (famille de la coque du gros réacteur, LR_STEEL un peu assombri : la cuve se détache de la couronne et du
    socle gris clair), en uv projetées : rangées brossées, chaque virole un peu plus claire en haut ; couture des viroles au milieu de la case (v = 8 : y = 24, 40, 56) bordée d'une rangée de rivets tous les
    2 px ; virole haute en trois tôles (coutures verticales aux quarts, u = 4 et 12 : x = 12 et 20 en façade, symétriques autour du
    joint x = 16), rivées ; virole basse d'une tôle par pan ; patine légère (crasse diffuse, quelques coulures sous les rivets,
    éraflures)."""
    r = rng(name)
    t = Tex()
    z = rf_zone(t, "vessel", "plate")                   # 32 × 32 : j = 0 en haut de la case
    rows = [1.0 + r.uniform(-0.035, 0.035) for _ in range(z.h)]
    z.fill(lambda i, j: shade(LR_STEEL, rows[j] * (0.985 - 0.07 * (j % 16) / 15) + r.uniform(-0.012, 0.012)))
    li_patina(t, r, grime=3, scuffs=3, strength=0.4)
    z.hline(15, LR_STEEL_DD, 0.45)                      # couture des viroles
    z.hline(16, LR_STEEL_W, 0.3)
    for i0 in (7, 23):                                  # coutures verticales de la virole haute
        z.vline(i0, LR_STEEL_DD, 0.4, 0, 14)
        z.vline(i0 + 1, LR_STEEL_W, 0.22, 0, 14)
        for j in (2, 6, 10):
            z.blend(i0 + 3, j, LR_STEEL_W, 0.5)
            z.blend(i0 + 3, j + 1, LR_STEEL_DD, 0.35)
    for i in range(1, z.w, 4):                          # rivets de la couture des viroles, coulures
        z.blend(i, 17, LR_STEEL_W, 0.5)
        z.blend(i, 18, LR_STEEL_DD, 0.35)
        if r.random() < 0.3:
            for d in range(r.randint(3, 6)):
                z.blend(i, 19 + d, GRIME, 0.09 * (1.0 - d / 6))
    return t


def rf_casing(name):
    """Gris clair SE (famille du berceau du gros réacteur). Plinthe du socle : arête haute claire, bande hachurée ocre et anthracite en
    biais (période 8 texels : raccord exact d'une case à l'autre et aux angles), pied à l'ombre ; elle sert aussi au seuil de la bouche.
    Cerclages en acier sombre : arête claire, boulons chromés tous les 4 px, ombre au bas (2 px) et plat inférieur au pied (3 px).
    Plaque signalétique d'aluminium (logo bleu-vert, trois lignes gravées, vis). Trou d'homme : couvercle rond d'acier sombre bombé,
    joint noir, bride à huit boulons sur une plaque claire vissée aux coins."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    li_patina(t, r, grime=2, scuffs=3, strength=0.5)
    pl = rf_zone(t, "casing", "plinth")                 # 32 × 8
    edge = (LI_W, LI_L, None, None, None, None, LI_D, mix(LI_D, GRIME, 0.35))

    def plinth(i, j):
        if 2 <= j <= 5:
            return li_grain(r, (SR_OCHRE_L if j == 2 else SR_OCHRE) if (i + j) % 8 < 4 else ANTH_DD, 0.04)
        return li_grain(r, edge[j], 0.03)
    pl.fill(plinth)
    for i in range(pl.w):
        for j in (2, 5):
            if r.random() < 0.07:
                pl.blend(i, j, LI_D if pl.get(i, j)[0] < 100 else ANTH, 0.35)
    hp = rf_zone(t, "casing", "hoop")                   # 32 × 6
    prof = (LR_HATCH_L, LR_HATCH, LR_HATCH, LR_HATCH_D, LR_HATCH, mix(LR_HATCH_D, GRIME, 0.3))
    hp.fill(lambda i, j: li_grain(r, prof[j], 0.03))
    bat_chips(hp, r, [(i, 0) for i in range(hp.w)], 0.08, 0.35)
    for i in range(3, hp.w, 8):
        bat_screw(hp, i, 1)
    np_ = rf_zone(t, "casing", "nameplate")             # 16 × 10 : i = 0 à gauche vu du nord
    for j in range(np_.h):
        for i in range(np_.w):
            border = i in (0, np_.w - 1) or j in (0, np_.h - 1)
            np_.set(i, j, li_grain(r, AL_D if border else (AL_W if j == 1 else AL_L), 0.02))
    for (i, j), c in (((2, 2), SR_TEAL_L), ((3, 2), SR_TEAL), ((4, 2), SR_TEAL), ((2, 3), SR_TEAL), ((3, 3), SR_TEAL),
                      ((4, 3), SR_TEAL_D), ((2, 4), SR_TEAL), ((3, 4), SR_TEAL_D), ((4, 4), SR_TEAL_D)):
        np_.set(i, j, c)
    for j, cols, k in ((2, (6, 7, 8, 10, 11, 12, 13), 0.55), (4, (6, 7, 9, 10, 11), 0.4), (6, (2, 3, 4, 6, 7, 8, 9, 11, 12), 0.35)):
        for i in cols:
            np_.blend(i, j, AL_DD, k)
    for i, j in ((1, 1), (np_.w - 2, 1), (1, np_.h - 2), (np_.w - 2, np_.h - 2)):
        np_.set(i, j, CHR_D)
    hz = rf_zone(t, "casing", "hatch")                  # 16 × 18 : couvercle de rayon 3,5 centré en (4 ; 4,5)
    for j in range(hz.h):
        for i in range(hz.w):
            du, dv = hz.u(i) - 4.0, hz.v(j) - 4.5
            d = math.hypot(du, dv)
            if d <= 2.75:
                c = mix(LR_HATCH, LR_HATCH_L, max(0.0, min(1.0, -(du + dv) / 3.5)))
            elif d <= 3.0:
                c = ANTH_DD
            elif d <= 3.5:
                c = LR_HATCH_D
            else:
                border = i in (0, hz.w - 1) or j in (0, hz.h - 1)
                c = (LI_W if i == 0 or j == 0 else LI_D) if border else hz.get(i, j)
            hz.set(i, j, li_grain(r, c, 0.025))
    for k in range(8):
        a = math.radians(22.5 + 45.0 * k)
        hz.set(hz.i(4.0 + 3.25 * math.cos(a)), hz.j(4.5 + 3.25 * math.sin(a)), CHR_L)
    for i, j in ((1, 1), (hz.w - 3, 1), (1, hz.h - 3), (hz.w - 3, hz.h - 3)):
        bat_screw(hz, i, j)
    return t


def rf_hearth(name):
    """Bouche de fonte. En marche (melt_hot) : chambre orange vif à langues plus claires qui montent, surface du bain blanc-jaune, bain
    en fusion moucheté de croûtes ; au repos (melt_cold) : chambre noire de suie devant un fond de briques réfractaires, bain figé
    gris-brun craquelé à la croûte plus claire. Jambages d'anthracite (face avant à arête claire, flancs extérieurs vissés) ; flancs
    intérieurs aux couleurs de revenu (paille au bas près du bain, bleu en haut), aux deux états : rien n'y est émissif."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    hot = rf_zone(t, "hearth", "melt_hot")              # 20 × 16 : j = 0 sous le linteau, surface du bain en rangée 11
    raw = [r.uniform(1.5, 9.0) for _ in range(hot.w)]
    tongues = [(raw[i - 1] + 2 * raw[i] + raw[(i + 1) % hot.w]) / 4 for i in range(hot.w)]

    def melt(i, j):
        if j <= 10:
            c = ramp(((0, GLOW_D), (3, GLOW), (10, mix(GLOW, GLOW_L, 0.45))), j)
            h = 11 - j                                  # hauteur au-dessus du bain
            if h <= tongues[i]:
                c = mix(c, GLOW_L, 0.2 + 0.5 * (1.0 - h / (tongues[i] + 1.0)))
            return li_grain(r, c, 0.03)
        if j == 11:
            return li_grain(r, GLOW_W, 0.02)
        p = r.random()
        return li_grain(r, GLOW_W if p < 0.12 else (GLOW if p < 0.24 else (GLOW_D if p < 0.27 else GLOW_L)), 0.03)
    hot.fill(melt)
    cold = rf_zone(t, "hearth", "melt_cold")

    def slag(i, j):
        if j <= 10:
            mortar = j % 4 == 3 or (i + (4 if (j // 4) % 2 else 0)) % 8 == 0
            c = RF_MORTAR if mortar else RF_BRICK
            return li_grain(r, mix(c, RF_SOOT, max(0.2, 0.75 - 0.06 * j)), 0.05)
        if j == 11:
            return li_grain(r, RF_SLAG_L, 0.04)
        p = r.random()
        return li_grain(r, RF_SLAG_D if p < 0.14 else (RF_SLAG_L if p > 0.9 else RF_SLAG), 0.04)
    cold.fill(slag)
    x, y = 3, 12
    for _ in range(14):                                 # craquelure du bain figé
        cold.set(x, y, RF_SLAG_D)
        x = min(cold.w - 1, x + 1)
        y = min(cold.h - 1, max(12, y + r.choice((-1, 0, 1))))
    jf = rf_zone(t, "hearth", "jamb_front")             # 4 × 16
    jf.fill(lambda i, j: li_grain(r, mix((ANTH_L, ANTH, ANTH, ANTH_D)[i], GRIME, 0.04 * max(0, j - 10)), 0.03))
    jo = rf_zone(t, "hearth", "jamb_outer")
    jo.fill(lambda i, j: li_grain(r, ANTH_L if j == 0 else ANTH_D, 0.03))
    for j in (2, 12):
        bat_screw(jo, 1, j)
    ji = rf_zone(t, "hearth", "jamb_inner")
    ji.fill(lambda i, j: li_grain(r, mix(ramp(RF_TEMPER, (j + 0.5) / ji.h), ANTH, 0.35), 0.05))
    return t


def rf_console(name):
    """Pupitre anthracite : ombre de l'auvent en haut, bandeau sombre derrière les trois voyants, écran bleu-vert à courbe et graduations
    dans son cadre, deux interrupteurs chromés, bouton d'arrêt rouge, grille d'aération et crasse au pied ; voyant vert éteint (vert
    sombre, repos) et allumé (vert vif à reflet blanc, état active : émission 15 posée par la maquette), voyants ambre et rouge (peints,
    fixes). Gueule de la cheminée : rebord éclairé, lèvre, conduit noir de suie barré de deux traverses. Linteau de la bouche :
    acier anthracite, arête haute claire, deux boulons au-dessus des jambages, suie au-dessus de l'ouverture. Dessous chaud : couleurs
    de revenu. Cuivre lisse des conduites d'angle : un tube ombré comme un cylindre (sans collier ni joint : aucun anneau peint),
    léger ternissement."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    p = rf_zone(t, "console", "panel")                  # 18 × 17 : i = 0 à x = 13, j = 0 à y = 12,5
    p.hline(0, ANTH_DD, 0.45)
    p.hline(1, ANTH_DD, 0.2)
    p.vline(0, ANTH_L, 0.3, 2)
    p.vline(-1, ANTH_DD, 0.4)
    p.hline(-1, ANTH_DD, 0.45)
    for j in range(13, 16):
        p.hline(j, GRIME, 0.06 * (j - 12), 1, -2)
    p.rect(0, 2, 7, 4, ANTH_DD, 0.6)                    # bandeau des voyants (u 0..4, v 1..2,5)
    p.rect(9, 2, 16, 10, ANTH_DD, 1.0)                  # écran (u 4,5..8,5, v 1..5,5) dans son cadre
    p.rect(10, 3, 15, 9, SR_GLASS, 1.0)
    for i in range(10, 16):
        p.set(i, 8 - (i - 10) // 2 - (1 if i == 15 else 0), SR_TEAL_L)
        if i % 2 == 0:
            p.set(i, 9, SR_TEAL_D)
    p.hline(3, SR_TEAL_D, 0.6, 10, 12)
    p.blend(10, 3, SR_GLASS_L, 0.5)
    for i in (2, 5):                                    # interrupteurs
        p.set(i, 6, ANTH_DD)
        p.set(i, 7, CHR_L)
        p.set(i, 8, CHR_D)
    for (i, j), c in (((2, 10), mix(RED, WHITE, 0.35)), ((3, 10), RED), ((2, 11), RED), ((3, 11), RED_D)):
        p.set(i, j, c)                                  # bouton d'arrêt
    p.rect(1, 9, 4, 9, ANTH_DD, 0.3)
    for j in (13, 15):                                  # grille d'aération
        p.hline(j, ANTH_DD, 0.65, 3, 14)
    for key, (hi, base, lo) in ((("console", "lamp_on"), (mix(LED_G, WHITE, 0.6), LED_G, mix(LED_G, LED_G_D, 0.4))),
                                (("console", "lamp_off"), (mix(LED_G_D, LED_G, 0.35), LED_G_D, ANTH_DD)),
                                (("console", "lamp_amber"), (AMBER_L, AMBER, AMBER_D)),
                                (("console", "lamp_red"), (mix(LED_R, WHITE, 0.35), LED_R, RED_D))):
        z = rf_zone(t, *key)                            # 2 × 2
        z.fill(lambda i, j, b=base, lo=lo: lo if (i, j) == (1, 1) else b)
        z.set(0, 0, hi)
    f = rf_zone(t, "console", "flue")                   # 12 × 12
    for j in range(f.h):
        for i in range(f.w):
            e = min(i, j, f.w - 1 - i, f.h - 1 - j)
            if e == 0:
                c = ANTH_L if i == 0 or j == 0 else ANTH_DD
            elif e == 1:
                c = mix(ANTH_D, GRIME, 0.3)
            else:
                c = mix(RF_SOOT, INK, 0.5) if e > 3 else RF_SOOT
                if j in (4, 7) and 1 < i < f.w - 2:
                    c = ANTH_D
            f.set(i, j, li_grain(r, c, 0.04))
    lt = rf_zone(t, "console", "lintel")                # 32 × 6
    lt.fill(lambda i, j: li_grain(r, (ANTH_L, ANTH, ANTH, ANTH, ANTH_D, ANTH_DD)[j], 0.03))
    for i in range(4, 28):
        for j in (3, 4, 5):
            k = (0.16 + 0.12 * (j - 3)) * (1.0 - abs(i - 15.5) / 14.0)
            lt.blend(i, j, RF_SOOT, k)
    for i in (3, 27):
        bat_screw(lt, i, 1)
    wu = rf_zone(t, "console", "warm_under")            # 32 × 4
    walk = [r.uniform(0.4, 0.95) for _ in range(wu.w)]
    walk = [(walk[i - 1] + 2 * walk[i] + walk[(i + 1) % wu.w]) / 4 for i in range(wu.w)]
    wu.fill(lambda i, j: li_grain(r, mix(ramp(RF_TEMPER, walk[i]), ANTH, 0.4), 0.04))
    pp = rf_zone(t, "console", "pipe")                  # 32 × 4 : u le long du tube ; rangée 3 à gauche de la face, 0 à droite
    prof = (CU_DD, CU, mix(CU_L, RF_CU_HI, 0.35), CU_D)
    pp.fill(lambda i, j: shade(prof[j], 1.0 + r.uniform(-0.035, 0.035)))
    for _ in range(6):
        pp.blend(r.randrange(pp.w), r.randrange(pp.h), CU_DD, 0.25)
    pp.blend(r.randrange(pp.w), 0, VERDIGRIS_D, 0.3)
    return t


def roles_refinery():
    """Raffinerie 2×4×2 (zones de BLOCK_ZONES["refinery"]). Rôles : « vessel » (acier de cuve brossé en uv projetées : viroles rivées,
    patine légère), « casing » (gris clair SE : plinthe hachurée tout le tour, cerclages boulonnés, plaque signalétique, trou
    d'homme), « hearth » (bouche de fonte : bain figé au repos, en fusion en marche ; jambages), « console » (pupitre à écran et
    voyants, voyant vert éteint et allumé, gueule de la cheminée ; linteau, dessous chaud et cuivre lisse des conduites d'angle, faute de place dans « hearth »).
    Aucun nom d'ancienne texture (refinery_tank, _furnace, _parts)."""
    return {"vessel": rf_vessel, "casing": rf_casing, "hearth": rf_hearth, "console": rf_console}


# Cockpit 1×2×3 (tools/maquettes/blockbench/cockpit.bbmodel, forme validée le 2026-11-12). Quatre rôles (plafond du GUIDE §7.1
# jusqu'à 8 cases) : deux tuiles entières en uv projetées (« canopy », « seat »), une tuile projetée de la masse arrière (« mass »)
# et l'atlas à zones « console ». Conventions des uv projetées posées par le pilote : flanc ouest u = z − 16 k, flanc est en miroir
# (uv retournée en u, donc même z des deux côtés), v = 16 − (y − 16 k) ; dos u = x ; dessus u = x, v = z − 16 k.
# Vitrage : écart voulu au §6.5 (verrière opaque) : la consigne du joueur le veut transparent et teinté. Le jeu déduit la couche de
# rendu de l'alpha de la texture, quad par quad (docs/api-26.1.md, « Couche de rendu ») : alpha partiel partout dans cockpit_canopy,
# donc translucide sans rien changer au code ; de l'intérieur, les faces arrière ne sont pas dessinées (on voit à travers, sans teinte).
BLOCK_ZONES["cockpit"] = {
    # canopy : la tuile entière (pare-brise, vitrage du toit, vitres latérales en fenêtres projetées)
    ("canopy", "glass"): (0.0, 0.0, 16.0, 16.0),
    # mass : tôle de la masse arrière, la tuile entière (flancs, dos, dessus)
    ("mass", "plate"): (0.0, 0.0, 16.0, 16.0),
    # seat : capitonnage du siège, la tuile entière (uv projetées du siège)
    ("seat", "cushion"): (0.0, 0.0, 16.0, 16.0),
    # console : lisse du flanc (y 8..10,5 ; u = z − 16 k), pupitre, feu du nez, plaques de danger
    ("console", "rail_side"): (0.0, 0.0, 16.0, 2.5),    # flanc de la lisse et son bout avant (v = 0 en haut : arête claire)
    ("console", "rail_top"): (0.0, 2.5, 16.0, 3.5),     # dessus de la lisse (face tournée de 90° : u le long de la lisse)
    ("console", "rail_under"): (0.0, 3.5, 16.0, 4.5),   # dessous de la lisse, à l'ombre (tourné de 90°)
    ("console", "panel"): (0.0, 4.5, 11.0, 11.0),       # façade du pupitre (u = x − 2,5, v = 21,864 − y) ; l'écran y est peint
    ("console", "plate"): (0.0, 11.0, 6.0, 14.5),       # plaques de danger des flancs de la masse (u = z − 36) : triangle « ! »
    ("console", "lamp"): (6.0, 11.0, 8.0, 13.0),        # feu rond du nez, 2 × 2 px (émission 8, sans ombrage)
}
CK_SCREEN = (1.0, 5.5, 10.0, 10.0)      # fenêtre de l'écran dans « panel » : x 3,5..12,5, y 16,364..20,864 (uv de l'élément émissif)
CK_RAIL_BOLTS = 8                       # pas des boulons de la lisse en texels (4 px : z ≡ 2 mod 4, raccord exact d'une case à l'autre)
CANOPY_D, CANOPY, CANOPY_L = (16, 50, 66), (36, 98, 120), (120, 206, 228)   # GUIDE §6.5, mêmes valeurs que tools/gen_textures.py
CK_GLASS_ALPHA, CK_GLINT_ALPHA = 118, 172                                    # vitre teintée, reflets (jamais 0 ni 255)
SCREEN_D, SCREEN, SCREEN_L, SCREEN_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)   # écran (gen_textures)


def ck_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["cockpit"])


def ck_canopy(name):
    """Vitrage teinté translucide (CANOPY_*) en uv projetées : fond bleu-vert sombre à peine marbré, alpha 118 (on voit le pilote et
    le pupitre derrière), deux reflets en biais plus clairs et plus couvrants (droites x + y constantes : raccord exact d'une case à
    l'autre, période 32), fine poussière ; aucun texel opaque ni vide (couche translucide sur tout le quad)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, CANOPY_D, mix(CANOPY_D, INK, 0.4), CANOPY, 0.04)
    alpha = [[CK_GLASS_ALPHA + r.randint(-6, 6) for _ in range(N)] for _ in range(N)]
    for y in range(N):
        for x in range(N):
            k = (x + y) % N
            glint = 0.0
            if k in (4, 5, 6):                                  # reflet large
                glint = 0.55 if k == 5 else 0.35
            elif k == 9:                                        # reflet fin
                glint = 0.3
            elif k in (20, 21):
                glint = 0.18
            if glint:
                t.blend(x, y, CANOPY_L, glint)
                alpha[y][x] = int(CK_GLASS_ALPHA + (CK_GLINT_ALPHA - CK_GLASS_ALPHA) * glint / 0.55)
    for _ in range(10):                                         # poussière
        x, y = r.randrange(N), r.randrange(N)
        t.blend(x, y, LI_GRIME, 0.35)
        alpha[y][x] = min(200, alpha[y][x] + 24)
    for y in range(N):
        for x in range(N):
            c = t.get(x, y)
            t.set(x, y, (c[0], c[1], c[2], alpha[y][x]))
    return t


def ck_mass(name):
    """Tôle gris clair SE de la masse arrière, en uv projetées (même fond que se_plate, pour raccorder au cadre) : joints de panneaux
    horizontaux à v = 4 et 11 (y = 12 et 28, 5 et 21 : le premier tombe sur la limite des bandeaux autour de la plaque de danger),
    verticaux à u = 1 et 15 (jamais sur un bord de case, GUIDE §5.2), rangées de rivets de part et d'autre du joint haut (v 2,5 et
    5) tous les 2 px, et sous le joint bas ; coulures légères sous les rivets, patine."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.12)
    li_patina(t, r, grime=3, scuffs=4)
    z = ck_zone(t, "mass", "plate")                     # 32 × 32
    for j0 in (7, 21):                                  # joints horizontaux : rangée sombre, rangée claire dessous
        z.hline(j0, LI_SEAM, 0.8)
        z.hline(j0 + 1, WHITE, 0.35)
    for i0 in (2, 29):                                  # joints verticaux
        z.vline(i0, LI_SEAM, 0.7)
        z.vline(i0 + 1, WHITE, 0.3)
    for j, first in ((5, 5), (10, 5), (24, 7)):         # rivets : tête claire, ombre en bas à droite
        for i in range(first, 28, 4):
            z.set(i, j, LI_W)
            z.blend(i + 1, j + 1, LI_SEAM, 0.55)
            z.blend(i, j + 1, LI_D, 0.35)
            if r.random() < 0.25:
                for d in range(r.randint(2, 4)):
                    z.blend(i, j + 2 + d, LI_GRIME, 0.12 * (1.0 - d / 4))
    return t


def ck_seat(name, cloth=(ANTH, ANTH_D, ANTH_L, ANTH_DD)):
    """Capitonnage du siège (anthracite ; {@code cloth} : teinte, ombre, lumière, couture) en uv projetées : carrés de 4 px (période
    8 texels, raccord exact), chacun bombé (clair en haut à gauche, ombré en bas à droite), coutures sombres piquées de points clairs,
    usure légère."""
    base, dark, light, seam = cloth
    r = rng(name)
    t = Tex()
    noise_fill(t, r, base, dark, light, 0.05)
    z = ck_zone(t, "seat", "cushion")
    for j in range(z.h):
        for i in range(z.w):
            a, b = i % 8, j % 8
            if a == 7 or b == 7:
                c = mix(seam, INK, 0.3)
                if (a == 7) != (b == 7) and (i + j) % 2 == 0:
                    c = mix(base, light, 0.5)           # points de couture
            else:
                k = (a + b) / 12.0                      # bombé : 0 en haut à gauche, 1 en bas à droite
                c = mix(mix(base, light, 0.55), dark, k)
            z.set(i, j, li_grain(r, mix(z.get(i, j), c, 0.8), 0.03))
    li_patina(t, r, grime=1, scuffs=3, strength=0.5)
    return t


def ck_console(name):
    """Atlas anthracite. Lisse du flanc en gris SE plus foncé que la coque : arête claire en haut, corps LI_D, ombre en bas, boulons
    chromés tous les 4 px ; dessus clair, dessous à l'ombre (la saillie n'est que de 0,5 px : la texture la marque). Façade du
    pupitre : arête haute claire, cadre sombre de l'écran, rangée de six voyants (vert, vert, ambre, vert, rouge, ambre) sous
    l'écran, voyants latéraux ambre et rouge ; écran bleu (éléments émissif 10) : cap gradué, horizon artificiel et maquette d'avion
    ambre, jauge d'énergie à gauche, échelle d'altitude à droite. Plaque de danger : triangle ambre plein au « ! » noir sur fond
    sombre, pied hachuré ambre et noir. Feu du nez : lentille ambre ronde à reflet blanc dans une bague sombre (coins)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    rs = ck_zone(t, "console", "rail_side")             # 32 × 5 : v = 0 en haut
    prof = (LI_W, LI_D, LI_D, mix(LI_D, LI_SEAM, 0.5), LI_SEAM)
    rs.fill(lambda i, j: li_grain(r, prof[j], 0.03))
    bat_chips(rs, r, [(i, 1) for i in range(rs.w)], 0.06, 0.3)
    for i in range(3, rs.w, CK_RAIL_BOLTS):
        bat_screw(rs, i, 1)
    rt = ck_zone(t, "console", "rail_top")
    rt.fill(lambda i, j: li_grain(r, LI_W if j == 0 else mix(LI_W, LI_L, 0.5), 0.02))
    ru = ck_zone(t, "console", "rail_under")
    ru.fill(lambda i, j: li_grain(r, mix(LI_SEAM, ANTH, 0.5), 0.03))
    p = ck_zone(t, "console", "panel")                  # 22 × 13 : i = 0 à x = 2,5, j = 0 en haut
    p.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    p.hline(0, ANTH_L, 0.6)
    p.vline(0, ANTH_L, 0.3, 1)
    p.vline(-1, ANTH_DD, 0.45)
    p.hline(-1, ANTH_DD, 0.5)
    si0, sj0, si1, sj1 = p.i(CK_SCREEN[0]), p.j(CK_SCREEN[1] - 4.5), p.i(CK_SCREEN[2]) - 1, p.j(CK_SCREEN[3] - 4.5) - 1
    p.rect(si0 - 1, sj0 - 1, si1 + 1, sj1, ANTH_DD, 1.0)   # cadre de l'écran (haut et côtés ; dessous : les voyants)
    for k, (i, c) in enumerate(((2, LED_G), (5, LED_G), (8, AMBER), (11, LED_G), (14, LED_R), (17, AMBER))):
        p.set(i, sj1 + 1, c)                            # rangée de voyants sous l'écran (2 texels chacun)
        p.set(i + 1, sj1 + 1, mix(c, WHITE, 0.3) if k % 2 == 0 else c)
    for (i, j), c in (((0, 3), AMBER), ((0, 4), AMBER_D), ((p.w - 1, 3), LED_R), ((p.w - 1, 4), LED_R_D)):
        p.set(i, j, c)                                  # voyants latéraux
    p.set(4, 1, LED_G)                                  # voyants du bandeau haut
    p.set(p.w - 5, 1, AMBER)
    s = AtZone(t, "console", "screen", {("console", "screen"): CK_SCREEN})   # 18 × 9
    s.fill(lambda i, j: SCREEN_D)
    for i in range(4, 14):                              # horizon artificiel : ciel, sol, ligne d'horizon
        for j in range(1, 9):
            s.set(i, j, mix(SCREEN, SCREEN_D, 0.25) if j < 6 else mix(SCREEN_D, INK, 0.35))
        s.set(i, 6, SCREEN_L)
    for i in range(4, 14, 2):                           # cap gradué
        s.set(i, 0, SCREEN_L)
    s.set(8, 0, AMBER_L)
    s.set(9, 0, AMBER_L)
    for i, j in ((5, 4), (6, 4), (7, 4), (10, 4), (11, 4), (12, 4), (8, 5), (9, 5)):
        s.set(i, j, AMBER_L)                            # maquette d'avion
    for j in range(1, 9):                               # jauge d'énergie à gauche, échelle d'altitude à droite
        s.set(1, j, SCREEN_L if j >= 3 else SCREEN)
        s.set(2, j, SCREEN_G if j >= 3 else SCREEN)
        s.set(15, j, SCREEN_L if j % 2 else SCREEN)
    s.set(16, 4, AMBER_L)
    s.set(14, 4, AMBER)
    s.vline(3, SCREEN, 0.5)
    s.vline(-4, SCREEN, 0.5)
    s.set(0, 0, SCREEN_G)
    pl = ck_zone(t, "console", "plate")                 # 12 × 7 : triangle de danger plein, « ! » noir, hachures au pied
    bang = {(5, 2), (6, 2), (5, 3), (6, 3), (5, 5), (6, 5)}

    def plate(i, j):
        if j == pl.h - 1:                               # pied hachuré ambre et noir
            return AMBER if (i // 2) % 2 == 0 else ANTH_DD
        if 5 - j <= i <= 6 + j:
            if (i, j) in bang:
                return INK
            return AMBER_D if i in (5 - j, 6 + j) and j > 0 else (AMBER_L if j <= 1 else AMBER)
        return ANTH_D if j else ANTH
    pl.fill(lambda i, j: li_grain(r, plate(i, j), 0.03))
    lp = ck_zone(t, "console", "lamp")                  # 4 × 4 : lentille ronde, coins de la bague
    lens = {(0, 0): CHR_DD, (3, 0): CHR_DD, (0, 3): CHR_DD, (3, 3): CHR_DD, (1, 1): mix(AMBER_L, WHITE, 0.7),
            (2, 1): AMBER_L, (1, 2): AMBER_L, (2, 2): AMBER, (0, 1): AMBER, (1, 0): AMBER, (0, 2): AMBER_D, (2, 0): AMBER,
            (3, 1): AMBER_D, (1, 3): AMBER_D, (3, 2): AMBER_D, (2, 3): AMBER_D}
    lp.fill(lambda i, j: lens[(i, j)])
    return t


def roles_cockpit():
    """Cockpit 1×2×3 (zones de BLOCK_ZONES["cockpit"]). Rôles : « canopy » (vitrage teinté translucide CANOPY_*, uv projetées),
    « mass » (tôle gris clair de la masse arrière : joints de panneaux et rivets, uv projetées), « seat » (capitonnage anthracite du
    siège) et « console » (lisse du flanc, pupitre à écran et voyants, feu du nez, plaques de danger). Le reste vient des matières
    se_plate (cadre, nez, coque basse avant), se_dark, se_chrome, se_hazard, se_vent et se_port. Aucun nom d'ancienne texture
    (cockpit_back, _front, _side, _top, supprimées à l'installation) ni d'emplacement commun."""
    return {"canopy": ck_canopy, "mass": ck_mass, "seat": ck_seat, "console": ck_console}


# Cabine passager : la cabine du cockpit (mêmes gabarits, mêmes zones), avec deux rôles repeints ; le vitrage (cockpit_canopy) et la
# tôle (cockpit_mass) sont ceux du cockpit, sans copie (MultiCellModels, sharedRoles).
PS_BLUE_DD, PS_BLUE_D, PS_BLUE, PS_BLUE_L, PS_BLUE_W = (18, 36, 56), (30, 62, 96), (46, 96, 144), (92, 152, 204), (176, 214, 240)


def ps_seat(name):
    """Capitonnage bleu, même piqûre que celui du cockpit : la couleur se voit à travers le vitrage et sur l'icône."""
    return ck_seat(name, (PS_BLUE, PS_BLUE_D, PS_BLUE_L, PS_BLUE_DD))


def ps_console(name):
    """Atlas « console » du cockpit, zones repeintes : lisse du flanc bleue (liseré visible de dehors), façade du pupitre sans voyants,
    écran de confort (fond bleu nuit, vague claire, ni horizon ni jauges), plaque bleue au pictogramme de passager assis à la place du
    triangle de danger, feu du nez blanc bleuté."""
    t = ck_console(name)
    r = rng(name + "/passager")
    rs = ck_zone(t, "console", "rail_side")             # 32 × 5 : v = 0 en haut
    prof = (PS_BLUE_W, PS_BLUE_L, PS_BLUE, PS_BLUE, PS_BLUE_D)
    rs.fill(lambda i, j: li_grain(r, prof[j], 0.03))
    for i in range(3, rs.w, CK_RAIL_BOLTS):
        bat_screw(rs, i, 1)
    rt = ck_zone(t, "console", "rail_top")
    rt.fill(lambda i, j: li_grain(r, PS_BLUE_W if j == 0 else PS_BLUE_L, 0.02))
    p = ck_zone(t, "console", "panel")                  # 22 × 13
    p.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    p.hline(0, ANTH_L, 0.6)
    p.vline(0, ANTH_L, 0.3, 1)
    p.vline(-1, ANTH_DD, 0.45)
    p.hline(-1, ANTH_DD, 0.5)
    si0, sj0, si1, sj1 = p.i(CK_SCREEN[0]), p.j(CK_SCREEN[1] - 4.5), p.i(CK_SCREEN[2]) - 1, p.j(CK_SCREEN[3] - 4.5) - 1
    p.rect(si0 - 1, sj0 - 1, si1 + 1, sj1, ANTH_DD, 1.0)
    s = AtZone(t, "console", "screen", {("console", "screen"): CK_SCREEN})   # 18 × 9
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.12 * j / 8))
    for i, j in enumerate((5, 4, 4, 3, 3, 4, 4, 5, 5, 6, 6, 5, 5, 4, 4, 3, 3, 4)):   # vague calme, d'un bord à l'autre
        s.set(i, j, SCREEN_L)
        for d in range(j + 1, 9):
            s.set(i, d, mix(SCREEN, SCREEN_D, 0.35 + 0.08 * (d - j)))
    pl = ck_zone(t, "console", "plate")                 # 12 × 7 : passager assis de profil, tourné vers la gauche
    seated = {(6, 0), (7, 0), (6, 1), (7, 1), (6, 2), (7, 2), (6, 3), (7, 3), (4, 4), (5, 4), (6, 4), (7, 4), (4, 5), (4, 6), (3, 6)}
    chair = {(9, 1), (9, 2), (9, 3), (9, 4), (9, 5), (8, 5), (7, 5), (6, 5)}
    pl.fill(lambda i, j: li_grain(r, WHITE if (i, j) in seated else PS_BLUE_W if (i, j) in chair else PS_BLUE_D, 0.03))
    lp = ck_zone(t, "console", "lamp")                  # 4 × 4 : même lentille, blanc bleuté
    lens = {(1, 1): WHITE, (2, 1): PS_BLUE_W, (1, 2): PS_BLUE_W, (2, 2): PS_BLUE_L}
    lp.fill(lambda i, j: CHR_DD if (i, j) in ((0, 0), (3, 0), (0, 3), (3, 3)) else lens.get((i, j), PS_BLUE_L))
    return t


def roles_passenger_cabin():
    """Cabine passager : rôles « seat » (capitonnage bleu) et « console » (liseré bleu, écran sans instruments, pictogramme) dans les
    zones de BLOCK_ZONES["cockpit"] ; « canopy » et « mass » restent les textures du cockpit."""
    return {"seat": ps_seat, "console": ps_console}


# Trieur de convoyeurs (tools/maquettes/blockbench/conveyor_sorter.bbmodel, fiche 10), 1×1×1, sens du flux : arrière (z = 16, entrée)
# vers avant (z = 0, sortie). Modèle invariant par quart de tour autour de l'axe z (24 orientations, roulis compris) : les quatre
# flancs prennent les mêmes zones. Conventions des zones (u, v en unités de modèle, fenêtres en coordonnées de zone) :
#   - cage : u le long de la pièce, depuis le coin du bloc (traverses) ou depuis l'avant (longerons) ; v = 0 à l'arête du bloc ;
#   - fond des baies : u en travers du flanc, v le long du flux (v = 0 à l'avant) ;
#   - bras des chevrons : u le long du bras, depuis la pointe ; v en travers (dessus) ou depuis l'arête haute (flancs).
# Toutes les petites zones (moins de 8 px) tiennent dans un quadrant (le palier partiel ne les coupe pas).
BLOCK_ZONES["conveyor_sorter"] = {
    # casing : cage gris clair SE, traverses de bout « en moulinet » (14 × 2 × 3) et longerons 2 × 2 le long de z
    ("casing", "ring_front"): (0.0, 0.0, 14.0, 2.0),    # face d'about des traverses (z = 0 ou 16) : coin du bloc en u 0..2
    ("casing", "ring_back"): (0.0, 2.0, 14.0, 4.0),     # face tournée vers la baie du flanc (z = 3 ou 13) : v = 0 à l'enveloppe
    ("casing", "ring_out_front"): (0.0, 4.0, 14.0, 7.0),   # face extérieure des traverses avant (flanc) : bande verte, v = 0 au bout
    ("casing", "ring_out_back"): (0.0, 7.0, 14.0, 10.0),   # face extérieure des traverses arrière : bande ambre, v = 0 au bout
    ("casing", "ring_in"): (0.0, 10.0, 14.0, 13.0),     # face intérieure (baie d'about) : v = 0 au bout du bloc
    ("casing", "ring_end"): (14.0, 0.0, 16.0, 3.0),     # bout de traverse sur l'enveloppe (2 × 3, coin du flanc)
    ("casing", "post_out"): (0.0, 13.0, 10.0, 15.0),    # longerons, faces extérieures 10 × 2 (z 3..13, avant à gauche) : v = 0 à l'arête
    ("casing", "post_in"): (14.0, 3.0, 16.0, 13.0),     # longerons, joues dans la baie 2 × 10 : u = 0 au bord de l'enveloppe, v = 0 à l'avant
    # bay : fond des baies des flancs (grille de filtre) et chevrons en relief
    ("bay", "floor"): (0.0, 0.0, 12.0, 10.0),           # fond de baie 12 × 10 (x ou y 2..14, z 3..13), v = 0 à l'avant
    ("bay", "arm_top"): (0.0, 10.5, 10.0, 12.0),        # dessus d'un bras 10 × 1,5 (le bras court prend la fenêtre u 1,5..10)
    ("bay", "arm_side"): (0.0, 12.5, 10.0, 14.0),       # flancs d'un bras 10 × 1,5
    ("bay", "arm_end"): (12.5, 0.5, 14.0, 2.0),         # pointe du chevron (bout du bras long) 1,5 × 1,5
    # ports : manchon de sortie (vert), brides de sortie et d'entrée, voyant maître ; le manchon d'entrée est se_port (ambre)
    ("ports", "out_face"): (0.0, 0.0, 6.0, 6.0),        # bouche du manchon de sortie 6 × 6 (cadre vert, comme se_port)
    ("ports", "out_collar"): (8.0, 0.0, 14.0, 3.0),     # collier du manchon de sortie 6 × 3 : v = 0 à la lèvre (bout du bloc)
    ("ports", "led"): (6.5, 0.5, 7.5, 1.5),             # voyant maître 1 × 1 (émission 15)
    ("ports", "led_side"): (6.5, 2.0, 7.5, 2.5),        # chants du voyant 1 × 0,5
    ("ports", "out_flange_side"): (8.0, 3.5, 16.0, 4.5),   # chant de la bride de sortie 8 × 1
    ("ports", "in_flange_side"): (8.0, 5.0, 16.0, 6.0),    # chant de la bride d'entrée 8 × 1
    ("ports", "out_flange"): (0.0, 8.0, 8.0, 16.0),     # bride de sortie 8 × 8 (le centre 6 × 6 est sous le manchon)
    ("ports", "in_flange"): (8.0, 8.0, 16.0, 16.0),     # bride d'entrée 8 × 8
}
# Vert de sortie : un vert d'eau (plus bleu que LED_G) qui se distingue de l'ambre d'entrée aussi pour un daltonien rouge-vert.
CS_G_W, CS_G_L, CS_G, CS_G_D, CS_G_DD = (196, 250, 220), (128, 230, 180), (58, 190, 132), (28, 116, 80), (18, 70, 50)


def cs_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["conveyor_sorter"])


def cs_casing(name):
    """Cage gris clair SE (famille des batteries et des réacteurs) : arêtes du bloc éclairées et écaillées, coins des traverses
    biseautés à vis, joint entre le coin et la traverse, vis ; sur la face extérieure des traverses, une bande peinte qui dit le sens
    depuis chaque flanc (verte au bout de sortie, ambre au bout d'entrée) ; longerons à gorges près des bouts ; faces tournées vers
    les baies à l'ombre, plus sombres au pied (contre le fond de baie) ; crasse légère."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    rf, rb, ri = (cs_zone(t, "casing", n) for n in ("ring_front", "ring_back", "ring_in"))   # 28 × 4, 4, 6
    rof, rob = cs_zone(t, "casing", "ring_out_front"), cs_zone(t, "casing", "ring_out_back")   # 28 × 6
    re_, po, pi = cs_zone(t, "casing", "ring_end"), cs_zone(t, "casing", "post_out"), cs_zone(t, "casing", "post_in")
    bat_tint(rb, LI_D, 0.3)
    bat_tint(ri, LI_D, 0.4)
    bat_tint(pi, LI_D, 0.35)
    for z in (rf, rof, rob, po, re_):
        z.fill(lambda i, j, z=z: mix(z.get(i, j), LI_L, 0.25))
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    # face d'about : coin biseauté à vis (u 0..2), joint, deux vis
    rf.hline(0, LI_W, 0.6)
    rf.hline(-1, LI_D, 0.45)
    rf.vline(0, LI_W, 0.5, 0, 3)
    rf.vline(3, LI_D, 0.35, 1, 3)
    rf.vline(4, LI_SEAM, 0.6, 0, 3)
    rf.vline(5, WHITE, 0.2, 0, 3)
    bat_screw(rf, 1, 1)
    for i in (12, 21):
        bat_screw(rf, i, 1)
    bat_chips(rf, r, [(i, 0) for i in range(rf.w)] + [(0, j) for j in range(rf.h)], 0.12)
    # faces extérieures (flancs) : arête du bout claire, joint du coin, bande de sens peinte, bord de baie un peu sombre
    for ro, (light, base, dark) in ((rof, (CS_G_L, CS_G, CS_G_D)), (rob, (AMBER_L, AMBER, AMBER_D))):
        ro.hline(0, LI_W, 0.55)
        ro.hline(-1, LI_D, 0.35)
        ro.vline(4, LI_SEAM, 0.55)
        ro.vline(5, WHITE, 0.2)
        ro.vline(0, LI_W, 0.35)
        for i in range(6, 26):                          # bande peinte (x 3..13), rangées 2 et 3, usée aux bords
            ro.set(i, 2, li_grain(r, light if i < 25 else base, 0.03))
            ro.set(i, 3, li_grain(r, base if i < 25 else dark, 0.03))
            ro.blend(i, 4, dark, 0.25)
        for _ in range(4):                              # écailles : la tôle paraît
            ro.blend(r.randint(6, 25), r.randint(2, 3), LI_L, 0.6)
        bat_chips(ro, r, [(i, 0) for i in range(ro.w)] + [(0, j) for j in range(ro.h)], 0.1)
        for j in range(ro.h):                           # crasse qui coule depuis la baie
            ro.hline(j, GRIME, 0.03 * j)
    re_.hline(0, LI_W, 0.55)
    re_.vline(0, LI_W, 0.4)
    re_.hline(-1, LI_D, 0.3)
    bat_chips(re_, r, [(i, 0) for i in range(re_.w)] + [(0, j) for j in range(re_.h)], 0.3)
    # faces dans les baies : bord éclairé, pied sombre
    rb.hline(0, LI_L, 0.45)
    rb.hline(-1, ANTH, 0.35)
    ri.hline(0, LI_L, 0.45)
    ri.hline(-1, ANTH, 0.4)
    ri.hline(-2, ANTH, 0.15)
    pi.vline(0, LI_L, 0.4)                              # 4 × 20 : i = 0 au bord de l'enveloppe, j le long de z
    pi.vline(-1, ANTH, 0.35)
    for j in (2, pi.h - 3):
        pi.hline(j, LI_SEAM, 0.35)
    # longerons : arête du coin, bord de baie, gorges à 1 px des bouts, vis au milieu
    po.hline(0, LI_W, 0.55)
    po.hline(-1, LI_L, 0.3)
    for i in (2, po.w - 3):
        po.vline(i, LI_SEAM, 0.55)
        po.vline(i + 1, WHITE, 0.25)
    bat_screw(po, po.w // 2 - 1, 1)
    bat_chips(po, r, [(i, 0) for i in range(po.w)], 0.14, 0.55)
    return t


def cs_bay(name):
    """Fond des baies : grille de filtre anthracite, fentes longitudinales (dans le sens du flux) entre des barreaux à arête claire,
    bandeaux pleins aux deux bouts, peigne ambre (dents au bout arrière des fentes, côté entrée), ombre contre la cage ; bras des
    chevrons en acier poli (dessus clair brossé, flancs sombres, pointe)."""
    r = rng(name)
    t = Tex(ANTH)
    fl = cs_zone(t, "bay", "floor")                     # 24 × 20 texels : i en travers, j le long du flux (j = 0 à l'avant)

    def floor(i, j):
        if j < 2 or j >= fl.h - 2 or i < 1 or i >= fl.w - 1:
            return ANTH_L if j == 2 or j == fl.h - 3 else ANTH
        k = (i - 1) % 4
        if k == 0:
            return ANTH_L                               # arête du barreau
        if k == 1:
            return ANTH
        if k == 2:
            return GRATE_VOID                           # fente
        return mix(GRATE_VOID, ANTH_DD, 0.6)
    fl.fill(lambda i, j: li_grain(r, floor(i, j), 0.04))
    for i in range(1, fl.w - 1):                        # peigne : dent ambre au bout arrière de chaque fente
        if (i - 1) % 4 in (2, 3):
            for j in (fl.h - 5, fl.h - 4):
                fl.set(i, j, li_grain(r, AMBER if j == fl.h - 5 else AMBER_D, 0.04))
    for j in (fl.h - 6,):                               # traverse du peigne
        for i in range(1, fl.w - 1):
            fl.blend(i, j, AMBER_D, 0.35)
    li_patina(t, r, grime=2, scuffs=2, strength=0.5)
    fl.hline(0, ANTH_DD, 0.6)                           # ombre contre les traverses et les longerons
    fl.hline(-1, ANTH_DD, 0.6)
    fl.vline(0, ANTH_DD, 0.5)
    fl.vline(-1, ANTH_DD, 0.5)
    at = cs_zone(t, "bay", "arm_top")                   # 20 × 3
    li_brushed_rows(at, r, lambda j: (CHR_W, CHR_L, CHR)[j], wide=False)
    at.vline(0, CHR_W, 0.4)
    bat_chips(at, r, [(i, j) for i in range(at.w) for j in (0, 2)], 0.08, 0.3)
    side = cs_zone(t, "bay", "arm_side")                # 20 × 3 : rangée 0 à l'arête haute
    side.fill(lambda i, j: li_grain(r, (CHR, CHR_D, CHR_DD)[j], 0.03))
    cs_zone(t, "bay", "arm_end").fill(lambda i, j: li_grain(r, (CHR_L, CHR, CHR_D)[j], 0.03))
    return t


def cs_paint_plate(z, r, light, base, dark, deep):
    """Bride peinte 8 × 8 (16 × 16 texels) : biseau (clair en haut à gauche), quatre boulons chromés, éclats et crasse."""
    z.fill(lambda i, j: li_grain(r, base, 0.04))
    for k in range(2):
        z.hline(k, light, 0.6 - 0.25 * k)
        z.vline(k, light, 0.5 - 0.2 * k)
        z.hline(-1 - k, dark, 0.6 - 0.25 * k)
        z.vline(-1 - k, dark, 0.5 - 0.2 * k)
    for i, j in ((2, 2), (12, 2), (2, 12), (12, 12)):
        bat_screw(z, i, j)
        z.blend(i + 2, j + 2, deep, 0.35)
    bat_chips(z, r, [(i, j) for i in range(z.w) for j in (0, z.h - 1)] + [(i, j) for i in (0, z.w - 1) for j in range(z.h)], 0.12, 0.6)


def cs_ports(name):
    """Manchon de sortie (cadre vert biseauté, bouche anthracite, collier à lèvre verte puis chrome : le se_port en vert), brides
    peintes (verte à la sortie, ambre à l'entrée) à quatre boulons, chants, voyant maître vert."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.08)
    f = cs_zone(t, "ports", "out_face")                 # 12 × 12

    def face(i, j):
        edge = min(i, j, f.w - 1 - i, f.h - 1 - j)
        if edge >= 2:
            if edge == 2:
                return ANTH_D
            return BLACK if i <= 3 or j <= 3 else INK
        if i >= f.w - 2 or j >= f.h - 2:
            return CS_G
        if i < 2 or j < 2:
            return CS_G_W
        return CS_G_L
    f.fill(lambda i, j: li_grain(r, face(i, j), 0.02))
    rows = (CS_G_W, CS_G_L, CHR_L, CHR_L, CHR_D, ANTH)
    cs_zone(t, "ports", "out_collar").fill(lambda i, j: li_grain(r, rows[j], 0.02))
    cs_paint_plate(cs_zone(t, "ports", "out_flange"), r, CS_G, CS_G_D, CS_G_DD, ANTH_DD)
    cs_paint_plate(cs_zone(t, "ports", "in_flange"), r, AMBER, AMBER_D, shade(AMBER_D, 0.62), ANTH_DD)
    for zn, light, dark in (("out_flange_side", CS_G_D, CS_G_DD), ("in_flange_side", AMBER_D, shade(AMBER_D, 0.62))):
        z = cs_zone(t, "ports", zn)                     # 16 × 2 : rangée 0 à l'arête avant
        z.fill(lambda i, j, light=light, dark=dark: li_grain(r, light if j == 0 else dark, 0.03))
    led = cs_zone(t, "ports", "led")
    led.fill(lambda i, j: mix(LED_G, WHITE, 0.45) if (i, j) == (0, 0) else (LED_G if i + j < 2 else shade(LED_G, 0.85)))
    cs_zone(t, "ports", "led_side").fill(lambda i, j: LED_G_D)
    return t


def roles_conveyor_sorter():
    """Trieur de convoyeurs 1×1×1 (zones de BLOCK_ZONES["conveyor_sorter"]). Rôles : « casing » (cage gris clair : traverses de bout,
    longerons), « bay » (fond des baies en grille de filtre à peigne ambre, chevrons d'acier poli), « ports » (manchon de sortie vert,
    brides verte et ambre, voyant maître). Le reste vient des matières communes : se_port (manchon d'entrée, ambre), se_dark (plaques
    d'about autour des brides)."""
    return {"casing": cs_casing, "bay": cs_bay, "ports": cs_ports}


# Commande à distance (tools/maquettes/blockbench/remote_control.bbmodel, fiche 11), 1×1×1, face avant au nord (z = 0) = avant du
# vaisseau pour le pilote automatique, tête radio au-dessus = haut. Caisson bas (y 0..9, cadre de 2 px) : plaque basse, quatre
# montants, quatre lisses à y 7..9, noyau en retrait (pont à y = 8) ; baie avant (écran de liaison, barres de signal, voyant maître),
# dos à grille d'aération ; sur le pont, parabole Ø 8 tournée de 22,5° autour de x (regard vers l'avant et le haut), cornet sur une
# hampe, moyeu au dos, tenue par deux étriers ambre. Conventions des zones (u, v en unités de modèle) :
#   - montants (post_out, post_in) : zones couchées (u le long du montant depuis le haut), posées en rotation 90 ; la rangée du bas
#     de la zone (v = 1..2) est le bord tourné vers l'enveloppe (arête du bloc) ;
#   - lisses : rangée du haut (v = 0) = arête du bloc (rail_out : bord haut ; rail_top : bord extérieur ; rail_in : bord haut ou
#     bord extérieur des dessous) ;
#   - parabole : « face » et « back » sont le disque entier (8 × 8), le bras horizontal en prend les rangées 1..7, le bras vertical
#     les colonnes 1..7 (raccord exact) ; « rim » : rangée du haut = lèvre avant.
BLOCK_ZONES["remote_control"] = {
    # casing : cadre gris clair du caisson
    ("casing", "plinth"): (0.0, 0.0, 16.0, 2.0),        # chants de la plaque basse 16 × 2 (rangée du haut contre les montants)
    ("casing", "rail_out"): (0.0, 2.0, 12.0, 4.0),      # lisses, faces sur l'enveloppe 12 × 2
    ("casing", "rail_top"): (0.0, 4.0, 12.0, 6.0),      # lisses, dessus 12 × 2 (bord extérieur en haut)
    ("casing", "rail_in"): (0.0, 6.0, 12.0, 8.0),       # lisses, faces tournées vers le pont et dessous (à l'ombre)
    ("casing", "post_cap"): (12.0, 2.0, 14.0, 4.0),     # chapeau de montant 2 × 2 (coin du bloc en haut à gauche)
    ("casing", "back"): (0.0, 8.0, 14.0, 14.0),         # dos du noyau 14 × 6 (u = x − 1, v = 8 − y) : grille d'aération
    ("casing", "post_out"): (0.0, 14.0, 7.0, 16.0),     # montants, faces sur l'enveloppe (7 × 2 couché, rotation 90)
    ("casing", "post_in"): (8.0, 14.0, 15.0, 16.0),     # montants, joues dans la baie et les retraits (7 × 2 couché)
    # console : baie avant et écran
    ("console", "bay"): (0.0, 0.0, 14.0, 6.0),          # fond de la baie avant 14 × 6 (u = 15 − x, v = 8 − y)
    ("console", "led"): (14.0, 0.0, 15.0, 1.0),         # voyant maître 1 × 1 (émission 15)
    ("console", "led_side"): (14.0, 1.5, 15.0, 2.0),    # chants du voyant 1 × 0,5
    ("console", "screen"): (0.0, 12.0, 6.0, 16.0),      # écran de liaison 6 × 4 (émission 10) : réticule de verrouillage
    ("console", "screen_side"): (8.0, 12.0, 14.0, 12.5),   # chants de l'écran 6 × 0,5
    # dish : parabole, cornet, moyeu, étriers
    ("dish", "face"): (0.0, 0.0, 8.0, 8.0),             # face concave du disque Ø 8 (cercles concentriques, lèvre chromée)
    ("dish", "back"): (8.0, 0.0, 16.0, 8.0),            # dos du disque : nervures rayonnantes
    ("dish", "rim"): (0.0, 8.0, 8.0, 9.0),              # tranches du disque 8 × 1 (lèvre avant en haut)
    ("dish", "hub"): (0.0, 10.0, 3.0, 13.0),            # dos du moyeu 3 × 3 (connecteur)
    ("dish", "hub_side"): (3.0, 10.0, 6.0, 11.5),       # flancs du moyeu 3 × 1,5 (v = 0 contre le disque)
    ("dish", "feed_face"): (3.5, 12.0, 6.0, 14.5),      # cornet 2,5 × 2,5 : bouche (avant) et dos
    ("dish", "feed"): (0.0, 13.5, 3.0, 15.0),           # hampe du cornet 3 × 1,5 (u = 0 au cornet)
    ("dish", "feed_side"): (3.5, 15.0, 6.0, 16.0),      # flancs du cornet 2,5 × 1
    ("dish", "bracket_side"): (8.0, 8.0, 10.0, 13.0),   # étriers, joues 2 × 5 (pivot en haut)
    ("dish", "bracket_edge"): (10.5, 8.0, 12.0, 13.0),  # étriers, chants 1,5 × 5
    ("dish", "bracket_top"): (12.5, 8.0, 14.0, 10.0),   # étriers, dessus 1,5 × 2
}
RC_SCREEN = (7.0, 2.5, 13.0, 6.5)        # écran sur le fond de baie (x0, y0, x1, y1), pour la lunette peinte autour
RC_LED = (2.5, 5.5, 3.5, 6.5)            # voyant maître (angle haut-droit de la baie vue de face : petit x)


def rc_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["remote_control"])


def rc_casing(name):
    """Cadre gris clair SE (famille du trieur et des batteries) : arêtes du bloc éclairées et écaillées, vis aux pieds des montants
    et sur les lisses, joues et dessous à l'ombre ; dos du noyau en tôle claire à grille d'aération anthracite (lames, cadre, quatre
    vis) et plaque signalétique ; crasse légère."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    pl, ro, rt, ri = (rc_zone(t, "casing", n) for n in ("plinth", "rail_out", "rail_top", "rail_in"))
    cap, po, pi, bk = (rc_zone(t, "casing", n) for n in ("post_cap", "post_out", "post_in", "back"))
    for z in (ro, rt, po, cap):
        z.fill(lambda i, j, z=z: mix(z.get(i, j), LI_L, 0.25))
    bat_tint(ri, LI_D, 0.35)
    bat_tint(pi, LI_D, 0.35)
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    # plaque basse : bord haut éclairé, arête basse sombre et écaillée, joints sous les montants, vis
    pl.hline(0, LI_W, 0.5)
    pl.hline(-1, LI_D, 0.45)
    for i in (4, pl.w - 5):
        pl.vline(i, LI_SEAM, 0.55, 1)
        pl.vline(i + 1, WHITE, 0.2, 1)
    for i in (1, 11, 19, 29):
        bat_screw(pl, i, 1)
    bat_chips(pl, r, [(i, pl.h - 1) for i in range(pl.w)], 0.14)
    for i in range(pl.w):
        pl.blend(i, pl.h - 1, GRIME, 0.12)
    # lisses : arête haute claire, ombre au pied, vis aux bouts et au milieu
    ro.hline(0, LI_W, 0.55)
    ro.hline(-1, LI_D, 0.35)
    for i in (2, 11, 20):
        bat_screw(ro, i, 1)
    bat_chips(ro, r, [(i, 0) for i in range(ro.w)], 0.12)
    rt.hline(0, LI_W, 0.6)
    rt.hline(1, LI_W, 0.2)
    rt.hline(-1, LI_D, 0.35)
    bat_chips(rt, r, [(i, 0) for i in range(rt.w)], 0.16)
    ri.hline(0, LI_L, 0.45)
    ri.hline(-1, ANTH, 0.3)
    # chapeau de montant : coin du bloc en haut à gauche
    cap.hline(0, LI_W, 0.55)
    cap.vline(0, LI_W, 0.45)
    cap.hline(-1, LI_D, 0.4)
    cap.vline(-1, LI_D, 0.35)
    # montants (zones couchées : i depuis le haut, rangée du bas = arête du bloc)
    po.hline(-1, LI_W, 0.5)
    po.hline(0, LI_D, 0.3)
    po.vline(0, LI_W, 0.35)
    bat_chips(po, r, [(i, po.h - 1) for i in range(po.w)], 0.18, 0.55)
    for j in range(po.h):
        po.blend(po.w - 1, j, GRIME, 0.15)
    pi.hline(-1, LI_L, 0.4)
    pi.hline(0, ANTH, 0.3)
    for j in range(pi.h):
        pi.blend(pi.w - 1, j, GRIME, 0.18)
    # dos du noyau (28 × 12 texels ; visible u 1..13, v 1..6) : tôle claire, grille d'aération, plaque signalétique
    bk.fill(lambda i, j: mix(bk.get(i, j), LI_L, 0.15))
    bk.hline(2, LI_D, 0.35, 2, 25)
    bk.hline(3, WHITE, 0.15, 2, 25)
    g0, g1, h0, h1 = 6, 19, 4, 10                          # grille u 3..10, v 2..5,5 (texels)
    for j in range(h0, h1 + 1):
        for i in range(g0, g1 + 1):
            if j in (h0, h1) or i in (g0, g1):
                c = ANTH_D
            else:
                c = (ANTH_L, ANTH, INK)[(j - h0 - 1) % 3]
            bk.set(i, j, li_grain(r, c, 0.04))
    bk.hline(h1 + 1, LI_D, 0.4, g0, g1)
    for i, j in ((g0 - 2, h0), (g1 + 1, h0), (g0 - 2, h1 - 1), (g1 + 1, h1 - 1)):
        bat_screw(bk, i, j)
    bk.rect(22, 5, 24, 9, LI_W, 0.8)                       # plaque signalétique : pseudo-lettrage
    for j in (6, 8):
        bk.hline(j, ANTH_D, 0.6, 22, 24)
    bk.set(22, 5, AMBER)
    for j in range(bk.h):
        bk.blend(2, j, LI_D, 0.25)
        bk.blend(25, j, LI_D, 0.25)
    for i in range(bk.w):
        bk.blend(i, 11, GRIME, 0.12)
    return t


def rc_console(name):
    """Baie avant anthracite : lunette sombre autour de l'écran, trois barres de signal (deux vertes allumées, la grande éteinte),
    ombre contre le cadre ; écran de liaison bleu (SCREEN_*) : réticule de verrouillage ambre au centre, croisée claire, horizon,
    graduations de cap et de distance, barres de liaison ; voyant maître vert et chants."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    bay = rc_zone(t, "console", "bay")                  # 28 × 12 : i = 2 (15 − x) ; visible i 2..25, j 2..11
    bay.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    sx0, sx1 = bay.i(15 - RC_SCREEN[2]), bay.i(15 - RC_SCREEN[0]) - 1
    sy0, sy1 = bay.j(8 - RC_SCREEN[3]), bay.j(8 - RC_SCREEN[1]) - 1
    bay.rect(sx0 - 1, sy0 - 1, sx1 + 1, sy1 + 1, ANTH_DD, 1.0)      # lunette
    bay.hline(sy1 + 2, ANTH_L, 0.35, sx0, sx1)                       # rebord éclairé sous l'écran
    for i, h, c in ((18, 2, LED_G), (20, 4, LED_G), (22, 6, None)):  # barres de signal (la grande éteinte : liaison 2/3)
        for j in range(10 - h + 1, 11):
            bay.set(i, j, c if c else ANTH_L)
        if c:
            bay.set(i, 10 - h + 1, mix(c, WHITE, 0.35))
    bay.hline(11, ANTH_L, 0.3, 17, 23)                               # socle des barres
    lx = bay.i(15 - RC_LED[2])
    bay.rect(lx - 1, 2, lx + 2, 5, ANTH_DD, 0.7)                     # logement du voyant
    bay.hline(2, ANTH_DD, 0.6)                                       # ombre sous la lisse et contre les montants
    bay.hline(3, ANTH_DD, 0.25)
    bay.vline(2, ANTH_DD, 0.5)
    bay.vline(25, ANTH_DD, 0.5)
    bay.hline(11, ANTH_D, 0.3, 2, 16)
    s = rc_zone(t, "console", "screen")                 # 12 × 8 : réticule centré sur (6, 4)
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.18 if j >= 5 else 0.0))
    s.hline(5, SCREEN, 0.7)                             # horizon
    for i in range(1, 12, 2):
        s.set(i, 0, SCREEN_L if i in (5, 7) else SCREEN)    # cap gradué
    s.set(6, 0, SCREEN_G)
    for j in (1, 2, 6, 7):                              # croisée (interrompue au centre)
        s.set(6, j, SCREEN_L)
    for i in (2, 3, 9, 10):
        s.set(i, 4, SCREEN_L)
    for i, j in ((4, 2), (5, 2), (4, 3), (7, 2), (8, 2), (8, 3), (4, 5), (4, 6), (5, 6), (8, 5), (8, 6), (7, 6)):
        s.set(i, j, AMBER_L)                            # crochets du verrouillage
    s.set(6, 4, mix(AMBER_L, WHITE, 0.5))
    for j, c in ((7, SCREEN_G), (6, SCREEN_L), (5, SCREEN_L)):   # barres de liaison en bas à gauche (vu de face)
        s.set(0, j, c)
    s.set(1, 6, SCREEN_G)
    s.set(1, 7, SCREEN_G)
    for j in range(1, 8):                               # échelle de distance à droite
        s.set(11, j, SCREEN_L if j % 2 else SCREEN)
    s.set(10, 3, AMBER_L)
    rc_zone(t, "console", "screen_side").fill(lambda i, j: li_grain(r, ANTH_DD, 0.04))
    led = rc_zone(t, "console", "led")
    led.fill(lambda i, j: mix(LED_G, WHITE, 0.45) if (i, j) == (0, 0) else (LED_G if i + j < 2 else shade(LED_G, 0.85)))
    rc_zone(t, "console", "led_side").fill(lambda i, j: LED_G_D)
    return t


def rc_dish(name):
    """Parabole : face concave en aluminium (cercles concentriques, plus sombre vers le fond, lèvre chromée claire, bord biseauté),
    pied du cornet sombre au centre ; dos gris à quatre nervures rayonnantes et cerclage ; tranches chromées ; moyeu anthracite à
    connecteur ; hampe et cornet chromés, bouche sombre ; étriers ambre biseautés à boulon de pivot chromé."""
    r = rng(name)
    t = Tex(ANTH)
    f = rc_zone(t, "dish", "face")                      # 16 × 16, centre (8, 8) en texels

    def face(i, j):
        d = math.hypot(i + 0.5 - 8, j + 0.5 - 8)
        if d > 7.6:
            return CHR_D if i + j > 15 else CHR             # coins du disque (au-delà du cercle) : bord biseauté
        if d > 6.6:
            return CHR_W if i + j < 15 else CHR_L           # lèvre
        if d < 2.2:
            return ANTH_D                                   # pied du cornet
        c = ramp(((2.2, AL_D), (4.0, AL), (6.6, AL_L)), d)
        if abs(d - 4.4) < 0.5:
            c = shade(c, 0.9)                               # rainure concentrique
        return mix(c, WHITE, 0.12) if i + j < 11 else c
    f.fill(lambda i, j: li_grain(r, face(i, j), 0.03))
    b = rc_zone(t, "dish", "back")

    def back(i, j):
        x, y = i + 0.5 - 8, j + 0.5 - 8
        d = math.hypot(x, y)
        if d > 7.6:
            return CHR_D
        if d > 6.6:
            return LI_D
        if min(abs(x), abs(y)) < 1.0:
            return LI_L if x + y < 0 else LI                # nervures rayonnantes
        if abs(d - 5.0) < 0.5:
            return LI_SEAM                                  # cerclage
        return mix(LI_D, LI, 0.5)
    b.fill(lambda i, j: li_grain(r, back(i, j), 0.03))
    for i, j in ((3, 3), (11, 3), (3, 11), (11, 11)):
        bat_screw(b, i, j)
    rim = rc_zone(t, "dish", "rim")                     # 16 × 2 : rangée 0 = lèvre avant
    rim.fill(lambda i, j: li_grain(r, CHR_W if j == 0 else CHR_D, 0.03))
    hub = rc_zone(t, "dish", "hub")                     # 6 × 6
    hub.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    hub.rect(2, 2, 3, 3, CHR, 1.0)
    hub.set(2, 2, CHR_L)
    hub.set(3, 3, CHR_DD)
    for i, j in ((0, 0), (5, 0), (0, 5), (5, 5)):
        hub.set(i, j, CHR_D)
    hub.hline(0, ANTH_L, 0.4)
    hs = rc_zone(t, "dish", "hub_side")                 # 6 × 3
    hs.fill(lambda i, j: li_grain(r, (ANTH_L, ANTH, ANTH_D)[j], 0.04))
    fd = rc_zone(t, "dish", "feed")                     # 6 × 3 : i = 0 au cornet
    li_brushed_rows(fd, r, lambda j: (CHR_L, CHR, CHR_D)[j], wide=False)
    fd.vline(0, CHR_DD, 0.5)
    ff = rc_zone(t, "dish", "feed_face")                # 5 × 5 : bouche sombre, bord chromé
    ff.fill(lambda i, j: INK if 1 <= i <= 3 and 1 <= j <= 3 else (CHR_L if i + j < 4 else CHR_D))
    ff.set(1, 1, ANTH_D)
    fs = rc_zone(t, "dish", "feed_side")                # 5 × 2
    fs.fill(lambda i, j: li_grain(r, CHR_L if j == 0 else CHR_D, 0.03))
    bs = rc_zone(t, "dish", "bracket_side")             # 4 × 10 : pivot en haut
    bs.fill(lambda i, j: li_grain(r, AMBER, 0.04))
    bs.hline(0, AMBER_L, 0.7)
    bs.vline(0, AMBER_L, 0.4)
    bs.hline(-1, AMBER_D, 0.6)
    bs.vline(-1, AMBER_D, 0.45)
    bat_screw(bs, 1, 1)
    for j in range(bs.h - 3, bs.h):
        bs.hline(j, GRIME, 0.1 * (j - bs.h + 4))
    bat_chips(bs, r, [(i, j) for i in range(bs.w) for j in range(bs.h) if i in (0, bs.w - 1)], 0.12, 0.5)
    be = rc_zone(t, "dish", "bracket_edge")             # 3 × 10
    be.fill(lambda i, j: li_grain(r, AMBER_D if i == 2 else AMBER, 0.04))
    be.hline(0, AMBER_L, 0.6)
    bt = rc_zone(t, "dish", "bracket_top")              # 3 × 4
    bt.fill(lambda i, j: li_grain(r, AMBER_L if j == 0 or i == 0 else AMBER, 0.04))
    li_patina(t, r, grime=1, scuffs=2, strength=0.4)
    return t


def roles_remote_control():
    """Commande à distance 1×1×1 (zones de BLOCK_ZONES["remote_control"]). Rôles : « casing » (cadre gris clair du caisson, dos à
    grille d'aération), « console » (baie avant, écran de liaison, voyant maître), « dish » (parabole, cornet, moyeu, étriers ambre).
    Le reste vient de se_plate (pont, flancs du noyau, dessus et dessous de la plaque basse, en uv projetées)."""
    return {"casing": rc_casing, "console": rc_console, "dish": rc_dish}


# Caméra (tools/maquettes/blockbench/camera.bbmodel, fiche 12), 1×1×1, visée vers l'avant (nord, z = 0), casquette = haut de l'image.
# Platine 12 × 12 contre le dos (se_dark), tige chromée et rotule ambre en deux boîtes croisées, fût cylindrique Ø 10 en gradins (bras
# A 10 × 6, B 6 × 10, cœur C 8 × 8, avants en gradins de 1 px à z 5, 4 et 3), bague octogonale de quatre barres (z 1,5..3) autour de la lentille 6 × 6
# (z 2,5..3, 1 px en retrait), casquette (se_plate dessus et dessous), télémètre sur le flanc est, voyant maître au-dessus de la bague.
# Conventions : « cap » est le disque entier (10 × 10) dont A, B et C prennent des fenêtres centrées ; « side » : u en travers du fût
# (10), v le long de z (v = 0 à l'avant de chaque boîte) ; anneaux et rotule : rangée du haut = avant.
BLOCK_ZONES["camera"] = {
    # housing : fût, casquette, télémètre
    ("housing", "cap"): (0.0, 0.0, 10.0, 10.0),         # avant et dos du fût (disque Ø 10)
    ("housing", "side"): (0.0, 10.0, 10.0, 16.0),       # flancs du fût 10 × 6 (v = 0 à l'avant)
    ("housing", "visor_edge"): (10.0, 0.0, 11.0, 10.0),   # chants de la casquette (1 × 10 debout, rotation 90)
    ("housing", "rf_front"): (11.5, 0.0, 13.5, 3.0),    # télémètre : face avant 2 × 3 (émetteur et récepteur)
    ("housing", "rf_top"): (13.5, 0.0, 15.5, 4.0),      # télémètre : dessus, dessous, dos 2 × 4
    ("housing", "rf_side"): (11.5, 4.0, 15.5, 7.0),     # télémètre : flanc est 4 × 3 (fentes)
    # optics : lentille, bague, voyant, rotule
    ("optics", "lens"): (0.0, 0.0, 6.0, 6.0),           # lentille 6 × 6 (coins chromés : elle se lit ronde)
    ("optics", "ring_front"): (0.0, 6.5, 6.0, 7.5),     # bague, faces avant 6 × 1 (chrome poli, rangée 0 = lèvre extérieure)
    ("optics", "ring_in"): (8.0, 0.0, 14.0, 1.5),       # bague, faces intérieures 6 × 1,5 (rangée 0 = avant)
    ("optics", "ring_out"): (8.0, 2.0, 14.0, 3.5),      # bague, faces extérieures 6 × 1,5 (rangée 0 = avant)
    ("optics", "ring_end"): (14.0, 0.0, 15.5, 1.0),     # bouts des barres 1,5 × 1 (coins de l'octogone)
    ("optics", "led"): (14.0, 2.0, 15.0, 3.0),          # voyant maître 1 × 1 (émission 15)
    ("optics", "led_side"): (14.0, 3.5, 15.0, 4.0),     # chants du voyant 1 × 0,5
    ("optics", "pivot_face"): (0.0, 8.0, 6.0, 12.0),    # rotule, faces avant et arrière 6 × 4 (ambre, joint autour de la tige)
    ("optics", "pivot_edge"): (0.0, 12.5, 6.0, 14.5),   # rotule, chants 6 × 2
}
LENS_DD, LENS_D, LENS, LENS_L = (8, 10, 22), (18, 22, 52), (34, 44, 98), (82, 110, 190)   # verre traité bleu nuit
LENS_VIOLET, LENS_GREEN = (124, 76, 168), (64, 150, 118)                                  # reflets du traitement


def cam_zone(t, role, name):
    return AtZone(t, role, name, BLOCK_ZONES["camera"])


def cam_housing(name):
    """Fût gris clair SE : disque de bout à lèvre biseautée, cerclage et quatre vis ; flancs à lèvre avant claire et ombre arrière,
    joint au tiers ; chants de casquette clairs et écaillés ; télémètre anthracite (émetteur rubis rond à reflet, récepteur sombre,
    fentes d'aération)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, LI_L, LI, LI_W, 0.06)
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    cap = cam_zone(t, "housing", "cap")                 # 20 × 20, centre (10, 10)

    def capc(i, j):
        x, y = i + 0.5 - 10, j + 0.5 - 10
        d = math.hypot(x, y)
        c = cap.get(i, j)
        if d > 10.2:
            return mix(c, ANTH_L, 0.7)                          # coins des gradins, hors du cercle : ombre (le fût se lit rond)
        if d > 9.2:
            return mix(c, LI_D if x + y > 0 else LI_W, 0.55)    # biseau du bord
        if abs(d - 7.6) < 0.5:
            return mix(c, LI_SEAM, 0.6)
        if abs(d - 8.4) < 0.4:
            return mix(c, WHITE, 0.2)
        return c
    cap.fill(capc)
    for i, j in ((3, 9), (16, 9), (9, 3), (9, 16)):
        bat_screw(cap, i, j)
    sd = cam_zone(t, "housing", "side")                 # 20 × 12 : v = 0 à l'avant
    sd.hline(0, LI_W, 0.6)
    sd.hline(1, LI_W, 0.2)
    sd.hline(-1, LI_D, 0.45)
    sd.hline(4, LI_SEAM, 0.45)
    sd.hline(5, WHITE, 0.15)
    bat_chips(sd, r, [(i, 0) for i in range(sd.w)], 0.14)
    for j in range(sd.h - 4, sd.h):
        sd.hline(j, GRIME, 0.03 * (j - sd.h + 5))
    ve = cam_zone(t, "housing", "visor_edge")           # 2 × 20
    ve.fill(lambda i, j: li_grain(r, LI_W if i == 1 else LI_L, 0.03))
    bat_chips(ve, r, [(1, j) for j in range(ve.h)], 0.15, 0.5)
    rf = cam_zone(t, "housing", "rf_front")             # 4 × 6 : émetteur rond en haut, récepteur en bas
    rf.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    rf.hline(0, ANTH_L, 0.5)
    rf.rect(1, 1, 2, 2, RED_D, 1.0)
    rf.set(1, 1, mix(RED_L, WHITE, 0.4))
    rf.set(2, 1, RED_L)
    rf.set(1, 2, RED)
    rf.rect(1, 4, 2, 4, LENS_D, 1.0)
    rf.set(1, 4, LENS_L)
    rt = cam_zone(t, "housing", "rf_top")               # 4 × 8
    rt.fill(lambda i, j: li_grain(r, ANTH_L if j == 0 else ANTH, 0.04))
    rt.hline(4, ANTH_D, 0.5)
    rs = cam_zone(t, "housing", "rf_side")              # 8 × 6 : fentes
    rs.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    rs.hline(0, ANTH_L, 0.5)
    for i in (2, 4, 6):
        rs.vline(i, INK, 0.8, 2, 4)
    return t


def cam_optics(name):
    """Optique : lentille en verre traité bleu nuit (cercle sombre au bord, reflets violet et vert en arcs, éclat blanc en haut à
    gauche, pupille sombre), coins chromés qui l'arrondissent ; bague chromée : faces avant polies à lèvre claire, faces extérieures
    crantées, intérieur à l'ombre ; voyant maître vert ; rotule ambre biseautée à joint sombre autour de la tige et quatre vis."""
    r = rng(name)
    t = Tex(ANTH)
    ln = cam_zone(t, "optics", "lens")                  # 12 × 12, centre (6, 6)

    def lens(i, j):
        x, y = i + 0.5 - 6, j + 0.5 - 6
        d = math.hypot(x, y)
        if d > 5.9:
            return CHR_D if x + y > 0 else CHR             # coins : biseau chromé de la bague
        if d > 5.0:
            return LENS_DD
        c = ramp(((0.0, LENS_DD), (1.4, LENS_D), (3.4, LENS), (5.0, LENS_D)), d)
        if abs(d - 3.6) < 0.45 and x < 0 < -y + 2:
            c = mix(c, LENS_VIOLET, 0.55)                   # arc violet en haut à gauche
        if abs(d - 2.6) < 0.45 and x > 0 and y > 0:
            c = mix(c, LENS_GREEN, 0.5)                     # arc vert en bas à droite
        return c
    ln.fill(lambda i, j: li_grain(r, lens(i, j), 0.02))
    ln.set(3, 3, WHITE)
    ln.set(4, 3, mix(LENS_L, WHITE, 0.5))
    ln.set(3, 4, LENS_L)
    ln.set(8, 8, mix(LENS_L, LENS, 0.4))
    rf_ = cam_zone(t, "optics", "ring_front")           # 12 × 2 : chrome poli, rangée 0 = bord extérieur (lèvre claire)
    li_brushed_rows(rf_, r, lambda j: (CHR_W, CHR_D)[j], wide=False)
    for i in (0, rf_.w - 1):
        rf_.blend(i, 0, CHR, 0.5)
    ri = cam_zone(t, "optics", "ring_in")               # 12 × 3 : rangée 0 = avant
    ri.fill(lambda i, j: li_grain(r, (CHR, CHR_D, CHR_DD)[j], 0.03))
    ro = cam_zone(t, "optics", "ring_out")              # 12 × 3 : crantage (stries en travers), lèvre avant claire
    ro.fill(lambda i, j: li_grain(r, CHR_W if j == 0 else (CHR_L if i % 2 == 0 else CHR_D), 0.03))
    cam_zone(t, "optics", "ring_end").fill(lambda i, j: li_grain(r, CHR if j == 0 else CHR_D, 0.03))
    led = cam_zone(t, "optics", "led")
    led.fill(lambda i, j: mix(LED_G, WHITE, 0.45) if (i, j) == (0, 0) else (LED_G if i + j < 2 else shade(LED_G, 0.85)))
    cam_zone(t, "optics", "led_side").fill(lambda i, j: LED_G_D)
    pf = cam_zone(t, "optics", "pivot_face")            # 12 × 8, centre (6, 4)

    def pivot(i, j):
        x, y = i + 0.5 - 6, j + 0.5 - 4
        if max(abs(x), abs(y)) < 3.6 and max(abs(x), abs(y)) > 2.6:
            return AMBER_D                                  # joint autour de la tige
        if j == 0 or i == 0:
            return AMBER_L
        if j == pf.h - 1 or i == pf.w - 1:
            return AMBER_D
        return AMBER
    pf.fill(lambda i, j: li_grain(r, pivot(i, j), 0.04))
    for i, j in ((1, 1), (9, 1), (1, 5), (9, 5)):
        bat_screw(pf, i, j)
    pe = cam_zone(t, "optics", "pivot_edge")            # 12 × 4 : rangée 0 = avant
    pe.fill(lambda i, j: li_grain(r, (AMBER_L, AMBER, AMBER, AMBER_D)[j], 0.04))
    bat_chips(pe, r, [(i, 0) for i in range(pe.w)], 0.12, 0.5)
    li_patina(t, r, grime=1, scuffs=2, strength=0.35)
    return t


def roles_camera():
    """Caméra 1×1×1 (zones de BLOCK_ZONES["camera"]). Rôles : « housing » (fût gris clair, chants de casquette, télémètre),
    « optics » (lentille, bague chromée, voyant maître, rotule ambre). Le reste vient des matières se_dark (platine), se_plate (dessus
    et dessous de la casquette) et se_chrome (tige), en uv projetées."""
    return {"housing": cam_housing, "optics": cam_optics}


BLOCK_ROLES = {"survival_kit": roles_survival_kit, "battery": roles_battery, "advanced_battery": roles_advanced_battery,
               "small_reactor": roles_small_reactor, "large_reactor": roles_large_reactor, "assembler": roles_assembler,
               "refinery": roles_refinery, "cockpit": roles_cockpit, "passenger_cabin": roles_passenger_cabin, "conveyor_sorter": roles_conveyor_sorter,
               "remote_control": roles_remote_control, "camera": roles_camera}


def texture_set(block, livery=None):
    """Rôles {nom de rôle : fonction(nom de fichier) -> Tex} d'un bloc, ou des matières communes (« materials ») ; {@code livery} :
    livrée du kit de survie (KIT_LIVERIES, KIT_DEFAULT_LIVERY par défaut), ignorée pour les autres cibles."""
    if block == "materials":
        return dict(MATERIALS)
    if block == "survival_kit":
        return roles_survival_kit(livery or KIT_DEFAULT_LIVERY)
    if block in BLOCK_ROLES:
        return BLOCK_ROLES[block]()
    raise SystemExit("cible inconnue : %s (materials, %s)" % (block, ", ".join(TEXTURE_BLOCKS)))


def write_textures(block, force=False, livery=None, out_dir=None):
    """Écrit les textures d'une cible ; une livrée du kit autre que KIT_DEFAULT_LIVERY ne s'écrit que dans {@code out_dir}, jamais dans
    les textures du mod."""
    if livery not in (None, KIT_DEFAULT_LIVERY) and not out_dir:
        raise SystemExit("la livrée %s du kit ne s'écrit que hors dépôt : --livree %s --out DOSSIER" % (livery, livery))
    roles = texture_set(block, livery)
    if not roles:
        print("%s : squelette, aucun rôle à peindre (le pilote Blockbench le complète)" % block)
        return
    prefix = MATERIAL_PREFIX if block == "materials" else block
    count, sizes = write_set(prefix, roles, NS, out_dir=out_dir, overwrite=force)
    print("%s%s : %d textures écrites (%s texels de côté)%s" % (block, " (livrée %s)" % livery if livery else "", count,
                                                              " et ".join(str(n) for n in sorted(sizes)), " dans " + out_dir if out_dir else ""))


def main(argv):
    if not argv or argv[0] != "textures":
        raise SystemExit(__doc__)
    args, livery, out_dir = [], None, None
    it = iter(argv[1:])
    for a in it:
        if a == "--livree":
            livery = next(it, None)
            if livery not in KIT_LIVERIES:
                raise SystemExit("livrée inconnue : %s (%s)" % (livery, ", ".join(KIT_LIVERIES)))
        elif a == "--out":
            out_dir = next(it, None)
        else:
            args.append(a)
    force = "--force" in args
    targets = [a for a in args if a != "--force"] or ["materials"] + list(TEXTURE_BLOCKS)
    if (livery or out_dir) and targets != ["survival_kit"]:
        raise SystemExit("--livree et --out ne s'appliquent qu'au kit de survie seul (textures survival_kit --livree A --out DOSSIER)")
    for target in targets:
        write_textures(target, force, livery, out_dir)


if __name__ == "__main__":
    main(sys.argv[1:])
