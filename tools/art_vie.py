#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures propres des blocs « survie et navigation » (refonte en relief) : salle médicale, bouche d'aération, gyroscope, générateur de
gravité, balise, antenne, lampe intérieure. Matières communes : se_* (block_art.py) ; palettes et aides de dessin : art_common.py.

BLOCK_ZONES[bloc] : zones uv (rôle, zone) -> (u0, v0, u1, v1), en unités de modèle (1 unité = 2 texels), reprises par les maquettes.
BLOCK_ROLES[bloc]() : {rôle : peintre(nom) -> Tex}. Graines : espace de noms « block_art ».
"""
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)   # avec « python -I », le dossier du script n'est pas dans sys.path
from art_common import *   # noqa: E402,F401,F403

NS = "block_art"

# Écrans bleus (mêmes valeurs que gen_textures.py)
SCREEN_D, SCREEN, SCREEN_L, SCREEN_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)
# Codes de fonction : médical (sarcelle) et gravité (violet), du clair au sombre
MED_W, MED_L, MED, MED_D, MED_DD = (222, 255, 244), (150, 240, 212), (44, 196, 158), (16, 112, 92), (14, 58, 52)
VIO_W, VIO_L, VIO, VIO_D, VIO_DD = (244, 232, 255), (198, 158, 255), (128, 68, 208), (74, 36, 134), (36, 20, 66)

BLOCK_ZONES = {}
BLOCK_ROLES = {}


def rng(name):
    return rng_for(name, NS)


def zone(bloc, t, role, nom):
    return AtZone(t, role, nom, BLOCK_ZONES[bloc])


def fond(name, base=ANTH, d=ANTH_D, l=ANTH_L):
    """Texture neuve, fond marbré discret : (générateur, texture)."""
    r = rng(name)
    t = Tex(base)
    noise_fill(t, r, base, d, l, 0.06)
    return r, t


def vis(z, i, j):
    """Vis de 1 px (2 × 2 texels), éclairée en haut à gauche."""
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        z.set(i + a, j + b, c)


def eclats(z, r, p, k=0.5):
    """Éclats de peinture sur les texels d'arête de la zone."""
    for j in range(z.h):
        for i in range(z.w):
            if (i in (0, z.w - 1) or j in (0, z.h - 1)) and r.random() < p:
                z.blend(i, j, CHR_L, k)


def peint(z, r, clair, base, sombre, p=0.12):
    """Pièce peinte : arêtes claires en haut et à gauche, sombres en bas et à droite, éclats."""
    z.fill(lambda i, j: li_grain(r, base, 0.045))
    z.hline(0, clair, 0.7)
    z.vline(0, clair, 0.35)
    z.hline(-1, sombre, 0.65)
    z.vline(-1, sombre, 0.4)
    eclats(z, r, p)


def secteur(z, ro, n, f):
    """Bout d'un segment d'anneau à n pans (rayon extérieur ro à plat ; zone calée à gauche, v = 0 au bord extérieur) : couleur f(d) selon la
    distance d au bord du polygone, sans grain. Deux segments voisins se recouvrent dans le même plan : même dessin, donc aucun scintillement."""
    a = 2 * math.pi / n
    demi = ro * math.tan(a / 2)
    for j in range(z.h):
        for i in range(z.w):
            x, y = abs(z.u(i) - demi), ro - z.v(j)
            z.set(i, j, f(ro - max(y, x * math.sin(a) + y * math.cos(a))))


# --------------------------------------------------------------------------------------
# Salle médicale 2 × 1 × 2
# --------------------------------------------------------------------------------------
# « scan » : lueur de l'anneau, plaque à croix, matelas, flacons ; « poste » : écran, clavier, tiroirs, vitrine.
BLOCK_ZONES["medical_room"] = {
    ("scan", "lueur"): (0.0, 0.0, 4.0, 2.5),            # anneau de scan (émission) : u le long de l'arc, v en profondeur
    ("scan", "croix"): (5.0, 0.0, 10.0, 5.0),           # plaque sarcelle à croix blanche 5 × 5
    ("scan", "poignee"): (0.0, 3.0, 4.0, 5.0),          # poignée ambre de la couchette
    ("scan", "matelas"): (0.0, 6.0, 8.0, 16.0),         # matelas 8 px de large (u = x), v le long de z
    ("scan", "oreiller"): (9.0, 6.0, 15.0, 10.0),       # têtière claire 6 × 4
    ("scan", "coque"): (9.0, 11.0, 12.5, 13.5),         # bout des coques de l'arche (segments : v = 0 au bord extérieur)
    ("scan", "flacon"): (11.0, 0.0, 15.0, 4.5),         # flacon de solution (u autour, v de haut en bas)
    ("poste", "ecran"): (0.0, 0.0, 9.0, 5.0),           # électrocardiogramme et silhouette du patient (émission 10)
    ("poste", "clavier"): (0.0, 6.0, 7.0, 8.0),         # clavier bleu (émission 8)
    ("poste", "tiroir"): (10.0, 2.0, 16.0, 5.0),        # façade de tiroir 6 × 3
    ("poste", "porte"): (8.0, 6.0, 14.0, 13.0),         # porte d'armoire à hublot 6 × 7
}


