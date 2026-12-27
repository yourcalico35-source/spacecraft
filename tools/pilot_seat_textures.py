#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures des sièges ouverts du mod « SpaceCraft » (modid spacecraft) : siège de pilotage (pilot_seat) et siège passager
(passenger_seat : même socle, même structure et même dossier ; cuir bleu et accoudoirs nus à lui).

ANCIENS SIÈGES : redessinés le 2026-12-24 (tools/maquettes/<siège>.json, peintres pilot_seat et passenger_seat de tools/art_pilotage.py),
ils n'utilisent plus ces textures, gardées dans le mod ; leurs gabarits écrits à la main sont conservés dans tools/maquettes/anciens_sieges,
pour ce script et ses tests.

Ce script ne redéfinit ni la palette ni les primitives : il importe tools/gen_textures.py par son chemin
(variable d'environnement SPACECRAFT_TOOLS, sinon le dossier de ce script) et en réutilise les couleurs (INK, STEEL_*,
AMBER_*, COPPER_*, LED_*), les fonctions (panel, bevel, bolt, rivet, hazard, vent, wear, rng_for...) et la fabrique des
paliers (construction_frame, stage_partial, stage_damaged), comme tools/wheel_textures.py. Seules cinq nuances de « cuir
sombre » sont dérivées par mix() de la rampe d'acier et du cuivre (règle du mod).

Le siège n'est pas un cube : son modèle (gabarit écrit à la main models/block/template_pilot_seat.json, emplacements #base,
#frame, #back, #seat, #controls ; ModModelProvider en dérive les paliers) est fait de boîtes. Celui du siège passager
(template_passenger_seat.json) est le même sans consoles ni manches, dessus d'accoudoir en #arms. Chaque texture est donc un
ATLAS 16x16 : un rectangle par face de pièce, à densité 1:1 (1 texel = 1 px de modèle, jamais étiré). La table REGIONS
ci-dessous est la seule source de vérité : le dessin s'y réfère par nom, la planche les encadre en magenta, et le script
vérifie que chaque « uv » du gabarit tombe dans une zone et a la taille de la face qu'il habille.

Intégration (siège de pilotage, 2026-10-30) : générateur SÉPARÉ de tools/gen_textures.py (atlas propres à un modèle de
boîtes). Les 21 PNG sont versionnés ; ils ne sont régénérés que par ce script, et gen_textures.py ne les touche ni ne les
efface. Direction artistique : silhouette, palette et atlas décrits plus bas (REGIONS) et dans docs/CONTENT.md.

