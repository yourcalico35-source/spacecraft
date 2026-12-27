#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Textures 32 × 32 de la famille « pilotage et logistique » (reprise des anciens blocs) : sièges ouverts (pilote et passager), cockpit et
cabine passager, commande à distance, caméra, trieur de convoyeurs. Chaque bloc a un à quatre rôles propres (cuirs, commandes, écrans,
verre) ; le reste vient des matières communes se_*. Zones en px de modèle, à la taille des faces (voir build/atelier/LISEZMOI.md).

Paliers  : stage_partial ne garde que deux quadrants de 8 px, tirés du nom de la texture. Ce qui porte la fonction (écrans, ambre, vert
de sortie, bague, chevrons) est rangé dans les quadrants gardés, donc reste lisible en chantier : renommer un rôle change ce tirage.

Dépend.  : tools/art_common.py (palettes, Tex, AtZone).
"""
from art_common import *   # noqa: F401,F403

NS = "block_art"
BLOCK_ZONES = {}
BLOCK_ROLES = {}

# Écrans : bleu nuit, mêmes teintes que l'assembleur et les blocs de logique.
SCR_D, SCR, SCR_L, SCR_G = (11, 30, 48), (25, 80, 120), (84, 184, 226), (178, 240, 255)
# Cuirs : base, ombre, lumière, couture, sangle claire, sangle sombre.
CUIR_PILOTE = ((72, 66, 66), (47, 42, 43), (108, 100, 98), (27, 24, 25), (204, 204, 198), (134, 135, 134))
CUIR_PASSAGER = ((46, 96, 144), (30, 66, 104), (84, 142, 190), (16, 36, 58), (222, 226, 226), (150, 160, 168))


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


def biseau(z, clair, sombre, k=0.7):
    """Arête claire en haut et à gauche, sombre en bas et à droite."""
    z.hline(0, clair, k)
    z.vline(0, clair, k * 0.7)
    z.hline(-1, sombre, k)
    z.vline(-1, sombre, k * 0.7)


# --------------------------------------------------------------------------------------
# Sièges ouverts : un baquet gris clair en L sur un pied chromé, coussins épais à boudins et harnais. Le pilote a deux consoles en
# porte-à-faux avec un manche ambre ; le passager, des accoudoirs nus et un cuir bleu.
# --------------------------------------------------------------------------------------
CUIR = {
    ("cuir", "assise"): (0.0, 0.0, 8.0, 10.0),          # dessus de l'assise 8 × 10 (haut : avant du siège)
    ("cuir", "dossier"): (8.0, 0.0, 16.0, 7.0),         # face du dossier 8 × 7
    ("cuir", "tete"): (8.0, 7.5, 14.0, 10.0),           # face de l'appui-tête 6 × 2,5
    ("cuir", "chant"): (0.0, 10.5, 10.0, 11.5),         # chants horizontaux (assise, dossier)
    ("cuir", "chant_v"): (14.5, 7.5, 16.0, 14.5),       # chants verticaux du dossier et de l'appui-tête
}


def coussin(z, r, teintes, pas, depart=0, bord=3):
    """Coussin : trois ou quatre gros boudins en travers, entre deux bourrelets de maintien clairs et lisses."""
    base, ombre, lumiere, couture = teintes[:4]

    def px(i, j):
        e = min(i, z.w - 1 - i)
        if e < bord:                                    # bourrelets : clair au sommet, à l'ombre vers le creux
            c = (mix(base, lumiere, 0.35), mix(base, lumiere, 0.7), mix(base, ombre, 0.8))[min(e, 2) if bord == 3 else 2]
        else:
            k = (j + depart) % pas
            c = couture if k == pas - 1 else mix(base, lumiere, (0.75, 0.3, 0.0, 0.0, 0.0, 0.0)[k]) if k < pas - 3 else mix(base, ombre, 0.6)
        return li_grain(r, c, 0.025)
    z.fill(px)


def cuir(bloc, teintes, name, sangles):
    """Cuir à boudins ; harnais clair à boucle ; appui-tête à coque gris clair."""
    base, ombre, lumiere, couture, sangle, sangle_d = teintes
    t, r = fond(name, base, ombre, lumiere)
    a = zone(t, bloc, "cuir", "assise")                 # 16 × 20 ; avant du siège en haut
    coussin(a, r, teintes, 7)
    a.hline(0, lumiere, 0.7)
    d = zone(t, bloc, "cuir", "dossier")                # 16 × 14
    coussin(d, r, teintes, 7)
    d.hline(0, lumiere, 0.7)
    h = zone(t, bloc, "cuir", "tete")                   # 12 × 5 : coussin dans sa coque claire
    h.fill(lambda i, j: li_grain(r, LI if i in (0, 11) or j == 4 else mix(LI, LI_W, 0.6) if j == 0 else (lumiere, base, ombre)[j - 1], 0.02))
    h.rect(1, 1, 1, 3, ombre, 0.6)
    h.rect(10, 1, 10, 3, ombre, 0.6)
    zone(t, bloc, "cuir", "chant").fill(lambda i, j: li_grain(r, base if j == 0 else ombre, 0.03))
    zone(t, bloc, "cuir", "chant_v").fill(lambda i, j: li_grain(r, base if i == 0 else ombre, 0.03))
    sangles(a, d, sangle, sangle_d, couture)
    return t


def harnais_pilote(a, d, clair, sombre, couture):
    """Harnais à quatre points : deux bretelles sur le dossier, ceinture et boucle ronde ambre sur l'assise."""
    for i in (4, 10):
        d.rect(i, 0, i + 1, d.h - 1, clair)
        d.vline(i + 1, sombre, 0.7)
        d.rect(i, 6, i + 1, 8, CHR_DD)                  # réglage
        d.rect(i, 7, i + 1, 7, CHR_L)
    a.rect(0, 13, a.w - 1, 14, clair)
    a.hline(14, sombre, 0.8)
    a.rect(6, 11, 9, 16, AMBER_D)
    a.rect(5, 12, 10, 15, AMBER_D)
    a.rect(6, 12, 9, 15, AMBER)
    a.rect(6, 12, 8, 12, AMBER_L)
    a.rect(7, 13, 8, 14, ANTH_DD)