def md_scan(name):
    r, t = fond(name)
    b = "medical_room"
    z = zone(b, t, "scan", "lueur")                     # 8 × 4 : cœur clair, bords sarcelle, repères sombres
    z.fill(lambda i, j: (MED, MED_L, MED_W, MED_L, MED)[min(j, 4)] if z.h > 4 else (MED_L, MED_W, MED_W, MED_L)[j])
    z.vline(0, MED, 0.7)
    z = zone(b, t, "scan", "croix")                     # 10 × 10
    peint(z, r, MED_L, MED_D, MED_DD, 0.05)
    z.rect(1, 1, 8, 8, mix(MED_D, MED, 0.45), 1.0)
    z.rect(4, 2, 5, 7, LI_W, 1.0)
    z.rect(2, 4, 7, 5, LI_W, 1.0)
    peint(zone(b, t, "scan", "poignee"), r, AMBER_L, AMBER, AMBER_D)
    z = zone(b, t, "scan", "matelas")                   # 16 × 20 : skaï ardoise, coutures matelassées tous les 4 px
    cuir, cuir_l, cuir_d = (62, 82, 88), (92, 116, 122), (38, 52, 58)
    z.fill(lambda i, j: li_grain(r, cuir, 0.05))
    for j in range(7, z.h, 8):
        z.hline(j, cuir_d, 0.9)
        z.hline((j + 1) % z.h, cuir_l, 0.5)
    z.vline(0, cuir_l, 0.8)
    z.vline(1, cuir_l, 0.25)
    z.vline(-1, cuir_d, 0.8)
    z = zone(b, t, "scan", "oreiller")                  # 12 × 8
    z.fill(lambda i, j: li_grain(r, LI_L, 0.02))
    z.hline(0, WHITE, 0.6)
    z.vline(0, WHITE, 0.4)
    z.hline(-1, LI_D, 0.8)
    z.vline(-1, LI_D, 0.6)
    z.rect(4, 3, 7, 4, LI, 0.8)
    z = zone(b, t, "scan", "flacon")                    # 4 × 8 : col chromé, étiquette claire, niveau sarcelle
    z.fill(lambda i, j: li_grain(r, (CHR_L, CHR_D, LI_W, MED, MED, MED_D, MED_D, LI_D, LI_D)[j], 0.03))
    li_patina(t, r, grime=1, scuffs=2, strength=0.3)
    # bouts d'anneaux : après la patine, car les segments voisins s'y recouvrent
    zone(b, t, "scan", "coque").fill(lambda i, j: LI_W if j < 1 else LI_L if j < 3 else LI_D)       # par rangs entiers : presque aucun écart
    return t


def md_poste(name):
    r, t = fond(name)
    b = "medical_room"
    s = zone(b, t, "poste", "ecran")                    # 18 × 10
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.3 if i % 4 == 1 or j % 4 == 1 else 0.06))
    for i, a in enumerate((6, 6, 5, 6, 3, 1, 4, 7, 6, 6, 5, 6)):   # battement : ligne de base, pic, creux
        s.set(i, a, mix(MED_L, SCREEN_G, 0.3))
    for i, j in ((4, 4), (4, 5), (5, 2), (6, 2), (6, 3), (7, 5), (7, 6)):
        s.set(i, j, MED)
    for i, j in ((15, 1), (14, 3), (15, 3), (16, 3), (13, 4), (15, 4), (17, 4), (15, 5), (14, 6), (16, 6), (14, 7), (16, 7), (14, 8), (16, 8)):
        s.set(i, j, SCREEN_L)                           # silhouette du patient, cœur ambre
    s.set(15, 4, AMBER_L)
    k = zone(b, t, "poste", "clavier")                  # 14 × 4
    k.fill(lambda i, j: ION_D if j in (0, 3) or i in (0, 13) else (ION_L if (i + j) % 2 else ION))
    k.rect(4, 2, 8, 2, ION_W, 0.6)
    d = zone(b, t, "poste", "tiroir")                   # 12 × 6
    peint(d, r, LI_W, LI, LI_SEAM, 0.0)
    d.rect(4, 2, 7, 2, CHR_W, 1.0)
    d.rect(4, 3, 7, 3, CHR_DD, 1.0)
    p = zone(b, t, "poste", "porte")                    # 12 × 14 : vitrine à flacons
    peint(p, r, LI_W, LI, LI_SEAM, 0.0)
    p.rect(2, 2, 9, 9, ANTH_D, 1.0)
    p.rect(2, 5, 9, 5, CHR_D, 1.0)
    p.rect(2, 9, 9, 9, CHR_D, 1.0)
    for i, c, h in ((3, LI_W, 2), (5, MED, 1), (7, LI_L, 2), (8, LI_D, 1)):
        p.rect(i, 5 - h, i, 4, c, 1.0)
    for i, c, h in ((3, MED, 2), (4, MED_D, 2), (6, LI_W, 1), (8, LI_L, 2)):
        p.rect(i, 9 - h, i, 8, c, 1.0)
    p.rect(9, 11, 10, 11, CHR_DD, 1.0)
    return t


