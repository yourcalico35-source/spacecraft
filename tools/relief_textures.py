#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures des modèles en relief des blocs fonctionnels du mod « SpaceCraft » (docs/models/GUIDE_STYLE.md §7).

Comme tools/pilot_seat_textures.py, ce script ne redéfinit ni la palette ni les primitives : il importe tools/gen_textures.py
(couleurs STEEL_*, AMBER_*, COPPER_*, SCREEN_*, ION_*, FIRE_* ; primitives rect, box, bevel, panel, rivet, bolt, hazard, vent,
screen, wear ; paliers construction_frame, stage_partial, stage_damaged).

Textures produites (PNG 16 × 16 versionnés, avec leurs paliers _partial et _damaged) :
  - communes (GUIDE §7.1–7.3) : machine_panel (raccordable dans les deux sens, période 16), machine_panel_port (même panneau,
    port d'inventaire peint au centre), machine_frame (bandes verticales uniformes : montants, lisses, plinthes), machine_parts
    (zones fixes : ports, manchons, tuyaux, grille, voyants, boulon, petit écran, hachures) ;
  - propres à chaque bloc en relief (une table par bloc, ATLAS) : assembler_head, assembler_cell (fiche 01).
    Les propulseurs (fiches 07 à 09) ne sont plus ici : modélisés dans Blockbench, texturés en 32 × 32 par tools/thruster_art.py.
    Le kit de survie, les deux batteries, les deux réacteurs et la raffinerie (fiches 02 à 06, REFONTE_BLOCS_PLAN M1 à M5 et M7)
    non plus : modélisés dans Blockbench, texturés par tools/block_art.py.
Les tables REGIONS sont la seule source de vérité des zones : le dessin s'y réfère par nom, la planche les encadre, et le contrôle
vérifie que chaque uv des gabarits d'un bloc (models/block/template_<bloc>_*.json, variantes d'état comprises) tombe dans une zone
de sa texture. Une variante (TEMPLATE_OF) est contrôlée et rendue avec les gabarits de son modèle et ses propres textures. Un bloc
à état visible a en plus la planche <bloc>_states_preview.png (une vue de 3/4 par valeur de l'état).

Usage    : python -I tools/relief_textures.py [--out DOSSIER] [--preview-dir DOSSIER] [--block assembler ...]
           sans argument : écrit les PNG dans src/main/resources/assets/spacecraft/textures/block/, contrôle les gabarits des
           blocs connus et écrit les planches dans docs/models/ (textures, six vues du bloc assemblé, vignette 16 × 16).
Dépend.  : Python 3.12, Pillow.
"""
import argparse
import json
import math
import os
import re
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft")
DEFAULT_OUT = os.path.join(ASSETS, "textures", "block")
MODELS = os.path.join(ASSETS, "models", "block")
DEFAULT_PREVIEW_DIR = os.path.join(ROOT, "docs", "models")
sys.path.append(HERE)

import gen_textures as gt  # noqa: E402
import multicell_models as mm  # noqa: E402
from PIL import Image, ImageDraw, ImageFont  # noqa: E402

INK = gt.INK
S0, S1, S2, S3, S4, S5, S6 = gt.STEEL_0, gt.STEEL_1, gt.STEEL_2, gt.STEEL_3, gt.STEEL_4, gt.STEEL_5, gt.STEEL_6
AMBER_D, AMBER, AMBER_L = gt.AMBER_D, gt.AMBER, gt.AMBER_L
COPPER_D, COPPER, COPPER_L = gt.COPPER_D, gt.COPPER, gt.COPPER_L

PANEL = "machine_panel"
PANEL_PORT = "machine_panel_port"
FRAME = "machine_frame"
PARTS = "machine_parts"
ASM_HEAD = "assembler_head"
ASM_CELL = "assembler_cell"

# --------------------------------------------------------------------------------------
# Zones (u0, v0, u1, v1), fin exclue (= les nombres des uv des gabarits)
# --------------------------------------------------------------------------------------
REGIONS = {
    PANEL: {"panel": (0, 0, 16, 16)},
    PANEL_PORT: {"panel": (0, 0, 16, 16)},
    FRAME: {
        "rim_1": (0, 0, 1, 16), "rim_2": (1, 0, 3, 16), "rim_3": (3, 0, 6, 16),
        "cap_2": (6, 0, 8, 2), "cap_3": (8, 0, 11, 3), "plinth": (12, 0, 16, 16),
    },
    PARTS: {
        "port_conveyor": (0, 0, 6, 6), "pipe_cu_v": (6, 0, 8, 8), "pipe_cu_h": (0, 6, 6, 8),
        "port_inventory": (8, 0, 14, 6), "pipe_st_v": (14, 0, 16, 8), "pipe_st_h": (8, 6, 14, 8),
        "collar_side": (0, 8, 6, 12), "pipe_cu_end": (6, 8, 8, 10), "pipe_st_end": (6, 10, 8, 12),
        "vent": (0, 12, 6, 16), "collar_side_v": (8, 8, 12, 14),
        "led_green": (12, 8, 13, 9), "led_amber": (13, 8, 14, 9), "led_red": (14, 8, 15, 9), "led_off": (15, 8, 16, 9),
        "bolt": (12, 9, 14, 11), "screen": (12, 11, 16, 14), "hazard": (8, 14, 16, 16),
    },
    ASM_HEAD: {
        "screen": (0, 0, 6, 4), "pupitre_front": (6, 0, 16, 3), "screen_edge": (6, 3, 7, 7), "hatch_side": (7, 3, 8, 7),
        "hatch": (8, 3, 12, 7), "pupitre_side": (12, 3, 16, 6), "pupitre_top": (0, 8, 10, 12), "socle_front": (0, 12, 16, 16),
    },
    ASM_CELL: {
        "table_top": (0, 0, 10, 12), "table_side": (0, 12, 12, 14), "carriage_side": (10, 0, 14, 2),
        "carriage_bottom": (10, 2, 14, 6), "arm_upper": (14, 0, 16, 2), "arm_fore": (14, 2, 16, 4), "arm_tip": (14, 4, 16, 6),
        "part_top": (10, 8, 16, 11), "part_side": (10, 11, 16, 12),
    },
}

# Petites zones importantes où l'endommagement aléatoire du mod tombe trop rarement : une marque de plus (GUIDE §7.5).
DAMAGE_ZONES = {
    ASM_HEAD: ("screen", "hatch", "pupitre_top"),
    ASM_CELL: ("arm_fore", "part_top"),
    PARTS: ("port_inventory",),
}


def reg(tex, key):
    """Zone en pixels INCLUS (x0, y0, x1, y1) pour les primitives de gen_textures."""
    u0, v0, u1, v1 = REGIONS[tex][key]
    return u0, v0, u1 - 1, v1 - 1


# --------------------------------------------------------------------------------------
# Communes
# --------------------------------------------------------------------------------------
def machine_panel(t, rng):
    """Panneau raccordable (période 16 dans les deux sens) : tôle STEEL_2, joint horizontal pleine largeur (v 9 sombre, v 10
    clair), joint vertical intérieur en u 6 (v 2 à 8), quatre rivets, usure légère. Rien ne touche les bords : il continue
    d'une case à l'autre."""
    gt.rect(t, 0, 0, 15, 15, S2)
    gt.hline(t, 0, 15, 9, S1)
    gt.hline(t, 0, 15, 10, S3)
    gt.vline(t, 6, 2, 8, S1)
    for x, y in ((3, 3), (12, 3), (3, 12), (12, 12)):
        gt.rivet(t, x, y)
    gt.wear(t, rng, 1, 1, 14, 14, 3, S2, S3)


def port_face(t, x0, y0, bars):
    """Port de 6 × 6 : cadre ambre biseauté (clair en haut à gauche), bouche encre, lèvre sombre en bas à droite ; deux barres
    d'acier pour un port d'inventaire."""
    x1, y1 = x0 + 5, y0 + 5
    gt.rect(t, x0, y0, x1, y1, AMBER)
    gt.hline(t, x0, x1 - 1, y0, AMBER_L)
    gt.vline(t, x0, y0, y1 - 1, AMBER_L)
    gt.hline(t, x0 + 1, x1, y1, AMBER_D)
    gt.vline(t, x1, y0 + 1, y1, AMBER_D)
    gt.rect(t, x0 + 1, y0 + 1, x1 - 1, y1 - 1, INK)
    gt.hline(t, x0 + 2, x1 - 1, y1 - 1, S1)
    gt.vline(t, x1 - 1, y0 + 2, y1 - 1, S1)
    if bars:
        gt.hline(t, x0 + 1, x1 - 1, y0 + 2, S4)
        gt.hline(t, x0 + 1, x1 - 1, y0 + 3, S1)
        t.set(x0 + 1, y0 + 2, S5)


def machine_panel_port(t, rng):
    """Le même panneau, port d'inventaire peint au centre (faces planes : dessous, dos de platine)."""
    machine_panel(t, rng)
    gt.box(t, 4, 4, 11, 11, INK)
    port_face(t, 5, 5, True)


def machine_frame(t, rng):
    """Bandes verticales uniformes (raccord automatique entre cases, sens indifférent) ; chapeaux de montant ; plinthe."""
    gt.rect(t, 0, 0, 15, 15, S3)
    x0, _, _, _ = reg(FRAME, "rim_1")
    gt.vline(t, x0, 0, 15, S4)
    x0, _, _, _ = reg(FRAME, "rim_2")
    gt.vline(t, x0, 0, 15, S4)
    gt.vline(t, x0 + 1, 0, 15, S3)
    x0, _, _, _ = reg(FRAME, "rim_3")
    gt.vline(t, x0, 0, 15, S4)
    gt.vline(t, x0 + 1, 0, 15, S3)
    gt.vline(t, x0 + 2, 0, 15, S2)
    for key in ("cap_2", "cap_3"):
        x0, y0, x1, y1 = reg(FRAME, key)
        gt.rect(t, x0, y0, x1, y1, S4)
        t.set(x0, y0, S5)
        t.set(x1, y1, S3)
    x0, _, _, _ = reg(FRAME, "plinth")
    for i, c in enumerate((S4, S3, S2, S1)):
        gt.vline(t, x0 + i, 0, 15, c)


def machine_parts(t, rng):
    """Zones fixes communes à tous les blocs refaits (GUIDE §7.3)."""
    gt.rect(t, 0, 0, 15, 15, S2)
    x0, y0, _, _ = reg(PARTS, "port_conveyor")
    port_face(t, x0, y0, False)
    x0, y0, _, _ = reg(PARTS, "port_inventory")
    port_face(t, x0, y0, True)
    x0, y0, x1, y1 = reg(PARTS, "pipe_cu_v")
    gt.vline(t, x0, y0, y1, COPPER_L)
    gt.vline(t, x1, y0, y1, COPPER)
    gt.hline(t, x0, x1, y0 + 4, COPPER_D)
    x0, y0, x1, y1 = reg(PARTS, "pipe_cu_h")
    gt.hline(t, x0, x1, y0, COPPER_L)
    gt.hline(t, x0, x1, y1, COPPER)
    gt.vline(t, x0 + 3, y0, y1, COPPER_D)
    x0, y0, x1, y1 = reg(PARTS, "pipe_st_v")
    gt.vline(t, x0, y0, y1, S5)
    gt.vline(t, x1, y0, y1, S3)
    gt.hline(t, x0, x1, y0 + 4, S1)
    x0, y0, x1, y1 = reg(PARTS, "pipe_st_h")
    gt.hline(t, x0, x1, y0, S5)
    gt.hline(t, x0, x1, y1, S3)
    gt.vline(t, x0 + 3, y0, y1, S1)
    x0, y0, x1, y1 = reg(PARTS, "collar_side")
    for i, c in enumerate((AMBER, S4, S3, S2)):
        gt.hline(t, x0, x1, y0 + i, c)
    x0, y0, x1, y1 = reg(PARTS, "collar_side_v")
    for i, c in enumerate((AMBER, S4, S3, S2)):
        gt.vline(t, x0 + i, y0, y1, c)
    for key, light, dark in (("pipe_cu_end", COPPER_L, COPPER_D), ("pipe_st_end", S5, S1)):
        x0, y0, x1, y1 = reg(PARTS, key)
        gt.rect(t, x0, y0, x1, y1, dark)
        t.set(x0, y0, light)
    x0, y0, x1, y1 = reg(PARTS, "vent")
    gt.vent(t, x0, y0, x1, y1)
    for key, c in (("led_green", gt.LED_GREEN), ("led_amber", gt.LED_AMBER), ("led_red", gt.LED_RED), ("led_off", gt.LED_GREEN_D)):
        x0, y0, _, _ = reg(PARTS, key)
        t.set(x0, y0, c)
    x0, y0, _, _ = reg(PARTS, "bolt")
    gt.bolt(t, x0, y0)
    x0, y0, x1, y1 = reg(PARTS, "screen")
    gt.screen(t, rng, x0, y0, x1, y1)
    x0, y0, x1, y1 = reg(PARTS, "hazard")
    gt.hazard(t, x0, y0, x1, y1)


# --------------------------------------------------------------------------------------
# Assembleur (fiche 01)
# --------------------------------------------------------------------------------------
def assembler_head(t, rng):
    """Tête et façade : écran bleu à barre de progression ambre, pupitre (arête claire, touches, gros bouton ambre), trappe de
    sortie à poignée ambre, face du socle (arête, boulons, fente)."""
    gt.rect(t, 0, 0, 15, 15, S2)
    x0, y0, x1, y1 = reg(ASM_HEAD, "screen")
    gt.rect(t, x0, y0, x1, y1, gt.SCREEN_D)
    gt.box(t, x0, y0, x1, y1, INK)
    gt.hline(t, x0 + 1, x0 + 3, y0 + 1, gt.SCREEN_L)
    gt.hline(t, x0 + 1, x0 + 2, y0 + 2, AMBER)
    t.set(x0 + 3, y0 + 2, gt.SCREEN)
    t.set(x0 + 4, y0 + 2, gt.SCREEN)
    t.set(x1 - 1, y0 + 1, gt.SCREEN_G)
    x0, y0, x1, y1 = reg(ASM_HEAD, "pupitre_front")
    gt.hline(t, x0, x1, y0, S5)
    gt.hline(t, x0, x1, y0 + 1, S3)
    gt.hline(t, x0, x1, y0 + 2, S1)
    x0, y0, x1, y1 = reg(ASM_HEAD, "screen_edge")
    gt.rect(t, x0, y0, x1, y1, gt.SCREEN_D)
    t.set(x0, y0, INK)
    x0, y0, x1, y1 = reg(ASM_HEAD, "hatch_side")
    gt.rect(t, x0, y0, x1, y1, S2)
    x0, y0, x1, y1 = reg(ASM_HEAD, "hatch")
    gt.panel(t, x0, y0, x1, y1, S3, S5, S1)
    gt.hline(t, x0 + 1, x0 + 2, y0 + 1, INK)
    gt.hline(t, x0 + 1, x0 + 2, y0 + 2, AMBER)
    x0, y0, x1, y1 = reg(ASM_HEAD, "pupitre_side")
    gt.rect(t, x0, y0, x1, y1, S3)
    gt.hline(t, x0, x1, y0, S5)
    x0, y0, x1, y1 = reg(ASM_HEAD, "pupitre_top")
    gt.rect(t, x0, y0, x1, y1, S2)
    gt.hline(t, x0, x1, y0, S4)
    gt.hline(t, x0, x1, y1, S1)
    for dx in (1, 3, 5):
        t.set(x0 + dx, y0 + 2, S4)
    gt.rect(t, x0 + 7, y0 + 1, x0 + 8, y0 + 2, AMBER)
    t.set(x0 + 7, y0 + 1, AMBER_L)
    t.set(x0 + 8, y0 + 2, AMBER_D)
    x0, y0, x1, y1 = reg(ASM_HEAD, "socle_front")
    gt.rect(t, x0, y0, x1, y1, S2)
    gt.hline(t, x0, x1, y0, S4)
    gt.hline(t, x0, x1, y1, S1)
    gt.bolt(t, x0 + 1, y0 + 1)
    gt.bolt(t, x0 + 13, y0 + 1)
    gt.hline(t, x0 + 5, x0 + 10, y0 + 2, INK)


def assembler_cell(t, rng):
    """Cellule de travail : plan de travail à rainures en T (raccordable au joint : aucune ligne au rang 2), rive hachurée,
    chariot et bras ambre, outil à étincelle ionique, pièce en cours à point de soudure."""
    gt.rect(t, 0, 0, 15, 15, S3)
    x0, y0, x1, y1 = reg(ASM_CELL, "table_top")
    gt.rect(t, x0, y0, x1, y1, S3)
    gt.hline(t, x0, x1, y0, S4)
    gt.vline(t, x0, y0, y1, S4)
    gt.vline(t, x1, y0 + 1, y1, S1)
    gt.hline(t, x0 + 1, x1, y1, S1)
    for col in (x0 + 2, x0 + 7):
        gt.vline(t, col, y0 + 1, y1 - 1, INK)
    gt.rect(t, x0 + 3, y0 + 4, x0 + 6, y0 + 7, S2)
    t.set(x0 + 5, y0 + 6, gt.FIRE_D)
    t.set(x0 + 4, y0 + 6, gt.FIRE_D)
    t.set(x0 + 3, y0 + 2, S3)          # rang 2 : rien de plus que le plan (le joint des cases y passe)
    x0, y0, x1, y1 = reg(ASM_CELL, "table_side")
    gt.hazard(t, x0, y0, x1, y1, a=AMBER, b=INK)
    x0, y0, x1, y1 = reg(ASM_CELL, "carriage_side")
    gt.hline(t, x0, x1, y0, AMBER_L)
    gt.hline(t, x0, x1, y1, AMBER_D)
    x0, y0, x1, y1 = reg(ASM_CELL, "carriage_bottom")
    gt.rect(t, x0, y0, x1, y1, AMBER)
    gt.rect(t, x0 + 1, y0 + 1, x0 + 2, y0 + 2, INK)
    x0, y0, x1, y1 = reg(ASM_CELL, "arm_upper")
    gt.vline(t, x0, y0, y1, AMBER)
    gt.vline(t, x1, y0, y1, AMBER_D)
    x0, y0, x1, y1 = reg(ASM_CELL, "arm_fore")
    gt.rect(t, x0, y0, x1, y1, AMBER)
    t.set(x0, y0, AMBER_L)
    t.set(x1, y1, AMBER_D)
    x0, y0, x1, y1 = reg(ASM_CELL, "arm_tip")
    gt.rect(t, x0, y0, x1, y1, S3)
    t.set(x0, y0, S5)
    t.set(x0, y0 + 1, gt.ION_L)
    x0, y0, x1, y1 = reg(ASM_CELL, "part_top")
    gt.rect(t, x0, y0, x1, y1, S4)
    gt.hline(t, x0, x1, y0, S5)
    t.set(x0 + 3, y0 + 1, gt.FIRE_L)
    x0, y0, x1, y1 = reg(ASM_CELL, "part_side")
    gt.rect(t, x0, y0, x1, y1, S3)


TEXTURES = (
    (PANEL, machine_panel),
    (PANEL_PORT, machine_panel_port),
    (FRAME, machine_frame),
    (PARTS, machine_parts),
    (ASM_HEAD, assembler_head),
    (ASM_CELL, assembler_cell),
)

# Emplacements des gabarits -> texture (palier complet), par bloc.
SLOTS = {
    "assembler": {"panel": PANEL, "panel_port": PANEL_PORT, "frame": FRAME, "common": PARTS, "head": ASM_HEAD, "cell": ASM_CELL},
}
SIZES = {"assembler": (1, 1, 2)}
# Variantes (ORDRE §3 : même gabarit, d'autres textures) : bloc -> bloc dont elle reprend les gabarits et la maquette.
TEMPLATE_OF = {}


def templates_of(block):
    """Bloc qui porte les gabarits de {@code block} (lui-même, sauf pour une variante)."""
    return TEMPLATE_OF.get(block, block)


def block_state(block):
    """(propriété, valeurs, valeur de l'icône) de l'état visible du bloc (maquette de ses gabarits), ou None."""
    maquette = mm.load_maquette(templates_of(block))
    state = mm.maquette_state(maquette)
    if state is None:
        return None
    return state[0], state[1], mm.maquette_item_value(maquette)


# --------------------------------------------------------------------------------------
# Paliers
# --------------------------------------------------------------------------------------
def damaged(base, name):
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
    frame = gt.Tex()
    gt.construction_frame(frame, gt.rng_for("block/construction_frame"))
    out = {}
    for name, fn in TEXTURES:
        t = gt.Tex()
        fn(t, gt.rng_for("block/" + name))
        out[name] = t
        out[name + "_partial"] = gt.stage_partial(t, frame, name)
        out[name + "_damaged"] = damaged(t, name)
    return out


def check_regions():
    errors = []
    for tex, zones in REGIONS.items():
        items = list(zones.items())
        for key, (u0, v0, u1, v1) in items:
            if not (0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16):
                errors.append("%s/%s : zone hors de la texture" % (tex, key))
        for i in range(len(items)):
            for j in range(i + 1, len(items)):
                a, b = items[i][1], items[j][1]
                if a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]:
                    errors.append("%s : zones %s et %s se chevauchent" % (tex, items[i][0], items[j][0]))
    return errors


