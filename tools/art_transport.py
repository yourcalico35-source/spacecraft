#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures propres de la famille « stockage et convoyeurs » : petit et grand conteneurs, jonction de convoyeur, connecteur, bloc de
fusion. 32 × 32 texels (deux par px de modèle). Le reste de chaque bloc vient des matières communes (se_plate, se_dark, se_chrome,
se_hazard, se_port).

Signature de famille : la « pièce de coin », cube d'anthracite à arête usée et à trou oblong bordé de chrome (coin_*), aux coins des
deux conteneurs ; ports ambre du mod (se_port) sur une platine.

Zones : (u0, v0, u1, v1) en px de modèle, à la taille des faces. Les petites zones (moins de 8 px) tiennent dans un quadrant.
"""
from art_common import *   # noqa: F401,F403

BLOCK_ZONES = {}
BLOCK_ROLES = {}


def rng(nom):
    return rng_for(nom, "block_art")


# --------------------------------------------------------------------------------------
# Aides communes de la famille
# --------------------------------------------------------------------------------------
def vis(z, i, j):
    """Vis de 1 px (2 × 2 texels), éclairée en haut à gauche."""
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        z.set(i + a, j + b, c)


def eclats(z, r, p, couleur=CHR_L, k=0.5):
    """Peinture écaillée le long des quatre arêtes d'une zone."""
    for i in range(z.w):
        for j in range(z.h):
            if (i in (0, z.w - 1) or j in (0, z.h - 1)) and r.random() < p:
                z.blend(i, j, couleur, k)


def coin(z, r, trou):
    """Face extérieure d'une pièce de coin : fonte anthracite, arête du bord éclairée, trou de levage oblong {@code trou} =
    (i0, j0, i1, j1) à lèvre usée."""
    z.fill(lambda i, j: li_grain(r, ANTH, 0.04))
    z.hline(0, ANTH_L, 0.8)
    z.vline(0, ANTH_L, 0.45)
    z.hline(-1, ANTH_D, 0.7)
    z.vline(-1, ANTH_D, 0.45)
    i0, j0, i1, j1 = trou
    z.rect(i0, j0, i1, j1, INK, 1.0)
    z.hline(j0 - 1, ANTH_D, 0.8, i0, i1)                # ombre au-dessus, lèvre polie en dessous
    z.hline(j1 + 1, CHR_D, 0.7, i0, i1)


def coin_joue(z, r):
    """Faces d'une pièce de coin tournées vers le corps du bloc : à l'ombre, unies."""
    z.fill(lambda i, j: li_grain(r, ANTH_D, 0.04))
    z.hline(0, ANTH, 0.6)
    z.vline(0, ANTH, 0.6)


ACIER_L, ACIER, ACIER_D, ACIER_DD = (166, 171, 177), (138, 143, 150), (108, 113, 120), (80, 84, 91)   # tôle des caisses


def tole_ondulee(z, r, periode, phase=0):
    """Tôle ondulée gris moyen, ondes verticales ({@code periode} texels) : crête claire, versant éclairé, versant à l'ombre, creux."""
    def px(i, j):
        q = ((i + phase) % periode) / periode
        return li_grain(r, ACIER_L if q < 0.25 else ACIER if q < 0.5 else ACIER_D if q < 0.75 else ACIER_DD, 0.02)
    z.fill(px)


# --------------------------------------------------------------------------------------
# Petit conteneur (1×1×1)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["small_cargo_container"] = {
    ("hull", "panel"): (0.0, 0.0, 12.0, 10.0),      # fond ondulé des flancs et du dos, 1 px caché sous chaque montant (u 1..11 visible)
    ("hull", "corner"): (12.5, 0.0, 16.0, 3.5),     # pièce de coin, faces extérieures 3,5 × 3,5
    ("hull", "corner_in"): (12.5, 4.0, 16.0, 7.5),  # pièce de coin, faces tournées vers le corps
    ("hull", "handle"): (0.0, 11.0, 3.0, 12.5),     # levier ambre des barres
    ("hull", "handle_side"): (0.0, 13.0, 3.0, 14.0),
    ("door", "doors"): (0.0, 0.0, 12.0, 10.0),      # double porte, 1 px caché sous chaque montant
}