def ceinture_passager(a, d, clair, sombre, couture):
    """Simple ceinture ventrale à boucle chromée."""
    a.rect(0, 13, a.w - 1, 14, clair)
    a.hline(14, sombre, 0.8)
    a.rect(5, 12, 10, 15, CHR_D)
    a.rect(5, 12, 10, 12, CHR_W)
    a.rect(6, 13, 9, 14, CHR_L)
    a.rect(7, 13, 8, 14, CHR_DD)


BLOCK_ZONES["pilot_seat"] = dict(CUIR)
BLOCK_ZONES["pilot_seat"].update({
    ("commandes", "clavier"): (0.0, 8.0, 4.0, 14.0),    # dessus de la console gauche 4 × 6 (haut : vers l'avant), émission 8
    ("commandes", "ecran"): (4.0, 8.0, 8.0, 14.0),      # dessus de la console droite : écran de vol
    ("commandes", "flanc"): (0.0, 14.0, 6.0, 15.5),     # flancs des consoles 6 × 1,5
    ("commandes", "bout"): (6.5, 14.0, 10.5, 15.5),     # bouts des consoles 4 × 1,5
    ("commandes", "manche"): (9.0, 0.0, 11.0, 4.1),     # manche 2 × 4,5 : tête ambre, poignée crantée, pied chromé
    ("commandes", "gachette"): (11.5, 0.0, 13.5, 4.1),  # le même, face avant à gâchette rouge
    ("commandes", "tete"): (14.0, 0.0, 16.0, 2.0),      # dessus du manche : bouton rouge
    ("commandes", "dos"): (0.0, 0.0, 5.0, 6.0),         # dosseret 5 × 6 : capot de servitude au dos de la coque
    ("commandes", "dos_chant"): (0.0, 6.5, 6.0, 7.5),
})
BLOCK_ZONES["passenger_seat"] = dict(CUIR)
BLOCK_ZONES["passenger_seat"].update({
    ("cuir", "manchette"): (10.5, 10.5, 13.5, 16.0),    # manchette d'accoudoir 3 × 5,5
    ("cuir", "plaque"): (0.0, 12.0, 6.0, 16.0),         # plaque au dos 6 × 4 : pochette à rabat
})


def ps_commandes(name):
    t, r = fond(name)
    b = "pilot_seat"
    k = zone(t, b, "commandes", "clavier")              # 8 × 12 ; la platine du manche couvre les rangées 0 à 4
    e = zone(t, b, "commandes", "ecran")
    for z in (k, e):
        uni(z, r, ANTH_D, 0.04)
        biseau(z, ANTH_L, ANTH_DD, 0.8)
        z.rect(2, 1, 5, 4, ANTH_DD)
    for j, couleurs in ((6, (SCR_L, SCR_L, LED_G)), (8, (CHR_L, CHR_L, LED_Y))):
        for n, c in enumerate(couleurs):
            k.set(1 + 2 * n, j, c)
            k.set(2 + 2 * n - (n < 2), j, c) if n == 2 else None
    k.rect(1, 10, 6, 10, ANTH_DD)                       # curseur de poussée
    k.rect(2, 10, 3, 10, AMBER)
    e.rect(1, 6, 6, 10, SCR_D)
    e.rect(1, 9, 6, 10, SCR)
    e.rect(1, 8, 6, 8, SCR_L)
    e.rect(3, 7, 4, 7, AMBER_L)
    for nom in ("flanc", "bout"):
        z = zone(t, b, "commandes", nom)
        z.fill(lambda i, j: li_grain(r, (ANTH_L, ANTH, ANTH_D)[j], 0.03))
    manche = (AMBER_L, AMBER, AMBER, AMBER_D, ANTH_L, ANTH_DD, ANTH, ANTH_DD, CHR_L)
    for nom in ("manche", "gachette"):                  # 4 × 9
        p = zone(t, b, "commandes", nom)
        p.fill(lambda i, j: li_grain(r, manche[j], 0.03))
        p.vline(-1, AMBER_D, 0.5, 1, 2)
        p.vline(-1, ANTH_DD, 0.5, 4, 7)
    p.rect(1, 4, 2, 4, LED_R)
    h = zone(t, b, "commandes", "tete")                 # 4 × 4
    uni(h, r, AMBER, 0.03)
    biseau(h, AMBER_L, AMBER_D)
    h.rect(1, 1, 2, 2, LED_R)
    h.set(2, 2, LED_R_D)
    d = zone(t, b, "commandes", "dos")                  # 10 × 12
    uni(d, r, ANTH, 0.04)
    biseau(d, ANTH_L, ANTH_DD)
    for j in (3, 5, 7):
        d.rect(2, j, 7, j, ANTH_DD)
    d.rect(4, 9, 5, 9, AMBER)
    uni(zone(t, b, "commandes", "dos_chant"), r, ANTH_D)
    return t