def validate(images):
    for name, im in images.items():
        if im.size != (16, 16):
            raise SystemExit("%s : taille %r" % (name, im.size))
        alphas = set(im.getpixel((x, y))[3] for y in range(16) for x in range(16))
        if not alphas <= {0, 255}:
            raise SystemExit("%s : alpha intermédiaire %r" % (name, sorted(alphas)))
        if not name.endswith("_partial") and alphas != {255}:
            raise SystemExit("%s : doit être opaque" % name)


def check_uv(block):
    """Chaque uv des gabarits du bloc (variantes d'état et _unlit compris ; ceux du modèle pour une variante) tombe dans une zone de
    la texture de son emplacement."""
    errors = []
    footprint = mm.Footprint(*SIZES[block])
    source = templates_of(block)
    for cell in footprint.cells():
        pattern = re.compile(r"template_%s_%s(_.+)?\.json$" % (re.escape(source), mm.cell_name(cell)))
        for file in sorted(os.listdir(MODELS)):
            match = pattern.match(file)
            if not match:
                continue
            suffix = match.group(1) or ""
            with open(os.path.join(MODELS, file), "r", encoding="utf-8") as fh:
                model = json.load(fh)
            for i, el in enumerate(model.get("elements", [])):
                for d, face in el.get("faces", {}).items():
                    slot = face.get("texture", "#")[1:]
                    tex = SLOTS[block].get(slot)
                    if tex is None or suffix.endswith("_frame"):
                        continue
                    u0, v0, u1, v1 = face["uv"]
                    lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                    if not any(r[0] <= lo_u and hi_u <= r[2] and r[1] <= lo_v and hi_v <= r[3] for r in REGIONS[tex].values()):
                        errors.append("%s %s #%d/%s : uv %r hors de toute zone de %s" % (block, mm.cell_name(cell) + suffix, i, d, face["uv"], tex))
    return errors