def petit_hull(nom):
    """Coque du petit conteneur : tôle ondulée gris clair, pièces de coin en fonte anthracite, leviers ambre."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    Z = BLOCK_ZONES["small_cargo_container"]
    p = AtZone(t, "hull", "panel", Z)                   # 24 × 20, colonnes 2..21 visibles
    tole_ondulee(p, r, 4, phase=2)
    p.hline(0, ANTH, 0.45)                              # ombre sous la lisse
    p.hline(1, ANTH, 0.18)
    p.hline(-1, ANTH, 0.35)
    p.rect(0, 0, 2, 19, ANTH, 0.35)
    p.rect(21, 0, 23, 19, ANTH, 0.35)
    li_patina(t, r, grime=3, scuffs=4, strength=0.7)
    c = AtZone(t, "hull", "corner", Z)                  # 7 × 7
    coin(c, r, (2, 2, 4, 4))
    coin_joue(AtZone(t, "hull", "corner_in", Z), r)
    for nom_z in ("handle", "handle_side"):
        h = AtZone(t, "hull", nom_z, Z)
        h.fill(lambda i, j: li_grain(r, AMBER, 0.04))
        h.hline(0, AMBER_L, 0.8)
        h.hline(-1, AMBER_D, 0.8)
    return t


def petit_door(nom):
    """Double porte : deux vantaux gris moyen à panneaux emboutis, joint noir au milieu."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    li_patina(t, r, grime=3, scuffs=3, strength=0.7)
    d = AtZone(t, "door", "doors", BLOCK_ZONES["small_cargo_container"])   # 24 × 20, colonnes 2..21 visibles
    d.fill(lambda i, j: li_grain(r, ACIER, 0.03))
    for x0, x1 in ((2, 10), (13, 21)):                  # vantaux
        d.rect(x0, 1, x1, 1, ACIER_L, 0.9)
        d.vline(x0, ACIER_L, 0.7)
        d.vline(x1, ACIER_DD, 0.8)
        d.hline(18, ACIER_DD, 0.8, x0, x1)
    for x0, x1 in ((5, 9), (14, 18)):                   # panneaux emboutis, entre barre et joint
        for y0, y1 in ((3, 7), (13, 16)):
            d.rect(x0, y0, x1, y1, ACIER_D, 1.0)
            d.hline(y0, ACIER_DD, 1.0, x0, x1)
            d.vline(x0, ACIER_DD, 0.7, y0, y1)
            d.hline(y1 + 1, ACIER_L, 0.8, x0, x1)
    d.rect(11, 0, 12, 19, INK, 1.0)                     # joint de caoutchouc
    d.hline(0, ANTH_D, 0.6)
    d.hline(-1, ANTH_D, 0.4)
    return t


def roles_petit_conteneur():
    """« hull » : tôle ondulée, pièces de coin, leviers ; « door » : double porte."""
    return {"hull": petit_hull, "door": petit_door}


BLOCK_ROLES["small_cargo_container"] = roles_petit_conteneur


# --------------------------------------------------------------------------------------
# Grand conteneur (3×3×3)
# --------------------------------------------------------------------------------------
# « wall » et « leaf » sont des tuiles entières de 16 px, raccordables, posées en uv projetées : rien n'y marque les bords de case.
# « leaf » se lit décalée d'une demi-tuile : le joint des vantaux (u = 8) tombe au milieu de la façade (x = 24) et sur les rives de la
# baie (x = 8 et 40), la traverse (v = 8) à mi-hauteur et sur les lisses.
BLOCK_ZONES["large_cargo_container"] = {
    ("gear", "corner"): (0.0, 0.0, 8.0, 8.0),       # pièce de coin, faces extérieures 8 × 8
    ("gear", "corner_in"): (8.0, 0.0, 16.0, 8.0),   # pièce de coin, faces tournées vers le corps
    ("gear", "lever"): (0.0, 9.0, 5.0, 11.0),       # levier ambre 5 × 2
    ("gear", "lever_side"): (0.0, 12.0, 5.0, 14.0),
    ("gear", "label"): (8.0, 9.0, 16.0, 13.0),      # plaque de marquage du linteau 8 × 4 (caisses empilées)
    ("gear", "label_side"): (8.0, 14.0, 16.0, 14.5),
}


