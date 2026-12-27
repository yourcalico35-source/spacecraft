#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Retouches des paliers partiel et endommagé, tous blocs confondus. Une seule fonction à appeler après write_set :

    corriger_paliers(bloc, dossier)      remplace les PNG _partial et _damaged retouchés, renvoie leurs noms
    palier(bloc, role, suffixe)          la texture attendue (Tex) : à employer dans les tests qui comparent les PNG au générateur

Les textures finies ne passent jamais par ici.

Pourquoi : stage_partial et stage_damaged tirent leurs motifs du nom de la texture, sans connaître les zones. Sur une pièce ronde, le même
pan revient 4 à 16 fois. Une fissure y devient un collier, un treillis un moulin ; et quand les pans se superposent dans un même plan
(bouts de prismes), le motif scintille.
Règles : une zone unie reste unie ; en chantier, une pièce ronde est de l'acier brut, pas encore peint ; un pan répété abîmé ne reçoit que
de la suie, sans fissure ; la fissure va sur une pièce unique, donc d'un seul côté.

Dépend.  : tools/art_common.py et les modules de famille (BLOCK_ZONES, BLOCK_ROLES). Les familles « énergie » et « propulsion » gardent leurs
           propres retouches, appelées d'ici.
"""
import importlib
import os

from art_common import *   # noqa: F401,F403

NS = "block_art"
FAMILLES = ("art_armes", "art_gaz", "art_logique", "art_meca", "art_transport", "art_vie", "art_pilotage")
DELEGUES = ("art_energie", "art_propulsion")
SUIE = (34, 27, 24)
# Acier brut : les gris du treillis de chantier (construction_frame), du creux à l'arête
BRUT = ((0.0, (36, 40, 49)), (0.3, (66, 73, 86)), (0.62, (100, 108, 121)), (0.85, (126, 134, 146)), (1.0, (146, 153, 164)))


# --------------------------------------------------------------------------------------
# Traitements d'une zone : fn(zone à écrire, même zone de la texture finie, tirage)
# --------------------------------------------------------------------------------------
def pose(o, f, r):
    """La zone reprend la texture finie : pièce posée, ou pièce épargnée."""
    o.fill(lambda i, j: f.t.get(f.x0 + i, f.y0 + j))


def brut(o, f, r):
    """Pièce en acier brut : même dessin, sans peinture. Deux texels égaux le restent, donc rien ne scintille."""
    def px(i, j):
        c = f.t.get(f.x0 + i, f.y0 + j)
        return ramp(BRUT, (0.3 * c[0] + 0.59 * c[1] + 0.11 * c[2]) / 236.0)
    o.fill(px)


def brut_uni(o, f, r):
    """Acier brut d'un seul ton : bouts de pièces qui se croisent dans un même plan."""
    o.fill(lambda i, j: ramp(BRUT, 0.55))


def absent(o, f, r):
    """Pièce pas encore posée : zone transparente (palier partiel seulement, texture à découpe comme le treillis)."""
    o.fill(lambda i, j: (0, 0, 0, 0))


def eteint(k=0.62):
    """Verre ou lueur sans courant : même teinte, assombrie."""
    return lambda o, f, r: o.fill(lambda i, j: mix(f.t.get(f.x0 + i, f.y0 + j), (30, 33, 40), k))


def terni(k):
    """Encrassé d'un seul ton (disques faits de pans superposés)."""
    return lambda o, f, r: o.fill(lambda i, j: mix(f.t.get(f.x0 + i, f.y0 + j), SUIE, k))


def suie(force, part=0.5, bas=False, deux=False):
    """Coulure de suie depuis le haut de la zone (ou le bas, ou les deux bouts), sur une part de sa hauteur. Le bord ondule avec la
    période du pan : les pans voisins se raccordent, le tour se lit comme une seule brûlure."""
    def fn(o, f, r):
        pose(o, f, r)
        for cote in ((False, True) if deux else (bas,)):
            p1, p2 = r.uniform(0, 2 * math.pi), r.uniform(0, 2 * math.pi)
            for i in range(o.w):
                a = 2 * math.pi * i / o.w
                haut = max(1.0, part * o.h * (0.78 + 0.18 * math.sin(a + p1) + 0.1 * math.sin(2 * a + p2)))
                for j in range(min(o.h, int(math.ceil(haut)))):
                    k = force * max(0.0, 1 - j / haut) ** 0.7 * r.uniform(0.88, 1.08)
                    o.blend(i, o.h - 1 - j if cote else j, SUIE, max(0.0, min(0.9, k)))
    return fn


