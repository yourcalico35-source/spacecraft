#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures des outils et armes de vaisseau (refonte en relief) : foreuse, soudeuse, meuleuse, lance-missiles, gatling, tourelles.

Chaque bloc prend 60 à 80 % de ses faces dans les matières communes « se_* » ; ce module ne peint que ses pièces propres (taillants, buses,
disque, ogives, faisceau de canons, optique). 32 × 32 texels, 2 texels par px de modèle. Graines : rng_for(nom, "block_art").
Écriture : build/atelier/atelier.py textures <bloc> (essais) ; tools/block_art.py à l'installation.
"""
import math

from art_common import *

NS = "block_art"
BLOCK_ZONES, BLOCK_ROLES = {}, {}

STEEL_W, STEEL_L, STEEL, STEEL_D, STEEL_DD = (232, 236, 240), (188, 194, 202), (138, 144, 153), (92, 97, 106), (54, 57, 64)


def rng(name):
    return rng_for(name, NS)


def zone(t, bloc, role, name):
    return AtZone(t, role, name, BLOCK_ZONES[bloc])


def fond(name, base=ANTH, dark=ANTH_D, light=ANTH_L):
    """Fond d'atlas anthracite marbré (texels inutilisés : même tonalité que les pièces voisines)."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, base, dark, light, 0.06)
    return r, t


def uni(z, r, c, haut=None, bas=None, bord=None, grain=0.04):
    """Aplat grainé, arête claire en haut, sombre en bas."""
    z.fill(lambda i, j: li_grain(r, c, grain))
    if bord:
        z.vline(0, bord, 0.5)
        z.vline(-1, bord, 0.5)
    if haut:
        z.hline(0, haut, 0.8)
    if bas:
        z.hline(-1, bas, 0.8)


# --------------------------------------------------------------------------------------
# Foreuse
# --------------------------------------------------------------------------------------
BLOCK_ZONES["ship_drill"] = {
    ("bit", "crown"): (0.0, 0.0, 11.0, 11.0),      # face d'une couronne dentée, centrée en (5,5 ; 5,5) : les dents sont sur les diagonales
    ("bit", "rim"): (0.0, 11.5, 11.0, 15.5),       # chant des dents (u le long du côté, v dans l'épaisseur)
    ("bit", "tip"): (12.0, 0.0, 16.0, 4.0),        # pointe carbure
    ("motor", "shell"): (0.0, 0.0, 5.0, 11.5),     # pan du carter (u en travers, v le long de l'axe, avant en haut)
    ("motor", "gills"): (5.5, 0.0, 10.5, 11.5),    # pan à ouïes
}


def dr_bit(name):
    """Taillants : chaque dent est un coin de carré ; moyeu sombre, coins de plus en plus clairs vers la pointe (min(|x|, |y|) croît vers
    le coin), un seul dessin pour les trois tailles de couronne. Rouille légère dans les creux."""
    r, t = fond(name, STEEL_D, STEEL_DD, STEEL)
    dent = ((0.0, STEEL_DD), (0.8, STEEL_DD), (1.4, STEEL_D), (2.0, STEEL), (2.8, STEEL_L), (4.8, STEEL_W))
    z = zone(t, "ship_drill", "bit", "crown")
    z.fill(lambda i, j: li_grain(r, ramp(dent, min(abs(i + 0.5 - z.w / 2), abs(j + 0.5 - z.h / 2)) / 2), 0.05))
    m = zone(t, "ship_drill", "bit", "rim")
    m.fill(lambda i, j: li_grain(r, mix(ramp(dent, abs(i + 0.5 - m.w / 2) / 2), STEEL_L if j == 0 else STEEL_D, 0.25), 0.05))
    p = zone(t, "ship_drill", "bit", "tip")
    p.fill(lambda i, j: li_grain(r, (STEEL_L, STEEL, STEEL_L, STEEL_W)[(i + j) % 4], 0.05))
    for _ in range(4):
        blotch(t, r, r.uniform(3, 19), r.uniform(3, 19), r.uniform(1.5, 2.5), RUST_D, 0.35)
    li_patina(t, r, grime=3, scuffs=4, strength=0.8)
    return t


def dr_motor(name):
    """Carter du moteur : pans gris clair à couture en travers, pans à ouïes."""
    r, t = fond(name)
    for nom in ("shell", "gills"):
        z = zone(t, "ship_drill", "motor", nom)
        z.fill(lambda i, j: li_grain(r, LI_L, 0.03))
        z.vline(0, LI_D, 0.7)
        z.vline(-1, LI_D, 0.7)
        z.seam(3)
        z.seam(-4)
        if nom == "gills":
            for j in range(6, z.h - 5, 2):
                z.rect(3, j, z.w - 4, j, ANTH_DD, 1.0)
                z.rect(3, j + 1, z.w - 4, j + 1, LI_D, 0.6)
        else:
            z.screw(2, 9)
            z.screw(-3, 9)
    return t