BLOCK_ROLES["medical_room"] = lambda: {"scan": md_scan, "poste": md_poste}


# --------------------------------------------------------------------------------------
# Bouche d'aération 1 × 1 × 1
# --------------------------------------------------------------------------------------
# « souffle » : bague, lames, pales et moyeu du ventilateur, voyants, goussets ; « flanc » : panneau des flancs.
OXY_L, OXY, OXY_D = (150, 206, 240), (74, 146, 204), (34, 78, 124)
BLOCK_ZONES["air_vent"] = {
    ("souffle", "bague"): (0.0, 0.0, 4.0, 1.5),         # face avant de la bague (u le long du cercle, v vers le centre)
    ("souffle", "col"): (0.0, 2.0, 4.0, 7.5),           # paroi intérieure : fond sombre en haut (v = 0), liseré bleu (air) au bord avant
    ("souffle", "lame"): (5.0, 0.0, 16.0, 2.0),         # lame horizontale, dessus et dessous
    ("souffle", "chant"): (5.0, 2.5, 16.0, 3.25),       # chant avant de la lame
    ("souffle", "pale"): (5.0, 4.0, 8.5, 8.5),          # pale : liseré ambre au bout (v = 0)
    ("souffle", "moyeu"): (9.0, 4.0, 13.0, 8.0),
    ("souffle", "gousset_led"): (3.0, 10.0, 5.5, 12.5), # coin haut-droit : voyant maître vert dans une lunette
    ("souffle", "gousset"): (0.0, 10.0, 2.5, 12.5),     # coin vissé
    ("flanc", "panneau"): (0.0, 0.0, 12.0, 12.0),       # flanc : tôle anthracite, ouïe à lames, liseré bleu (v = 0 en haut)
}


def av_souffle(name):
    r, t = fond(name)
    b = "air_vent"
    z = zone(b, t, "souffle", "col")
    z.fill(lambda i, j: li_grain(r, OXY_L if j == 10 else OXY if j > 7 else OXY_D if j == 7 else mix(ANTH_DD, ANTH, j / 6.0), 0.03))
    z = zone(b, t, "souffle", "lame")
    z.fill(lambda i, j: li_grain(r, (LI_W, LI_L, LI, LI_D)[j], 0.03))
    z = zone(b, t, "souffle", "chant")
    z.fill(lambda i, j: li_grain(r, LI_W if j == 0 else LI_D, 0.02))
    z = zone(b, t, "souffle", "pale")                   # 7 × 9
    z.fill(lambda i, j: li_grain(r, AMBER if j < 2 else mix(CHR_L, CHR_D, i / 6.0), 0.04))
    z.vline(0, CHR_W, 0.7, 2, -1)
    z.hline(2, ANTH_DD, 0.5)
    z = zone(b, t, "souffle", "moyeu")                  # 8 × 8
    z.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    z.hline(0, ANTH_L, 0.7)
    z.vline(0, ANTH_L, 0.4)
    z.rect(3, 3, 4, 4, CHR_L, 1.0)
    z.set(4, 4, CHR_D)
    z = zone(b, t, "souffle", "gousset")
    z.fill(lambda i, j: li_grain(r, LI, 0.03))
    vis(z, 1, 1)
    z = zone(b, t, "souffle", "gousset_led")
    z.fill(lambda i, j: li_grain(r, LI, 0.03))
    z.rect(1, 1, 3, 3, ANTH_DD, 1.0)
    z.rect(1, 1, 2, 2, LED_G, 1.0)
    z.set(1, 1, mix(LED_G, WHITE, 0.45))
    li_patina(t, r, grime=1, scuffs=2, strength=0.3)
    # bouts d'anneaux : après la patine, car les segments voisins s'y recouvrent
    z = zone(b, t, "souffle", "bague")
    secteur(z, 6.1, 16, lambda d: CHR_W if d < 0.45 else CHR_L if d < 0.85 else CHR_D)
    z.vline(2, CHR_D, 0.55)                             # joint au milieu du segment (les bords se recouvrent)
    return t


