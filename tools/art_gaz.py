#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures de la famille « gaz et énergie » (32 × 32 texels, 2 texels par px) : réservoirs d'oxygène et d'hydrogène, générateur O2/H2,
moteur à hydrogène, panneaux solaires. Les matières communes (se_*) couvrent le reste de ces blocs.

BLOCK_ZONES[bloc] : {(rôle, zone): (u0, v0, u1, v1)} en px de modèle ; BLOCK_ROLES[bloc] : fonction qui renvoie {rôle: peintre(nom)}.
"""
from art_common import *

NS = "block_art"
OXY_D, OXY, OXY_L = (28, 82, 156), (70, 150, 236), (170, 214, 255)          # code O2 (gen_textures)
GH2_D, GH2, GH2_L = (120, 22, 26), (206, 46, 44), (250, 120, 104)           # code H2 : le gaz, pas la flamme (H2_* de art_common)
GOLD_D, GOLD, GOLD_L = (134, 94, 18), (214, 170, 48), (255, 228, 128)
SCREEN_D, SCREEN, SCREEN_L, SCREEN_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)

BLOCK_ZONES = {}
BLOCK_ROLES = {}


def gz_rng(name):
    return rng_for(name, NS)


def gz_zones(t, bloc, role):
    """Fabrique de zones du rôle : z("nom") -> AtZone."""
    return lambda zone: AtZone(t, role, zone, BLOCK_ZONES[bloc])


def gz_metal(z, r, base, amount=0.03):
    z.fill(lambda i, j: li_grain(r, base, amount))


def gz_uni(z, c):
    """Zone unie (disques de cylindre superposés dans un même plan : aucune différence, donc aucun scintillement)."""
    z.fill(lambda i, j: c)


def gz_email(z, r, wear=6):
    """Émail gris clair d'une cuve : marbré doux, uniforme dans le tour (les pans se suivent sans couture), quelques piqûres."""
    rows = [1.0 + r.uniform(-0.012, 0.012) for _ in range(z.h)]
    z.fill(lambda i, j: shade(li_grain(r, LI_L, 0.015), rows[j]))
    for _ in range(wear):
        i, j = r.randrange(z.w), r.randrange(z.h)
        z.blend(i, j, LI_SEAM, r.uniform(0.25, 0.55))


def gz_bande(z, r, j0, j1, light, base, dark):
    """Bande de code peinte sur le tour, rangées j0 à j1 comprises : liseré clair en haut, sombre en bas, écailles rares."""
    for j in range(j0, j1 + 1):
        c = light if j == j0 else dark if j == j1 else base
        for i in range(z.w):
            z.set(i, j, li_grain(r, c, 0.04))
    for i in range(z.w):
        if r.random() < 0.14:
            z.blend(i, r.choice((j0, j1)), LI_L, 0.55)


def gz_soudure(z, r, j):
    """Cordon de soudure en travers : rangée sombre irrégulière, rangée claire dessous."""
    for i in range(z.w):
        z.blend(i, j, LI_SEAM, r.uniform(0.45, 0.7))
        z.blend(i, j + 1, WHITE, 0.3)


def gz_ombre_bas(z, r, n, k=0.25):
    """Crasse au pied d'une virole, sur les n dernières rangées."""
    for q in range(n):
        for i in range(z.w):
            z.blend(i, z.h - 1 - q, GRIME, k * (1 - q / n) * r.uniform(0.5, 1.0))


def gz_cadran(z, r, aiguille=RED, fond=(236, 238, 234)):
    """Manomètre rond dans une zone carrée de 8 × 8 texels : lunette chromée, fond blanc, graduations, aiguille vers le haut à droite."""
    n = z.w
    c = (n - 1) / 2

    def px(i, j):
        d = math.hypot(i - c, j - c)
        if d > c + 0.75:
            return ANTH_D
        if d > c - 0.45:
            return CHR_L if i + j < n - 1 else CHR_D
        return fond
    z.fill(px)
    for i, j in ((1, 4), (3, 1), (6, 4)):
        z.blend(i, j, LI_SEAM, 0.8)
    for i, j in ((3, 4), (4, 3), (5, 2)):
        z.set(i, j, aiguille)
    z.set(3, 4, INK)