def roles_ship_drill():
    """« bit » : couronnes dentées et pointe de la tête ; « motor » : pans du carter."""
    return {"bit": dr_bit, "motor": dr_motor}


BLOCK_ROLES["ship_drill"] = roles_ship_drill


# --------------------------------------------------------------------------------------
# Soudeuse
# --------------------------------------------------------------------------------------
BLOCK_ZONES["ship_welder"] = {
    ("torch", "body"): (0.0, 0.0, 4.0, 9.0),       # pan du corps (v le long de l'axe, avant en haut) : gris clair, poignée anthracite au fond
    ("torch", "ring"): (0.0, 9.5, 4.5, 11.5),      # chant de la bague ambre
    ("torch", "lip"): (0.0, 12.0, 3.0, 13.5),      # tranche avant de la buse : une seule couleur
    ("torch", "nozzle"): (4.5, 0.0, 7.5, 4.5),     # pan de la buse, bleuie vers la sortie
    ("torch", "throat"): (8.0, 0.0, 11.0, 4.5),    # intérieur de la buse
    ("torch", "rod"): (12.0, 0.0, 14.0, 5.0),      # électrode, flanc
    ("torch", "rod_end"): (14.0, 0.0, 16.0, 2.0),  # électrode, pointe
    ("torch", "step_end"): (4.5, 5.0, 8.5, 13.5),  # épaulement de la buse vu de l'avant, centré en (6,5 ; 9) : une seule couleur
    ("torch", "step"): (4.5, 14.0, 8.5, 16.0),     # chant de l'épaulement
    ("torch", "ring_end"): (11.5, 5.5, 16.0, 16.0),    # flanc de la bague, centré en (13,75 ; 10,75) : une seule couleur
    ("bottle", "blue"): (0.0, 0.0, 1.5, 7.0),      # pans des bouteilles (v le long, robinet en haut)
    ("bottle", "red"): (2.0, 0.0, 3.5, 7.0),
    ("bottle", "blue_end"): (4.0, 0.0, 7.5, 3.5),  # bouts avant, centrés en (5,75 ; 1,75) et (9,75 ; 1,75) : une seule couleur
    ("bottle", "red_end"): (8.0, 0.0, 11.5, 3.5),
    ("bottle", "neck"): (4.5, 5.0, 8.5, 14.5),     # col anthracite de la torche vu de l'avant, centré en (6,5 ; 9,75) : une seule couleur
}


def ambre(z, r, chips=0.12):
    """Peinture ambre écaillée aux arêtes."""
    z.fill(lambda i, j: li_grain(r, AMBER, 0.05))
    z.hline(0, AMBER_L, 0.75)
    z.hline(-1, AMBER_D, 0.7)
    z.vline(-1, AMBER_D, 0.35)
    for i in range(z.w):
        for j in range(z.h):
            if (i in (0, z.w - 1) or j in (0, z.h - 1)) and r.random() < chips:
                z.set(i, j, mix(STEEL_L, STEEL, r.random()))


def we_torch(name):
    """Torche : corps gris clair à poignée anthracite, bague ambre, buse de cuivre bleuie par la chaleur, électrode claire."""
    r, t = fond(name)
    b = zone(t, "ship_welder", "torch", "body")
    b.fill(lambda i, j: li_grain(r, LI_L if j < 12 else ANTH, 0.03))
    b.hline(11, LI_SEAM, 0.7)
    b.hline(12, ANTH_DD, 0.8)
    zone(t, "ship_welder", "torch", "step_end").fill(lambda i, j: CU_L)
    c = zone(t, "ship_welder", "torch", "step")
    c.fill(lambda i, j: li_grain(r, CU, 0.04))
    c.hline(0, CU_L, 1.0)
    n = zone(t, "ship_welder", "torch", "nozzle")
    n.fill(lambda i, j: li_grain(r, ramp(((0, (84, 92, 150)), (1.2, (122, 84, 130)), (3, CU_D), (5, CU), (8, CU_L)), j), 0.04))
    g = zone(t, "ship_welder", "torch", "throat")
    g.fill(lambda i, j: li_grain(r, ramp(((0, CU_DD), (2, ANTH_DD), (5, INK)), j), 0.03))
    zone(t, "ship_welder", "torch", "lip").fill(lambda i, j: CU_L)
    e = zone(t, "ship_welder", "torch", "rod")
    e.fill(lambda i, j: WHITE if j < 2 else CHR_W if j < 5 else CHR)
    zone(t, "ship_welder", "torch", "rod_end").fill(lambda i, j: WHITE)
    a = zone(t, "ship_welder", "torch", "ring")
    a.fill(lambda i, j: AMBER)
    a.hline(0, AMBER_L, 1.0)
    a.hline(-1, AMBER_D, 1.0)
    zone(t, "ship_welder", "torch", "ring_end").fill(lambda i, j: AMBER)
    return t


