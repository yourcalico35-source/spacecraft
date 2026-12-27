#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Propulseurs au niveau de détail des images d'inspiration du joueur (docs/models/inspiration/, GUIDE_STYLE « niveau de détail des
propulseurs ») : textures 32 × 32 (deux texels par pixel de modèle ; les uv restent en unités de modèle 0..16 ; 64 × 64 pour les
atlas du grand atmosphérique, qui reprend les uv du petit) avec leurs paliers _partial et _damaged.

Blocs : atmospheric_thruster (1×1×2), large_atmospheric_thruster (2×2×4), ion_thruster (1×1×2), large_ion_thruster (3×2×4),
hydrogen_thruster (1×1×2), large_hydrogen_thruster (4×3×4).
Repère du modèle : x largeur, y hauteur, z profondeur ; avant (sortie de la poussée) au nord, z = 0 ; dos (face de montage,
case principale) au sud.

Maquettes : les six propulseurs sont modélisés dans Blockbench (GUIDE_STYLE §11) : leur maquette est l'export de
tools/maquettes/blockbench/<bloc>.bbmodel, que ce script ne réécrit plus (premières passes archivées) ; il n'en fait que les
textures.

Depuis le 2026-12-24, les six propulseurs sont redessinés : leurs textures viennent de tools/art_propulsion.py (par block_art.py).
Celles de ce script ne sont plus utilisées par aucun modèle ; elles restent livrées, dans la liste des textures orphelines.

Usage    : python -I tools/thruster_art.py textures [bloc ...]
           (« maquettes » ne s'applique plus à aucun bloc : les maquettes viennent de Blockbench, GUIDE_STYLE §11)
Dépend.  : Python 3.12, Pillow.
"""
import json
import math
import os
import re
import sys


sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)   # avec « python -I », le dossier du script n'est pas dans sys.path
from art_common import *   # noqa: E402,F401,F403  (palettes, Tex, aides de dessin, paliers : voir art_common.py)
import art_common   # noqa: E402

MAQUETTES = os.path.join(HERE, "maquettes")
# Ancres (px de la face avant du bloc entier) partagées par les maquettes et les textures.
DUCT_RADIUS = 5.75                  # petit atmosphérique : ouverture et fond du conduit, autour de (8, 8)
ION_MOUTH_RADIUS = 5.5              # petit ionique, passe rouille et cuivre (maquette_ion, archivée) ; refait : SMALL_ION_MOUTH
LARGE_ION_CENTRE = (24.0, 16.0)     # gros ionique : centre de la bouche
LARGE_ION_MOUTH_RADIUS = 12.0       # gros ionique : rayon du fond lumineux
H2_THROAT_RADIUS = 3.75             # petit hydrogène : dégradé de la gorge lumineuse (r 3,5 depuis la cloche lisse) autour de (8, 8) ; la bouche (convention ROUND) fait r 6,7
LARGE_H2_CENTRE = (32.0, 24.0)      # gros hydrogène : centre de la bouche
LARGE_H2_THROAT_RADIUS = 11.0       # gros hydrogène : rayon de la gorge lumineuse (la bouche, r 21, a un fond sombre uni autour)
MOUTH_EMISSION = 9                  # émission cuite des bouches (modérée : la flamme est dessinée par le rendu)
VENT_EMISSION = 9                   # fentes incandescentes des atmosphériques

# --------------------------------------------------------------------------------------
# Palette
# --------------------------------------------------------------------------------------


# --------------------------------------------------------------------------------------
# Textures de base ({@code s} : échelle des motifs ; les grands blocs agrandis gardent deux texels par unité)
# --------------------------------------------------------------------------------------
# Première passe des atmosphériques (tex_shell_atmo .. tex_grille_atmo, tex_duct_cell : rouille, cuivre, fentes) : gardée pour
# mémoire, plus appelée depuis la refonte en turbosoufflante (section « Propulseurs atmosphériques, refonte en turbosoufflante »).
def tex_shell_atmo(name, s=1):
    """Tôle gris clair à patine légère (seconde passe : moins de taches), arêtes de plaque claires, quatre rivets."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, GREY, GREY_D, GREY_L, 0.14, g=max(1, 4 // s))
    patina(t, rng, rust=2, grime=2, streaks=2, s=s, strength=0.8)
    plate_edges(t, GREY_L, GREY_DD, s)
    m = 3 * s
    for x, y in ((m, m), (N - m - 2 * s, m), (m, N - m - 2 * s), (N - m - 2 * s, N - m - 2 * s)):
        rivet(t, x, y, GREY_L, GREY_DD, s)
    return t


def tex_rim(name, s=1):
    """Métal sombre patiné de la bague d'entrée et de la grille (plus clair que le noir des pièces sombres)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, (92, 94, 97), (58, 60, 64), (134, 136, 140), 0.12, g=max(1, 4 // s))
    patina(t, rng, rust=1, grime=1, streaks=1, s=s, strength=0.6)
    plate_edges(t, (150, 152, 156), (52, 54, 58), s)
    return t


def tex_dark(name, s=1):
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, (60, 61, 63), (34, 35, 37), (92, 93, 95), 0.2, g=max(1, 4 // s))
    patina(t, rng, rust=2, grime=2, streaks=1, s=s)
    return t


def tex_copper(name, s=1):
    """Cuivre des conduites et arceaux : reflets en bandes, patine sombre, quelques points de rouille."""
    rng = rng_for(name)
    t = Tex()
    for y in range(N):
        band = (CU_L, CU, CU, CU_D)[(y // (3 * s)) % 4]
        for x in range(N):
            c = band
            if rng.random() < 0.08:
                c = mix(c, CU_DD, rng.uniform(0.3, 0.5))
            t.set(x, y, c)
    for _ in range(3):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(1.5, 3) * s, CU_DD, 0.4)
    return t


def tex_red(name, s=1):
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, RED, RED_D, RED_L, 0.2, g=max(1, 4 // s))
    plate_edges(t, RED_L, RED_D, s)
    return t


def tex_vent(name, s=1):
    """Fentes d'aération incandescentes (émissives) : bandes horizontales orangées séparées de lames sombres, plus vives au milieu ;
    motif indépendant de la position (uv projetées)."""
    rng = rng_for(name)
    t = Tex()
    for y in range(N):
        phase = (y // s) % 3
        for x in range(N):
            if phase == 2:
                c = mix(INK, IRON_DD, 0.5)
            else:
                c = GLOW_L if phase == 0 else GLOW
                if rng.random() < 0.15:
                    c = mix(c, GLOW_W, 0.5)
            t.set(x, y, c)
    return t


def tex_glow_cell(name, palette, cell, centre, radius):
    """Fond lumineux d'une bouche (émissif), en uv projetées sur une face nord : lueur radiale autour de {@code centre} (px de la
    face avant du bloc entier), morceau de la case {@code cell} ; léger bruit pour la vie, sans effet de tache."""
    rng = rng_for(name)
    t = Tex()
    for ty in range(N):
        for tx in range(N):
            gx = 16.0 * cell[0] + 16.0 - (tx + 0.5) / 2.0
            gy = 16.0 * cell[1] + 16.0 - (ty + 0.5) / 2.0
            d = math.hypot(gx - centre[0], gy - centre[1]) / radius
            c = glow_ramp(min(d, 1.0), palette)
            if rng.random() < 0.06:
                c = mix(c, palette[0], 0.25)
            t.set(tx, ty, c)
    return t


def tex_hazard(name, s=1):
    rng = rng_for(name)
    t = Tex()
    hazard(t)
    for _ in range(4):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(1.5, 3.5), GRIME, 0.35)
    return t


# --------------------------------------------------------------------------------------
# Atlas de détails (zones en unités de modèle : texels = 2 × unités)
# --------------------------------------------------------------------------------------
def duct_color(x, y, cx, cy, radius, s=1):
    """Fond du conduit derrière l'hélice : rouille orangée qui s'assombrit vers le bord, croisillon sombre de fixation, bague."""
    dx, dy = x - cx, y - cy
    r = math.hypot(dx, dy)
    if r > radius:
        return IRON_DD
    if r > radius * 0.93:
        return IRON_D
    if abs(dx) < 0.4 * s or abs(dy) < 0.4 * s:
        return mix(IRON_D, RUST_D, 0.3)
    return mix(mix(CU, RUST, 0.5), RUST_D, (r / radius) ** 1.5)


def tex_duct_cell(name, cell, centre, radius, s=1):
    """Fond du conduit, en uv projetées sur une face nord : morceau de la case {@code cell} du disque {@code centre}, {@code radius}
    (px de la face avant du bloc entier)."""
    rng = rng_for(name)
    t = Tex()
    for ty in range(N):
        for tx in range(N):
            gx = 16.0 * cell[0] + 16.0 - (tx + 0.5) / 2.0
            gy = 16.0 * cell[1] + 16.0 - (ty + 0.5) / 2.0
            c = duct_color(gx, gy, centre[0], centre[1], radius, s)
            if rng.random() < 0.08:
                c = mix(c, RUST_D, 0.3)
            t.set(tx, ty, c)
    return t


def tex_detail_atmo(name, s=1):
    """Petit atmosphérique : prise carrée (0, 0, 4, 4) et grille ambre (4, 0, 8, 3) ; grand : les mêmes zones × 2, même dessin."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, GREY_D, GREY_DD, GREY, 0.15)
    socket(t, (0, 0, 4 * s, 4 * s), GREY_L, GREY_D, s)
    slots(t, (4 * s, 0, 8 * s, 3 * s), AMBER, AMBER_D, s=s)
    return t


def tex_grille_atmo(name, s=1):
    """Grille sombre du dessus (0, 0, 6, 5) ; grand : × 2, même dessin."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, GREY_D, GREY_DD, GREY, 0.15)
    slots(t, (0, 0, 6 * s, 5 * s), (66, 68, 70), INK, s=s)
    return t


def tex_armor(name, s=1, edges=True):
    """Blindage jaune-ambre patiné (image du joueur) : fond marbré, crasse, éclats d'usure clairs et sombres ; {@code edges} : arêtes
    de plaque et rivets aux coins (petit bloc). Sans arêtes (gros bloc) : les grandes plaques ne montrent pas le quadrillage des
    cases (GUIDE §5.2), leurs bords viennent du relief."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, ARMOR, ARMOR_D, ARMOR_L, 0.16)
    patina(t, rng, rust=2, grime=4, streaks=3, strength=0.9)
    for _ in range(6):                                            # éclats de peinture : métal gris dessous
        x, y = rng.randrange(N), rng.randrange(N)
        for i in range(rng.randint(1, 3)):
            t.set(x + i, y, mix(GREY_D, GREY, rng.random()))
    if edges:
        plate_edges(t, ARMOR_L, ARMOR_DD)
        for x, y in ((3, 3), (N - 5, 3), (3, N - 5), (N - 5, N - 5)):
            rivet(t, x, y, ARMOR_L, ARMOR_DD)
    return t


def tex_shell_h2(name, s=1):
    """Acier gris patiné du cadre des propulseurs à hydrogène (un ton sous la tôle de l'atmosphérique)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, (128, 129, 126), (88, 89, 88), (166, 167, 162), 0.16)
    patina(t, rng, rust=3, grime=3, streaks=2, strength=0.8)
    plate_edges(t, (176, 177, 172), (64, 65, 64))
    for k in range(4, N - 4, 8):
        rivet(t, k, 2, (176, 177, 172), (64, 65, 64))
        rivet(t, k, N - 4, (176, 177, 172), (64, 65, 64))
    return t


def tex_bell(name, s=1):
    """Cloche de tuyère : bronze-acier sombre en lattes (nervures tous les 2 px, cerclage tous les 4 px), teinte de chauffe bleutée et
    brune par taches ; le même motif dans les deux sens (uv projetées sur les flancs et sur le dessus des gradins)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, BELL, BELL_DD, BELL_L, 0.14)
    for _ in range(4):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(3, 6), rng.choice(((70, 74, 104), (110, 76, 46))), 0.3)
    for i in range(N):
        for k in range(0, N, 4):
            t.blend(k, i, BELL_DD, 0.3)                           # nervure
            t.blend(k + 1, i, BELL_L, 0.15)
        for k in range(0, N, 16):
            t.blend(i, k, BELL_DD, 0.45)                          # cerclage
            t.blend(i, k + 1, BELL_L, 0.25)
    return t


def tex_bell_large(name, s=1):
    """Cloche du gros hydrogène : acier sombre plus clair que celle du petit, nervures et cerclages discrets (sur une lèvre en escalier
    de 48 px, les nervures franches du petit font « pneu »), taches de chauffe bleutées et brunes."""
    rng = rng_for(name)
    t = Tex()
    base, dark, light = (104, 100, 94), (64, 61, 58), (146, 142, 134)
    noise_fill(t, rng, base, dark, light, 0.12)
    for _ in range(5):
        blotch(t, rng, rng.uniform(0, N), rng.uniform(0, N), rng.uniform(3, 7), rng.choice(((76, 82, 112), (120, 84, 54))), 0.25)
    for i in range(N):
        for k in range(0, N, 8):
            t.blend(k, i, dark, 0.22)
            t.blend(i, k, dark, 0.22)
    patina(t, rng, rust=1, grime=2, streaks=1, strength=0.6)
    return t


def tex_engine_rings(name, s=1):
    """Acier des couronnes fermées du moteur (chambre, injecteur, pompes ; le col des hydrogènes est en « nozzle_col ») : tôle soudée et quart uni des gradins."""
    t = tex_engine_steel(name)
    flat_quarter(t, (58, 60, 66))
    return t


def tex_copper_rings(name, s=1):
    """Cuivre des conduites et du collecteur (couronne fermée) : tex_copper et quart uni des gradins."""
    t = tex_copper(name)
    flat_quarter(t, (150, 82, 40))
    return t


def tex_engine_steel(name, s=1):
    """Acier sombre de moteur (chambre, injecteur, pompes, bâti) : tôle marbrée, soudures et quelques rivets, patine légère."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, (78, 80, 86), (46, 48, 54), (118, 120, 126), 0.14)
    patina(t, rng, rust=2, grime=2, streaks=1, strength=0.6)
    for i in range(N):
        t.blend(i, 15, (40, 42, 46), 0.5)
        t.blend(i, 16, (128, 130, 136), 0.3)
    for k in range(3, N, 8):
        rivet(t, k, 4, (132, 134, 140), (44, 46, 50))
        rivet(t, k, N - 6, (132, 134, 140), (44, 46, 50))
    return t


def tex_detail_h2(name, s=1):
    """Atlas des détails des hydrogènes (zones en unités de modèle) : feu ambre (0, 0, 2, 2), gros feu (2, 0, 5, 3), fentes
    d'aération (5, 0, 11, 4), grille de maille (11, 0, 16, 5), panneau sombre à fentes (0, 5, 8, 10), grande grille du dos
    (0, 10, 6, 16), prise carrée (8, 5, 12, 9)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, IRON_D, IRON_DD, IRON, 0.15)
    for (u0, v0, u1, v1) in ((0, 0, 2, 2), (2, 0, 5, 3)):
        x0, y0, x1, y1 = u0 * 2, v0 * 2, u1 * 2 - 1, v1 * 2 - 1
        t.rect(x0, y0, x1, y1, AMBER_D)
        t.rect(x0 + 1, y0 + 1, x1 - 1, y1 - 1, AMBER)
        t.set(x0 + 1, y0 + 1, AMBER_L)
        t.set(x0 + 2, y0 + 1, AMBER_L)
    slots(t, (5, 0, 11, 4), (58, 58, 56), INK)
    mesh(t, (11, 0, 16, 5), (120, 118, 112), (96, 94, 90))
    slots(t, (0, 5, 8, 10), (46, 46, 46), INK, vertical=True)
    mesh(t, (0, 10, 6, 16), (110, 108, 104), (84, 82, 80))
    socket(t, (8, 5, 12, 9), GREY_L, GREY_D)
    return t


