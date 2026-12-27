#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures repeintes (32 × 32 texels, « acier de chantier ») des blocs dont la géométrie ne change pas : porte coulissante
(sliding_door_*), porte de hangar d'origine (hangar_door_*), porte de hangar à caisson (hangar_shutter_*), tube de convoyeur
(conveyor_tube) et tige de piston (piston_tube). Mêmes noms de fichiers et mêmes fenêtres d'uv que les textures 16 × 16 de
tools/gen_textures.py ; deux texels par pixel de modèle.

Ce que les gabarits montrent de chaque image (en texels, d'après models/block/template_*.json) :
  sliding_door_front_*   toute l'image ; un battant glisse avec son dessin (phases 1 et 2 : les 5 puis 2 px près du joint central) ;
                         phase 3 : les colonnes 0..1 et 30..31 seulement (montants)
  sliding_door_side_*    colonnes 12..19 (tranche du battant, puis du montant) ; le reste ne sert qu'aux particules
  sliding_door_top       rangées 12..19
  hangar_door_front      toute l'image fermée, rangées 10..31 puis 20..31 à l'ouverture ; rangées 12..31 sous le caisson
  hangar_door_side, _top colonnes, rangées 12..19
  hangar_door_housing    rangées 0..11 (faces, bouts : colonnes 8..23), rangées 8..23 (dessus et dessous)
  hangar_shutter_*       faces entières ; fente de sortie en rangées 12..19 de _slot
  hangar_shutter_curtain, _curtain_edge   les 8, 16, 24 ou 32 dernières rangées : le dessin se coupe tous les 8 texels ;
                         les rangées 6..7 de _curtain_edge font la barre de joint entre deux cases
  hangar_shutter_seal    rangées 30..31 (faces) et 11..20 (dessus et dessous)
  conveyor_tube          colonnes et rangées 10..21 : faces du noyau et bout du bras ; quatre bras autour : bout au bord de l'image
                         pour les dessus et dessous, côté centre pour les flancs est et ouest
  piston_tube            colonnes 10..21, étirées sur toute la longueur de la tige : aucune marque en travers

Usage    : python -I -X utf8 tools/art_portes.py --out build/atelier/textures_portes
Dépend.  : Python 3.12, Pillow, tools/art_common.py.
"""
import argparse
import os
import sys

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))
from art_common import *   # noqa: E402,F401,F403

NS = "block_art"
BLOCK_ROLES = {}           # ce module n'ajoute aucun bloc à l'atelier commun
BLOCK_ZONES = {}
SANS_PALIER = {"piston_tube"}      # pièce animée, jamais sur un bloc posé : pas de _partial ni de _damaged (comme gen_textures)

NUIT_D, NUIT, NUIT_L, NUIT_W = (12, 22, 42), (22, 42, 74), (48, 84, 128), (128, 172, 208)     # hublots bleu nuit
VIS = shade(LI_D, 0.7)


# --------------------------------------------------------------------------------------
# Aides
# --------------------------------------------------------------------------------------
def tole(r, size=N, grime=3, scuffs=4, strength=0.8):
    """Fond commun : tôle gris clair de se_plate (mêmes teintes, même marbrure), patine légère."""
    t = Tex(size=size)
    noise_fill(t, r, LI_L, LI, LI_W, 0.10, g=4 * size // N)
    li_patina(t, r, grime=grime * size // N, scuffs=scuffs * size // N, strength=strength)
    return t


def pave(t, r, x0, y0, x1, y1, c, k=1.0, grain=0.03):
    """Rectangle grainé (bornes comprises) ; k < 1 laisse voir la tôle dessous."""
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            t.blend(x, y, li_grain(r, c, grain), k)


def hachures(t, r, x0, y0, x1, y1, sens=1, decal=0, usure=0.05):
    """Bande de danger : période 8 texels comme se_hazard (raccord exact d'une case à l'autre), un peu écaillée."""
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            k = (sens * x + y + decal) % 8
            c = (AMBER_L, AMBER, AMBER, AMBER_D)[k] if k < 4 else ANTH_DD
            if k < 4 and r.random() < usure:
                c = mix(CHR_D, CHR, r.random())
            t.set(x, y, li_grain(r, c, 0.03))


def vis(t, x, y):
    t.set(x, y, VIS)
    t.blend(x + 1, y + 1, WHITE, 0.35)


def joint_h(t, y, x0=0, x1=N - 1, k=0.8):
    for x in range(x0, x1 + 1):
        t.blend(x, y, LI_SEAM, k)
        t.blend(x, y + 1, WHITE, 0.35 * k)


def joint_v(t, x, y0, y1, k=0.8):
    for y in range(y0, y1 + 1):
        t.blend(x, y, LI_SEAM, k)
        t.blend(x + 1, y, WHITE, 0.35 * k)


# --------------------------------------------------------------------------------------
# Porte coulissante : deux battants gris clair dans un cadre anthracite
# --------------------------------------------------------------------------------------
class Porte:
    """Repères de hauteur du dessin (texels) : porte de deux cases (64 de haut) et porte d'une case (héritage, 32 de haut)."""

    def __init__(self, h, hublot, serrure, couture, danger):
        self.h, self.hublot, self.serrure, self.couture, self.danger = h, hublot, serrure, couture, danger


HAUTE = Porte(64, (9, 28), (34, 45), 49, (54, 57))
SIMPLE = Porte(32, (5, 13), (14, 22), None, (25, 28))


def porte_face(name, p):
    """Les deux battants, symétriques : cadre anthracite d'un pixel aux bords extérieurs (deux portes voisines n'ont qu'un montant),
    linteau à coins coupés, hublot étroit bleu nuit, serrure anthracite à cheval sur le joint avec son voyant vert, bande de danger au
    pied. Rien ne marque la jonction des deux cases (rangées 31 et 32)."""
    r = rng_for(name, NS)
    t = tole(r, 64, grime=2, scuffs=3)
    h = p.h

    def deux(x, y, c, k=1.0):                               # même texel sur les deux battants
        t.blend(x, y, li_grain(r, c, 0.03), k)
        t.blend(31 - x, y, li_grain(r, c, 0.03), k)

    def boite(x0, y0, x1, y1, c, k=1.0):
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                deux(x, y, c, k)

    # Battant : arête claire dehors et en haut, chant à l'ombre près du joint, joint de caoutchouc.
    boite(2, 3, 2, h - 4, WHITE, 0.45)
    boite(2, 3, 13, 3, WHITE, 0.45)
    boite(13, 3, 13, h - 4, LI_D, 0.75)
    boite(14, 3, 14, h - 4, ANTH_L)
    boite(15, 3, 15, h - 4, ANTH_DD)
    # Cadre : montants, linteau à coins coupés, seuil.
    boite(0, 0, 0, h - 1, ANTH_D)
    boite(1, 0, 1, h - 1, ANTH)
    boite(0, 0, 15, 0, ANTH_D)
    boite(1, 1, 15, 1, ANTH)
    boite(2, 2, 15, 2, ANTH_DD)
    boite(2, h - 3, 15, h - 3, ANTH_DD)
    boite(1, h - 2, 15, h - 2, ANTH_L)
    boite(0, h - 1, 15, h - 1, ANTH_D)
    coin = 4 if h == 64 else 3
    for j in range(coin):
        boite(2, 3 + j, 1 + coin - j, 3 + j, ANTH)
        deux(2 + coin - j, 3 + j, ANTH_DD, 0.55)
    # Hublot : cadre anthracite à coins coupés, verre bleu nuit, reflets en biais.
    y0, y1 = p.hublot
    boite(5, y0, 10, y1, ANTH_D)
    for (x, y) in ((5, y0), (10, y0), (5, y1), (10, y1)):
        for xx in (x, 31 - x):
            t.set(xx, y, li_grain(r, LI, 0.03))
    boite(6, y1 + 1, 9, y1 + 1, WHITE, 0.4)
    for y in range(y0 + 1, y1):
        f = (y - y0 - 1) / max(1, y1 - y0 - 2)
        for x in range(6, 10):
            for xx in (x, x + 16):                          # reflets du même côté sur les deux battants (même lumière)
                c = mix(NUIT, NUIT_D, f)
                k = (xx % 16 - 6) + (y - y0)
                if k in (4, 5):
                    c = mix(c, NUIT_W, 0.75 if k == 4 else 0.4)
                elif k in (7, 15):
                    c = mix(c, NUIT_L, 0.7)
                t.set(xx, y, li_grain(r, c, 0.04))
    # Serrure à cheval sur le joint : plaque anthracite, petit voyant vert, poignée chromée.
    y0, y1 = p.serrure
    for y in range(y0, y1 + 1):
        boite(11 if y in (y0, y1) else 10, y, 14, y, ANTH_L if y == y0 else (ANTH_D if y == y1 else ANTH))
    boite(9, y0 + 1, 9, y1 - 1, LI_D, 0.5)
    boite(11, y1 + 1, 13, y1 + 1, WHITE, 0.4)
    boite(11, y0 + 1, 13, y0 + 3, ANTH_DD)
    boite(11, y0 + 2, 12, y0 + 2, LED_G)
    if h == 64:
        boite(11, y0 + 1, 12, y0 + 1, LED_G)
    boite(12, y0 + 5, 13, y1 - 1, ANTH_DD)
    boite(12, y0 + 5, 12, y1 - 2, CHR_L)
    boite(12, y0 + 5, 12, y0 + 5, CHR_W)
    # Couture et vis.
    if p.couture:
        for y, c, k in ((p.couture, LI_SEAM, 0.8), (p.couture + 1, WHITE, 0.35)):
            boite(2, y, 13, y, c, k)
        for x, y in ((4, 30), (4, p.couture - 3)):
            for xx in (x, 31 - x):
                vis(t, xx, y)
    # Bande de danger, en chevrons d'un battant à l'autre.
    y0, y1 = p.danger
    hachures(t, r, 2, y0, 13, y1, sens=1, decal=1)
    hachures(t, r, 18, y0, 29, y1, sens=-1, decal=0)
    boite(2, y0 - 1, 13, y0 - 1, ANTH_D, 0.85)
    boite(2, y1 + 1, 13, y1 + 1, ANTH_D, 0.85)
    return t


def porte_chant(name, p):
    """Tranche d'un battant (colonnes 12..19) : lèvres gris clair, gorge de caoutchouc, pênes chromés au droit de la serrure et du
    hublot. Le reste : tôle, pour les particules."""
    r = rng_for(name, NS)
    t = tole(r, 64)
    h = p.h
    for y in range(h):
        for x, c in zip(range(12, 20), (LI_L, LI_D, ANTH_D, ANTH_DD, ANTH_DD, ANTH_D, LI_D, LI_L)):
            t.set(x, y, li_grain(r, c, 0.03))
    penes = [p.serrure] + ([(14, 19)] if h == 64 else [])
    for y0, y1 in penes:
        pave(t, r, 13, y0, 18, y1, ANTH_L)
        pave(t, r, 14, y0 + 1, 17, y1 - 1, CHR)
        pave(t, r, 14, y0 + 1, 17, y0 + 1, CHR_W)
        pave(t, r, 14, y1 - 1, 17, y1 - 1, CHR_D)
    for y, c in ((0, ANTH_D), (1, ANTH), (h - 2, ANTH), (h - 1, ANTH_D)):
        pave(t, r, 12, y, 19, y, c)
    return t


def moitie(t, dy):
    """Case de 32 × 32 texels prise dans le grand dessin de 64 (colonnes 0..31, rangées dy..dy + 31)."""
    out = Tex()
    for y in range(N):
        for x in range(N):
            out.set(x, y, t.get(x, y + dy))
    return out


def sliding_front(name, half=None):
    t = porte_face("sliding_door_front" + ("_haute" if half else ""), HAUTE if half else SIMPLE)
    return moitie(t, 32 if half == "lower" else 0)


def sliding_side(name, half=None):
    t = porte_chant("sliding_door_side" + ("_haute" if half else ""), HAUTE if half else SIMPLE)
    return moitie(t, 32 if half == "lower" else 0)


def sliding_top(name):
    """Dessus et dessous (rangées 12..19) : rail anthracite, gorge et galets chromés."""
    r = rng_for(name, NS)
    t = tole(r)
    for y, c in zip(range(12, 20), (ANTH, ANTH_L, ANTH_D, ANTH_DD, ANTH_DD, ANTH_D, ANTH_L, ANTH)):
        pave(t, r, 0, y, 31, y, c)
    for x in (4, 12, 18, 26):
        pave(t, r, x, 15, x + 1, 16, CHR)
        t.set(x, 15, CHR_W)
    return t


# --------------------------------------------------------------------------------------
# Porte de hangar d'origine (blocs côte à côte, rideau qui remonte) : lames de 8 px
# --------------------------------------------------------------------------------------
LAME = (WHITE, LI_W, None, None, None, None, None, None, None, None, LI, LI_D, LI_SEAM, ANTH_DD, ANTH, ANTH_D)


def hangar_front(name):
    """Deux larges lames par case (période 16 texels : raccord exact en hauteur), séparées par une gorge anthracite ; joints verticaux
    en quinconce, jamais au bord de la case."""
    r = rng_for(name, NS)
    t = tole(r, grime=2, scuffs=3)
    for y in range(N):
        c = LAME[y % 16]
        if c is not None:
            pave(t, r, 0, y, 31, y, c, 1.0 if y % 16 >= 11 else 0.6)
    for x, y0 in ((7, 0), (23, 16)):
        joint_v(t, x, y0 + 1, y0 + 11)
        for dx in (-3, 4):
            vis(t, x + dx, y0 + 3)
            vis(t, x + dx, y0 + 9)
    return t


def hangar_side(name):
    """Tranche des lames (colonnes 12..19), aux mêmes rangées que la face ; axe d'articulation chromé."""
    r = rng_for(name, NS)
    t = tole(r)
    for y in range(N):
        c = LAME[y % 16]
        pave(t, r, 12, y, 19, y, c or LI, 1.0 if c else 0.5)
    for y0 in (0, 16):
        pave(t, r, 14, y0 + 4, 17, y0 + 7, ANTH_D)
        pave(t, r, 15, y0 + 5, 16, y0 + 6, CHR_L)
    return t


def hangar_top(name):
    """Dessus et dessous de chaque rideau, vus pendant la course (rangées 12..19) : joint de caoutchouc entre deux lèvres d'acier. Pas
    de hachures : la même image sert aux deux faces de chaque case, le jaune se répéterait sur tout le vantail."""
    r = rng_for(name, NS)
    t = tole(r)
    for y, c in zip(range(12, 20), (LI, ANTH, ANTH_D, ANTH_DD, ANTH_DD, ANTH_D, ANTH, LI)):
        pave(t, r, 0, y, 31, y, c)
    for x in range(3, 32, 8):
        pave(t, r, x, 13, x + 1, 13, CHR_D)
        pave(t, r, x, 18, x + 1, 18, CHR_D)
    return t


def hangar_housing(name):
    """Caisson : linteau gris clair à bande de danger (rangées 0..11), dessus et dessous (rangées 8..23) à gorge anthracite au droit du
    rideau. Rangées 8..11 communes aux deux : lèvre claire puis ombre."""
    r = rng_for(name, NS)
    t = tole(r)
    pave(t, r, 0, 0, 31, 0, WHITE, 0.5)
    pave(t, r, 0, 2, 31, 2, ANTH_D)
    hachures(t, r, 0, 3, 31, 6)
    pave(t, r, 0, 7, 31, 7, ANTH_D)
    pave(t, r, 0, 10, 31, 10, LI_D)
    for y, c in zip(range(11, 21), (ANTH_L, ANTH, ANTH_D, ANTH_DD, ANTH_DD, ANTH_DD, ANTH_DD, ANTH_D, ANTH, ANTH_L)):
        pave(t, r, 0, y, 31, y, c)
    for x in range(1, 32, 4):                               # brosses de la gorge
        pave(t, r, x, 14, x + 1, 17, ANTH_D)
    pave(t, r, 0, 21, 31, 21, LI_D)
    return t


# --------------------------------------------------------------------------------------
# Porte de hangar à caisson : caisson, rideau, barre de joint
# --------------------------------------------------------------------------------------
def shutter_front(name):
    """Caisson, faces : châssis gris clair, baie anthracite où l'on voit le rideau enroulé (cylindre chromé couché, montants étroits :
    d'un caisson à l'autre il se lit d'un seul tenant), bande de danger puis lèvre au bord de sortie (bas de l'image)."""
    r = rng_for(name, NS)
    t = tole(r)
    pave(t, r, 0, 0, 31, 0, WHITE, 0.5)
    x0, y0, x1, y1 = 3, 4, 28, 19
    pave(t, r, x0, y0, x1, y1, ANTH_DD)
    pave(t, r, x0, y0, x1, y0, ANTH_D)
    rouleau = ((0, CHR_DD), (0.12, CHR_D), (0.30, CHR_L), (0.42, WHITE), (0.55, CHR_L), (0.75, CHR), (0.9, CHR_D), (1, CHR_DD))
    for y in range(y0 + 2, y1 - 1):
        c = ramp(rouleau, (y - y0 - 1.5) / (y1 - y0 - 3))
        if y in (y0 + 4, y0 + 8, y0 + 11):                  # tours du rideau : une spire se devine tous les 3 ou 4 texels
            c = shade(c, 0.8)
        pave(t, r, x0 + 3, y, x1 - 3, y, c, 1.0, 0.02)
    for x in (x0 + 2, x1 - 2):                              # flasques et bouts d'arbre
        pave(t, r, x, y0 + 1, x, y1 - 1, ANTH_L)
    for x in (x0 + 1, x1 - 1):
        pave(t, r, x, y0 + 7, x, y1 - 7, CHR_D)
    for x, y in ((x0, y0), (x1, y0), (x0, y1), (x1, y1)):
        t.set(x, y, li_grain(r, LI_D))
    pave(t, r, x0 + 1, y1 + 1, x1 - 1, y1 + 1, WHITE, 0.45)
    for x in (1, 30):
        for y in (3, 19):
            t.set(x, y, VIS)
    pave(t, r, 0, 22, 31, 22, ANTH_D)
    hachures(t, r, 0, 23, 31, 27)
    pave(t, r, 0, 28, 31, 28, ANTH_D)
    pave(t, r, 0, 31, 31, 31, ANTH)
    return t


def shutter_side(name):
    """Caisson, bouts : flasque du moteur d'enroulement (disque anthracite boulonné, bague et moyeu chromés) sur le châssis gris
    clair ; la lèvre du bas suit celle des faces, entaillée au droit du rideau."""
    r = rng_for(name, NS)
    t = tole(r)
    pave(t, r, 0, 0, 31, 0, WHITE, 0.5)
    cx, cy = 15.5, 12.5
    for y in range(N):
        for x in range(N):
            dx, dy = x - cx, y - cy
            d = math.hypot(dx, dy)
            haut = dx + dy < 0                              # lumière d'en haut à gauche : deux tons par bague, pas de dégradé
            for rayon, clair, sombre in ((2.0, CHR_W, CHR), (3.3, ANTH_DD, ANTH_DD), (5.2, CHR_L, CHR), (6.0, ANTH_DD, ANTH_DD),
                                         (9.0, ANTH, ANTH), (9.9, ANTH_L, ANTH_DD)):
                if d < rayon:
                    t.set(x, y, li_grain(r, clair if haut else sombre, 0.02))
                    break
    for sx in (-1, 1):                                      # quatre boulons du flasque, en croix
        for x, y in ((cx + sx * 7.5, cy - 0.5), (cx - 0.5, cy + sx * 7.5)):
            x, y = int(math.floor(x)), int(math.floor(y))
            pave(t, r, x, y, x + 1, y + 1, CHR_D)
            t.set(x, y, CHR_L)
    for x, y in ((3, 3), (28, 3), (3, 24), (28, 24)):
        t.set(x, y, VIS)
    pave(t, r, 0, 28, 31, 28, ANTH_D)
    pave(t, r, 0, 31, 31, 31, ANTH)
    pave(t, r, 10, 28, 21, 31, ANTH)
    pave(t, r, 12, 29, 19, 31, ANTH_DD)
    return t


def shutter_top(name):
    """Caisson, face du support : couture en croix de la tôle (comme se_plate) et quatre platines boulonnées aux coins."""
    r = rng_for(name, NS)
    t = tole(r)
    joint_h(t, 15)
    joint_v(t, 15, 0, 31)
    for x, y in ((2, 2), (26, 2), (2, 26), (26, 26)):
        pave(t, r, x, y, x + 3, y + 3, ANTH)
        pave(t, r, x, y, x + 3, y, ANTH_L)
        pave(t, r, x, y + 3, x + 3, y + 3, ANTH_D)
        pave(t, r, x + 1, y + 1, x + 2, y + 2, CHR)
        t.set(x + 1, y + 1, CHR_W)
    return t


def shutter_slot(name):
    """Caisson, face de sortie : fente sur toute la largeur (rangées 12..19), brosses, lèvres anthracite. Pas de hachures : la bande des
    faces et la barre du rideau portent déjà le danger."""
    r = rng_for(name, NS)
    t = tole(r)
    for y, c in ((8, LI_SEAM), (9, ANTH_L), (10, ANTH), (11, ANTH_D), (20, ANTH_D), (21, ANTH), (22, ANTH_L), (23, LI_SEAM)):
        pave(t, r, 0, y, 31, y, c)
    pave(t, r, 0, 12, 31, 19, ANTH_DD)
    pave(t, r, 0, 14, 31, 17, INK)
    for x in range(0, 32, 4):
        pave(t, r, x, 12, x + 1, 13, ANTH_D)
        pave(t, r, x + 2, 18, x + 3, 19, ANTH_D)
    for x in (7, 23):
        for y in (4, 27):
            vis(t, x, y)
    return t


def shutter_curtain(name):
    """Rideau : deux larges lames par case (8 px), chacune pliée en son milieu. Le rideau descend par quarts de case (8 texels) : une
    lame coupée au pli reste une lame plus courte, la gorge anthracite finit toujours chaque case (rangées 30..31, sous la barre de
    joint quand la case est entièrement déroulée)."""
    r = rng_for(name, NS)
    t = tole(r, grime=2, scuffs=3)
    lame = {0: (WHITE, 0.6), 6: (LI, 0.7), 7: (LI_SEAM, 0.75), 8: (WHITE, 0.45), 12: (LI, 0.6), 13: (LI_D, 1.0), 14: (ANTH, 1.0), 15: (ANTH_DD, 1.0)}
    for y in range(N):
        if y % 16 in lame:
            c, k = lame[y % 16]
            pave(t, r, 0, y, 31, y, c, k)
    for y0 in (0, 16):                                      # articulations de la gorge
        for x in (7, 23):
            pave(t, r, x, y0 + 13, x + 1, y0 + 15, ANTH_L)
            t.set(x, y0 + 13, CHR_L)
    return t


def shutter_edge(name):
    """Tranche du rideau, aux mêmes rangées que les lames ; la gorge (rangées 6..7) sert de barre de joint entre deux cases."""
    r = rng_for(name, NS)
    t = Tex()
    lame = (LI_W, LI_L, LI, LI, LI, LI, LI_D, LI_SEAM, LI_L, LI, LI, LI, LI, LI_D, ANTH, ANTH_DD)
    for y in range(N):
        pave(t, r, 0, y, 31, y, ANTH if y == 6 else (ANTH_D if y == 7 else lame[y % 16]))
    for y0 in (0, 16):
        pave(t, r, 14, y0 + 9, 17, y0 + 12, ANTH_D)
        pave(t, r, 15, y0 + 10, 16, y0 + 11, CHR_L)
    return t


def shutter_seal(name):
    """Barre au bord mobile du rideau : hachures de danger, joint de caoutchouc aux arêtes du dessous."""
    r = rng_for(name, NS)
    t = Tex()
    hachures(t, r, 0, 0, 31, 31)
    for y in (11, 12, 19, 20):
        pave(t, r, 0, y, 31, y, ANTH_D)
    return t


# --------------------------------------------------------------------------------------
# Tube de convoyeur, tige de piston
# --------------------------------------------------------------------------------------
TUBE = (LI_D, LI_W, LI_L, LI_L, LI_L, LI_L, LI_L, LI_L, LI_L, LI_L, LI_W, LI_D)     # profil en travers, symétrique (le tube tourne)
BAGUE = (AMBER, ANTH_D)                                                            # depuis le bout : deux tubes font 1 px d'ambre


def conveyor_tube(name):
    """Tube carré gris clair, sobre : il se pose par dizaines. Une seule bague par bras, au bout (lèvre ambre puis anthracite, comme le
    collier de se_port), couture discrète contre le noyau, trappe de visite gris clair sur le noyau.
    Le bout du bras est au bord de l'image pour les dessus et dessous, côté centre pour les flancs (uv de conveyor_tube_arm)."""
    r = rng_for(name, NS)
    t = tole(r, grime=2, scuffs=2, strength=0.5)
    a = 10                                                  # premier texel de la fenêtre du noyau

    def bras(d, q):                                         # d : distance au bout, q : position en travers
        c = BAGUE[d] if d < 2 else (LI if d == 9 else TUBE[q])
        return li_grain(r, c, 0.025)

    for d in range(10):
        for q in range(12):
            t.set(a + q, d, bras(d, q))                     # dessus
            t.set(a + q, 31 - d, bras(d, q))                # dessous
            t.set(9 - d, a + q, bras(d, q))                 # flanc est
            t.set(22 + d, a + q, bras(d, q))                # flanc ouest
    for y in range(12):
        for x in range(12):
            e = min(x, y, 11 - x, 11 - y)
            coin = (x in (2, 9)) and (y in (2, 9))
            c = (LI_D, LI_W, LI_SEAM)[e] if e < 3 else LI_L
            if coin:
                c = LI_L
            elif e == 3:
                c = LI_W if y == 3 or x == 3 else LI_L
            t.set(a + x, a + y, li_grain(r, c, 0.025))
    return t


def piston_tube(name):
    """Tige chromée : reflet long de cylindre, sans aucune marque en travers (l'image est étirée sur toute la course)."""
    r = rng_for(name, NS)
    t = Tex()
    stops = ((0, CHR_DD), (0.10, CHR_D), (0.24, CHR), (0.38, CHR_L), (0.48, CHR_W), (0.58, WHITE), (0.66, CHR_L), (0.8, CHR),
             (0.92, CHR_D), (1, CHR_DD))
    cols = [shade(ramp(stops, ((x - 10) % 12 + 0.5) / 12), 1 + r.uniform(-0.02, 0.02)) for x in range(N)]
    for y in range(N):
        for x in range(N):
            t.set(x, y, li_grain(r, cols[x], 0.006))
    return t


TEXTURES_PORTES = {
    "sliding_door_front": sliding_front,
    "sliding_door_front_upper": lambda n: sliding_front(n, "upper"),
    "sliding_door_front_lower": lambda n: sliding_front(n, "lower"),
    "sliding_door_side": sliding_side,
    "sliding_door_side_upper": lambda n: sliding_side(n, "upper"),
    "sliding_door_side_lower": lambda n: sliding_side(n, "lower"),
    "sliding_door_top": sliding_top,
    "hangar_door_front": hangar_front,
    "hangar_door_side": hangar_side,
    "hangar_door_top": hangar_top,
    "hangar_door_housing": hangar_housing,
    "hangar_shutter_front": shutter_front,
    "hangar_shutter_side": shutter_side,
    "hangar_shutter_top": shutter_top,
    "hangar_shutter_slot": shutter_slot,
    "hangar_shutter_curtain": shutter_curtain,
    "hangar_shutter_curtain_edge": shutter_edge,
    "hangar_shutter_seal": shutter_seal,
    "conveyor_tube": conveyor_tube,
    "piston_tube": piston_tube,
}


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("Usage")[0], formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", required=True, help="dossier de sortie (jamais src/ : l'installation est faite à part)")
    a = ap.parse_args()
    out = os.path.abspath(a.out)
    if os.path.commonpath([out, os.path.join(ROOT, "src")]) == os.path.join(ROOT, "src"):
        raise SystemExit("refusé : --out est dans src/")
    os.makedirs(out, exist_ok=True)
    n = 0
    for name, fn in TEXTURES_PORTES.items():
        t = fn(name)
        paliers = [("", t)]
        if name not in SANS_PALIER:
            paliers += [("_partial", stage_partial(t, name, NS)), ("_damaged", stage_damaged(t, name, NS))]
        for suffixe, img in paliers:
            img.image().save(os.path.join(out, name + suffixe + ".png"))
            n += 1
    print("%d fichiers écrits dans %s" % (n, out))


if __name__ == "__main__":
    main()
