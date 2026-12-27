#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures des six propulseurs repris dans le style des nouveaux blocs (32 × 32 texels, 2 texels par px) : atmosphériques, ioniques, à
hydrogène, petits et gros. Une couleur forte par moteur : rouge (atmosphérique), bleu (ionique), métal bleui et orangé (hydrogène).

BLOCK_ZONES[bloc] : {(rôle, zone): (u0, v0, u1, v1)} en px de modèle ; BLOCK_ROLES[bloc] : fonction qui renvoie {rôle: peintre(nom)}.
Pans des pièces rondes : le haut de la zone est vers l'avant du bloc (z = 0) ; une zone peut être plus large que le pan, qui prend son milieu.
"""
import math
import os

from art_common import *

NS = "block_art"
BLOCK_ZONES, BLOCK_ROLES = {}, {}


def rng(name):
    return rng_for(name, NS)


def fond(name, base=ANTH, dark=ANTH_D, light=ANTH_L):
    r = rng(name)
    t = Tex()
    noise_fill(t, r, base, dark, light, 0.05)
    return r, t


def zones(t, bloc, role):
    return lambda nom: AtZone(t, role, nom, BLOCK_ZONES[bloc])


def uni(z, c):
    """Couleur unique, sans grain : pans qui se recouvrent dans un même plan."""
    z.fill(lambda i, j: c)


def tole(z, r, base=LI_L, arete=True, grain=0.014):
    """Pan de tôle claire : grain fin, arête éclairée à gauche, joint à droite (le pan voisin commence là)."""
    z.fill(lambda i, j: li_grain(r, base, grain))
    if arete:
        z.vline(0, WHITE, 0.35)
        z.vline(-1, shade(base, 0.78), 0.8)


def joint(z, v, i0=0, i1=-1, k=0.85):
    """Joint de tôle en travers, à v px du haut : rangée sombre, rangée claire dessous."""
    j = z.j(v)
    z.hline(j, LI_SEAM, k, i0, i1)
    if j + 1 < z.h:
        z.hline(j + 1, WHITE, 0.4, i0, i1)


def bande(z, r, v0, v1, clair, base, sombre):
    """Bande peinte en travers : liseré clair devant, sombre derrière, bordée de deux joints."""
    j0, j1 = z.j(v0), z.j(v1 - 1e-3)
    for j in range(j0, j1 + 1):
        c = clair if j == j0 else sombre if j == j1 else base
        for i in range(z.w):
            z.set(i, j, li_grain(r, c, 0.03))


def trappe(z, r, i0, j0, i1, j1, base=LI, verrous=True):
    """Trappe de visite : creux d'un texel sombre, tôle un ton plus bas, arête claire en bas, deux verrous."""
    z.rect(i0, j0, i1, j1, LI_SEAM, 0.9)
    z.rect(i0 + 1, j0 + 1, i1, j1, WHITE, 0.55)
    z.rect(i0 + 1, j0 + 1, i1 - 1, j1 - 1, base)
    if verrous:
        z.set(i0 + 1, j0 + 1, ANTH)
        z.set(i1 - 1, j1 - 1, ANTH)


def fentes(z, i0, j0, i1, j1, pas=2):
    """Ouïes en travers : une rangée noire sur deux, lèvre claire."""
    z.rect(i0, j0, i1, j1, ANTH)
    for j in range(j0, j1 + 1, pas):
        z.hline(j, ANTH_DD, 1.0, i0, i1)
        if j + 1 <= j1:
            z.hline(j + 1, CHR_D, 0.8, i0, i1)


def chrome_long(z, r, tons):
    """Métal poli en rangées (stries de tour), tons du haut vers le bas, reflet au milieu du pan."""
    n = len(tons) - 1
    lignes = [ramp([(k / n, c) for k, c in enumerate(tons)], (j + 0.5) / z.h) for j in range(z.h)]
    ecart = [1 + r.uniform(-0.03, 0.03) for _ in range(z.h)]

    def px(i, j):
        m = abs((i + 0.5) / z.w - 0.42) * 2
        return shade(lignes[j], ecart[j] * (1.05 - 0.14 * m * m))
    z.fill(px)


# --------------------------------------------------------------------------------------
# Atmosphériques : turbosoufflante gris clair à bande rouge
# --------------------------------------------------------------------------------------
BLOCK_ZONES["atmospheric_thruster"] = {
    ("nacelle", "pan_a"): (0.0, 0.0, 4.5, 12.5),        # capot de soufflante : pan calme
    ("nacelle", "pan_b"): (4.5, 0.0, 9.0, 12.5),        # pan à trappe
    ("nacelle", "pan_c"): (9.0, 0.0, 13.5, 12.5),       # pan à ouïes et marquage
    ("nacelle", "pont"): (13.5, 0.0, 16.0, 6.5),        # longerons qui enjambent les grilles
    ("nacelle", "pont_cote"): (13.5, 6.5, 15.0, 13.0),
    ("nacelle", "levre"): (0.0, 13.0, 4.5, 14.0),       # lèvre du conduit (unie)
    ("nacelle", "marche"): (0.0, 14.5, 4.5, 16.0),      # marches (unies)
    ("tuyere", "capot"): (0.0, 0.0, 4.5, 6.5),          # carénage arrière
    ("tuyere", "capot_b"): (4.5, 0.0, 9.0, 6.5),
    ("tuyere", "coeur"): (9.0, 0.0, 12.0, 7.5),         # tuyère de cœur
    ("tuyere", "conduit"): (12.0, 0.0, 15.5, 5.25),     # paroi du conduit, fond en haut
    ("tuyere", "grille"): (0.0, 6.5, 4.0, 13.0),        # grille d'inverseur
    ("tuyere", "entree"): (4.5, 6.5, 9.0, 11.75),       # lèvre d'entrée polie
    ("tuyere", "bouche"): (10.0, 8.0, 15.5, 13.5),       # fond de la tuyère de cœur
    ("tuyere", "alesage"): (4.5, 12.0, 6.5, 14.75),
    ("tuyere", "anneau"): (0.0, 13.5, 4.0, 15.0),       # bout de la tuyère de cœur (uni)
    ("tuyere", "pale"): (7.0, 12.0, 9.75, 16.0),
    ("tuyere", "cone"): (10.0, 13.5, 12.5, 16.0),       # cône du ventilateur
}


def cone(z, r):
    """Cône du ventilateur : graphite à filet clair."""
    z.fill(lambda i, j: li_grain(r, ANTH_D, 0.03))
    z.hline(1, CHR_D)