def we_bottle(name):
    """Petites bouteilles de gaz : acier clair, tiers avant bleu (oxygène) ou rouge (gaz combustible)."""
    r, t = fond(name)
    for nom, c, cd in (("blue", ION, ION_D), ("red", AT_RED, AT_RED_D)):
        z = zone(t, "ship_welder", "bottle", nom)
        z.fill(lambda i, j: li_grain(r, c if j < 5 else LI_L, 0.03))
        z.hline(5, cd, 0.8)
        z.hline(6, WHITE, 0.3)
        zone(t, "ship_welder", "bottle", nom + "_end").fill(lambda i, j: c)
    zone(t, "ship_welder", "bottle", "neck").fill(lambda i, j: ANTH)
    return t


def roles_ship_welder():
    """« torch » : la torche ; « bottle » : les deux bouteilles (et le bout du col de la torche)."""
    return {"torch": we_torch, "bottle": we_bottle}


BLOCK_ROLES["ship_welder"] = roles_ship_welder


# --------------------------------------------------------------------------------------
# Meuleuse
# --------------------------------------------------------------------------------------
BLOCK_ZONES["ship_grinder"] = {
    ("disc", "face"): (0.0, 0.0, 10.0, 10.0),      # flanc du disque, centré en (5 ; 5)
    ("disc", "rim"): (0.0, 10.5, 10.0, 12.5),      # chant des dents, centré en u = 5
    ("disc", "hub"): (10.5, 0.0, 16.0, 5.5),       # moyeu et bout du moteur, centré en (13,25 ; 2,75)
    ("disc", "motor"): (10.5, 6.0, 14.0, 11.0),    # pan du moteur (v le long de l'axe)
    ("guard", "side"): (0.0, 0.0, 4.0, 4.0),       # joue du carter, un segment (v = 0 : bord extérieur)
    ("guard", "rim"): (5.0, 0.0, 12.0, 4.0),       # dos du carter, un segment (u dans la largeur, v le long de l'arc)
    ("guard", "arm"): (0.0, 12.0, 14.0, 16.0),       # bras (u le long)
}


def gr_disc(name):
    """Disque : acier brossé en cercles, anneau ambre, quatre lumières, dents claires et usées ; moyeu boulonné."""
    r, t = fond(name)
    z = zone(t, "ship_grinder", "disc", "face")
    anneaux = [1.0 + r.uniform(-0.06, 0.06) for _ in range(20)]

    def face(i, j):
        x, y = i + 0.5 - z.w / 2, j + 0.5 - z.h / 2
        d = math.hypot(x, y)
        if d < 9.4:
            if 6.4 <= d < 8.2:
                return li_grain(r, AMBER if d > 7.2 else AMBER_D, 0.05)
            return shade(STEEL if d > 8.2 else STEEL_D, anneaux[int(d)])
        return li_grain(r, ramp(((9.4, STEEL_D), (10.5, STEEL_L), (13, STEEL_W)), d), 0.05)
    z.fill(face)
    m = zone(t, "ship_grinder", "disc", "rim")
    m.fill(lambda i, j: li_grain(r, ramp(((0, STEEL_DD), (5, STEEL_D), (7.5, STEEL_L), (10, STEEL_W)), abs(i + 0.5 - m.w / 2)), 0.05))
    h = zone(t, "ship_grinder", "disc", "hub")

    def moyeu(i, j):
        x, y = i + 0.5 - h.w / 2, j + 0.5 - h.h / 2
        d = math.hypot(x, y)
        return CHR_L if d < 1.3 else ANTH_DD if d < 2.2 else ANTH_L if d < 3.4 else ANTH_D
    h.fill(moyeu)                                              # cercles sans grain : les rectangles tournés du disque s'y superposent
    p = zone(t, "ship_grinder", "disc", "motor")
    p.fill(lambda i, j: li_grain(r, ANTH_DD if j % 3 == 2 else (ANTH_L if j % 3 == 0 else ANTH), 0.04))
    for _ in range(3):
        blotch(t, r, r.uniform(3, 17), r.uniform(3, 17), r.uniform(1.5, 2.5), RUST_D, 0.25)
    return t


