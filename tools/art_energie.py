#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures de la famille « énergie et production », reprise dans le nouveau style (32 × 32 texels, 2 texels par px) : batterie, batterie
avancée, raffinerie, petit et gros réacteurs, kit de survie. Les matières communes (se_*) couvrent le reste de ces blocs.

BLOCK_ZONES[bloc] : {(rôle, zone): (u0, v0, u1, v1)} en px de modèle ; BLOCK_ROLES[bloc] : fonction qui renvoie {rôle: peintre(nom)}.
"""
from art_common import *

NS = "block_art"
SCREEN_D, SCREEN, SCREEN_L, SCREEN_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)
CHA_W, CHA_L, CHA, CHA_D, CHA_DD = (214, 255, 222), (158, 250, 176), (104, 226, 130), (54, 150, 82), (24, 58, 38)     # vert de charge

BLOCK_ZONES = {}
BLOCK_ROLES = {}


def en_rng(name):
    return rng_for(name, NS)


def en_zones(t, bloc, role):
    """Fabrique de zones du rôle : z("nom") -> AtZone."""
    return lambda zone: AtZone(t, role, zone, BLOCK_ZONES[bloc])


def en_metal(z, r, base, amount=0.03):
    z.fill(lambda i, j: li_grain(r, base, amount))


def en_uni(z, c):
    """Zone unie (disques superposés dans un même plan : aucune différence, donc aucun scintillement)."""
    z.fill(lambda i, j: c)


def en_rangees(z, r, couleurs, amount=0.03):
    """Pan de cylindre peint en rangées : une couleur par rangée, uniforme dans le tour (les pans se suivent sans couture)."""
    z.fill(lambda i, j: li_grain(r, couleurs[min(j, len(couleurs) - 1)], amount))


def en_biseau(z, clair, sombre, k=0.8):
    """Arête claire en haut et à gauche, sombre en bas et à droite."""
    z.hline(0, clair, k)
    z.vline(0, clair, k * 0.7)
    z.hline(-1, sombre, k)
    z.vline(-1, sombre, k * 0.8)


def en_motif(z, i0, j0, lignes, table):
    """Petit dessin au texel : une lettre par texel (table), « . » laisse le fond."""
    for j, ligne in enumerate(lignes):
        for i, c in enumerate(ligne):
            if c in table:
                z.set(i0 + i, j0 + j, table[c])


ECLAIR = ("..##", ".##.", "####", ".##.", "##..", "#...")


# --------------------------------------------------------------------------------------
# Batterie (1 × 1 × 1) : quatre cellules d'angle, jauge sur les quatre flancs
# --------------------------------------------------------------------------------------
BLOCK_ZONES["battery"] = {
    ("cell", "can"): (0.0, 0.0, 2.5, 10.0),             # cellule : un pan ; v = 13 - y
    ("cell", "stud"): (4.0, 0.0, 7.5, 3.5),             # borne de cuivre vue de dessus
    ("cell", "stud_side"): (4.0, 4.0, 7.5, 5.0),
    ("cell", "deck"): (4.0, 6.0, 15.0, 12.0),           # fond du puits des bornes : bague rouge, hachures, bague noire
    ("meter", "glass"): (0.0, 0.0, 5.0, 10.0),          # vitre de jauge : trois segments éteints
    ("meter", "bar"): (6.0, 0.0, 10.0, 8.5),            # segments allumés, la fenêtre part du bas selon la charge
    ("meter", "bar_end"): (6.0, 9.0, 10.0, 10.0),
    ("meter", "bar_side"): (11.0, 0.0, 12.0, 8.5),
}


def en_cellule(n, haut, bande, corps, pied=2):
    """Rangées d'une cellule : capot chromé, manchon de couleur, liseré clair, gaine anthracite, culot chromé."""
    b0, b1, b2 = bande
    c0, c1, c2 = corps
    rows = [CHR_L, CHR_D] + [b0] + [b1] * (haut - 2) + [b2] + [CHR_L, CHR_DD]
    rows += [c0] + [c1] * (n - len(rows) - pied - 2) + [c2]
    return rows + [CHR_L, CHR_D][:pied]