def at_nacelle(bloc):
    def peindre(name):
        r, t = fond(name)
        z = zones(t, bloc, "nacelle")
        for nom in ("pan_a", "pan_b", "pan_c"):
            p = z(nom)
            tole(p, r)
            p.hline(0, WHITE, 0.7)
            joint(p, 6.75)
            bande(p, r, 8.5, 11, RED_L, AT_RED, AT_RED_D)
            joint(p, 11.25)
        b = z("pan_b")
        trappe(b, r, 2, 4, 6, 11)
        c = z("pan_c")
        fentes(c, 2, 4, 6, 8)
        c.rect(2, 10, 4, 10, LI_SEAM)
        c.set(6, 10, LED_G)
        p = z("pont")
        p.fill(lambda i, j: li_grain(r, LI_L, 0.014))
        p.vline(0, WHITE, 0.5)
        p.vline(-1, LI_D, 0.8)
        for j in (1, -2):
            p.set(1, j, ANTH)
            p.set(3, j, ANTH)
        z("pont_cote").fill(lambda i, j: li_grain(r, LI, 0.014))
        uni(z("levre"), LI_W)
        uni(z("marche"), LI_D)
        return t
    return peindre


def at_tuyere(bloc):
    def peindre(name):
        r, t = fond(name)
        z = zones(t, bloc, "tuyere")
        for nom in ("capot", "capot_b"):
            p = z(nom)
            tole(p, r)
            p.hline(0, WHITE, 0.8)
            joint(p, 1.5)
            p.hline(-1, LI_SEAM, 0.5)
        p = z("capot_b")
        for i in (2, 6):
            p.screw(i, 9)
        chrome_long(z("coeur"), r, (CHR_W, CHR_L, CHR, CHR_D, CHR_DD, ANTH_DD))
        d = z("conduit")
        d.fill(lambda i, j: li_grain(r, ramp([(0, ANTH_DD), (0.5, ANTH_D), (1, ANTH_L)], (j + .5) / d.h), 0.03))
        g = z("grille")                                             # aubes en travers, montant au bord du pan
        g.fill(lambda i, j: (ANTH_DD, CHR_D, ANTH)[j % 3])
        g.vline(0, ANTH_D)
        g.vline(-1, ANTH_D)
        chrome_long(z("entree"), r, (CHR_D, CHR, CHR_L, CHR_W, CHR_W, CHR_L))
        b = z("bouche")                                             # 11 × 11 : fond noir, couronne d'aubes, bulbe chromé

        def px(i, j):
            d = math.hypot(i - 5, j - 5)
            return CHR_L if d < 0.5 else CHR if d < 1.2 else CHR_D if d < 2 else ANTH_DD if d < 3 else ANTH if d < 4.3 else ANTH_DD
        b.fill(px)
        a = z("alesage")
        a.fill(lambda i, j: li_grain(r, ramp([(0, ANTH_DD), (1, ANTH_L)], (j + .5) / a.h), 0.03))
        uni(z("anneau"), CHR_W)
        cone(z("cone"), r)
        p = z("pale")
        p.fill(lambda i, j: li_grain(r, TI_W if i == 0 else ramp([(0, TI_L), (0.6, TI), (1, TI_D)], (j + .5) / p.h), 0.03))
        return t
    return peindre


BLOCK_ROLES["atmospheric_thruster"] = lambda: {"nacelle": at_nacelle("atmospheric_thruster"), "tuyere": at_tuyere("atmospheric_thruster")}


BLOCK_ZONES["large_atmospheric_thruster"] = {
    ("nacelle", "pan_a"): (0.0, 0.0, 6.5, 15.5),        # virole avant du capot : pan calme
    ("nacelle", "pan_b"): (6.5, 0.0, 13.0, 15.5),       # pan à trappe et à ouïes
    ("nacelle", "pont"): (13.0, 0.0, 16.0, 13.0),       # longerons
    ("capot", "pan"): (0.0, 0.0, 6.5, 10.0),            # virole arrière, à bande rouge
    ("capot", "conduit"): (6.5, 0.0, 11.5, 10.0),       # parois du conduit et de l'entrée, fond en haut
    ("capot", "pont_cote"): (13.0, 0.0, 15.5, 13.0),
    ("capot", "pale"): (0.0, 11.5, 8.0, 16.0),          # pale couchée, pied à droite
    ("capot", "cone"): (8.0, 10.5, 13.0, 16.0),         # cône du ventilateur
    ("tuyere", "carenage"): (0.0, 0.0, 6.5, 12.0),
    ("tuyere", "carenage_b"): (6.5, 0.0, 13.0, 12.0),
    ("tuyere", "alesage"): (13.0, 0.0, 15.5, 5.0),
    ("tuyere", "levre"): (0.0, 12.0, 6.5, 13.25),       # lèvre du conduit (unie)
    ("tuyere", "poli"): (0.0, 13.25, 6.5, 16.0),        # bouts chromés (unis)
    ("soufflante", "grille"): (0.0, 0.0, 5.5, 13.0),
    ("soufflante", "entree"): (5.5, 0.0, 12.0, 10.0),   # lèvre d'entrée polie
    ("soufflante", "coeur"): (12.0, 0.0, 16.0, 14.5),   # tuyère de cœur
    ("soufflante", "bouche"): (5.5, 10.0, 11.0, 15.5),  # quart du fond de bouche, centre en bas à gauche
}


def gat_nacelle(name):
    b = "large_atmospheric_thruster"
    r, t = fond(name)
    z = zones(t, b, "nacelle")
    for nom in ("pan_a", "pan_b"):
        p = z(nom)
        tole(p, r)
        p.hline(0, WHITE, 0.7)
        joint(p, 2)
        joint(p, 13)
    trappe(p, r, 2, 7, 10, 16)
    p.hline(11, LI_SEAM, 0.7, 4, 8)
    fentes(p, 3, 19, 9, 23)
    p.set(3, 25, LED_G)
    p.hline(25, LI_SEAM, 0.8, 5, 9)
    p = z("pont")
    p.fill(lambda i, j: li_grain(r, LI_L, 0.014))
    p.vline(0, WHITE, 0.5)
    p.vline(-1, LI_D, 0.8)
    for j in (1, 24):
        p.set(1, j, ANTH)
        p.set(4, j, ANTH)
    p.rect(2, 5, 3, 20, LI_D)                               # allègement
    p.hline(5, LI_SEAM, 1.0, 2, 3)
    return t


def gat_capot(name):
    r, t = fond(name)
    z = zones(t, "large_atmospheric_thruster", "capot")
    p = z("pan")
    tole(p, r)
    p.hline(0, LI_SEAM, 0.85)
    p.hline(1, WHITE, 0.4)
    joint(p, 2.5)
    bande(p, r, 3.5, 8, RED_L, AT_RED, AT_RED_D)
    joint(p, 8.5)
    d = z("conduit")
    d.fill(lambda i, j: li_grain(r, ramp([(0, ANTH_DD), (0.5, ANTH_D), (1, ANTH_L)], (j + .5) / d.h), 0.03))
    z("pont_cote").fill(lambda i, j: li_grain(r, LI, 0.014))
    cone(z("cone"), r)
    p = z("pale")
    p.fill(lambda i, j: li_grain(r, TI_W if j in (0, p.h - 1) else ramp([(0, TI_D), (0.3, TI), (1, TI_L)], (i + .5) / p.w), 0.03))
    return t