def gz_leds(z, r, n=4, allumes=3, fond=ANTH_DD, vif=LED_G, eteint=LED_G_D):
    """Rangée de voyants carrés sur fond sombre : niveau (n cases, allumées d'un bout)."""
    z.fill(lambda i, j: fond)
    pas = z.w / n
    for k in range(n):
        i0 = int(round(k * pas))
        for i in range(i0, int(round((k + 1) * pas)) - 1):
            for j in range(z.h):
                z.set(i, j, (mix(vif, WHITE, 0.25) if j == 0 else vif) if k < allumes else eteint)


# --------------------------------------------------------------------------------------
# Réservoir d'oxygène (1 × 2 × 1)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["oxygen_tank"] = {
    ("shell", "wall"): (0.0, 0.0, 9.0, 14.5),           # virole : trois pans de 3 px côte à côte ; v = 23 - y
    ("shell", "ring_flat"): (9.0, 0.0, 12.5, 12.0),     # dessus et dessous des cerclages (uni)
    ("shell", "ring"): (9.0, 12.5, 12.5, 14.0),         # chant des cerclages
    ("shell", "dome"): (12.5, 0.0, 15.5, 4.0),          # calotte
    ("shell", "dome_edge"): (12.5, 5.0, 13.5, 9.0),
    ("fittings", "wheel_flat"): (0.0, 0.0, 2.0, 5.0),   # volant : jante (uni)
    ("fittings", "spokes"): (5.0, 10.0, 8.0, 13.0),     # volant : quatre rayons, jours, moyeu
    ("fittings", "wheel_edge"): (0.0, 5.5, 5.0, 6.5),
    ("fittings", "dial"): (4.0, 0.0, 8.0, 4.0),         # cadran du manomètre
    ("fittings", "dial_edge"): (4.0, 4.0, 8.0, 5.0),
    ("fittings", "plate"): (8.0, 0.0, 13.0, 7.0),       # platine d'instruments
    ("fittings", "plate_edge"): (8.0, 7.5, 13.0, 9.5),
    ("fittings", "leds"): (12.0, 14.0, 16.0, 14.5),     # niveau : quatre voyants ; chants sombres en dessous
    ("fittings", "leg"): (0.0, 7.0, 4.25, 14.0),        # jambe vue de côté
}


def ox_shell(name):
    r = gz_rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = gz_zones(t, "oxygen_tank", "shell")
    w = z("wall")
    gz_email(w, r, 9)
    gz_bande(w, r, 2, 9, OXY_L, OXY, OXY_D)
    gz_soudure(w, r, 14)
    gz_ombre_bas(w, r, 5)
    gz_uni(z("ring_flat"), CHR)
    li_brushed_rows(z("ring"), r, lambda j: (CHR_W, CHR_L, CHR_D)[j], wide=False)
    d = z("dome")
    gz_email(d, r, 2)
    gz_soudure(d, r, 1)
    gz_metal(z("dome_edge"), r, LI_L, 0.02)
    return t