def pas_cuir(name):
    t = cuir("passenger_seat", CUIR_PASSAGER, name, ceinture_passager)
    r = rng(name + "/manchette")
    base, ombre, lumiere, couture, clair, _ = CUIR_PASSAGER
    m = zone(t, "passenger_seat", "cuir", "manchette")  # 6 × 11
    m.fill(lambda i, j: li_grain(r, couture if j in (3, 7) else lumiere if j in (0, 4, 8) else base if 0 < i < 5 else ombre, 0.03))
    p = zone(t, "passenger_seat", "cuir", "plaque")     # 12 × 8 : pochette de dossier, rabat à boucle chromée
    p.fill(lambda i, j: li_grain(r, lumiere if j == 4 else couture if j == 3 else mix(base, lumiere, 0.4) if j < 3 else base, 0.02))
    p.rect(5, 2, 6, 5, CHR_L)
    p.rect(5, 5, 6, 5, CHR_D)
    p.set(6, 4, CHR_DD)
    biseau(p, lumiere, ombre)
    return t


BLOCK_ROLES["pilot_seat"] = lambda: {"cuir": lambda n: cuir("pilot_seat", CUIR_PILOTE, n, harnais_pilote), "commandes": ps_commandes}
BLOCK_ROLES["passenger_seat"] = lambda: {"cuir": pas_cuir}


# --------------------------------------------------------------------------------------
# Cockpit et cabine passager : même modèle, « verriere » et « coque » communes ; « livree » et « siege » propres à chacun.
# --------------------------------------------------------------------------------------
CANOPY_D, CANOPY, CANOPY_L = (16, 50, 66), (36, 98, 120), (120, 206, 228)    # vitrage teinté (GUIDE_STYLE §6.5)
VERRE_ALPHA, REFLET_ALPHA = 118, 172                                          # jamais 0 ni 255 : couche translucide
BLOCK_ZONES["cockpit"] = {
    ("verriere", "verre"): (0.0, 0.0, 16.0, 16.0),
    ("coque", "montant"): (0.0, 0.0, 2.5, 16.0),        # face avant des montants du pare-brise, boulonnée
    ("coque", "montant_flanc"): (3.0, 0.0, 5.8284, 16.0),
    ("coque", "doublure"): (6.25, 0.0, 9.25, 16.0),     # intérieur des montants : sombre et calme (vu par le pilote)
    ("coque", "trappe"): (9.5, 0.0, 16.0, 10.0),        # trappe du dos 6,5 × 10
    ("coque", "bouteille"): (9.75, 10.5, 11.5, 16.0),
    # « livree » garde sa moitié haute au palier partiel, pour le cockpit comme pour la cabine : ceinture, écran, phares
    ("livree", "lisse"): (0.0, 0.0, 16.0, 2.5),         # ceinture du flanc, d'une case à l'autre
    ("livree", "ecran"): (0.0, 2.5, 9.0, 7.0),          # écran 9 × 4,5 (émission 10)
    ("livree", "phare"): (9.0, 2.5, 12.5, 6.5),         # phare 3,5 × 3,8 (émission 13)
    ("livree", "phare_chant"): (9.0, 6.5, 13.0, 7.5),
    ("livree", "lisse_dessus"): (0.0, 8.0, 16.0, 9.25),
    ("livree", "pupitre"): (0.0, 9.5, 11.0, 16.0),      # façade du pupitre 11 × 6,364
    ("livree", "tableau"): (11.0, 9.5, 16.0, 13.0),     # tableau latéral 5 × 3,5, à hauteur des mains
    ("siege", "dossier"): (0.0, 0.0, 9.0, 12.5),
    ("siege", "chant"): (0.0, 13.0, 9.0, 15.5),
    ("siege", "tete"): (9.5, 0.0, 16.0, 6.5),
    ("siege", "levre"): (9.5, 7.0, 14.0, 16.0),         # lèvre du coussin 9 × 4,5, couchée
}
BLOCK_ZONES["passenger_cabin"] = BLOCK_ZONES["cockpit"]


def ck_verriere(name):
    """Vitrage teinté translucide en uv projetées : fond bleu-vert calme, un reflet large et un reflet fin en biais (droites x + y
    constantes : raccord exact d'une case à l'autre), aucun texel opaque ni vide."""
    r = rng(name)
    t = Tex()
    noise_fill(t, r, CANOPY_D, mix(CANOPY_D, INK, 0.3), CANOPY, 0.0)
    for y in range(N):
        for x in range(N):
            k = (x + y) % N
            g = {6: 0.3, 7: 0.55, 8: 0.55, 9: 0.55, 10: 0.3, 13: 0.4}.get(k, 0.0)
            c = mix(t.get(x, y), CANOPY_L, g)
            t.set(x, y, (*c, int(VERRE_ALPHA + r.randint(-3, 3) + (REFLET_ALPHA - VERRE_ALPHA) * g / 0.55)))
    return t


def boulon(z, i, j):
    """Boulon en creux d'un texel, comme les vis de se_plate."""
    z.set(i, j, LI_SEAM)
    z.blend(i + 1, j + 1, WHITE, 0.35)


