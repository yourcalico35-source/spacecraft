#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Comparaison de captures avant/après (docs/MULTICELL_L2_DESIGN.md §9, lot L2-3) : dossiers de captures de tests client
(build/run/clientGameTest/screenshots copiés), comparés image par image, RGBA exact.

Les captures sont appariées par leur nom sans le préfixe du compteur (« 0012_ » de takeScreenshot en vanilla, « frame_0012_ »
ou « compat_0012_ » de Shots.take) : le compteur change dès qu'un test ajoute ou retire une capture.

Deux modes.
- Paire (§9) : <avant> contre <après> ; le masque de bruit est l'ensemble des pixels qui diffèrent entre <avant> et <avant2>, deux
  passages du même code. Suffit quand le bruit du jeu retombe aux mêmes pixels d'un passage à l'autre.
- Série (--systematic) : n passages avant et n passages après, faits en alternance. Un pixel est **stable** s'il a la même valeur
  dans tous les passages avant et la même dans tous les passages après ; il est un **écart systématique** s'il est stable des deux
  côtés mais diffère d'un côté à l'autre. Un changement de rendu est déterministe : il apparaît ainsi ; le bruit du jeu (lumière qui
  se propage, chunks lointains, animations), qui change d'un passage à l'autre, rend le pixel instable. Ce critère s'affaiblit à
  mesure qu'on ajoute des passages (un pixel bruité dans un seul passage sort de la partie stable) ; d'où la contre-vérification :
  un pixel est un **écart disjoint** si l'ensemble de ses valeurs avant et celui de ses valeurs après, sur tous les passages, ne se
  rencontrent jamais (chaque passage avant diffère de chaque passage après en ce pixel). Un changement de rendu sous du bruit y
  tombe ; un bruit qui touche avant comme après sans changement de rendu n'y tombe pas. Un écart systématique est toujours
  disjoint. La part instable de chaque image est rapportée : au-delà de 1 %, l'absence d'écart systématique ne vaut que sur la
  partie stable ; l'absence d'écart disjoint vaut pour toute l'image.
Aucune tolérance d'amplitude : un écart d'un niveau sur un canal compte. Pour des passages comparables, le test qui capture fige
l'heure (« gamerule advance_time false » : « doDaylightCycle » est refusée en 26.1) et le scintillement de la lumière de bloc
(Shots.steadyBlockLight) ; ThrusterGallery et L2SceneClientGameTest le font.

Usage    : python -I -X utf8 tools/compare_screenshots.py <avant> <après> [--mask-from <avant2>] [--out <dossier>] [--only PRÉFIXE ...]
           python -I -X utf8 tools/compare_screenshots.py --systematic --before <a1> <a2> <a3> --after <b1> <b2> <b3> [--out <dossier>]
Exemple  : python -I -X utf8 tools/compare_screenshots.py build/l2/avant1 build/l2/apres --mask-from build/l2/avant2 --out build/l2/ecarts
Sortie   : tableau sur la sortie standard et dans <out>/ecarts.txt ; pour chaque capture qui diffère, <out>/<nom>.png : image après
           assombrie, écarts masqués (ou pixels instables) en jaune, écarts hors masque (ou systématiques) en rouge.
Retour   : 1 si aucune capture n'est comparée (dossier vide, captures restées dans un sous-dossier « screenshots », filtre --only
           trop étroit) ou si les dossiers n'ont pas tous le même ensemble de noms. Paire : 0 si aucun écart hors masque ; 1 si un
           écart hors masque, une taille différente ou un masque de plus de 1 % d'une image (scène à rendre plus déterministe).
           Série : 0 si aucun écart systématique ni disjoint ; 1 si l'un ou l'autre, ou une taille différente (une part instable de
           plus de 1 % est signalée et comptée, sans échec). 2 si un dossier est introuvable.
Tests    : python -I -X utf8 -m pytest tools/test_compare_screenshots.py (17 tests, dossiers et images synthétiques)
Dépend.  : Python 3.12, Pillow.
"""
import argparse
import os
import re
import sys

from PIL import Image, ImageChops

sys.dont_write_bytecode = True
PREFIX = re.compile(r"^(?:(?:frame|compat)_)?\d{4}_")
MAX_MASK = 0.01
MASKED = (255, 210, 0, 255)
OUTSIDE = (255, 0, 0, 255)


def shots(folder, only):
	"""Nom sans préfixe -> chemin, pour les PNG du dossier (filtrés par préfixe de nom si demandé)."""
	found = {}
	for entry in sorted(os.listdir(folder)):
		if not entry.lower().endswith(".png"):
			continue
		name = PREFIX.sub("", entry[:-4])
		if only and not any(name.startswith(p) for p in only):
			continue
		if name in found:
			raise SystemExit(f"{folder} : deux captures de même nom « {name} » ({os.path.basename(found[name])}, {entry})")
		found[name] = os.path.join(folder, entry)
	return found


def same_names(labelled):
	"""Écarts d'ensemble de noms entre les dossiers [(dossier, {nom: chemin})] : une remarque par dossier incomplet."""
	every = set()
	for _, found in labelled:
		every |= set(found)
	problems = []
	for folder, found in labelled:
		missing = sorted(every - set(found))
		if missing:
			shown = ", ".join(missing[:5]) + (f" (+{len(missing) - 5})" if len(missing) > 5 else "")
			problems.append(f"{folder} : {len(missing)} capture(s) présente(s) ailleurs mais absente(s) ici : {shown}")
	return problems