# --------------------------------------------------------------------------------------
# Gros hydrogène (fiche 09b) : cloche en cônes de segments inclinés, teinte de revenu
# --------------------------------------------------------------------------------------
# Profil de la cloche du gros : (z du bord avant, z du bord arrière, longueur de génératrice = hauteur de la zone d'uv) de chaque
# cône (tools/maquettes/blockbench/large_hydrogen_thruster.bbmodel) ; les dégradés suivent z.
LARGE_H2_BELL = {"sortie": (0.2, 14.0, 13.823), "milieu": (14.0, 29.8, 15.914), "arriere": (29.8, 45.0, 15.665),
                 "epaule": (45.0, 53.5, 11.509)}
# Teinte de revenu de la face extérieure, de la sortie (z 0) au col (z 53,5) : bronze sombre, bleu-violet, pourpre, paille, acier clair.
LARGE_H2_HEAT = ((0.0, (66, 54, 44)), (5.0, (76, 60, 58)), (11.0, (78, 70, 106)), (19.0, (80, 84, 140)), (27.0, (104, 84, 128)),
                 (35.0, (136, 106, 84)), (41.0, (160, 146, 116)), (47.0, (170, 170, 166)), (53.5, (188, 190, 192)))
# Paroi intérieure de la bouche (vue de face), du fond (chaud, reflet de la gorge) à la lèvre (acier violacé sombre).
LARGE_H2_INNER = ((0.0, (124, 52, 32)), (3.5, (96, 48, 42)), (8.0, (66, 50, 66)), (14.0, (52, 50, 66)))


def fine_tubes(t, rng, x0, x1, y0, y1, color_at, contrast=0.05):
    """Zone de texels [x0, x1] × [y0, y1] : couleur color_at(v) (v en unités de modèle depuis le haut de la zone), tubes de
    refroidissement fins dans le sens de v (un tube par pixel de modèle : texel clair, texel sombre, écart faible), léger grain."""
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            c = color_at((y - y0 + 0.5) / 2.0)
            k = contrast if (x - x0) % 2 == 0 else -contrast
            k += rng.uniform(-0.025, 0.025)
            t.set(x, y, shade(c, 1.0 + k))


def large_bell_heat(section):
    z0, z1, length = LARGE_H2_BELL[section]
    return lambda v: ramp(LARGE_H2_HEAT, z0 + (z1 - z0) * min(1.0, v / length))


def tex_large_bell_exit(name, s=1):
    """Cône de sortie du gros (« nozzle_hot ») : face extérieure, flancs et bout arrière (u 0..8, v 0..14 : z 0,2 -> 14), liseré de
    lèvre (u 0..8, v 14..16 : faces avant ; v 14 est le bord extérieur, arête claire), paroi intérieure (u 8..16, v 0..14 : de la
    lèvre vers le fond)."""
    rng = rng_for(name)
    t = Tex()
    fine_tubes(t, rng, 0, 15, 0, 27, large_bell_heat("sortie"))
    length = LARGE_H2_BELL["sortie"][2]
    fine_tubes(t, rng, 16, 31, 0, 27, lambda v: ramp(LARGE_H2_INNER, v * 14.0 / length), contrast=0.04)
    for x in range(16):                                           # liseré : bronze usé clair, arête vive au bord extérieur
        for y in range(28, 32):
            c = (176, 164, 146) if y == 28 else (146, 134, 118)
            t.set(x, y, shade(c, 1.0 + rng.uniform(-0.04, 0.04)))
    t.rect(16, 28, 31, 31, (50, 48, 62))
    return t


def tex_large_bell_mid(name, s=1):
    """Cônes du milieu et de l'arrière du gros (« nozzle ») : u 0..8 milieu (z 14 -> 29,8), u 8..16 arrière (z 29,8 -> 45) ; faces
    extérieures, flancs (colonne tournée) et bouts aux coudes ; rangée unie u 8..16, v 15,5..16 : bout de l'arrière, sous le
    collecteur."""
    rng = rng_for(name)
    t = Tex()
    fine_tubes(t, rng, 0, 15, 0, 31, large_bell_heat("milieu"))
    fine_tubes(t, rng, 16, 31, 0, 30, large_bell_heat("arriere"))
    t.rect(16, 31, 31, 31, ramp(LARGE_H2_HEAT, 45.0))
    return t


def tex_large_bell_col(name, s=1):
    """Épaule et col du gros (« nozzle_col ») : u 0..8, v 0..11,5 épaule (z 45 -> 53,5 ; face extérieure et flancs), u 8..16,
    v 0..8 acier clair du col (sa face extérieure en v 0..2), quart uni u 8..16, v 8..16 (gradin avant du col)."""
    rng = rng_for(name)
    t = Tex()
    fine_tubes(t, rng, 0, 15, 0, 23, large_bell_heat("epaule"))
    col = ramp(LARGE_H2_HEAT, 53.5)
    fine_tubes(t, rng, 0, 15, 24, 31, lambda v: col, contrast=0.03)
    fine_tubes(t, rng, 16, 31, 0, 15, lambda v: mix(col, (150, 152, 156), 0.25 if v < 0.5 or v > 1.5 else 0.0), contrast=0.03)
    flat_quarter(t, mix(col, (120, 122, 126), 0.3))
    return t


def tex_pump(name, s=1):
    """Turbopompe du gros : acier clair poli, joints de carter discrets, quart uni des gradins (volute)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, (172, 175, 176), (138, 141, 144), (206, 208, 208), 0.1)
    for x in range(N):
        t.blend(x, 9, (110, 112, 116), 0.55)
        t.blend(x, 10, (214, 216, 216), 0.35)
    for x in range(2, 16, 4):
        rivet(t, x, 4, (220, 222, 222), (112, 114, 118))
    patina(t, rng, rust=0, grime=2, streaks=0, strength=0.4)
    flat_quarter(t, (150, 153, 156))
    return t


def tex_dark_plain(name, s=1):
    """Fond de la bouche des deux hydrogènes (fichier propre à chaque bloc) : sombre uni, grain très fin et sans tache (le même motif se répète à chaque case du fond)."""
    rng = rng_for(name)
    t = Tex()
    for y in range(N):
        for x in range(N):
            t.set(x, y, shade((40, 38, 42), 1.0 + rng.uniform(-0.05, 0.05)))
    return t


# --------------------------------------------------------------------------------------
# Petit hydrogène, cloche lisse et métal revenu (fiche 09, retouche du 2026-11-08) : cônes de segments inclinés comme le gros, couleurs
# de revenu du gros ramenées à la cloche du petit (sortie z 0 -> col z 19, au lieu de 0 -> 53,5) ; fichiers propres au petit, les
# fonctions du gros ne changent pas. Zones d'uv : celles du projet tools/maquettes/blockbench/hydrogen_thruster.bbmodel.
# --------------------------------------------------------------------------------------
# (z du bord avant, z du bord arrière, longueur de génératrice = hauteur de la zone d'uv de la face extérieure) de chaque cône.
SMALL_H2_BELL = {"sortie": (0.2, 7.0, 6.809), "milieu": (7.0, 11.5, 4.547), "arriere": (11.5, 15.5, 4.191),
                 "epaule": (15.5, 19.0, 4.244)}
SMALL_H2_COL_Z = 19.0
# z du petit (px depuis la sortie) -> z de la rampe du gros. Pas linéaire : à l'échelle, le bronze sombre prenait les 4 premiers px,
# la partie la plus large et la plus vue de la petite cloche, qui virait au noir en jeu (occlusion ambiante gardée par la partie
# arrière). Le bronze sombre reste un liseré de ~2 px à la sortie, le bleu culmine vers z 6, le violet au milieu, la paille à l'épaule.
SMALL_H2_HEAT_Z = ((0.0, 0.0), (2.5, 11.0), (6.0, 19.0), (11.5, 27.0), (15.5, 38.0), (SMALL_H2_COL_Z, 53.5))


def small_heat(z):
    """Teinte de revenu du petit à z (px depuis la sortie) : la rampe du gros, de la lèvre au col, ramenée à 19 px (SMALL_H2_HEAT_Z)."""
    for (a0, b0), (a1, b1) in zip(SMALL_H2_HEAT_Z, SMALL_H2_HEAT_Z[1:]):
        if z <= a1:
            return ramp(LARGE_H2_HEAT, b0 + (b1 - b0) * max(0.0, z - a0) / (a1 - a0))
    return ramp(LARGE_H2_HEAT, SMALL_H2_HEAT_Z[-1][1])


def small_bell_heat(section):
    z0, z1, length = SMALL_H2_BELL[section]
    return lambda v: small_heat(z0 + (z1 - z0) * min(1.0, v / length))


def tex_small_bell_exit(name, s=1):
    """Cône de sortie du petit (« nozzle_hot ») : face extérieure, flancs et bout arrière (u 0..8, v 0..7 : z 0,2 -> 7), liseré de
    lèvre (v 14..15, faces avant ; v 14 est le bord extérieur, arête claire), paroi intérieure (u 8..16, v 0..7 : du fond, chaud, vers
    la lèvre)."""
    rng = rng_for(name)
    t = Tex()
    t.rect(0, 0, N - 1, N - 1, small_heat(3.0))
    fine_tubes(t, rng, 0, 15, 0, 13, small_bell_heat("sortie"))
    length = SMALL_H2_BELL["sortie"][2]
    fine_tubes(t, rng, 16, 31, 0, 13, lambda v: ramp(LARGE_H2_INNER, v * 14.0 / length), contrast=0.04)
    for x in range(16):
        for y in (28, 29):
            c = (176, 164, 146) if y == 28 else (146, 134, 118)
            t.set(x, y, shade(c, 1.0 + rng.uniform(-0.04, 0.04)))
    return t


def tex_small_bell_mid(name, s=1):
    """Cônes du milieu (u 0..8, z 7 -> 11,5) et de l'arrière (u 8..16, z 11,5 -> 15,5) du petit (« nozzle ») : faces extérieures,
    flancs (colonne tournée) et bouts aux coudes."""
    rng = rng_for(name)
    t = Tex()
    t.rect(0, 0, N - 1, N - 1, small_heat(11.5))
    fine_tubes(t, rng, 0, 15, 0, 9, small_bell_heat("milieu"))
    fine_tubes(t, rng, 16, 31, 0, 8, small_bell_heat("arriere"))
    return t


def tex_small_bell_col(name, s=1):
    """Épaule (u 0..8, v 0..4,5 : z 15,5 -> 19) et col du petit (« nozzle_col ») : acier clair du col en u 8..16, v 0..2 (face
    extérieure), quart uni u 8..16, v 8..16 (gradin avant du col)."""
    rng = rng_for(name)
    t = Tex()
    col = small_heat(SMALL_H2_COL_Z)
    t.rect(0, 0, N - 1, N - 1, col)
    fine_tubes(t, rng, 0, 15, 0, 8, small_bell_heat("epaule"))
    fine_tubes(t, rng, 16, 31, 0, 3, lambda v: col, contrast=0.03)
    flat_quarter(t, mix(col, (120, 122, 126), 0.3))
    return t


# --------------------------------------------------------------------------------------
# Gros ionique (refonte d'après les images 2 et 3, fiche 08b) : jeu propre au bloc, sans rouille ni cuivre. Gris clair et blanc
# cassé dominants, anthracite et noir en accents, tuyère chromée, lueur et voyants bleus, patine légère. Les zones uv (unités de
# modèle) sont celles de la source Blockbench tools/maquettes/blockbench/large_ion_thruster.bbmodel : une facette, une pièce ou un
# bandeau par zone ; « shell », « dark » et « light » sont en uv projetées (motif raccordable).
# --------------------------------------------------------------------------------------
LARGE_ION_ZONES = {
    # facettes claires (A, B, C) ; bandeau des bouts v 14..16
    ("plate", "A"): (0.0, 0.0, 5.8, 14.0), ("plate", "B"): (5.8, 0.0, 11.3, 14.0), ("plate", "C"): (11.3, 0.0, 16.0, 14.0),
    ("plate", "edge"): (0.0, 14.0, 16.0, 16.0),
    # facettes claires (D, E), facette B à ouïes (tronçon du milieu) ; bandeau des bouts
    ("plate_side", "D"): (0.0, 0.0, 4.2, 14.0), ("plate_side", "E"): (4.25, 0.0, 8.45, 14.0),
    ("plate_side", "Bvent"): (8.5, 0.0, 14.0, 14.0), ("plate_side", "edge"): (0.0, 14.0, 16.0, 16.0),
    # facettes sombres (C, D, E du tronçon arrière) ; bandeau des bouts sombre
    ("plate_dark", "C"): (0.0, 0.0, 4.7, 14.0), ("plate_dark", "D"): (4.75, 0.0, 8.95, 14.0),
    ("plate_dark", "E"): (9.0, 0.0, 13.2, 14.0), ("plate_dark", "edge"): (0.0, 14.0, 16.0, 16.0),
    # pièces sombres : collier moleté (dessus, couronne), rayons, moyeu (couronne, flancs), bride arrière (A..E), bandeau
    ("trim", "knurl"): (0.0, 0.0, 4.0, 5.5), ("trim", "flat"): (4.5, 0.0, 8.5, 4.0),
    ("trim", "spoke"): (9.0, 0.0, 10.0, 8.0),
    ("trim", "hubn"): (10.5, 0.0, 13.0, 1.5), ("trim", "hubs"): (10.5, 2.0, 13.0, 3.0),
    ("trim", "KA"): (0.0, 8.0, 5.8, 11.0), ("trim", "KB"): (6.0, 8.0, 11.6, 11.0), ("trim", "KC"): (0.0, 11.0, 4.8, 14.0),
    ("trim", "KD"): (5.0, 11.0, 9.4, 14.0), ("trim", "KE"): (9.5, 11.0, 13.9, 14.0), ("trim", "edge"): (0.0, 14.0, 16.0, 16.0),
    # tuyère : extérieur du cône, intérieur, lèvre (dessus, dedans, couronne), bague (dessus, couronne), flancs du cône
    ("chrome", "cone_out"): (0.0, 0.0, 4.15, 13.0), ("chrome", "cone_in"): (4.15, 0.0, 8.3, 13.0),
    ("chrome", "lip_out"): (8.5, 0.0, 12.75, 1.5), ("chrome", "lip_in"): (8.5, 1.5, 12.75, 3.0),
    ("chrome", "band_out"): (8.5, 3.0, 12.75, 4.5), ("chrome", "lip_n"): (8.5, 4.5, 12.75, 6.5),
    ("chrome", "band_n"): (8.5, 6.5, 12.75, 7.5), ("chrome", "flank"): (0.0, 13.5, 13.0, 14.75),
    # gradin dans l'alésage : couronne (anneaux en rangées) et paroi
    ("chrome_in", "ledge_n"): (0.0, 0.0, 4.0, 3.75), ("chrome_in", "ledge_in"): (4.5, 0.0, 8.25, 4.0),
    # conduites hydrauliques : flanc (un tube par rangée), dessus et dessous (un tube par colonne)
    ("pipe", "side"): (0.0, 0.0, 13.0, 1.5), ("pipe", "top"): (0.0, 2.0, 1.5, 15.0),
    # étiquette ambre, plaque à ouïes, joue avant, bandeaux des chants
    ("detail", "label"): (0.0, 0.0, 7.0, 4.0), ("detail", "vent"): (0.0, 4.5, 8.0, 15.5), ("detail", "cheek"): (8.25, 0.0, 14.0, 15.0),
    ("detail", "edge_h"): (0.0, 15.5, 16.0, 16.0), ("detail", "edge_v"): (14.25, 0.0, 16.0, 15.5),
    ("light", "lamp"): (0.0, 0.0, 2.0, 2.0),
}
art_common.DEFAULT_LI_ZONES.update(LARGE_ION_ZONES)


def tex_li_shell(name):
    """Tôle blanc cassé (plats du dessus et du dessous, cloison avant, échine)."""
    return li_tile(name, LI_W, LI_L, (250, 250, 246), LI_SEAM, WHITE, shade(LI_D, 0.7), WHITE)


def tex_li_dark(name):
    """Anthracite (fonds des renfoncements, quilles, cœur arrière, raccords) : même dessin que la tôle claire."""
    return li_tile(name, ANTH, ANTH_D, ANTH_L, ANTH_DD, ANTH_L, ANTH_L, ANTH_DD)


def tex_li_plate(name):
    """Facettes claires A, B, C (dessus, haut des flancs) : A porte les panneaux en relief (blanc, chevron, poignée, marquage),
    B une trappe et ses vis, C (un ton plus gris) un filet sombre et une couture en biais."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, LI_L, LI, LI_W, 0.1)
    a = LiZone(t, "plate", "A")                      # texels 0..11 ; panneau en relief à partir de (1, 2) jusqu'à la rangée 25
    li_plate(a, rng, LI_L)
    a.rect(1, 2, -1, 25, LI_W, 0.85)
    a.hline(2, WHITE, 0.4, 1)
    a.diagonal(1, 7, 4, 1)
    a.hline(11, LI_SEAM, 0.8, 5)
    a.hline(12, WHITE, 0.3, 5)
    a.hline(18, ANTH_D, 1.0, 2, 8)                   # poignée encastrée (une rainure, pas une fente : pas d'air de visage)
    a.hline(19, WHITE, 0.4, 2, 8)
    for i, j in ((2, 4), (8, 4), (2, 23), (8, 23), (0, 0), (0, 26)):
        a.screw(i, j)
    b = LiZone(t, "plate", "B")                      # texels 12..22
    li_plate(b, rng, LI_L)
    b.rect(2, 17, 7, 17, LI_SEAM, 0.8)               # trappe : rainure, verrou
    b.rect(2, 17, 2, 24, LI_SEAM, 0.8)
    b.rect(2, 24, 7, 24, WHITE, 0.4)
    b.rect(7, 17, 7, 24, WHITE, 0.4)
    b.rect(3, 18, 6, 23, LI_W, 0.5)
    b.set(5, 20, ANTH_D)
    b.set(5, 21, ANTH)
    for i, j in ((1, 1), (8, 1), (1, 12), (8, 12), (1, 26), (8, 26)):
        b.screw(i, j)
    c = LiZone(t, "plate", "C")                      # texels 23..31
    li_plate(c, rng, LI)
    c.vline(2, ANTH_D, 0.85, 1, 26)
    c.vline(3, WHITE, 0.3, 1, 26)
    c.diagonal(4, 18, 4, 1)
    c.hline(22, LI_SEAM, 0.8, 7)
    for i, j in ((5, 1), (5, 12), (5, 26)):
        c.screw(i, j)
    li_edge(LiZone(t, "plate", "edge"), rng, LI_W, LI)
    li_patina(t, rng, grime=2, scuffs=3)
    return t