def gr_guard(name):
    """Carter : tôle claire à liseré sombre, vis ; bras gris clair évidé."""
    r, t = fond(name)
    s = zone(t, "ship_grinder", "guard", "side")
    s.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    s.hline(0, LI_W, 0.8)
    s.hline(2, LI_SEAM, 0.7)
    s.hline(3, WHITE, 0.3)
    s.hline(-1, LI_SEAM, 0.8)
    s.screw(3, 5)
    d = zone(t, "ship_grinder", "guard", "rim")
    d.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    d.vline(0, LI_W, 0.7)
    d.vline(-1, LI_D, 0.7)
    d.hline(0, LI_D, 0.6)
    a = zone(t, "ship_grinder", "guard", "arm")
    a.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    a.hline(0, LI_W, 0.8)
    a.hline(-1, LI_SEAM, 0.8)
    a.rect(6, 2, -4, -3, LI_SEAM, 0.8)
    a.rect(6, 3, -4, -3, ANTH, 0.9)
    return t


def roles_ship_grinder():
    """« disc » : disque denté, moyeu, moteur ; « guard » : carter en demi-lune et bras."""
    return {"disc": gr_disc, "guard": gr_guard}


BLOCK_ROLES["ship_grinder"] = roles_ship_grinder


# --------------------------------------------------------------------------------------
# Lance-missiles
# --------------------------------------------------------------------------------------
BLOCK_ZONES["missile_launcher"] = {
    ("pod", "face"): (0.0, 0.0, 15.0, 15.0),       # façade du caisson : liseré gris clair, fond anthracite, ombre autour des tubes
    ("tube", "lip"): (0.0, 0.0, 3.0, 1.0),         # bord avant des tubes : une seule couleur
    ("tube", "outer"): (0.0, 1.5, 3.0, 6.5),       # pan extérieur (u en travers, v le long, bouche en haut)
    ("tube", "inner"): (3.5, 1.5, 6.5, 6.5),       # pan intérieur, brûlé vers la bouche
    ("tube", "nose"): (7.0, 0.0, 11.0, 4.0),       # ogive vue de face, centrée en (9 ; 2)
    ("tube", "nose_side"): (7.0, 4.5, 11.0, 8.5),
    ("tube", "flat"): (12.0, 0.0, 16.0, 2.0),      # bout des pans coupés, sans grain (ML_FLAT)
    ("tube", "visor"): (0.0, 9.0, 12.0, 14.0),     # volets : dessus
    ("tube", "visor_lip"): (0.0, 14.5, 12.0, 16.0),
}


def ml_ogive(z, r):
    """Ogive de missile vue de face : pointe rouge, corps blanc (couleurs du missile en vol), angles sombres pour l'arrondir."""
    def px(i, j):
        d = math.hypot(i + 0.5 - z.w / 2, j + 0.5 - z.h / 2)
        return RED_L if d < 1.0 else AT_RED if d < 2.3 else LI_W if d < 3.2 else ANTH_DD
    z.fill(lambda i, j: li_grain(r, px(i, j), 0.02))


def ml_tubes(t, r, bloc, role="tube"):
    zone(t, bloc, role, "lip").fill(lambda i, j: STEEL_L)
    o = zone(t, bloc, role, "outer")
    o.fill(lambda i, j: li_grain(r, STEEL if j < 3 else STEEL_D, 0.04))
    o.hline(0, STEEL_L, 0.8)
    o.hline(3, STEEL_DD, 0.7)
    n = zone(t, bloc, role, "inner")
    n.fill(lambda i, j: li_grain(r, ramp(((0, ANTH), (3, ANTH_D), (6, INK)), j), 0.03))
    ml_ogive(zone(t, bloc, role, "nose"), r)
    s = zone(t, bloc, role, "nose_side")
    s.fill(lambda i, j: li_grain(r, AT_RED if j < 2 else LI_W, 0.03))


# Le bout des pans coupés (« flat ») déborde sur la façade du caisson, dans le même plan : les texels qui se recouvrent portent la même couleur.
# Façade : {(a, b) depuis un angle, en texels, symétrique : 0 clair, 1 joint, 2 sombre}. Bout d'un pan : quatre rangs depuis l'arête.
ML_COINS = {(5, 0): 0, (5, 1): 0, (6, 1): 0, (5, 2): 0, (6, 2): 2, (7, 2): 1, (5, 3): 2, (6, 3): 2, (7, 3): 2, (5, 4): 2, (6, 4): 2}
ML_FLAT = ("00000000", "00000000", "02000202", "22222222")


def ml_coins(z, clair, joint, sombre):
    for (a, b), k in ML_COINS.items():
        for i, j in ((a, b), (b, a)):
            for x, y in ((i, j), (z.w - 1 - i, j), (i, z.h - 1 - j), (z.w - 1 - i, z.h - 1 - j)):
                z.set(x, y, (clair, joint, sombre)[k])