def ox_fittings(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "oxygen_tank", "fittings")
    gz_uni(z("wheel_flat"), AMBER)
    w = z("spokes")                                                 # 6 × 6 : rayons en croix, un jour dans chaque quart, moyeu chromé
    w.fill(lambda i, j: li_grain(r, AMBER_L if j < 3 else AMBER, 0.03) if i in (2, 3) or j in (2, 3) else INK)
    w.rect(2, 2, 3, 3, CHR)
    w.hline(2, CHR_L, 1.0, 2, 3)
    gz_metal(z("wheel_edge"), r, AMBER)
    z("wheel_edge").hline(-1, AMBER_D)
    gz_cadran(z("dial"), r)
    gz_metal(z("dial_edge"), r, CHR_D)
    p = z("plate")                                                  # 10 × 14 : platine anthracite, liseré, vis
    gz_metal(p, r, ANTH, 0.04)
    p.hline(0, ANTH_L, 0.8)
    p.vline(0, ANTH_L, 0.5)
    p.hline(-1, ANTH_DD, 0.7)
    p.vline(-1, ANTH_DD, 0.6)
    for i, j in ((1, 1), (8, 1), (1, 12), (8, 12)):
        p.set(i, j, CHR)
    gz_metal(z("plate_edge"), r, ANTH_D)
    gz_leds(z("leds"), r)
    t.rect(24, 29, 31, 31, ANTH_DD)
    g = z("leg")                                                    # 9 × 14 : gousset, chant clair, allègement, boulons
    gz_metal(g, r, ANTH, 0.04)
    g.hline(0, ANTH_L, 0.9)
    g.vline(0, ANTH_L, 0.5)
    g.vline(-1, ANTH_L, 0.5)
    g.rect(3, 4, 5, 8, ANTH_DD)
    g.hline(9, ANTH_L, 0.7, 3, 5)
    for i in (2, 6):
        g.set(i, 1, CHR)
        g.set(i, 2, ANTH_DD)
    g.rect(0, 11, -1, 13, ANTH_D)
    for i in (1, 4, 7):
        g.set(i, 12, CHR_D)
    return t


BLOCK_ROLES["oxygen_tank"] = lambda: {"shell": ox_shell, "fittings": ox_fittings}


# --------------------------------------------------------------------------------------
# Réservoir d'hydrogène (1 × 2 × 1)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["hydrogen_tank"] = {
    ("shell", "wall_low"): (0.0, 0.0, 8.0, 12.0),       # virole basse, y 16 à 4 : deux pans de 4 px
    ("shell", "wall_high"): (8.0, 0.0, 16.0, 9.5),      # virole haute, y 25,5 à 16
    ("shell", "dome"): (8.0, 10.0, 12.0, 12.5),
    ("shell", "dome_edge"): (12.0, 10.0, 13.0, 12.5),
    ("shell", "ring"): (0.0, 12.5, 4.0, 14.0),          # chant des frettes
    ("shell", "cap"): (4.0, 12.5, 7.5, 13.5),           # chant du chapeau de dôme
    ("gear", "ring_flat"): (0.0, 0.0, 4.0, 15.0),       # dessus et dessous des frettes, dessous de la virole (uni)
    ("gear", "dome_flat"): (4.0, 0.0, 7.5, 12.5),       # dessus du chapeau (uni)
    ("gear", "plate"): (8.0, 0.0, 15.0, 6.5),           # plaque de danger de la face avant
    ("gear", "plate_edge"): (8.0, 7.0, 15.0, 8.5),
    ("gear", "level"): (15.0, 0.0, 16.0, 4.0),          # niveau : quatre voyants superposés
}


def hy_shell(name):
    r = gz_rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = gz_zones(t, "hydrogen_tank", "shell")
    lo, hi = z("wall_low"), z("wall_high")
    gz_email(lo, r, 8)
    gz_email(hi, r, 7)
    for w, j0, j1 in ((lo, 0, 3), (hi, -4, -1)):                    # ceinture anthracite entre les frettes, à cheval sur le joint
        w.rect(0, j0, -1, j1, ANTH)
        for _ in range(10):
            w.blend(r.randrange(w.w), r.randrange(j0, j1 + 1), ANTH_D, 0.6)
    for i in range(1, lo.w, 4):                                     # boulons de la ceinture
        lo.set(i, 1, CHR_D)
        hi.set(i, -2, CHR_D)
    gz_bande(hi, r, 2, 5, GH2_L, GH2, GH2_D)
    gz_bande(hi, r, 7, 10, GH2_L, GH2, GH2_D)
    gz_ombre_bas(lo, r, 7)
    lo.rect(0, -3, -1, -1, ANTH_D)                                  # jupe anthracite au pied
    lo.hline(-4, CHR_D, 0.8)
    d = z("dome")
    gz_email(d, r, 2)
    gz_metal(z("dome_edge"), r, LI_L, 0.02)
    li_brushed_rows(z("ring"), r, lambda j: (CHR_W, CHR_L, CHR_D)[j], wide=False)
    gz_metal(z("cap"), r, LI_D)
    z("cap").hline(0, LI_W, 0.8)
    return t