def gat_tuyere(name):
    r, t = fond(name)
    z = zones(t, "large_atmospheric_thruster", "tuyere")
    for nom in ("carenage", "carenage_b"):
        p = z(nom)
        tole(p, r)
        p.hline(0, WHITE, 0.8)
        joint(p, 2)
        joint(p, 9)
    trappe(p, r, 3, 7, 9, 14)
    a = z("alesage")
    a.fill(lambda i, j: li_grain(r, ramp([(0, ANTH_DD), (1, ANTH_L)], (j + .5) / a.h), 0.03))
    uni(z("levre"), LI_W)
    uni(z("poli"), CHR_W)
    return t


def gat_soufflante(name):
    r, t = fond(name)
    z = zones(t, "large_atmospheric_thruster", "soufflante")
    g = z("grille")
    g.fill(lambda i, j: (ANTH_DD, CHR_D, ANTH)[j % 3])
    g.vline(0, ANTH_D)
    g.vline(-1, ANTH_D)
    g.rect(0, 12, -1, 13, ANTH)
    g.hline(12, ANTH_L)
    chrome_long(z("entree"), r, (CHR_D, CHR, CHR_L, CHR_W, CHR_W, CHR_L))
    chrome_long(z("coeur"), r, (CHR_W, CHR_L, CHR, CHR_D, CHR_DD, ANTH_DD))
    b = z("bouche")

    def px(i, j):
        d = math.hypot(i + .5, 10.5 - j)
        return CHR_L if d < 1.5 else CHR if d < 2.6 else CHR_D if d < 3.6 else ANTH_DD if d < 5.5 else ANTH if d < 8.5 else ANTH_DD
    b.fill(px)
    return t


BLOCK_ROLES["large_atmospheric_thruster"] = lambda: {"nacelle": gat_nacelle, "capot": gat_capot, "tuyere": gat_tuyere, "soufflante": gat_soufflante}


# --------------------------------------------------------------------------------------
# Ioniques : nacelle blanche galbée, tuyère chromée, lumière bleue
# --------------------------------------------------------------------------------------
IVOIRE = mix(LI_L, WHITE, 0.35)                             # la coque des ioniques, un ton plus claire et plus froide que les tôles se_plate

BLOCK_ZONES["ion_thruster"] = {
    ("buse", "lueur"): (0.0, 0.0, 10.0, 10.0),              # grille d'émission, centrée en (5 ; 5)
    ("buse", "dehors"): (10.5, 0.0, 15.0, 6.5),
    ("buse", "dedans"): (10.5, 6.5, 14.5, 11.5),            # paroi, fond en haut
    ("buse", "levre"): (0.0, 10.5, 4.5, 12.0),              # unie
    ("buse", "fente"): (0.0, 12.0, 4.0, 14.5),              # collier anthracite à fente bleue
    ("buse", "etiquette"): (5.0, 10.5, 8.0, 13.0),
    ("buse", "etiquette_bord"): (5.0, 13.5, 8.0, 14.0),
    ("buse", "coeur"): (8.5, 11.5, 11.5, 14.5),             # moyeu lumineux (uni)
    ("buse", "raie"): (15.25, 0.0, 16.0, 10.0),             # raies lumineuses des niches
    ("coque", "pan_a"): (0.0, 0.0, 6.5, 10.0),              # facettes du corps
    ("coque", "pan_b"): (6.5, 0.0, 13.0, 10.0),
    ("coque", "epaule"): (0.0, 10.5, 6.5, 14.5),
    ("coque", "echine"): (12.5, 5.5, 16.0, 16.0),
    ("queue", "pan_a"): (0.0, 0.0, 6.5, 4.5),
    ("queue", "pan_b"): (6.5, 0.0, 13.0, 4.5),
    ("queue", "galbe"): (0.0, 4.5, 6.5, 8.0),
    ("queue", "bride"): (0.0, 8.0, 6.0, 11.0),
    ("queue", "bord"): (13.5, 0.0, 15.0, 10.0),             # bords des niches
    ("queue", "bout"): (0.0, 11.5, 6.5, 13.0),
}


def lueur_ionique(z, cx, cy, r1):
    """Grille d'émission : cœur blanc, bleu vif, bord sombre, une cerce plus sombre (cx, cy, r1 en texels)."""
    def px(i, j):
        x, y = i + .5 - cx, j + .5 - cy
        d = math.hypot(x, y) / r1
        c = ramp([(0, ION_W), (0.22, ION_W), (0.42, ION_L), (0.75, ION), (1, ION_D)], d)
        return mix(c, ION_D, 0.45) if abs(d * r1 - 0.62 * r1) < 0.8 else c
    z.fill(px)


def facette(z, r, base=IVOIRE):
    z.fill(lambda i, j: li_grain(r, base, 0.012))
    z.vline(0, WHITE, 0.45)
    z.vline(-1, shade(base, 0.74), 0.8)


def plaque(z, i0, j0, i1, j1, n, base=None, trait=LI_SEAM):
    """Contour d'une plaque rapportée aux quatre angles coupés de n texels ; arête claire sous le trait du haut."""
    for j in range(j0, j1 + 1):
        for i in range(i0, i1 + 1):
            k = min(i - i0 + j - j0, i1 - i + j - j0, i - i0 + j1 - j, i1 - i + j1 - j) - n
            b = min(i - i0, i1 - i, j - j0, j1 - j)
            if k < 0:
                continue
            if k == 0 or b == 0:
                z.set(i, j, trait)
            elif j == j0 + 1:
                z.blend(i, j, WHITE, 0.6)
            elif base:
                z.blend(i, j, base, 1)


def ion_buse(bloc):
    def peindre(name):
        r, t = fond(name)
        z = zones(t, bloc, "buse")
        g = z("lueur")
        lueur_ionique(g, 10, 10, 10)
        p = z("dehors")
        chrome_long(p, r, (CHR_W, CHR_L, CHR_L, CHR, CHR_D, CHR_D))
        for j in (3, 9):
            p.hline(j, CHR_DD, 0.75)
            p.hline(j + 1, CHR_W, 0.7)
        p = z("dedans")
        chrome_long(p, r, (ION, mix(ION_L, CHR, 0.5), CHR_D, CHR, CHR_L))
        uni(z("levre"), CHR_W)
        f = z("fente")
        f.fill(lambda i, j: (ANTH_D, ANTH_DD, ION_L, ION, ANTH_DD)[min(j, 4)])
        e = z("etiquette")                                          # plaque ambre à fente sombre
        e.fill(lambda i, j: li_grain(r, AMBER, 0.03))
        e.hline(0, AMBER_L)
        e.hline(-1, AMBER_D)
        e.rect(1, 2, 4, 2, ANTH_DD)
        uni(z("etiquette_bord"), AMBER_D)
        uni(z("coeur"), ION_W)
        z("raie").fill(lambda i, j: ION_L if 1 < j < 18 else ION)
        return t
    return peindre