def ml_flat(z, clair, sombre):
    z.fill(lambda i, j: sombre if ML_FLAT[j][i] == "2" else clair)


def ml_pod(name):
    r, t = fond(name, LI_L, LI, LI_W)
    z = zone(t, "missile_launcher", "pod", "face")

    def px(i, j):
        e = min(i, j, z.w - 1 - i, z.h - 1 - j, (i + j - 4) * .7, (z.w - 1 - i + j - 4) * .7, (i + z.h - 1 - j - 4) * .7,
                (z.w + z.h - 2 - i - j - 4) * .7)
        return LI_L if e < 2 else LI_SEAM if e < 3 else li_grain(r, ANTH_D, 0.03)       # liseré sans grain : les pans coupés s'y superposent
    z.fill(px)
    ml_coins(z, LI_L, LI_SEAM, ANTH_D)
    return t


def ml_tube(name):
    """Tubes d'acier, ogives blanches et rouges, volets gris clair à lèvre hachurée."""
    r, t = fond(name)
    ml_tubes(t, r, "missile_launcher")
    ml_flat(zone(t, "missile_launcher", "tube", "flat"), LI_L, ANTH_D)
    v = zone(t, "missile_launcher", "tube", "visor")
    v.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    v.hline(0, LI_W, 0.8)
    v.seam(5)
    for i in (2, 11, 20):
        v.screw(i, 7)
    h = zone(t, "missile_launcher", "tube", "visor_lip")
    h.fill(lambda i, j: li_grain(r, (AMBER_L if j == 0 else AMBER) if (i + j) % 8 < 4 else ANTH_DD, 0.04))
    return t


def roles_missile_launcher():
    """« pod » : façade du caisson ; « tube » : tubes, ogives, volets."""
    return {"pod": ml_pod, "tube": ml_tube}


BLOCK_ROLES["missile_launcher"] = roles_missile_launcher


# --------------------------------------------------------------------------------------
# Gatling (arme fixe)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["gatling_gun"] = {
    ("barrel", "side"): (0.0, 0.0, 2.0, 10.0),     # flanc d'un canon (v le long, bouche en haut)
    ("barrel", "bore"): (2.5, 0.0, 4.5, 2.0),      # bouche
    ("barrel", "ring"): (5.0, 0.0, 9.0, 2.0),      # chant des colliers et du frein de bouche
    ("barrel", "disk"): (5.0, 2.3, 15.0, 12.3),    # flanc des colliers, centré en (10 ; 7,3) : sans grain
    ("barrel", "belt"): (8.0, 12.5, 16.0, 16.0),   # bande de cartouches (cartouches en travers de u)
    ("barrel", "shell"): (0.0, 10.5, 4.6, 16.0),   # pan de la culasse
    ("ammo", "door"): (0.0, 0.0, 6.6, 10.0),       # flanc du carter à munitions
    ("ammo", "front"): (7.0, 0.0, 11.0, 10.0),     # face avant : jauge de munitions
    ("ammo", "top"): (0.0, 11.0, 6.6, 15.0),       # couvercle (u le long de z)
}


def gg_canons(t, r, bloc, role="barrel"):
    s = zone(t, bloc, role, "side")
    s.fill(lambda i, j: li_grain(r, (STEEL_L, STEEL, STEEL_D, STEEL_D)[min(i, 3)] if j > 2 else (78, 84, 104), 0.05))
    b = zone(t, bloc, role, "bore")
    b.fill(lambda i, j: INK if 0 < i < b.w - 1 and 0 < j < b.h - 1 else STEEL_L if i + j < b.w else STEEL)
    g = zone(t, bloc, role, "ring")
    g.fill(lambda i, j: li_grain(r, STEEL_D, 0.04))
    g.hline(0, STEEL_L, 0.8)
    g.hline(-1, STEEL_DD, 0.7)
    d = zone(t, bloc, role, "disk")
    d.fill(lambda i, j: STEEL_D)
    if (role, "belt") not in BLOCK_ZONES[bloc]:
        return
    c = zone(t, bloc, role, "belt")
    c.fill(lambda i, j: li_grain(r, ANTH_DD if i % 3 == 2 else ((232, 190, 96) if i % 3 == 0 else (184, 136, 52)), 0.04))
    c.hline(0, ANTH_D, 1.0)
    c.hline(1, STEEL_L, 0.5)
    c.hline(-1, ANTH_D, 1.0)