def grand_wall(nom):
    """Tôle ondulée du grand conteneur : mêmes ondes que le petit, deux fois plus larges (période 4 px)."""
    r = rng(nom)
    t = Tex()
    for i in range(N):
        q = (i % 8) / 8
        c = ACIER_L if q < 0.25 else ACIER if q < 0.5 else ACIER_D if q < 0.75 else ACIER_DD
        for j in range(N):
            t.set(i, j, li_grain(r, c, 0.02))
    li_patina(t, r, grime=4, scuffs=6, strength=0.7)
    return t


def grand_leaf(nom):
    """Vantaux de la grande porte : panneau embouti par demi-vantail, joint noir vertical, traverse horizontale."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, ACIER, ACIER_D, ACIER_L, 0.06)

    def rel(i):                                         # texel relatif au joint (−16..15)
        return (i + 16) % 32
    for y in range(N):
        for x in range(N):
            a, b = rel(x), rel(y)                       # 0 = joint
            if a in (0, 31):
                t.set(x, y, INK if a == 0 else ANTH_DD)
            elif a == 1:
                t.blend(x, y, ACIER_L, 0.9)
            elif a == 30:
                t.blend(x, y, ACIER_DD, 0.9)
            elif b in (0, 31, 1, 30):                   # traverse
                t.blend(x, y, ACIER_L if b == 30 else ACIER_DD if b == 1 else ACIER, 0.8)
            elif 5 <= a <= 26 and 5 <= b <= 26:         # panneau embouti
                if b == 5 or a == 5:
                    t.blend(x, y, ACIER_DD, 0.9)
                elif b == 26 or a == 26:
                    t.blend(x, y, ACIER_L, 0.8)
                else:
                    t.blend(x, y, ACIER_D, 0.8)
    li_patina(t, r, grime=3, scuffs=5, strength=0.7)
    return t


def grand_gear(nom):
    """Pièces de coin en fonte, leviers ambre, plaque de marquage."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    Z = BLOCK_ZONES["large_cargo_container"]
    c = AtZone(t, "gear", "corner", Z)                  # 16 × 16
    coin(c, r, (5, 4, 10, 11))
    c.hline(1, ANTH_L, 0.35)
    c.vline(1, ANTH_L, 0.2)
    c.hline(-2, ANTH_D, 0.35)
    coin_joue(AtZone(t, "gear", "corner_in", Z), r)
    for nom_z in ("lever", "lever_side"):
        h = AtZone(t, "gear", nom_z, Z)
        h.fill(lambda i, j: li_grain(r, AMBER, 0.04))
        h.hline(0, AMBER_L, 0.8)
        h.hline(-1, AMBER_D, 0.8)
        eclats(h, r, 0.1)
    e = AtZone(t, "gear", "label", Z)                   # 16 × 8 : trois caisses en pyramide, filets ambre
    e.fill(lambda i, j: li_grain(r, ANTH_D, 0.03))
    e.hline(0, AMBER, 1.0)
    e.hline(-1, AMBER_D, 1.0)
    for x0, x1, y in ((6, 9, 1), (3, 6, 4), (9, 12, 4)):
        e.rect(x0, y, x1, y + 1, LI_L, 1.0)
        e.hline(y + 1, LI_D, 1.0, x0, x1)
    AtZone(t, "gear", "label_side", Z).fill(lambda i, j: ANTH_DD)
    return t


def grand_skin(nom):
    """Toit et fond : grandes tôles gris clair, un joint tous les 16 px dans un seul sens et deux files de rivets ; fond presque uni
    (pas de marbré : sa répétition dessinerait les cases)."""
    r = rng(nom)
    t = Tex()
    for y in range(N):
        for x in range(N):
            t.set(x, y, li_grain(r, mix(LI, LI_L, 0.75), 0.018))
    for j in range(N):
        t.set(15, j, LI_SEAM)
        t.blend(16, j, LI_W, 0.6)
    for j in (3, 11, 19, 27):
        for i in (12, 19):
            t.set(i, j, LI_SEAM)
            t.blend(i + 1, j + 1, LI_W, 0.35)
    li_patina(t, r, grime=0, scuffs=5, strength=0.9)
    return t


