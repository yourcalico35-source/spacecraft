#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures 32 × 32 des trois écrans (screen_1x1, screen_2x1, screen_3x2). Trois rôles, les mêmes pour les trois blocs, au pixel près :
  cadre    lisières du cadre (avant et tranche), gorge à ailettes, patins d'angle, boîtier de liaison du dos ;
  dalle    dalle allumée, unie ;
  eteinte  dalle éteinte, unie.
La dalle doit rester unie : le code y écrit. Ses 0,5 dernier px (rangée v 15..16) sont une réserve : unie à l'état fini, elle porte la
fissure du palier abîmé, et une seule case par bloc la montre (voir ecrans_commun.py).

Paliers : peints ici et opaques partout (stage_partial et stage_damaged tireraient des quadrants de treillis troués et des fissures qui se
répètent autour du cadre). Une lisière existe en deux exemplaires, identiques à l'état fini : « 1 » reste presque propre une fois abîmée,
« 2 » porte le coup et ne sert qu'au coin bas gauche de l'écran.

  python -B -X utf8 tools/art_ecrans.py <dossier>      écrit les 27 PNG (3 blocs × 3 rôles × 3 paliers)
"""
import os
import sys

sys.path.append(os.path.dirname(os.path.abspath(__file__)))
from art_common import *   # noqa: E402,F401,F403

NS = "block_art"
BLOCS = ("screen_1x1", "screen_2x1", "screen_3x2")

ZONES = {
    # Lisières : 16 × 1,5 px. Rang 0 : arête extérieure ; rangs 0 et 1 : face avant (1 px) ; rangs 0 à 2 : tranche.
    ("cadre", "a1"): (0.0, 0.0, 16.0, 1.5),             # une cornière à chaque bout (côté d'une seule case)
    ("cadre", "a2"): (0.0, 1.5, 16.0, 3.0),
    ("cadre", "l1"): (0.0, 3.0, 16.0, 4.5),             # une cornière au début
    ("cadre", "l2"): (0.0, 4.5, 16.0, 6.0),
    ("cadre", "m"): (0.0, 6.0, 16.0, 7.5),              # courante, sans cornière
    ("cadre", "gorge"): (0.0, 7.5, 16.0, 9.0),          # ailettes du corps, rang 0 côté lisière
    ("cadre", "patin"): (0.0, 9.5, 3.0, 12.5),          # semelle d'un patin d'angle
    ("cadre", "verrou"): (0.0, 13.0, 3.0, 15.5),        # flanc d'un patin, rang 0 côté lisière
    ("cadre", "boitier"): (6.0, 9.5, 16.0, 15.5),       # boîtier de liaison du dos, 10 × 6
}
BLOCK_ZONES = {b: ZONES for b in BLOCS}

DALLE = (17, 34, 50)            # bleu nuit, même famille que les écrans du bloc programmable
ETEINTE = (9, 11, 14)
BRUT, BRUT_L, BRUT_D = (92, 100, 111), (122, 131, 142), (58, 64, 74)      # acier brut : cadre pas encore peint
SUIE = (40, 28, 22)


def rng(quoi):
    return rng_for("screen_" + quoi, NS)


def zone(t, nom):
    return AtZone(t, "cadre", nom, ZONES)


def cornieres(nom):
    """Texels de début des cornières d'une lisière (0 : à gauche ; vrai pour les deux bouts)."""
    return {"a": (True, True), "l": (True, False), "m": (False, False)}[nom[0]]


def lisiere(z, r, bouts, clair=(LI_W, LI_L, LI_D), joint=True):
    """Une lisière : peinture claire, joint fin au milieu de la case, cornières anthracite. Pas de couleur vive : elle ferait concurrence au
    texte. L'ambre est sur le flanc des patins (verrou)."""
    z.fill(lambda i, j: li_grain(r, clair[j], 0.02))
    if joint:
        for j in range(3):
            z.blend(15, j, LI_SEAM, 0.6)
            z.blend(16, j, WHITE, 0.25)
    for bout, la in enumerate(bouts):
        if not la:
            continue
        x = (lambda k: k) if bout == 0 else (lambda k: 31 - k)
        for k in range(6):
            for j in range(3):
                z.set(x(k), j, li_grain(r, (mix(ANTH, ANTH_L, 0.45), ANTH, ANTH_D)[j], 0.03))
        for j in range(3):                                  # bout de la cornière : trait d'ombre
            z.set(x(5), j, ANTH_DD if j else ANTH_D)