def gg_barrel(name):
    """Canons bleuis à la bouche, colliers, bande de cartouches de laiton, pans de la culasse."""
    r, t = fond(name)
    gg_canons(t, r, "gatling_gun")
    s = zone(t, "gatling_gun", "barrel", "shell")
    s.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    s.vline(0, ANTH_L, 0.6)
    s.hline(2, ANTH_DD, 0.8)
    s.hline(3, ANTH_L, 0.4)
    return t


def gg_ammo(name):
    """Carter à munitions gris clair : porte à deux attaches ambre, couvercle à charnières, jauge de munitions verticale à l'avant."""
    r, t = fond(name, LI_L, LI, LI_W)
    d = zone(t, "gatling_gun", "ammo", "door")
    d.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    d.rect(0, 0, d.w - 1, 0, LI_W, 0.8)
    d.rect(0, -1, d.w - 1, -1, LI_SEAM, 0.7)
    d.rect(2, 5, -3, -4, LI_D, 0.7)                           # panneau embouti
    d.rect(3, 6, -4, -5, LI, 1.0)
    for i0 in (2, -4):
        d.rect(i0, 1, i0 + 1, 2, AMBER)
        d.rect(i0, 2, i0 + 1, 2, AMBER_D)
    o = zone(t, "gatling_gun", "ammo", "top")
    o.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    o.hline(0, LI_W, 0.6)
    o.hline(-1, LI_D, 0.8)
    o.vline(4, LI_SEAM, 0.8)
    o.vline(5, WHITE, 0.3)
    for j in (2, -3):
        o.screw(2, j)
        o.screw(-4, j)
    f = zone(t, "gatling_gun", "ammo", "front")
    f.fill(lambda i, j: li_grain(r, LI_L, 0.03))
    f.hline(0, LI_W, 0.7)
    f.hline(-1, LI_SEAM, 0.7)
    f.rect(2, 4, 5, 15, ANTH_DD)
    for j in range(5, 15, 2):
        f.rect(3, j, 4, j, AMBER if j > 5 else ANTH_L)
    return t


def roles_gatling_gun():
    """« barrel » : canons, colliers, cartouches, culasse ; « ammo » : carter à munitions."""
    return {"barrel": gg_barrel, "ammo": gg_ammo}


BLOCK_ROLES["gatling_gun"] = roles_gatling_gun


# --------------------------------------------------------------------------------------
# Tourelles 3 × 3 × 3 : socles jumeaux (mêmes peintres, graines propres à chaque bloc)
# --------------------------------------------------------------------------------------
BASE_ZONES = {
    ("base", "hatch"): (0.0, 0.0, 14.0, 9.8),      # trappe de visite de l'avant
    ("base", "led"): (14.5, 0.0, 15.5, 1.0),       # voyant (émission 15)
    ("base", "gear"): (0.0, 10.3, 7.6, 12.8),      # denture de la couronne, un segment
    ("base", "flat"): (8.0, 10.0, 16.0, 16.0),     # dessus de la couronne : une seule couleur
}
BLOCK_ZONES["gatling_turret"] = dict(BASE_ZONES)
BLOCK_ZONES["missile_turret"] = dict(BASE_ZONES)


def tu_base(bloc, motif):
    def peindre(name):
        """Socle : trappe de visite à poignée, écran d'état bleu (dessin de l'arme), denture et dessus de la couronne."""
        r, t = fond(name)
        h = zone(t, bloc, "base", "hatch")                      # 28 × 19,6
        h.fill(lambda i, j: li_grain(r, LI_L, 0.03))
        h.hline(0, LI_W, 0.8)
        h.rect(3, 3, 24, -3, LI_SEAM, 0.8)                      # joint de la trappe
        h.rect(4, 4, 23, -4, LI, 1.0)
        h.rect(4, -4, 23, -4, LI_D, 0.7)
        h.rect(6, 6, 14, 12, ANTH_DD)                           # écran
        h.rect(7, 7, 13, 11, (12, 34, 66))
        motif(h, 7, 7)
        h.rect(19, 8, 20, 12, CHR_DD)                           # poignée
        h.rect(19, 8, 19, 12, CHR_W)
        h.rect(7, 14, 13, 14, ANTH_D)                           # fente d'aération
        for i, j in ((5, 5), (22, 5), (5, -6), (22, -6)):
            h.screw(i, j)
        led = zone(t, bloc, "base", "led")
        led.fill(lambda i, j: mix(LED_G, WHITE, 0.45) if (i, j) == (0, 0) else LED_G)
        g = zone(t, bloc, "base", "gear")
        g.fill(lambda i, j: li_grain(r, (STEEL_L, STEEL, INK)[i % 3], 0.04))
        g.hline(0, STEEL_L, 1.0)
        g.hline(-1, STEEL_D, 1.0)
        zone(t, bloc, "base", "flat").fill(lambda i, j: STEEL_D)
        return t
    return peindre