Usage    : python tools/pilot_seat_textures.py [DOSSIER_SORTIE] [--model GABARIT.json] [--preview-dir DOSSIER]
           sans argument : écrit les PNG dans src/main/resources/assets/spacecraft/textures/block/, contrôle le gabarit
           du dépôt et écrit les planches dans docs/ (depuis n'importe quel dossier de travail). `python -I` convient aussi.
Sorties  : DOSSIER_SORTIE/pilot_seat_{base,frame,back,cushion,controls}.png et passenger_seat_{cushion,arms}.png, leurs
           variantes _partial et _damaged (21 PNG 16x16) ; DOSSIER_PLANCHES/<siège>_textures_preview.png (planche x8 sur
           fond gris) et, si le gabarit est lisible, <siège>_model_preview.png (six vues orthographiques du modèle assemblé).
Dépend.  : Python 3.12, Pillow ; tools/multicell_models.py (lecture des rotations d'élément, mono-axe ou d'Euler), dans le
           même dossier que gen_textures.py. Aucun fichier d'octets compilés écrit dans le dépôt (sys.dont_write_bytecode).
Tests    : python -I tools/test_pilot_seat_textures.py
"""
import argparse
import json
import math
import os
import sys

sys.dont_write_bytecode = True      # importer gen_textures ne doit rien écrire dans le dépôt
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TOOLS_DIR = os.environ.get("SPACECRAFT_TOOLS", HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft")
DEFAULT_OUT = os.path.join(ASSETS, "textures", "block")
ANCIENS = os.path.join(ROOT, "tools", "maquettes", "anciens_sieges")
DEFAULT_MODEL = os.path.join(ANCIENS, "template_pilot_seat.json")
PASSENGER_MODEL = os.path.join(ANCIENS, "template_passenger_seat.json")
DEFAULT_PREVIEW_DIR = os.path.join(ROOT, "docs")
if not os.path.isfile(os.path.join(TOOLS_DIR, "gen_textures.py")):
    raise SystemExit("gen_textures.py introuvable dans " + TOOLS_DIR + " (definir la variable SPACECRAFT_TOOLS)")
sys.path.append(TOOLS_DIR)          # append (pas insert) : rien ne peut masquer un module standard

import gen_textures as gt  # noqa: E402
import multicell_models as mm  # noqa: E402  (rotations d'élément : même lecture que les gabarits à empreinte)
from PIL import Image, ImageDraw, ImageFont  # noqa: E402

# --------------------------------------------------------------------------------------
# Palette : celle de gen_textures.py, plus cinq nuances de cuir dérivées par mix()
# --------------------------------------------------------------------------------------
INK = gt.INK
STEEL_0, STEEL_1, STEEL_2, STEEL_3 = gt.STEEL_0, gt.STEEL_1, gt.STEEL_2, gt.STEEL_3
STEEL_4, STEEL_5, STEEL_6 = gt.STEEL_4, gt.STEEL_5, gt.STEEL_6
AMBER_D, AMBER, AMBER_L = gt.AMBER_D, gt.AMBER, gt.AMBER_L
COPPER_D, COPPER = gt.COPPER_D, gt.COPPER
LED_GREEN, LED_AMBER = gt.LED_GREEN, gt.LED_AMBER

# Cuir sombre à reflet chaud : l'acier du mod (froid) tiré vers le cuivre. Du plus sombre au plus clair.
CUSH_DD = gt.mix(INK, COPPER_D, 0.15)        # 29, 22, 25   coutures, contour, fond de pli
CUSH_D = gt.mix(STEEL_0, COPPER_D, 0.20)     # 49, 40, 43   ombre du matelassage
CUSH = gt.mix(STEEL_1, COPPER_D, 0.30)       # 69, 56, 57   ton de base du coussin
CUSH_L = gt.mix(STEEL_2, COPPER_D, 0.30)     # 86, 74, 76   lumière haut-gauche
CUSH_LL = gt.mix(STEEL_3, COPPER, 0.25)      # 124, 110, 107  éclat sur le bombé
SCR_BG = gt.mix(INK, AMBER_D, 0.35)          # 63, 43, 23   fond du petit écran ambre

# Cuirs des coussins : coutures, ombre, base, lumière, éclat, fil. Celui du siège passager reprend les bleus de la cabine passager
# (tools/block_art.py, PS_BLUE_*).
LEATHER = (CUSH_DD, CUSH_D, CUSH, CUSH_L, CUSH_LL, COPPER_D)
BLUE_LEATHER = tuple(rgb + (255,) for rgb in (
    (18, 36, 56), (30, 62, 96), (46, 96, 144), (68, 122, 172), (134, 182, 224), (92, 152, 204)))

BASE = "pilot_seat_base"
FRAME = "pilot_seat_frame"
BACK = "pilot_seat_back"
CUSHION = "pilot_seat_cushion"
CONTROLS = "pilot_seat_controls"
PASSENGER_CUSHION = "passenger_seat_cushion"
PASSENGER_ARMS = "passenger_seat_arms"

# --------------------------------------------------------------------------------------
# Atlas : (u0, v0, u1, v1) en pixels de texture, fin EXCLUE = les nombres des "uv" du JSON.
# --------------------------------------------------------------------------------------
REGIONS = {
    BASE: {                                   # socle : plateau + chant (les 4 flancs partagent le chant)
        "top": (0, 0, 14, 14), "edge": (0, 14, 14, 16),
    },
    FRAME: {                                  # structure : fût, mât, accoudoirs, montants, flancs de console
        "riser": (0, 0, 8, 2), "tray": (0, 2, 8, 3), "mount": (0, 3, 4, 4), "mount_side": (4, 3, 5, 4),
        "arm_side": (0, 4, 11, 7), "post_side": (0, 7, 4, 12), "post_end": (4, 7, 7, 12),
        "mast_side": (7, 7, 9, 13), "arm_end": (11, 7, 14, 10), "mast_back": (12, 0, 16, 6),
    },
    BACK: {                                   # dossier : coque (face = dos, recadrée pour l'appui-tête), nervure
        "shell": (0, 0, 10, 8), "shell_top": (0, 8, 10, 10), "shell_side": (10, 0, 12, 8),
        "rib": (12, 0, 16, 4), "rib_side": (12, 4, 13, 8), "rib_top": (12, 8, 16, 9),
    },
    CUSHION: {                                # rembourrage : assise, dossier, appui-tête, tranches
        "pan_top": (0, 0, 8, 10), "back": (8, 0, 16, 6), "head": (8, 6, 14, 9), "side": (14, 6, 16, 12),
        "edge": (0, 10, 10, 12), "bolster_top": (11, 9, 12, 15), "bolster_side": (0, 12, 6, 13),
        "bolster_end": (6, 12, 7, 13),
    },
    CONTROLS: {                               # commandes : consoles, poignées, tiges, dessus d'accoudoir
        "pod_l": (0, 0, 4, 4), "pod_r": (4, 0, 8, 4), "grip_top": (8, 0, 10, 2), "grip_side": (10, 0, 12, 2),
        "rod": (12, 0, 13, 2), "arm_top": (0, 4, 3, 15), "pod_flank": (4, 4, 8, 6),
    },
}

# Siège passager : mêmes zones que le siège de pilotage pour les coussins et le dessus d'accoudoir.
REGIONS[PASSENGER_CUSHION] = REGIONS[CUSHION]
REGIONS[PASSENGER_ARMS] = {"arm_top": REGIONS[CONTROLS]["arm_top"]}

# Petites zones où l'endommagement aléatoire du mod (stage_damaged) tombe trop rarement : on y ajoute une marque.
DAMAGE_ZONES = {CONTROLS: ("pod_l", "pod_r", "pod_flank", "arm_top"), PASSENGER_ARMS: ("arm_top",)}


def reg(tex, key):
    """Zone d'un atlas en coordonnées de pixels INCLUSES (x0, y0, x1, y1), pour les primitives de gen_textures."""
    u0, v0, u1, v1 = REGIONS[tex][key]
    return u0, v0, u1 - 1, v1 - 1


# --------------------------------------------------------------------------------------
# pilot_seat_base : socle
# --------------------------------------------------------------------------------------
def seat_base(t, rng):
    """Plateau acier à joint sombre et chant biseauté ; lèvre avant à hachures de danger discrètes (ambre sombre) ;
    chant de 14x2 (une lumière, une ombre, pointillé de danger) partagé par les quatre flancs."""
    gt.rect(t, 0, 0, 15, 15, STEEL_1)                         # fond des colonnes inutilisées 14..15
    x0, y0, x1, y1 = reg(BASE, "top")                         # plateau 14x14, bord avant = rangées du haut
    gt.rect(t, x0, y0, x1, y1, STEEL_2)
    gt.box(t, x0, y0, x1, y1, STEEL_0)
    gt.bevel(t, x0 + 1, y0 + 2, x1 - 1, y1 - 1, STEEL_4, STEEL_1)
    gt.hazard(t, x0 + 1, y0, x1 - 1, y0 + 1, a=AMBER_D, b=INK)    # lèvre avant : seule partie vue d'en haut
    gt.wear(t, rng, x0 + 2, y0 + 3, x1 - 2, y1 - 2, 5, STEEL_2, STEEL_3)
    x0, y0, x1, y1 = reg(BASE, "edge")                        # chant 14x2
    gt.hline(t, x0, x1, y0, STEEL_4)                          # arête éclairée
    gt.hline(t, x0, x1, y1, STEEL_0)                          # pied dans l'ombre
    gt.hazard(t, x0 + 2, y1, x1 - 2, y1, a=AMBER_D, b=STEEL_0)    # pointillé de danger, une rangée
    t.set(x0, y0, STEEL_3)
    t.set(x1, y0, STEEL_3)


# --------------------------------------------------------------------------------------
# pilot_seat_frame : structure (acier du mod, mêmes biseaux que machine_frame)
# --------------------------------------------------------------------------------------
def seat_frame(t, rng):
    """Fût (voyant vert), plateau d'assise, patte d'appui-tête, flancs d'accoudoir (fente d'aération, rivets),
    montants (câble cuivre), bout d'accoudoir (voyant ambre), mât arrière (rivet, pointillé de danger)."""
    gt.rect(t, 0, 0, 15, 15, STEEL_1)
    x0, y0, x1, y1 = reg(FRAME, "riser")
    gt.panel(t, x0, y0, x1, y1, STEEL_2, STEEL_4, STEEL_1)
    t.set(x0 + 2, y0, LED_GREEN)
    x0, y0, x1, y1 = reg(FRAME, "tray")                       # sous-face du coussin : dans l'ombre
    gt.hline(t, x0, x1, y0, STEEL_1)
    x0, y0, x1, y1 = reg(FRAME, "mount")
    gt.hline(t, x0, x1, y0, STEEL_3)
    t.set(x0, y0, STEEL_5)
    x0, y0, x1, y1 = reg(FRAME, "mount_side")
    t.set(x0, y0, STEEL_2)
    x0, y0, x1, y1 = reg(FRAME, "arm_side")                   # 11x3, avant de l'accoudoir à gauche
    gt.panel(t, x0, y0, x1, y1, STEEL_2, STEEL_4, STEEL_1)
    gt.hline(t, x0 + 3, x0 + 7, y0 + 1, INK)                  # fente d'aération
    t.set(x0 + 1, y0 + 1, STEEL_5)                            # rivets
    t.set(x0 + 9, y0 + 1, STEEL_5)
    x0, y0, x1, y1 = reg(FRAME, "post_side")                  # 4x5
    gt.panel(t, x0, y0, x1, y1, STEEL_2, STEEL_4, STEEL_1)
    gt.vline(t, x0 + 2, y0 + 1, y1, COPPER_D)                 # câble d'alimentation : code cuivre du mod
    t.set(x0 + 2, y0 + 1, COPPER)
    x0, y0, x1, y1 = reg(FRAME, "post_end")                   # 3x5
    gt.panel(t, x0, y0, x1, y1, STEEL_2, STEEL_4, STEEL_1)
    x0, y0, x1, y1 = reg(FRAME, "mast_side")                  # 2x6
    gt.panel(t, x0, y0, x1, y1, STEEL_2, STEEL_4, STEEL_1)
    x0, y0, x1, y1 = reg(FRAME, "arm_end")                    # 3x3, voyant au centre
    gt.panel(t, x0, y0, x1, y1, STEEL_3, STEEL_5, STEEL_1)
    t.set(x0 + 1, y0 + 1, LED_AMBER)
    x0, y0, x1, y1 = reg(FRAME, "mast_back")                  # 4x6
    gt.panel(t, x0, y0, x1, y1, STEEL_3, STEEL_5, STEEL_1)
    gt.rivet(t, x0 + 1, y0 + 1, STEEL_5, STEEL_1)
    gt.hazard(t, x0, y1 - 1, x1, y1 - 1, a=AMBER_D, b=INK)
    gt.wear(t, rng, 0, 0, 15, 15, 4, STEEL_2, STEEL_3)


# --------------------------------------------------------------------------------------
# pilot_seat_back : coque du dossier (vue de dos) et nervure dorsale
# --------------------------------------------------------------------------------------
def seat_back(t, rng):
    """Coque : bord extérieur clair (c'est lui qui encadre le coussin vu de face), gorge sombre, plaque centrale à
    pointillé de danger et rivets ; nervure dorsale à collier ambre."""
    gt.rect(t, 0, 0, 15, 15, STEEL_1)
    x0, y0, x1, y1 = reg(BACK, "shell")                       # 10x8
    gt.rect(t, x0, y0, x1, y1, STEEL_2)
    gt.bevel(t, x0, y0, x1, y1, STEEL_5, STEEL_1)
    gt.box(t, x0 + 1, y0 + 1, x1 - 1, y1 - 1, STEEL_0)
    gt.panel(t, x0 + 2, y0 + 2, x1 - 2, y1 - 2, STEEL_3, STEEL_4, STEEL_2)
    gt.hazard(t, x0 + 2, y0 + 2, x1 - 2, y0 + 2, a=AMBER_D, b=STEEL_0)
    gt.rivet(t, x0 + 2, y0 + 3, STEEL_5, STEEL_1)
    gt.rivet(t, x1 - 2, y0 + 3, STEEL_5, STEEL_1)
    gt.wear(t, rng, x0 + 2, y0 + 2, x1 - 2, y1 - 2, 3, STEEL_3, STEEL_4)
    x0, y0, x1, y1 = reg(BACK, "shell_top")                   # 10x2
    gt.hline(t, x0, x1, y0, STEEL_5)
    gt.hline(t, x0, x1, y1, STEEL_3)
    t.set(x0, y0, STEEL_6)
    x0, y0, x1, y1 = reg(BACK, "shell_side")                  # 2x8, colonne 0 = côté coussin
    gt.vline(t, x0, y0, y1, STEEL_4)
    gt.vline(t, x1, y0, y1, STEEL_2)
    gt.hline(t, x0, x1, y1, STEEL_1)
    t.set(x0, y0, STEEL_5)
    x0, y0, x1, y1 = reg(BACK, "rib")                         # 4x4
    gt.rect(t, x0, y0, x1, y1, STEEL_3)
    gt.vline(t, x0, y0, y1, STEEL_5)
    gt.vline(t, x1, y0, y1, STEEL_1)
    gt.hline(t, x0, x1, y1, STEEL_1)
    gt.hline(t, x0, x1, y0 + 1, AMBER)                        # collier de câble
    t.set(x0, y0 + 1, AMBER_L)
    t.set(x1, y0 + 1, AMBER_D)
    x0, y0, x1, y1 = reg(BACK, "rib_side")                    # 1x4
    gt.vline(t, x0, y0, y1, STEEL_4)
    t.set(x0, y0 + 1, AMBER)
    x0, y0, x1, y1 = reg(BACK, "rib_top")                     # 4x1
    gt.hline(t, x0, x1, y0, STEEL_5)


# --------------------------------------------------------------------------------------
# pilot_seat_cushion : cuir sombre matelassé, coutures cuivre
# --------------------------------------------------------------------------------------
def quilt_role(x, y):
    """Matelassage en losanges, période 4 : couture ou bouton (croisements), ou « coussinet » en croix de 5 pixels
    (centre ; bras haut et gauche éclairés, bras bas et droit dans l'ombre : lumière haut-gauche du mod)."""
    if (x + y) % 4 == 0 or (x - y) % 4 == 0:
        return "button" if (x % 4 == 2 and y % 4 == 2) else "seam"

    def centre(a, b):
        return (a + b) % 4 == 2 and (a - b) % 4 == 2

    if centre(x, y):
        return "ctr"
    if centre(x + 1, y) or centre(x, y + 1):          # le centre est à droite ou dessous : je suis son bras gauche / haut
        return "light"
    return "dark"


def seat_cushion(t, rng, leather=LEATHER):
    """Assise tuftée (losanges, boutons cuivre), dossier à canaux horizontaux cousus au fil cuivre, appui-tête à
    liseré, tranches piquées de points de couture cuivre. {@code leather} : les six teintes du cuir (LEATHER, BLUE_LEATHER)."""
    seam, dark, base, light, shine, thread = leather
    quilt = {"seam": seam, "button": thread, "ctr": base, "light": light, "dark": dark}
    gt.rect(t, 0, 0, 15, 15, seam)
    x0, y0, x1, y1 = reg(CUSHION, "pan_top")                  # 8x10, bord avant en haut
    for y in range(y0 + 1, y1):
        for x in range(x0 + 1, x1):
            t.set(x, y, quilt[quilt_role(x - x0, y - y0)])
    gt.hline(t, x0, x1 - 1, y0, light)                       # liseré : lumière haut-gauche, ombre bas-droite
    gt.vline(t, x0, y0, y1 - 1, light)
    gt.hline(t, x0 + 1, x1, y1, seam)
    gt.vline(t, x1, y0 + 1, y1, seam)
    t.set(x1, y0, base)
    t.set(x0, y1, base)

    x0, y0, x1, y1 = reg(CUSHION, "back")                     # 8x6 : deux canaux (lumière / ventre / couture)
    last = x1 - x0
    for r in range(y1 - y0 + 1):
        for c in range(last + 1):
            if c in (0, last) or r == 0:
                col = seam                                  # contour
            elif r in (1, 4):
                col = light
            elif r in (2, 5):
                col = dark if c == last - 1 else base
            else:
                col = seam                                  # couture entre les canaux
            t.set(x0 + c, y0 + r, col)
    t.set(x0 + 1, y0 + 1, shine)
    for c in (2, 4, 6):                                       # fil cuivre dans la couture
        t.set(x0 + c, y0 + 3, thread)

    x0, y0, x1, y1 = reg(CUSHION, "head")                     # 6x3
    gt.rect(t, x0, y0, x1, y1, seam)
    gt.hline(t, x0 + 1, x1 - 1, y0, light)
    t.set(x0 + 1, y0, shine)
    gt.hline(t, x0 + 1, x1 - 1, y0 + 1, base)
    t.set(x0 + 2, y0 + 1, thread)                           # petit écusson cousu, centré
    t.set(x0 + 3, y0 + 1, thread)

    x0, y0, x1, y1 = reg(CUSHION, "side")                     # 2x6, colonne 0 = avant
    gt.vline(t, x0, y0, y1, dark)
    gt.vline(t, x1, y0, y1, seam)
    t.set(x0, y0, light)
    t.set(x0, y0 + 2, thread)
    t.set(x0, y0 + 4, thread)

    x0, y0, x1, y1 = reg(CUSHION, "edge")                     # 10x2 : tranche des coussins
    gt.hline(t, x0, x1, y0, dark)
    gt.hline(t, x0, x1, y1, seam)
    for x in range(x0 + 1, x1 + 1, 2):
        t.set(x, y0, thread)

    x0, y0, x1, y1 = reg(CUSHION, "bolster_top")              # rebords d'assise
    gt.vline(t, x0, y0, y1, light)
    t.set(x0, y0, shine)
    x0, y0, x1, y1 = reg(CUSHION, "bolster_side")
    gt.hline(t, x0, x1, y0, base)
    x0, y0, x1, y1 = reg(CUSHION, "bolster_end")
    t.set(x0, y0, dark)


# --------------------------------------------------------------------------------------
# pilot_seat_controls : consoles, poignées, dessus d'accoudoir
# --------------------------------------------------------------------------------------
def seat_controls(t, rng):
    """Console gauche : pavé de touches (ambre = action, vert/ambre = état). Console droite : petit écran ambre
    (trois lignes de texte). Poignées de manche à bouton ambre. Dessus d'accoudoir : coussin, collerette de rotule."""
    gt.rect(t, 0, 0, 15, 15, STEEL_0)
    x0, y0, x1, y1 = reg(CONTROLS, "pod_l")                   # 4x4, bord avant (le plus haut) en haut
    gt.rect(t, x0, y0, x1, y1, STEEL_1)
    gt.hline(t, x0, x1, y0, STEEL_4)
    t.set(x0, y0, STEEL_5)
    keys = {(0, 1): AMBER, (1, 1): STEEL_3, (2, 1): STEEL_3, (3, 1): AMBER,
            (0, 3): LED_GREEN, (1, 3): STEEL_3, (2, 3): STEEL_3, (3, 3): LED_AMBER}
    for (dx, dy), c in keys.items():
        t.set(x0 + dx, y0 + dy, c)

    x0, y0, x1, y1 = reg(CONTROLS, "pod_r")                   # 4x4
    gt.rect(t, x0, y0, x1, y1, SCR_BG)
    gt.hline(t, x0, x1, y0, STEEL_4)
    t.set(x0, y0, STEEL_5)
    lines = ((AMBER_L, AMBER_L, AMBER, SCR_BG),
             (AMBER, SCR_BG, SCR_BG, SCR_BG),
             (AMBER, AMBER, AMBER_D, SCR_BG))
    for j, row in enumerate(lines):
        for i, c in enumerate(row):
            t.set(x0 + i, y0 + 1 + j, c)

    x0, y0, x1, y1 = reg(CONTROLS, "grip_top")                # bouton ambre sur la poignée
    t.set(x0, y0, AMBER_L)
    t.set(x1, y0, AMBER)
    t.set(x0, y1, AMBER)
    t.set(x1, y1, AMBER_D)
    x0, y0, x1, y1 = reg(CONTROLS, "grip_side")               # poignée : cylindre éclairé en haut
    t.set(x0, y0, STEEL_5)
    t.set(x1, y0, STEEL_4)
    t.set(x0, y1, STEEL_2)
    t.set(x1, y1, STEEL_1)
    x0, y0, x1, y1 = reg(CONTROLS, "rod")
    t.set(x0, y0, STEEL_5)
    t.set(x0, y1, STEEL_2)
    x0, y0, x1, y1 = reg(CONTROLS, "pod_flank")               # 4x2 : bord et flancs des consoles
    gt.panel(t, x0, y0, x1, y1, STEEL_3, STEEL_5, STEEL_1)

    x0, y0, x1, y1 = reg(CONTROLS, "arm_top")                 # 3x11, avant en haut ; rotule au rang 5 (z 8..9)
    pad = (CUSH_L, CUSH, CUSH_D)
    ring = ((STEEL_5, STEEL_4, STEEL_3), (STEEL_4, INK, STEEL_2), (STEEL_3, STEEL_2, STEEL_1))
    for r in range(y1 - y0 + 1):
        y = y0 + r
        if r in (4, 5, 6):
            for c in range(3):
                t.set(x0 + c, y, ring[r - 4][c])
        elif r in (7, 10):
            gt.hline(t, x0, x1, y, CUSH_DD)                   # coutures de part et d'autre de la rotule
        else:
            for c in range(3):
                t.set(x0 + c, y, pad[c])


def passenger_cushion(t, rng):
    """Coussins du siège passager : ceux du siège de pilotage, en cuir bleu."""
    seat_cushion(t, rng, BLUE_LEATHER)


def passenger_arms(t, rng):
    """Dessus d'accoudoir du siège passager : un seul coussin bleu, piqué aux deux bouts, sans rotule ni commande."""
    seam, dark, base, light, shine, _thread = BLUE_LEATHER
    gt.rect(t, 0, 0, 15, 15, STEEL_0)
    x0, y0, _x1, y1 = reg(PASSENGER_ARMS, "arm_top")          # 3x11, avant en haut
    last = y1 - y0
    for r in range(last + 1):
        row = (seam, seam, seam) if r in (1, last - 1) else (light, base, dark)
        for c in range(3):
            t.set(x0 + c, y0 + r, row[c])
    t.set(x0, y0, shine)
    t.set(x0, y0 + 2, shine)


# Textures propres à chaque siège ; le siège passager prend les trois premières du siège de pilotage.
TEXTURES = (
    (BASE, seat_base),
    (FRAME, seat_frame),
    (BACK, seat_back),
    (CUSHION, seat_cushion),
    (CONTROLS, seat_controls),
)
PASSENGER_TEXTURES = (
    (PASSENGER_CUSHION, passenger_cushion),
    (PASSENGER_ARMS, passenger_arms),
)


# --------------------------------------------------------------------------------------
# Paliers : mêmes fonctions que le mod (construction_frame, stage_partial, stage_damaged)
# --------------------------------------------------------------------------------------
def damaged(base, name):
    """Palier endommagé du mod, plus une tache de suie et un point de choc dans chaque petite zone listée dans
    DAMAGE_ZONES (sur un atlas, le tirage aléatoire du mod tombe le plus souvent dans une zone inutilisée)."""
    t = gt.stage_damaged(base, name)
    rng = gt.rng_for("damaged/zones/" + name)
    for key in DAMAGE_ZONES.get(name, ()):
        u0, v0, u1, v1 = REGIONS[name][key]
        cx, cy = rng.randint(u0, u1 - 1), rng.randint(v0, v1 - 1)
        for dx, dy in ((0, 0), (1, 0), (-1, 0), (0, 1), (0, -1)):
            x, y = cx + dx, cy + dy
            c = t.get(x, y)
            if u0 <= x < u1 and v0 <= y < v1 and c[3]:
                b = gt.mix(gt.shade(c, 0.5), gt.SCORCH, 0.3)
                t.set(x, y, (b[0], b[1], b[2], c[3]))
        t.set(cx, cy, gt.CRACK)
    return t


def build_textures():
    """Retourne un dict ordonné nom -> gt.Tex : base, _partial, _damaged de chaque atlas."""
    frame = gt.Tex()
    gt.construction_frame(frame, gt.rng_for("block/construction_frame"))    # treillis ajouré des paliers
    out = {}
    for name, fn in TEXTURES + PASSENGER_TEXTURES:
        t = gt.Tex()
        fn(t, gt.rng_for("block/" + name))
        out[name] = t
        out[name + "_partial"] = gt.stage_partial(t, frame, name)
        out[name + "_damaged"] = damaged(t, name)
    return out


def check_regions():
    """Zones dans [0, 16] et sans chevauchement (sinon deux pièces se partageraient des pixels)."""
    for tex, zones in REGIONS.items():
        items = list(zones.items())
        for key, (u0, v0, u1, v1) in items:
            if not (0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16):
                raise SystemExit("%s/%s : zone hors de la texture %r" % (tex, key, (u0, v0, u1, v1)))
        for i in range(len(items)):
            for j in range(i + 1, len(items)):
                a, b = items[i][1], items[j][1]
                if a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]:
                    raise SystemExit("%s : zones %s et %s se chevauchent" % (tex, items[i][0], items[j][0]))