def nothing_compared(folders):
	"""Remarque quand aucune capture n'est comparée, avec la piste d'un sous-dossier « screenshots »."""
	nested = [folder for folder in folders if os.path.isdir(os.path.join(folder, "screenshots"))]
	hint = f" ; captures restées dans un sous-dossier « screenshots » ? ({', '.join(nested)})" if nested else ""
	return f"aucune capture comparée (aucun PNG commun à tous les dossiers, ou filtre --only trop étroit){hint}"


def differing(a, b):
	"""Masque en mode « L » (0 ou 255) des pixels dont au moins un canal RGBA diffère."""
	diff = ImageChops.difference(a, b)
	channels = diff.split()
	merged = channels[0]
	for channel in channels[1:]:
		merged = ImageChops.lighter(merged, channel)
	return merged.point(lambda v: 255 if v else 0).convert("L")


def count(mask):
	"""Pixels allumés d'un masque en mode « L » (0 ou 255)."""
	return mask.histogram()[255]


def picture(after, yellow, red):
	"""Image d'écart : <après> assombrie, pixels de <yellow> en jaune, de <red> en rouge."""
	base = Image.blend(Image.new("RGBA", after.size, (0, 0, 0, 255)), after, 0.35)
	if yellow is not None:
		base.paste(Image.new("RGBA", after.size, MASKED), (0, 0), yellow)
	base.paste(Image.new("RGBA", after.size, OUTSIDE), (0, 0), red)
	return base


def pair(args):
	before = shots(args.before, args.only)
	after = shots(args.after, args.only)
	before2 = shots(args.before2, args.only) if args.before2 else None
	labelled = [(args.before, before), (args.after, after)] + ([(args.before2, before2)] if before2 is not None else [])
	problems = same_names(labelled)
	rows = []
	common = set(before) & set(after) & (set(before2) if before2 is not None else set(before))
	for name in sorted(common):
		a = Image.open(before[name]).convert("RGBA")
		b = Image.open(after[name]).convert("RGBA")
		if a.size != b.size:
			problems.append(f"{name} : tailles différentes {a.size} et {b.size}")
			continue
		total = a.size[0] * a.size[1]
		diff = differing(a, b)
		noise = None
		if before2 is not None:
			a2 = Image.open(before2[name]).convert("RGBA")
			if a2.size != a.size:
				problems.append(f"{name} : tailles différentes {a.size} et {a2.size} (<avant2>)")
				continue
			noise = differing(a, a2)
		changed = count(diff)
		masked = count(ImageChops.multiply(diff, noise)) if noise is not None else 0
		outside = changed - masked
		share = count(noise) / total if noise is not None else 0.0
		rows.append((name, changed, masked, outside, f"{share:.3%}"))
		if outside:
			problems.append(f"{name} : {outside} pixels d'écart hors masque")
		if share > MAX_MASK:
			problems.append(f"{name} : masque de bruit de {share:.2%} de l'image (> {MAX_MASK:.0%}), scène à rendre déterministe")
		if args.out and changed:
			outside_mask = ImageChops.subtract(diff, noise) if noise is not None else diff
			yellow = ImageChops.multiply(diff, noise) if noise is not None else None
			picture(b, yellow, outside_mask).save(os.path.join(args.out, name + ".png"))
	if not rows:
		problems.append(nothing_compared([folder for folder, _ in labelled]))
	header = ("capture", "écarts", "masqués", "hors", "masque")
	total_line = f"{len(rows)} captures comparées, {sum(r[3] for r in rows)} pixels hors masque"
	return header, rows, total_line, problems, 1 if problems else 0