def ion_coque(name):
    r, t = fond(name)
    z = zones(t, "ion_thruster", "coque")
    for nom in ("pan_a", "pan_b"):
        p = z(nom)
        facette(p, r)
    plaque(z("pan_a"), 2, 2, 10, 17, 1)                             # plaque à angles coupés, ouïes discrètes
    fentes(z("pan_a"), 5, 12, 8, 14)
    e = z("epaule")
    facette(e, r)
    e.hline(0, WHITE, 0.9)
    joint(e, 3)
    e = z("echine")
    e.fill(lambda i, j: li_grain(r, ANTH, 0.03))
    e.hline(0, ANTH_L)
    fentes(e, 1, 8, 5, 17)
    return t


def ion_queue(name):
    r, t = fond(name)
    z = zones(t, "ion_thruster", "queue")
    for nom in ("pan_a", "pan_b"):
        p = z(nom)
        facette(p, r)
    p = z("pan_a")
    p.rect(3, 3, 9, 5, ANTH_DD)                                     # trois voyants bleus dans une fente (image « capsule »)
    for i in (3, 6, 9):
        p.set(i, 4, ION_L)
    p = z("galbe")
    facette(p, r)
    joint(p, 0)
    b = z("bride")
    b.fill(lambda i, j: li_grain(r, (ANTH_L, ANTH, ANTH, ANTH, ANTH, ANTH_D)[min(j, 5)], 0.03))
    for i in (2, 9):
        b.set(i, 2, CHR)
        b.set(i, 3, ANTH_DD)
    z("bord").fill(lambda i, j: li_grain(r, LI_D, 0.012))
    z("bout").fill(lambda i, j: li_grain(r, LI_D, 0.012))
    return t


BLOCK_ROLES["ion_thruster"] = lambda: {"buse": ion_buse("ion_thruster"), "coque": ion_coque, "queue": ion_queue}


BLOCK_ZONES["large_ion_thruster"] = {
    ("emission", "quart"): (0.0, 0.0, 10.4, 10.4),          # quart de la grille, centre en bas à droite (vu de l'avant, côté est à gauche)
    ("emission", "fente"): (10.75, 0.0, 16.0, 4.5),
    ("emission", "etiquette"): (0.0, 10.75, 7.0, 14.75),
    ("emission", "etiquette_bord"): (0.0, 14.75, 7.0, 15.0),
    ("emission", "coeur"): (10.75, 5.0, 13.25, 11.0),       # moyeu lumineux (uni)
    ("emission", "raie"): (0.0, 15.0, 16.0, 16.0),          # lumière des niches
    ("emission", "raie_avant"): (7.5, 11.5, 15.5, 12.5),
    ("buse", "couronne"): (0.0, 0.0, 6.5, 4.75),
    ("buse", "corps"): (6.5, 0.0, 12.75, 8.75),
    ("buse", "paroi"): (0.0, 5.0, 6.0, 15.5),               # fond en haut
    ("buse", "uni"): (6.5, 9.0, 13.0, 10.75),               # chrome clair (uni)
    ("buse", "sombre"): (6.25, 11.0, 16.0, 13.0),            # marches (unies)
    ("coque", "facette"): (0.0, 0.0, 9.75, 16.0),
    ("coque", "flanc"): (10.0, 0.0, 16.0, 16.0),
    ("dessus", "plat"): (0.0, 0.0, 16.0, 16.0),
    ("queue", "facette"): (0.0, 0.0, 10.0, 11.0),
    ("queue", "echine"): (10.0, 0.0, 14.5, 16.0),           # demi-échine, l'axe à droite
}


def gio_emission(name):
    r, t = fond(name)
    z = zones(t, "large_ion_thruster", "emission")
    g = z("quart")
    lueur_ionique(g, g.w, g.h, 20.5)
    f = z("fente")
    f.fill(lambda i, j: (ANTH, ANTH_DD, ANTH_DD, ION, ION_L, ION_L, ION, ANTH_DD, ANTH_DD)[min(j, 8)])
    e = z("etiquette")                                              # plaque ambre à fente sombre
    e.fill(lambda i, j: li_grain(r, AMBER, 0.03))
    e.hline(0, AMBER_L)
    e.vline(0, AMBER_L, 0.6)
    e.hline(-1, AMBER_D)
    e.rect(2, 2, 11, 5, ANTH_DD)
    e.rect(3, 3, 5, 4, AMBER_L)
    uni(z("etiquette_bord"), AMBER_D)
    uni(z("coeur"), ION_W)
    z("raie").fill(lambda i, j: ION_L)
    z("raie_avant").fill(lambda i, j: ION_L)
    return t


def gio_buse(name):
    r, t = fond(name)
    z = zones(t, "large_ion_thruster", "buse")
    p = z("couronne")
    chrome_long(p, r, (CHR_W, CHR_W, CHR_L, CHR))
    p.hline(-2, CHR_DD, 0.7)
    p = z("corps")
    chrome_long(p, r, (CHR_DD, CHR_L, CHR_W, CHR_L, CHR, CHR_D))
    for j in (4, 12):
        p.hline(j, CHR_DD, 0.75)
        p.hline(j + 1, CHR_W, 0.7)
    chrome_long(z("paroi"), r, (ION, mix(ION_L, CHR, 0.5), CHR_D, CHR, CHR_L, CHR_L))
    uni(z("uni"), CHR_W)
    uni(z("sombre"), ANTH_D)
    return t


def gio_coque(name):
    r, t = fond(name)
    z = zones(t, "large_ion_thruster", "coque")
    p = z("facette")                                                # 20 × 32
    facette(p, r)
    p.hline(0, WHITE, 0.8)
    plaque(p, 3, 4, 16, 26, 2)
    fentes(p, 6, 19, 13, 23)
    for i in (5, 14):
        p.screw(i, 6)
    p = z("flanc")
    p.fill(lambda i, j: li_grain(r, shade(IVOIRE, 0.86), 0.012))
    return t


def gio_dessus(name):
    r = rng(name)
    t = Tex()
    t2 = zones(t, "large_ion_thruster", "dessus")("plat")
    t2.fill(lambda i, j: li_grain(r, IVOIRE, 0.012))
    t2.hline(0, WHITE, 0.7)
    for i in (3, 28):
        t2.vline(i, LI_SEAM, 0.8)
        t2.vline(i + 1, WHITE, 0.4)
    return t


def gio_queue(name):
    r, t = fond(name)
    z = zones(t, "large_ion_thruster", "queue")
    p = z("facette")                                                # 20 × 22
    facette(p, r)
    p.hline(0, WHITE, 0.8)
    p.rect(4, 6, 15, 10, ANTH_DD)                                   # trois voyants bleus dans une fente (image « capsule »)
    p.hline(11, WHITE, 0.6, 4, 15)
    for i in (5, 9, 13):
        p.rect(i, 7, i + 1, 9, ION)
        p.hline(8, ION_L, 1.0, i, i + 1)
    joint(p, 8.5)
    e = z("echine")                                                 # 9 × 32
    e.fill(lambda i, j: li_grain(r, ANTH, 0.03))
    e.vline(0, ANTH_L, 0.8)
    e.hline(0, ANTH_L, 0.8)
    fentes(e, 3, 13, 8, 24)
    return t