def hy_gear(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "hydrogen_tank", "gear")
    gz_uni(z("ring_flat"), CHR)
    gz_uni(z("dome_flat"), LI_L)
    p = z("plate")                                                  # 14 × 13 : losange rouge à flamme, vis
    gz_metal(p, r, ANTH, 0.04)
    p.hline(0, ANTH_L, 0.8)
    p.vline(0, ANTH_L, 0.5)
    p.hline(-1, ANTH_DD, 0.7)
    p.vline(-1, ANTH_DD, 0.6)
    for j in range(13):
        for i in range(12):
            d = abs(i - 5.5) + abs(j - 6)
            if d <= 5:
                p.set(i, j, li_grain(r, (236, 238, 234) if d > 4 else GH2, 0.03))
    for j, row in enumerate(("..#.", ".##.", ".###", "####", "#oo#", ".oo."), 3):       # petite flamme claire, cœur rose, tout autour du rouge
        for i, c in enumerate(row, 4):
            if c != ".":
                p.set(i, j, (250, 240, 226) if c == "#" else GH2_L)
    gz_metal(z("plate_edge"), r, ANTH_D)
    v = z("level")                                                  # 2 × 8
    v.fill(lambda i, j: ANTH_DD if j % 2 else (LED_G if j > 1 else LED_G_D))
    return t


BLOCK_ROLES["hydrogen_tank"] = lambda: {"shell": hy_shell, "gear": hy_gear}


# --------------------------------------------------------------------------------------
# Générateur O2/H2 (1 × 2 × 1)
# --------------------------------------------------------------------------------------
ICE_W, ICE_L, ICE, ICE_D, ICE_DD = (244, 252, 255), (212, 236, 247), (180, 216, 237), (140, 186, 216), (98, 142, 180)
BLOCK_ZONES["oxygen_hydrogen_generator"] = {
    ("hopper", "cone"): (0.0, 0.0, 8.0, 7.0),           # entonnoir : deux pans de 4 px
    ("hopper", "cone_edge"): (8.0, 0.0, 9.0, 7.0),
    ("hopper", "collar"): (0.0, 7.5, 3.5, 9.5),         # collier entre trémie et cuve
    ("hopper", "flat"): (12.5, 0.0, 16.0, 12.0),        # dessus et dessous de la cuve, du collier (uni)
    ("ice", "bed"): (0.0, 0.0, 16.0, 16.0),             # glace concassée : lit de la trémie (uv projetées), faces des blocs
    ("cell", "window"): (0.0, 0.0, 6.0, 6.5),           # hublot d'électrolyse (émission) : électrodes, bulles
    ("cell", "window_edge"): (0.0, 7.0, 6.5, 7.5),
    ("cell", "housing"): (7.0, 0.0, 15.0, 8.5),         # boîtier du hublot
    ("cell", "bottle_o2"): (0.0, 8.0, 2.5, 15.5),       # bouteilles : un pan
    ("cell", "bottle_h2"): (3.0, 8.0, 5.5, 15.5),
    ("cell", "cap_o2"): (7.0, 9.0, 9.5, 14.5),          # dessus des bouteilles (uni)
    ("cell", "cap_h2"): (10.0, 9.0, 12.5, 14.5),
}


def gg_hopper(name):
    r = gz_rng(name)
    t = Tex(LI)
    noise_fill(t, r, LI, LI_D, LI_L, 0.06)
    z = gz_zones(t, "oxygen_hydrogen_generator", "hopper")
    c = z("cone")                                                   # 16 × 14 : tôle claire, liseré boulonné en haut, givre au pied
    gz_email(c, r, 6)
    gz_soudure(c, r, 3)
    for i in range(1, c.w, 4):
        c.set(i, 1, CHR_D)
    gz_ombre_bas(c, r, 4, 0.2)
    gz_metal(z("cone_edge"), r, LI_L, 0.02)
    k = z("collar")
    li_brushed_rows(k, r, lambda j: (ANTH_L, ANTH, ANTH_D, ANTH_DD)[min(j, 3)], wide=False)
    gz_uni(z("flat"), CHR_D)
    return t