def tex_li_plate_side(name):
    """Facettes claires D, E (bas des flancs) et facette B à ouïes du tronçon du milieu."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, LI, LI_D, LI_L, 0.1)
    d = LiZone(t, "plate_side", "D")                 # texels 0..7
    li_plate(d, rng, LI)
    for j in (4, 6, 8):                              # fentes d'aération
        d.hline(j, ANTH_DD, 1.0, 1, 6)
        d.hline(j + 1, WHITE, 0.3, 1, 6)
    for i, j in ((1, 1), (6, 1), (1, 26), (6, 26), (6, 17)):
        d.screw(i, j)
    e = LiZone(t, "plate_side", "E")                 # texels 8..16
    li_plate(e, rng, mix(LI, LI_D, 0.45))
    e.rect(1, 1, 2, 26, ANTH_D)                      # filet anthracite en creux
    e.vline(3, WHITE, 0.35, 1, 26)
    e.vline(1, ANTH_DD, 0.6, 1, 26)
    for i, j in ((5, 3), (5, 24)):
        e.screw(i, j)
    v = LiZone(t, "plate_side", "Bvent")             # texels 17..27 : ouïes en travers, cadre, vis
    v.fill(lambda i, j: li_grain(rng, LI))
    v.vline(0, shade(LI, 0.86))
    for j in range(3, 25, 2):
        v.hline(j, ANTH_DD, 1.0, 1, 8)
        v.hline(j + 1, LI_L, 0.8, 1, 8)
    v.hline(2, LI_D, 1.0, 1, 8)
    v.hline(25, WHITE, 0.4, 1, 8)
    for i, j in ((1, 0), (8, 0), (1, 26), (8, 26)):
        v.screw(i, j)
    li_edge(LiZone(t, "plate_side", "edge"), rng, LI_L, LI_D)
    li_patina(t, rng, grime=2, scuffs=3)
    return t


def tex_li_plate_dark(name):
    """Facettes anthracite C, D, E du tronçon arrière : filet clair (le liseré blanc de l'image 3), ailettes, couture en biais."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, ANTH, ANTH_D, ANTH_L, 0.1)
    c = LiZone(t, "plate_dark", "C")
    li_plate(c, rng, ANTH, 0.8)
    c.vline(1, LI_L, 0.85, 1, 26)
    c.vline(2, ANTH_DD, 0.5, 1, 26)
    for i, j in ((5, 1), (5, 12), (5, 26)):
        c.screw(i, j, dark=ANTH_L, light=ANTH_DD)
    d = LiZone(t, "plate_dark", "D")
    li_plate(d, rng, ANTH, 0.8)
    for j in list(range(2, 13, 2)) + list(range(17, 27, 2)):     # ailettes
        d.hline(j, ANTH_DD, 0.9, 1, 6)
        d.hline(j + 1, ANTH_L, 0.4, 1, 6)
    e = LiZone(t, "plate_dark", "E")
    li_plate(e, rng, mix(ANTH, ANTH_D, 0.4), 0.8)
    e.diagonal(1, 4, 4, 1, dark=ANTH_DD, light=ANTH_L)
    e.diagonal(5, 19, 4, -1, dark=ANTH_DD, light=ANTH_L)
    for i, j in ((5, 2), (2, 25)):
        e.screw(i, j, dark=ANTH_L, light=ANTH_DD)
    li_edge(LiZone(t, "plate_dark", "edge"), rng, ANTH_L, ANTH_D)
    li_patina(t, rng, grime=1, scuffs=2, strength=0.6)
    return t


def tex_li_trim(name):
    """Pièces de métal sombre : collier moleté entre corps et tuyère, rayons et moyeu de la grille, bride arrière boulonnée."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, ANTH, ANTH_D, ANTH_L, 0.08)
    k = LiZone(t, "trim", "knurl")                   # 8 × 11 texels ; v du nord (tuyère) au sud (corps)

    def knurl(i, j):
        if j in (0, k.h - 1):
            return li_grain(rng, ANTH_D)
        if j in (1, 2, k.h - 3, k.h - 2):              # deux bagues lisses en relief
            return li_grain(rng, CHR_D if j in (1, k.h - 3) else mix(CHR_D, ANTH, 0.5))
        return li_grain(rng, ANTH_L if (i + j) % 2 == 0 else ANTH_DD, 0.04)
    k.fill(knurl)
    f = LiZone(t, "trim", "flat")                    # couronne du collier : boulon au milieu
    f.fill(lambda i, j: li_grain(rng, ANTH if j else ANTH_L))
    f.rect(3, 2, 4, 3, CHR_D)
    f.set(3, 2, CHR_L)
    f.set(4, 3, ANTH_DD)
    s = LiZone(t, "trim", "spoke")                   # rayons : arête claire, flanc sombre
    s.fill(lambda i, j: li_grain(rng, ANTH_L if i == 0 else ANTH_D))
    h = LiZone(t, "trim", "hubn")
    h.fill(lambda i, j: li_grain(rng, CHR if j == 0 else (CHR_D if j == 1 else ANTH)))
    h = LiZone(t, "trim", "hubs")
    h.fill(lambda i, j: li_grain(rng, CHR_D if j == 0 else ANTH))
    for zone in ("KA", "KB", "KC", "KD", "KE"):     # bride arrière : 6 rangées (z 61..64), boulons tous les 4 texels
        z = LiZone(t, "trim", zone)
        z.fill(lambda i, j: li_grain(rng, ANTH_L if j == 0 else (ANTH_DD if j == z.h - 1 else ANTH)))
        for i in range(1, z.w - 1, 4):
            z.set(i, 2, CHR_L)
            z.set(i + 1, 2, CHR_D)
            z.set(i, 3, CHR_D)
            z.set(i + 1, 3, ANTH_DD)
    li_edge(LiZone(t, "trim", "edge"), rng, ANTH_L, ANTH_D)
    return t


def tex_li_chrome(name):
    """Tuyère chromée : cône brossé (anneaux gravés, teinte de chauffe bleutée à la lèvre), lèvre polie, bague, flancs."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR, CHR_D, CHR_L, 0.06)
    out = LiZone(t, "chrome", "cone_out")            # 26 rangées, de la lèvre (j 0) au collier

    def cone_out(j):
        c = ramp(((0, mix(CHR_L, (150, 160, 214), 0.35)), (3, CHR_W), (9, CHR_L), (18, CHR_L), (25, CHR)), j)
        if j in (4, 18, 22):
            return shade(c, 0.62)                     # anneaux gravés
        if j in (5, 19, 23):
            return mix(c, WHITE, 0.5)
        return c
    li_brushed_rows(out, rng, cone_out)
    inn = LiZone(t, "chrome", "cone_in")             # face du dessous : j 0 au fond (côté collier, reflet bleu), j 25 à la lèvre
    li_brushed_rows(inn, rng, lambda j: ramp(((0, mix(CHR_D, ION, 0.35)), (10, CHR_D), (25, CHR)), j))
    for zone, rows in (("lip_out", (CHR_W, CHR_L, CHR)), ("lip_in", (CHR_D, CHR, CHR_L)), ("band_out", (CHR_W, CHR_D, CHR_L)),
                       ("lip_n", (CHR_W, CHR_L, CHR_DD, CHR)), ("band_n", (CHR_W, CHR_D))):
        z = LiZone(t, "chrome", zone)
        z.w += 1                                     # les faces s'arrêtent à u 12,66 : la colonne du bord est vue au tiers
        li_brushed_rows(z, rng, lambda j, rows=rows: rows[min(j, len(rows) - 1)])
    fl = LiZone(t, "chrome", "flank")
    fl.h += 1                                        # flancs de 1,25 : la dernière rangée (v 14,5..15) est vue à moitié
    li_brushed_rows(fl, rng, lambda j: CHR_D if j else CHR, wide=False)
    return t


def tex_li_chrome_in(name):
    """Gradin de l'alésage : couronne à anneaux concentriques (rangées), paroi qui bleuit vers la grille d'émission."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR_D, CHR_DD, CHR, 0.06)
    n = LiZone(t, "chrome_in", "ledge_n")            # face nord : j 0 au bord extérieur (r 13,9), vers l'intérieur (r 10,25)
    n.h += 1                                         # la face (3,65 de haut) déborde de 0,3 texel sous la zone
    rings = (CHR_L, CHR_DD, CHR, CHR_L, CHR_DD, CHR, mix(CHR_L, ION_L, 0.3), mix(CHR_DD, ION_D, 0.5))
    li_brushed_rows(n, rng, lambda j: rings[min(j, len(rings) - 1)], wide=False)
    w = LiZone(t, "chrome_in", "ledge_in")           # face du dessous : j 0 au fond (z 9, contre la grille)
    w.w += 1                                         # faces de 3,66 de large : la colonne du bord est vue au tiers
    li_brushed_rows(w, rng, lambda j: ramp(((0, mix(CHR_D, ION, 0.5)), (3, mix(CHR_D, ION, 0.15)), (7, CHR)), j), wide=False)
    return t


def tex_li_pipe(name):
    """Conduites hydrauliques en acier : ombrées comme des cylindres (flanc : par rangée, dessus : par colonne)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR, CHR_D, CHR_L, 0.05)
    li_brushed_rows(LiZone(t, "pipe", "side"), rng, lambda j: (CHR_L, CHR, CHR_D)[min(j, 2)], wide=False)
    top = LiZone(t, "pipe", "top")
    cols = (CHR, CHR_W, CHR_D)
    top.fill(lambda i, j: li_grain(rng, cols[min(i, 2)], 0.04))
    return t