BLOCK_ROLES["large_ion_thruster"] = lambda: {"emission": gio_emission, "buse": gio_buse, "coque": gio_coque, "dessus": gio_dessus, "queue": gio_queue}


# --------------------------------------------------------------------------------------
# À hydrogène : cloche de métal bleui par la chauffe, cuivre, gorge incandescente
# --------------------------------------------------------------------------------------
CHAUFFE = [(0.0, (74, 78, 96)), (0.16, (52, 74, 138)), (0.38, (74, 74, 158)), (0.56, (122, 78, 146)), (0.70, (176, 98, 104)),
           (0.84, (218, 146, 78)), (1.0, (232, 198, 136))]
ACIER_W, ACIER = (206, 204, 206), (134, 136, 146)


def bleui(z, r, s0, s1, cercles=()):
    """Métal bleui par la chauffe, de l'abscisse s0 (lèvre : 0) à s1 (col : 1) : dégradé en travers, reflet au milieu du pan, joint fin à droite.
    cercles : rangées (texels) d'un cerclage soudé, trait sombre et arête claire."""
    ecart = [1 + r.uniform(-0.025, 0.025) for _ in range(z.h)]

    def px(i, j):
        m = abs((i + 0.5) / z.w - 0.42) * 2
        return shade(ramp(CHAUFFE, s0 + (s1 - s0) * (j + 0.5) / z.h), ecart[j] * (1.14 - 0.24 * m * m))
    z.fill(px)
    z.vline(-1, INK, 0.28)
    for j in cercles:
        z.hline(j, INK, 0.5)
        z.hline(j + 1, WHITE, 0.28)


def cuivre(z, r):
    """Tube de cuivre vu de côté : reflet en long, dessous sombre."""
    chrome_long(z, r, (CU, CU_L, CU_L, CU, CU_D))


def braise(z, cx, cy, r1, fond_=(44, 36, 38)):
    """Gorge incandescente : cœur blanc, jaune, orange, rouge sombre au bord (cx, cy, r1 en texels)."""
    def px(i, j):
        d = math.hypot(i + .5 - cx, j + .5 - cy) / r1
        return ramp([(0, GLOW_W), (0.14, GLOW_W), (0.4, GLOW_L), (0.68, GLOW), (0.9, GLOW_D), (1.1, fond_)], d)
    z.fill(px)


BLOCK_ZONES["hydrogen_thruster"] = {
    ("cloche", "bourrelet"): (0.0, 0.0, 4.5, 1.75),
    ("cloche", "avant"): (0.0, 2.0, 4.5, 7.25),
    ("cloche", "milieu"): (4.5, 0.0, 8.5, 4.75),
    ("cloche", "col"): (8.5, 0.0, 11.75, 4.75),
    ("cloche", "cuivre_dehors"): (12.0, 0.0, 15.5, 2.0),
    ("cloche", "cuivre"): (4.5, 5.0, 8.0, 7.25),            # flancs du collecteur (uni)
    ("cloche", "levre"): (0.0, 7.5, 4.5, 8.5),              # lèvre (unie)
    ("cloche", "marche"): (0.0, 9.0, 4.5, 10.0),            # dos du bourrelet (uni)
    ("gorge", "paroi"): (0.0, 0.0, 4.0, 6.75),              # fond en haut
    ("gorge", "fond"): (4.5, 0.0, 8.25, 4.75),              # fond en haut
    ("gorge", "lueur"): (8.5, 0.0, 15.5, 7.0),
    ("moteur", "col"): (0.0, 0.0, 3.25, 3.5),
    ("moteur", "corps"): (3.5, 0.0, 9.0, 11.0),
    ("moteur", "tuyau"): (9.5, 0.0, 11.0, 14.5),
}


def h2_cloche(bloc):
    def f(name):
        r, t = fond(name)
        z = zones(t, bloc, "cloche")
        chrome_long(z("bourrelet"), r, (ACIER_W, ACIER_W, ACIER, CHR_DD))
        bleui(z("avant"), r, 0.0, 0.36)
        bleui(z("milieu"), r, 0.36, 0.68, (0,))
        bleui(z("col"), r, 0.68, 1.0, (0,))
        cuivre(z("cuivre_dehors"), r)
        uni(z("cuivre"), CU)
        uni(z("levre"), ACIER_W)
        uni(z("marche"), ANTH_DD)
        return t
    return f


def h2_gorge(name):
    r, t = fond(name, ANTH_D, ANTH_DD, ANTH)
    z = zones(t, "hydrogen_thruster", "gorge")
    chrome_long(z("paroi"), r, (GLOW_D, (122, 58, 48), (78, 60, 78), (72, 76, 104), (92, 96, 116)))
    chrome_long(z("fond"), r, (GLOW_L, GLOW, GLOW_D, (140, 56, 36)))
    g = z("lueur")
    braise(g, g.w / 2, g.h / 2, 7.4)
    return t


def h2_moteur(name):
    r, t = fond(name)
    z = zones(t, "hydrogen_thruster", "moteur")
    chrome_long(z("col"), r, (CHR_D, CHR_L, CHR_W, CHR, CHR_DD))
    p = z("corps")
    facette(p, r)
    p.hline(0, WHITE, 0.8)
    joint(p, 1.0)
    joint(p, 9.75)
    p = z("tuyau")
    p.fill(lambda i, j: (CU_L, CU, CU_D)[min(i, 2)])
    for j in (3, 4, 20, 21):
        p.hline(j, ANTH if j % 2 else ANTH_L)
    return t


BLOCK_ROLES["hydrogen_thruster"] = lambda: {"cloche": h2_cloche("hydrogen_thruster"), "gorge": h2_gorge, "moteur": h2_moteur}