def gg_ice(name):
    """Glace concassée : éclats anguleux à facettes (cellules de Voronoï raccordables), arêtes claires, creux bleus."""
    r = gz_rng(name)
    t = Tex(ICE)
    pts = [(r.uniform(0, N), r.uniform(0, N), r.choice((ICE_L, ICE, ICE, ICE_L, ICE_D))) for _ in range(20)]

    def near(x, y):
        out = []
        for px, py, c in pts:
            dx, dy = (x - px + N / 2) % N - N / 2, (y - py + N / 2) % N - N / 2
            out.append((math.hypot(dx, dy), dx + dy, c))
        return sorted(out)[:2]
    for y in range(N):
        for x in range(N):
            (d0, s, c), (d1, _, _) = near(x, y)
            if d1 - d0 < 0.9:
                c = ICE_DD
            elif s < -2.5:
                c = mix(c, ICE_W, 0.6)
            elif s > 3:
                c = mix(c, ICE_D, 0.4)
            t.set(x, y, li_grain(r, c, 0.02))
    return t


def gg_cell(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "oxygen_hydrogen_generator", "cell")
    w = z("window")                                                 # 12 × 13 : eau éclairée, deux électrodes de cuivre, bulles
    w.fill(lambda i, j: li_grain(r, mix((44, 150, 214), (16, 74, 138), j / 12), 0.04))
    w.rect(0, 0, -1, 0, (170, 232, 255))
    for i in (2, 8):                                                # électrodes : deux plaques pendues, sans rien qui les joigne
        w.rect(i, 1, i, 9, CU_L)
        w.rect(i + 1, 1, i + 1, 9, CU_D)
    for i, j in ((1, 10), (4, 8), (5, 6), (4, 4), (6, 3), (5, 2), (1, 6), (0, 3), (7, 10), (6, 8), (10, 7), (11, 5), (10, 3), (10, 11), (3, 11)):
        w.set(i, j, (206, 244, 255))
    gz_metal(z("window_edge"), r, (30, 104, 168), 0.02)
    h = z("housing")                                                # 16 × 17 : boîtier anthracite, vis, voyants
    gz_metal(h, r, ANTH, 0.04)
    h.hline(0, ANTH_L, 0.8)
    h.vline(0, ANTH_L, 0.5)
    h.hline(-1, ANTH_DD, 0.7)
    h.vline(-1, ANTH_DD, 0.6)
    for i, j in ((1, 1), (14, 1), (1, 15), (14, 15)):
        h.set(i, j, CHR)
    for zone, cap, li, ba, da in (("bottle_o2", "cap_o2", OXY_L, OXY, OXY_D), ("bottle_h2", "cap_h2", GH2_L, GH2, GH2_D)):
        b = z(zone)                                                 # 5 × 15 : bouteille peinte, bague blanche, pied sombre
        b.fill(lambda i, j: li_grain(r, ba, 0.04))
        b.hline(0, li, 0.8)
        b.rect(0, 4, -1, 5, LI_L)
        b.hline(6, da, 0.5)
        b.rect(0, -2, -1, -1, da)
        gz_uni(z(cap), mix(ba, li, 0.35))
    return t


BLOCK_ROLES["oxygen_hydrogen_generator"] = lambda: {"hopper": gg_hopper, "ice": gg_ice, "cell": gg_cell}