def av_flanc(name):
    """Flanc : tôle anthracite, cadre vissé, ouïe à cinq fentes, liseré bleu de la conduite d'air."""
    r, t = fond(name)
    z = zone("air_vent", t, "flanc", "panneau")         # 24 × 24
    z.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    z.hline(11, ANTH_DD, 0.8)
    z.hline(12, ANTH_L, 0.35)
    z.rect(6, 4, 17, 19, ANTH_L, 0.55)
    z.rect(7, 5, 17, 19, ANTH_D, 1.0)
    for j in range(6, 19, 3):
        z.rect(8, j, 15, j, INK, 1.0)
        z.rect(8, j + 1, 15, j + 1, ANTH_L, 0.9)
    z.rect(20, 3, 21, 20, OXY_D, 1.0)
    z.vline(20, OXY, 1.0, 3, 20)
    for i, j in ((2, 2), (2, 20)):
        vis(z, i, j)
    li_patina(t, r, grime=2, scuffs=3, strength=0.5)
    return t


BLOCK_ROLES["air_vent"] = lambda: {"souffle": av_souffle, "flanc": av_flanc}


# --------------------------------------------------------------------------------------
# Gyroscope 1 × 1 × 1
# --------------------------------------------------------------------------------------
# « monture » : grand anneau chromé gradué, anneau intérieur sombre, moteurs ambre ; « boule » (ciel bleu, horizon blanc, sol brun).
BLOCK_ZONES["gyroscope"] = {
    ("monture", "gradue"): (0.0, 0.0, 3.0, 1.5),         # face d'un segment du grand anneau : repère court
    ("monture", "quart"): (4.0, 0.0, 7.0, 1.5),          # aux quatre quarts : repère long
    ("monture", "jante"): (0.0, 2.0, 3.0, 4.5),          # sa tranche (gorge au milieu)
    ("monture", "sombre"): (4.0, 2.0, 7.0, 4.0),         # anneau intérieur : tranche
    ("monture", "sombre_bord"): (4.0, 5.0, 7.0, 6.0),    # anneau intérieur : dessus, dessous (uni)
    ("monture", "moteur_bout"): (10.0, 9.0, 14.0, 13.0), # moteur de cardan ambre, vu de bout
    ("monture", "moteur_flanc"): (0.0, 10.0, 4.5, 14.5), # ses flancs, paliers
    ("boule", "horizon"): (0.0, 0.0, 4.5, 4.5),      # facettes de l'équateur : horizon au milieu
    ("boule", "ciel"): (5.0, 0.0, 9.0, 7.5),         # facettes du haut
    ("boule", "sol"): (10.0, 0.0, 14.0, 7.5),        # facettes du bas
    ("boule", "fuseau"): (0.0, 5.0, 3.0, 12.5),      # flanc des barres en biais (coins) : ciel puis sol
}
GY_CIEL, GY_SOL = (46, 122, 208), (168, 94, 30)


def gy_monture(name):
    r, t = fond(name)
    b = "gyroscope"
    z = zone(b, t, "monture", "jante")                   # 6 × 5
    z.fill(lambda i, j: li_grain(r, (CHR_L, CHR, ANTH_D, CHR, CHR_L)[j], 0.03))
    z = zone(b, t, "monture", "sombre")                  # 6 × 4
    z.fill(lambda i, j: li_grain(r, (ANTH_L, ANTH_D, ANTH_D, ANTH)[j], 0.03))
    z = zone(b, t, "monture", "moteur_bout")             # 8 × 8 : carter ambre à quatre boulons, flasque chromée, bout d'arbre sombre
    peint(z, r, AMBER_L, AMBER, AMBER_D, 0.1)
    for j in range(8):
        for i in range(8):
            if math.hypot(i - 3.5, j - 3.5) < 2.6:
                z.set(i, j, CHR_W if i + j < 6 else CHR_L if i + j < 8 else CHR)
    z.rect(3, 3, 4, 4, ANTH_D, 1.0)
    for i, j in ((1, 1), (6, 1), (1, 6), (6, 6)):
        z.set(i, j, ANTH_DD)
    peint(zone(b, t, "monture", "moteur_flanc"), r, AMBER_L, AMBER, AMBER_D, 0.1)
    li_patina(t, r, grime=1, scuffs=2, strength=0.3)
    # bouts d'anneaux : après la patine, car les segments voisins s'y recouvrent
    for nom, bas in (("gradue", 1), ("quart", 2)):      # 6 × 3
        z = zone(b, t, "monture", nom)
        secteur(z, 6.9, 16, lambda d: CHR_W if d < 1.0 else CHR_L)
        z.rect(2, 0, 2 if bas == 1 else 3, bas, ANTH_DD, 1.0)
    zone(b, t, "monture", "sombre_bord").fill(lambda i, j: ANTH_L)
    return t


