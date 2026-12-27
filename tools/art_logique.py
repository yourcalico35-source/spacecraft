#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures 32 × 32 des blocs de logique et de commande (refonte en relief) : bloc programmable, minuterie, capteur, contrôleur
d'événements, panneau de boutons, projecteur. Chaque bloc a un ou deux rôles propres (écrans, cadrans, pièces peintes) ; le reste
vient des matières communes se_*. Zones en px de modèle, à la taille des faces (voir build/atelier/LISEZMOI.md).

Dépend.  : tools/art_common.py (palettes, Tex, AtZone).
"""
from art_common import *   # noqa: F401,F403

NS = "block_art"
BLOCK_ZONES = {}
BLOCK_ROLES = {}

# Écrans : bleu nuit, mêmes teintes que l'assembleur et la commande à distance.
SCR_D, SCR, SCR_L, SCR_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)
SCR_OFF, SCR_OFF_L = (17, 24, 32), (30, 41, 52)          # écran éteint : verre sombre, dessin fantôme


def rng(name):
    return rng_for(name, NS)


def zone(t, bloc, role, nom):
    return AtZone(t, role, nom, BLOCK_ZONES[bloc])


def fond(name, base=ANTH, dark=ANTH_D, light=ANTH_L):
    """Texture neuve : marbré anthracite (ou clair), que les zones recouvrent."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, base, dark, light, 0.06)
    return t, r


def uni(z, r, c, k=0.03):
    z.fill(lambda i, j: li_grain(r, c, k))


def vis(z, i, j):
    """Vis de 1 px (2 × 2 texels), éclairée en haut à gauche."""
    for (a, b), c in (((0, 0), CHR_L), ((1, 0), CHR), ((0, 1), CHR), ((1, 1), CHR_D)):
        z.set(i + a, j + b, c)


def eclats(z, r, p=0.12, k=0.5):
    """Éclats de peinture sur le pourtour."""
    for i in range(z.w):
        for j in range(z.h):
            if (i in (0, z.w - 1) or j in (0, z.h - 1)) and r.random() < p:
                z.blend(i, j, CHR_L, k)


def biseau(z, clair, sombre, k=0.7):
    """Arête claire en haut et à gauche, sombre en bas et à droite."""
    z.hline(0, clair, k)
    z.vline(0, clair, k * 0.7)
    z.hline(-1, sombre, k)
    z.vline(-1, sombre, k * 0.7)


def voyant(t, bloc, role, nom, c, c_d):
    """Voyant de 1 px allumé (zone nom) et ses chants (zone nom + « _side », si elle existe)."""
    z = zone(t, bloc, role, nom)
    z.fill(lambda i, j: mix(c, WHITE, 0.45) if (i, j) == (0, 0) else (c if i + j < 2 else shade(c, 0.85)))
    if (role, nom + "_side") in BLOCK_ZONES[bloc]:
        zone(t, bloc, role, nom + "_side").fill(lambda i, j: c_d)


# --------------------------------------------------------------------------------------
# Bloc programmable : armoire informatique à grand écran incliné, clavier en saillie, lames de serveur sur les flancs.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["programmable_block"] = {
    ("code", "on"): (0.0, 0.0, 12.0, 7.0),              # écran allumé 12 × 7 (émission 10) : lignes de programme indentées
    ("code", "off"): (0.0, 7.5, 12.0, 14.5),            # écran éteint, dessin fantôme
    ("code", "side"): (0.0, 15.0, 12.0, 15.5),          # chants de l'écran
    ("code", "side_v"): (12.5, 0.0, 13.0, 7.0),
    ("rack", "blade_a"): (0.0, 0.0, 7.0, 2.5),          # lames de serveur 7 × 2,5 (grille et voyants ; disques)
    ("rack", "blade_b"): (0.0, 3.0, 7.0, 5.5),
    ("rack", "blade_edge"): (0.0, 6.0, 7.0, 6.75),      # chants des lames
    ("rack", "blade_end"): (7.5, 0.0, 8.25, 2.5),
    ("rack", "keys"): (0.0, 8.0, 10.0, 11.0),           # clavier 10 × 3
    ("rack", "keys_edge"): (0.0, 11.5, 10.0, 12.25),
    ("rack", "keys_end"): (10.5, 11.5, 13.5, 12.25),
    ("rack", "led"): (9.0, 0.0, 10.0, 1.0),             # voyant maître
    ("rack", "led_off"): (11.0, 0.0, 12.0, 1.0),
    ("rack", "led_side"): (9.0, 1.5, 10.0, 2.0),
    ("rack", "bar_on"): (14.0, 0.0, 14.75, 12.0),       # colonne de voyants d'activité 0,75 × 12 (émission 12)
    ("rack", "bar_off"): (15.0, 0.0, 15.75, 12.0),
    ("rack", "drawer"): (0.0, 13.0, 6.0, 16.0),         # tiroir de maintenance 6 × 3 du pupitre
    ("rack", "drawer_edge"): (7.0, 13.0, 13.0, 13.5),
}