# --------------------------------------------------------------------------------------
# Moteur à hydrogène (1 × 1 × 2)
# --------------------------------------------------------------------------------------
BLOCK_ZONES["hydrogen_engine"] = {
    ("console", "screen"): (0.0, 0.0, 6.0, 4.5),        # écran (émission) : régime et charge
    ("console", "screen_edge"): (0.0, 5.0, 6.0, 5.5),
    ("console", "bezel"): (0.0, 6.0, 7.0, 11.5),        # lunette de l'écran
    ("console", "dial"): (7.0, 0.0, 10.5, 3.5),         # jauge de pression
    ("console", "desk"): (0.0, 12.0, 11.0, 15.5),       # pupitre incliné : touches, bouton de démarrage
    ("console", "led"): (12.0, 0.0, 13.0, 1.0),
    ("block", "bank"): (0.0, 0.0, 16.0, 4.5),           # flanc d'un rang de cylindres, dans la longueur
    ("block", "bank_end"): (0.0, 5.0, 5.0, 9.5),
    ("block", "cover"): (5.5, 5.0, 11.5, 8.0),          # couvre-culasse : dessus, bouts, flancs
    ("block", "cover_end"): (5.5, 8.5, 11.5, 11.5),
    ("block", "cover_side"): (12.0, 5.0, 15.0, 8.0),
    ("block", "rail"): (0.0, 12.0, 15.0, 13.5),         # rampe d'hydrogène, dans la longueur
    ("cooler", "core"): (0.0, 0.0, 7.0, 12.0),          # faisceau du radiateur vu de dessus
    ("cooler", "pipe_end"): (8.0, 0.0, 9.5, 3.5),       # bout du pot (bras de disque)
    ("cooler", "pipe_cap"): (10.0, 0.0, 11.5, 3.5),
}


def he_console(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "hydrogen_engine", "console")
    s = z("screen")                                                 # 12 × 9 : pression des quatre cylindres, réserve d'hydrogène
    s.fill(lambda i, j: mix(SCREEN_D, SCREEN, 0.22 if (i + j) % 4 == 0 else 0.05))
    for i, h in ((1, 4), (3, 6), (5, 5), (7, 3)):
        s.rect(i, 1, i, 7, mix(SCREEN_D, SCREEN, 0.55))
        s.rect(i, 8 - h, i, 7, SCREEN_L)
        s.set(i, 8 - h, SCREEN_G)
    s.rect(9, 1, 10, 7, mix(SCREEN_D, SCREEN, 0.55))
    s.rect(9, 3, 10, 7, AMBER)
    s.rect(9, 3, 10, 3, AMBER_L)
    gz_metal(z("screen_edge"), r, SCREEN_D, 0.02)
    b = z("bezel")
    gz_metal(b, r, ANTH, 0.04)
    b.hline(0, ANTH_L, 0.8)
    b.vline(0, ANTH_L, 0.4)
    b.hline(-1, ANTH_DD, 0.7)
    b.vline(-1, ANTH_DD, 0.5)
    d = z("dial")
    gz_cadran(d, r)
    k = z("desk")                                                   # 22 × 7 : tôle claire, clavier bleu, bouton rouge sur embase ambre
    gz_metal(k, r, LI_L, 0.03)
    k.hline(0, LI_W, 0.8)
    k.hline(-1, LI_SEAM, 0.8)
    for j in range(1, 6):
        for i in range(2, 12):
            k.set(i, j, ION_D if j in (1, 5) or i in (2, 11) else (ION_L if (i + j) % 2 else ION))
    for i, c in ((14, LED_G), (14, LED_Y)):
        k.set(i, 2 if c == LED_G else 4, c)
    k.rect(16, 1, 20, 5, AMBER)
    k.rect(16, 5, 20, 5, AMBER_D)
    k.rect(17, 2, 19, 4, RED)
    k.rect(17, 2, 18, 2, RED_L)
    z("led").fill(lambda i, j: mix(LED_G, WHITE, 0.45) if i + j == 0 else LED_G)
    return t