def gy_boule(name):
    """Boule d'assiette : aplats francs, un seul trait blanc à l'horizon."""
    r, t = fond(name)
    b = "gyroscope"
    z = zone(b, t, "boule", "horizon")               # 9 × 9 : trait blanc de 2 texels au milieu
    for j in range(z.h):
        c = LI_W if 3.75 <= j + 0.5 <= 5.25 else GY_CIEL if j < 4 else GY_SOL
        for i in range(z.w):
            z.set(i, j, li_grain(r, c, 0.02))
    zone(b, t, "boule", "ciel").fill(lambda i, j: li_grain(r, GY_CIEL, 0.03))
    zone(b, t, "boule", "sol").fill(lambda i, j: li_grain(r, GY_SOL, 0.03))
    z = zone(b, t, "boule", "fuseau")                # 6 × 15
    z.fill(lambda i, j: GY_CIEL if j < z.h // 2 else GY_SOL)
    return t


BLOCK_ROLES["gyroscope"] = lambda: {"monture": gy_monture, "boule": gy_boule}


# --------------------------------------------------------------------------------------
# Générateur de gravité 1 × 1 × 1
# --------------------------------------------------------------------------------------
# « noyau » : lueurs violettes, revers de la couronne ; « plateau » : couronne émettrice de l'avant, bague, bras, bobine.
BLOCK_ZONES["gravity_generator"] = {
    ("noyau", "pan"): (0.0, 0.0, 9.0, 8.5),             # flanc du noyau : équateur clair au milieu ; centre (4,5 ; 4,25)
    ("noyau", "pole"): (0.0, 7.5, 8.5, 16.0),           # bout du noyau, dégradé radial ; centre (4,25 ; 11,75)
    ("noyau", "revers"): (9.25, 0.0, 16.0, 11.25),      # uni, teinté par le noyau : revers de la couronne, dessus de la bobine
    ("plateau", "face"): (0.0, 0.0, 7.0, 5.0),          # face avant d'un secteur : v = 0 au bord extérieur, puits en bas
    ("plateau", "puits"): (0.0, 5.5, 7.0, 8.5),         # paroi du puits, teintée par le noyau
    ("plateau", "chant"): (0.0, 9.0, 7.0, 12.0),        # chant extérieur clair
    ("plateau", "bague"): (8.0, 0.0, 11.0, 1.5),        # bague d'équateur : tranche
    ("plateau", "bague_bord"): (8.0, 2.0, 11.0, 3.5),   # ses bords
    ("plateau", "amortisseur"): (8.0, 4.0, 11.0, 6.5),  # attache ambre de la bague sur un bras
    ("plateau", "bras"): (12.0, 0.0, 15.0, 12.0),       # bras laqué
    ("noyau", "filet"): (9.25, 12.0, 15.0, 13.0),       # filet lumineux de la face avant
    ("plateau", "bobine"): (0.0, 12.5, 11.5, 16.0),     # bobinage de cuivre au pied du noyau
}


def gg_noyau(name):
    r = rng(name)
    t = Tex(VIO)
    b = "gravity_generator"
    z = zone(b, t, "noyau", "pan")                      # 18 × 17
    for j in range(15):
        d = abs(j + 0.5 - 8.5) / 7.0
        for i in range(z.w):
            k = d + 0.10 * math.sin(i * 1.3 + j * 0.9) + r.uniform(-0.04, 0.04)
            z.set(i, j, ramp(((0.0, VIO_W), (0.3, VIO_L), (0.75, mix(VIO_L, VIO, 0.75)), (1.0, VIO)), k))
    z = zone(b, t, "noyau", "pole")                     # 17 × 17
    for j in range(z.h):
        for i in range(z.w):
            d = math.hypot(i + 0.5 - 8.5, j + 0.5 - 8.5) / 8.0
            k = d + 0.08 * math.sin(math.atan2(j - 8, i - 8) * 5 + d * 7) + r.uniform(-0.04, 0.04)
            z.set(i, j, ramp(((0.0, VIO_W), (0.35, VIO_L), (0.8, mix(VIO_L, VIO, 0.75)), (1.0, VIO)), k))
    zone(b, t, "noyau", "filet").fill(lambda i, j: mix(VIO_L, VIO, 0.45))
    zone(b, t, "noyau", "revers").fill(lambda i, j: mix(ANTH_D, VIO_DD, 0.55))
    return t


def gg_plateau(name):
    r, t = fond(name)
    b = "gravity_generator"
    z = zone(b, t, "plateau", "face")                   # 14 × 10
    secteur(z, 7.75, 8, lambda d: LI_W if d < 0.5 else LI_L)
    vis(z, 5, 6)
    z = zone(b, t, "plateau", "puits")                  # 14 × 6
    z.fill(lambda i, j: li_grain(r, (mix(ANTH_D, VIO_D, 0.8), VIO_D, mix(VIO_D, VIO, 0.35), mix(VIO_D, VIO, 0.6), VIO, VIO_D)[j], 0.03))
    z = zone(b, t, "plateau", "chant")
    peint(z, r, LI_W, LI_L, LI_D, 0.0)
    z = zone(b, t, "plateau", "bague")                  # 6 × 3
    z.fill(lambda i, j: li_grain(r, (CHR_L, CHR_W, CHR_D)[j], 0.03))
    z = zone(b, t, "plateau", "bague_bord")             # 6 × 3
    secteur(z, 6.6, 16, lambda d: CHR_L if d < 0.5 else CHR)
    z.rect(2, 1, 3, 1, ANTH_DD, 0.8)
    peint(zone(b, t, "plateau", "amortisseur"), r, AMBER_L, AMBER, AMBER_D, 0.1)
    z = zone(b, t, "plateau", "bras")                   # 6 × 24
    peint(z, r, LI_W, LI, LI_SEAM, 0.05)
    z.rect(2, 3, 3, 20, ANTH_D, 0.85)
    z.vline(4, LI_W, 0.4, 3, 20)
    z = zone(b, t, "plateau", "bobine")                 # 23 × 7 : fils enroulés, u le long du tour
    z.fill(lambda i, j: li_grain(r, (CU, CU_L, CU_D, CU_L, CU_D, CU, CU)[j], 0.05))
    return t


BLOCK_ROLES["gravity_generator"] = lambda: {"noyau": gg_noyau, "plateau": gg_plateau}


# --------------------------------------------------------------------------------------
# Balise 1 × 2 × 1
# --------------------------------------------------------------------------------------
# « phare » : verre rouge à échelons de lentille (émission), bouts unis ; « borne » : écran d'émission, volets, bouclier d'angle.
BLOCK_ZONES["beacon"] = {
    ("phare", "verre"): (0.0, 0.0, 4.0, 10.0),          # pan de la lanterne, foyer clair à mi-hauteur
    ("phare", "bout"): (4.5, 0.0, 16.0, 11.5),          # uni clair : dessus et dessous du chapeau (segments superposés)
    ("phare", "temoin"): (0.0, 11.0, 2.0, 13.0),        # bout rouge du mât
    ("borne", "ecran"): (0.0, 0.0, 6.0, 5.0),           # écran : ondes d'une source, barre de portée (émission 10)
    ("borne", "cadre"): (0.0, 6.0, 8.0, 14.0),          # platine de l'écran 8 × 8
    ("borne", "volet"): (9.0, 0.0, 15.0, 7.0),          # volets d'aération
    ("borne", "trappe"): (9.0, 8.0, 15.0, 15.0),        # trappe de visite
}
FEU_W, FEU_L, FEU, FEU_D, FEU_DD = (255, 226, 206), (255, 134, 104), (232, 52, 40), (168, 26, 24), (100, 14, 16)


def bc_phare(name):
    r, t = fond(name)
    b = "beacon"
    z = zone(b, t, "phare", "verre")                    # 8 × 20 : anneaux de lentille tous les 3 texels
    for j in range(z.h):
        d = abs(j + 0.5 - 10) / 10.0
        c = ramp(((0.0, FEU_W), (0.22, FEU_L), (0.5, FEU), (1.0, FEU_D)), d)
        for i in range(z.w):
            z.set(i, j, li_grain(r, shade(c, 0.78) if j % 4 == 3 else c, 0.02))
    zone(b, t, "phare", "bout").fill(lambda i, j: LI_L)
    z = zone(b, t, "phare", "temoin")
    z.fill(lambda i, j: FEU_W if i + j == 0 else FEU_L if i + j < 3 else FEU)
    return t


def bc_borne(name):
    r, t = fond(name)
    b = "beacon"
    s = zone(b, t, "borne", "ecran")                    # 12 × 10 : ondes qui partent d'une source en bas à gauche, portée en bas
    for j in range(s.h):
        for i in range(s.w):
            d = math.hypot(i - 1, j - 7)
            c = mix(SCREEN_D, SCREEN, 0.3 if i % 4 == 1 or j % 4 == 3 else 0.05)
            if j < 8 and i >= 1:
                c = SCREEN_G if 2.5 < d < 3.5 else SCREEN_L if 5.0 < d < 6.0 else SCREEN if 7.5 < d < 8.5 else c
            s.set(i, j, c)
    s.rect(1, 6, 2, 7, FEU_L, 1.0)
    for i in range(1, 11):
        s.set(i, 9, AMBER_L if i < 8 else SCREEN)
    z = zone(b, t, "borne", "cadre")                    # 16 × 16
    peint(z, r, ANTH_L, ANTH, ANTH_DD, 0.0)
    for i, j in ((1, 1), (13, 1), (1, 13), (13, 13)):
        vis(z, i, j)
    z.rect(6, 13, 7, 14, LED_G, 1.0)
    z.rect(9, 13, 9, 14, AMBER, 1.0)
    z = zone(b, t, "borne", "volet")                    # 12 × 14
    peint(z, r, LI_W, LI, LI_SEAM, 0.0)
    for j in range(2, 12, 3):
        z.rect(2, j, 9, j, INK, 1.0)
        z.rect(2, j + 1, 9, j + 1, LI_D, 1.0)
    z = zone(b, t, "borne", "trappe")                   # 12 × 14
    peint(z, r, LI_W, LI, LI_SEAM, 0.0)
    z.rect(2, 2, 9, 2, LI_SEAM, 0.7)
    z.rect(2, 11, 9, 11, LI_SEAM, 0.7)
    z.rect(2, 2, 2, 11, LI_SEAM, 0.7)
    z.rect(9, 2, 9, 11, LI_SEAM, 0.7)
    z.rect(7, 6, 7, 7, AMBER, 1.0)
    z.rect(4, 5, 5, 8, ANTH_D, 0.8)
    li_patina(t, r, grime=1, scuffs=2, strength=0.3)
    return t


BLOCK_ROLES["beacon"] = lambda: {"phare": bc_phare, "borne": bc_borne}


# --------------------------------------------------------------------------------------
# Antenne 1 × 6 × 2
# --------------------------------------------------------------------------------------
# « radio » : dipôles, parabole, feu de tête, écran ; « coffre » : armoires d'émission de l'embase.
BLOCK_ZONES["antenna"] = {
    ("radio", "dipole"): (0.0, 0.0, 14.0, 1.5),         # demi-dipôle : bout de cuivre à gauche (u = 0), bague claire, tube
    ("radio", "creux"): (0.0, 2.0, 4.5, 8.0),           # intérieur de la parabole (v = 0 au fond)
    ("radio", "revers"): (5.0, 2.0, 9.5, 8.0),          # dos de la parabole
    ("radio", "levre"): (0.0, 8.5, 4.5, 9.5),           # bord de la parabole (uni)
    ("radio", "source"): (5.5, 8.5, 8.5, 11.5),         # cornet
    ("radio", "tranche"): (0.0, 15.0, 6.0, 16.0),       # flancs des douze pans de la parabole (uni)
    ("radio", "feu"): (10.0, 2.0, 13.0, 5.0),           # feu rouge (émission)
    ("radio", "ecran"): (10.0, 8.0, 16.0, 11.0),        # écran de l'embase : porteuse et spectre (émission 10)
    ("coffre", "flanc"): (0.0, 0.0, 14.5, 7.5),         # flanc d'une moitié de l'embase
    ("coffre", "facade"): (0.0, 8.0, 13.0, 15.5),       # façades avant et arrière
}


def an_radio(name):
    r, t = fond(name)
    b = "antenna"
    z = zone(b, t, "radio", "dipole")                   # 28 × 3
    z.fill(lambda i, j: li_grain(r, ((CU_L, CU, CU_D) if i < 5 else (LI_W, LI_L, LI_D) if i < 7 else (CHR_W, CHR_L, CHR_D))[j], 0.03))
    z = zone(b, t, "radio", "creux")                    # 9 × 11
    z.fill(lambda i, j: li_grain(r, ramp(((0, AL_D), (3, AL), (10, LI_W)), j), 0.02))
    z.hline(5, AL_D, 0.5)
    z = zone(b, t, "radio", "revers")
    z.fill(lambda i, j: li_grain(r, LI if j != 5 else LI_SEAM, 0.02))
    z.vline(4, LI_W, 0.6)
    zone(b, t, "radio", "levre").fill(lambda i, j: LI_W)
    zone(b, t, "radio", "tranche").fill(lambda i, j: LI)
    z = zone(b, t, "radio", "source")                   # 6 × 6
    z.fill(lambda i, j: INK if 1 <= i <= 4 and 1 <= j <= 4 else CHR_L if i + j < 5 else CHR_D)
    z.rect(2, 2, 3, 3, AMBER, 1.0)
    z = zone(b, t, "radio", "feu")                      # 6 × 6
    z.fill(lambda i, j: FEU_W if j in (2, 3) and 1 <= i <= 4 else FEU_L if j in (1, 4) else FEU)
    s = zone(b, t, "radio", "ecran")                   # 12 × 6 : spectre, porteuse au centre
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.3 if j % 3 == 2 else 0.05))
    for i, h in enumerate((1, 1, 2, 1, 2, 4, 5, 3, 2, 1, 2, 1)):
        for k in range(h):
            s.set(i, 5 - k, SCREEN_G if k == h - 1 else SCREEN_L if h > 2 else SCREEN)
    return t