def roles_grand_conteneur():
    """« wall » : tôle ondulée ; « leaf » : vantaux ; « skin » : toit et fond ; « gear » : pièces de coin, leviers, marquage."""
    return {"wall": grand_wall, "leaf": grand_leaf, "skin": grand_skin, "gear": grand_gear}


BLOCK_ROLES["large_cargo_container"] = roles_grand_conteneur


# --------------------------------------------------------------------------------------
# Jonction de convoyeur (1×1×1)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["conveyor_junction"] = {
    ("node", "corner"): (0.0, 0.0, 5.0, 5.0),       # bloc d'angle, faces extérieures 5 × 5 (mêmes sur les six faces du nœud)
    ("node", "corner_in"): (8.0, 0.0, 13.0, 5.0),   # bloc d'angle, faces tournées vers les gorges
}


def jonction_node(nom):
    """Blocs d'angle : tôle gris clair ; (0, 0) est au sommet du cube (la maquette retourne la zone pour chaque angle). Arêtes du cube
    éclairées et écaillées, joint en équerre, une vis, bord de gorge plus sombre ; joues à l'ombre. Le même dessin sur
    les six faces : aucune n'est « l'avant »."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    Z = BLOCK_ZONES["conveyor_junction"]
    c = AtZone(t, "node", "corner", Z)                  # 10 × 10
    c.fill(lambda i, j: li_grain(r, mix(LI, LI_L, 0.7), 0.02))
    c.hline(-1, LI_D, 0.9)
    c.vline(-1, LI_D, 0.9)
    c.hline(0, LI_W, 0.75)
    c.vline(0, LI_W, 0.75)
    c.hline(6, LI_SEAM, 0.4, 0, 6)                      # joint en équerre, parallèle aux bords de gorge
    c.vline(6, LI_SEAM, 0.4, 0, 6)
    vis(c, 3, 3)
    for i, j in ((3, 0), (4, 0), (8, 0), (0, 2), (0, 7)):   # écailles des arêtes
        c.blend(i, j, LI_SEAM, 0.35)
    d = AtZone(t, "node", "corner_in", Z)               # 10 × 10 : rangée et colonne 0 au bord de l'enveloppe
    d.fill(lambda i, j: li_grain(r, LI_D, 0.02))
    d.hline(0, LI, 0.7)
    d.vline(0, LI, 0.7)
    return t


def roles_jonction():
    """« node » : blocs d'angle."""
    return {"node": jonction_node}


BLOCK_ROLES["conveyor_junction"] = roles_jonction


# --------------------------------------------------------------------------------------
# Connecteur (1×1×1)
# --------------------------------------------------------------------------------------
# Segments d'anneau : u le long de l'arc, v = 0 au grand rayon. Les faces avant (et arrière) de deux segments voisins se recouvrent vers
# l'axe, dans le même plan : une seule couleur unie après la rangée de lèvre, sinon ces recouvrements scintilleraient en jeu.
BLOCK_ZONES["connector"] = {
    ("ring", "front"): (0.0, 0.0, 3.5, 2.5),        # face avant de l'anneau (peinture ambre)
    ("ring", "flank"): (4.0, 0.0, 7.5, 4.0),        # dehors de l'anneau : v = 0 à l'avant
    ("ring", "bore"): (8.0, 0.0, 11.5, 4.0),        # dedans de l'anneau (chrome) : v = 0 à l'avant
    ("ring", "off"): (0.0, 4.0, 3.5, 5.5),          # dents d'état éteintes
    ("ring", "back"): (0.0, 6.0, 3.5, 8.5),         # dos de l'anneau
    ("ring", "amber"): (4.0, 4.5, 7.5, 6.0),        # dents d'état allumées
    ("ring", "green"): (8.0, 4.5, 11.5, 6.0),       # anneau vert plein
    ("ring", "corner"): (12.5, 0.0, 16.0, 3.5),     # pièce de coin des conteneurs
    ("ring", "corner_in"): (12.5, 4.0, 16.0, 7.5),
    ("ring", "mouth"): (0.0, 9.0, 6.0, 15.0),       # bouche au fond de la gorge
    ("ring", "mouth_side"): (8.0, 8.0, 14.0, 10.0),
    ("ring", "barrel"): (7.0, 11.0, 16.0, 16.0),    # pan du fût 5 × 9, couché (dessin symétrique en u)
}


