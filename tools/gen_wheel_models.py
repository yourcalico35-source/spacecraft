#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Générateur des gabarits de modèles des roues (WHEELS_DESIGN, lot R1) : les trois roues `template_wheel_1x1.json`,
`template_wheel_2x2.json`, `template_wheel_3x3.json`, le corps de la jambe `template_wheel_strut.json` et sa tige
`template_wheel_rod.json` (src/main/resources/assets/spacecraft/models/block/). Les fichiers sont versionnés : le script ne sert
qu'à les régénérer quand une dimension change (`python tools/gen_wheel_models.py`). Les textures viennent de
tools/wheel_textures.py (direction artistique : flancs 16/32/48 px, bande de roulement, atlas de la jambe).

Géométrie d'une roue (repère du modèle : case de 16, centre (8, 8, 8), axe de la roue le long de Z, flanc extérieur au sud ;
1 texel = 1 pixel de modèle sur les trois tailles) :
  * pneu à 8 facettes (1x1) ou 16 facettes (2x2, 3x3) d'apothème R = rayon (8, 16, 24 px). Un polygone régulier à 2n côtés
    est l'union de n barres plates [-R, R] x [-c, c], c = R·tan(90°/n), tournées de k·180°/n autour de l'axe : les deux
    extrémités de chaque barre sont exactement deux facettes. Seules ces extrémités (bande de roulement) sont dessinées : les
    flancs sont deux plans, les grandes faces intérieures des barres n'ont pas de face ;
  * bande de roulement : texture `wheel_tread` (u = largeur, v = circonférence, période 8 px), fenêtre de largeur [4,12] /
    [2,14] / [0,16] selon la taille, de 0 à la longueur d'une facette en v (un crampon entier par facette) ; les facettes
    « ouest » de chaque barre ont leur v inversé pour que le chevron tourne dans le même sens tout autour de la roue ;
  * flancs : un plan sans épaisseur par côté (texture `wheel_side_NxN` entière, découpée en disque par son alpha), ombrage
    peint (`shade: false`), décalé de 0,02 px vers l'extérieur contre le z-fighting ;
  * moyeu en relief : une boîte de 1,5 px sur chaque flanc, texturée par le centre du flanc (fenêtre de 4, 6, 8 texels), ses
    côtés par un pixel de la lèvre de jante.
Éléments : coordonnées de -16 à 32 (le flanc 3x3, 48 px, tient juste : 8 ± 24) ; la rotation d'élément accepte n'importe quel
angle autour d'un axe (CuboidModelElement, 26.1).

La jambe est un télescope : le corps (6x6 px, fixé au carter) et la tige (4x4 px, qui coulisse dedans et suit la roue) sont
deux colonnes de 16 px étirées en Y par le rendu, comme le tube du piston.
"""
import json
import math
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft", "models", "block")

# taille : (rayon = apothème en px, largeur de la bande en px, barres, colonnes de la bande de roulement lues en u,
#           taille de la texture de flanc en texels, fenêtre du moyeu en texels, pixel de la lèvre en texels)
SIZES = {
    "1x1": dict(radius=8.0, width=8.0, strips=4, cols=(4, 12), tex=16, hub=(6, 10), lip=(7, 3)),
    "2x2": dict(radius=16.0, width=12.0, strips=8, cols=(2, 14), tex=32, hub=(13, 19), lip=(15, 7)),
    "3x3": dict(radius=24.0, width=16.0, strips=8, cols=(0, 16), tex=48, hub=(20, 28), lip=(23, 11)),
}
FLANK_OFFSET = 0.02
HUB_THICKNESS = 1.5


def num(value):
    return round(value, 4)


def face(texture, uv, **extra):
    data = {"uv": [num(v) for v in uv], "texture": texture}
    data.update(extra)
    return data


def strip(spec, index):
    """Barre `index` : plate, tournée de index·180°/n autour de l'axe Z passant par (8, 8)."""
    a = spec["radius"]
    n = spec["strips"]
    c = a * math.tan(math.radians(90.0 / n))
    facet = 2.0 * c
    z0 = 8.0 - spec["width"] / 2.0
    z1 = 8.0 + spec["width"] / 2.0
    c0, c1 = spec["cols"]
    return {
        "from": [num(8.0 - a), num(8.0 - c), num(z0)],
        "to": [num(8.0 + a), num(8.0 + c), num(z1)],
        "rotation": {"angle": num(index * 180.0 / n), "axis": "z", "origin": [8, 8, 8]},
        "faces": {
            "east": face("#tread", (c0, 0, c1, facet)),
            "west": face("#tread", (c0, facet, c1, 0)),
        },
    }