def tex_li_detail(name):
    """Étiquette (plaque noire marquée de blanc, bande ambre à chevrons), plaque à ouïes, joue avant (liseré blanc entre deux filets
    anthracite, couture, grille), chants clairs."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, LI, LI_D, LI_L, 0.08)
    lab = LiZone(t, "detail", "label")               # 14 × 8 texels, du nord (j 0) au sud
    lab.fill(lambda i, j: INK if j < 4 else (AMBER if j < 7 else ANTH_DD))
    for i, j in ((2, 1), (2, 2), (3, 1), (5, 1), (5, 2), (6, 2), (8, 1), (9, 1), (9, 2), (11, 2), (12, 1)):
        lab.set(i, j, (236, 238, 236))               # marquage blanc
    lab.hline(0, ANTH, 1.0)
    for i in range(0, lab.w, 3):                     # chevrons sombres sur l'ambre
        lab.set(i, 5, AMBER_D)
        lab.set(i + 1, 4, AMBER_D)
        lab.set(i + 1, 6, AMBER_D)
    lab.hline(4, AMBER_L, 0.35)
    vent = LiZone(t, "detail", "vent")               # 16 × 22 texels : deux colonnes d'ouïes, barre au milieu, cadre
    vent.fill(lambda i, j: li_grain(rng, LI_L))
    for j in range(2, vent.h - 2, 2):
        for i0, i1 in ((2, 6), (9, 13)):
            vent.hline(j, ANTH_DD, 1.0, i0, i1)
            vent.hline(j + 1, LI_W, 0.6, i0, i1)
    vent.vline(0, LI_D)
    vent.vline(-1, LI_D)
    vent.hline(0, LI_D)
    vent.hline(-1, LI_D)
    for i, j in ((1, 1), (14, 1), (1, 20), (14, 20)):
        vent.screw(i, j)
    ch = LiZone(t, "detail", "cheek")                # face nord : j 0 en haut
    ch.w = 11                                        # les joues n'utilisent que u 8,25..13,35 (texels 16..26) : cadre symétrique
    ch.fill(lambda i, j: li_grain(rng, LI_W))
    ch.vline(0, LI_D)
    ch.vline(-1, LI_D)
    ch.hline(0, LI_D)
    ch.hline(-1, LI_D)
    ch.rect(1, 1, -2, 2, ANTH_D)                     # bandeau anthracite haut et ses vis
    ch.set(2, 1, ANTH_L)
    ch.set(-3, 1, ANTH_L)
    ch.hline(7, ANTH, 1.0, 1, -2)                    # liseré blanc entre deux filets
    ch.hline(8, WHITE, 1.0, 1, -2)
    ch.hline(9, ANTH, 1.0, 1, -2)
    ch.seam(16, dark=LI_SEAM, i0=1, i1=-2)
    ch.diagonal(1, 17, 4, 1)
    ch.diagonal(-2, 17, 4, -1)
    for j in range(23, 28, 2):                       # grille basse
        ch.hline(j, ANTH_DD, 1.0, 3, -4)
        ch.hline(j + 1, WHITE, 0.3, 3, -4)
    for i, j in ((2, 11), (-3, 11), (2, 27), (-3, 27)):
        ch.screw(i, j)
    LiZone(t, "detail", "edge_h").fill(lambda i, j: li_grain(rng, LI_D))
    LiZone(t, "detail", "edge_v").fill(lambda i, j: li_grain(rng, LI))
    return t


def tex_li_light(name):
    """Voyants bleus (émissifs) : bleu clair uni en uv projetées, pastille à cœur blanc dans la zone « lamp »."""
    rng = rng_for(name)
    t = Tex()
    for y in range(N):
        for x in range(N):
            t.set(x, y, li_grain(rng, ION_L, 0.04))
    lamp = LiZone(t, "light", "lamp")
    lamp.fill(lambda i, j: ION_W if (i, j) == (1, 1) else (ION if i == 3 or j == 3 else ION_L))   # faces de 1,5 : texels 0..2
    return t


def tex_li_glow_cell(name, cell):
    """Grille d'émission (émissive, uv projetées sur la face nord) : cœur blanc bleuté, lueur bleue vers le bord, anneaux sombres
    concentriques et lignes radiales tous les 30° (entre les rayons, tournés de 15° + 30° k) ; au-delà de r 10,25, caché par le
    gradin, bleu sombre."""
    rng = rng_for(name)
    t = Tex()
    cx, cy = LARGE_ION_CENTRE
    for ty in range(N):
        for tx in range(N):
            gx = 16.0 * cell[0] + 16.0 - (tx + 0.5) / 2.0
            gy = 16.0 * cell[1] + 16.0 - (ty + 0.5) / 2.0
            d = math.hypot(gx - cx, gy - cy)
            c = glow_ramp(min(d / 10.25, 1.0), ION_PALETTE)
            if 3.0 < d < 10.25:
                if min(abs(d - r) for r in (3.6, 6.2, 8.7)) < 0.3:
                    c = mix(c, ION_D, 0.6)
                phi = math.degrees(math.atan2(gx - cx, gy - cy)) % 30.0
                if d * math.sin(math.radians(min(phi, 30.0 - phi))) < 0.3:
                    c = mix(c, ION_D, 0.45)
            if rng.random() < 0.02:
                c = mix(c, ION_W, 0.15)
            t.set(tx, ty, c)
    return t


def large_ion_roles():
    roles = {"shell": tex_li_shell, "plate": tex_li_plate, "plate_side": tex_li_plate_side, "plate_dark": tex_li_plate_dark,
             "trim": tex_li_trim, "chrome": tex_li_chrome, "chrome_in": tex_li_chrome_in, "dark": tex_li_dark, "pipe": tex_li_pipe,
             "detail": tex_li_detail, "light": tex_li_light}
    for cy in range(2):
        for cx in range(3):
            roles["glow_%d%d" % (cx, cy)] = (lambda c: (lambda n: tex_li_glow_cell(n, c)))((cx, cy))
    return roles


# --------------------------------------------------------------------------------------
# Petit ionique au style du gros (fiche 08, refonte au style du gros ionique) : mêmes couleurs et mêmes dessins que le gros (fonctions
# li_*), à l'échelle d'une nacelle de 16 px ; fichiers propres au petit (ion_thruster_*), aucune texture du gros n'est modifiée. Les
# zones uv (unités de modèle) sont celles de la source Blockbench tools/maquettes/blockbench/ion_thruster.bbmodel ; « shell » et
# « dark » en uv projetées. Les facettes F et M font 8 px de long (16 rangées), R 5,75 (couture à la rangée 7, même z partout).
# --------------------------------------------------------------------------------------
SMALL_ION_ZONES = {
    # facettes claires A, B, C, facette B à ouïes (tronçon du milieu) ; bandeau des bouts (épaisseur 1 px) v 15..16
    ("plate", "A"): (0.0, 0.0, 3.6, 8.0), ("plate", "B"): (3.6, 0.0, 7.2, 8.0), ("plate", "C"): (7.2, 0.0, 10.8, 8.0),
    ("plate", "Bvent"): (10.8, 0.0, 14.4, 8.0), ("plate", "edge"): (0.0, 15.0, 16.0, 16.0),
    # facettes anthracite B, C du tronçon arrière
    ("plate_dark", "B"): (0.0, 0.0, 3.6, 8.0), ("plate_dark", "C"): (3.6, 0.0, 7.2, 8.0), ("plate_dark", "edge"): (0.0, 15.0, 16.0, 16.0),
    # collier moleté (dessus, couronne), rayons, bride arrière (A, B, C), bandeau ; le moyeu est dans « glow » (zone « hub »)
    ("trim", "knurl"): (0.0, 0.0, 4.0, 3.0), ("trim", "flat"): (4.25, 0.0, 8.25, 2.5), ("trim", "spoke"): (8.5, 0.0, 9.0, 4.5),
    ("trim", "KA"): (0.0, 8.0, 3.6, 9.75), ("trim", "KB"): (3.6, 8.0, 7.2, 9.75), ("trim", "KC"): (7.2, 8.0, 10.8, 9.75),
    ("trim", "edge"): (0.0, 15.0, 16.0, 16.0),
    # tuyère : extérieur et intérieur du cône, lèvre (dessus, dedans, couronne), bague (dessus, couronne), flancs du cône
    ("chrome", "cone_out"): (0.0, 0.0, 3.25, 6.0), ("chrome", "cone_in"): (3.25, 0.0, 6.5, 6.0),
    ("chrome", "lip_out"): (6.75, 0.0, 10.0, 0.75), ("chrome", "lip_in"): (6.75, 1.0, 10.0, 1.75),
    ("chrome", "band_out"): (6.75, 2.0, 10.0, 3.0), ("chrome", "lip_n"): (6.75, 3.25, 10.0, 4.75),
    ("chrome", "band_n"): (6.75, 5.0, 10.0, 6.0), ("chrome", "flank"): (0.0, 6.5, 6.0, 7.5),
    # gradin dans l'alésage : couronne et paroi
    ("chrome_in", "ledge_n"): (0.0, 0.0, 3.0, 2.0), ("chrome_in", "ledge_in"): (3.25, 0.0, 6.25, 2.25),
    # conduite : flanc (rangées), dessus et dessous (colonnes)
    ("pipe", "side"): (0.0, 0.0, 14.5, 1.5), ("pipe", "top"): (15.0, 0.0, 16.0, 16.0),
    # étiquette ambre, plaque à ouïes, bandeaux des chants
    ("detail", "label"): (0.0, 0.0, 2.5, 2.0), ("detail", "vent"): (3.0, 0.0, 5.75, 6.75),
    ("detail", "edge_h"): (0.0, 15.5, 16.0, 16.0),
    ("light", "lamp"): (0.0, 0.0, 1.0, 1.0),
    # moyeu de la grille (émissif comme elle) : anneau chromé autour du cœur blanc bleuté, dans un coin hors du disque (r > 5,45)
    ("glow", "hub"): (0.0, 0.0, 2.5, 2.5),
}
SMALL_ION_MOUTH = (8.0, 8.0, 5.0)    # centre et rayon du fond lumineux (alésage du gradin)


def si_zone(t, tex, zone):
    return LiZone(t, tex, zone, SMALL_ION_ZONES)


def si_plate(z, rng, base, edge_k=0.86):
    """Fond d'une facette du petit : grain, bord en u plus sombre (joint entre facettes), couture en travers à la rangée 7."""
    z.fill(lambda i, j: li_grain(rng, base))
    z.vline(0, shade(base, edge_k), 1.0)
    z.seam(7, dark=shade(base, 0.58))


def tex_si_plate(name):
    """Facettes claires : A (dessus) porte le panneau blanc (en relief sur M et R), B une trappe, C un filet sombre, Bvent des
    ouïes en travers."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, LI_L, LI, LI_W, 0.1)
    a = si_zone(t, "plate", "A")                     # 7 × 16 texels ; panneau (1, 1)..(5, 14), sous le relief u 0,35..2,75
    si_plate(a, rng, LI_L)
    a.rect(1, 1, 5, 14, LI_W, 0.85)
    a.hline(1, WHITE, 0.4, 1, 5)
    a.hline(4, LI_SEAM, 0.8, 3, 5)                   # rainure courte, couture en biais, une vis (rien qui fasse un visage)
    a.hline(5, WHITE, 0.3, 3, 5)
    a.diagonal(1, 10, 3, 1)
    a.screw(1, 1)
    b = si_zone(t, "plate", "B")                     # 7 × 16
    si_plate(b, rng, LI_L)
    b.rect(2, 10, 5, 10, LI_SEAM, 0.8)               # trappe : rainure, verrou
    b.rect(2, 10, 2, 14, LI_SEAM, 0.8)
    b.rect(2, 14, 5, 14, WHITE, 0.4)
    b.rect(5, 10, 5, 14, WHITE, 0.4)
    b.set(4, 12, ANTH_D)
    for i, j in ((1, 1), (5, 4)):                    # vis décalées (pas deux points alignés au-dessus de la trappe)
        b.screw(i, j)
    c = si_zone(t, "plate", "C")                     # 8 × 16 (6 vus)
    si_plate(c, rng, LI)
    c.vline(2, ANTH_D, 0.85, 1, 14)
    c.vline(3, WHITE, 0.3, 1, 14)
    c.diagonal(4, 9, 2, 1)
    c.screw(4, 2)
    v = si_zone(t, "plate", "Bvent")                 # 7 × 16 : ouïes en travers, cadre, vis
    v.fill(lambda i, j: li_grain(rng, LI))
    v.vline(0, shade(LI, 0.86))
    for j in range(3, 14, 2):
        v.hline(j, ANTH_DD, 1.0, 1, 5)
        v.hline(j + 1, LI_L, 0.8, 1, 5)
    v.hline(2, LI_D, 1.0, 1, 5)
    for i, j in ((1, 0), (5, 0), (1, 15), (5, 15)):
        v.screw(i, j)
    li_edge(si_zone(t, "plate", "edge"), rng, LI_W, LI)
    li_patina(t, rng, grime=2, scuffs=3)
    return t


def tex_si_plate_dark(name):
    """Facettes anthracite B, C du tronçon arrière : filet clair (liseré blanc), ailettes."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, ANTH, ANTH_D, ANTH_L, 0.1)
    b = si_zone(t, "plate_dark", "B")
    si_plate(b, rng, ANTH, 0.8)
    b.vline(1, LI_L, 0.85, 1, 10)
    b.vline(2, ANTH_DD, 0.5, 1, 10)
    b.screw(5, 2, dark=ANTH_L, light=ANTH_DD)
    c = si_zone(t, "plate_dark", "C")
    si_plate(c, rng, mix(ANTH, ANTH_D, 0.3), 0.8)
    for j in (2, 4, 9):                              # ailettes
        c.hline(j, ANTH_DD, 0.9, 1, 4)
        c.hline(j + 1, ANTH_L, 0.4, 1, 4)
    li_edge(si_zone(t, "plate_dark", "edge"), rng, ANTH_L, ANTH_D)
    li_patina(t, rng, grime=1, scuffs=2, strength=0.6)
    return t