def ck_coque(name):
    """Montants de verrière (tôle claire à boulons réguliers), trappe du dos."""
    t, r = fond(name, LI_L, LI, LI_W)
    b = "cockpit"
    m = zone(t, b, "coque", "montant")                  # 5 × 32 : symétrique, chants un peu plus sombres
    m.fill(lambda i, j: li_grain(r, (LI, LI_L, LI_W, LI_L, LI)[i], 0.02))
    f = zone(t, b, "coque", "montant_flanc")            # 6 × 32
    f.fill(lambda i, j: li_grain(r, (LI_W, LI_L, LI_L, LI_L, LI, LI)[min(i, 5)], 0.02))
    for j in range(3, 32, 8):
        boulon(m, 2, j)
        boulon(f, 2, j)
    zone(t, b, "coque", "doublure").fill(lambda i, j: li_grain(r, ANTH_D if j % 16 != 15 else ANTH_DD, 0.04))
    o = zone(t, b, "coque", "bouteille")                # 4 × 11 : col chromé, ogive et bande bleue de l'oxygène
    o.fill(lambda i, j: li_grain(r, CHR_DD if j < 2 else CHR_L if j == 2 else (ION_L if j == 3 else ION if j < 7 else mix(ION, ION_D, 0.6) if j == 7 else CHR if j > 8 else CHR_D), 0.03))
    p = zone(t, b, "coque", "trappe")                   # 13 × 20
    uni(p, r, LI_L, 0.02)
    biseau(p, LI_W, LI_SEAM)
    p.rect(2, 2, 10, 17, LI_D)
    p.rect(3, 3, 10, 17, LI)
    for i, j in ((1, 1), (11, 1), (1, 18), (11, 18)):
        p.set(i, j, ANTH)
    p.rect(4, 5, 8, 8, SCR_D)                          # hublot
    p.rect(4, 5, 8, 5, SCR)
    p.rect(5, 6, 6, 6, SCR_L)
    p.rect(3, 12, 9, 14, ANTH_D)                      # poignée ambre dans son creux
    p.rect(4, 13, 8, 13, AMBER)
    p.rect(4, 12, 8, 12, AMBER_L)
    return t


def ecran_de_vol(z):
    """Écran 18 × 9 : à gauche, trois jauges (énergie, oxygène, hydrogène) ; à droite, l'horizon artificiel et sa maquette ambre."""
    z.fill(lambda i, j: SCR_D)
    for i, c, h in ((1, LED_G, 7), (3, ION_L, 5), (5, LED_R, 4)):
        z.vline(i, mix(c, SCR_D, 0.8), 1.0, 1, 7)
        z.vline(i, c, 1.0, 8 - h, 7)
    for i in range(7, 18):
        for j in range(9):
            z.set(i, j, mix(SCR, SCR_L, 0.12 * j) if j < 5 else SCR_G if j == 5 else mix((22, 52, 60), SCR_D, 0.25 * (j - 6)))
    for i in range(8, 18, 2):                           # cap gradué
        z.set(i, 0, SCR_G)
    z.rect(11, 2, 13, 2, SCR_L)                         # échelle de tangage
    z.rect(11, 7, 13, 7, SCR_L)
    for i, j in ((8, 4), (9, 4), (10, 4), (11, 5), (12, 5), (13, 5), (14, 4), (15, 4), (16, 4)):
        z.set(i, j, AMBER_L)


def ecran_de_confort(z):
    """Écran 18 × 9 de la cabine : une planète, son anneau et deux étoiles ; aucun instrument."""
    z.fill(lambda i, j: mix(SCR_D, SCR, 0.05 * j))
    for i in range(z.w):
        for j in range(z.h):
            d = math.hypot(i - 11, j - 5.2)
            if d < 3.6:
                z.set(i, j, mix(SCR_G, SCR, min(1.0, max(0.0, (d + i - 11 + j - 5) / 5.0))))
    for i in range(5, 18):
        j = 6 - (i - 5) // 4
        if not 9 <= i <= 12:
            z.set(i, j, WHITE if i % 2 else SCR_L)
    for i, j in ((2, 2), (4, 6), (16, 1), (1, 7)):
        z.set(i, j, WHITE)