def he_block(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "hydrogen_engine", "block")
    b = z("bank")                                                   # 32 × 9 : ailettes de fonte en long, colonnes de goujons
    rows = (ANTH_L, ANTH, ANTH_DD, ANTH_L, ANTH, ANTH_DD, ANTH_L, ANTH, ANTH_D)
    b.fill(lambda i, j: li_grain(r, rows[j], 0.04))
    e = z("bank_end")
    e.fill(lambda i, j: li_grain(r, rows[j], 0.04))
    e.rect(3, 2, 6, 5, CHR_D)
    e.rect(4, 3, 5, 4, ANTH_DD)
    for zone in ("cover", "cover_end", "cover_side"):
        c = z(zone)
        gz_metal(c, r, LI_L if zone == "cover" else LI, 0.03)
        c.hline(0, LI_W, 0.7)
        c.hline(-1, LI_SEAM, 0.75)
        c.vline(-1, LI_D, 0.5)
    c = z("cover")                                                  # 12 × 6 : bougie chromée, deux vis
    c.rect(4, 1, 7, 4, LI_SEAM)
    c.rect(5, 2, 6, 3, ANTH_D)
    for i in (1, 10):
        c.set(i, 2, CHR_DD)
        c.set(i, 3, CHR)
    z("cover_end").rect(3, 2, 8, 3, LI_D)
    p = z("rail")                                                   # 30 × 3 : tube rouge, colliers clairs
    p.fill(lambda i, j: li_grain(r, (GH2_L, GH2, GH2_D)[j], 0.04))
    for i in range(5, 30, 8):
        p.vline(i, LI_L)
        p.vline(i + 1, LI_D)
    return t


def he_cooler(name):
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "hydrogen_engine", "cooler")
    c = z("core")                                                   # 14 × 24 : ailettes d'aluminium en travers, deux tirants
    c.fill(lambda i, j: li_grain(r, (AL_L, AL_DD, ANTH_D)[j % 3], 0.04))
    for i in (0, c.w - 1):
        c.vline(i, AL_D)
    for i in (4, 9):
        c.vline(i, AL_DD, 0.5)
    z("pipe_end").fill(lambda i, j: CU_L if j in (0, 6) else INK)
    gz_uni(z("pipe_cap"), CU_D)
    return t


BLOCK_ROLES["hydrogen_engine"] = lambda: {"console": he_console, "block": he_block, "cooler": he_cooler}


# --------------------------------------------------------------------------------------
# Panneaux solaires (4 × 2 × 1) : cellules en tuile raccordable (uv projetées), carrés de 4 px décalés de 2 px : une cellule est à cheval
# sur chaque joint de case, aucun trait n'y tombe.
# --------------------------------------------------------------------------------------
SOLAR_D, SOLAR, SOLAR_L, SOLAR_LINE = (14, 20, 54), (30, 44, 104), (78, 108, 186), (132, 152, 196)
SOLAR_ADV_D, SOLAR_ADV, SOLAR_ADV_L, SOLAR_ADV_LINE = (26, 12, 56), (58, 30, 120), (126, 90, 214), (158, 142, 204)

BLOCK_ZONES["solar_panel"] = {
    ("cells", "tile"): (0.0, 0.0, 16.0, 16.0),          # cellules (uv projetées)
    ("rear", "mullion"): (15.0, 0.0, 16.0, 14.0),       # couvre-joint entre deux modules (une demi-hauteur)
    ("rear", "box"): (0.0, 0.0, 8.0, 5.0),              # boîte de jonction
    ("rear", "box_edge"): (0.0, 5.5, 8.0, 8.5),
}
BLOCK_ZONES["advanced_solar_panel"] = {
    ("cells", "tile"): (0.0, 0.0, 16.0, 16.0),
    ("rear", "mullion"): (15.0, 0.0, 16.0, 14.0),
    ("rear", "sink"): (0.0, 0.0, 9.0, 11.0),            # moitié du dissipateur : ailettes et caloducs de cuivre
    ("rear", "sink_edge"): (0.0, 11.5, 11.0, 15.5),
}