def series(args):
	befores = [shots(folder, args.only) for folder in args.before_series]
	afters = [shots(folder, args.only) for folder in args.after_series]
	labelled = list(zip(args.before_series + args.after_series, befores + afters))
	problems = same_names(labelled)
	names = set(befores[0])
	for found in befores[1:] + afters:
		names &= set(found)
	warnings = []
	unstable_shots = []
	rows = []
	for name in sorted(names):
		a = [Image.open(found[name]).convert("RGBA") for found in befores]
		b = [Image.open(found[name]).convert("RGBA") for found in afters]
		if len({image.size for image in a + b}) != 1:
			problems.append(f"{name} : tailles différentes {[image.size for image in a + b]}")
			continue
		total = a[0].size[0] * a[0].size[1]
		unstable = Image.new("L", a[0].size, 0)
		for group in (a, b):
			for other in group[1:]:
				unstable = ImageChops.lighter(unstable, differing(group[0], other))
		across = differing(a[0], b[0])
		systematic = ImageChops.subtract(across, unstable)
		# Disjoint : chaque passage avant diffère de chaque passage après en ce pixel (ET de tous les couples croisés).
		disjoint = across
		for i, before_image in enumerate(a):
			for j, after_image in enumerate(b):
				if i or j:
					disjoint = ImageChops.darker(disjoint, differing(before_image, after_image))
		count_systematic = count(systematic)
		count_disjoint = count(disjoint)
		share = count(unstable) / total
		rows.append((name, count(across), count(unstable), count_systematic, count_disjoint, f"{share:.3%}"))
		if count_systematic:
			problems.append(f"{name} : {count_systematic} pixels d'écart systématique")
		if count_disjoint > count_systematic:
			problems.append(f"{name} : {count_disjoint - count_systematic} pixels d'écart disjoint sous du bruit (valeurs avant et après "
				"jamais communes)")
		if share > MAX_MASK:
			unstable_shots.append(name)
			warnings.append(f"{name} : {share:.2%} de pixels instables (> {MAX_MASK:.0%}) : absence d'écart systématique prouvée sur la "
				"partie stable seulement")
		if args.out and (count(across) or count_disjoint):
			picture(b[0], ImageChops.multiply(across, unstable), disjoint).save(os.path.join(args.out, name + ".png"))
	if not rows:
		problems.append(nothing_compared(args.before_series + args.after_series))
	header = ("capture", "écarts 1/1", "instables", "systém.", "disjoints", "instable")
	total_line = (f"{len(rows)} captures comparées ({len(befores)} passages avant, {len(afters)} après), {sum(r[3] for r in rows)} pixels "
		f"systématiques, {sum(r[4] for r in rows)} disjoints, {len(unstable_shots)} capture(s) instable(s) au-delà de {MAX_MASK:.0%}")
	return header, rows, total_line, problems + warnings, 1 if problems else 0


def main():
	parser = argparse.ArgumentParser(description="Compare des captures avant/après, RGBA exact, hors du bruit du jeu.")
	parser.add_argument("before", nargs="?")
	parser.add_argument("after", nargs="?")
	parser.add_argument("--mask-from", dest="before2", help="second passage « avant » : ses écarts avec <avant> forment le masque")
	parser.add_argument("--systematic", action="store_true", help="série : écarts stables d'un côté comme de l'autre")
	parser.add_argument("--before", dest="before_series", nargs="+", default=[], help="série : dossiers des passages avant")
	parser.add_argument("--after", dest="after_series", nargs="+", default=[], help="série : dossiers des passages après")
	parser.add_argument("--out", help="dossier des images d'écart et du tableau")
	parser.add_argument("--only", nargs="*", default=[], help="ne comparer que les captures dont le nom commence ainsi")
	args = parser.parse_args()
	if args.systematic:
		if len(args.before_series) < 2 or len(args.after_series) < 2:
			parser.error("--systematic demande au moins deux dossiers après --before et deux après --after")
		folders = args.before_series + args.after_series
	else:
		if not args.before or not args.after:
			parser.error("deux dossiers <avant> <après> attendus (ou --systematic)")
		folders = [args.before, args.after] + ([args.before2] if args.before2 else [])
	for folder in folders:
		if not os.path.isdir(folder):
			print(f"Dossier introuvable : {folder}", file=sys.stderr)
			return 2
	if args.out:
		os.makedirs(args.out, exist_ok=True)
	header, rows, total_line, notes, code = series(args) if args.systematic else pair(args)

	width = max([len(r[0]) for r in rows] + [len(header[0])])
	lines = [f"{header[0]:<{width}}" + "".join(f"  {title:>10}" for title in header[1:])]
	for row in rows:
		lines.append(f"{row[0]:<{width}}" + "".join(f"  {value:>10}" for value in row[1:]))
	lines.append(f"{total_line}, {len(notes)} remarque(s)" + ("" if code == 0 else " : ÉCHEC"))
	lines.extend("  - " + note for note in notes)
	report = "\n".join(lines)
	print(report)
	if args.out:
		with open(os.path.join(args.out, "ecarts.txt"), "w", encoding="utf-8") as out:
			out.write(report + "\n")
	return code


if __name__ == "__main__":
	sys.exit(main())