def fissure(di, dj, n, pas, debut=(0.5, 0.0), teinte=(24, 22, 22)):
    """Une seule fissure, pour une pièce unique : part de debut (fractions de la zone), n texels, suie légère autour. pas : suite de
    décalages en travers, lue en boucle. teinte : sombre sur une pièce claire, claire sur un verre sombre."""
    def fn(o, f, r):
        pose(o, f, r)
        x, y = int(debut[0] * (o.w - 1)), int(debut[1] * (o.h - 1))
        trace = []
        for q in range(n):
            trace.append((x, y))
            e = pas[q % len(pas)]
            x, y = (x + e, y + dj) if dj else (x + di, y + e)
        for a, b in trace:
            for u, v in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                if 0 <= a + u < o.w and 0 <= b + v < o.h and (a + u, b + v) not in trace:
                    o.blend(a + u, b + v, SUIE, 0.28)
        for a, b in trace:
            if 0 <= a < o.w and 0 <= b < o.h:
                o.set(a, b, teinte)
    return fn


def caisson(coins, clair, sombre):
    """Lance-missiles : le bout des pans coupés et les coins de la façade sont dans le même plan, avec les mêmes deux couleurs."""
    armes = importlib.import_module("art_armes")
    return lambda o, f, r: armes.ml_coins(o, clair, sombre, sombre) if coins else armes.ml_flat(o, clair, sombre)


def meme(zones, fn):
    return {z: fn for z in zones.split()}


BRUT_CLAIR, BRUT_SOMBRE = (ramp(BRUT, (0.3 * c[0] + 0.59 * c[1] + 0.11 * c[2]) / 236.0) for c in (LI_L, ANTH_D))