def tex_si_trim(name):
    """Métal sombre : collier moleté (deux bagues lisses), rayons de la grille, bride arrière boulonnée."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, ANTH, ANTH_D, ANTH_L, 0.08)
    k = si_zone(t, "trim", "knurl")                  # 8 × 6 texels ; v du nord (tuyère) au sud (corps)

    def knurl(i, j):
        if j in (0, k.h - 1):
            return li_grain(rng, ANTH_D)
        if j == 1:
            return li_grain(rng, CHR_D)               # bague lisse en relief
        return li_grain(rng, ANTH_L if (i + j) % 2 == 0 else ANTH_DD, 0.04)
    k.fill(knurl)
    f = si_zone(t, "trim", "flat")
    f.fill(lambda i, j: li_grain(rng, ANTH_L if j == 0 else ANTH))
    s = si_zone(t, "trim", "spoke")                  # 1 × 9
    s.fill(lambda i, j: li_grain(rng, ANTH_L if j % 4 else ANTH))
    for zone in ("KA", "KB", "KC"):                  # bride (z 30,25..32) : 3,5 rangées vues, boulons tous les 3 texels
        z = si_zone(t, "trim", zone)
        z.h += 1                                      # la demi-rangée du bas (v 9,5..9,75) prend la rangée sombre du bord
        z.fill(lambda i, j: li_grain(rng, ANTH_L if j == 0 else (ANTH_DD if j == z.h - 1 else ANTH)))
        for i in range(1, z.w - 1, 3):
            z.set(i, 1, CHR_L)
            z.set(i + 1, 1, CHR_D)
    li_edge(si_zone(t, "trim", "edge"), rng, ANTH_L, ANTH_D)
    return t


def tex_si_chrome(name):
    """Tuyère chromée : cône brossé (deux anneaux gravés, teinte de chauffe bleutée à la lèvre), lèvre polie, bague, flancs."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR, CHR_D, CHR_L, 0.06)
    out = si_zone(t, "chrome", "cone_out")           # 12 rangées, de la lèvre (j 0) au collier

    def cone_out(j):
        c = ramp(((0, mix(CHR_L, (150, 160, 214), 0.35)), (2, CHR_W), (5, CHR_L), (11, CHR)), j)
        if j in (3, 8):
            return shade(c, 0.62)                     # anneaux gravés
        if j in (4, 9):
            return mix(c, WHITE, 0.5)
        return c
    li_brushed_rows(out, rng, cone_out)
    inn = si_zone(t, "chrome", "cone_in")            # face du dessous : j 0 au fond (côté collier, reflet bleu), j 11 à la lèvre
    li_brushed_rows(inn, rng, lambda j: ramp(((0, mix(CHR_D, ION, 0.35)), (5, CHR_D), (11, CHR)), j))
    for zone, rows in (("lip_out", (CHR_W, CHR_L)), ("lip_in", (CHR_D, CHR)), ("band_out", (CHR_W, CHR_D)),
                       ("lip_n", (CHR_W, CHR_L, CHR_DD)), ("band_n", (CHR_W, CHR_D))):
        z = si_zone(t, "chrome", zone)
        if zone in ("lip_out", "lip_in"):
            z.h += 1                                 # faces de 0,75 : la deuxième rangée est vue à moitié
        li_brushed_rows(z, rng, lambda j, rows=rows: rows[min(j, len(rows) - 1)])
    li_brushed_rows(si_zone(t, "chrome", "flank"), rng, lambda j: CHR_D if j else CHR, wide=False)
    return t


def tex_si_chrome_in(name):
    """Gradin de l'alésage : couronne à anneaux (rangées), paroi qui bleuit vers la grille d'émission."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR_D, CHR_DD, CHR, 0.06)
    rings = (CHR_L, CHR_DD, mix(CHR_L, ION_L, 0.3), mix(CHR_DD, ION_D, 0.5))
    li_brushed_rows(si_zone(t, "chrome_in", "ledge_n"), rng, lambda j: rings[min(j, 3)], wide=False)
    li_brushed_rows(si_zone(t, "chrome_in", "ledge_in"), rng,
                    lambda j: ramp(((0, mix(CHR_D, ION, 0.5)), (2, mix(CHR_D, ION, 0.15)), (3, CHR)), j), wide=False)
    return t


def tex_si_pipe(name):
    """Conduite en acier, ombrée comme un cylindre (flanc : par rangée, dessus : par colonne)."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, CHR, CHR_D, CHR_L, 0.05)
    li_brushed_rows(si_zone(t, "pipe", "side"), rng, lambda j: (CHR_L, CHR, CHR_D)[min(j, 2)], wide=False)
    si_zone(t, "pipe", "top").fill(lambda i, j: li_grain(rng, (CHR_W, CHR_D)[min(i, 1)], 0.04))
    return t


def tex_si_detail(name):
    """Étiquette (plaque noire marquée de blanc, bande ambre à chevrons), plaque à ouïes, chants clairs."""
    rng = rng_for(name)
    t = Tex()
    noise_fill(t, rng, LI, LI_D, LI_L, 0.08)
    lab = si_zone(t, "detail", "label")              # 5 × 4 texels, du nord (j 0) au sud
    lab.fill(lambda i, j: INK if j < 2 else AMBER)
    for i in (1, 2, 3):
        lab.set(i, 1, (236, 238, 236))               # marquage blanc (un trait)
    lab.set(0, 3, AMBER_D)
    lab.set(2, 3, AMBER_D)
    lab.set(4, 3, AMBER_D)
    lab.set(1, 2, AMBER_L)
    lab.set(3, 2, AMBER_L)
    vent = si_zone(t, "detail", "vent")              # 5 × 13 : ouïes en travers, cadre
    vent.fill(lambda i, j: li_grain(rng, LI_L))
    for j in range(2, vent.h - 2, 2):
        vent.hline(j, ANTH_DD, 1.0, 1, 3)
        vent.hline(j + 1, LI_W, 0.6, 1, 3)
    vent.vline(0, LI_D)
    vent.vline(-1, LI_D)
    vent.hline(0, LI_D)
    vent.hline(-1, LI_D)
    si_zone(t, "detail", "edge_h").fill(lambda i, j: li_grain(rng, LI_D))
    return t


def tex_si_light(name):
    """Voyants bleus (émissifs) : bleu clair uni, pastille à cœur blanc dans la zone « lamp » (2 × 2 texels) qu'utilisent leurs faces."""
    rng = rng_for(name)
    t = Tex()
    for y in range(N):
        for x in range(N):
            t.set(x, y, li_grain(rng, ION_L, 0.04))
    si_zone(t, "light", "lamp").fill(lambda i, j: ION_W if (i, j) == (0, 0) else (ION if (i, j) == (1, 1) else ION_L))
    return t


def tex_si_glow(name):
    """Grille d'émission (émissive, uv projetées sur la face nord) : cœur blanc bleuté, lueur bleue vers le bord, trois anneaux
    sombres et lignes radiales tous les 45° (entre les huit rayons, tournés de 22,5° + 45° k) ; au-delà de r 5, caché par le
    gradin, bleu sombre."""
    rng = rng_for(name)
    t = Tex()
    cx, cy, r = SMALL_ION_MOUTH
    for ty in range(N):
        for tx in range(N):
            gx = 16.0 - (tx + 0.5) / 2.0
            gy = 16.0 - (ty + 0.5) / 2.0
            d = math.hypot(gx - cx, gy - cy)
            c = glow_ramp(min(d / r, 1.0), ION_PALETTE)
            if 1.3 < d < r:
                if min(abs(d - k) for k in (1.8, 3.0, 4.2)) < 0.26:
                    c = mix(c, ION_D, 0.55)
                phi = math.degrees(math.atan2(gx - cx, gy - cy)) % 45.0
                if d * math.sin(math.radians(min(phi, 45.0 - phi))) < 0.26:
                    c = mix(c, ION_D, 0.4)
            if rng.random() < 0.02:
                c = mix(c, ION_W, 0.15)
            t.set(tx, ty, c)
    # Moyeu (5 × 5, face avant ; ses flancs reprennent la première rangée et la première colonne) : anneau chromé d'un texel,
    # coins sombres qui l'arrondissent, cœur blanc bleuté de 3 × 3 aux coins bleu clair, comme le cœur du gros vu dans son moyeu.
    h = si_zone(t, "glow", "hub")
    for j in range(h.h):
        for i in range(h.w):
            edge_i, edge_j = i in (0, h.w - 1), j in (0, h.h - 1)
            if edge_i and edge_j:
                c = ANTH
            elif edge_i or edge_j:
                c = CHR_L if (i == 0 or j == 0) else CHR_D
            elif (i, j) == (2, 2):
                c = ION_W
            else:
                c = mix(ION_W, ION_L, 0.6 if abs(i - 2) + abs(j - 2) == 2 else 0.25)
            h.set(i, j, c)
    return t


def small_ion_roles():
    """Petit ionique : « shell », « dark » reprennent les tôles du gros (même dessin, fichiers du petit)."""
    return {"shell": tex_li_shell, "plate": tex_si_plate, "plate_dark": tex_si_plate_dark, "trim": tex_si_trim,
            "chrome": tex_si_chrome, "chrome_in": tex_si_chrome_in, "dark": tex_li_dark, "pipe": tex_si_pipe,
            "detail": tex_si_detail, "light": tex_si_light, "glow": tex_si_glow}


# --------------------------------------------------------------------------------------
# Propulseurs atmosphériques, refonte en turbosoufflante (fiches 07 et 07b) : jeu propre aux deux blocs, sans rouille ni cuivre.
# Nacelle en aluminium brossé gris (stries de tour), lèvre d'entrée polie, intérieur anthracite (revêtement du conduit, stator,
# grilles d'inverseur), ventilateur en titane autour d'un cône graphite. Accents : bande rouge au plan du
# ventilateur, bague anthracite du capot mobile, trappes, plaques à inscription, grille d'accessoire, voyants verts discrets.
# Zones uv (unités de modèle) : celles des sources tools/maquettes/blockbench/atmospheric_thruster.bbmodel et
# large_atmospheric_thruster.bbmodel (mêmes uv). Le grand a des textures de 64 texels : le même dessin, placé en unités uv, deux
# fois plus fin (deux texels par pixel de modèle dans le jeu pour les deux blocs). Plus de platine carrée au dos (retour du
# joueur, 2026-11-09) : cône de queue, bride ronde et moyeu bombé dans « dark » ; les fichiers *_mount restent sur le disque, orphelins.
# --------------------------------------------------------------------------------------
ATMO_ZONES = {
    # lèvre polie : couronne avant (face nord de l'anneau), paroi de l'entrée (dessous), dessus du cône, flancs et bout du cône
    ("lip", "front"): (0.0, 0.0, 1.909, 1.25), ("lip", "inlet"): (4.5, 0.0, 6.409, 2.75),
    ("lip", "cone"): (6.75, 0.0, 8.817, 2.8127), ("lip", "flank"): (0.0, 3.0, 2.8127, 3.9),
    # capot : F1 (capot avant, bande rouge), F2a..F2d (panneaux du milieu : uni, trappe, plaque et voyant, grille), revêtement du
    # conduit (dessous de F1), capot mobile (Sa, Sb), carénage arrière (Aa, Ab, flancs), chants
    ("cowl", "F1"): (0.0, 0.0, 2.067, 5.0), ("cowl", "F2a"): (0.0, 5.25, 2.067, 13.25),
    ("cowl", "F2b"): (2.25, 0.0, 4.317, 8.0), ("cowl", "F2c"): (2.25, 8.0, 4.317, 16.0),
    ("cowl", "F2d"): (4.5, 0.0, 6.567, 8.0), ("cowl", "liner"): (4.5, 8.25, 6.567, 13.25),
    ("cowl", "Sa"): (6.75, 0.0, 8.791, 3.5), ("cowl", "Sb"): (6.75, 3.75, 8.791, 7.25),
    ("cowl", "Aa"): (9.0, 0.0, 11.041, 4.9244), ("cowl", "Ab"): (9.0, 5.25, 11.041, 10.1744),
    ("cowl", "end"): (6.75, 7.5, 8.817, 8.5), ("cowl", "Aflank"): (4.5, 13.5, 9.4244, 14.5),
    # sombre : grilles d'inverseur, fond du conduit (stator) ; dos : cône de queue (dessus, flancs), bride de queue (pourtour, dos
    # avec ou sans boulon, alésage, flancs), moyeu bombé (dessus, bouts, flancs)
    ("dark", "casc"): (0.0, 0.0, 1.936, 6.0), ("dark", "core"): (2.25, 0.0, 3.988, 5.1),
    ("dark", "tail"): (4.25, 0.0, 5.765, 1.6992), ("dark", "tail_flank"): (4.25, 2.0, 5.9492, 2.9),
    ("dark", "rim"): (6.25, 0.0, 7.475, 1.2), ("dark", "back"): (6.25, 1.25, 7.475, 3.4),
    ("dark", "back_b"): (7.75, 1.25, 8.975, 3.4), ("dark", "bore"): (6.25, 3.75, 7.475, 4.95),
    ("dark", "ring_flank"): (8.0, 3.75, 9.2, 5.9), ("dark", "hub"): (9.25, 0.0, 10.644, 2.6306),
    ("dark", "hub_tip"): (9.25, 2.5, 10.644, 3.3), ("dark", "hub_flank"): (11.0, 0.0, 13.6306, 0.8),
    # ventilateur (faces marquées tintindex 9) : dessus du cône (12 facettes côte à côte), flancs et pointe du cône, moyeu, pales
    ("fan", "spiral"): (0.0, 0.0, 15.756, 2.9364), ("fan", "spn_flank"): (0.0, 3.25, 2.9364, 4.05),
    ("fan", "spn_tip"): (3.25, 3.25, 4.563, 4.05), ("fan", "hub"): (5.0, 3.25, 6.313, 5.25),
    ("fan", "blade"): (0.0, 4.5, 1.6, 8.4), ("fan", "blade_edge"): (2.0, 4.5, 2.25, 8.4),
    ("fan", "blade_back"): (2.75, 6.75, 4.35, 10.65), ("fan", "blade_tip"): (2.5, 4.5, 4.1, 4.75),
}
art_common.DEFAULT_AT_ZONES.update(ATMO_ZONES)
LARGE_ATMO_TEXELS = 64              # grand atmosphérique : textures de 64 texels (mêmes uv que le petit)


def at_flat_rows(z, stops):
    """Face de gradin d'une couronne fermée (segments qui se recouvrent, GUIDE_STYLE §11.5) : une couleur par rangée, ramp(stops, v),
    sans grain, patine ni motif en travers. Deux segments voisins y prennent la même couleur au même rayon : aucun scintillement.
    À appeler en dernier, après {@code li_patina}."""
    z.fill(lambda i, j: ramp(stops, z.v(j)))


def at_panel(z, rng, base, seam=None):
    """Facette de capot : brossé, joint entre facettes (colonne 0 plus sombre), couture en travers à v = {@code seam}."""
    at_brushed(z, rng, ((0.0, base),))
    z.vline(0, shade(base, 0.86), 1.0)
    if seam is not None:
        z.seam(z.j(seam), dark=AL_DD, light=AL_W)


def at_text(z, u0, v, length, c=ANTH_D, k=0.85):
    """Inscription : rangée de tirets d'un texel (lettres) sur {@code length} unités uv."""
    j = z.j(v)
    for i in range(z.i(u0), z.i(u0 + length - 1e-3) + 1):
        if (i * 7 + j * 3) % 5 not in (1, 4):
            z.blend(i, j, c, k)