BLOCK_ZONES["large_hydrogen_thruster"] = {
    ("cloche_avant", "pan"): (0.0, 0.0, 9.5, 13.25),
    ("cloche_avant", "bourrelet"): (0.0, 13.25, 9.5, 16.0),
    ("cloche_milieu", "pan"): (0.0, 0.0, 9.0, 15.85),
    ("cloche_col", "pan"): (0.0, 0.0, 8.0, 15.75),
    ("cloche_col", "cuivre_dehors"): (8.5, 0.0, 16.0, 3.0),
    ("cloche_col", "cuivre"): (8.5, 3.5, 16.0, 7.25),       # flancs du collecteur (uni)
    ("cloche_col", "epaule"): (8.5, 7.5, 15.0, 16.0),
    ("gorge", "paroi"): (0.0, 0.0, 9.0, 13.75),             # fond en haut
    ("gorge", "fond"): (9.0, 0.0, 16.0, 8.5),               # couchée
    ("gorge", "levre"): (0.0, 14.0, 16.0, 15.0),            # lèvre (unie)
    ("gorge", "marche"): (0.0, 15.0, 16.0, 16.0),           # dos du bourrelet (uni)
    ("lueur", "quart"): (0.0, 0.0, 14.25, 14.25),           # quart de la gorge, centre en bas à droite
    ("corps", "dessus"): (0.0, 0.0, 16.0, 10.5),            # une case ; la tuyère est en haut
    ("corps", "angle"): (0.0, 10.5, 10.5, 16.0),
    ("flanc", "case"): (0.0, 0.0, 10.5, 16.0),              # une case ; la tuyère est à droite sur l'est, à gauche sur l'ouest
    ("pompe", "corps"): (0.0, 0.0, 4.25, 15.75),
    ("pompe", "turbine"): (4.5, 0.0, 9.25, 4.5),
    ("pompe", "nez"): (4.5, 5.0, 9.25, 9.0),
    ("pompe", "bout"): (4.5, 9.5, 11.5, 16.0),              # bout et marche (unis)
    ("echine", "dessus"): (0.0, 0.0, 10.0, 14.0),           # deux moitiés, l'axe au milieu
    ("echine", "voyant"): (10.5, 0.0, 12.0, 12.0),
}


def gh2_cloche(role):
    def f(name):
        r, t = fond(name)
        z = zones(t, "large_hydrogen_thruster", role)
        if role == "cloche_avant":
            bleui(z("pan"), r, 0.0, 0.3)
            chrome_long(z("bourrelet"), r, (ACIER_W, ACIER_W, ACIER, CHR_DD))
        elif role == "cloche_milieu":
            bleui(z("pan"), r, 0.3, 0.62, (0,))
        else:
            bleui(z("pan"), r, 0.62, 0.95, (0,))
            bleui(z("epaule"), r, 0.95, 1.0)
            cuivre(z("cuivre_dehors"), r)
            uni(z("cuivre"), CU)
        return t
    return f


def gh2_gorge(name):
    r, t = fond(name, ANTH_D, ANTH_DD, ANTH)
    z = zones(t, "large_hydrogen_thruster", "gorge")
    chrome_long(z("paroi"), r, ((132, 58, 40), (104, 56, 54), (78, 60, 78), (72, 76, 104), (92, 96, 116)))
    f = z("fond")                                                   # couchée : le bord de la lueur est à gauche
    f.fill(lambda i, j: shade(ramp([(0, (128, 48, 32)), (1, (112, 52, 44))], (i + .5) / f.w), 1 + r.uniform(-.03, .03)))
    uni(z("levre"), ACIER_W)
    uni(z("marche"), ANTH_DD)
    return t


def gh2_lueur(name):
    r, t = fond(name)
    z = zones(t, "large_hydrogen_thruster", "lueur")("quart")
    braise(z, z.w, z.h, 23, (128, 48, 32))
    return t


def gh2_corps(name):
    r, t = fond(name)
    z = zones(t, "large_hydrogen_thruster", "corps")
    p = z("dessus")                                                 # 32 × 21
    p.fill(lambda i, j: li_grain(r, IVOIRE, 0.012))
    p.hline(0, WHITE, 0.8)
    p.vline(0, WHITE, 0.45)
    p.vline(-1, LI_SEAM, 0.8)
    plaque(p, 5, 2, 26, 18, 3)
    fentes(p, 10, 8, 21, 12)
    p = z("angle")
    p.fill(lambda i, j: li_grain(r, IVOIRE, 0.012))
    p.hline(0, WHITE, 0.5)
    p.hline(-1, LI_SEAM, 0.8)
    return t


def gh2_flanc(name):
    r, t = fond(name)
    p = zones(t, "large_hydrogen_thruster", "flanc")("case")        # 21 × 32
    p.fill(lambda i, j: li_grain(r, IVOIRE, 0.012))
    p.hline(0, WHITE, 0.6)
    p.hline(-1, LI_SEAM, 0.8)
    plaque(p, 2, 5, 18, 26, 3)
    fentes(p, 6, 12, 14, 18)
    return t


def gh2_pompe(name):
    r, t = fond(name)
    z = zones(t, "large_hydrogen_thruster", "pompe")
    p = z("corps")                                                  # 8 × 31
    facette(p, r)
    joint(p, 5)
    joint(p, 12)
    bande(p, r, 6.5, 8.5, AMBER_L, AMBER, AMBER_D)
    chrome_long(z("turbine"), r, (CHR_W, CHR_L, CHR, CHR_D))
    p = z("turbine")
    for j in (3, 5):
        p.hline(j, CHR_DD, 0.8)
    chrome_long(z("nez"), r, (CHR_D, CHR_L, CHR_W))
    uni(z("bout"), ANTH_D)
    return t


def gh2_echine(name):
    r, t = fond(name)
    z = zones(t, "large_hydrogen_thruster", "echine")
    e = z("dessus")                                                 # 20 × 28
    e.fill(lambda i, j: li_grain(r, ANTH, 0.03))
    e.hline(0, ANTH_L, 0.8)
    e.vline(0, ANTH_L, 0.8)
    e.rect(3, 2, 16, 8, AMBER)                                      # étiquette ambre à fente sombre, comme sur les ioniques
    e.hline(2, AMBER_L, 1.0, 3, 16)
    e.hline(8, AMBER_D, 1.0, 3, 16)
    e.rect(5, 4, 14, 6, ANTH_DD)
    e.rect(6, 5, 7, 5, AMBER_L)
    fentes(e, 4, 12, 15, 24)
    z("voyant").fill(lambda i, j: AMBER_L)
    return t


BLOCK_ROLES["large_hydrogen_thruster"] = lambda: {
    **{k: gh2_cloche(k) for k in ("cloche_avant", "cloche_milieu", "cloche_col")}, "gorge": gh2_gorge, "lueur": gh2_lueur,
    "corps": gh2_corps, "flanc": gh2_flanc, "pompe": gh2_pompe, "echine": gh2_echine}


# --------------------------------------------------------------------------------------
# Paliers partiel et endommagé : retouches des textures dérivées
# --------------------------------------------------------------------------------------
# stage_partial et stage_damaged travaillent au hasard sur toute la texture. Sur une pièce ronde, le même pan revient 8 à 16 fois : une
# fissure ou une éraflure devient un collier régulier, une lèvre à moitié posée une roue dentée, et le quart d'une lueur tourné quatre fois
# une croix coudée. PALIERS corrige ces textures-là seulement, à partir du dérivé standard ; la texture finie n'est jamais touchée.
# Règles : une zone unie reste unie ; un quart tourné ne reçoit que des motifs de révolution ; au palier partiel, une lueur est éteinte.
SUIE = (30, 25, 23)


def remettre(z_out, z_fini):
    """La zone reprend la texture finie."""
    z_out.fill(lambda i, j: z_fini.t.get(z_fini.x0 + i, z_fini.y0 + j))