def validate(images):
    """Garde-fous : 16x16, alpha 0/255, base et _damaged opaques (le palier _partial laisse voir le treillis)."""
    for name, im in images.items():
        if im.size != (16, 16):
            raise SystemExit("%s : taille %r, attendu 16x16" % (name, im.size))
        alphas = set(im.getpixel((x, y))[3] for y in range(16) for x in range(16))
        if not alphas <= {0, 255}:
            raise SystemExit("%s : alpha intermediaire %r (rendu en cutout)" % (name, sorted(alphas)))
        if not name.endswith("_partial") and alphas != {255}:
            raise SystemExit("%s : doit etre opaque" % name)


# --------------------------------------------------------------------------------------
# Planche x8 : pour chaque atlas, base / _partial / _damaged et zones UV encadrées en magenta
# --------------------------------------------------------------------------------------
def build_preview(images, path, textures):
    s, pad, gap, lab = 8, 16, 12, 16
    tile = 16 * s
    names = [n for n, _ in textures]
    rows = (("", "base"), ("_partial", "_partial"), ("_damaged", "_damaged"), ("#zones", "zones uv"))
    w = 2 * pad + len(names) * tile + (len(names) - 1) * gap
    h = 2 * pad + len(rows) * (tile + lab + gap) - gap
    sheet = Image.new("RGBA", (w, h), (122, 122, 122, 255))
    dr = ImageDraw.Draw(sheet)
    font = ImageFont.load_default()
    for j, (suffix, title) in enumerate(rows):
        for i, n in enumerate(names):
            x = pad + i * (tile + gap)
            y = pad + j * (tile + lab + gap)
            src = images[n + suffix] if suffix in ("_partial", "_damaged") else images[n]
            sheet.alpha_composite(src.resize((tile, tile), Image.Resampling.NEAREST), (x, y))
            if suffix == "#zones":
                for u0, v0, u1, v1 in REGIONS[n].values():
                    dr.rectangle([x + u0 * s, y + v0 * s, x + u1 * s - 1, y + v1 * s - 1], outline=(255, 0, 255, 255))
            dr.text((x, y + tile + 2), n.replace("pilot_seat_", "") + " : " + title, fill=(16, 18, 25, 255), font=font)
    sheet.convert("RGB").save(path)