def tex_at_lip(name, n):
    """Lèvre d'entrée polie : couronne avant (reflet vers le bord extérieur), paroi de l'entrée (s'assombrit vers le ventilateur,
    joint au revêtement), cône de la lèvre (poli au nez, aluminium au raccord du capot, joint sombre), flancs."""
    rng = rng_for(name)
    t = Tex(size=n)
    noise_fill(t, rng, CHR, CHR_D, CHR_L, 0.05)
    f = AtZone(t, "lip", "front")                    # face nord : v 0 au bord extérieur (r 7,25), v 1,25 à l'entrée (r 6)
    lip_front = ((0.0, CHR_L), (0.35, CHR_W), (0.8, CHR_L), (1.25, CHR))
    at_brushed(f, rng, lip_front, wide=False)        # (tirage gardé : les autres zones ne changent pas)
    w = AtZone(t, "lip", "inlet")                    # dessous : v 0 à l'avant, v 2,75 au revêtement du conduit
    at_brushed(w, rng, ((0.0, CHR_L), (1.0, CHR), (2.5, CHR_D)))
    w.band(2.5, 2.75, CHR_DD, 0.8)
    c = AtZone(t, "lip", "cone")                     # dessus : v 0 au nez (r 7,25), v 2,81 au capot (r 7,85)
    at_brushed(c, rng, ((0.0, CHR_L), (0.45, CHR_W), (1.3, CHR_L), (2.4, AL_L)))
    c.band(2.55, 2.8127, AL_DD, 0.85)
    fl = AtZone(t, "lip", "flank")
    at_brushed(fl, rng, ((0.0, CHR_L), (0.9, CHR)), wide=False)
    li_patina(t, rng, grime=1, scuffs=2, strength=0.5)
    at_flat_rows(f, lip_front)                       # couronne avant : gradin de couronne fermée, uni par rayon
    return t


def tex_at_cowl(name, n):
    """Capot en aluminium brossé : bande rouge au plan du ventilateur (F1), panneaux du milieu (uni, trappe, plaque à inscription
    et voyant vert, grille d'accessoire), revêtement du conduit (bande d'usure au bout des pales, perforations), capot mobile
    (fente devant, bague anthracite, marquage), carénage arrière qui fonce vers le dos."""
    rng = rng_for(name)
    t = Tex(size=n)
    noise_fill(t, rng, AL, AL_D, AL_L, 0.06)
    f1 = AtZone(t, "cowl", "F1")                     # v 0 à z 2,75 (raccord de la lèvre) .. v 5 à z 7,75
    at_brushed(f1, rng, ((0.0, AL_L), (5.0, AL)))
    f1.vline(0, shade(AL_L, 0.88), 1.0)
    f1.band(0.5, 1.5, AT_RED, 0.9)                   # bande rouge au plan des pales (z 3,25..4,25)
    f1.band(1.25, 1.5, AT_RED_D, 0.5)
    f1.band(4.75, 5.0, AL_DD, 0.7)                   # joint avec le capot du milieu
    a = AtZone(t, "cowl", "F2a")                     # panneaux du milieu : v 0 à z 7,75 .. v 8 à z 15,75
    at_panel(a, rng, AL_L, seam=4.0)
    a.screw(a.i(0.5), a.j(3.25))
    a.screw(a.i(0.5), a.j(4.75))
    b = AtZone(t, "cowl", "F2b")                     # trappe (dessus, dessous)
    at_panel(b, rng, AL_L)
    b.box(0.25, 1.0, 1.8, 1.0, AL_DD, 0.8)           # cadre : haut et gauche sombres, bas et droite clairs
    b.box(0.25, 1.0, 0.25, 6.5, AL_DD, 0.8)
    b.box(0.25, 6.5, 1.8, 6.5, AL_W, 0.45)
    b.box(1.8, 1.0, 1.8, 6.5, AL_W, 0.45)
    for u in (0.75, 1.5):                            # verrous
        b.box(u, 6.0, u, 6.0, ANTH_D, 0.9)
    at_text(b, 0.75, 2.0, 0.9)
    c = AtZone(t, "cowl", "F2c")                     # flancs : plaque à inscription, voyant vert
    at_panel(c, rng, AL_L, seam=6.5)
    c.box(0.25, 1.0, 1.8, 2.5, AL_W, 0.8)            # plaque claire, une ligne d'inscription
    at_text(c, 0.5, 1.5, 1.1)
    c.box(0.75, 4.25, 1.25, 4.75, AT_LED_D, 1.0)     # voyant : collerette sombre, cœur vert
    c.box(1.0, 4.25, 1.25, 4.5, AT_LED, 1.0)
    d = AtZone(t, "cowl", "F2d")                     # biais : grille d'accessoire (ouïes d'un texel)
    at_panel(d, rng, AL_L, seam=3.0)
    i0, i1 = d.i(0.3), d.i(1.75)
    for j in range(d.j(5.0), d.j(7.0 - 1e-3) + 1):
        d.rect(i0, j, i1, j, ANTH_DD if (j - d.j(5.0)) % 2 == 0 else AL_D, 0.9)
    d.rect(i0, d.j(7.0), i1, d.j(7.0), AL_W, 0.4)
    ln = AtZone(t, "cowl", "liner")                  # revêtement du conduit (dessous de F1) : v 0 à z 2,75 .. v 5 à z 7,75
    ln.fill(lambda i, j: li_grain(rng, ANTH))
    for j in range(ln.h):
        for i in range(ln.w):
            if i % 2 == 0 and j % 2 == 1:
                ln.set(i, j, li_grain(rng, ANTH_D))   # perforations
    ln.band(0.5, 1.5, ANTH_L, 0.85)                  # bande d'usure au bout des pales
    ln.band(0.0, 0.25, CHR_D, 0.6)                   # raccord de la lèvre
    e = AtZone(t, "cowl", "end")                     # chants (bout du capot, avant du capot mobile, bout du carénage)
    cowl_end = ((0.0, AL_L), (0.3, AL_D), (1.0, AL_DD))
    at_brushed(e, rng, cowl_end, wide=False)
    for zone, mark in (("Sa", False), ("Sb", True)):  # capot mobile : v 0 à z 21,75 (fente) .. v 3,5 à z 25,25
        s = AtZone(t, "cowl", zone)
        at_panel(s, rng, AL)
        s.band(0.0, 0.25, ANTH_D, 0.9)
        s.band(2.5, 3.0, ANTH, 0.95)                 # bague anthracite
        s.band(2.5, 2.75, ANTH_L, 0.4)
        if mark:
            s.box(0.25, 0.75, 1.75, 1.75, AL_W, 0.75)
            at_text(s, 0.5, 1.0, 1.0)
            at_text(s, 0.5, 1.5, 0.6, AT_RED_D, 0.8)
    for zone, slot in (("Aa", False), ("Ab", True)):  # carénage arrière : v 0 à z 25,25 .. v 4,92 au dos
        r = AtZone(t, "cowl", zone)
        at_brushed(r, rng, ((0.0, AL), (2.5, AL), (4.4, AL_D), (4.92, ANTH_L)))
        r.vline(0, shade(AL, 0.86), 1.0)
        r.band(0.0, 0.25, AL_DD, 0.7)
        if slot:                                     # purge : petite fente sombre, lèvre claire
            r.box(0.85, 1.75, 1.2, 2.5, ANTH_D, 0.9)
            r.box(0.85, 2.5, 1.2, 2.5, AL_W, 0.35)
    fa = AtZone(t, "cowl", "Aflank")
    at_brushed(fa, rng, ((0.0, AL_D),), wide=False)
    li_patina(t, rng, grime=2, scuffs=3, strength=0.6)
    at_flat_rows(e, cowl_end)                        # chants : gradins de couronnes fermées, unis par rayon
    return t


def tex_at_dark(name, n):
    """Pièces anthracite : grilles d'inverseur (aubes d'un texel, longeron), stator du fond (uni par rayon) ; au dos,
    cône de queue brossé, bride ronde (pourtour chanfreiné, dos à boulons, alésage) et moyeu bombé à anneau clair."""
    rng = rng_for(name)
    t = Tex(size=n)
    noise_fill(t, rng, ANTH, ANTH_D, ANTH_L, 0.08)
    c = AtZone(t, "dark", "casc")                    # v 0 à z 15,75 .. v 6 à z 21,75
    c.fill(lambda i, j: li_grain(rng, ANTH_DD if j % 2 == 0 else ANTH_L))
    c.vline(0, ANTH, 1.0)
    c.vline(c.i(0.97), ANTH, 0.9)
    c.band(0.0, 0.25, ANTH_D, 1.0)
    core = AtZone(t, "dark", "core")                 # face nord : v 0 au bord (r 6,6), v 5,1 au moyeu (r 1,5)
    stator = ((0.0, ANTH_DD), (0.4, ANTH_D), (2.5, ANTH_D), (5.1, ANTH_DD))
    at_brushed(core, rng, stator, wide=False)        # (tirage gardé : les autres zones ne changent pas)
    # Plus d'aube peinte par facette : les 24 secteurs du stator se recouvrent de moitié (couronne fermée), un trait en travers y
    # scintillerait ; la face est unie par rayon (fin de fonction).
    ta = AtZone(t, "dark", "tail")                   # cône de queue : v 0 au carénage (r 5,74), v 1,7 à la bride (r 4,6)
    at_brushed(ta, rng, ((0.0, ANTH_D), (0.3, ANTH_L), (1.1, ANTH), (1.6992, ANTH_D)), wide=False)
    ta.band(0.0, 0.15, ANTH_DD, 1.0)                 # joint avec le carénage arrière
    ta.band(1.2, 1.35, ANTH_L, 0.6)                  # filet clair avant la bride
    tf = AtZone(t, "dark", "tail_flank")
    tf.fill(lambda i, j: li_grain(rng, ANTH_D))
    rm = AtZone(t, "dark", "rim")                    # pourtour de la bride : v 0 à z 30,8 (dans le cône), v 1,2 au dos
    at_brushed(rm, rng, ((0.0, ANTH_D), (0.4, ANTH), (1.0, ANTH_L)), wide=False)
    rm.band(1.05, 1.2, CHR_L, 0.55)                  # chanfrein poli au bord du dos
    for zone, bolt in (("back", False), ("back_b", True)):   # dos de la bride : v 0 à l'alésage (r 2,5), v 2,15 au bord (r 4,65)
        bz = AtZone(t, "dark", zone)
        at_brushed(bz, rng, ((0.0, ANTH_DD), (0.25, ANTH_D), (1.6, ANTH), (2.15, ANTH_L)), wide=False)
        bz.band(1.95, 2.15, CHR_L, 0.45)             # chanfrein du bord
        bz.band(0.0, 0.2, INK, 0.7)                  # lèvre de l'alésage
        if bolt:                                     # un boulon sur quatre segments (six au tour)
            bz.box(0.5, 1.05, 0.5, 1.05, CHR_D, 1.0)
            bz.box(0.5, 1.05, 0.5, 1.05, CHR_L, 0.35)
    bo = AtZone(t, "dark", "bore")                   # alésage : paroi sombre unie
    bo.fill(lambda i, j: li_grain(rng, ANTH_DD))
    rf = AtZone(t, "dark", "ring_flank")
    rf.fill(lambda i, j: li_grain(rng, ANTH_D))
    hu = AtZone(t, "dark", "hub")                    # moyeu bombé : v 0 au bord (r 2,6), v 2,63 au centre
    at_brushed(hu, rng, ((0.0, ANTH_DD), (0.4, ANTH_D), (0.9, ANTH_L), (1.3, ANTH_D), (2.6306, ANTH_DD)), wide=False)
    for zone in ("hub_tip", "hub_flank"):
        hz = AtZone(t, "dark", zone)
        hz.fill(lambda i, j: li_grain(rng, ANTH_DD))
    li_patina(t, rng, grime=1, scuffs=2, strength=0.5)
    at_flat_rows(core, stator)                       # stator : gradin de couronne fermée, uni par rayon
    return t


def tex_at_fan(name, n):
    """Ventilateur (faces marquées tintindex 9) : cône graphite à reflet annulaire, pointe graphite unie, moyeu, pales en titane
    (bout clair, bord d'attaque clair, pied sombre)."""
    rng = rng_for(name)
    t = Tex(size=n)
    noise_fill(t, rng, TI, TI_D, TI_L, 0.05)
    sp = AtZone(t, "fan", "spiral")                  # dessus des douze facettes du cône : v 0 à la pointe, v 2,94 à la base
    # Graphite uni, reflet annulaire au milieu : une spirale peinte se lit en marches d'escalier sur des facettes aussi raides,
    # qui se chevauchent vers la pointe (essai écarté sur capture).
    at_brushed(sp, rng, ((0.0, ANTH_DD), (1.0, ANTH_D), (1.6, mix(ANTH_D, ANTH_L, 0.6)), (2.2, ANTH_D), (2.9364, ANTH_DD)),
               wide=False)
    sf = AtZone(t, "fan", "spn_flank")
    sf.fill(lambda i, j: li_grain(rng, ANTH_DD))
    tp = AtZone(t, "fan", "spn_tip")
    tp.fill(lambda i, j: li_grain(rng, ANTH_DD))
    hb = AtZone(t, "fan", "hub")                     # dessus du moyeu : v 0 à z 3 .. v 2 à z 5
    at_brushed(hb, rng, ((0.0, TI), (1.5, TI_D), (2.0, ANTH)))
    hb.band(1.75, 2.0, ANTH_D, 0.8)
    bl = AtZone(t, "fan", "blade")                   # face avant : u la corde, v 0 au bout (r 5,9), v 3,9 au pied (r 2)
    at_brushed(bl, rng, ((0.0, TI_W), (0.35, TI_L), (2.4, TI), (3.9, TI_D)), wide=False)
    bl.vline(0, WHITE, 0.3)                          # bord d'attaque
    bl.vline(bl.w - 1, TI_D, 0.5)
    bk = AtZone(t, "fan", "blade_back")
    at_brushed(bk, rng, ((0.0, TI_L), (0.35, TI), (3.9, ANTH_L)), wide=False)
    ed = AtZone(t, "fan", "blade_edge")
    ed.fill(lambda i, j: li_grain(rng, TI_L))
    bt = AtZone(t, "fan", "blade_tip")
    bt.fill(lambda i, j: li_grain(rng, TI_W))
    return t


def atmo_roles(n):
    """Rôles des deux atmosphériques ; {@code n} : côté des textures d'atlas (32 pour le petit, 64 pour le grand)."""
    return {"lip": lambda name: tex_at_lip(name, n), "cowl": lambda name: tex_at_cowl(name, n),
            "dark": lambda name: tex_at_dark(name, n), "fan": lambda name: tex_at_fan(name, n)}


# --------------------------------------------------------------------------------------
# Paliers
# --------------------------------------------------------------------------------------


# --------------------------------------------------------------------------------------
# Jeux de textures par bloc
# --------------------------------------------------------------------------------------
ION_PALETTE = (ION_W, ION_L, ION, ION_D)
H2_PALETTE = (H2_W, H2_L, H2, H2_D)
# Première passe du grand atmosphérique (maquette_large_atmospheric, archivée) : le petit agrandi deux fois, motifs × 2.
LARGE_ATMO_SCALE = 2