def motif_balles(h, x, y):
    """Réticule de visée : croix ambre dans un cercle bleu clair."""
    for i, j in ((2, 0), (4, 0), (1, 1), (5, 1), (1, 3), (5, 3), (2, 4), (4, 4)):
        h.set(x + i, y + j, ION_L)
    for i, j in ((3, 1), (3, 3), (2, 2), (4, 2)):
        h.set(x + i, y + j, AMBER)


def motif_missile(h, x, y):
    """Missile en vol : ogive rouge, corps clair, panache."""
    for i, c in enumerate((AMBER, ION_L, LI_W, LI_W, LI_W, RED_L, RED_L)):
        h.set(x + i, y + 2, c)
    for i, j in ((2, 1), (2, 3)):
        h.set(x + i, y + j, ION_L)


def roles_gatling_turret():
    """« base » : trappe et écran, voyant, couronne d'orientation."""
    return {"base": tu_base("gatling_turret", motif_balles)}


def roles_missile_turret():
    return {"base": tu_base("missile_turret", motif_missile)}


BLOCK_ROLES["gatling_turret"] = roles_gatling_turret
BLOCK_ROLES["missile_turret"] = roles_missile_turret


# --------------------------------------------------------------------------------------
# Tête de la tourelle gatling
# --------------------------------------------------------------------------------------
HEAD_ZONES = {
    ("yoke", "cap"): (0.0, 0.0, 4.0, 2.0),         # chant du chapeau d'axe
    ("yoke", "hub"): (4.5, 0.0, 13.5, 9.0),        # chapeau d'axe, centré en (9 ; 4,5) : ambre sans grain
    ("yoke", "lens"): (0.0, 2.5, 4.0, 6.5),        # objectif (4 × 4)
    ("yoke", "disk"): (0.0, 9.2, 8.0, 16.0),       # dessus et dessous du plateau : une seule couleur
}
BLOCK_ZONES["gatling_turret_head"] = dict(HEAD_ZONES)
BLOCK_ZONES["gatling_turret_head"].update({
    ("barrel", "side"): (0.0, 0.0, 2.6, 16.0),     # flanc d'un canon (bouche en haut)
    ("barrel", "bore"): (3.0, 0.0, 5.6, 2.6),
    ("barrel", "ring"): (6.0, 0.0, 11.0, 2.5),     # chant des colliers
    ("barrel", "disk"): (5.0, 5.0, 16.0, 16.0),    # flanc des colliers, centré en (10,5 ; 10,5)
    ("breech", "shell"): (0.0, 0.0, 5.0, 16.0),    # pan de la culasse
    ("breech", "drum"): (5.5, 0.0, 9.5, 14.0),     # pan du tambour à munitions
})


def tu_yoke(bloc):
    def peindre(name):
        """Chapeaux d'axe ambre, objectif bleu, plateau d'acier."""
        r, t = fond(name)
        c = zone(t, bloc, "yoke", "cap")
        c.fill(lambda i, j: AMBER)
        c.hline(0, AMBER_L, 1.0)
        c.hline(-1, AMBER_D, 1.0)
        zone(t, bloc, "yoke", "hub").fill(lambda i, j: AMBER)
        z = zone(t, bloc, "yoke", "lens")
        z.fill(lambda i, j: ANTH_DD if min(i, j, z.w - 1 - i, z.h - 1 - j) < 1 else ION_D if min(i, j, z.w - 1 - i, z.h - 1 - j) < 2 else ION)
        z.set(2, 2, WHITE)
        z.set(3, 2, ION_L)
        z.set(2, 3, ION_L)
        zone(t, bloc, "yoke", "disk").fill(lambda i, j: STEEL_D)
        return t
    return peindre


def gt_barrel(name):
    """Canons, colliers et frein de bouche, aux couleurs de la gatling fixe."""
    r, t = fond(name)
    gg_canons(t, r, "gatling_turret_head")
    return t


