#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures 32 × 32 de la famille mécanique (2 texels par px) : train d'atterrissage, plaque magnétique, rotor, charnière, piston et leurs
têtes, suspensions de roue. Le reste de ces blocs vient des matières communes se_*. Zones uv en px (0..16), à la taille des faces ;
couleurs et aides de art_common. Graines : rng_for(nom, "block_art").

Vocabulaire commun à la famille, pour que les blocs se lisent comme une même série :
  - pivots : moyeu chromé dans une bague anthracite, chemise ambre (ce qui bouge) ;
  - aimants : bobine de cuivre en anneau autour d'un noyau d'acier (train et plaque magnétique).
"""
import math

from art_common import *

BLOCK_ZONES = {}
BLOCK_ROLES = {}


def rng(name):
    return rng_for(name, "block_art")


# ---------------------------------------------------------------------------------------------------------------- motifs communs
def zones_de(bloc, t, role):
    """Accès court aux zones d'un rôle : z("nom") -> AtZone."""
    return lambda nom: AtZone(t, role, nom, BLOCK_ZONES[bloc])


def fond(r, base=ANTH, dark=ANTH_D, light=ANTH_L):
    t = Tex(base)
    noise_fill(t, r, base, dark, light, 0.06)
    return t


def disque(z, r, anneaux, cu=None, cv=None, grain=0.03, lumiere=0.0):
    """Disque concentrique : anneaux = [(rayon px, couleur), …] du centre vers le bord, la dernière couleur remplit le reste.
    lumiere : reflet en sablier (haut et bas clairs), pour un métal tourné."""
    cu = (z.w / z.q / 2) if cu is None else cu
    cv = (z.h / z.q / 2) if cv is None else cv

    def px(i, j):
        du, dv = z.u(i) - cu, z.v(j) - cv
        d = math.hypot(du, dv)
        c = anneaux[-1][1]
        for ray, col in anneaux:
            if d <= ray:
                c = col
                break
        if lumiere and d > 0.3:
            c = shade(c, 1.0 + lumiere * math.cos(4 * math.atan2(dv, du)))
        return li_grain(r, c, grain)
    z.fill(px)


def boulons(z, n, rayon, c, cu=None, cv=None, a0=0.0):
    cu = (z.w / z.q / 2) if cu is None else cu
    cv = (z.h / z.q / 2) if cv is None else cv
    for k in range(n):
        a = a0 + 2 * math.pi * k / n
        z.set(z.i(cu + rayon * math.cos(a)), z.j(cv + rayon * math.sin(a)), c)


def ambre(z, r, usure=0.12, vertical=False):
    """Peinture ambre écaillée aux arêtes (pièces mobiles)."""
    z.fill(lambda i, j: li_grain(r, AMBER, 0.05))
    (z.vline if vertical else z.hline)(0, AMBER_L, 0.75)
    (z.vline if vertical else z.hline)(-1, AMBER_D, 0.7)
    for i in range(z.w):
        for j in range(z.h):
            if (i in (0, z.w - 1) or j in (0, z.h - 1)) and r.random() < usure:
                z.blend(i, j, ANTH, 0.55)


def tole(z, r, base=LI, haut=LI_W, bas=LI_SEAM):
    """Petite pièce de tôle claire : arête haute claire, pied sombre."""
    z.fill(lambda i, j: li_grain(r, base, 0.03))
    z.hline(0, haut, 0.7)
    z.hline(-1, bas, 0.6)