def brut(z_out, z_fini):
    """La zone est en acier brut, pas encore peint : même dessin que le fini, dans les gris du treillis."""
    from art_retouches import brut as acier_brut                    # ici et non en tête : art_retouches appelle ce module
    acier_brut(z_out, z_fini, None)


def suie(z, r, prof, force, bas=False):
    """Coulures de suie depuis le haut de la zone (ou le bas), sur prof rangées. Le bord ondule avec la période du pan : les pans voisins se
    raccordent, le collier se lit comme une brûlure continue et non comme un motif répété."""
    p1, p2 = r.uniform(0, 2 * math.pi), r.uniform(0, 2 * math.pi)
    for i in range(z.w):
        a = 2 * math.pi * i / z.w
        haut = prof * (0.72 + 0.2 * math.sin(a + p1) + 0.12 * math.sin(2 * a + p2))
        for j in range(min(z.h, int(math.ceil(haut)))):
            k = force * (1 - j / haut) ** 0.7 * r.uniform(0.85, 1.1)
            z.blend(i, -1 - j if bas else j, SUIE, max(0.0, min(0.9, k)))


def revolution(z, cx, cy, fn):
    """Recolore la zone selon la seule distance au centre (texels) : fn(d, couleur)."""
    z.fill(lambda i, j: fn(math.hypot(i + .5 - cx, j + .5 - cy), z.t.get(z.x0 + i, z.y0 + j)))


def grille_eteinte(z, cx, cy, r1):
    """Grille d'émission ionique sans courant : verre bleu nuit, cerce plus sombre."""
    revolution(z, cx, cy, lambda d, c: (26, 36, 52) if abs(d - 0.62 * r1) < 0.8 else ramp([(0, (74, 92, 112)), (0.45, (52, 68, 90)), (1, (32, 42, 60))], d / r1))


def injecteur_froid(z, cx, cy, r1):
    """Fond de gorge sans feu : plaque d'injection en acier, trois couronnes, trou central."""
    def fn(d, c):
        d /= r1
        return (ANTH_DD if d < 0.1 else CHR_D if d < 0.16 else ANTH_D if d < 0.38 else IRON_L if d < 0.43 else ANTH_D if d < 0.66 else IRON_L if d < 0.71
                else ANTH if d < 0.94 else ANTH_D)
    revolution(z, cx, cy, fn)


def braise_encrassee(r1):
    """Lueur d'un moteur abîmé : un ton plus bas, bord charbonneux ; motif de révolution."""
    return lambda d, c: mix(c, SUIE, 0.1 + 0.55 * max(0.0, min(1.0, (d / r1 - 0.55) / 0.35)))


VOYANT_ETEINT = {"bleu": (44, 70, 98), "ambre": (112, 82, 36)}


def pa_nacelle(o, f, r):                                            # sert aux deux paliers
    for n in ("levre", "marche"):
        remettre(o(n), f(n))


def pa_buse(o, f, r):
    for n in ("levre", "dehors", "dedans", "etiquette", "etiquette_bord"):
        remettre(o(n), f(n))
    p = o("dedans")                                                 # le reflet bleu du fond s'éteint avec la grille
    chrome_long(p, r, (ANTH_DD, ANTH_D, CHR_DD, CHR_D, CHR, CHR_L))
    grille_eteinte(o("lueur"), 10, 10, 10)
    uni(o("coeur"), (96, 112, 128))
    uni(o("raie"), VOYANT_ETEINT["bleu"])
    remettre(o("fente"), f("fente"))
    o("fente").fill(lambda i, j: VOYANT_ETEINT["bleu"] if 2 <= j <= 3 else ANTH_DD)


# Pans répétés autour de l'axe, vus de face ou de dos : en treillis, ils dessinaient des équerres tournées ou une roue crantée.
def pa_tuyere(o, f, r):
    for n in ("pale", "cone", "bouche", "coeur", "conduit", "entree"):
        brut(o(n), f(n))


def pga_capot(o, f, r):
    for n in ("cone", "conduit"):
        brut(o(n), f(n))


def pga_soufflante(o, f, r):
    remettre(o("bouche"), f("bouche"))
    brut(o("entree"), f("entree"))


def pgi_emission(o, f, r):
    q = o("quart")
    grille_eteinte(q, q.w, q.h, 20.5)
    o("fente").fill(lambda i, j: VOYANT_ETEINT["bleu"] if 3 <= j <= 6 else ANTH_DD)
    uni(o("coeur"), (96, 112, 128))
    for n in ("raie", "raie_avant"):
        uni(o(n), VOYANT_ETEINT["bleu"])
    for n in ("etiquette", "etiquette_bord"):
        remettre(o(n), f(n))


def pgi_buse(o, f, r):
    for n in ("uni", "sombre"):
        remettre(o(n), f(n))
    chrome_long(o("paroi"), r, (ANTH_DD, ANTH_D, CHR_DD, CHR_D, CHR, CHR_L))


def pgi_dessus(o, f, r):
    """Moitié avant posée, moitié arrière en treillis : une virole sur deux, au lieu du damier que donnent deux quadrants opposés."""
    cadre, t = frame32(), f("plat").t
    o("plat").fill(lambda i, j: t.get(i, j) if j < 16 else cadre.getpixel((i, j)))


def ph_cloche(o, f, r):                                             # la cloche n'a pas encore bleui à la chaleur ; collecteur de cuivre posé
    for n in ("avant", "bourrelet", "milieu", "col", "levre", "marche"):
        brut(o(n), f(n))
    for n in ("cuivre", "cuivre_dehors"):
        remettre(o(n), f(n))


def pgh_cloche(*zones_brutes):
    def fn(o, f, r):
        for n in zones_brutes:
            brut(o(n), f(n))
        if "epaule" in zones_brutes:                                # texture du col : elle porte aussi le collecteur
            for n in ("cuivre", "cuivre_dehors"):
                remettre(o(n), f(n))
    return fn


def pgh_gorge(o, f, r):
    for n in ("paroi", "fond", "levre", "marche"):
        brut(o(n), f(n))


def pgh_pompe(o, f, r):
    for n in ("bout", "nez", "turbine"):
        brut(o(n), f(n))


def ph_gorge(o, f, r):
    for n in ("paroi", "fond"):
        brut(o(n), f(n))
    q = o("lueur")
    injecteur_froid(q, q.w / 2, q.h / 2, 7.4)


def pgh_lueur(o, f, r):
    q = o("quart")
    injecteur_froid(q, q.w, q.h, 29)


def pgh_echine(o, f, r):
    uni(o("voyant"), VOYANT_ETEINT["ambre"])


def da_tuyere(o, f, r):
    for n in ("coeur", "conduit", "alesage", "anneau", "cone"):
        remettre(o(n), f(n))
    suie(o("coeur"), r, 9, 0.62, bas=True)
    suie(o("coeur"), r, 4, 0.4)
    suie(o("alesage"), r, 4, 0.5)