def gt_breech(name):
    """Pans de la culasse (anthracite, joints francs) et du tambour (cartouches de laiton derrière deux cerclages)."""
    r, t = fond(name)
    b = "gatling_turret_head"
    s = zone(t, b, "breech", "shell")
    s.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    s.vline(0, ANTH_L, 0.7)
    for j in (7, 21):
        s.hline(j, ANTH_DD, 0.8)
        s.hline(j + 1, ANTH_L, 0.5)
    d = zone(t, b, "breech", "drum")
    d.fill(lambda i, j: li_grain(r, ANTH_DD if j % 3 == 2 else ((232, 190, 96) if j % 3 == 0 else (184, 136, 52)), 0.04))
    for j0, j1 in ((0, 4), (d.h // 2 - 2, d.h // 2 + 1), (d.h - 5, d.h - 1)):
        d.rect(0, j0, -1, j1, LI)
        d.hline(j0, LI_W, 0.8)
        d.hline(j1, LI_SEAM, 0.8)
    return t


def roles_gatling_turret_head():
    """« yoke » : fourche, optique et plateau ; « barrel » : canons ; « breech » : culasse et tambour."""
    return {"yoke": tu_yoke("gatling_turret_head"), "barrel": gt_barrel, "breech": gt_breech}


BLOCK_ROLES["gatling_turret_head"] = roles_gatling_turret_head


# --------------------------------------------------------------------------------------
# Tête de la tourelle lance-missiles
# --------------------------------------------------------------------------------------
BLOCK_ZONES["missile_turret_head"] = {
    ("tube", "outer"): (0.0, 0.0, 3.0, 11.2),      # pan extérieur d'un tube (bouche en haut)
    ("tube", "inner"): (3.5, 0.0, 6.5, 11.2),
    ("tube", "nose_side"): (7.0, 0.0, 10.0, 9.0),
    ("tube", "nose"): (11.0, 0.0, 15.0, 4.0),      # ogive, centrée en (13 ; 2)
    ("tube", "lip"): (11.0, 5.0, 14.0, 6.0),
    ("sensor", "eye"): (0.0, 0.0, 16.0, 11.6),     # face avant de la tête de visée
    ("basket", "rear_up"): (0.0, 0.0, 8.0, 15.8),  # dos d'un panier au-dessus de y = 32 : tuyères
    ("basket", "rear_low"): (8.0, 0.0, 16.0, 3.8), # dos d'un panier sous y = 32
    ("basket", "disk"): (8.0, 9.0, 16.0, 15.8),    # dessus et dessous du plateau : une seule couleur
}
MT_Y = (31.6, 38.0, 44.4)      # hauteur des trois tubes d'un panier (px du modèle)
MT_HAUT = 47.7                 # dessus d'un panier


def mt_tube(name):
    """Tubes d'acier et missiles rouges et blancs, aux couleurs du lance-missiles fixe."""
    r, t = fond(name)
    ml_tubes(t, r, "missile_turret_head")
    return t


def mt_sensor(name):
    """Tête de visée : grand objectif bleu, petit capteur infrarouge ambre, façade anthracite à liseré clair."""
    r, t = fond(name)
    z = zone(t, "missile_turret_head", "sensor", "eye")          # 32 × 23

    def px(i, j):
        if min(i, j, z.w - 1 - i, z.h - 1 - j) < 1:
            return ANTH_L
        d = math.hypot(i + .5 - 13, j + .5 - 11.5)
        if d < 8:
            if d >= 6.6:
                return STEEL_L if i + j < 24 else STEEL_D
            if d >= 5.6:
                return ANTH_DD
            return ION_L if math.hypot(i + .5 - 10.5, j + .5 - 9) < 1.6 else ION if d < 3.4 else ION_D
        q = math.hypot(i + .5 - 25.5, j + .5 - 7.5)
        if q < 2.9:
            return AMBER if q < 1.6 else ANTH_DD
        if 23 <= i <= 27 and j in (14, 16, 18):
            return ANTH_DD
        return ANTH_D
    z.fill(lambda i, j: li_grain(r, px(i, j), 0.02))
    return t


def mt_basket(name):
    """Dos des paniers : trois tuyères cerclées de cuivre par panier (souffle du départ)."""
    r, t = fond(name)
    b = "missile_turret_head"
    for cle, haut in (("rear_up", MT_HAUT), ("rear_low", 32.0)):
        z = zone(t, b, "basket", cle)

        def px(i, j):
            y = haut - (j + .5) / 2
            d = min(math.hypot((i + .5) / 2 - 4, y - c) for c in MT_Y)
            if d < 2.6:
                return INK if d < 1.5 else ANTH_DD if d < 1.9 else CU_D if y < min(MT_Y, key=lambda c: abs(c - y)) else CU
            if i in (0, z.w - 1) or y > MT_HAUT - .5 or y < 28.8:
                return LI_D
            return LI_L
        z.fill(lambda i, j: li_grain(r, px(i, j), 0.03))
    zone(t, b, "basket", "disk").fill(lambda i, j: STEEL_D)
    return t


def roles_missile_turret_head():
    """« tube » : tubes et missiles ; « sensor » : visée ; « basket » : dos des paniers et plateau."""
    return {"tube": mt_tube, "sensor": mt_sensor, "basket": mt_basket}


BLOCK_ROLES["missile_turret_head"] = roles_missile_turret_head