def flank(spec, outside):
    """Plan sans épaisseur du flanc extérieur (face sud) ou intérieur (face nord)."""
    a = spec["radius"]
    z = 8.0 + spec["width"] / 2.0 + FLANK_OFFSET if outside else 8.0 - spec["width"] / 2.0 - FLANK_OFFSET
    return {
        "from": [num(8.0 - a), num(8.0 - a), num(z)],
        "to": [num(8.0 + a), num(8.0 + a), num(z)],
        "shade": False,
        "faces": {("south" if outside else "north"): face("#side", (0, 0, 16, 16))},
    }


def hub(spec, outside):
    """Moyeu en relief : face avant = centre du flanc, côtés = un pixel de la lèvre de jante."""
    tex = spec["tex"]
    lo, hi = (v * 16.0 / tex for v in spec["hub"])
    half = (spec["hub"][1] - spec["hub"][0]) / 2.0
    lip_u, lip_v = spec["lip"]
    texel = 16.0 / tex
    lip = (lip_u * texel, lip_v * texel, (lip_u + 1) * texel, (lip_v + 1) * texel)
    base = 8.0 + spec["width"] / 2.0 + FLANK_OFFSET if outside else 8.0 - spec["width"] / 2.0 - FLANK_OFFSET
    z0, z1 = (base, base + HUB_THICKNESS) if outside else (base - HUB_THICKNESS, base)
    faces = {("south" if outside else "north"): face("#side", (lo, lo, hi, hi))}
    for side in ("east", "west", "up", "down"):
        faces[side] = face("#side", lip)
    return {
        "from": [num(8.0 - half), num(8.0 - half), num(z0)],
        "to": [num(8.0 + half), num(8.0 + half), num(z1)],
        "shade": False,
        "faces": faces,
    }


def wheel_model(size):
    spec = SIZES[size]
    elements = [strip(spec, index) for index in range(spec["strips"])]
    elements += [flank(spec, True), flank(spec, False), hub(spec, True), hub(spec, False)]
    return {
        "parent": "minecraft:block/block",
        "textures": {"particle": "#side"},
        "elements": elements,
    }


def column(name, lo, hi, side_uv, cap_uv):
    """Colonne de 16 px de haut entre les coordonnées lo et hi (X et Z), étirée selon Y par le rendu."""
    side = face("#strut", side_uv)
    cap = face("#strut", cap_uv)
    return {
        "parent": "minecraft:block/block",
        "textures": {"particle": "#strut"},
        "elements": [{
            "from": [lo, 0, lo],
            "to": [hi, 16, hi],
            "faces": {"north": side, "south": side, "east": side, "west": side, "up": cap, "down": cap},
        }],
    }


def write(name, model):
    path = os.path.join(OUT, name + ".json")
    text = json.dumps(model, indent="\t")
    # Tableaux de nombres sur une ligne (comme les autres gabarits écrits à la main).
    text = re.sub(r"\[\s+([^\[\]{}]*?)\s+\]", lambda m: "[" + re.sub(r",\s+", ", ", m.group(1)) + "]", text)
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text + "\n")
    print("  " + os.path.relpath(path, ROOT).replace(os.sep, "/"))


def main():
    os.makedirs(OUT, exist_ok=True)
    for size in SIZES:
        write("template_wheel_" + size, wheel_model(size))
    # Corps d'amortisseur 6x6 (atlas u 4..10, couvercle u 10..16 v 0..6) et tige chromée 4x4 (u 0..4, bout u 10..14 v 6..10).
    write("template_wheel_strut", column("strut", 5, 11, (4, 0, 10, 16), (10, 0, 16, 6)))
    write("template_wheel_rod", column("rod", 6, 10, (0, 0, 4, 16), (10, 6, 14, 10)))


if __name__ == "__main__":
    main()