def ck_livree(bloc, name):
    """Ceinture du flanc, pupitre, écran, phares. Pilote : ceinture anthracite, instruments ; cabine : ceinture bleue, écran calme."""
    t, r = fond(name)
    pilote = bloc == "cockpit"
    l = zone(t, bloc, "livree", "lisse")                 # 32 × 5
    rangs = (LI_L, LI_D, LI_D, LI_D, LI_SEAM) if pilote else ((84, 142, 190), (46, 96, 144), (46, 96, 144), (46, 96, 144), (30, 66, 104))
    l.fill(lambda i, j: li_grain(r, rangs[j], 0.03))
    for i in range(3, 32, 8):
        l.set(i, 2, ANTH)
        l.set(i + 1, 2, CHR_W)
    zone(t, bloc, "livree", "lisse_dessus").fill(lambda i, j: li_grain(r, rangs[0], 0.03))
    p = zone(t, bloc, "livree", "pupitre")               # 22 × 13 ; l'écran couvre 2..19 × 2..10
    uni(p, r, ANTH_D, 0.03)
    biseau(p, ANTH_L, ANTH_DD)
    p.rect(1, 1, 20, 11, ANTH_DD)
    if pilote:
        for i, c in ((3, LED_G), (6, LED_G), (9, LED_Y), (12, CHR_L), (15, CHR_L), (18, LED_R)):
            p.rect(i, 11, i + 1, 11, c)
    else:
        p.rect(8, 11, 13, 11, (84, 142, 190))
    (ecran_de_vol if pilote else ecran_de_confort)(zone(t, bloc, "livree", "ecran"))
    q = zone(t, bloc, "livree", "tableau")               # 10 × 7
    uni(q, r, ANTH, 0.03)
    biseau(q, ANTH_L, ANTH_DD)
    if pilote:
        for i in (2, 4, 6):                             # interrupteurs
            q.set(i, 2, CHR_L)
            q.set(i, 3, ANTH_DD)
        q.rect(8, 2, 8, 4, LED_R)
        q.rect(2, 5, 6, 5, ANTH_DD)
        q.rect(3, 5, 4, 5, LED_G)
    else:
        q.rect(2, 2, 7, 4, SCR_D)
        q.rect(3, 3, 5, 3, SCR_L)
    f = zone(t, bloc, "livree", "phare")                 # 7 × 8 (la dernière rangée répète le bord)
    clair, moyen, bord = (WHITE, GLOW_W, (238, 196, 120)) if pilote else (WHITE, (206, 232, 250), (120, 172, 214))

    def optique(i, j):
        j = min(j, 6)
        d = max(abs(i - 3), abs(j - 3))
        if abs(i - 3) == 3 and abs(j - 3) == 3:
            return CHR_DD
        return CHR_D if d == 3 else bord if d == 2 else moyen if d == 1 else clair
    f.fill(optique)
    zone(t, bloc, "livree", "phare_chant").fill(lambda i, j: CHR_D if j == 0 else CHR_DD)
    return t


def ck_siege(bloc, name):
    """Siège de cabine : mêmes cuirs que les sièges ouverts."""
    teintes = CUIR_PILOTE if bloc == "cockpit" else CUIR_PASSAGER
    base, ombre, lumiere, couture, sangle, sangle_d = teintes
    t, r = fond(name, base, ombre, lumiere)
    d = zone(t, bloc, "siege", "dossier")               # 18 × 25 ; l'assise en reprend le haut, retourné
    coussin(d, r, teintes, 7)
    if bloc == "cockpit":
        for i in (5, 11):
            d.rect(i, 0, i + 1, d.h - 1, sangle)
            d.vline(i + 1, sangle_d, 0.7)
            d.rect(i, 15, i + 1, 17, CHR_DD)
            d.rect(i, 16, i + 1, 16, CHR_L)
    h = zone(t, bloc, "siege", "tete")                  # 13 × 13 : coussin dans sa coque claire
    coussin(h, r, teintes, 6, bord=2)
    h.hline(0, LI_L, 1.0)
    zone(t, bloc, "siege", "chant").fill(lambda i, j: li_grain(r, lumiere if j == 0 else base if j < 3 else ombre, 0.03))
    zone(t, bloc, "siege", "levre").fill(lambda i, j: li_grain(r, lumiere if i in (0, 5) else couture if i == 4 else base, 0.03))
    return t


BLOCK_ROLES["cockpit"] = lambda: {"verriere": ck_verriere, "coque": ck_coque, "livree": lambda n: ck_livree("cockpit", n), "siege": lambda n: ck_siege("cockpit", n)}
# La cabine reprend le modèle, « verriere » et « coque » du cockpit (sharedRoles côté Java) ; elle ne peint que ses deux rôles.
BLOCK_ROLES["passenger_cabin"] = lambda: {"livree": lambda n: ck_livree("passenger_cabin", n), "siege": lambda n: ck_siege("passenger_cabin", n)}


# --------------------------------------------------------------------------------------
# Commande à distance : écran de liaison (cible verrouillée, force du signal), parabole claire à cornet, étriers ambre.
# --------------------------------------------------------------------------------------
BLOCK_ZONES["remote_control"] = {
    # moitié gauche gardée au palier partiel : écran, voyant, étriers et cornet ambre, intérieur de la parabole
    ("liaison", "ecran"): (0.0, 0.0, 7.0, 3.5),         # écran 7 × 3,5 (émission 10)
    ("liaison", "voyant"): (7.0, 0.0, 8.0, 1.0),        # voyant maître (émission 15)
    ("liaison", "etrier_flanc"): (0.0, 3.5, 3.0, 9.5),  # étriers ambre
    ("liaison", "etrier"): (3.0, 3.5, 4.5, 9.5),        # leur tranche 1,5 × 6
    ("liaison", "petale"): (4.5, 3.5, 8.0, 7.0),        # intérieur d'un pétale (bas de la zone : vers le bord)
    ("liaison", "cornet"): (4.5, 7.0, 7.0, 9.5),
    ("liaison", "cornet_chant"): (0.0, 9.5, 2.5, 11.0),
    ("liaison", "clavier"): (3.0, 9.5, 4.5, 11.5),      # touches sous le voyant 1,5 × 2
    ("liaison", "baie"): (0.0, 11.5, 14.0, 16.0),       # flancs du caisson, entre les montants
    ("liaison", "dos_petale"): (8.5, 0.0, 12.0, 3.5),
    ("liaison", "fond"): (12.5, 0.0, 16.0, 3.5),        # fond de la parabole
    ("liaison", "moyeu"): (8.5, 4.0, 12.5, 8.0),
    ("liaison", "chant"): (8.5, 8.5, 15.5, 9.5),
}