def aimant(z, r, noyau=2.6, bobine=3.8, n_vis=4):
    """Électroaimant vu de face : fond anthracite, bobine de cuivre en anneau (spires), noyau d'acier rayé par les chocs."""
    cu, cv = z.w / z.q / 2, z.h / z.q / 2

    def px(i, j):
        du, dv = z.u(i) - cu, z.v(j) - cv
        d = math.hypot(du, dv)
        if d < noyau - 0.5:
            return li_grain(r, mix(CHR, CHR_L, 0.3 + 0.3 * math.cos(2 * math.atan2(dv, du) + 0.8)), 0.05)
        if d < noyau:
            return li_grain(r, CHR_DD, 0.03)
        if d < bobine:
            spire = math.sin(math.atan2(dv, du) * 14)
            return li_grain(r, mix(CU, CU_L, 0.55) if spire > 0.25 else CU_D if spire < -0.5 else CU, 0.05)
        if d < bobine + 0.55:
            return li_grain(r, ANTH_DD, 0.03)
        return li_grain(r, ANTH, 0.05)
    z.fill(px)
    z.hline(0, ANTH_L, 0.8)
    z.vline(0, ANTH_L, 0.5)
    z.hline(-1, ANTH_DD, 0.7)
    z.vline(-1, ANTH_DD, 0.5)
    for (i, j) in ((1, 1), (-2, 1), (1, -2), (-2, -2))[:n_vis]:
        z.set(i, j, CHR_D)


def pivot(z, r):
    """Bout d'un pivot vu de face : écrou chromé, gorge, bague ambre. Zone 8 × 8 centrée : sert à tout rayon jusqu'à 4 px."""
    disque(z, r, [(0.75, CHR_D), (1.6, CHR_L), (2.0, CHR_DD), (2.8, ANTH), (3.25, ANTH_D), (9, AMBER)], grain=0.02)


def chemise(z, r, bague=2.5):
    """Flanc d'un pivot, u le long de l'axe : bagues ambre aux deux bouts, fût anthracite graissé entre elles."""
    q = z.q
    b = int(bague * q)

    def px(i, j):
        k = min(i, z.w - 1 - i)
        if k < b:
            return li_grain(r, AMBER_L if j == 0 else AMBER_D if j == z.h - 1 else AMBER, 0.04)
        return li_grain(r, ANTH_DD if k == b else mix(ANTH, ANTH_L, 0.6) if j in (1, 2) else ANTH, 0.04)
    z.fill(px)


def flasque(z, r, trous=()):
    """Longeron de tôle claire vu de côté : arête claire en haut, pied sombre, trous d'allègement (u0, v0, u1, v1) en px."""
    tole(z, r)
    for (u0, v0, u1, v1) in trous:
        z.box(u0, v0, u1, v1, ANTH_D)
        i0, i1, j0, j1 = z.i(u0), z.i(u1 - 1e-3), z.j(v0), z.j(v1 - 1e-3)
        z.rect(i0, j0, i1, j0, ANTH_DD, 1.0)
        z.rect(i0, j1 + 1, i1, j1 + 1, LI_W, 0.6)


# ---------------------------------------------------------------------------------------------------------------- train d'atterrissage
# Bloc couché dans le repère du modèle : semelle aimantée à z = 0 (face avant : le patin de LandingGearBlock), embase à z = 32, long axe
# du patin selon y (48 px). Rôles : « sole » (aimants, flanc à hachures), « leg » (pivots), « strut » (tibia, cuisses).
BLOCK_ZONES["landing_gear"] = {
    ("sole", "magnet"): (0.0, 0.0, 12.0, 11.0),
    ("sole", "flank"): (12.0, 0.0, 16.0, 16.0),         # chant du patin : u de la semelle (gauche) vers le dessus, v le long
    ("leg", "hub"): (0.0, 0.0, 8.0, 8.0),               # bout d'un pivot, centré en (4, 4)
    ("leg", "bush13"): (0.0, 8.5, 13.5, 12.0),          # chemises des pivots (u le long de l'axe)
    ("leg", "bush10"): (0.0, 12.5, 10.5, 15.5),
    ("strut", "shin"): (0.0, 0.0, 7.0, 15.5),           # tibia, u en travers, v le long
    ("strut", "thigh"): (7.5, 0.0, 12.0, 14.0),         # cuisse vue de côté (4,5 de haut, 13 de long)
    ("strut", "edge"): (12.5, 0.0, 15.0, 14.0),
}


