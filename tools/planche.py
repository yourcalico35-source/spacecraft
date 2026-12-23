#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Planche de validation d'un bloc (docs/REFONTE_BLOCS_PLAN.md, lot A6) : assemble l'image d'inspiration, les rendus Blockbench et les
captures en jeu en une seule image légendée, écrite dans build/planches/<nom>.png (hors dépôt : non commitée).

Chaque vignette est « chemin » ou « chemin::titre ». Les petites images (textures 16, 32, 64 texels) sont agrandies d'un facteur
entier au plus proche voisin pour garder les pixels nets ; les autres (rendus, captures) sont réduites en gardant leur rapport.

Usage    : python -I -X utf8 tools/planche.py <nom> [--titre TEXTE] [--cols N] [--cell PX] [--out FICHIER] vignette [vignette ...]
           python -I -X utf8 tools/planche.py materials     planche de contrôle des matières se_* (build/planches/materiaux_se.png),
                                                            avec des textures de propulseurs validés à côté pour comparer la patine
Exemple  : python -I -X utf8 tools/planche.py survival_kit --titre "Kit de survie" \\
               docs/models/inspiration/survival_kit.png::Inspiration build/blockbench/kit.png::Rendu "capture.png::En jeu"
Dépend.  : Python 3.12, Pillow.
"""
import argparse
import os
import sys

from PIL import Image, ImageDraw, ImageFont

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)   # avec « python -I », le dossier du script n'est pas dans sys.path
ROOT = os.path.dirname(HERE)
OUT_DIR = os.path.join(ROOT, "build", "planches")
TEXTURES = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft", "textures", "block")

BG = (28, 30, 34)
PANEL = (44, 47, 53)
TEXT = (226, 229, 233)
SUB = (150, 156, 164)

MATERIALS = ("plate", "dark", "chrome", "copper", "hazard", "grate", "vent", "port")
# Textures de propulseurs validés, pour comparer la patine : (fichier sans suffixe, légende).
REFERENCES = (("large_ion_thruster_shell", "propulseur : tôle"), ("large_ion_thruster_dark", "propulseur : anthr."),
              ("large_ion_thruster_chrome", "propulseur : chrome"),
              ("hydrogen_thruster_copper", "propulseur : cuivre"))


def load_font(size):
    for name in ("segoeui.ttf", "arial.ttf", "DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default()


def fit(img, cell):
    """Image mise à la taille de la vignette : agrandissement entier au plus proche voisin pour les textures, réduction sinon."""
    w, h = img.size
    if max(w, h) <= 64:
        k = max(1, cell // max(w, h))
        return img.resize((w * k, h * k), Image.NEAREST)
    k = cell / max(w, h)
    return img.resize((max(1, round(w * k)), max(1, round(h * k))), Image.LANCZOS)


def split_item(spec):
    path, _, title = spec.partition("::")
    return path, title or os.path.splitext(os.path.basename(path))[0]


def build(items, title="", cols=3, cell=256):
    """items : liste de (chemin, titre). Renvoie l'image de la planche (RGB)."""
    if not items:
        raise SystemExit("aucune vignette")
    cols = max(1, min(cols, len(items)))
    rows = (len(items) + cols - 1) // cols
    pad, cap = 16, 30
    head = 56 if title else pad
    font, small = load_font(18), load_font(14)
    width = pad + cols * (cell + pad)
    height = head + rows * (cell + cap + pad)
    sheet = Image.new("RGB", (width, height), BG)
    d = ImageDraw.Draw(sheet)
    if title:
        d.text((pad, 14), title, font=load_font(26), fill=TEXT)
    for n, (path, caption) in enumerate(items):
        x = pad + (n % cols) * (cell + pad)
        y = head + (n // cols) * (cell + cap + pad)
        d.rectangle((x, y, x + cell - 1, y + cell + cap - 1), fill=PANEL)
        if os.path.isfile(path):
            img = Image.open(path).convert("RGBA")
            img = fit(img, cell)
            back = Image.new("RGBA", img.size, PANEL + (255,))
            back.alpha_composite(img)
            sheet.paste(back.convert("RGB"), (x + (cell - img.width) // 2, y + (cell - img.height) // 2))
        else:
            d.text((x + 8, y + cell // 2), "introuvable :\n" + path, font=small, fill=SUB)
        d.text((x + 8, y + cell + 5), caption, font=font if cell >= 200 else small, fill=TEXT)
    return sheet


def materials_items():
    items = []
    for m in MATERIALS:
        base = os.path.join(TEXTURES, "se_" + m)
        items += [(base + ".png", "se_" + m), (base + "_partial.png", "se_%s, partiel" % m),
                  (base + "_damaged.png", "se_%s, endommagé" % m)]
    for ref, label in REFERENCES:
        base = os.path.join(TEXTURES, ref)
        items += [(base + ".png", label), (base + "_partial.png", label + ", partiel"), (base + "_damaged.png", label + ", endomm.")]
    return items


def main(argv):
    ap = argparse.ArgumentParser(description="Planche légendée d'inspiration, de rendus Blockbench et de captures.")
    ap.add_argument("nom", help="nom de la planche (build/planches/<nom>.png) ou « materials »")
    ap.add_argument("vignettes", nargs="*", help="chemin ou chemin::titre")
    ap.add_argument("--titre", default="", help="titre de la planche")
    ap.add_argument("--cols", type=int, default=3)
    ap.add_argument("--cell", type=int, default=256, help="côté d'une vignette en pixels")
    ap.add_argument("--out", help="fichier de sortie (défaut build/planches/<nom>.png)")
    args = ap.parse_args(argv)
    if args.nom == "materials":
        items, title, name, cell = materials_items(), args.titre or "Matières communes se_* et propulseurs validés", "materiaux_se", max(args.cell, 288)
    else:
        items, title, name, cell = [split_item(v) for v in args.vignettes], args.titre or args.nom, args.nom, args.cell
    out = args.out or os.path.join(OUT_DIR, name + ".png")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    build(items, title, args.cols, cell).save(out)
    print(out)


if __name__ == "__main__":
    main(sys.argv[1:])