# --------------------------------------------------------------------------------------
# Contrôle du modèle : bornes, UV dans les zones d'atlas, densité 1:1 ; puis vues orthographiques
# Convention supposée (celle du jeu) : repère x est / y haut / z sud (main droite), rotation d'élément = rotation
# de main droite d'angle `angle` autour de l'axe : +angle autour de x couche le haut vers le sud (+z).
# --------------------------------------------------------------------------------------
NORMALS = {"north": (0, 0, -1), "south": (0, 0, 1), "west": (-1, 0, 0), "east": (1, 0, 0),
           "up": (0, 1, 0), "down": (0, -1, 0)}
DIR_SHADE = {"up": 1.0, "down": 0.5, "north": 0.8, "south": 0.8, "west": 0.6, "east": 0.6}


def rotate(p, rot, origin=None):
    """Applique la rotation d'élément {@code rot} à un point, lue comme le jeu par multicell_models.rotate (même normalisation
    que les gabarits à empreinte : mono-axe {"origin", "axis", "angle"} ou forme d'Euler {"origin", "x", "y", "z"}, x puis y
    puis z ; forme inconnue : ValueError). {@code origin} remplace le centre de la rotation (normales : (0, 0, 0))."""
    if not rot:
        return tuple(p)
    if origin is not None:
        rot = dict(rot, origin=origin)
    return mm.rotate(p, rot)