def rc_liaison(name):
    t, r = fond(name)
    b = "remote_control"
    f = zone(t, b, "liaison", "baie")                   # 28 × 9, visible de 2 à 23 : trappe à trois barrettes, deux prises rondes
    uni(f, r, ANTH, 0.04)
    f.hline(0, ANTH_DD, 0.8)
    f.rect(4, 2, 13, 7, ANTH_D)
    f.rect(4, 2, 13, 2, ANTH_DD)
    f.rect(4, 7, 13, 7, ANTH_L)
    for i in (5, 8, 11):
        f.rect(i, 4, i + 1, 5, CHR_D)
        f.rect(i, 4, i + 1, 4, CHR_L)
    for i in (15, 19):
        f.rect(i, 3, i + 2, 5, CHR_D)
        f.rect(i, 3, i + 2, 3, CHR_L)
        f.set(i + 1, 4, ANTH_DD)
    e = zone(t, b, "liaison", "ecran")                  # 14 × 7 : cible au centre d'un cadre ambre ; barres de signal
    e.fill(lambda i, j: mix(SCR_D, SCR, 0.10 if j % 2 else 0.0))
    for i, j in ((1, 1), (2, 1), (1, 2), (6, 1), (7, 1), (7, 2), (1, 5), (2, 5), (1, 4), (6, 5), (7, 5), (7, 4)):
        e.set(i, j, AMBER_L)
    e.rect(3, 3, 5, 3, SCR_L)
    e.rect(4, 2, 4, 4, SCR_L)
    e.set(4, 3, WHITE)
    for k, i in enumerate((9, 10, 11, 12)):
        e.rect(i, 5 - k, i, 5, LED_G if k < 3 else mix(LED_G, SCR_D, 0.7))
    c = zone(t, b, "liaison", "clavier")                # 3 × 4
    uni(c, r, ANTH_D, 0.03)
    c.set(0, 1, CHR_L); c.set(2, 1, CHR_L); c.set(0, 3, CHR_L); c.set(2, 3, AMBER)
    zone(t, b, "liaison", "voyant").fill(lambda i, j: WHITE if i + j == 0 else LED_G)
    zone(t, b, "liaison", "chant").fill(lambda i, j: ANTH_L if j == 0 else ANTH_D)
    g = zone(t, b, "liaison", "etrier")                 # 3 × 12
    g.fill(lambda i, j: li_grain(r, (AMBER_L, AMBER, AMBER_D)[i], 0.03))
    s = zone(t, b, "liaison", "etrier_flanc")           # 6 × 12 : palier chromé en haut
    s.fill(lambda i, j: li_grain(r, AMBER_L if i == 0 else AMBER_D if i == 5 else AMBER, 0.03))
    s.rect(1, 2, 4, 5, CHR_D)
    s.rect(2, 2, 3, 4, CHR_L)
    s.rect(2, 3, 3, 4, CHR)
    s.set(3, 4, ANTH_DD)
    p = zone(t, b, "liaison", "petale")                 # 7 × 7 : clair au bord, à l'ombre vers le cœur, joint sur un côté
    p.fill(lambda i, j: li_grain(r, LI_D if i == 0 else LI_W if j == 5 else ramp(((0.0, LI_D), (0.5, LI), (1.0, LI_L)), j / 5), 0.015))
    d = zone(t, b, "liaison", "dos_petale")             # 7 × 7 : nervure
    d.fill(lambda i, j: li_grain(r, LI_SEAM if i in (0, 6) else LI_L if j == 5 else LI if j == 4 else LI_D, 0.02))
    o = zone(t, b, "liaison", "fond")                   # 7 × 7
    o.fill(lambda i, j: li_grain(r, LI_D if max(abs(i - 3), abs(j - 3)) == 3 else LI_SEAM if max(abs(i - 3), abs(j - 3)) == 1 else LI, 0.015))
    q = zone(t, b, "liaison", "cornet")                 # 5 × 5 : bouche sombre cerclée d'ambre
    q.fill(lambda i, j: ANTH_DD if max(abs(i - 2), abs(j - 2)) == 0 else ANTH_D if max(abs(i - 2), abs(j - 2)) == 1 else AMBER if j else AMBER_L)
    zone(t, b, "liaison", "cornet_chant").fill(lambda i, j: li_grain(r, AMBER_L if j == 0 else AMBER if j == 1 else AMBER_D, 0.02))
    m = zone(t, b, "liaison", "moyeu")                  # 8 × 8 : boîtier du moteur, au dos
    uni(m, r, LI, 0.02)
    biseau(m, LI_W, LI_SEAM)
    m.rect(2, 2, 5, 5, ANTH_D)
    m.rect(3, 3, 4, 4, CHR_L)
    return t


BLOCK_ROLES["remote_control"] = lambda: {"liaison": rc_liaison}