def pb_code(name):
    """Écran : lignes de programme (traits de longueurs et de retraits variés, jamais des lettres), marge numérotée, curseur."""
    t, r = fond(name)
    lignes = ((0, ((0, 5, AMBER_L), (6, 13, SCR_L))), (1, ((2, 7, SCR_L), (8, 10, SCR_G))), (2, ((4, 12, SCR_L), (13, 16, AMBER))),
              (3, ((4, 6, SCR_G), (7, 14, SCR_L))), (4, ((2, 4, AMBER_L),)), (5, ((0, 3, AMBER_L), (4, 5, WHITE))))
    for nom, allume in (("on", True), ("off", False)):
        z = zone(t, "programmable_block", "code", nom)          # 24 × 14
        if allume:
            z.fill(lambda i, j: mix(SCR_D, SCR, 0.22 if j % 2 else 0.08))
        else:
            z.fill(lambda i, j: mix(SCR_OFF, SCR_OFF_L, 0.5 if 0 <= i + j - 14 < 5 else 0.0))        # reflet en biais
        z.rect(0, 0, 1, z.h - 1, SCR if allume else SCR_OFF_L, 0.75 if allume else 0.5)              # marge
        for n, traits in lignes:
            j = 1 + 2 * n
            if allume:
                z.set(1, j, SCR_L)
            for a, b, c in traits:
                for i in range(a, b):
                    z.blend(4 + i, j, c if allume else SCR_OFF_L, 1.0 if allume else 0.7)
        if allume:
            z.rect(21, 1, 22, 12, SCR, 0.8)                     # ascenseur
            z.rect(21, 3, 22, 6, SCR_L)
    for nom in ("side", "side_v"):
        uni(zone(t, "programmable_block", "code", nom), r, ANTH_DD)
    return t