# (bloc, rôle, palier) -> {zone: traitement}. Une zone absente garde le dérivé standard.
PALIERS = {
    # ---- capteur : platine, dôme et collerette en acier brut ; abîmé, un tour encrassé et une seule fissure, dans la lentille
    ("sensor", "disc", "_partial"): meme("plate_flat dome_flat nose_flat ring_off_flat", brut),
    ("sensor", "eye", "_partial"): {**meme("dome claw claw_side claw_tip ring_off", brut), "lens_off": pose, "lens_side": pose},
    ("sensor", "disc", "_damaged"): {"plate_flat": terni(0.2), "ring_off_flat": terni(0.25), "dome_flat": terni(0.15), "nose_flat": pose},
    ("sensor", "eye", "_damaged"): {"ring_on_flat": terni(0.22), **meme("claw claw_side claw_tip", suie(0.4, 0.5)), "ring_on": terni(0.22),
                                    "lens_on": fissure(1, 0, 6, (0, -1, 0, -1, -1), (0, 0.55)), "lens_off": fissure(1, 0, 6, (0, -1, 0, -1, -1), (0, 0.55))},
    # ---- bloc de fusion : griffes pas encore posées ; abîmé, griffes noircies sans fissure
    ("merge_block", "claw", "_partial"): {**meme("front outer flank jaw off on", absent), "dial": brut},
    ("merge_block", "claw", "_damaged"): {"front": suie(0.55, 0.7), "outer": suie(0.5, 0.5), "flank": suie(0.5, 0.5), "jaw": pose, "dial": pose, "on": pose,
                                          "off": pose},
    # ---- balise
    ("beacon", "phare", "_partial"): {"bout": brut, "verre": eteint(), "temoin": eteint()},
    ("beacon", "phare", "_damaged"): {"bout": terni(0.18), "verre": suie(0.6, 0.45, bas=True), "temoin": pose},
    # ---- générateur de gravité
    ("gravity_generator", "noyau", "_partial"): {**meme("pan pole filet", eteint(0.7)), "revers": pose},
    ("gravity_generator", "noyau", "_damaged"): {"pan": terni(0.3), "pole": terni(0.3), "filet": pose, "revers": pose},
    ("gravity_generator", "plateau", "_partial"): meme("bague bague_bord amortisseur", brut),
    ("gravity_generator", "plateau", "_damaged"): {"face": terni(0.2), "puits": suie(0.6, 0.8, bas=True), "bras": suie(0.5, 0.35, bas=True), "chant": suie(0.4, 0.6)},
    # ---- tourelles : couronne unie sous la tête
    ("missile_turret", "base", "_partial"): meme("flat gear", brut),
    ("missile_turret", "base", "_damaged"): {"flat": terni(0.22), "gear": suie(0.5, 0.8, bas=True)},
    ("gatling_turret", "base", "_partial"): meme("flat gear", brut),
    ("gatling_turret", "base", "_damaged"): {"flat": terni(0.22), "gear": suie(0.5, 0.8, bas=True)},
    # ---- gatling fixe
    ("gatling_gun", "barrel", "_partial"): meme("disk side bore ring shell", brut),
    ("gatling_gun", "barrel", "_damaged"): {"disk": terni(0.22), "side": suie(0.6, 0.4), "ring": pose, "bore": pose, "shell": pose},
    # ---- connecteur
    ("connector", "ring", "_partial"): {**meme("front flank back barrel bore", brut), "off": eteint(0.45)},
    ("connector", "ring", "_damaged"): {"front": pose, "back": pose, "off": pose, "amber": pose, "green": pose, "flank": suie(0.5, 0.6), "bore": suie(0.45, 0.5, bas=True),
                                        "barrel": suie(0.5, 0.4, bas=True)},
    # ---- meuleuse
    ("ship_grinder", "guard", "_partial"): meme("side rim", brut),
    ("ship_grinder", "guard", "_damaged"): {"side": terni(0.2), "rim": suie(0.35, 0.8)},
    ("ship_grinder", "disc", "_partial"): meme("face rim hub motor", brut),
    ("ship_grinder", "disc", "_damaged"): {"face": terni(0.16), "rim": pose, "motor": pose, "hub": pose},
    # ---- générateur O2/H2
    ("oxygen_hydrogen_generator", "hopper", "_partial"): meme("flat collar cone_edge", brut),
    ("oxygen_hydrogen_generator", "hopper", "_damaged"): {"flat": terni(0.25), "cone": suie(0.45, 0.35, bas=True), "collar": pose},
    ("oxygen_hydrogen_generator", "cell", "_partial"): meme("bottle_o2 bottle_h2 cap_o2 cap_h2", brut),
    ("oxygen_hydrogen_generator", "cell", "_damaged"): {"cap_o2": terni(0.18), "cap_h2": terni(0.18), "bottle_o2": suie(0.55, 0.45, bas=True),
                                                        "bottle_h2": suie(0.55, 0.45, bas=True)},
    # ---- minuteur
    ("timer_block", "dial", "_partial"): meme("flat hand hand_edge", brut),
    ("timer_block", "bezel", "_partial"): meme("face out in", brut),
    ("timer_block", "dial", "_damaged"): {"flat": terni(0.2)},
    ("timer_block", "bezel", "_damaged"): {"face": pose, "out": suie(0.5, 0.8), "in": pose, "crown": pose},
    # ---- contrôleur d'événements
    ("event_controller", "quadrant", "_partial"): meme("face out in", brut),
    # ---- réservoir d'oxygène
    ("oxygen_tank", "fittings", "_partial"): meme("wheel_flat wheel_edge spokes", brut),
    ("oxygen_tank", "fittings", "_damaged"): {"wheel_flat": terni(0.2), "wheel_edge": terni(0.2), "leg": suie(0.5, 0.45, bas=True)},
    ("oxygen_tank", "shell", "_partial"): meme("ring_flat ring dome dome_edge", brut),
    ("oxygen_tank", "shell", "_damaged"): {"ring_flat": terni(0.2), "ring": pose},
    # ---- gyroscope : boule posée, anneaux encore bruts
    ("gyroscope", "monture", "_partial"): meme("gradue quart jante sombre sombre_bord moteur_bout", brut),
    ("gyroscope", "monture", "_damaged"): meme("gradue quart jante", pose),
    ("gyroscope", "boule", "_partial"): meme("horizon ciel sol fuseau", pose),
    # ---- soudeuse
    ("ship_welder", "torch", "_partial"): meme("step_end ring_end step ring lip nozzle body", brut),
    ("ship_welder", "torch", "_damaged"): {"step_end": terni(0.2), "step": suie(0.5, 0.6), "ring_end": pose, "nozzle": pose, "throat": pose, "body": suie(0.4, 0.3, bas=True)},
    ("ship_welder", "bottle", "_partial"): meme("neck red_end blue_end red blue", brut),
    ("ship_welder", "bottle", "_damaged"): {"neck": pose, "red_end": terni(0.18), "blue_end": terni(0.18), "red": suie(0.5, 0.4, bas=True), "blue": suie(0.5, 0.4, bas=True)},
    # ---- têtes de charnière et de rotor
    ("hinge_head", "knuckle", "_partial"): meme("pan cap cap_side", brut),
    ("hinge_head", "ring", "_partial"): meme("face", brut),
    ("hinge_head", "knuckle", "_damaged"): {"cap": terni(0.2), "cap_side": terni(0.2), "pan": suie(0.4, 0.5)},
    ("hinge_head", "ring", "_damaged"): {"face": terni(0.18)},
    ("rotor_head", "plate", "_partial"): meme("face under pan", brut),
    ("rotor_head", "plate", "_damaged"): {"face": terni(0.18), "under": terni(0.2), "pan": suie(0.4, 0.5, bas=True)},
    # ---- éclairage intérieur : la fissure va sur la lentille (dessus et dessous), pas sur les huit pans
    ("interior_light", "lueur", "_damaged"): {"pan_on": suie(0.5, 0.3, bas=True), "pan_off": suie(0.5, 0.3, bas=True)},
    # ---- caméra
    ("camera", "viseur", "_damaged"): {"levre": pose, "bague": suie(0.55, 0.9, bas=True), "bague_dedans": pose, "fut": suie(0.45, 0.35, bas=True),
                                       "lentille": fissure(0, 1, 8, (1, 0, 1, 0, 0, 1, 0), (0.62, 0.05), (172, 190, 210))},
    # ---- moteur à hydrogène : bouts du collecteur d'échappement, bouts des deux rangs de cylindres
    ("hydrogen_engine", "block", "_partial"): {"bank_end": brut_uni},
    ("hydrogen_engine", "cooler", "_partial"): {"pipe_cap": pose},
    ("hydrogen_engine", "cooler", "_damaged"): {"pipe_cap": pose},
    # ---- lance-missiles : coins de la façade
    ("missile_launcher", "tube", "_partial"): {"flat": caisson(False, BRUT_CLAIR, BRUT_SOMBRE)},
    ("missile_launcher", "pod", "_partial"): {"face": caisson(True, BRUT_CLAIR, BRUT_SOMBRE)},
    ("missile_launcher", "tube", "_damaged"): {"flat": pose},
    ("missile_launcher", "pod", "_damaged"): {"face": caisson(True, LI_L, ANTH_D)},
}