def lg_sole(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("landing_gear", t, "sole")
    aimant(z("magnet"), r, 2.7, 4.1)
    f = z("flank")                                      # 8 × 32 texels : liseré clair, hachures au milieu, arête claire du dessus
    f.fill(lambda i, j: li_grain(r, LI, 0.03))
    for i in range(2, 6):
        for j in range(f.h):
            f.set(i, j, li_grain(r, HAZ_Y if ((i + j) // 4) % 2 == 0 else HAZ_K, 0.05))
    f.vline(0, LI_SEAM, 0.7)
    f.vline(1, LI_SEAM, 0.35)
    f.vline(-1, LI_W, 0.7)
    return t


def lg_leg(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("landing_gear", t, "leg")
    pivot(z("hub"), r)
    chemise(z("bush13"), r)
    chemise(z("bush10"), r)
    return t


def lg_strut(name):
    r = rng(name)
    t = fond(r, LI, LI_D, LI_L)
    z = zones_de("landing_gear", t, "strut")
    s = z("shin")                                       # 14 × 31 : creux anthracite entre deux nervures, conduite chromée
    tole(s, r)
    s.vline(0, LI_W, 0.6)
    s.vline(-1, LI_SEAM, 0.6)
    s.rect(4, 5, 9, 24, ANTH, 1.0)
    s.rect(4, 5, 9, 5, ANTH_DD, 1.0)
    s.rect(4, 5, 4, 24, ANTH_DD, 1.0)
    s.rect(6, 6, 7, 24, CHR, 1.0)
    s.rect(6, 6, 6, 24, CHR_L, 1.0)
    for j in (3, 27):
        for i in (3, 10):
            s.screw(i, j)
    c = z("thigh")                                      # 9 × 28 : deux trous d'allègement
    c.fill(lambda i, j: li_grain(r, LI, 0.03))
    c.vline(0, LI_W, 0.7)
    c.vline(-1, LI_SEAM, 0.7)
    for j0 in (5, 16):
        c.rect(3, j0, 5, j0 + 6, ANTH_D, 1.0)
        c.rect(3, j0, 5, j0, ANTH_DD, 1.0)
        c.rect(3, j0 + 7, 5, j0 + 7, LI_W, 0.6)
    e = z("edge")
    e.fill(lambda i, j: li_grain(r, LI, 0.03))
    e.vline(0, LI_W, 0.6)
    e.vline(-1, LI_D, 0.6)
    li_patina(t, r, grime=2, scuffs=3, strength=0.6)
    return t


BLOCK_ROLES["landing_gear"] = lambda: {"sole": lg_sole, "leg": lg_leg, "strut": lg_strut}


# ---------------------------------------------------------------------------------------------------------------- plaque magnétique
# Semelle de 4 px contre la face avant (z = 0, le patin), fût de 6 × 6 jusqu'au dos : la forme de collision de MagneticPlateBlock. Rôle
# « coil » (aimant et cadre hachuré, vus de face) et « rim » (chant à fentes : on y voit le bobinage).
BLOCK_ZONES["magnetic_plate"] = {
    ("coil", "magnet"): (2.0, 2.0, 14.0, 14.0),         # semelle vue de face (u = 16 - x)
    ("coil", "frame"): (0.0, 0.0, 16.0, 16.0),          # cadre autour, même repère : seules les rives se voient
    ("rim", "slot"): (0.0, 0.0, 10.0, 3.0),             # chant : v = 0 côté coque
    ("rim", "corner"): (0.0, 4.0, 5.0, 7.5),
}


def mp_coil(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = zones_de("magnetic_plate", t, "coil")
    c = z("frame")                                      # 32 × 32 : hachures en haut et en bas, tôle à gauche et à droite
    for j in (0, 1, 2, 3, 28, 29, 30, 31):
        for i in range(32):
            c.set(i, j, li_grain(r, HAZ_Y if ((i + j) // 4) % 2 == 0 else HAZ_K, 0.05))
    for j in (4, 27):
        c.hline(j, ANTH_DD, 1.0)
    for i in (0, 31):
        c.vline(i, LI_SEAM, 0.5, 4, 27)
    aimant(z("magnet"), r, 3.0, 4.7)
    return t


def mp_rim(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = zones_de("magnetic_plate", t, "rim")
    s = z("slot")                                       # 20 × 6 : deux fentes sur les spires de cuivre
    tole(s, r)
    for i0 in (2, 11):
        s.rect(i0, 1, i0 + 6, 4, ANTH_DD, 1.0)
        for i in range(i0 + 1, i0 + 6):
            s.set(i, 2, li_grain(r, CU_L if i % 2 else CU, 0.05))
            s.set(i, 3, li_grain(r, CU if i % 2 else CU_D, 0.05))
    tole(z("corner"), r, LI_D)
    return t


BLOCK_ROLES["magnetic_plate"] = lambda: {"coil": mp_coil, "rim": mp_rim}


# ---------------------------------------------------------------------------------------------------------------- rotor et sa tête
# Axe z, centre (8, 8). Base : couronne à z = 0 (plan de contact), pieds à z = 16. Tête : fût à z = 16, plateau vers z = 0. Un disque se
# dessine en bandes tournées : une bande de zone « … face » par diamètre, motif fonction de la distance au centre (bande centrée).
BLOCK_ZONES["rotor"] = {
    ("crown", "face"): (0.0, 0.0, 4.25, 15.25),         # couronne vue de l'avant, une bande par diamètre
    ("crown", "pan"): (5.0, 0.0, 9.25, 3.25),           # chant gradué
    ("crown", "post"): (10.0, 0.0, 14.0, 12.5),         # montant, v le long de l'axe
    ("crown", "box"): (5.0, 4.0, 9.0, 9.0),             # boîtier de commande
}
BLOCK_ZONES["rotor_head"] = {
    ("plate", "face"): (0.0, 0.0, 5.25, 16.0),          # plateau vu de l'avant (bande centrée en u = 2,125)
    ("plate", "under"): (5.5, 0.0, 10.75, 16.0),        # dessous du plateau (centrée en u = 7,625)
    ("plate", "pan"): (11.0, 0.0, 15.25, 5.25),         # chant du plateau
    ("plate", "stud"): (11.0, 6.0, 13.5, 8.5),
}


def bande(z, r, anneaux, points=(), grain=0.025, cu=2.125):
    """Bande diamétrale d'un disque, centrée en u = cu : anneaux comme disque() ; points = [(rayon px, couleur)] posés sur l'axe de la bande,
    aux deux bouts. La même bande habille les longs côtés des boîtes (0,01 px visible) : ils se fondent dans le disque."""
    disque(z, r, anneaux, cu=cu, grain=grain)
    mu = z.i(cu - 0.3)
    mv = z.h / z.q / 2
    for d, c in points:
        for v in (mv - d, mv + d - 0.01):
            for i in (mu, mu + 1):
                z.set(i, z.j(v), c)


def ro_crown(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("rotor", t, "crown")
    bande(z("face"), r, [(3.4, ANTH_DD), (4.6, INK), (5.1, CHR_DD), (5.6, CHR_W), (6.6, CHR_L), (7.0, CHR), (9, CHR_D)], points=((6.1, CHR_DD),))
    p = z("pan")                                        # 9 × 7 : chrome tourné, une graduation longue et deux courtes par pan
    li_brushed_rows(p, r, lambda j: (CHR_W, CHR_L, CHR_L, CHR, CHR, CHR_D, CHR_DD)[min(j, 6)])
    p.rect(4, 1, 4, 4, ANTH_D, 1.0)
    for i in (1, 7):
        p.rect(i, 1, i, 2, ANTH, 1.0)
    s = z("post")                                       # 8 × 25 : tôle claire, poignée anthracite au milieu
    s.fill(lambda i, j: li_grain(r, LI, 0.03))
    s.vline(0, LI_W, 0.6)
    s.vline(-1, LI_D, 0.7)
    s.hline(0, LI_W, 0.6)
    s.hline(-1, LI_D, 0.6)
    s.rect(2, 6, 5, 18, ANTH, 1.0)
    s.rect(2, 6, 5, 6, ANTH_DD, 1.0)
    s.rect(2, 6, 2, 18, ANTH_DD, 1.0)
    s.rect(3, 11, 5, 13, ANTH_L, 0.7)
    for j in (3, 21):
        s.screw(3, j)
    b = z("box")                                        # 8 × 10 : boîtier, voyant vert, bornes
    tole(b, r, ANTH, ANTH_L, ANTH_DD)
    b.rect(1, 2, 6, 4, ANTH_DD, 1.0)
    b.set(2, 3, LED_G)
    b.set(4, 3, LED_Y)
    b.rect(1, 6, 6, 7, CHR_D, 1.0)
    for i in (2, 5):
        b.set(i, 6, CHR_W)
    return t


def rh_plate(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("rotor_head", t, "plate")
    bande(z("face"), r, [(4.4, ANTH), (4.9, ANTH_DD), (6.9, LI), (7.35, LI_SEAM), (9, LI_L)], points=((5.9, LI_SEAM),))
    bande(z("under"), r, [(4.0, ANTH_DD), (5.4, ANTH), (5.8, ANTH_DD), (7.2, ANTH), (9, ANTH_L)], points=((6.5, CHR_D),))
    p = z("pan")                                        # 9 × 11 : v = 0 du côté de la base
    p.fill(lambda i, j: li_grain(r, LI if j < 3 else LI if j > 7 else HAZ_Y if ((i + j) // 3) % 2 == 0 else HAZ_K, 0.04))
    p.hline(2, LI_SEAM, 0.7)
    p.hline(8, LI_SEAM, 0.6)
    p.hline(0, LI_W, 0.6)
    p.hline(-1, LI_D, 0.6)
    s = z("stud")
    s.fill(lambda i, j: li_grain(r, CHR_L if 0 < i < 4 and 0 < j < 4 else CHR, 0.02))
    s.set(2, 2, CHR_DD)
    return t


BLOCK_ROLES["rotor"] = lambda: {"crown": ro_crown}
BLOCK_ROLES["rotor_head"] = lambda: {"plate": rh_plate}


# ---------------------------------------------------------------------------------------------------------------- charnière et sa tête
# Axe de rotation = x, au centre de la case de la tête (JointAxis#spawn) : 8 px devant la face avant de la base. Les flasques rondes sont donc
# dans le modèle de la tête : cylindres centrés sur l'axe, au dessin de révolution, ils ont l'air fixes quand la palette tourne entre eux.
BLOCK_ZONES["hinge"] = {
    ("yoke", "cheek"): (0.0, 0.0, 10.0, 8.0),           # joue vue de côté : u le long de z, v le long de y
    ("yoke", "front"): (11.0, 0.0, 14.5, 8.0),          # bout d'une joue, contre la flasque ronde
}
BLOCK_ZONES["hinge_head"] = {
    ("knuckle", "pan"): (0.0, 0.0, 15.0, 4.25),         # chant du cylindre : flasque, nœud central, flasque
    ("knuckle", "cap"): (0.0, 5.0, 7.0, 12.0),          # chapeau d'axe, centré en (3,5 ; 8,5)
    ("knuckle", "cap_side"): (8.0, 5.0, 11.0, 6.0),
    ("tongue", "face"): (0.0, 0.0, 9.0, 16.0),          # palette vue de l'avant
    ("tongue", "edge"): (9.5, 0.0, 14.5, 9.0),          # chant haut ou bas de la palette (v en travers)
    ("ring", "face"): (0.0, 0.0, 4.25, 15.5),           # flasque vue de côté, une bande par diamètre
}


def hi_yoke(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.08)
    z = zones_de("hinge", t, "yoke")
    c = z("cheek")                                      # 20 × 16 : longeron, fente graissée, vis
    c.hline(0, LI_W, 0.6)
    c.hline(-1, LI_SEAM, 0.6)
    c.rect(4, 5, 14, 10, ANTH, 1.0)
    c.rect(4, 5, 14, 5, ANTH_DD, 1.0)
    c.rect(4, 5, 4, 10, ANTH_DD, 1.0)
    c.rect(5, 7, 14, 8, CHR, 1.0)
    c.rect(5, 7, 14, 7, CHR_L, 1.0)
    for i in (2, 17):
        for j in (2, 13):
            c.screw(i, j)
    f = z("front")                                      # 7 × 16 : coussinet anthracite
    f.fill(lambda i, j: li_grain(r, ANTH if 0 < i < f.w - 1 else LI_D, 0.04))
    for j in range(1, f.h, 3):
        f.hline(j, ANTH_D, 0.8, 1, f.w - 2)
    return t


def hh_knuckle(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("hinge_head", t, "knuckle")
    p = z("pan")                                        # 30 × 9, symétrique : flasque claire 3 px, joint, nœud central chromé et graissé

    def px(i, j):
        k = min(i, 29 - i) if i < 30 else 0
        if k < 5:
            return li_grain(r, LI_D if k == 0 else LI, 0.03)
        if k == 5:
            return LI_SEAM
        if k == 6:
            return ANTH_DD
        if k in (8, 9):
            return li_grain(r, CHR_L if k == 8 else CHR_D, 0.03)
        return li_grain(r, mix(ANTH, ANTH_L, 0.35), 0.05)
    p.fill(px)
    c = z("cap")
    disque(c, r, [(0.8, ANTH_DD), (1.5, CHR_D), (2.4, CHR_L), (2.9, CHR_DD), (9, AMBER)], grain=0.02)
    z("cap_side").fill(lambda i, j: li_grain(r, AMBER_D if j else AMBER, 0.03))
    return t


def hh_tongue(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.08)
    z = zones_de("hinge_head", t, "tongue")
    f = z("face")                                       # 18 × 32 : cadre clair, creux du port, quatre boulons
    f.vline(0, LI_W, 0.6)
    f.vline(-1, LI_SEAM, 0.6)
    f.hline(0, LI_W, 0.6)
    f.hline(-1, LI_SEAM, 0.6)
    f.rect(1, 8, 16, 23, ANTH, 1.0)
    f.rect(1, 8, 16, 8, ANTH_DD, 1.0)
    f.rect(1, 23, 16, 23, ANTH_L, 1.0)
    for i in (3, 13):
        for j in (3, 27):
            f.rect(i, j, i + 1, j + 1, CHR_D, 1.0)
            f.set(i, j, CHR_W)
    e = z("edge")                                       # 10 × 18 : bande de hachures (pièce mobile) entre deux lisières de tôle
    e.fill(lambda i, j: li_grain(r, LI if i not in range(3, 7) else HAZ_Y if ((i + j) // 3) % 2 == 0 else HAZ_K, 0.05))
    e.vline(0, LI_W, 0.6)
    e.vline(-1, LI_D, 0.8)
    return t


def hh_ring(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = zones_de("hinge_head", t, "ring")
    bande(z("face"), r, [(3.6, ANTH_DD), (4.4, ANTH), (4.8, ANTH_DD), (7.0, LI), (7.3, LI_SEAM), (9, LI_L)], points=((6.0, LI_SEAM),))
    return t


BLOCK_ROLES["hinge"] = lambda: {"yoke": hi_yoke}
BLOCK_ROLES["hinge_head"] = lambda: {"knuckle": hh_knuckle, "tongue": hh_tongue, "ring": hh_ring}


# ---------------------------------------------------------------------------------------------------------------- piston et sa tête
# Axe z. Base couchée sur deux cases (z 0..32), bague de guidage à z = 0 : la tige 6 × 6 du jeu (template_piston_tube) sort de ce plan, au
# centre. Tête : tige 6 × 6 à z = 16, plateau vers z = 0.
BLOCK_ZONES["piston"] = {
    ("sleeve", "side"): (0.0, 0.0, 10.0, 10.0),         # fourreau : u le long de l'axe (période 10), v en travers ; réglet gradué
    ("sleeve", "valve"): (0.0, 11.0, 6.0, 15.0),        # distributeur vu de dessus
    ("sleeve", "nut"): (7.0, 11.0, 10.0, 14.0),
    ("gland", "face"): (0.0, 0.0, 5.25, 12.5),          # bague de guidage, une bande par diamètre
    ("gland", "pan"): (6.0, 0.0, 11.0, 1.5),
    ("gland", "rod"): (6.0, 3.0, 12.0, 9.0),            # bout de la tige rentrée
}
BLOCK_ZONES["piston_head"] = {
    ("pad", "corner"): (0.0, 0.0, 4.0, 4.0),
    ("pad", "corner_side"): (0.0, 5.0, 4.0, 10.5),      # flanc d'une cornière, v vers la base
}


def pi_sleeve(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("piston", t, "sleeve")
    s = z("side")                                       # 20 × 20 : arêtes claires, gorge au milieu, repères de course en travers (un long sur cinq)
    s.fill(lambda i, j: li_grain(r, ANTH, 0.05))
    s.hline(0, ANTH_L, 0.8)
    s.hline(1, ANTH_L, 0.4)
    s.hline(-1, ANTH_DD, 0.7)
    s.rect(0, 6, 19, 13, ANTH_D, 1.0)
    s.hline(6, ANTH_DD, 1.0)
    s.hline(13, ANTH_L, 0.6)
    for i in range(2, 20, 4):                           # repères isolés, centrés : aucun trait en long, qui ferait des lettres
        s.rect(i, 8 if i == 10 else 9, i, 11 if i == 10 else 10, LI_L if i == 10 else LI_D, 1.0)
    v = z("valve")                                      # 12 × 8 : deux électrovannes, voyant
    tole(v, r, ANTH, ANTH_L, ANTH_DD)
    for i0 in (1, 6):
        v.rect(i0, 2, i0 + 3, 5, CHR_D, 1.0)
        v.rect(i0, 2, i0 + 3, 2, CHR_L, 1.0)
    v.set(10, 6, LED_G)
    n = z("nut")
    n.fill(lambda i, j: li_grain(r, CHR_L if 0 < i < 5 and 0 < j < 5 else CHR, 0.03))
    n.rect(1, 1, 2, 2, CHR_DD, 1.0)
    return t


def pi_gland(name):
    r = rng(name)
    t = fond(r)
    z = zones_de("piston", t, "gland")
    bande(z("face"), r, [(4.0, ANTH_DD), (4.4, CHR_DD), (5.4, AMBER), (9, AMBER_L)], points=((4.9, AMBER_D),), cu=2.6)
    z("pan").fill(lambda i, j: li_grain(r, AMBER_L if j == 0 else AMBER_D, 0.03))
    k = z("rod")                                        # 12 × 12 : chrome tourné
    disque(k, r, [(0.8, CHR_DD), (1.6, CHR_L), (2.0, CHR), (9, CHR_L)], grain=0.02)
    for i in (0, -1):
        k.vline(i, CHR_DD, 0.8)
        k.hline(i, CHR_DD, 0.8)
    return t


def ph_pad(name):
    r = rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.08)
    z = zones_de("piston_head", t, "pad")
    c = z("corner")                                     # 8 × 8 : boulon chromé dans une cornière claire
    c.fill(lambda i, j: li_grain(r, LI, 0.03))
    c.hline(0, LI_W, 0.6)
    c.vline(0, LI_W, 0.4)
    c.hline(-1, LI_SEAM, 0.6)
    c.vline(-1, LI_SEAM, 0.5)
    c.rect(2, 2, 5, 5, CHR_D, 1.0)
    c.rect(2, 2, 4, 4, CHR_L, 1.0)
    c.rect(3, 3, 4, 4, CHR_DD, 1.0)
    s = z("corner_side")
    s.fill(lambda i, j: li_grain(r, LI, 0.03))
    s.hline(0, LI_W, 0.6)
    s.hline(-1, LI_SEAM, 0.7)
    s.rect(2, 4, 5, 6, ANTH_D, 1.0)
    return t


BLOCK_ROLES["piston"] = lambda: {"sleeve": pi_sleeve, "gland": pi_gland}
BLOCK_ROLES["piston_head"] = lambda: {"pad": ph_pad}


# ---------------------------------------------------------------------------------------------------------------- suspensions de roue
# Même carter pour les trois tailles ; face de montage z = 0, contre laquelle le jeu dessine la jambe (6 × 6, x 5..11, y 5..14,4). Grandissent
# avec la roue : le bossage rond, le bras, les ressorts, et le nombre de repères ambre (1, 2, 3).
SUSPENSIONS = {"wheel_suspension_1x1": 1, "wheel_suspension_2x2": 2, "wheel_suspension_3x3": 3}
for _bloc in SUSPENSIONS:
    BLOCK_ZONES[_bloc] = {
        ("hub", "face"): (0.0, 0.0, 4.25, 15.5),        # bossage vu de l'avant, une bande par diamètre
        ("hub", "pan"): (5.0, 0.0, 9.25, 3.25),
        ("coil", "turns"): (0.0, 0.0, 3.0, 10.5),       # ressort, v le long de l'axe
        ("deck", "top"): (0.0, 0.0, 16.0, 10.0),        # plateau vu de dessus ou de dessous : coupelles des ressorts
        ("deck", "tab"): (0.0, 11.0, 10.0, 14.0),       # flanc du plateau haut, repères de taille (la roue ne les cache pas)
    }


def ws_rayon(n):
    """Rayon du bossage (px) : 4,6 ; 6 ; 7,4."""
    return 4.6 + 1.4 * (n - 1)


def ws_hub(n):
    def peindre(name):
        r = rng(name)
        t = fond(r)
        z = zones_de("wheel_suspension_%dx%d" % (n, n), t, "hub")
        ray = ws_rayon(n)
        bande(z("face"), r, [(ray - 1.7, ANTH), (ray - 1.4, ANTH_DD), (ray - 0.35, CHR_L), (9, CHR)],
              points=((ray - 0.8, CHR_DD),))
        p = z("pan")
        li_brushed_rows(p, r, lambda j: (CHR_W, CHR_L, CHR_L, CHR, CHR_D, CHR_DD, CHR_DD)[min(j, 6)])
        return t
    return peindre


def ws_coil(n):
    def peindre(name):
        r = rng(name)
        t = fond(r)
        z = zones_de("wheel_suspension_%dx%d" % (n, n), t, "coil")
        c = z("turns")                                  # spire ronde sur quatre texels : clair, ambre, ombre, vide
        c.fill(lambda i, j: li_grain(r, (AMBER_L, AMBER, AMBER_D, ANTH_DD)[j % 4], 0.03))
        return t
    return peindre


def ws_deck(n):
    def peindre(name):
        r = rng(name)
        t = Tex(LI)
        noise_fill(t, r, LI, LI_D, LI_L, 0.08)
        z = zones_de("wheel_suspension_%dx%d" % (n, n), t, "deck")
        d = z("top")                                    # 32 × 20, symétrique : même dessin dessus et dessous
        for j, c in ((0, LI_W), (-1, LI_SEAM)):
            d.hline(j, c, 0.6)
        for i, c in ((0, LI_W), (-1, LI_SEAM)):
            d.vline(i, c, 0.6)
        d.vline(15, LI_L, 0.6)
        d.vline(16, LI_SEAM, 1.0)
        q = 2.6 + 0.9 * n                               # rayon des coupelles, en texels
        for cx in (6.2, 25.8):
            for j in range(20):
                for i in range(32):
                    e = math.hypot(i + 0.5 - cx, j + 0.5 - 10)
                    if e < q + 1:
                        d.set(i, j, li_grain(r, CHR_L if e < 1.6 else CHR_DD if e < 2.3 else ANTH if e < q else ANTH_DD, 0.03))
        for i in (12, 19):
            for j in (3, 16):
                d.screw(i, j)
        l = z("tab")                                    # 20 × 6 : n repères ambre centrés
        tole(l, r)
        x = 10 - (4 * n - 1) // 2 - 1
        for k in range(n):
            l.rect(x + 4 * k, 1, x + 4 * k + 2, 4, AMBER, 1.0)
            l.rect(x + 4 * k, 1, x + 4 * k + 2, 1, AMBER_L, 1.0)
            l.rect(x + 4 * k, 4, x + 4 * k + 2, 4, AMBER_D, 1.0)
        return t
    return peindre


for _bloc, _n in SUSPENSIONS.items():
    BLOCK_ROLES[_bloc] = lambda n=_n: {"hub": ws_hub(n), "coil": ws_coil(n), "deck": ws_deck(n)}