# --------------------------------------------------------------------------------------
# Caméra : un seul rôle « viseur » (lentille, bague chromée, fût, fourche ambre, télémètre).
# --------------------------------------------------------------------------------------
LENS_D, LENS, LENS_L = (9, 12, 34), (24, 34, 92), (64, 92, 176)              # verre traité bleu nuit
LENS_VIOLET, LENS_VERT = (124, 70, 164), (52, 138, 122)                       # reflets du traitement
BLOCK_ZONES["camera"] = {
    # moitié haute gardée au palier partiel : lentille, bague, bras ambre, télémètre et voyant
    ("viseur", "lentille"): (0.0, 0.0, 6.5, 6.5),       # 6,3 × 6,3, au fond de la bague
    ("viseur", "bras"): (6.5, 0.0, 13.0, 3.5),          # bras de la fourche 6,5 × 3,5
    ("viseur", "bout_ambre"): (13.0, 0.0, 14.5, 3.5),
    ("viseur", "voyant"): (15.0, 0.0, 16.0, 1.0),       # voyant maître (émission 15)
    ("viseur", "bague"): (6.5, 3.5, 10.5, 5.5),         # bague, dehors (haut : l'avant)
    ("viseur", "bague_dedans"): (10.5, 3.5, 14.5, 5.5),     # haut : le fond
    ("viseur", "levre"): (6.5, 5.5, 10.5, 7.0),         # bague, face avant (haut : le bord)
    ("viseur", "telemetre"): (11.0, 5.5, 16.0, 7.7),    # façade du télémètre
    ("viseur", "fut"): (0.0, 8.0, 4.0, 13.5),           # un pan du fût 3,73 × 5,5, symétrique avant et arrière
    ("viseur", "traverse"): (4.5, 8.0, 13.0, 11.5),
    ("viseur", "chant_ambre"): (4.5, 11.5, 13.0, 12.75),
    ("viseur", "telemetre_flanc"): (4.5, 13.5, 11.75, 15.7),
}


def cam_viseur(name):
    t, r = fond(name)
    b = "camera"
    v = zone(t, b, "viseur", "lentille")                # 13 × 13 : verre bombé, anneaux, deux reflets du traitement, éclat blanc

    def verre(i, j):
        x, y = i - 6, j - 6
        d = math.hypot(x, y)
        c = LENS_D if d > 5.4 else mix(LENS, LENS_L, 0.35) if d > 4.6 else LENS if d > 3.4 else mix(LENS, LENS_D, 0.45) if d > 1.6 else (4, 5, 14)
        if 2.6 < d < 5.0 and x + y < -3 and abs(x - y) < 6:
            c = mix(c, LENS_VIOLET, 0.75)
        if 2.6 < d < 4.4 and x + y > 3.5 and abs(x - y) < 4:
            c = mix(c, LENS_VERT, 0.75)
        return c
    v.fill(verre)
    v.rect(3, 3, 4, 4, WHITE)
    v.set(4, 4, LENS_L)
    v.set(5, 3, SCR_G)
    v.set(9, 9, SCR_L)
    f = zone(t, b, "viseur", "fut")                     # 8 × 11 : viroles claires, bande de refroidissement sombre au milieu
    rangs = (LI_W, LI_L, LI_SEAM, ANTH_D, None, None, None, ANTH_D, LI_SEAM, LI_L, LI_W)
    f.fill(lambda i, j: li_grain(r, rangs[j] or (ANTH_DD if i % 2 else ANTH_L), 0.02))
    g = zone(t, b, "viseur", "bague")                   # 8 × 4 : crantage
    g.fill(lambda i, j: CHR_W if j == 0 else CHR_DD if j == 3 else CHR_L if i % 2 else CHR_D)
    zone(t, b, "viseur", "bague_dedans").fill(lambda i, j: (ANTH_DD, CHR_DD, CHR_D, CHR)[j])
    # deux pans voisins se recouvrent dans le même plan : la bande sombre s'arrête avant leurs bouts, sinon elle scintille aux angles
    zone(t, b, "viseur", "levre").fill(lambda i, j: li_grain(r, (CHR_W, CHR_L, CHR if 1 < i < 6 else CHR_L)[j], 0.02))
    q = zone(t, b, "viseur", "bras")                    # 13 × 7 : axe de pivotement chromé
    q.fill(lambda i, j: li_grain(r, AMBER_L if j == 0 else AMBER_D if j == 6 else AMBER, 0.03))
    q.rect(4, 1, 8, 5, AMBER_D)
    q.rect(5, 1, 7, 5, CHR_D)
    q.rect(4, 2, 8, 4, CHR_D)
    q.rect(5, 2, 7, 4, CHR_L)
    q.rect(6, 3, 6, 3, ANTH_DD)
    k = zone(t, b, "viseur", "traverse")                # 17 × 7 : quatre vis
    k.fill(lambda i, j: li_grain(r, AMBER_L if j == 0 else AMBER_D if j == 6 else AMBER, 0.03))
    for i in (2, 14):
        for j in (2, 4):
            k.set(i, j, ANTH_D)
    zone(t, b, "viseur", "chant_ambre").fill(lambda i, j: li_grain(r, (AMBER_L, AMBER, AMBER_D)[min(j, 2)], 0.03))
    zone(t, b, "viseur", "bout_ambre").fill(lambda i, j: li_grain(r, AMBER_L if j == 0 else AMBER_D if j == 6 else AMBER, 0.03))
    e = zone(t, b, "viseur", "telemetre")               # 10 × 4, visible de 1 à 3 : émetteur rubis, récepteur bleu nuit ; à droite, le voyant est une pièce
    uni(e, r, ANTH, 0.03)
    e.hline(3, ANTH_D, 0.8)
    e.rect(1, 1, 2, 2, LED_R)
    e.set(1, 1, mix(LED_R, WHITE, 0.6))
    e.rect(4, 1, 5, 2, SCR)
    e.set(4, 1, SCR_L)
    c = zone(t, b, "viseur", "telemetre_flanc")         # 14 × 4 : fentes
    c.fill(lambda i, j: ANTH_DD if i % 3 == 1 and 2 < i < 12 and j > 1 else li_grain(r, ANTH_L if j == 1 else ANTH, 0.03))
    zone(t, b, "viseur", "voyant").fill(lambda i, j: WHITE if i + j == 0 else LED_G)
    return t