def texture_set(block):
    if block == "atmospheric_thruster":
        return atmo_roles(N)
    if block == "large_atmospheric_thruster":
        return atmo_roles(LARGE_ATMO_TEXELS)
    if block == "ion_thruster":
        return small_ion_roles()
    if block == "large_ion_thruster":
        return large_ion_roles()
    if block == "hydrogen_thruster":
        return {"nozzle_hot": tex_small_bell_exit, "nozzle": tex_small_bell_mid, "nozzle_col": tex_small_bell_col,
                "dark": tex_dark_plain, "engine": tex_engine_rings, "steel": tex_engine_steel, "copper": tex_copper_rings,
                "hazard": tex_hazard, "armor": tex_armor,
                "glow": lambda n: tex_glow_cell(n, H2_PALETTE, (0, 0), (8.0, 8.0), H2_THROAT_RADIUS)}
    if block == "large_hydrogen_thruster":
        roles = {"nozzle_hot": tex_large_bell_exit, "nozzle": tex_large_bell_mid, "nozzle_col": tex_large_bell_col, "pump": tex_pump,
                 "engine": tex_engine_rings, "steel": tex_engine_steel, "copper": tex_copper_rings, "hazard": tex_hazard,
                 "armor": tex_armor, "dark": tex_dark_plain}
        for cy in range(3):
            for cx in (1, 2):
                roles["glow_%d%d" % (cx, cy)] = (lambda c: (lambda n: tex_glow_cell(n, H2_PALETTE, c, LARGE_H2_CENTRE,
                                                                                    LARGE_H2_THROAT_RADIUS)))((cx, cy))
        return roles
    raise SystemExit("bloc inconnu : " + block)


def write_textures(block):
    count, sizes = write_set(block, texture_set(block))
    print("%s : %d textures écrites (%s texels de côté)" % (block, count, " et ".join(str(n) for n in sorted(sizes))))


# --------------------------------------------------------------------------------------
# Maquettes
# --------------------------------------------------------------------------------------
DIRS = ("north", "south", "east", "west", "up", "down")


def el(name, frm, to, tex, skip=(), over=None, **extra):
    """Élément : toutes les faces en uv projetées sur {@code tex}, sauf {@code skip} ; {@code over} : faces particulières."""
    faces = {}
    for d in DIRS:
        if d in skip:
            continue
        faces[d] = {"texture": tex, "uv": "proj"}
    for d, spec in (over or {}).items():
        faces[d] = spec
    e = {"name": name, "from": [round(v, 3) for v in frm], "to": [round(v, 3) for v in to]}
    e.update(extra)
    e["faces"] = faces
    return e


ROTOR_TINT = 9


def rotor(e):
    """Hélice (moyeu et pales) : toutes les faces portent "tintindex": ROTOR_TINT (effets de poussée : retirées du maillage du
    vaisseau et tournées à part autour de l'axe de l'hélice ; fixes dans le monde)."""
    for f in e["faces"].values():
        f["tintindex"] = ROTOR_TINT
    return e


def face(tex, uv, rot=None):
    f = {"texture": tex, "uv": uv}
    if rot:
        f["rotation"] = rot
    return f


def octagon(name, x0, y0, x1, y1, z0, z1, tex, step=1.5, skip=(), stagger=True, ends=("north", "south"), **extra):
    """Prisme octogonal en gradins (trois boîtes croisées, comme le carénage de la fiche 07) dans le rectangle [x0, x1] × [y0, y1] :
    pans coupés de {@code step} (deux marches)."""
    s2 = step * 2
    # Faces d'extrémité visibles : B et C en retrait de 0,05 et 0,1 px derrière A (aucune face coplanaire superposée, aucun
    # z-fighting) ; extrémités couvertes (stagger faux) : faces d'extrémité retirées.
    if not stagger:
        ends = ()
    skip = tuple(skip) + tuple(d for d in ("north", "south") if d not in ends)
    d1, d2 = (0.05, 0.1) if stagger else (0.0, 0.0)
    f1, f2 = (d1 if "north" in ends else 0.0), (d2 if "north" in ends else 0.0)
    b1, b2 = (d1 if "south" in ends else 0.0), (d2 if "south" in ends else 0.0)
    return [
        el(name + " A", (x0, y0 + s2, z0), (x1, y1 - s2, z1), tex, skip, **extra),
        el(name + " B", (x0 + s2, y0, z0 + f1), (x1 - s2, y1, z1 - b1), tex, skip, **extra),
        el(name + " C", (x0 + step, y0 + step, z0 + f2), (x1 - step, y1 - step, z1 - b2), tex, skip, **extra),
    ]


def ring(name, cx, cy, ro, ri, z0, z1, tex, inner_tex=None, cut=None, inner_cut=None):
    """Anneau octogonal : quatre barres (pans coupés de {@code cut} à l'extérieur, en deux marches), demi-largeur extérieure ro,
    ouverture de demi-largeur ri aux coins abattus de {@code inner_cut} (faces de l'ouverture sur {@code inner_tex})."""
    inner_tex = inner_tex or tex
    c = cut if cut is not None else round((ro - ri) * 0.9, 2)
    e = ro - c
    ic = inner_cut if inner_cut is not None else (round(ri * 0.35 * 2) / 2.0 if ro - ri >= 1.5 else 0.0)
    parts = [
        el(name + ", bas", (cx - e, cy - ro, z0), (cx + e, cy - ri, z1), tex, over={"up": face(inner_tex, "proj")}),
        el(name + ", haut", (cx - e, cy + ri, z0), (cx + e, cy + ro, z1), tex, over={"down": face(inner_tex, "proj")}),
        el(name + ", ouest", (cx - ro, cy - ri, z0), (cx - ri, cy + ri, z1), tex, over={"east": face(inner_tex, "proj")}),
        el(name + ", est", (cx + ri, cy - ri, z0), (cx + ro, cy + ri, z1), tex, over={"west": face(inner_tex, "proj")}),
    ]
    h = c / 2.0
    for sx in (-1, 1):
        for sy in (-1, 1):
            # Pan coupé : demi-marche entre le bout de la barre horizontale et la barre verticale (elles ne se chevauchent pas).
            xa, xb = sorted((cx + sx * e, cx + sx * (ro - h)))
            ya, yb = sorted((cy + sy * (ro - h), cy + sy * ri))
            parts.append(el(name + ", pan %+d%+d" % (sx, sy), (xa, ya, z0), (xb, yb, z1), tex))
            if ic > 0:
                xa, xb = sorted((cx + sx * ri, cx + sx * (ri - ic)))
                ya, yb = sorted((cy + sy * ri, cy + sy * (ri - ic)))
                parts.append(el(name + ", coin intérieur %+d%+d" % (sx, sy), (xa, ya, z0), (xb, yb, z1), inner_tex))
    return parts


def disc_columns(name, cx, cy, radius, x_step, z0, z1, tex, emissive=None, skip=()):
    """Disque en colonnes verticales de {@code x_step} (marches), pour les grandes surfaces rondes à cheval sur des joints."""
    parts = []
    x = cx - radius
    while x < cx + radius - 1e-6:
        xb = min(x + x_step, cx + radius)
        xc = (x + xb) / 2.0
        h = math.sqrt(max(0.0, radius * radius - (xc - cx) ** 2))
        h = round(h * 2) / 2.0
        if h > 0.25:
            extra = {"light_emission": emissive, "shade": False} if emissive else {}
            parts.append(el("%s, colonne %.1f" % (name, x), (x, cy - h, z0), (xb, cy + h, z1), tex, skip, **extra))
        x = xb
    return parts


def annulus_columns(name, cx, cy, ro, ri, x_step, z0, z1, tex, inner_tex=None, ymin=None, ymax=None):
    """Couronne en colonnes (marches) : pour chaque colonne, segment haut et bas entre les cercles ri et ro (ou un seul segment
    hors du cercle intérieur)."""
    inner_tex = inner_tex or tex
    parts = []
    x = cx - ro
    while x < cx + ro - 1e-6:
        xb = min(x + x_step, cx + ro)
        xc = (x + xb) / 2.0
        ho = round(math.sqrt(max(0.0, ro * ro - (xc - cx) ** 2)) * 2) / 2.0
        hi = round(math.sqrt(max(0.0, ri * ri - (xc - cx) ** 2)) * 2) / 2.0
        top = cy + ho if ymax is None else ymax
        bottom = cy - ho if ymin is None else ymin
        if hi <= 0.25:
            parts.append(el("%s, colonne %.1f" % (name, x), (x, bottom, z0), (xb, top, z1), tex))
        else:
            parts.append(el("%s, colonne %.1f haut" % (name, x), (x, cy + hi, z0), (xb, top, z1), tex, over={"down": face(inner_tex, "proj")}))
            parts.append(el("%s, colonne %.1f bas" % (name, x), (x, bottom, z0), (xb, cy - hi, z1), tex, over={"up": face(inner_tex, "proj")}))
        x = xb
    return parts


def atmospheric_elements():
    """Éléments du petit propulseur atmosphérique (1×1×2), sans l'hélice : voir {@link atmospheric_rotor}."""
    S, M, D, C, R, V, X, G, U = "#shell", "#rim", "#dark", "#copper", "#red", "#vent", "#detail", "#grille", "#duct"
    e = []
    # Corps octogonal (Ø 13) de z 4 à 27.
    e += octagon("corps", 1.5, 1.5, 14.5, 14.5, 4, 27, S, ends=("south",))
    # Entrée : bague fine de métal sombre patiné (épaisseur 1,25, ouverture Ø 11,5), fond du conduit, grille de barres.
    e += ring("bague d'entrée", 8, 8, 7.0, DUCT_RADIUS, 0, 4, M, cut=1.5)
    e.append(el("fond du conduit", (8 - DUCT_RADIUS, 8 - DUCT_RADIUS, 3.5), (8 + DUCT_RADIUS, 8 + DUCT_RADIUS, 4), D,
                skip=("east", "west", "up", "down"), over={"north": face(U, "proj")}))
    for y in (4.0, 5.75, 7.5, 9.25, 11.0):
        half = math.sqrt(max(0.0, 5.6 ** 2 - (y + 0.375 - 8) ** 2))
        e.append(el("grille, barre y %.2f" % y, (8 - half, y, 0.75), (8 + half, y + 0.75, 1.5), M))
    # Bande centrale : arceau cuivre (Ø 14,5) en z 12..14 ; conduite qui court sur le flanc est et s'enroule sous le corps.
    e += ring("arceau", 8, 8, 7.75, 6.5, 12, 14, C, cut=1.5)
    e.append(el("conduite, flanc", (14.5, 10, 14), (15.5, 11, 22), C))
    e.append(el("conduite, coude", (14.5, 0.5, 22), (15.5, 11, 23), C))
    e.append(el("conduite, dessous", (3.5, 0.5, 22), (14.5, 1.5, 23), C))
    e.append(el("conduite, remontée", (2.5, 0.5, 22), (3.5, 5, 23), C))
    # Dessus : bloc de soupapes (pile cuivre et bloc rouge), grille sombre, grille ambre.
    e.append(el("soupapes, pile cuivre", (5, 14.5, 6), (11, 16, 9), C, skip=("down",)))
    e.append(el("soupapes, bloc rouge", (5, 14.5, 9), (11, 16, 10.5), R, skip=("down",)))
    e.append(el("grille sombre", (5, 14.5, 16.5), (11, 15.5, 21.5), D, skip=("down",), over={"up": face(G, [0, 0, 6, 5])}))
    e.append(el("grille ambre", (6, 14.5, 22), (10, 15.5, 25), D, skip=("down",), over={"up": face(X, [4, 0, 8, 3])}))
    # Flancs : prises carrées.
    for side, x0, x1 in (("est", 14.5, 16), ("ouest", 0, 1.5)):
        d = "east" if side == "est" else "west"
        e.append(el("prise %s, arrière" % side, (x0, 5, 17), (x1, 9, 21), D, over={d: face(X, [0, 0, 4, 4])}))
    e.append(el("prise ouest, avant", (0, 5, 7), (1.5, 9, 11), D, over={"west": face(X, [0, 0, 4, 4])}))
    # Fentes incandescentes sur les deux flancs (seconde passe : la lueur passe par les côtés, le dos est la face de montage) :
    # plaque émissive en retrait dans un cadre en saillie.
    for side, sign, xb in (("est", 1, 14.5), ("ouest", -1, 1.5)):
        xo = xb + sign * 0.75
        xg = xb + sign * 0.4
        lo, hi = sorted((xb, xo))
        glo, ghi = sorted((xb, xg))
        d = "east" if sign > 0 else "west"
        others = tuple(f for f in DIRS if f != d)
        e.append(el("fentes %s, lueur" % side, (glo, 6, 23.75), (ghi, 10, 26.25), V, skip=others, light_emission=VENT_EMISSION,
                    shade=False))
        e.append(el("fentes %s, cadre haut" % side, (lo, 10, 23.25), (hi, 10.5, 26.75), M))
        e.append(el("fentes %s, cadre bas" % side, (lo, 5.5, 23.25), (hi, 6, 26.75), M))
        e.append(el("fentes %s, cadre avant" % side, (lo, 6, 23.25), (hi, 10, 23.75), M))
        e.append(el("fentes %s, cadre arrière" % side, (lo, 6, 26.25), (hi, 10, 26.75), M))
    # Arrière (montage) : gradins Ø 11, Ø 10 et culot Ø 9, sombres.
    e += octagon("tuyère, gradin 1", 2.5, 2.5, 13.5, 13.5, 27, 29, D, step=1.25)
    e += octagon("tuyère, gradin 2", 3, 3, 13, 13, 29, 30, D, step=1.25)
    e += octagon("tuyère, culot", 3.5, 3.5, 12.5, 12.5, 30, 32, D, step=1.0)
    return e


def atmospheric_rotor(cx, cy, hub, blade_in, blade_out, blade_half, z_hub, z_blade, z_cap, s=1):
    """Hélice à six pales (moyeu carré, chapeau cuivre, pales tournées autour de l'axe (cx, cy) de 15° + 60° × k), marquée
    ROTOR_TINT. Pales le long de +y avant rotation, de {@code blade_in} à {@code blade_out} de l'axe, demi-largeur {@code blade_half}."""
    S, C = "#shell", "#copper"
    e = [rotor(el("moyeu", (cx - hub, cy - hub, z_hub[0]), (cx + hub, cy + hub, z_hub[1]), S, skip=("south",))),
         rotor(el("moyeu, chapeau", (cx - 0.6 * s, cy - 0.6 * s, z_cap[0]), (cx + 0.6 * s, cy + 0.6 * s, z_cap[1]), C, skip=("south",)))]
    zc = (z_blade[0] + z_blade[1]) / 2.0
    w, ln, th = 2 * blade_half, blade_out - blade_in, z_blade[1] - z_blade[0]
    uv = {"north": [2, 2, 2 + w, 2 + ln], "south": [2, 2, 2 + w, 2 + ln], "east": [6, 2, 6 + th, 2 + ln], "west": [6, 2, 6 + th, 2 + ln],
          "up": [2, 14, 2 + w, 14 + th], "down": [2, 14, 2 + w, 14 + th]}
    for k in range(6):
        e.append(rotor(el("pale %d" % k, (cx - blade_half, cy + blade_in, z_blade[0]), (cx + blade_half, cy + blade_out, z_blade[1]), S,
                          over={d: face(S, [round(v, 3) for v in uv[d]]) for d in DIRS},
                          rotation={"origin": [cx, cy, zc], "axis": "z", "angle": 15.0 + 60.0 * k})))
    return e