def cadre(_nom=None):
    r = rng("cadre")
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    for nom in ("a1", "a2", "l1", "l2", "m"):
        lisiere(zone(t, nom), r, cornieres(nom))
    g = zone(t, "gorge")                                    # une ailette tous les px
    g.fill(lambda i, j: shade((CHR_D if i % 2 else ANTH_DD), (0.6, 0.85, 1.0)[j]))
    p = zone(t, "patin")
    p.fill(lambda i, j: li_grain(r, ANTH_L if i in (0, 5) or j in (0, 5) else ANTH_D, 0.03))
    for (i, j), c in (((2, 2), CHR_L), ((3, 2), CHR), ((2, 3), CHR), ((3, 3), CHR_D)):
        p.set(i, j, c)
    v = zone(t, "verrou")
    v.fill(lambda i, j: li_grain(r, ANTH_D if j == 0 else ANTH, 0.03))
    for j in range(1, 4):                                   # verrou quart de tour, ambre : ce qu'on tourne pour déposer l'écran
        v.set(2, j, (AMBER_L, AMBER_L, AMBER)[j - 1])
        v.set(3, j, (AMBER, AMBER, AMBER_D)[j - 1])
    b = zone(t, "boitier")                                  # 20 × 12 : ouïes à gauche, prise à droite
    b.fill(lambda i, j: li_grain(r, CHR_D if j == 0 or i == 0 else ANTH_DD if j == 11 or i == 19 else ANTH, 0.03))
    for j in range(2, 10, 2):
        b.rect(2, j, 9, j, ANTH_DD)
        b.rect(2, j + 1, 9, j + 1, ANTH_L)
    b.rect(12, 2, 17, 9, AMBER)
    b.hline(2, AMBER_L, 1.0, 12, 17)
    b.vline(12, AMBER_L, 1.0, 2, 9)
    b.hline(9, AMBER_D, 1.0, 12, 17)
    b.vline(17, AMBER_D, 1.0, 2, 9)
    b.rect(13, 3, 16, 8, INK)
    for i in (13, 15):
        b.rect(i, 4, i, 7, CU_L)
        b.rect(i, 7, i, 7, CU_D)
    return t


def unie(c):
    return lambda _nom=None: Tex(c)


# --------------------------------------------------------------------------------------
# Paliers
# --------------------------------------------------------------------------------------
def copie(t):
    out = Tex()
    out.px = [list(row) for row in t.px]
    return out


def cadre_partiel():
    """Cadre en acier brut, pas encore peint ; cornières et patins posés ; boîtier ouvert."""
    r = rng("cadre/partiel")
    t = copie(cadre())
    for nom in ("a1", "a2", "l1", "l2", "m"):
        z, (g, d) = zone(t, nom), cornieres(nom)
        z.rect(6 if g else 0, 0, 25 if d else 31, 2, BRUT)
        for i in range(6 if g else 0, 26 if d else 32):
            for j in range(3):
                z.set(i, j, li_grain(r, (BRUT_L, BRUT, BRUT_D)[j], 0.05))
    b = zone(t, "boitier")
    b.rect(1, 1, 18, 10, INK)
    for j, c in ((3, CU), (4, CU_D), (7, BRUT), (8, BRUT_D)):      # capot absent : deux nappes, rien qui se croise
        b.rect(2, j, 17, j, c)
    return t