def face_corners(frm, to, d):
    """(P00, P10, P01) : coins haut-gauche, haut-droit, bas-gauche de la face vue de l'extérieur, dans le sens des
    uv du jeu (u vers la droite, v vers le bas ; dessus : haut de l'image = nord ; dessous : haut = sud)."""
    x0, y0, z0 = frm
    x1, y1, z1 = to
    if d == "north":
        return (x1, y1, z0), (x0, y1, z0), (x1, y0, z0)
    if d == "south":
        return (x0, y1, z1), (x1, y1, z1), (x0, y0, z1)
    if d == "west":
        return (x0, y1, z0), (x0, y1, z1), (x0, y0, z0)
    if d == "east":
        return (x1, y1, z1), (x1, y1, z0), (x1, y0, z1)
    if d == "up":
        return (x0, y1, z0), (x1, y1, z0), (x0, y1, z1)
    return (x0, y0, z1), (x1, y0, z1), (x0, y0, z0)


def model_faces(model):
    """Pour chaque face : (élément, direction, face JSON, P00, P10, P01, normale), rotation d'élément appliquée."""
    for i, el in enumerate(model["elements"]):
        rot = el.get("rotation")
        for d, face in el["faces"].items():
            p00, p10, p01 = (rotate(p, rot) for p in face_corners(el["from"], el["to"], d))
            n = rotate(NORMALS[d], rot, origin=(0.0, 0.0, 0.0))
            yield el.get("name", "#%d" % i), d, face, p00, p10, p01, n