def maquette_atmospheric():
    e = atmospheric_elements()
    # Hélice (ancre : axe (8, 8), rayon 5,4) : six pales de 1,2 px, moyeu ; marquées ROTOR_TINT.
    e += atmospheric_rotor(8.0, 8.0, 1.25, 1.25, 5.3, 0.6, (2, 3.5), (2.5, 3.1), (1.5, 2))
    return {"block": "atmospheric_thruster", "size": [1, 1, 2], "particle": "shell", "elements": e,
            "__comment": "Petit propulseur atmosphérique (fiche 07a, image docs/models/inspiration/propulseurs_atmospheriques.jpg) : "
                         "1×1×2, avant au nord (ventilateur, sortie de la poussée), culot au sud (montage), lueur par des fentes "
                         "latérales. Écrite par tools/thruster_art.py."}


def scaled(elements, s):
    """Éléments agrandis {@code s} fois autour de l'origine : bornes, origine de rotation et uv explicites (les zones des atlas du petit
    tiennent dans 0..8 : agrandies, elles restent dans 0..16, dessinées en × s par le générateur) ; uv projetées inchangées."""
    out = []
    for e in elements:
        n = json.loads(json.dumps(e))
        n["from"] = [round(v * s, 3) for v in e["from"]]
        n["to"] = [round(v * s, 3) for v in e["to"]]
        if "rotation" in n:
            n["rotation"]["origin"] = [round(v * s, 3) for v in n["rotation"]["origin"]]
        for f in n["faces"].values():
            if f["uv"] != "proj":
                f["uv"] = [round(v * s, 3) for v in f["uv"]]
        out.append(n)
    return out


def maquette_large_atmospheric():
    """Le petit agrandi deux fois (2×2×4), à trois écarts : fond du conduit en quatre panneaux (une texture par case), hélice
    retracée (une pale tournée ne peut pas franchir un joint : pales de 2 px partant à 4,1 px de l'axe, cachées dans un moyeu de
    8 px, même nombre et mêmes angles que le petit), tout le reste par mise à l'échelle."""
    s = LARGE_ATMO_SCALE
    base = [e for e in atmospheric_elements() if e["name"] != "fond du conduit"]
    e = scaled(base, s)
    r = DUCT_RADIUS * s
    for cy in range(2):
        for cx in range(2):
            xa, xb = (16 - r, 16) if cx == 0 else (16, 16 + r)
            ya, yb = (16 - r, 16) if cy == 0 else (16, 16 + r)
            e.append(el("fond du conduit, case %d%d" % (cx, cy), (xa, ya, 7), (xb, yb, 8), "#dark",
                        skip=("east", "west", "up", "down"), over={"north": face("#duct_%d%d" % (cx, cy), "proj")}))
    # Hélice (ancre : axe (16, 16), rayon 10,7).
    e += atmospheric_rotor(16.0, 16.0, 4.0, 4.1, 10.6, 1.0, (4, 7), (5, 6.2), (3, 4), s=s)
    return {"block": "large_atmospheric_thruster", "size": [2, 2, 4], "particle": "shell", "elements": e,
            "__comment": "Grand propulseur atmosphérique (fiche 07b) : le petit agrandi deux fois, 2×2×4 (largeur × hauteur × "
                         "profondeur), ventilateur au nord (sortie de la poussée), culot au sud (montage). Écrite par tools/thruster_art.py."}


def maquette_ion():
    S, D, C, G, X = "#shell", "#dark", "#copper", "#glow", "#detail"
    e = []
    # Corps octogonal riveté (Ø 14) de z 5 à 30.
    e += octagon("corps", 1, 1, 15, 15, 5, 30, S, ends=("south",))
    # Tuyère ronde : bague sombre (Ø 15, ouverture Ø 11), bague cuivre, fond bleu lumineux (lueur radiale), voyant ambre.
    e += ring("tuyère", 8, 8, 7.5, ION_MOUTH_RADIUS, 0, 3.5, D)
    e += ring("bague cuivre", 8, 8, 7.75, ION_MOUTH_RADIUS, 3.5, 5, C, cut=1.4)
    e.append(el("fond lumineux", (8 - ION_MOUTH_RADIUS, 8 - ION_MOUTH_RADIUS, 3), (8 + ION_MOUTH_RADIUS, 8 + ION_MOUTH_RADIUS, 3.5), G,
                skip=("south", "east", "west", "up", "down"), light_emission=MOUTH_EMISSION, shade=False))
    e.append(el("voyant", (10, 15.5, 1), (11.5, 16, 2.5), D, over={"up": face(X, [10, 4, 11.5, 5.5]), "north": face(X, [10, 4, 11.5, 4.5])}))
    # Deux arceaux cuivre (cadres qui enserrent le corps) en z 8..10,5 et 21..23,5.
    for z0 in (8, 21):
        z1 = z0 + 2.5
        e.append(el("arceau z %d, dessus" % z0, (3, 15, z0), (13, 16, z1), C))
        e.append(el("arceau z %d, coin ouest" % z0, (1, 13.5, z0), (3, 16, z1), C))
        e.append(el("arceau z %d, coin est" % z0, (13, 13.5, z0), (15, 16, z1), C))
        e.append(el("arceau z %d, montant ouest" % z0, (0, 3, z0), (1, 13.5, z1), C))
        e.append(el("arceau z %d, montant est" % z0, (15, 3, z0), (16, 13.5, z1), C))
        e.append(el("arceau z %d, patin ouest" % z0, (0, 0, z0), (3, 1.5, z1), C))
        e.append(el("arceau z %d, patin est" % z0, (13, 0, z0), (16, 1.5, z1), C))
    # Grilles de maille sur le dessus, câbles cuivre sur le flanc est, prises carrées latérales.
    e.append(el("maille avant", (5, 15, 11.5), (11, 15.5, 18.5), D, skip=("down",), over={"up": face(X, [0, 0, 6, 7])}))
    e.append(el("maille arrière", (5, 15, 24), (11, 15.5, 29.5), D, skip=("down",), over={"up": face(X, [0, 0, 6, 5.5])}))
    e.append(el("câble 1", (15, 9, 11), (15.75, 9.75, 16.25), C))
    e.append(el("câble 2", (15, 9, 16.25), (15.75, 12, 17), C))
    e.append(el("câble 3", (15, 11.25, 17), (15.75, 12, 21), C))
    e.append(el("câble 4", (15, 6, 12), (15.75, 6.75, 20.5), C))
    for side, x0, x1 in (("est", 15, 16), ("ouest", 0, 1)):
        d = "east" if side == "est" else "west"
        e.append(el("prise %s" % side, (x0, 5, 25), (x1, 9, 29), D, over={d: face(X, [6, 0, 10, 4])}))
    # Dos : bride octogonale (Ø 15).
    e += octagon("bride", 0.5, 0.5, 15.5, 15.5, 30, 32, D, step=1.5)
    return {"block": "ion_thruster", "size": [1, 1, 2], "particle": "shell", "elements": e,
            "__comment": "Petit propulseur ionique (fiche 08, image docs/models/inspiration/propulseurs_ioniques.jpg) : 1×1×2, tuyère "
                         "ronde au nord (sortie de la poussée, fond lumineux), bride au sud (montage). Écrite par tools/thruster_art.py."}


def maquette_large_ion():
    S, D, C, H, X = "#shell", "#dark", "#copper", "#hazard", "#detail"
    e = []
    # Carter riveté chanfreiné (z 10..64).
    e.append(el("carter, large", (2, 6, 10), (46, 26, 64), S))
    e.append(el("carter, haut", (4, 4, 10.05), (44, 28, 63.95), S))
    # Grande tuyère ronde (seconde passe : rayon 14,5, colonnes de 1 px), bague cuivre (rayon 15,5), fond lumineux radial (émissif),
    # un panneau par colonne et par case (texture de la case : lueur centrée sur la bouche).
    cx, cy = LARGE_ION_CENTRE
    rm = LARGE_ION_MOUTH_RADIUS
    e += annulus_columns("tuyère", cx, cy, 14.5, rm, 1.0, 0, 8, D)
    e += annulus_columns("bague cuivre", cx, cy, 15.5, 14.0, 1.0, 8, 10, C)
    # Fond lumineux : panneaux en colonnes de 2 px (coupées au plan y = cy et aux joints), plus hauts que l'ouverture ronde et plus
    # courts que le bord extérieur de la tuyère (14 px) : leurs bords passent dans l'épaisseur des parois (z 0..8), qui les découpent
    # en disque ; une texture par case (lueur centrée sur la bouche).
    x = cx - rm
    while x < cx + rm - 1e-6:
        xb = x + 2.0
        far = max(abs(x - cx), abs(xb - cx))
        h = math.floor(math.sqrt(max(0.0, 14.0 ** 2 - far ** 2)) * 2) / 2.0
        cell_x = int(x // 16)
        for cyc, (ya, yb) in enumerate(((cy - h, cy), (cy, cy + h))):
            e.append(el("fond lumineux, colonne %.0f %s" % (x, "bas" if cyc == 0 else "haut"), (x, ya, 5.5), (xb, yb, 6), D,
                        skip=("south", "east", "west", "up", "down"), over={"north": face("#glow_%d%d" % (cell_x, cyc), "proj")},
                        light_emission=MOUTH_EMISSION, shade=False))
        x = xb
    e.append(el("fond de la tuyère", (cx - rm + 0.05, cy - rm + 0.05, 6), (cx + rm - 0.05, cy + rm - 0.05, 9.95), D))
    # Arceaux cuivre massifs (z 20..24 et 46..50) : dessus, coins, montants, patins.
    for z0 in (20, 46):
        z1 = z0 + 4
        e.append(el("arceau z %d, dessus" % z0, (6, 28, z0), (42, 32, z1), C))
        e.append(el("arceau z %d, coin ouest" % z0, (1, 25, z0), (6, 32, z1), C))
        e.append(el("arceau z %d, coin est" % z0, (42, 25, z0), (47, 32, z1), C))
        e.append(el("arceau z %d, montant ouest" % z0, (0, 3, z0), (2, 25, z1), C))
        e.append(el("arceau z %d, montant est" % z0, (46, 3, z0), (48, 25, z1), C))
        e.append(el("arceau z %d, patin ouest" % z0, (0, 0, z0), (6, 3, z1), C))
        e.append(el("arceau z %d, patin est" % z0, (42, 0, z0), (48, 3, z1), C))
    # Radiateurs à ailettes cuivre sur le dessus, entre les arceaux.
    x = 9.0
    while x < 39.5:
        e.append(el("ailette x %.1f" % x, (x, 28, 26), (x + 0.75, 31, 44), C, skip=("down",)))
        x += 2.0
    e.append(el("radiateur, socle", (8, 28, 25.5), (40, 28.5, 44.5), D, skip=("down",)))
    # Faisceaux de câbles noirs sur le dessus.
    for x0 in (42.25, 43.5):
        e.append(el("câble x %.2f" % x0, (x0, 28, 12), (x0 + 1, 29, 60), D))
    # Flanc est : échelle, bandes de danger, grille, prises carrées.
    e.append(el("échelle, montant 1", (46, 8, 29), (47, 27, 30), D))
    e.append(el("échelle, montant 2", (46, 8, 35), (47, 27, 36), D))
    for y in range(10, 26, 4):
        e.append(el("échelle, barreau y %d" % y, (46, y, 30), (46.75, y + 0.75, 35), D))
    e.append(el("bande de danger est", (45.95, 6.1, 11), (46.5, 7.6, 63), H))
    e.append(el("bande de danger ouest", (1.5, 6.1, 11), (2.05, 7.6, 63), H))
    e.append(el("grille de flanc", (46, 9, 52), (46.5, 17, 60), D, over={"east": face(X, [0, 8, 8, 16])}))
    e.append(el("prise est", (46, 18, 13), (48, 24, 19), D, over={"east": face(X, [10, 0, 16, 6])}))
    e.append(el("prise ouest", (0, 18, 13), (2, 24, 19), D, over={"west": face(X, [10, 0, 16, 6])}))
    e.append(el("grille du dessus", (12, 28, 50.5), (22, 28.5, 58.5), D, skip=("down",), over={"up": face(X, [0, 0, 10, 8])}))
    # Pieds à prises carrées aux coins.
    for x0 in (5, 37):
        for z0 in (12, 56):
            e.append(el("pied x %d z %d" % (x0, z0), (x0, 0, z0), (x0 + 6, 4, z0 + 6), D))
    return {"block": "large_ion_thruster", "size": [3, 2, 4], "particle": "shell", "elements": e,
            "__comment": "Gros propulseur ionique (fiche 08b, image docs/models/inspiration/propulseurs_ioniques.jpg) : 3×2×4 "
                         "(largeur × hauteur × profondeur), grande tuyère au nord (sortie de la poussée), dos du carter au sud (montage). "
                         "Écrite par tools/thruster_art.py."}


# Les six propulseurs sont modélisés dans Blockbench (tools/maquettes/blockbench/) : les premières passes des maquettes
# (maquette_atmospheric, maquette_large_atmospheric, maquette_ion, maquette_large_ion) sont gardées pour mémoire, plus appelées ;
# elles ne doivent pas écraser les exports Blockbench.
MAQUETTE_FNS = {}
TEXTURE_BLOCKS = ("atmospheric_thruster", "large_atmospheric_thruster", "ion_thruster", "large_ion_thruster", "hydrogen_thruster",
                  "large_hydrogen_thruster")


def compact(m):
    return re.sub(r"\s+", " ", m.group(0)).replace("[ ", "[").replace(" ]", "]").replace("{ ", "{").replace(" }", "}")


def write_maquette(block):
    m = MAQUETTE_FNS[block]()
    ordered = {"__comment": m.pop("__comment"), "block": m["block"], "size": m["size"], "particle": m["particle"], "elements": m["elements"]}
    text = json.dumps(ordered, ensure_ascii=False, indent="\t")
    text = re.sub(r'"(north|south|east|west|up|down)": \{[^{}]*\}', compact, text)
    text = re.sub(r'"(from|to|origin)": \[[^\[\]]*\]', compact, text)
    with open(os.path.join(MAQUETTES, block + ".json"), "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text + "\n")
    print("%s : maquette de %d éléments" % (block, len(ordered["elements"])))


def main(argv):
    if not argv or argv[0] not in ("maquettes", "textures"):
        raise SystemExit(__doc__)
    blocks = argv[1:] or list(MAQUETTE_FNS if argv[0] == "maquettes" else TEXTURE_BLOCKS)
    for block in blocks:
        if argv[0] == "maquettes":
            if block not in MAQUETTE_FNS:
                raise SystemExit("%s : maquette tirée de Blockbench (tools/maquettes/blockbench/%s.bbmodel), pas de ce script" % (block, block))
            write_maquette(block)
        else:
            write_textures(block)


if __name__ == "__main__":
    main(sys.argv[1:])