def an_coffre(name):
    r, t = fond(name)
    b = "antenna"
    z = zone(b, t, "coffre", "flanc")                   # 29 × 15 : porte d'armoire, volets, rack à voyants
    z.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    z.hline(0, ANTH_L, 0.6)
    z.hline(-1, ANTH_DD, 0.6)
    z.rect(3, 2, 12, 12, LI, 1.0)
    z.hline(2, LI_W, 0.7, 3, 12)
    z.vline(3, LI_W, 0.5, 2, 12)
    z.hline(12, LI_SEAM, 0.8, 3, 12)
    z.vline(12, LI_SEAM, 0.7, 2, 12)
    z.rect(10, 7, 10, 8, AMBER, 1.0)
    for j in (4, 6):
        z.rect(5, j, 8, j, INK, 1.0)
    z.rect(16, 2, 25, 12, ANTH_D, 1.0)
    for j in (3, 5, 7, 9):
        z.rect(17, j, 24, j, CHR_D, 1.0)
        z.rect(17, j + 1, 24, j + 1, ANTH_DD, 1.0)
        z.set(23, j, LED_G)
        z.set(21, j, LED_G if j != 5 else LED_Y)
    z = zone(b, t, "coffre", "facade")                  # 26 × 15
    z.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    z.hline(0, ANTH_L, 0.6)
    z.hline(-1, ANTH_DD, 0.6)
    z.rect(16, 2, 22, 12, LI, 1.0)
    z.hline(2, LI_W, 0.7, 16, 22)
    z.hline(12, LI_SEAM, 0.8, 16, 22)
    for j in (4, 6):
        z.rect(18, j, 20, j, INK, 1.0)
    z.rect(20, 8, 20, 9, AMBER, 1.0)
    li_patina(t, r, grime=1, scuffs=2, strength=0.3)
    return t