# Emplacements de chaque gabarit et textures qu'y met ModModelProvider (palier complet).
SLOT_TEXTURES = {"base": BASE, "frame": FRAME, "back": BACK, "seat": CUSHION, "controls": CONTROLS}
PASSENGER_SLOTS = {"base": BASE, "frame": FRAME, "back": BACK, "seat": PASSENGER_CUSHION, "arms": PASSENGER_ARMS}


def texture_of(model, face, slots=SLOT_TEXTURES):
    """Nom court de la texture d'une face (« pilot_seat_cushion » pour #seat) : celle du modèle si elle y est résolue,
    sinon celle que le datagen met dans l'emplacement du gabarit."""
    slot = face["texture"].lstrip("#")
    ref = model.get("textures", {}).get(slot, "")
    if ref and not ref.startswith("#"):
        return ref.split("/")[-1]
    return slots[slot]


def check_model(model, slots=SLOT_TEXTURES):
    """Retourne la liste des alertes (vide si tout va bien) et imprime un bilan."""
    warns = []
    lo, hi = [1e9] * 3, [-1e9] * 3
    for el in model["elements"]:
        rot = el.get("rotation")
        for x in (el["from"][0], el["to"][0]):
            for y in (el["from"][1], el["to"][1]):
                for z in (el["from"][2], el["to"][2]):
                    p = rotate((x, y, z), rot)
                    for k in range(3):
                        lo[k] = min(lo[k], p[k])
                        hi[k] = max(hi[k], p[k])
    if any(lo[k] < -1e-6 or hi[k] > 16 + 1e-6 for k in range(3)):
        warns.append("debordement hors de [0, 16] : min %r max %r" % (tuple(round(v, 2) for v in lo),
                                                                       tuple(round(v, 2) for v in hi)))
    n_faces = 0
    for name, d, face, p00, p10, p01, _n in model_faces(model):
        n_faces += 1
        tex = texture_of(model, face, slots)
        u0, v0, u1, v1 = face["uv"]
        ulo, uhi, vlo, vhi = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
        if tex not in REGIONS:
            warns.append("%s/%s : texture inconnue %s" % (name, d, tex))
            continue
        if not any(r[0] <= ulo and uhi <= r[2] and r[1] <= vlo and vhi <= r[3] for r in REGIONS[tex].values()):
            warns.append("%s/%s : uv %r hors de toute zone de %s" % (name, d, face["uv"], tex))
        if abs(math.dist(p00, p10) - (uhi - ulo)) > 1e-4 or abs(math.dist(p00, p01) - (vhi - vlo)) > 1e-4:
            warns.append("%s/%s : uv %r etire (face %.2f x %.2f px)" % (
                name, d, face["uv"], math.dist(p00, p10), math.dist(p00, p01)))
    print("  modele : %d elements, %d faces, emprise x %.2f..%.2f  y %.2f..%.2f  z %.2f..%.2f" % (
        len(model["elements"]), n_faces, lo[0], hi[0], lo[1], hi[1], lo[2], hi[2]))
    return warns


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _norm(v):
    n = math.sqrt(_dot(v, v))
    return (v[0] / n, v[1] / n, v[2] / n)


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def camera(view_dir, up_hint):
    """Base orthonormée (d, r, u) : d = direction du regard, r vers la droite de l'écran, u vers le haut."""
    d = _norm(view_dir)
    k = _dot(up_hint, d)
    u = _norm((up_hint[0] - k * d[0], up_hint[1] - k * d[1], up_hint[2] - k * d[2]))
    return d, _cross(d, u), u