def cadre_abime():
    """Coup dans le coin bas gauche (lisières « 2 ») : suie qui s'estompe, peinture arrachée ; ailleurs, un éclat par lisière."""
    r = rng("cadre/abime")
    t = copie(cadre())
    for nom in ("a1", "l1", "m"):
        z = zone(t, nom)
        for i in range(6 if nom != "m" else 0, 26 if nom[0] == "a" else 32):
            for j in range(3):
                z.blend(i, j, SUIE, (0.05, 0.1, 0.28)[j] + r.uniform(0, 0.08))
        i, n = {"a1": (18, 4), "l1": (21, 5), "m": (9, 3)}[nom]
        for k in range(n):                                  # éclat : le métal sous la peinture, une seule plage
            z.set(i + k, 0, BRUT if k else BRUT_D)
        for k in range(1, n - 1):
            z.set(i + k, 1, BRUT_L)
    for nom in ("a2", "l2"):
        z = zone(t, nom)
        for i in range(z.w):
            for j in range(3):
                k = 0.88 * max(0.0, 1.0 - i / 21.0) ** 0.8 if i > 5 else 0.45
                z.blend(i, j, SUIE, max(0.0, min(0.85, k + 0.05 * j + r.uniform(-0.09, 0.09))) if k else 0.06 * j)
        for k in range(5):
            z.set(12 + k, 0, BRUT_D)
            if k < 3:
                z.set(12 + k, 1, BRUT_D)
        z.set(17, 0, BRUT)
        z.set(2, 0, CHR)                                    # cornière éraflée
        z.set(3, 0, CHR_L)
    b = zone(t, "boitier")
    for j in range(12):
        for i in range(20):
            d = math.hypot(i - 5, j - 7) + r.uniform(-1, 1)
            if d < 6:
                b.blend(i, j, SUIE, 0.7 * (1 - d / 6))
    b.rect(3, 4, 6, 4, CHR_D)
    return t


def dalle_partielle():
    """Dalle pas encore posée : fond de tôle nervurée et nappe de cuivre. Uni en v et de période 16 px en u : aucun raccord visible,
    quelle que soit la fenêtre."""
    t = Tex()
    for x in range(N):
        c = ANTH_D
        for n in (4, 20):                                   # nervures
            if x == n:
                c = ANTH_L
            elif x == n + 1:
                c = ANTH
            elif x in (n - 1, n + 2):
                c = ANTH_DD
        if x in (11, 12, 13, 14):                           # nappe
            c = (CU, CU_D, CU, CU_DD)[x - 11]
        for y in range(N):
            t.set(x, y, c)
    return t


# Fissure le long du bord bas, dans le coin : deux rangées de texels, celles que les autres cases ne montrent pas ; première colonne : 2.
FISSURE = (0, 0, 1, 1, 1, 0, 0, 0, 0, 1, 1, 0, 0)


def dalle_abimee(c, trait):
    t = Tex(c)
    for i, j in enumerate(FISSURE):
        t.set(2 + i, 30 + j, mix(trait, c, i / len(FISSURE)))
    t.set(2, 31, mix(trait, c, 0.35))
    return t


PALIERS = {
    "cadre": (cadre, cadre_partiel, cadre_abime),
    "dalle": (unie(DALLE), dalle_partielle, lambda: dalle_abimee(DALLE, (74, 102, 124))),
    "eteinte": (unie(ETEINTE), dalle_partielle, lambda: dalle_abimee(ETEINTE, (62, 69, 77))),
}
BLOCK_ROLES = {b: (lambda: {role: p[0] for role, p in PALIERS.items()}) for b in BLOCS}


def ecrire(dossier, blocs=BLOCS):
    """Écrit les neuf PNG de chaque bloc : les trois blocs reçoivent les mêmes images."""
    os.makedirs(dossier, exist_ok=True)
    n = 0
    for role, fns in PALIERS.items():
        for suffixe, fn in zip(("", "_partial", "_damaged"), fns):
            img = fn().image()
            for b in blocs:
                img.save(os.path.join(dossier, "%s_%s%s.png" % (b, role, suffixe)))
                n += 1
    return n


if __name__ == "__main__":
    print("%d fichiers écrits" % ecrire(sys.argv[1]))