def connecteur_ring(nom):
    """Anneau de couplage ambre à alésage chromé, couronne d'état (éteinte, ambre, verte), pièces de coin, bouche chromée."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    Z = BLOCK_ZONES["connector"]

    def rangees(zone, couleurs):
        z = AtZone(t, "ring", zone, Z)
        z.fill(lambda i, j: couleurs[min(j, len(couleurs) - 1)])
        return z
    rangees("front", (AMBER_L, ANTH_DD))                # lèvre, gorge des dents d'état
    rangees("back", (ANTH_D,))
    f = rangees("flank", (AMBER_L, AMBER, AMBER, AMBER, AMBER_D, ANTH, ANTH_D, ANTH_D))
    f.fill(lambda i, j: li_grain(r, f.get(i, j), 0.03))
    b = rangees("bore", (AMBER_L, AMBER, CHR_L, CHR, CHR_D, CHR_DD, ANTH_D, ANTH_DD))
    b.fill(lambda i, j: li_grain(r, b.get(i, j), 0.03))
    rangees("off", (AMBER_D, shade(AMBER_D, 0.8), shade(AMBER_D, 0.65)))
    rangees("amber", ((255, 200, 78), (255, 222, 128), (255, 200, 78)))
    rangees("green", (mix(LED_G, WHITE, 0.5), LED_G))
    coin(AtZone(t, "ring", "corner", Z), r, (2, 2, 4, 4))
    coin_joue(AtZone(t, "ring", "corner_in", Z), r)
    m = AtZone(t, "ring", "mouth", Z)                   # 12 × 12 : cadre chromé, volet
    m.fill(lambda i, j: li_grain(r, CHR, 0.03))
    m.hline(0, CHR_W, 0.8)
    m.vline(0, CHR_W, 0.6)
    m.hline(-1, CHR_DD, 0.8)
    m.vline(-1, CHR_DD, 0.7)
    for j in range(2, 10):                              # volet à lames, fermé
        m.hline(j, (ANTH_L, ANTH, ANTH_D, INK)[(j - 2) % 4], 1.0, 2, 9)
    m.vline(2, INK, 0.5, 2, 9)
    ba = AtZone(t, "ring", "barrel", Z)                 # 18 × 10 : tôle gris clair, deux cerclages (i le long de l'axe)
    ba.fill(lambda i, j: li_grain(r, mix(LI, LI_L, 0.5), 0.02))
    ba.hline(0, LI_W, 0.5)
    ba.hline(-1, LI_D, 0.6)
    for i in (3, 14):
        ba.vline(i, LI_SEAM, 0.8)
    ms = AtZone(t, "ring", "mouth_side", Z)
    ms.fill(lambda i, j: li_grain(r, (CHR_L, CHR, CHR_D, CHR_DD)[j], 0.03))
    return t


def roles_connecteur():
    """« ring » : anneau, couronne d'état, pièces de coin, bouche."""
    return {"ring": connecteur_ring}


BLOCK_ROLES["connector"] = roles_connecteur


# --------------------------------------------------------------------------------------
# Bloc de fusion (1×1×1)
# --------------------------------------------------------------------------------------
# Faces longues des griffes : v = 0 à l'avant (la maquette tourne la zone selon la face).
BLOCK_ZONES["merge_block"] = {
    ("claw", "dial"): (0.0, 0.0, 9.0, 9.0),         # plateau rond 9 × 9 (coins cachés par les pans)
    ("claw", "outer"): (10.0, 0.0, 13.5, 5.0),      # griffe, dehors et dedans 3,5 × 5
    ("claw", "flank"): (10.0, 6.0, 13.0, 11.0),     # griffe, flancs 3 × 5
    ("claw", "front"): (0.0, 10.0, 3.5, 13.0),      # griffe, bout avant 3,5 × 3
    ("claw", "jaw"): (4.0, 10.0, 7.5, 12.0),        # mâchoire d'acier 3,5 × 2 au plus
    ("claw", "off"): (4.0, 13.0, 6.5, 15.5),        # feu éteint
    ("claw", "on"): (8.0, 12.0, 11.5, 15.5),        # feu allumé
    ("back", "plate"): (0.0, 0.0, 16.0, 16.0),      # platine de pose, au dos
}