def render_view(faces, texpx, view_dir, up_hint, size, scale):
    """Rasterisation orthographique avec tampon de profondeur ; retourne une image RGBA à fond transparent."""
    d, r, u = camera(view_dir, up_hint)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    po = out.load()
    zbuf = [[1e9] * size for _ in range(size)]

    def proj(p):
        q = (p[0] - 8.0, p[1] - 8.0, p[2] - 8.0)
        return (size / 2.0 + _dot(q, r) * scale, size / 2.0 - _dot(q, u) * scale, _dot(q, d))

    for tex, uv, p00, p10, p01, n, shade in faces:
        if _dot(n, d) >= -1e-9:                                 # face tournée de dos
            continue
        a00, a10, a01 = proj(p00), proj(p10), proj(p01)
        e1 = (a10[0] - a00[0], a10[1] - a00[1])
        e2 = (a01[0] - a00[0], a01[1] - a00[1])
        det = e1[0] * e2[1] - e1[1] * e2[0]
        if abs(det) < 1e-6:                                     # face vue par la tranche
            continue
        xs = (a00[0], a10[0], a01[0], a10[0] + a01[0] - a00[0])
        ys = (a00[1], a10[1], a01[1], a10[1] + a01[1] - a00[1])
        for py in range(max(0, int(min(ys))), min(size, int(max(ys)) + 1)):
            for pxl in range(max(0, int(min(xs))), min(size, int(max(xs)) + 1)):
                dx, dy = pxl + 0.5 - a00[0], py + 0.5 - a00[1]
                s = (dx * e2[1] - dy * e2[0]) / det
                t = (e1[0] * dy - e1[1] * dx) / det
                if not (0.0 <= s < 1.0 and 0.0 <= t < 1.0):
                    continue
                depth = a00[2] + s * (a10[2] - a00[2]) + t * (a01[2] - a00[2])
                if depth >= zbuf[py][pxl]:
                    continue
                tu = min(15, max(0, int(uv[0] + s * (uv[2] - uv[0]))))
                tv = min(15, max(0, int(uv[1] + t * (uv[3] - uv[1]))))
                c = texpx[tex][tu, tv]
                if c[3] == 0:
                    continue
                zbuf[py][pxl] = depth
                po[pxl, py] = (int(c[0] * shade), int(c[1] * shade), int(c[2] * shade), 255)
    return out