def dga_capot(o, f, r):
    remettre(o("cone"), f("cone"))
    suie(o("cone"), r, 3, 0.4)


def dga_tuyere(o, f, r):
    for n in ("carenage", "levre", "poli"):
        remettre(o(n), f(n))
    suie(o("carenage"), r, 7, 0.6)


def dga_soufflante(o, f, r):
    for n in ("coeur", "entree"):
        remettre(o(n), f(n))
    suie(o("coeur"), r, 12, 0.6, bas=True)
    suie(o("coeur"), r, 5, 0.45)
    suie(o("entree"), r, 5, 0.4, bas=True)


def di_buse(o, f, r):
    for n in ("dedans", "levre", "dehors", "etiquette"):
        remettre(o(n), f(n))
    suie(o("dedans"), r, 6, 0.62, bas=True)
    suie(o("dehors"), r, 6, 0.55)


def dgi_buse(o, f, r):
    for n in ("couronne", "corps", "paroi", "uni", "sombre"):
        remettre(o(n), f(n))
    suie(o("paroi"), r, 12, 0.62, bas=True)
    suie(o("couronne"), r, 6, 0.55)
    suie(o("corps"), r, 6, 0.4, bas=True)


def dgi_emission(o, f, r):
    for n in ("quart", "coeur", "etiquette", "fente"):
        remettre(o(n), f(n))
    q = o("quart")
    revolution(q, q.w, q.h, braise_encrassee(24))


def dh_cloche(o, f, r):
    for n in ("bourrelet", "avant", "milieu", "col", "levre", "marche", "cuivre", "cuivre_dehors"):
        remettre(o(n), f(n))
    suie(o("bourrelet"), r, 3, 0.5)
    suie(o("avant"), r, 8, 0.75)
    suie(o("milieu"), r, 4, 0.35, bas=True)
    suie(o("col"), r, 5, 0.5, bas=True)


def dh_gorge(o, f, r):
    for n in ("paroi", "fond"):
        remettre(o(n), f(n))
    suie(o("paroi"), r, 9, 0.7, bas=True)
    suie(o("fond"), r, 5, 0.5, bas=True)


def dgh_avant(o, f, r):
    for n in ("pan", "bourrelet"):
        remettre(o(n), f(n))
    suie(o("bourrelet"), r, 5, 0.5)
    suie(o("pan"), r, 16, 0.78)


def dgh_milieu(o, f, r):
    remettre(o("pan"), f("pan"))
    suie(o("pan"), r, 9, 0.4, bas=True)


def dgh_col(o, f, r):
    for n in ("pan", "cuivre", "cuivre_dehors", "epaule"):
        remettre(o(n), f(n))
    suie(o("pan"), r, 9, 0.35)
    suie(o("pan"), r, 7, 0.55, bas=True)


def dgh_gorge(o, f, r):
    for n in ("paroi", "fond", "levre", "marche"):
        remettre(o(n), f(n))
    suie(o("paroi"), r, 16, 0.7, bas=True)


def dgh_lueur(o, f, r):
    q = o("quart")
    remettre(q, f("quart"))
    revolution(q, q.w, q.h, braise_encrassee(27))


PALIERS = {
    ("atmospheric_thruster", "nacelle", "_partial"): pa_nacelle,
    ("atmospheric_thruster", "nacelle", "_damaged"): pa_nacelle,
    ("atmospheric_thruster", "tuyere", "_partial"): pa_tuyere,
    ("atmospheric_thruster", "tuyere", "_damaged"): da_tuyere,
    ("large_atmospheric_thruster", "capot", "_partial"): pga_capot,
    ("large_atmospheric_thruster", "soufflante", "_partial"): pga_soufflante,
    ("large_atmospheric_thruster", "capot", "_damaged"): dga_capot,
    ("large_atmospheric_thruster", "tuyere", "_damaged"): dga_tuyere,
    ("large_atmospheric_thruster", "soufflante", "_damaged"): dga_soufflante,
    ("ion_thruster", "buse", "_partial"): pa_buse,
    ("ion_thruster", "buse", "_damaged"): di_buse,
    ("large_ion_thruster", "emission", "_partial"): pgi_emission,
    ("large_ion_thruster", "buse", "_partial"): pgi_buse,
    ("large_ion_thruster", "dessus", "_partial"): pgi_dessus,
    ("large_ion_thruster", "emission", "_damaged"): dgi_emission,
    ("large_ion_thruster", "buse", "_damaged"): dgi_buse,
    ("hydrogen_thruster", "cloche", "_partial"): ph_cloche,
    ("hydrogen_thruster", "gorge", "_partial"): ph_gorge,
    ("hydrogen_thruster", "cloche", "_damaged"): dh_cloche,
    ("hydrogen_thruster", "gorge", "_damaged"): dh_gorge,
    ("large_hydrogen_thruster", "cloche_avant", "_partial"): pgh_cloche("pan", "bourrelet"),
    ("large_hydrogen_thruster", "cloche_milieu", "_partial"): pgh_cloche("pan"),
    ("large_hydrogen_thruster", "cloche_col", "_partial"): pgh_cloche("pan", "epaule"),
    ("large_hydrogen_thruster", "gorge", "_partial"): pgh_gorge,
    ("large_hydrogen_thruster", "pompe", "_partial"): pgh_pompe,
    ("large_hydrogen_thruster", "lueur", "_partial"): pgh_lueur,
    ("large_hydrogen_thruster", "echine", "_partial"): pgh_echine,
    ("large_hydrogen_thruster", "cloche_avant", "_damaged"): dgh_avant,
    ("large_hydrogen_thruster", "cloche_milieu", "_damaged"): dgh_milieu,
    ("large_hydrogen_thruster", "cloche_col", "_damaged"): dgh_col,
    ("large_hydrogen_thruster", "gorge", "_damaged"): dgh_gorge,
    ("large_hydrogen_thruster", "lueur", "_damaged"): dgh_lueur,
}


def palier(bloc, role, suffixe, fini=None):
    """Texture dérivée d'un rôle : le dérivé standard du mod, puis sa retouche s'il y en a une. suffixe : "_partial" ou "_damaged"."""
    name = bloc + "_" + role
    fini = fini or BLOCK_ROLES[bloc]()[role](name)
    out = (stage_partial if suffixe == "_partial" else stage_damaged)(fini, name, NS)
    fn = PALIERS.get((bloc, role, suffixe))
    if fn:
        fn(zones(out, bloc, role), zones(fini, bloc, role), rng_for("retouche%s/%s" % (suffixe, name), NS))
    return out


def corriger_paliers(bloc, dossier):
    """À lancer après write_set, qui n'écrit que les dérivés standards : remplace les PNG retouchés. Renvoie les noms écrits."""
    noms = []
    for b, role, suffixe in PALIERS:
        if b == bloc:
            noms.append("%s_%s%s" % (b, role, suffixe))
            palier(b, role, suffixe).image().save(os.path.join(dossier, noms[-1] + ".png"))
    return noms