# --------------------------------------------------------------------------------------
# Planches : textures, six vues du bloc assemblé, vignette
# --------------------------------------------------------------------------------------
def build_sheet(images, path):
    s, pad, gap, lab = 8, 16, 12, 16
    tile = 16 * s
    names = [n for n, _ in TEXTURES]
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
            dr.text((x, y + tile + 2), n + " : " + title, fill=(16, 18, 25, 255), font=font)
    sheet.convert("RGB").save(path)


DIR_SHADE = {"up": 1.0, "down": 0.5, "north": 0.8, "south": 0.8, "west": 0.6, "east": 0.6}
NORMALS = {"north": (0, 0, -1), "south": (0, 0, 1), "west": (-1, 0, 0), "east": (1, 0, 0), "up": (0, 1, 0), "down": (0, -1, 0)}


def face_corners(frm, to, d):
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


def uv_corners(uv, rotation):
    """(t00, t10, t01) : coordonnées de texture des coins haut-gauche, haut-droit, bas-gauche de la face, rotation de face
    comprise (sens horaire de la texture)."""
    u0, v0, u1, v1 = uv
    corners = [(u0, v0), (u1, v0), (u1, v1), (u0, v1)]      # haut-gauche, haut-droit, bas-droit, bas-gauche (de la zone)
    k = (rotation // 90) % 4
    rot = corners[-k:] + corners[:-k] if k else corners
    return rot[0], rot[1], rot[3]


def assembled_faces(block, size, suffix=""):
    """Faces du bloc assemblé (gabarits de son modèle pour une variante ; {@code suffix} : état visible, variantes des cases qui en
    ont), textures du bloc."""
    footprint = mm.Footprint(*size)
    faces = []
    for cell in footprint.cells():
        path = mm.template_path(templates_of(block), cell)
        if suffix and os.path.isfile(mm.template_path(templates_of(block), cell, suffix)):
            path = mm.template_path(templates_of(block), cell, suffix)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as fh:
            model = json.load(fh)
        off = [16 * cell[a] for a in range(3)]
        for el in model.get("elements", []):
            rot = el.get("rotation")
            for d, face in el.get("faces", {}).items():
                p00, p10, p01 = (mm.rotate(p, rot) for p in face_corners(el["from"], el["to"], d))
                n = mm.rotate(NORMALS[d], dict(rot, origin=(0, 0, 0)) if rot else None)
                shift = lambda p: (p[0] + off[0], p[1] + off[1], p[2] + off[2])
                t00, t10, t01 = uv_corners(face["uv"], face.get("rotation", 0))
                shade = 1.0 if el.get("shade") is False else DIR_SHADE[d]
                faces.append((SLOTS[block][face["texture"][1:]], (t00, t10, t01), shift(p00), shift(p10), shift(p01), n, shade))
    return faces


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _norm(v):
    n = math.sqrt(_dot(v, v))
    return (v[0] / n, v[1] / n, v[2] / n)


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def render_view(faces, texpx, center, view_dir, up_hint, size, scale):
    d = _norm(view_dir)
    k = _dot(up_hint, d)
    u = _norm((up_hint[0] - k * d[0], up_hint[1] - k * d[1], up_hint[2] - k * d[2]))
    r = _cross(d, u)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    po = out.load()
    zbuf = [[1e9] * size for _ in range(size)]

    def proj(p):
        q = (p[0] - center[0], p[1] - center[1], p[2] - center[2])
        return (size / 2.0 + _dot(q, r) * scale, size / 2.0 - _dot(q, u) * scale, _dot(q, d))

    for tex, (t00, t10, t01), p00, p10, p01, n, shade in faces:
        if _dot(n, d) >= -1e-9:
            continue
        a00, a10, a01 = proj(p00), proj(p10), proj(p01)
        e1 = (a10[0] - a00[0], a10[1] - a00[1])
        e2 = (a01[0] - a00[0], a01[1] - a00[1])
        det = e1[0] * e2[1] - e1[1] * e2[0]
        if abs(det) < 1e-6:
            continue
        xs = (a00[0], a10[0], a01[0], a10[0] + a01[0] - a00[0])
        ys = (a00[1], a10[1], a01[1], a10[1] + a01[1] - a00[1])
        for py in range(max(0, int(min(ys))), min(size, int(max(ys)) + 1)):
            for px in range(max(0, int(min(xs))), min(size, int(max(xs)) + 1)):
                dx, dy = px + 0.5 - a00[0], py + 0.5 - a00[1]
                s = (dx * e2[1] - dy * e2[0]) / det
                t = (e1[0] * dy - e1[1] * dx) / det
                if not (0.0 <= s < 1.0 and 0.0 <= t < 1.0):
                    continue
                depth = a00[2] + s * (a10[2] - a00[2]) + t * (a01[2] - a00[2])
                if depth >= zbuf[py][px]:
                    continue
                tu = t00[0] + s * (t10[0] - t00[0]) + t * (t01[0] - t00[0])
                tv = t00[1] + s * (t10[1] - t00[1]) + t * (t01[1] - t00[1])
                c = texpx[tex][min(15, max(0, int(tu))), min(15, max(0, int(tv)))]
                if c[3] == 0:
                    continue
                zbuf[py][px] = depth
                po[px, py] = (int(c[0] * shade), int(c[1] * shade), int(c[2] * shade), 255)
    return out


VIEWS = (
    ("face (nord)", (0, 0, 1), (0, 1, 0)),
    ("3/4 avant (nord-est, dessus)", (-0.62, -0.55, 0.62), (0, 1, 0)),
    ("flanc est", (-1, 0, 0), (0, 1, 0)),
    ("dos (sud)", (0, 0, -1), (0, 1, 0)),
    ("3/4 arrière (sud-ouest, dessus)", (0.62, -0.55, -0.62), (0, 1, 0)),
    ("dessus (avant en haut)", (0, -1, 0), (0, 0, -1)),
)


def render_states(block, images, path):
    """Planche des états visibles : le bloc vu de 3/4 avant dans chaque valeur de son état (repos d'abord)."""
    prop, values, _ = block_state(block)
    size = SIZES[block]
    texpx = {n: images[n].load() for n, _ in TEXTURES}
    center = (8 * size[0], 8 * size[1], 8 * size[2])
    radius = 8.0 * math.sqrt(size[0] ** 2 + size[1] ** 2 + size[2] ** 2)
    view, pad, lab = 220, 12, 16
    scale = min(6.0, (view / 2.0 - 6) / radius)
    sheet = Image.new("RGBA", (len(values) * view + (len(values) + 1) * pad, view + lab + 2 * pad), (122, 122, 122, 255))
    dr = ImageDraw.Draw(sheet)
    font = ImageFont.load_default()
    for k, value in enumerate(values):
        suffix = "" if k == 0 else mm.state_suffix(prop, value)
        faces = assembled_faces(block, size, suffix)
        x = pad + k * (view + pad)
        sheet.alpha_composite(render_view(faces, texpx, center, (-0.45, -0.3, 0.84), (0, 1, 0), view, scale), (x, pad))
        dr.text((x, pad + view + 2), "%s=%s%s" % (prop, mm.state_text(value), " (repos)" if k == 0 else ""), fill=(16, 18, 25, 255),
                font=font)
    sheet.convert("RGB").save(path)


def render_block(block, images, path, vignette_path):
    size = SIZES[block]
    faces = assembled_faces(block, size)
    texpx = {n: images[n].load() for n, _ in TEXTURES}
    center = (8 * size[0], 8 * size[1], 8 * size[2])
    radius = 8.0 * math.sqrt(size[0] ** 2 + size[1] ** 2 + size[2] ** 2)     # demi-diagonale du bloc, en px de maquette
    view, cols, pad, lab = 300, 3, 12, 16
    scale = min(6.0, (view / 2.0 - 6) / radius)
    w = cols * view + (cols + 1) * pad
    h = 2 * (view + lab) + 3 * pad
    sheet = Image.new("RGBA", (w, h), (122, 122, 122, 255))
    dr = ImageDraw.Draw(sheet)
    font = ImageFont.load_default()
    for k, (label, view_dir, up_hint) in enumerate(VIEWS):
        x = pad + (k % cols) * (view + pad)
        y = pad + (k // cols) * (view + lab + pad)
        sheet.alpha_composite(render_view(faces, texpx, center, view_dir, up_hint, view, scale), (x, y))
        dr.text((x, y + view + 2), label, fill=(16, 18, 25, 255), font=font)
    sheet.convert("RGB").save(path)
    state = block_state(block)
    if state is not None and mm.state_text(state[2]) != mm.state_text(state[1][0]):
        faces = assembled_faces(block, size, mm.state_suffix(state[0], state[2]))      # l'icône montre l'état de l'icône
    big = render_view(faces, texpx, center, (-0.62, -0.55, 0.62), (0, 1, 0), 128, min(3.2, 64.0 / radius))
    small = big.resize((16, 16), Image.Resampling.LANCZOS)
    vign = Image.new("RGBA", (16 * 8 + 128 + 24, 136), (139, 139, 139, 255))
    vign.alpha_composite(small.resize((128, 128), Image.Resampling.NEAREST), (4, 4))
    vign.alpha_composite(big, (16 * 8 + 16, 4))
    vign.convert("RGB").save(vignette_path)


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Textures des modèles en relief (SpaceCraft).")
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--preview-dir", default=DEFAULT_PREVIEW_DIR)
    ap.add_argument("--block", nargs="*", default=sorted(SLOTS))
    args = ap.parse_args(argv)
    errors = check_regions()
    textures = build_textures()
    images = {name: t.image() for name, t in textures.items()}
    validate(images)
    os.makedirs(args.out, exist_ok=True)
    for name, im in images.items():
        im.save(os.path.join(args.out, name + ".png"))
    print("%d textures écrites dans %s" % (len(images), args.out))
    os.makedirs(args.preview_dir, exist_ok=True)
    sheet = os.path.join(args.preview_dir, "relief_textures_preview.png")
    build_sheet(images, sheet)
    print("Planche : " + sheet)
    for block in args.block:
        if not os.path.isfile(mm.template_path(templates_of(block), (0, 0, 0))):
            print("  %s : gabarits absents, contrôle et vues ignorés" % block)
            continue
        errors += check_uv(block)
        views = os.path.join(args.preview_dir, "%s_model_preview.png" % block)
        vignette = os.path.join(args.preview_dir, "%s_vignette.png" % block)
        render_block(block, images, views, vignette)
        print("Vues de %s : %s ; vignette : %s" % (block, views, vignette))
        if block_state(block) is not None:
            states = os.path.join(args.preview_dir, "%s_states_preview.png" % block)
            render_states(block, images, states)
            print("États de %s : %s" % (block, states))
    for e in errors:
        print("  ERREUR : " + e)
    print("Contrôle des zones et des uv : " + ("OK" if not errors else "%d erreur(s)" % len(errors)))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