VIEWS = (
    ("face (vue du nord)", (0, 0, 1), (0, 1, 0), True),
    ("3/4 avant (nord-ouest, dessus)", (0.62, -0.55, 0.62), (0, 1, 0), False),
    ("cote (vue de l'ouest)", (1, 0, 0), (0, 1, 0), True),
    ("dos (vue du sud)", (0, 0, -1), (0, 1, 0), True),
    ("3/4 arriere (sud-est, dessus)", (-0.62, -0.55, -0.62), (0, 1, 0), False),
    ("dessus (avant en haut)", (0, -1, 0), (0, 0, -1), True),
)


def render_views(model, images, path, slots=SLOT_TEXTURES):
    """Six vues du modèle assemblé (textures de base), x8 ; le cadre gris marque la case de 16 px."""
    texpx = {n: images[n].load() for n in slots.values()}
    faces = []
    for name, d, face, p00, p10, p01, n in model_faces(model):
        faces.append((texture_of(model, face, slots), face["uv"], p00, p10, p01, n, DIR_SHADE[d]))
    scale, size, cols, pad, lab = 8, 240, 3, 12, 16
    w = cols * size + (cols + 1) * pad
    h = 2 * (size + lab) + 3 * pad
    sheet = Image.new("RGBA", (w, h), (122, 122, 122, 255))
    dr = ImageDraw.Draw(sheet)
    font = ImageFont.load_default()
    for k, (label, view_dir, up_hint, ortho) in enumerate(VIEWS):
        x = pad + (k % cols) * (size + pad)
        y = pad + (k // cols) * (size + lab + pad)
        if ortho:
            half = 8 * scale
            dr.rectangle([x + size // 2 - half, y + size // 2 - half, x + size // 2 + half - 1,
                          y + size // 2 + half - 1], outline=(70, 70, 76, 255))
        sheet.alpha_composite(render_view(faces, texpx, view_dir, up_hint, size, scale), (x, y))
        dr.text((x, y + size + 2), label, fill=(16, 18, 25, 255), font=font)
    sheet.convert("RGB").save(path)


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def report_model(path, slots, images, preview_dir, name):
    """Contrôle le gabarit {@code path} et en écrit les vues ({@code name}_model_preview.png)."""
    if not os.path.isfile(path):
        print("  modele introuvable (%s) : controle ignore" % path)
        return
    try:
        with open(path, "r", encoding="utf-8") as fh:
            model = json.load(fh)
        warns = check_model(model, slots)
        for w in warns:
            print("  ALERTE : " + w)
        print("  controle du modele : " + ("OK" if not warns else "%d alerte(s)" % len(warns)))
        views = os.path.join(preview_dir, name + "_model_preview.png")
        render_views(model, images, views, slots)
        print("Vues du modele : " + views)
    except Exception as exc:                                # le contrôle ne doit jamais masquer les textures
        print("  controle/rendu du modele ignore : %s: %s" % (type(exc).__name__, exc))


def main():
    ap = argparse.ArgumentParser(description="Textures des sieges ouverts : pilotage et passager (SpaceCraft).")
    ap.add_argument("out_dir", nargs="?", default=DEFAULT_OUT,
                    help="dossier ou ecrire les PNG (cree si besoin ; defaut : textures/block du depot)")
    ap.add_argument("--model", default=DEFAULT_MODEL,
                    help="modele du siege de pilotage a verifier et a rendre (defaut : gabarit template_pilot_seat.json du depot)")
    ap.add_argument("--preview-dir", default=DEFAULT_PREVIEW_DIR,
                    help="dossier des planches de controle (defaut : docs/ du depot)")
    args = ap.parse_args()

    check_regions()
    textures = build_textures()
    images = {name: t.image() for name, t in textures.items()}
    validate(images)
    os.makedirs(args.out_dir, exist_ok=True)
    for name, im in images.items():
        im.save(os.path.join(args.out_dir, name + ".png"))
        print("  %s.png  %dx%d" % (name, im.width, im.height))
    print("%d textures ecrites dans %s" % (len(images), args.out_dir))
    os.makedirs(args.preview_dir, exist_ok=True)
    for seat, own in (("pilot_seat", TEXTURES), ("passenger_seat", PASSENGER_TEXTURES)):
        preview = os.path.join(args.preview_dir, seat + "_textures_preview.png")
        build_preview(images, preview, own)
        print("Planche : " + preview)
    report_model(args.model, SLOT_TEXTURES, images, args.preview_dir, "pilot_seat")
    report_model(PASSENGER_MODEL, PASSENGER_SLOTS, images, args.preview_dir, "passenger_seat")


if __name__ == "__main__":
    main()