def pb_rack(name):
    """Lames de serveur, clavier, voyants."""
    t, r = fond(name)
    a = zone(t, "programmable_block", "rack", "blade_a")        # 14 × 5
    uni(a, r, LI_D)
    biseau(a, LI_L, LI_SEAM)
    a.rect(1, 1, 7, 3, ANTH_DD)
    for i in range(1, 8, 2):
        a.vline(i, ANTH_L, 0.8, 1, 3)
    b = zone(t, "programmable_block", "rack", "blade_b")
    uni(b, r, LI_D)
    biseau(b, LI_L, LI_SEAM)
    for i in (1, 5):
        b.rect(i, 1, i + 2, 3, ANTH_D)
        b.hline(1, ANTH_L, 0.7, i, i + 2)
        b.set(i + 2, 3, ION_D)
    b.rect(10, 1, 12, 1, ANTH_D)
    b.rect(10, 3, 12, 3, CHR_W)
    for nom in ("blade_edge", "blade_end"):
        uni(zone(t, "programmable_block", "rack", nom), r, LI_SEAM)
    k = zone(t, "programmable_block", "rack", "keys")           # 20 × 6 : v = 0 vers l'écran
    k.fill(lambda i, j: ANTH_DD)
    for j in (1, 3):
        for i in range(1, 19, 2):
            k.set(i, j, CHR_L if (i + j) % 6 else SCR_L)
            k.set(i, j + 1, CHR_D)
    k.set(1, 1, AMBER)
    k.rect(5, 3, 11, 3, CHR_L)
    k.hline(5, ANTH, 1.0)
    for nom in ("keys_edge", "keys_end"):
        z = zone(t, "programmable_block", "rack", nom)
        z.fill(lambda i, j: ANTH_L if j == 0 else ANTH_D)
    voyant(t, "programmable_block", "rack", "led", LED_G, LED_G_D)
    uni(zone(t, "programmable_block", "rack", "led_off"), r, LED_G_D)
    for nom, on in (("bar_on", True), ("bar_off", False)):
        z = zone(t, "programmable_block", "rack", nom)          # 2 × 23 : un voyant allumé sur trois est ambre
        z.fill(lambda i, j: ANTH_DD if j % 3 == 2 else ((LED_Y if j // 3 % 3 == 1 else LED_G) if on else
               (LED_Y_D if j // 3 % 3 == 1 else LED_G_D)))
    d = zone(t, "programmable_block", "rack", "drawer")         # 12 × 6
    uni(d, r, LI)
    biseau(d, LI_W, LI_SEAM)
    d.rect(3, 2, 8, 2, ANTH_DD)
    d.rect(3, 3, 8, 3, CHR_L)
    vis(d, 1, 3)
    d.set(10, 2, AMBER)
    uni(zone(t, "programmable_block", "rack", "drawer_edge"), r, LI_SEAM)
    return t


BLOCK_ROLES["programmable_block"] = lambda: {"code": pb_code, "rack": pb_rack}


# --------------------------------------------------------------------------------------
# Minuterie : gros chronomètre rond posé dans un berceau, cadran creux à aiguille ambre, remontoir et poussoir.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["timer_block"] = {
    ("dial", "on"): (0.0, 0.0, 9.5, 9.5),               # cadran allumé 9,5 × 9,5 (émission 12) : temps écoulé en vert
    ("dial", "flat"): (10.0, 0.0, 14.0, 13.5),          # disque arrière : couleur unie (pans superposés, aucun scintillement)
    ("dial", "hatch"): (0.0, 10.0, 6.0, 15.0),          # trappe de pile au dos 6 × 5
    ("dial", "hatch_edge"): (6.5, 10.0, 7.0, 16.0),
    ("dial", "hand"): (7.5, 10.0, 8.5, 15.5),           # aiguille 1 × 5,5
    ("dial", "hand_edge"): (9.0, 10.0, 9.75, 15.5),
    ("bezel", "off"): (0.0, 0.0, 9.5, 9.5),             # cadran éteint
    ("bezel", "face"): (10.0, 0.0, 13.5, 2.0),          # lunette, face avant d'un des 12 segments (trait d'heure)
    ("bezel", "out"): (10.0, 2.5, 13.5, 5.0),           # lunette, tranche crantée
    ("bezel", "in"): (10.0, 5.5, 13.5, 8.0),            # lunette, bord intérieur (bas : avant)
    ("bezel", "crown"): (0.0, 10.0, 4.0, 12.5),         # remontoir cranté 4 × 2,5
    ("bezel", "crown_top"): (5.0, 10.0, 9.0, 14.0),
    ("bezel", "push"): (10.0, 10.0, 13.0, 12.5),        # poussoir ambre 3 × 2,5
    ("bezel", "push_top"): (10.0, 13.0, 13.0, 16.0),
}
TB_AVANCE = 240.0            # temps écoulé (degrés, dans le sens de l'aiguille) : même angle que l'aiguille en marche


def tb_cadran(z, r, on):
    """Verre sombre, douze graduations (quatre longues), secteur écoulé en vert et reste en bleu quand la minuterie tourne."""
    c = z.w / 2.0

    def px(i, j):
        x, y = i + 0.5 - c, j + 0.5 - c
        d, a = math.hypot(x, y), math.degrees(math.atan2(x, -y)) % 360
        ecart = abs((a + 15) % 30 - 15)
        trait = d * math.sin(math.radians(ecart)) < 0.55
        if 6.9 < d < 8.6 and trait:
            return WHITE if on else CHR_D
        if on:
            if 4.4 < d < 6.6:
                return LED_G if a < TB_AVANCE else SCR
            return mix(SCR_D, SCR, 0.4 if d < 4.4 else 0.1)
        if 4.4 < d < 6.6:
            return SCR_OFF_L
        return mix(SCR_OFF, SCR_OFF_L, 0.25 if -2 < x + y < 1 else 0.0)
    z.fill(px)


def tb_dial(name):
    t, r = fond(name)
    b = "timer_block"
    tb_cadran(zone(t, b, "dial", "on"), r, True)
    zone(t, b, "dial", "flat").fill(lambda i, j: LI)
    h = zone(t, b, "dial", "hatch")                     # 12 × 10
    uni(h, r, ANTH, 0.04)
    biseau(h, ANTH_L, ANTH_DD)
    for i, j in ((1, 1), (9, 1), (1, 7), (9, 7)):
        vis(h, i, j)
    h.rect(4, 3, 7, 6, ANTH_DD)
    h.rect(4, 4, 7, 4, CU)
    h.rect(4, 5, 7, 5, CU_D)
    uni(zone(t, b, "dial", "hatch_edge"), r, ANTH_D)
    a = zone(t, b, "dial", "hand")
    a.fill(lambda i, j: AMBER_L if i == 0 else AMBER)
    a.rect(0, -3, 1, -1, AMBER_D)
    zone(t, b, "dial", "hand_edge").fill(lambda i, j: AMBER_D)
    return t


def tb_bezel(name):
    t, r = fond(name)
    b = "timer_block"
    tb_cadran(zone(t, b, "bezel", "off"), r, False)
    f = zone(t, b, "bezel", "face")                     # 7 × 4 ; coins unis : ils se recouvrent d'un segment à l'autre
    f.fill(lambda i, j: ANTH_L if j == 0 else ANTH)
    f.rect(3, 1, 3, 2, LI_W)
    o = zone(t, b, "bezel", "out")
    o.fill(lambda i, j: li_grain(r, ANTH_L if j == 0 else (ANTH if i % 2 else ANTH_DD), 0.03))
    zone(t, b, "bezel", "in").fill(lambda i, j: ANTH_DD if j < 4 else ANTH_L)
    k = zone(t, b, "bezel", "crown")
    k.fill(lambda i, j: CHR_W if j == 0 else (CHR_L if i % 2 == 0 else CHR_D))
    k.hline(-1, CHR_DD, 0.8)
    kt = zone(t, b, "bezel", "crown_top")
    uni(kt, r, CHR_L)
    biseau(kt, CHR_W, CHR_D)
    kt.rect(3, 3, 4, 4, CHR_DD)
    p = zone(t, b, "bezel", "push")
    p.fill(lambda i, j: li_grain(r, (AMBER_L, AMBER, AMBER, ANTH, ANTH_D)[min(j, 4)], 0.03))
    pt = zone(t, b, "bezel", "push_top")
    uni(pt, r, AMBER)
    biseau(pt, AMBER_L, AMBER_D)
    return t


BLOCK_ROLES["timer_block"] = lambda: {"dial": tb_dial, "bezel": tb_bezel}


# --------------------------------------------------------------------------------------
# Capteur : œil en dôme sur platine ronde, collerette de détection ambre, trois griffes d'antenne tournées vers l'avant.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["sensor"] = {
    ("eye", "lens_on"): (0.0, 0.0, 4.0, 4.0),           # lentille 4 × 4 (émission 14)
    ("eye", "lens_off"): (4.5, 0.0, 8.5, 4.0),
    ("eye", "lens_side"): (0.0, 4.5, 4.0, 5.5),
    ("eye", "ring_on"): (0.0, 6.0, 5.0, 8.0),           # collerette, pan 5 × 2 (haut : contre la platine)
    ("eye", "ring_off"): (0.0, 8.5, 5.0, 10.5),
    ("eye", "ring_on_flat"): (9.0, 0.0, 14.0, 12.0),    # avant de la collerette : couleurs unies (pans superposés)
    ("eye", "dome"): (0.0, 11.0, 4.0, 15.0),            # dôme, pan 4 × 4
    ("eye", "claw"): (4.5, 11.0, 6.5, 16.0),            # griffe 2 × 5 (pointe ambre en bas)
    ("eye", "claw_side"): (7.0, 11.0, 8.5, 16.0),
    ("eye", "claw_tip"): (5.5, 4.5, 7.5, 6.0),
    ("disc", "ring_off_flat"): (0.0, 0.0, 5.0, 12.0),
    ("disc", "plate_flat"): (5.5, 0.0, 11.5, 15.0),     # platine, avant et dos unis
    ("disc", "dome_flat"): (12.0, 0.0, 16.0, 9.5),
    ("disc", "nose_flat"): (12.0, 10.0, 16.0, 16.0),    # avant de la bague : noir autour de la lentille
    ("disc", "jack"): (0.0, 12.5, 5.0, 16.0),           # connecteur au dos 5 × 3,5
}


def se_lentille(z, r, on):
    c = z.w / 2.0

    def px(i, j):
        x, y = i + 0.5 - c, j + 0.5 - c
        d = math.hypot(x, y)
        if d > 4.3:
            return ANTH_DD
        if on:
            return ramp(((0.6, WHITE), (1.8, AMBER_L), (3.2, AMBER), (4.2, AMBER_D)), d)
        return ramp(((0.6, ANTH_DD), (1.8, (62, 38, 14)), (3.4, (96, 58, 18)), (4.2, ANTH_DD)), d)
    z.fill(px)
    z.set(2, 2, WHITE if on else CHR_L)


def se_eye(name):
    t, r = fond(name)
    b = "sensor"
    se_lentille(zone(t, b, "eye", "lens_on"), r, True)
    se_lentille(zone(t, b, "eye", "lens_off"), r, False)
    zone(t, b, "eye", "lens_side").fill(lambda i, j: CHR_D if j else CHR)
    zone(t, b, "eye", "ring_on").fill(lambda i, j: mix(AMBER_L, WHITE, 0.25) if j in (1, 2) else AMBER)
    zone(t, b, "eye", "ring_off").fill(lambda i, j: AMBER_D if j in (1, 2) else shade(AMBER_D, 0.7))
    zone(t, b, "eye", "ring_on_flat").fill(lambda i, j: AMBER_L)
    d = zone(t, b, "eye", "dome")
    uni(d, r, ANTH, 0.05)
    d.hline(0, ANTH_L, 0.7)
    d.hline(-1, ANTH_L, 0.7)
    d.hline(3, ANTH_DD, 0.8)
    for nom in ("claw", "claw_side"):
        c = zone(t, b, "eye", nom)
        c.fill(lambda i, j, c=c: AMBER if j >= c.h - 3 else (ANTH_DD if j == c.h - 4 else (CHR_W if i == 0 else (CHR_L if i < c.w - 1 else CHR_D))))
    p = zone(t, b, "eye", "claw_tip")
    uni(p, r, AMBER)
    biseau(p, AMBER_L, AMBER_D)
    return t


def se_disc(name):
    t, r = fond(name)
    b = "sensor"
    zone(t, b, "disc", "ring_off_flat").fill(lambda i, j: shade(AMBER_D, 0.8))
    zone(t, b, "disc", "plate_flat").fill(lambda i, j: LI)
    zone(t, b, "disc", "dome_flat").fill(lambda i, j: mix(ANTH, ANTH_L, 0.4))
    zone(t, b, "disc", "nose_flat").fill(lambda i, j: ANTH_DD)
    k = zone(t, b, "disc", "jack")                      # 10 × 7
    uni(k, r, ANTH, 0.04)
    biseau(k, ANTH_L, ANTH_DD)
    k.rect(3, 1, 6, 5, ANTH_DD)
    k.rect(4, 2, 5, 2, CU_L)
    k.rect(4, 4, 5, 4, CU)
    for i, j in ((1, 1), (7, 1), (1, 4), (7, 4)):
        vis(k, i, j)
    return t


BLOCK_ROLES["sensor"] = lambda: {"eye": se_eye, "disc": se_disc}


# --------------------------------------------------------------------------------------
# Contrôleur d'événements : levier d'aiguillage sous un arc gradué, entre un feu rouge (repos) et un feu vert (actif) ; relais à bobine.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["event_controller"] = {
    ("signal", "track_off"): (0.0, 0.0, 9.0, 3.5),      # schéma d'aiguillage 9 × 3,5 (émission 10), voie rouge
    ("signal", "track_on"): (0.0, 4.0, 9.0, 7.5),       # voie verte
    ("signal", "track_edge"): (0.0, 8.0, 9.0, 8.5),
    ("signal", "red_on"): (10.0, 0.0, 13.0, 2.5),       # feux 3 × 2,5 et leurs dessus 3 × 3
    ("signal", "red_off"): (13.0, 0.0, 16.0, 2.5),
    ("signal", "green_on"): (10.0, 3.0, 13.0, 5.5),
    ("signal", "green_off"): (13.0, 3.0, 16.0, 5.5),
    ("signal", "red_on_cap"): (10.0, 6.0, 13.0, 9.0),
    ("signal", "red_off_cap"): (13.0, 6.0, 16.0, 9.0),
    ("signal", "green_on_cap"): (10.0, 10.0, 13.0, 13.0),
    ("signal", "green_off_cap"): (13.0, 10.0, 16.0, 13.0),
    ("signal", "grip"): (0.0, 10.0, 3.0, 13.0),         # poignée ambre 3 × 3
    ("signal", "boss"): (4.0, 10.0, 8.0, 13.0),         # chape du levier 4 × 3
    ("quadrant", "face"): (0.0, 0.0, 4.25, 2.0),        # arc, face d'un segment (trait de graduation)
    ("quadrant", "out"): (0.0, 3.0, 4.25, 5.5),         # arc, tranche extérieure
    ("quadrant", "in"): (0.0, 6.0, 4.25, 8.5),          # arc, tranche intérieure
    ("quadrant", "coil"): (5.0, 0.0, 12.0, 3.0),        # bobine de cuivre 7 × 3
    ("quadrant", "cheek"): (5.0, 4.0, 8.0, 7.5),        # joues de la bobine
    ("quadrant", "cheek_edge"): (9.0, 4.0, 10.0, 7.5),
    ("quadrant", "rear"): (0.0, 9.0, 10.0, 12.0),       # bornier au dos 10 × 3
}


def ec_voie(z, r, actif):
    """Schéma : une voie arrive du bas et part à gauche (rouge) ou à droite (verte) ; la voie choisie brille, l'autre reste sombre."""
    z.fill(lambda i, j: mix(SCR_D, SCR, 0.12 if (i + j) % 2 else 0.04))
    gauche, droite = (SCR, LED_G) if actif else (LED_R, SCR)
    z.rect(8, 4, 9, 6, SCR_G)                           # tronc
    z.rect(4, 2, 7, 3, gauche)
    z.rect(10, 2, 13, 3, droite)
    z.rect(8, 2, 9, 3, WHITE)                           # aiguille
    for k, (c, s) in enumerate(((gauche, -1), (droite, 1))):
        x = 4 if s < 0 else 13                          # pointe de flèche
        for q in range(3):
            z.rect(x + s * q, q, x + s * q, 5 - q, c)


def ec_signal(name):
    t, r = fond(name)
    b = "event_controller"
    ec_voie(zone(t, b, "signal", "track_off"), r, False)
    ec_voie(zone(t, b, "signal", "track_on"), r, True)
    uni(zone(t, b, "signal", "track_edge"), r, ANTH_DD)
    for nom, on, off in (("red", (LED_R, mix(LED_R, WHITE, 0.55)), (RED_D, RED)), ("green", (LED_G, mix(LED_G, WHITE, 0.6)), (LED_G_D, shade(LED_G, 0.5)))):
        for etat, (c, cl) in (("on", on), ("off", off)):
            z = zone(t, b, "signal", nom + "_" + etat)          # 6 × 5 : cloche nervurée, embase chromée
            z.fill(lambda i, j, c=c, cl=cl: (CHR_D if i % 5 else CHR) if j == 4 else (cl if j == 0 or i == 1 else (shade(c, 0.85) if i % 2 == 0 else c)))
            k = zone(t, b, "signal", nom + "_" + etat + "_cap")
            k.fill(lambda i, j, c=c, cl=cl: cl if 1 < i < 4 and 1 < j < 4 else (c if 0 < i < 5 and 0 < j < 5 else shade(c, 0.85)))
    g = zone(t, b, "signal", "grip")
    uni(g, r, AMBER, 0.05)
    biseau(g, AMBER_L, AMBER_D)
    b_ = zone(t, b, "signal", "boss")                   # 8 × 6
    uni(b_, r, ANTH, 0.04)
    biseau(b_, ANTH_L, ANTH_DD)
    b_.rect(3, 1, 4, 2, CHR_L)
    b_.rect(3, 2, 4, 2, CHR_D)
    return t


def ec_quadrant(name):
    t, r = fond(name)
    b = "event_controller"
    f = zone(t, b, "quadrant", "face")                  # 9 × 4 ; coins unis (les segments s'y recouvrent)
    f.fill(lambda i, j: LI_L if j == 0 else LI)
    f.rect(4, 1, 4, 3, ANTH_DD)
    o = zone(t, b, "quadrant", "out")                   # 9 × 5
    uni(o, r, LI_L)
    o.hline(0, LI_D, 0.6)
    o.hline(-1, LI_D, 0.6)
    n = zone(t, b, "quadrant", "in")
    uni(n, r, ANTH, 0.04)
    n.hline(2, CHR, 0.8)
    c = zone(t, b, "quadrant", "coil")                  # 14 × 6 : spires
    c.fill(lambda i, j: li_grain(r, (CU_L if j in (1, 2) else CU) if i % 2 else (CU if j in (1, 2) else CU_D), 0.03))
    c.hline(-1, CU_DD, 0.5)
    for nom in ("cheek", "cheek_edge"):
        z = zone(t, b, "quadrant", nom)
        uni(z, r, ANTH, 0.04)
        biseau(z, ANTH_L, ANTH_DD)
    d = zone(t, b, "quadrant", "rear")                  # 20 × 6 : six bornes
    uni(d, r, ANTH_D, 0.04)
    biseau(d, ANTH_L, ANTH_DD)
    for k in range(6):
        d.rect(2 + 3 * k, 1, 3 + 3 * k, 2, CU if k % 3 else AMBER)
        d.rect(2 + 3 * k, 3, 3 + 3 * k, 4, CHR_D)
        d.set(2 + 3 * k, 3, CHR_L)
    return t


BLOCK_ROLES["event_controller"] = lambda: {"signal": ec_signal, "quadrant": ec_quadrant}


# --------------------------------------------------------------------------------------
# Panneau de boutons : tableau debout à l'avant du socle, étayé par deux jambes de force ; quatre grosses touches colorées en saillie.
# Embases 5 × 5 centrées en (u, v) = (5, 5), (11, 5), (5, 11), (11, 11) : exactement les carrés cliquables de ButtonPanelLayout.
# --------------------------------------------------------------------------------------
BP_COULEURS = (                 # touche 0 à 3 : (vif, base, sombre)
    ((150, 246, 166), (60, 158, 84), (26, 82, 44)),          # vert : départ
    ((255, 222, 124), (214, 146, 36), (126, 78, 16)),        # ambre : monter
    ((150, 222, 255), (48, 118, 194), (20, 54, 108)),        # bleu : éclairage
    ((255, 134, 110), (186, 50, 40), (100, 24, 20)),         # rouge : arrêt
)
BP_PICTOS = (                   # 5 × 5 texels : triangle, flèche, soleil, carré
    ("##...", "####.", "#####", "####.", "##..."),
    ("..#..", ".###.", "#####", "..#..", "..#.."),
    ("#.#.#", ".###.", "#####", ".###.", "#.#.#"),
    ("#####", "#####", "#####", "#####", "#####"),
)
BLOCK_ZONES["button_panel"] = {
    ("keys", "collar"): (10.0, 0.0, 15.0, 5.0),         # embase d'une touche 5 × 5
    ("keys", "collar_edge"): (10.0, 5.5, 15.0, 6.5),
    ("keys", "box"): (10.0, 7.0, 16.0, 11.0),           # boîtier de raccordement au dos 6 × 4
    ("keys", "conduit"): (10.0, 11.5, 12.0, 16.0),      # gaine de cuivre 2 × 4,5
}
for _k in range(4):
    for _role in ("keys", "glow"):                      # keys : touche au repos ; glow : touche enfoncée, allumée (émission 13)
        BLOCK_ZONES["button_panel"][(_role, "key_%d" % _k)] = (5.0 * (_k % 2), 5.0 * (_k // 2), 5.0 * (_k % 2) + 4.5, 5.0 * (_k // 2) + 4.5)
        BLOCK_ZONES["button_panel"][(_role, "edge_%d" % _k)] = (0.0, 10.0 + 1.5 * _k, 4.5, 11.0 + 1.5 * _k)


def bp_touches(t, r, role, allume):
    for k, (vif, base, sombre) in enumerate(BP_COULEURS):
        z = zone(t, "button_panel", role, "key_%d" % k)         # 9 × 9
        uni(z, r, vif if allume else base, 0.02)
        biseau(z, WHITE if allume else vif, base if allume else sombre, 0.75)
        for j, ligne in enumerate(BP_PICTOS[k]):
            for i, c in enumerate(ligne):
                if c == "#":
                    z.set(2 + i, 2 + j, WHITE if allume else LI_W)
        if allume:                                              # halo : cadre sombre autour du pictogramme, il reste lisible allumé
            for i in range(1, 8):
                for j in range(1, 8):
                    dedans = 2 <= i <= 6 and 2 <= j <= 6 and BP_PICTOS[k][j - 2][i - 2] == "#"
                    if not dedans:
                        z.blend(i, j, base, 0.55)
        e = zone(t, "button_panel", role, "edge_%d" % k)
        e.fill(lambda i, j: (vif if allume else base) if j == 0 else (base if allume else sombre))


def bp_keys(name):
    t, r = fond(name)
    b = "button_panel"
    bp_touches(t, r, "keys", False)
    c = zone(t, b, "keys", "collar")                    # 10 × 10
    uni(c, r, CHR_D)
    biseau(c, CHR_L, CHR_DD)
    zone(t, b, "keys", "collar_edge").fill(lambda i, j: CHR_D if j == 0 else CHR_DD)
    x = zone(t, b, "keys", "box")                       # 12 × 8 : couvercle vissé, deux presse-étoupes
    uni(x, r, LI)
    biseau(x, LI_W, LI_SEAM)
    for i, j in ((1, 1), (9, 1), (1, 5), (9, 5)):
        vis(x, i, j)
    x.rect(4, 2, 7, 5, ANTH_D)
    x.rect(5, 3, 6, 4, AMBER)
    g = zone(t, b, "keys", "conduit")
    g.fill(lambda i, j: li_grain(r, CU_DD if j % 4 == 3 else (CU_D, CU_L, CU, CU_D)[i], 0.03))
    return t


def bp_glow(name):
    t, r = fond(name)
    bp_touches(t, r, "glow", True)
    return t


BLOCK_ROLES["button_panel"] = lambda: {"keys": bp_keys, "glow": bp_glow}


# --------------------------------------------------------------------------------------
# Projecteur : gros objectif en entonnoir devant un caisson, lentille cyan au fond, bagues, dissipateur à ailettes sur cœur de cuivre.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["projector"] = {
    ("optic", "lens_on"): (0.0, 0.0, 6.0, 6.0),         # lentille 6 × 6 (émission 14)
    ("optic", "lens_off"): (6.5, 0.0, 12.5, 6.0),
    ("optic", "lens_edge"): (0.0, 6.5, 6.0, 8.0),       # monture de la lentille 6 × 1,5
    ("optic", "led_on"): (13.0, 0.0, 14.0, 1.0),
    ("optic", "led_off"): (14.5, 0.0, 15.5, 1.0),
    ("optic", "bell"): (0.0, 8.5, 3.75, 15.75),         # entonnoir, dehors 3,75 × 7,25 (haut : lèvre)
    ("optic", "throat"): (4.0, 8.5, 7.75, 15.75),       # entonnoir, dedans (haut : fond)
    ("optic", "lip"): (8.0, 8.5, 11.75, 9.5),           # lèvre avant
    ("optic", "fin"): (12.5, 2.0, 16.0, 14.5),          # ailette, grande face 3,5 × 12,5
}


def pj_lentille(z, r, on):
    """Lentille bombée : anneaux de Fresnel, cœur blanc quand elle projette ; coins à la couleur de la monture."""
    c = z.w / 2.0

    def px(i, j):
        x, y = i + 0.5 - c, j + 0.5 - c
        d = math.hypot(x, y)
        if d > 5.4:                                     # monture anthracite, joint sombre autour du verre
            return ANTH_DD if d < 6.3 else ANTH
        anneau = int(d) % 2
        if on:
            k = ramp(((0.8, WHITE), (2.4, SCR_G), (4.2, SCR_L), (5.4, (40, 132, 196))), d)
            return k if anneau else shade(k, 0.9)
        k = ramp(((0.8, SCR), (3.0, SCR_D), (5.4, (8, 18, 30))), d)
        return mix(k, SCR, 0.25) if anneau else k
    z.fill(px)
    if not on:
        z.set(3, 3, SCR_G)
        z.set(4, 3, SCR_L)
        z.set(3, 4, SCR_L)


def pj_optic(name):
    t, r = fond(name)
    b = "projector"
    pj_lentille(zone(t, b, "optic", "lens_on"), r, True)
    pj_lentille(zone(t, b, "optic", "lens_off"), r, False)
    zone(t, b, "optic", "lens_edge").fill(lambda i, j: (CHR_L, CHR, CHR_D)[min(j, 2)])
    voyant(t, b, "optic", "led_on", LED_G, LED_G_D)
    uni(zone(t, b, "optic", "led_off"), r, LED_G_D)
    o = zone(t, b, "optic", "bell")                     # 8 × 15 : lèvre chromée, tôle claire, bague ambre crantée, col sombre
    rangs = [CHR_W, CHR_D, LI_L, LI, LI, ANTH_DD, AMBER_L, AMBER, AMBER, AMBER_D, ANTH_DD, ANTH, ANTH, ANTH_D, ANTH_D]
    o.fill(lambda i, j: li_grain(r, shade(rangs[j], 0.72) if 6 <= j <= 9 and i % 2 else rangs[j], 0.03))
    h = zone(t, b, "optic", "throat")
    h.fill(lambda i, j: li_grain(r, ramp(((0, CHR_D), (2, ANTH), (8, ANTH_D), (14, ANTH_DD)), j) if j % 3 else ANTH_DD, 0.03))
    zone(t, b, "optic", "lip").fill(lambda i, j: CHR_L)
    f = zone(t, b, "optic", "fin")                      # 7 × 24 : pied sombre contre le cœur de cuivre
    f.fill(lambda i, j: li_grain(r, LI_D if j else LI_L, 0.03))
    f.vline(0, LI_L, 0.6)
    f.vline(-1, ANTH_D, 0.5)
    return t


BLOCK_ROLES["projector"] = lambda: {"optic": pj_optic}