BLOCK_ROLES["antenna"] = lambda: {"radio": an_radio, "coffre": an_coffre}


# --------------------------------------------------------------------------------------
# Lampe intérieure 1 × 1 × 1, états « lit »
# --------------------------------------------------------------------------------------
# « lueur » : pans du diffuseur, éteint et allumé ; « lentille » : dessus et dessous (émission seulement allumé).
BLOCK_ZONES["interior_light"] = {
    ("lueur", "pan_off"): (0.0, 0.0, 6.0, 10.0),        # verre strié
    ("lueur", "pan_on"): (8.0, 0.0, 14.0, 10.0),
    ("lentille", "off"): (0.0, 0.0, 8.0, 8.0),
    ("lentille", "on"): (8.0, 0.0, 16.0, 8.0),
    ("lentille", "chant_off"): (0.0, 9.0, 8.0, 10.0),   # chant de 0,25 px (uni)
    ("lentille", "chant_on"): (8.0, 9.0, 16.0, 10.0),
}
LUM = {"off": ((206, 210, 208), (186, 191, 191), (160, 166, 168), (128, 134, 138)),
       "on": ((255, 255, 250), (255, 249, 230), (255, 236, 196), (244, 210, 152))}


def il_lueur(name):
    r, t = fond(name)
    for et, (w, l, m, d) in LUM.items():                # 12 × 20 : cœur clair à mi-hauteur, stries tous les 4 texels
        z = zone("interior_light", t, "lueur", "pan_" + et)
        for j in range(z.h):
            c = ramp(((0.0, w), (0.55, l), (1.0, m)), abs(j + 0.5 - 10) / 10.0)
            z.hline(j, d if j in (0, z.h - 1) else mix(c, d, 0.35) if j % 4 == 2 else c, 1.0)
    return t


def il_lentille(name):
    r, t = fond(name)
    b = "interior_light"
    for et, (w, l, m, d) in LUM.items():                # 16 × 16 : cadre, gorge, verre à quatre carreaux
        z = zone(b, t, "lentille", et)
        for j in range(z.h):
            for i in range(z.w):
                q = min(i, j, z.w - 1 - i, z.h - 1 - j)
                c = d if q == 0 else l if q == 1 else m if q == 2 else w
                z.set(i, j, m if q > 2 and (i in (7, 8) or j in (7, 8)) else c)
        zone(b, t, "lentille", "chant_" + et).fill(lambda i, j: d)
    return t


BLOCK_ROLES["interior_light"] = lambda: {"lueur": il_lueur, "lentille": il_lentille}