def so_cells(name, dark, base, light, line_v, line_h, bus, bijou):
    """Tuile de 4 × 4 cellules de 8 texels : fond marbré, teinte propre à chaque cellule, deux fils collecteurs discrets, coins
    coupés ; line_v, line_h : traits entre cellules ; bijou : point de croisement."""
    r = gz_rng(name)
    t = Tex(base)
    noise_fill(t, r, base, dark, light, 0.05)
    tone = [[r.uniform(-0.16, 0.16) for _ in range(4)] for _ in range(4)]
    for y in range(N):
        for x in range(N):
            cx, cy = (x - 4) % N, (y - 4) % N
            i, j = cx % 8, cy % 8
            k = tone[cy // 8][cx // 8]
            c = t.get(x, y)
            c = mix(c, light, k) if k > 0 else mix(c, dark, -k * 1.6)
            if i == 0 or j == 0:
                c = bijou if i == j else line_v if i == 0 else line_h
            elif i in (3, 5):
                c = mix(c, bus, 0.2)
            if (i, j) in ((1, 1), (7, 1), (1, 7), (7, 7)):          # coins coupés des cellules
                c = mix(dark, line_h, 0.65)
            t.set(x, y, c)
    return t


def so_mullion(z, r, light, dark):
    """Couvre-joint de 1 px : arête claire, arête sombre, une vis tous les 4 px."""
    z.fill(lambda i, j: li_grain(r, light if i == 0 else dark, 0.03))
    for j in range(3, z.h, 8):
        z.set(0, j, shade(light, 0.7))
        z.set(1, j, shade(dark, 0.6))


def so_rear(name):
    """Dos du panneau de base : boîte de jonction (deux bornes de cuivre, voyant) ; couvre-joint chromé."""
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "solar_panel", "rear")
    b = z("box")                                                    # 16 × 10
    gz_metal(b, r, ANTH, 0.04)
    b.hline(0, ANTH_L, 0.9)
    b.vline(0, ANTH_L, 0.6)
    b.hline(-1, ANTH_DD, 0.8)
    b.vline(-1, ANTH_DD, 0.7)
    for i in (2, 8):
        b.rect(i, 2, i + 3, 7, ANTH_DD)
        b.rect(i + 1, 2, i + 2, 7, CU)
        b.rect(i + 1, 3, i + 2, 4, CU_L)
    b.set(13, 2, LED_G)
    b.rect(13, 4, 13, 7, ANTH_D)
    gz_metal(z("box_edge"), r, ANTH_D)
    so_mullion(z("mullion"), r, CHR_L, CHR_D)
    return t


def sa_rear(name):
    """Dos du panneau avancé : dissipateur à ailettes verticales traversé de trois caloducs de cuivre ; couvre-joint doré."""
    r = gz_rng(name)
    t = Tex(ANTH)
    noise_fill(t, r, ANTH, ANTH_D, ANTH_L, 0.06)
    z = gz_zones(t, "advanced_solar_panel", "rear")
    k = z("sink")                                                   # 18 × 22 ; ailettes au pas de 3 texels, raccordées au milieu
    k.fill(lambda i, j: li_grain(r, (AL_L, AL_D, ANTH_DD)[i % 3], 0.04))
    for j in (4, 10, 16):
        k.hline(j, CU_L)
        k.hline(j + 1, CU_D)
    k.hline(0, AL_L)
    k.hline(-1, AL_DD)
    e = z("sink_edge")                                              # 22 × 8
    e.fill(lambda i, j: li_grain(r, (AL, AL_DD)[(i // 2) % 2] if j < e.h - 2 else ANTH_D, 0.04))
    so_mullion(z("mullion"), r, GOLD_L, GOLD_D)
    return t


BLOCK_ROLES["solar_panel"] = lambda: {
    "cells": lambda n: so_cells(n, SOLAR_D, SOLAR, SOLAR_L, mix(SOLAR_D, SOLAR_LINE, 0.72), mix(SOLAR_D, SOLAR_LINE, 0.72),
                                (150, 168, 206), (170, 186, 214)),
    "rear": so_rear}
BLOCK_ROLES["advanced_solar_panel"] = lambda: {
    "cells": lambda n: so_cells(n, SOLAR_ADV_D, SOLAR_ADV, SOLAR_ADV_L, mix(SOLAR_ADV_D, GOLD, 0.8), mix(SOLAR_ADV_D, SOLAR_ADV_LINE, 0.55),
                                SOLAR_ADV_LINE, GOLD_L),
    "rear": sa_rear}