def ba_cell(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "battery", "cell")
    en_rangees(z("can"), r, en_cellule(20, 6, (CU_L, CU, CU_D), (ANTH_L, ANTH, ANTH_D)))
    s = z("stud")
    en_metal(s, r, CU)
    en_biseau(s, CU_L, CU_D, 1.0)
    s.rect(2, 2, 4, 4, CU_L)
    s.set(4, 4, CU_D)
    s.set(3, 3, (255, 206, 150))
    en_metal(z("stud_side"), r, CU_D)
    d = z("deck")                                                   # 22 × 12
    for j in range(d.h):
        for i in range(d.w):
            d.set(i, j, HAZ_Y if ((i + j) // 2) % 2 == 0 else HAZ_K)
    for i0, i1, c, cd in ((0, 8, RED_L, RED_D), (13, 21, ANTH_D, ANTH_DD)):
        d.rect(i0, 0, i1, 11, cd)
        d.rect(i0 + 1, 1, i1 - 1, 10, c)
    return t


def en_vitre(z, r, segments, icone=None, teinte=CHA_DD):
    """Vitre sombre ; segments = [(j0, j1)] éteints ; icone = (i, j, lignes, couleur)."""
    z.fill(lambda i, j: li_grain(r, (18, 24, 24), 0.04))
    for j0, j1 in segments:
        z.rect(1, j0, z.w - 2, j1, teinte)
        z.hline(j0, mix(teinte, CHA_D, 0.35), 1.0, 1, z.w - 2)
    if icone:
        i, j, lignes, c = icone
        en_motif(z, i, j, lignes, {"#": c})


def en_barre(z, r, segments, vertical=True):
    """Segments allumés : vert vif, reflet clair en haut, cœur presque blanc ; fentes sombres entre eux."""
    z.fill(lambda i, j: (16, 34, 24))
    for a, b in segments:
        if vertical:
            z.rect(0, a, -1, b, CHA)
            z.hline(a, CHA_L)
            z.hline(b, CHA_D)
            z.rect(1, a + 1, -2, b - 1, CHA_L)
            z.rect(2, a + 1, -3, a + 1, CHA_W)
        else:
            z.rect(a, 0, b, -1, CHA)
            z.vline(a, CHA_L)
            z.vline(b, CHA_D)
            z.rect(a + 1, 1, b - 1, -2, CHA_L)
            z.rect(a + 1, 1, a + 1, -2, CHA_W)


BA_SEG = ((0, 4), (6, 10), (12, 16))                                # rangées des segments dans la barre (17 texels, du haut)


def ba_meter(name):
    r = en_rng(name)
    t = Tex(ANTH_D)
    noise_fill(t, r, ANTH_D, ANTH_DD, ANTH, 0.06)
    z = en_zones(t, "battery", "meter")
    en_vitre(z("glass"), r, [(a + 2, b + 2) for a, b in BA_SEG])
    en_barre(z("bar"), r, BA_SEG)
    c = z("bar_side")
    c.fill(lambda i, j: CHA_D if j % 6 != 5 else (16, 34, 24))
    en_uni(z("bar_end"), CHA)
    return t


BLOCK_ROLES["battery"] = lambda: {"cell": ba_cell, "meter": ba_meter}


# --------------------------------------------------------------------------------------
# Raffinerie (2 × 4 × 2) : haut-fourneau rond, bouche de fonte, conduites de cuivre
# --------------------------------------------------------------------------------------
BLOCK_ZONES["refinery"] = {
    ("forge", "drum"): (0.0, 0.0, 6.5, 16.0),           # foyer : un pan, y 32 à 16 (le pied y 16 à 12 reprend le haut)
    ("forge", "cone"): (6.5, 0.0, 13.0, 15.5),          # ventre conique : un pan
    ("forge", "flat"): (13.0, 0.0, 15.5, 7.5),          # dessus et dessous des cerclages (uni)
    ("forge", "soot"): (13.0, 8.0, 15.5, 15.5),         # gueule de cheminée (uni)
    ("forge", "cone_edge"): (15.5, 0.0, 16.0, 15.5),
    ("melt", "lit"): (0.0, 0.0, 7.0, 10.0),             # bain en fusion : une moitié de bouche
    ("melt", "off"): (0.0, 10.0, 7.0, 16.0),            # bain figé
    ("melt", "eye_lit"): (7.5, 0.0, 13.5, 8.0),         # hublots des flancs : cadre et fonte
    ("melt", "eye_off"): (7.5, 8.0, 13.5, 16.0),
    ("melt", "heat"): (14.0, 0.0, 16.0, 6.5),           # gueule de cheminée, chaude ou froide (uni)
    ("melt", "soot"): (14.0, 8.0, 16.0, 14.5),
    ("desk", "panel"): (0.0, 0.0, 9.0, 7.0),            # pupitre : écran, boutons
    ("desk", "panel_edge"): (0.0, 7.0, 9.0, 8.0),
    ("desk", "hatch"): (0.0, 8.0, 8.0, 16.0),           # trappe de décrassage du dos
    ("desk", "pipe"): (11.0, 0.0, 13.0, 15.0),          # conduites de cuivre lisses : un pan, un pan à reflet
    ("desk", "pipe_l"): (13.5, 0.0, 15.5, 15.0),
}


def rf_forge(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "refinery", "forge")
    d = z("drum")                                                   # 13 × 32 : tôle sombre, virole à mi-hauteur, pied chauffé
    base = (88, 91, 97)
    d.fill(lambda i, j: li_grain(r, mix(base, (112, 72, 52), max(0.0, (j - 18) / 13) * 0.75), 0.04))
    d.vline(0, ANTH_DD, 0.7)
    d.vline(1, ANTH_L, 0.4)
    d.seam(15, dark=ANTH_DD, light=ANTH_L)
    for j in (3, 12, 19, 28):
        for i in (3, 9):
            d.set(i, j, CHR_D)
            d.blend(i, j + 1, ANTH_DD, 0.6)
    c = z("cone")                                                   # 13 × 31 : tôle claire, joints entre pans, une soudure
    c.fill(lambda i, j: li_grain(r, LI_L, 0.02))
    c.vline(0, LI_SEAM, 0.75)
    c.vline(1, WHITE, 0.35)
    c.seam(9)
    c.seam(21)
    for j in (12, 24):
        c.screw(6, j)
    for q in range(5):
        for i in range(c.w):
            c.blend(i, c.h - 1 - q, GRIME, 0.3 * (1 - q / 5) * r.uniform(0.5, 1.0))
    en_uni(z("flat"), CHR_D)
    en_uni(z("soot"), (20, 19, 20))
    en_metal(z("cone_edge"), r, LI_D, 0.02)
    return t


def rf_melt(name):
    r = en_rng(name)
    t = Tex(GLOW)
    z = en_zones(t, "refinery", "melt")
    en_uni(z("heat"), (255, 132, 40))
    en_uni(z("soot"), (22, 20, 20))
    for zone, on in (("lit", True), ("off", False)):                # 14 × 20 et 14 × 12 : voûte rouge en haut, bain clair en bas, éclats
        w = z(zone)
        haut = [r.uniform(-1.6, 1.6) for _ in range(w.w)]
        haut = [(haut[i - 1] + haut[i] + haut[(i + 1) % w.w]) / 3 for i in range(w.w)]
        for j in range(w.h):
            for i in range(w.w):
                k = (j + haut[i]) / (w.h - 1)
                if on:
                    c = ramp(((0.0, (196, 52, 18)), (0.35, (240, 96, 24)), (0.65, (255, 146, 36)), (0.82, (255, 196, 74)), (1.0, (255, 236, 160))), k)
                    c = li_grain(r, c, 0.03)
                else:
                    c = ramp(((0.0, (30, 26, 26)), (0.6, (50, 40, 38)), (1.0, (70, 54, 48))), k)
                    c = li_grain(r, c, 0.07)
                w.set(i, j, c)
        for _ in range(5):
            i, j = r.randrange(1, w.w - 2), r.randrange(int(w.h * 0.62), w.h)
            w.rect(i, j, i + 1, j, (255, 255, 236) if on else (118, 58, 34))
        e = z("eye_" + zone)                                        # 12 × 16 : cadre anthracite vissé, deux barrettes
        en_metal(e, r, ANTH, 0.04)
        en_biseau(e, ANTH_L, ANTH_DD)
        for i, j in ((1, 1), (10, 1), (1, 14), (10, 14)):
            e.set(i, j, CHR_D)
        for j in range(3, 13):
            for i in range(3, 9):
                e.set(i, j, w.get(i, 2 + int((j - 3) * 1.7)) if on else (40, 32, 30))
        for j in (6, 9):
            e.hline(j, ANTH_D, 1.0, 3, 8)
    return t


def rf_desk(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "refinery", "desk")
    p = z("panel")                                                  # 18 × 14
    en_metal(p, r, ANTH, 0.04)
    en_biseau(p, ANTH_L, ANTH_DD)
    p.rect(1, 1, 10, 9, INK)
    p.rect(2, 2, 9, 8, SCREEN_D)
    for i, h in enumerate((2, 3, 3, 5, 4, 6)):                      # courbe de température : barres qui montent
        p.rect(2 + i + (i > 2), 8 - h + 1, 2 + i + (i > 2), 8, (255, 158, 60) if i > 3 else SCREEN_L)
    p.hline(2, SCREEN, 0.6, 2, 9)
    for i, c in ((12, LED_R), (14, LED_Y)):
        p.rect(i, 4, i, 5, c)
    p.rect(12, 7, 15, 8, ANTH_DD)
    p.rect(12, 7, 12, 8, CHR_L)
    p.rect(14, 7, 14, 8, CHR_L)
    p.rect(2, 11, 9, 11, CHR_D)
    p.rect(12, 11, 15, 11, AMBER)
    en_metal(z("panel_edge"), r, ANTH_D)
    for zone, cols in (("pipe", (CU, mix(CU, CU_D, 0.25), mix(CU, CU_D, 0.45), CU)), ("pipe_l", (CU, CU_L, (255, 202, 142), CU_L))):
        w = z(zone)                                                 # 4 × 30 : cuivre lisse, sans bague (choix du joueur), reflet sur un pan sur deux
        rows = [1.0 + r.uniform(-0.03, 0.03) for _ in range(w.h)]
        w.fill(lambda i, j: li_grain(r, shade(cols[min(i, 3)], rows[j]), 0.015))
    h = z("hatch")                                                  # 16 × 16 : porte claire, cadre vissé, charnières
    en_metal(h, r, ANTH, 0.04)
    h.rect(1, 1, 14, 14, LI_L)
    h.rect(1, 1, 14, 1, LI_W)
    h.rect(1, 14, 14, 14, LI_D)
    h.rect(14, 1, 14, 14, LI_D)
    h.rect(3, 3, 12, 12, LI)
    h.rect(3, 3, 12, 3, LI_SEAM)
    h.rect(3, 3, 3, 12, LI_SEAM)
    for i in (2, 13):
        for j in (2, 13):
            h.set(i, j, ANTH_D)
    return t


BLOCK_ROLES["refinery"] = lambda: {"forge": rf_forge, "melt": rf_melt, "desk": rf_desk}


# --------------------------------------------------------------------------------------
# Batterie avancée (2 × 2 × 2) : huit grandes cellules dans un châssis lourd, ceinture à jauge horizontale
# --------------------------------------------------------------------------------------
BLOCK_ZONES["advanced_battery"] = {
    ("cell", "can_hi"): (0.0, 0.0, 2.5, 11.5),          # cellule : un pan (sur douze), y 27,5 à 16
    ("cell", "can_lo"): (0.0, 11.5, 2.5, 15.5),         # y 16 à 12
    ("top", "deck"): (0.0, 0.0, 16.0, 8.0),             # fond du puits des bornes
    ("top", "stud"): (0.0, 8.5, 5.0, 13.5),
    ("top", "stud_side"): (6.0, 8.5, 11.0, 10.0),
    ("meter", "glass"): (0.0, 0.0, 16.0, 5.0),          # vitre de jauge couchée : trois segments éteints
    ("meter", "bar"): (0.0, 5.5, 15.5, 9.5),            # segments allumés, de gauche à droite
    ("meter", "bar_side"): (0.0, 10.0, 1.0, 14.0),
    ("meter", "bar_end"): (0.0, 14.5, 15.5, 15.5),
}
AB_SEG = ((0, 8), (11, 19), (22, 30))                               # colonnes des segments dans la barre (31 texels)


def ab_cell(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "advanced_battery", "cell")
    rows = [CHR_L, CHR_D, CU_L] + [CU] * 6 + [CU_D, CHR_L, CHR_DD, ION_L, ION, ION, ION_D, CHR_L, CHR_DD, ANTH_L] + [ANTH] * 4
    en_rangees(z("can_hi"), r, rows)
    en_rangees(z("can_lo"), r, [ANTH] * 4 + [ANTH_D, CHR_L, CHR_D, CHR_DD])
    return t


def ab_top(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "advanced_battery", "top")
    d = z("deck")                                                   # 32 × 16 : bague rouge, hachures, bague noire
    for j in range(d.h):
        for i in range(d.w):
            d.set(i, j, HAZ_Y if ((i + j) // 3) % 2 == 0 else HAZ_K)
    for i0, i1, c, cd in ((0, 12, RED_L, RED_D), (19, 31, ANTH_D, ANTH_DD)):
        d.rect(i0, 0, i1, -1, cd)
        d.rect(i0 + 1, 1, i1 - 1, -2, c)
    s = z("stud")                                                   # 10 × 10 : plot, écrou
    en_metal(s, r, CU)
    en_biseau(s, CU_L, CU_D, 1.0)
    s.rect(3, 3, 6, 6, CU_L)
    s.hline(6, CU_D, 1.0, 3, 6)
    s.vline(6, CU_D, 1.0, 3, 6)
    s.rect(4, 4, 5, 5, (255, 206, 150))
    en_metal(z("stud_side"), r, CU_D)
    return t


def ab_meter(name):
    r = en_rng(name)
    t = Tex(ANTH_D)
    noise_fill(t, r, ANTH_D, ANTH_DD, ANTH, 0.06)
    z = en_zones(t, "advanced_battery", "meter")
    g = z("glass")                                                  # 32 × 10
    g.fill(lambda i, j: li_grain(r, (18, 24, 24), 0.04))
    for a, b in AB_SEG:
        g.rect(a + 1, 1, b + 1, 8, CHA_DD)
        g.hline(1, mix(CHA_DD, CHA_D, 0.35), 1.0, a + 1, b + 1)
    en_barre(z("bar"), r, AB_SEG, vertical=False)
    en_uni(z("bar_side"), CHA_D)
    e = z("bar_end")
    e.fill(lambda i, j: CHA if any(a <= i <= b for a, b in AB_SEG) else (16, 34, 24))
    return t


BLOCK_ROLES["advanced_battery"] = lambda: {"cell": ab_cell, "top": ab_top, "meter": ab_meter}


# --------------------------------------------------------------------------------------
# Réacteurs : lueur d'uranium bleu-vert (teinte des anciens modèles), trèfle de radiation
# --------------------------------------------------------------------------------------
UR_W, UR_L, UR, UR_D, UR_DD = (214, 255, 247), (122, 245, 228), (44, 208, 192), (18, 124, 118), (10, 58, 60)
UR_OFF, UR_OFF_L = (30, 58, 60), (52, 84, 86)


TREFLE = ("..##......##..",
          ".####....####.",
          "######..######",
          "#######.######",
          "######...#####",
          "#####.##.#####",
          ".....####.....",
          ".....####.....",
          "......##......",
          ".....####.....",
          "....######....",
          "....######....",
          "...########...",
          ".....####.....")


def en_trefle(z, r, fond, encre):
    """Trèfle de radiation (14 × 14 texels) au centre de la zone : deux pales en haut, une en bas, moyeu."""
    en_metal(z, r, fond, 0.02)
    lignes = [l.replace("#######.######", "######..######").replace("######...#####", "#####....#####") for l in TREFLE]
    en_motif(z, (z.w - 14) // 2, (z.h - 14) // 2, lignes, {"#": encre})


def en_crayon(z, r, on, grilles=()):
    """Un pan de cœur = un crayon de combustible : gaine sombre aux bords, cœur presque blanc au milieu ; grilles d'espacement en rangées."""
    n = z.w
    for i in range(n):
        d = abs((i + 0.5) / n * 2 - 1)
        c = ramp(((0.0, UR_W), (0.35, UR_L), (0.7, UR), (0.88, UR_D), (1.0, UR_DD)), d) if on else \
            ramp(((0.0, UR_OFF_L), (0.7, UR_OFF), (1.0, (18, 30, 32))), d)
        for j in range(z.h):
            z.set(i, j, li_grain(r, c, 0.02))
    for j in grilles:
        z.hline(j, ANTH_DD if not on else UR_DD)
        z.hline(j + 1, ANTH if not on else UR_D)


def en_grille(z, r, pas=3):
    """Persienne : cadre anthracite, lames claires et fentes noires."""
    en_metal(z, r, ANTH, 0.03)
    en_biseau(z, ANTH_L, ANTH_DD)
    for j in range(2, z.h - 2):
        k = (j - 2) % pas
        z.hline(j, (ANTH_L, ANTH_D, INK)[k * 3 // pas], 1.0, 2, -3)


BLOCK_ZONES["small_reactor"] = {
    ("core", "lit"): (0.0, 0.0, 5.5, 11.5),             # cœur : un crayon par pan, y 25,5 à 14
    ("core", "off"): (5.5, 0.0, 11.0, 11.5),
    ("core", "rod"): (11.5, 0.0, 12.5, 11.5),           # barre de contrôle, de face
    ("core", "rod_side"): (13.0, 0.0, 15.5, 11.5),
    ("gear", "flat"): (0.0, 0.0, 7.0, 7.0),             # dessus et dessous des couronnes (uni)
    ("gear", "ring"): (0.0, 7.5, 7.0, 11.0),            # chant des couronnes : boulons
    ("gear", "grille"): (0.0, 11.0, 10.0, 16.0),
    ("gear", "trefoil"): (8.0, 0.0, 16.0, 8.0),         # moyeu du couvercle
    ("desk", "panel"): (0.0, 0.0, 16.0, 7.0),           # pupitre de façade
    ("desk", "panel_edge"): (0.0, 7.5, 16.0, 9.0),
    ("desk", "button"): (0.0, 10.0, 3.0, 13.0),         # arrêt d'urgence
    ("desk", "button_side"): (4.0, 10.0, 7.0, 11.0),
}


def sr_core(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "small_reactor", "core")
    en_crayon(z("lit"), r, True, (4, 17))
    en_crayon(z("off"), r, False, (4, 17))
    en_metal(z("rod"), r, CHR_L, 0.02)                              # barres : chant clair, flancs brossés
    b = z("rod_side")
    b.fill(lambda i, j: li_grain(r, (CHR_D, CHR, CHR, CHR_L)[min(i, 3)], 0.02))
    return t


def sr_gear(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "small_reactor", "gear")
    en_uni(z("flat"), ANTH_D)
    c = z("ring")                                                   # 14 × 7
    en_rangees(c, r, (CHR_L, CHR_D, ANTH, ANTH, ANTH_D, ANTH_DD, ANTH_DD))
    for i in (3, 10):
        c.rect(i, 2, i, 3, CHR)
    en_grille(z("grille"), r)
    en_trefle(z("trefoil"), r, LI_L, ANTH_D)
    en_biseau(z("trefoil"), WHITE, LI_D, 0.6)
    return t


def sr_desk(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "small_reactor", "desk")
    p = z("panel")                                                  # 32 × 14
    en_metal(p, r, ANTH, 0.03)
    en_biseau(p, ANTH_L, ANTH_DD)
    for i in range(1, 31):                                          # fine bande de danger au bord haut
        for j in (1, 2):
            p.set(i, j, AMBER if ((i + j) // 2) % 2 == 0 else INK)
    p.rect(12, 5, 29, 11, INK)                                      # niveau du cœur : cinq crayons, le plus haut au centre
    p.rect(13, 6, 28, 10, SCREEN_D)
    for k, h in enumerate((2, 4, 5, 4, 2)):
        p.rect(14 + 3 * k, 10 - h + 1, 15 + 3 * k, 10, UR_L if k == 2 else UR)
    p.rect(2, 4, 9, 11, HAZ_K)
    p.rect(2, 4, 9, 4, HAZ_Y)
    p.rect(2, 11, 9, 11, HAZ_Y)
    en_metal(z("panel_edge"), r, ANTH_D)
    b = z("button")                                                 # 6 × 6
    en_metal(b, r, RED, 0.02)
    en_biseau(b, RED_L, RED_D, 1.0)
    b.rect(2, 2, 3, 3, (240, 116, 96))
    en_metal(z("button_side"), r, RED_D)
    return t


BLOCK_ROLES["small_reactor"] = lambda: {"core": sr_core, "gear": sr_gear, "desk": sr_desk}


# --------------------------------------------------------------------------------------
# Kit de survie (1 × 1 × 1) : deux dévidoirs autour d'une colonne à croix rouge et écran
# --------------------------------------------------------------------------------------
BLOCK_ZONES["survival_kit"] = {
    ("reel", "flat"): (0.0, 0.0, 3.5, 12.5),            # joue du dévidoir (uni)
    ("reel", "rim"): (4.0, 0.0, 5.5, 3.5),              # chant de la joue : filet ambre
    ("reel", "hose"): (6.0, 0.0, 8.5, 3.0),             # tuyau enroulé
    ("desk", "sign"): (0.0, 0.0, 5.0, 4.0),             # plaque blanche à croix rouge
    ("desk", "bezel"): (0.0, 4.5, 5.0, 8.5),
    ("desk", "monitor"): (6.0, 0.0, 10.0, 3.0),         # écran : pouls
    ("desk", "keys"): (6.0, 3.5, 10.5, 5.5),
    ("desk", "drawer"): (5.5, 6.0, 10.5, 9.0),
    ("desk", "grille"): (11.0, 0.0, 16.0, 12.0),        # persienne du dos
}


def sk_reel(name):
    r = en_rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = en_zones(t, "survival_kit", "reel")
    en_uni(z("flat"), LI_L)
    c = z("rim")
    c.fill(lambda i, j: li_grain(r, AMBER if i == 1 else LI_L, 0.02))
    h = z("hose")
    h.fill(lambda i, j: li_grain(r, (AMBER_L, AMBER_D)[i % 2] if i % 2 else AMBER, 0.03))
    return t


def sk_desk(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "survival_kit", "desk")
    s = z("sign")                                                   # 10 × 8
    en_metal(s, r, LI_W, 0.015)
    s.rect(4, 1, 5, 6, (206, 40, 38))
    s.rect(2, 3, 7, 4, (206, 40, 38))
    s.hline(-1, LI_D, 0.6)
    b = z("bezel")
    en_metal(b, r, ANTH_D, 0.03)
    en_biseau(b, ANTH_L, ANTH_DD)
    m = z("monitor")                                                # 8 × 6 : pouls
    m.fill(lambda i, j: li_grain(r, mix(SCREEN_D, SCREEN, 0.75), 0.03))
    en_motif(m, 0, 0, ("........", "...#....", "...#....", "##.##.##", "..#.##..", "....#..."), {"#": SCREEN_G})
    k = z("keys")                                                   # 9 × 4
    k.fill(lambda i, j: ANTH_DD if j == 3 or i % 2 == 1 and j == 1 else SCREEN_L if (i + j) % 3 else ION)
    d = z("drawer")                                                 # 10 × 6 : tiroir, poignée
    en_metal(d, r, LI_L, 0.02)
    en_biseau(d, WHITE, LI_SEAM, 0.8)
    d.rect(3, 2, 6, 2, CHR_DD)
    d.rect(3, 3, 6, 3, CHR_W)
    en_grille(z("grille"), r)
    return t


BLOCK_ROLES["survival_kit"] = lambda: {"reel": sk_reel, "desk": sk_desk}


# --------------------------------------------------------------------------------------
# Gros réacteur (3 × 3 × 3) : sphère gris clair posée sur quatre piliers, ceinture lumineuse
# --------------------------------------------------------------------------------------
BLOCK_ZONES["large_reactor"] = {
    ("shell", "belly"): (0.0, 0.0, 8.0, 8.25),          # grande bande de la sphère : un pan sur seize
    ("shell", "dome"): (8.0, 0.0, 14.0, 8.25),          # bande des pôles
    ("shell", "edge"): (14.5, 0.0, 16.0, 8.25),
    ("shell", "flat"): (0.0, 8.5, 4.0, 16.0),           # dessus de la collerette (uni)
    ("shell", "box"): (4.0, 8.5, 16.0, 13.5),           # boîte de jonction des barres de cuivre
    ("belt", "lit"): (0.0, 0.0, 8.5, 5.0),              # ceinture : lueur, un pan
    ("belt", "off"): (0.0, 5.0, 8.5, 10.0),
    ("belt", "lip"): (0.0, 10.0, 9.0, 13.0),            # lèvres boulonnées
    ("belt", "flat"): (0.0, 13.0, 9.0, 16.0),           # chants des lèvres (uni)
    ("desk", "panel"): (0.0, 0.0, 14.0, 6.5),           # pupitre
    ("desk", "trefoil"): (0.0, 7.5, 8.0, 15.5),         # trappe du sommet
}


def lr_shell(name):
    r = en_rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = en_zones(t, "large_reactor", "shell")
    for zone in ("belly", "dome"):
        w = z(zone)
        w.fill(lambda i, j: li_grain(r, LI_L, 0.02))
        w.vline(0, LI_SEAM, 0.75)
        w.vline(1, WHITE, 0.35)
        w.hline(0, LI_SEAM, 0.55)
        if zone == "belly":
            w.screw(w.w // 2, 3)
        for _ in range(3):
            w.blend(r.randrange(2, w.w), r.randrange(1, w.h), LI_D, 0.5)
    en_metal(z("edge"), r, LI_D, 0.02)
    en_uni(z("flat"), ANTH)
    b = z("box")                                                    # 24 × 10
    en_metal(b, r, ANTH, 0.03)
    en_biseau(b, ANTH_L, ANTH_DD)
    en_motif(b, 10, 2, ECLAIR, {"#": AMBER})
    for i, j in ((2, 2), (21, 2), (2, 7), (21, 7)):
        b.set(i, j, CHR_D)
    return t


def lr_belt(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "large_reactor", "belt")
    for zone, on in (("lit", True), ("off", False)):                # 16 × 14 : tubes lumineux verticaux entre deux rails
        w = z(zone)
        for j in range(w.h):
            for i in range(w.w):
                d = abs(((i % 4) + 0.5) / 2 - 1)
                k = abs((j + 0.5) / w.h * 2 - 1)
                if on:
                    c = ramp(((0.0, UR_W), (0.45, UR_L), (0.8, UR), (1.0, UR_D)), max(d * 0.55, k ** 3))
                else:
                    c = ramp(((0.0, UR_OFF_L), (0.6, UR_OFF), (1.0, (18, 30, 32))), max(d * 0.7, k ** 3))
                w.set(i, j, li_grain(r, c, 0.02))
    b = z("lip")                                                    # 18 × 6
    en_rangees(b, r, (CHR_L, CHR_D, ANTH, ANTH, ANTH_D, ANTH_DD))
    for i in (4, 12):
        b.hline(2, CHR, 1.0, i, i + 1)
        b.hline(3, CHR_D, 1.0, i, i + 1)
    en_uni(z("flat"), ANTH_D)
    return t


def lr_desk(name):
    r = en_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = en_zones(t, "large_reactor", "desk")
    p = z("panel")                                                  # 28 × 13 : coupe du réacteur, niveaux, voyants
    en_metal(p, r, ANTH, 0.03)
    en_biseau(p, ANTH_L, ANTH_DD)
    p.rect(2, 2, 13, 10, INK)
    p.rect(3, 3, 12, 9, SCREEN_D)
    for j in range(3, 10):                                          # sphère vue de face, ceinture allumée
        for i in range(4, 12):
            d = math.hypot(i - 7.5, j - 6)
            if d <= 3.6:
                p.set(i, j, UR_L if j == 6 else SCREEN_L if d > 2.5 else SCREEN)
    p.rect(15, 2, 21, 10, INK)
    for k, h in enumerate((4, 6, 5)):
        p.rect(16 + 2 * k, 9 - h + 1, 16 + 2 * k, 9, UR)
        p.set(16 + 2 * k, 9 - h + 1, UR_L)
    for j, c in ((2, LED_G), (5, LED_Y), (8, LED_R)):
        p.rect(24, j, 25, j + 1, c)
    en_trefle(z("trefoil"), r, LI_L, ANTH_D)
    en_biseau(z("trefoil"), WHITE, LI_D, 0.6)
    return t


BLOCK_ROLES["large_reactor"] = lambda: {"shell": lr_shell, "belt": lr_belt, "desk": lr_desk}


# --------------------------------------------------------------------------------------
# Retouches des paliers partiel et endommagé (les textures finies n'y passent jamais)
# --------------------------------------------------------------------------------------
# stage_partial et stage_damaged tirent leurs motifs du nom de la texture, sans connaître les zones. Deux cas à reprendre :
#   « uni »  : disques faits de pans superposés dans un même plan. Un treillis ou une fissure y scintille : la zone reste celle du fini.
#   nombre   : pan répété tout autour du bloc. Une fissure y devient un ornement régulier : suie douce, sans fissure ni éraflure
#              (le nombre est sa force sur les bords du pan).
RETOUCHES = {
    ("refinery", "forge", "_partial"): {"flat": "uni"},
    ("small_reactor", "gear", "_partial"): {"flat": "uni"},
    ("survival_kit", "reel", "_partial"): {"flat": "uni"},
    ("survival_kit", "reel", "_damaged"): {"flat": "uni"},
    ("large_reactor", "shell", "_damaged"): {"flat": "uni", "dome": 0.68},
    ("large_reactor", "belt", "_damaged"): {"flat": "uni", "lip": 0.42, "lit": 0.42, "off": 0.42},
}
SUIE = (40, 28, 22)


def corriger_paliers(bloc, dossier):
    """À appeler après write_set(bloc, …, out_dir=dossier) : reprend les zones de RETOUCHES dans les PNG _partial et _damaged de
    {@code dossier}, à partir du PNG fini. Rejouable sans effet cumulé. Renvoie les noms des fichiers repris."""
    faits = []
    for (b, role, palier), zones in RETOUCHES.items():
        if b != bloc:
            continue
        nom = "%s_%s" % (bloc, role)
        chemin = os.path.join(dossier, nom + palier + ".png")
        fini = Image.open(os.path.join(dossier, nom + ".png")).convert("RGBA")
        img = Image.open(chemin).convert("RGBA")
        for zone, mode in zones.items():
            r = rng_for("retouche/" + zone + palier + "/" + nom, NS)
            z = AtZone(Tex(), role, zone, BLOCK_ZONES[bloc])
            for j in range(z.h):
                bord = abs((j + 0.5) / z.h * 2 - 1)                 # 0 au milieu de la hauteur, 1 aux deux bords
                for i in range(z.w):
                    p = (z.x0 + i, z.y0 + j)
                    c = fini.getpixel(p)
                    if mode != "uni":
                        c = tuple(int(round(v)) for v in mix(c[:3], SUIE, 0.1 + mode * bord ** 2 + r.uniform(-0.07, 0.07))) + (c[3],)
                    img.putpixel(p, c)
        img.save(chemin)
        faits.append(nom + palier)
    return faits


if __name__ == "__main__":                                          # python tools/art_energie.py <bloc> <dossier des textures>
    import sys
    print("paliers repris :", ", ".join(corriger_paliers(sys.argv[1], sys.argv[2])) or "aucun")