def fusion_claw(nom):
    """Plateau de verrouillage à couronne chromée, griffes ambre à mâchoires d'acier, feux d'alignement."""
    r = rng(nom)
    t = Tex()
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    Z = BLOCK_ZONES["merge_block"]
    d = AtZone(t, "claw", "dial", Z)                    # 18 × 18, centre entre les texels 8 et 9

    def plateau(i, j):
        q = math.hypot(i - 8.5, j - 8.5)
        return CHR if q > 7.4 else CHR_D if q > 6.4 else ANTH_DD if q > 5.4 else ANTH if q > 2.6 else CHR_D if q > 1.5 else INK
    d.fill(lambda i, j: plateau(i, j))                  # sans grain : quatre faces tournées se recouvrent
    for nom_z in ("outer", "flank"):
        z = AtZone(t, "claw", nom_z, Z)                 # rangée 0 à l'avant
        z.fill(lambda i, j: li_grain(r, AMBER, 0.03))
        z.hline(0, AMBER_L, 0.8)
        z.vline(0, AMBER_L, 0.5)
        z.vline(-1, AMBER_D, 0.6)
        z.rect(0, z.h - 2, z.w - 1, z.h - 1, ANTH_D, 0.9)   # pied dans la bride
        eclats(z, r, 0.08)
    f = AtZone(t, "claw", "front", Z)
    f.fill(lambda i, j: li_grain(r, AMBER, 0.03))
    f.hline(0, AMBER_L, 0.8)
    f.vline(0, AMBER_L, 0.6)
    f.hline(-1, AMBER_D, 0.6)
    f.vline(-1, AMBER_D, 0.6)
    z = AtZone(t, "claw", "jaw", Z)
    z.fill(lambda i, j: li_grain(r, (CHR_L, CHR, CHR, CHR_D)[j], 0.03))
    AtZone(t, "claw", "off", Z).fill(lambda i, j: shade(LED_G_D, 0.75))
    AtZone(t, "claw", "on", Z).fill(lambda i, j: mix(LED_G, WHITE, 0.5) if 1 < i < 5 and 0 < j < 4 else LED_G)
    return t


def fusion_back(nom):
    """Platine de pose : tôle gris clair, cadre, panneau embouti en X (le motif du bloc de Space Engineers), quatre boulons."""
    r = rng(nom)
    t = Tex()
    for y in range(N):
        for x in range(N):
            a, b = abs(x - 15.5), abs(y - 15.5)         # symétrique
            c = mix(LI, LI_L, 0.7)
            if max(a, b) > 14.6:
                c = LI_W if x == 0 or y == 0 else LI_D
            elif max(a, b) > 10.6:
                c = LI_SEAM if max(a, b) < 11.6 else c
            elif abs(a - b) < 3.6 or max(a, b) < 5:     # bras du X
                c = LI_L if abs(a - b) < 2.6 or max(a, b) < 4 else LI_D
            else:
                c = ANTH if b > a else mix(ANTH, ANTH_L, 0.4)
            t.set(x, y, li_grain(r, c, 0.02))
    li_patina(t, r, grime=2, scuffs=4, strength=0.7)
    z = AtZone(t, "back", "plate", BLOCK_ZONES["merge_block"])
    for i in (2, 28):
        for j in (2, 28):
            vis(z, i, j)
    vis(z, 15, 15)
    return t


def roles_fusion():
    """« claw » : plateau, griffes, feux d'alignement ; « back » : platine de pose."""
    return {"claw": fusion_claw, "back": fusion_back}


BLOCK_ROLES["merge_block"] = roles_fusion