def famille(bloc, noms=FAMILLES):
    """Module qui peint le bloc, ou None."""
    for nom in noms:
        try:
            mod = importlib.import_module(nom)
        except ModuleNotFoundError as e:
            if e.name != nom:
                raise
            continue                                                # famille pas encore installée
        if bloc in mod.BLOCK_ROLES:
            return mod
    return None


def palier(bloc, role, suffixe, fini=None):
    """Texture dérivée d'un rôle : le dérivé standard du mod, puis sa retouche s'il y en a une. suffixe : "_partial" ou "_damaged"."""
    autre = famille(bloc, DELEGUES)
    if autre:
        if not hasattr(autre, "palier"):
            raise ValueError("%s : retouches faites sur les PNG par %s.corriger_paliers, à comparer dans un dossier" % (bloc, autre.__name__))
        return autre.palier(bloc, role, suffixe)
    nom = bloc + "_" + role
    mod = famille(bloc)
    if mod is None:
        raise ValueError("%s : aucun module de famille ne le peint" % bloc)
    fini = fini or mod.BLOCK_ROLES[bloc]()[role](nom)
    out = (stage_partial if suffixe == "_partial" else stage_damaged)(fini, nom, NS)
    for z, fn in PALIERS.get((bloc, role, suffixe), {}).items():
        o, f = (AtZone(t, role, z, mod.BLOCK_ZONES[bloc]) for t in (out, fini))
        fn(o, f, rng_for("retouche%s/%s/%s" % (suffixe, nom, z), NS))
    return out


def corriger_paliers(bloc, dossier):
    """À appeler juste après write_set(bloc, …, out_dir=dossier), qui n'écrit que les dérivés standards : remplace les PNG retouchés.
    Rejouable sans effet cumulé. Renvoie les noms écrits (liste vide : rien à reprendre)."""
    autre = famille(bloc, DELEGUES)
    if autre:
        return autre.corriger_paliers(bloc, dossier)
    noms = []
    for b, role, suffixe in PALIERS:
        if b == bloc:
            noms.append("%s_%s%s" % (b, role, suffixe))
            palier(b, role, suffixe).image().save(os.path.join(dossier, noms[-1] + ".png"))
    return noms


if __name__ == "__main__":                                          # python tools/art_retouches.py <bloc> <dossier des textures>
    import sys
    print("paliers repris :", ", ".join(corriger_paliers(sys.argv[1], sys.argv[2])) or "aucun")