BLOCK_ROLES["camera"] = lambda: {"viseur": cam_viseur}


# --------------------------------------------------------------------------------------
# Trieur de convoyeurs : « sas » (tapis à rouleaux, bandes de sens) et « manchon » (sortie verte, voyant, chevrons).
# --------------------------------------------------------------------------------------
SORTIE_L, SORTIE, SORTIE_D = (150, 236, 190), (52, 178, 122), (28, 106, 76)   # vert d'eau : distinct de l'ambre et du vert des voyants
BLOCK_ZONES["conveyor_sorter"] = {
    ("sas", "tapis"): (0.0, 0.0, 12.0, 10.0),           # fond d'un flanc 12 × 10, visible de 1 à 11 (haut : vers la sortie)
    ("sas", "bande_sortie"): (0.0, 10.0, 10.0, 13.0),
    ("sas", "bande_entree"): (0.0, 13.0, 10.0, 16.0),
    # « manchon » garde sa moitié basse au palier partiel : sortie verte, voyant et chevrons
    ("manchon", "sortie"): (0.0, 8.0, 6.0, 14.0),       # manchon de sortie 6 × 6, comme se_port
    ("manchon", "sortie_col"): (6.0, 8.0, 12.0, 11.0),  # son collier 6 × 3 (haut : la lèvre)
    ("manchon", "voyant"): (13.0, 9.0, 14.0, 10.0),     # voyant maître (émission 15)
    ("manchon", "bras_flanc"): (6.0, 12.0, 15.25, 13.5),    # côté d'un bras de chevron
    ("manchon", "bras"): (0.0, 14.0, 9.25, 16.0),       # dessus d'un bras 2 × 9,1, couché (gauche : la pointe)
}


def tri_sas(name):
    t, r = fond(name)
    b = "conveyor_sorter"
    z = zone(t, b, "sas", "tapis")                      # 24 × 20 : rouleaux en travers du flux, entre deux rives sombres

    def rouleau(i, j):
        if i < 4 or i > 19:
            return li_grain(r, ANTH_DD if i in (3, 20) else ANTH, 0.03)
        k = j % 4
        c = (CHR, CHR_D, ANTH_D, ANTH_DD)[k]
        return li_grain(r, mix(c, ANTH_DD, 0.35 if i in (4, 19) else 0.0), 0.03)
    z.fill(rouleau)
    for j in range(0, 20, 4):                           # paliers des rouleaux
        z.set(2, j, CHR_D)
        z.set(21, j, CHR_D)
    for i in range(4, 20):                              # chevron ambre peint, derrière celui en relief
        j = 11 + int(abs(i - 11.5))
        for k, c in enumerate((AMBER_L, AMBER, AMBER_D)):
            if j + k < 20:
                z.set(i, j + k, c)
    for nom, (clair, base, sombre) in (("bande_sortie", (SORTIE_L, SORTIE, SORTIE_D)), ("bande_entree", (AMBER_L, AMBER, AMBER_D))):
        q = zone(t, b, "sas", nom)                      # 20 × 6 : tôle claire, bande de couleur encastrée
        uni(q, r, LI, 0.02)
        q.hline(0, LI_L, 0.8)
        q.hline(5, LI_D, 0.8)
        q.rect(1, 1, 18, 4, LI_SEAM)
        q.rect(2, 2, 17, 3, base)
        q.rect(2, 2, 17, 2, clair, 0.6)
        q.rect(2, 3, 17, 3, sombre, 0.25)
    return t


def tri_manchon(name):
    """Manchon de sortie : le port standard du mod, en vert d'eau ; voyant maître ; chevrons chromés."""
    t, r = fond(name)
    b = "conveyor_sorter"
    a = zone(t, b, "manchon", "bras")                   # 18 × 4 ; pointe unie : les deux bras s'y croisent
    a.fill(lambda i, j: li_grain(r, (CHR_W, CHR_L, CHR_L, CHR)[j], 0.02) if i > 3 else CHR_L)
    zone(t, b, "manchon", "bras_flanc").fill(lambda i, j: li_grain(r, (CHR, CHR_D, CHR_DD)[j], 0.02))
    c = zone(t, b, "manchon", "sortie_col")             # 12 × 6 : lèvre verte, puis chrome et anthracite, comme se_port
    c.fill(lambda i, j: li_grain(r, (SORTIE_L, SORTIE, CHR_L, CHR_L, CHR_DD, CHR_DD)[j], 0.02))
    s = zone(t, b, "manchon", "sortie")                 # 12 × 12 : cadre vert biseauté, bouche anthracite à deux marches

    def manchon(i, j):
        d = min(i, j, 11 - i, 11 - j)
        if d < 2:
            return li_grain(r, SORTIE_L if min(i, j) == d and i + j < 11 else SORTIE_D if d == 0 else SORTIE, 0.02)
        return ANTH if d == 2 else ANTH_DD
    s.fill(manchon)
    zone(t, b, "manchon", "voyant").fill(lambda i, j: WHITE if i + j == 0 else LED_G)
    return t


BLOCK_ROLES["conveyor_sorter"] = lambda: {"sas": tri_sas, "manchon": tri_manchon}
