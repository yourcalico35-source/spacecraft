#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Outil des modèles en relief des blocs de plusieurs cases du mod « SpaceCraft » (MULTICELL_DESIGN, décision 6).

La source de vérité est un gabarit écrit à la main PAR CASE, découpé aux plans des joints (GUIDE_STYLE §4.1) :
models/block/template_<bloc>_<ijk>.json (un chiffre par indice de case, i = x, j = y, k = z du repère du modèle : avant au
nord, z = 0), éventuellement template_<bloc>_<ijk>_unlit.json (copie exacte sans light_emission, shade rendu à vrai : palier
partiel et états éteints) et template_<bloc>_<ijk>_frame.json (squelette d'une case à collision réduite). Une case intérieure
(aucune face sur l'enveloppe) n'a pas de gabarit : le datagen lui donne block/multicell_empty.
Rotation d'un élément (maquette ou gabarit), lue comme le jeu : forme mono-axe {"origin", "axis", "angle"} ou forme d'Euler
{"origin", "x", "y", "z"} (ni « axis » ni « angle » : x, puis y, puis z autour des axes fixes du modèle, rotations directes) ;
« rescale » refusé par check (densité 1:1).

Commandes
  check <bloc> --size X Y Z [--roles a,b] [--feature i,j,k ...] [--rotor x,y,r] [--debug [--state P=REPOS,V1,...]]
        contrôle les gabarits du bloc : un par case non intérieure et aucun pour une case intérieure ; éléments dans [0, 16]
        (débord de 4 px au plus dans l'emprise du bloc : avertissement, sinon erreur) ; aucune face sur un plan de joint
        interne ; cullface seulement sur l'enveloppe et dans sa direction ; coins des éléments tournés dans leur case (débord de
        4 px au plus dans l'emprise : avertissement) ; from/to dans [−16, 32] (limite du moteur, avant rotation) ; faces
        coplanaires superposées ; uv présentes, dans [0, 16]
        et à la taille de leur face (rotation 90/270 permutée) ;
        textures utilisées parmi les emplacements déclarés (communs : panel, panel_port, frame, common ; propres : --roles) ;
        _unlit exact pour une case émissive ; rapport de quads par case contre le budget du GUIDE §8 (intérieure 0, surface 30,
        arête ou coin 60, case de l'idée forte ou de la façade --feature 100) et total d'éléments du bloc. Code de sortie 1 en
        cas d'erreur. État visible déclaré par la maquette : chaque variante contrôlée de même (règles, budget de sa case),
        bloc assemblé de chaque état contrôlé (trous, plafond d'éléments) ; variante du repos interdite, _unlit de variante
        signalé inutile.
        Hélice (THRUSTER_EFFECTS_DESIGN, « Convention pour les modèles ») : une face marquée "tintindex": 9 (ROTOR_TINT) n'est
        permise qu'avec --rotor x,y,r (axe et rayon de l'hélice sur la face avant du bloc entier, px de la maquette) ; le marqueur
        couvre toutes les faces de son élément, et l'élément entier (coins tournés compris) tient dans le disque ; les éléments
        marqués entourent l'axe (centre de leur boîte à 0,1 px de (x, y)). --rotor sans aucun élément marqué : erreur. Les autres
        valeurs de "tintindex" (teintes ordinaires d'autres blocs) ne sont pas concernées. Un propulseur atmosphérique se contrôle
        donc toujours avec --rotor.
        --debug --state P=REPOS,V1,... : état visible des gabarits de débogage (sans maquette), à la place de celui de la
        maquette : ses variantes ne sont pas des fichiers égarés.
  split <bloc>
        découpe la maquette d'un tenant tools/maquettes/<bloc>.json (éléments en coordonnées du bloc entier, faces à uv
        « proj » ou explicites) en gabarits par case : éléments coupés aux joints, faces de coupe et faces posées sur un joint
        interne retirées, cullface sur l'enveloppe, uv explicites découpées en fenêtres contiguës ; _unlit écrit pour chaque
        case émissive (et retiré sinon). Erreurs : élément plat, face posée sur un joint interne qu'aucun élément ne couvre de
        l'autre côté, élément tourné sans « origin », qui sort de l'emprise ou déborde de plus de 4 px de la case de son centre,
        uv « proj » d'un élément tourné qui sort de sa case. Un élément tourné dont la boîte locale sortirait de [−16, 32] est
        recentré (même géométrie). Ensuite : check. Maquette marquée "obsolete": "raison" (maquette périmée, d'une autre
        taille que le bloc) : refusée, rien n'est écrit (de même pour l'icône au 1/2 d'item).
        État visible (MULTICELL_DESIGN, décision 6) : "state": {"property": p, "values": [repos, ...], "item": valeur de
        l'icône} ; un élément à "when": [valeurs] n'existe que dans ces valeurs. Le gabarit de base dessine le repos ; chaque
        autre valeur v donne template_<bloc>_<ijk>_<p>_<v>.json sur les seules cases qui diffèrent du repos (sans _unlit : le
        palier partiel montre le repos) ; une variante devenue inutile est retirée.
  item <bloc> --size X Y Z [--state PROPRIÉTÉ=VALEUR] [--half] [--with GABARIT ...]
        écrit template_<bloc>_item.json : toutes les cases assemblées en un modèle (dimensions de 3 cases au plus), centré
        (décalage 16·(case − (s − 1)/2) : dans [−16, 32]), affichages de block/block mis à l'échelle 1/s_max (icône : le bloc
        tient dans la case, voir gui_scale). Au-delà de 3 cases, ou avec --half : maquette au 1/2 tirée de
        tools/maquettes/<bloc>.json (--half : bloc de 3 cases dont un élément tourné a sa boîte avant rotation hors de l'emprise,
        que l'icône composite à l'échelle 1 ne peut pas décrire dans [−16, 32] ; gros réacteur). Bloc à
        état visible : l'icône montre la valeur « item » de la maquette (défaut : le repos), ou celle de --state. Bloc tourné
        après validation de son icône (ITEM_TURN : les atmosphériques, retournés de 180°) : vues de l'objet tournées d'autant,
        l'icône, l'objet en main, au sol et en cadre restent ceux d'avant. --with : gabarits (sans .json) ajoutés tels quels à
        l'icône composite d'un bloc de 3 × 3 × 3 cases, dans le repère de sa case centrale : les pièces mobiles que le client
        dessine en jeu (tête de tourelle, blockbench_maquette.py pieces).
  debug <bloc> --size X Y Z [--slab i,j,k ...] [--state P=REPOS,V1,... [--visual i,j,k ...]] [--textures dossier]
        écrit les gabarits de débogage (bloc de test) : un cube par case (demi-dalle basse pour --slab, et son _frame), faces
        de l'enveloppe seulement, numéro de la case sur chaque face, face avant (nord du modèle) ambre, dessus marqué d'une
        flèche vers l'avant ; et la texture textures/block/multicell_debug.png (256 × 256, tuiles de 16 px ; --textures : un
        autre dossier, pour ne pas la réécrire). Gabarits provisoires d'un bloc à état visible (REFONTE_BLOCS_PLAN, lot J) :
        --state P=REPOS,V1,... écrit, pour chaque valeur autre que le repos, la variante template_<bloc>_<ijk>_<p>_<v> de chaque
        case visuelle (--visual ; défaut : toutes les cases non intérieures), le même cube à light_emission croissante
        (round(15 · rang / (nombre de valeurs − 1)) ; le repos, gabarit de base, n'émet rien : pas de _unlit).

Empreinte creuse (COCKPIT_L_DESIGN §4.1, conçue pour le cockpit en L, boîte 1×2×2 sans sa case 010 ; aucun bloc de production
n'est creux, le cockpit est devenu une boîte pleine de 1×2×3 : outil générique) : --absent i,j,k, répétable, pour check,
split, item et debug ; ou clé facultative « absent »: [[i, j, k], ...] de la maquette, lue par split, item et check comme « state »
(les deux données : mêmes cases exigées, sinon arrêt ; maquette « obsolete » : clé ignorée). Une case absente n'appartient pas au
bloc : aucun gabarit (ni _unlit, ni _frame, ni variante, ni autre suffixe), aucun élément de la maquette ou d'un gabarit qui y entre,
tourné ou non, même de moins de 4 px et même en diagonale par une arête ou un coin de la case voisine (volume de l'élément testé
exactement par les axes séparateurs, pas seulement ses coins ; check : erreur, split et l'icône au 1/2 : refus). Un gabarit resté
d'une case devenue absente arrête split avant toute écriture : il est signalé, jamais retiré d'office (le retirer à la main). Une
face tournée vers une case absente est une face de l'enveloppe (cullface posé par split, rayons de check qui traversent la case
vide). Cases présentes connexes par faces et boîte serrée (chaque tranche occupée), comme côté Java ; numéro de case des gabarits de
débogage = indice compact (cases absentes sautées), celui de la propriété part.

Usage : python -I tools/multicell_models.py <commande> ...  (depuis n'importe quel dossier ; Python 3.12, Pillow pour debug).
Tests : python -I tools/test_multicell_models.py
"""
import argparse
import copy
import itertools
import json
import math
import os
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft")
MODELS = os.path.join(ASSETS, "models", "block")
TEXTURES = os.path.join(ASSETS, "textures", "block")

# Matières communes SE (tools/block_art.py) : l'emplacement « se_<matière> » est la texture du même nom.
SE_MATERIALS = ("se_plate", "se_dark", "se_chrome", "se_copper", "se_hazard", "se_grate", "se_vent", "se_port")
COMMON_SLOTS = ("panel", "panel_port", "frame", "common") + SE_MATERIALS
DIRS = ("north", "south", "west", "east", "up", "down")
# Direction -> (axe, signe) ; axe 0 = x, 1 = y, 2 = z.
AXIS = {"west": (0, -1), "east": (0, 1), "down": (1, -1), "up": (1, 1), "north": (2, -1), "south": (2, 1)}
EPS = 1e-6
MAX_OVERHANG = 4.0
# Indice de teinte du moyeu et des pales d'une hélice (ThrusterVisual.ROTOR_TINT côté Java) : quads tournés à bord d'un vaisseau.
ROTOR_TINT = 9
# Écart admis entre le centre de la boîte des éléments marqués et l'axe déclaré (px).
ROTOR_CENTRE_TOLERANCE = 0.1
BUDGET_SURFACE = 30
BUDGET_EDGE = 60
BUDGET_FEATURE = 100
# Dérogations du niveau de détail des propulseurs (GUIDE_STYLE, « niveau de détail des propulseurs ») : --quads, --elements.
BUDGET_OVERRIDE = {"quads": None, "elements": None}


# --------------------------------------------------------------------------------------
# Empreinte
# --------------------------------------------------------------------------------------
class Footprint:
    """Empreinte d'un bloc : boîte sx × sy × sz, éventuellement creuse (COCKPIT_L_DESIGN §4.1 : cases {@code absent} de la boîte
    qui n'appartiennent pas au bloc, ni gabarit, ni élément, ni débord). Comme {@code Footprint} côté Java : cases présentes connexes
    par faces, chaque tranche de la boîte occupée (boîte serrée) ; indice d'une case = rang parmi les cases présentes dans l'ordre
    dense x + sx·(y + sy·z) (pavé plein : l'indice dense)."""

    def __init__(self, sx, sy, sz, absent=()):
        if min(sx, sy, sz) < 1 or max(sx, sy, sz) > 9 or sx * sy * sz > 64:
            raise ValueError("empreinte hors des plafonds (1..9 par axe, 64 cases) : %dx%dx%d" % (sx, sy, sz))
        self.size = (sx, sy, sz)
        self.absent = frozenset(tuple(c) for c in absent)
        for c in sorted(self.absent):
            if len(c) != 3 or not self.in_box(c):
                raise ValueError("case absente hors de la boîte %dx%dx%d : %r" % (sx, sy, sz, c))
        present = list(self.cells())
        if not present:
            raise ValueError("empreinte sans case présente")
        if self.absent:
            reached = {present[0]}
            todo = [present[0]]
            while todo:
                cell = todo.pop()
                for d in DIRS:
                    n = self.neighbour(cell, d)
                    if self.inside(n) and n not in reached:
                        reached.add(n)
                        todo.append(n)
            if len(reached) != len(present):
                raise ValueError("cases présentes non connexes par faces : %d case(s) détachée(s)" % (len(present) - len(reached)))
            for axis in range(3):
                for i in range(self.size[axis]):
                    if not any(c[axis] == i for c in present):
                        raise ValueError("tranche %s = %d sans case présente : boîte non serrée" % ("xyz"[axis], i))
        self._parts = {cell: index for index, cell in enumerate(present)}

    def cells(self):
        """Cases présentes, dans l'ordre des indices."""
        sx, sy, sz = self.size
        for k in range(sz):
            for j in range(sy):
                for i in range(sx):
                    if (i, j, k) not in self.absent:
                        yield (i, j, k)

    def parts(self):
        """Nombre de cases présentes."""
        return len(self._parts)

    def part(self, cell):
        """Indice de la case présente {@code cell} (rang dans l'ordre dense, cases absentes sautées) ; ValueError sinon."""
        if tuple(cell) not in self._parts:
            raise ValueError("case %s %s" % (cell_name(tuple(cell)), "absente" if self.in_box(cell) else "hors de l'empreinte"))
        return self._parts[tuple(cell)]

    def in_box(self, c):
        """Case de la boîte (présente ou absente) ?"""
        return all(0 <= c[a] < self.size[a] for a in range(3))

    def inside(self, c):
        """Case du bloc : dans la boîte et présente."""
        return self.in_box(c) and tuple(c) not in self.absent

    def describe(self):
        """« XxYxZ », suivi des cases absentes s'il y en a."""
        text = "%dx%dx%d" % self.size
        if self.absent:
            text += ", cases absentes %s" % " ".join(cell_name(c) for c in sorted(self.absent))
        return text

    def neighbour(self, cell, d):
        axis, sign = AXIS[d]
        n = list(cell)
        n[axis] += sign
        return tuple(n)

    def envelope(self, cell):
        """Directions des faces de la case sur l'enveloppe du bloc."""
        return [d for d in DIRS if not self.inside(self.neighbour(cell, d))]

    def interior(self, cell):
        return not self.envelope(cell)


def cell_name(cell):
    return "%d%d%d" % cell


def template_path(block, cell, suffix="", models=MODELS):
    return os.path.join(models, "template_%s_%s%s.json" % (block, cell_name(cell), suffix))


# --------------------------------------------------------------------------------------
# États visibles (MULTICELL_DESIGN, décision 6 : « États visibles »)
# --------------------------------------------------------------------------------------
def state_text(value):
    """Valeur d'état écrite comme le jeu la sérialise (booléens en minuscules, entiers en chiffres)."""
    if isinstance(value, bool):
        return "true" if value else "false"
    return str(value)


def state_suffix(prop, value):
    """Suffixe d'une variante d'état : _<propriété>_<valeur> (template_battery_000_charge_2)."""
    return "_%s_%s" % (prop, state_text(value))


def maquette_state(maquette):
    """(propriété, valeurs) de l'état visible déclaré par une maquette ({"state": {"property": p, "values": [repos, ...]}}), ou
    None. La première valeur est le **repos** : celle de l'état par défaut du bloc, dessinée par le gabarit de base."""
    state = maquette.get("state") if maquette else None
    if state is None:
        return None
    prop, values = state.get("property"), state.get("values")
    texts = [state_text(v) for v in values] if isinstance(values, list) else []
    if not isinstance(prop, str) or not prop or len(texts) < 2 or len(set(texts)) != len(texts):
        raise ValueError("état visible mal déclaré : {\"property\": nom, \"values\": [repos, autre, ...]} attendu (valeurs distinctes)")
    return prop, values


def maquette_item_value(maquette):
    """Valeur de l'état visible montrée par l'icône : clé « item » de « state » (défaut : le repos) ; None sans état visible."""
    state = maquette_state(maquette)
    if state is None:
        return None
    wanted = state_text(maquette["state"].get("item", state[1][0]))
    for value in state[1]:
        if state_text(value) == wanted:
            return value
    raise ValueError("état visible : valeur de l'icône « %s » hors des valeurs %r" % (wanted, state[1]))


def maquette_absent(maquette):
    """Cases absentes déclarées par la maquette (clé facultative « absent » : [[i, j, k], ...], COCKPIT_L_DESIGN §4.1), en tuples
    triés ; None sans la clé, ou pour une maquette marquée « obsolete » (elle décrit un autre bloc : elle est refusée par split et
    par l'icône au 1/2, et check n'en lit pas l'empreinte)."""
    if not maquette or maquette.get("obsolete") or "absent" not in maquette:
        return None
    cells = maquette["absent"]
    if not isinstance(cells, list) or any(not isinstance(c, list) or len(c) != 3
                                          or any(not isinstance(v, int) or isinstance(v, bool) for v in c) for c in cells):
        raise ValueError("clé « absent » de la maquette mal déclarée : [[i, j, k], ...] attendu, pas %r" % (cells,))
    return tuple(sorted(set(tuple(c) for c in cells)))


def resolve_absent(absent, maquette):
    """Cases absentes retenues : celles de l'appelant ({@code absent}, --absent de la ligne de commande) ou, s'il n'en donne pas,
    celles de la clé « absent » de la maquette. Les deux données : elles doivent être identiques (même ensemble de cases), sinon
    ValueError ; sans l'une ni l'autre : aucune (pavé plein)."""
    declared = maquette_absent(maquette)
    given = tuple(sorted(set(tuple(c) for c in absent or ())))
    if declared is None:
        return given
    if given and given != declared:
        raise ValueError("--absent %s différent de la clé « absent » de la maquette %s : donner les mêmes cases, ou une seule des deux"
                         % (" ".join(cell_name(c) for c in given), " ".join(cell_name(c) for c in declared) or "(vide)"))
    return declared


def _present(el, state, value, name):
    """L'élément existe-t-il dans l'état {@code value} ? Sans « when » : dans tous ; sinon dans les valeurs listées."""
    when = el.get("when")
    if when is None:
        return True
    if state is None:
        raise ValueError("%s : « when » sans état visible déclaré (clé « state » de la maquette)" % name)
    prop, values = state
    texts = [state_text(v) for v in values]
    if not isinstance(when, list) or not when or any(state_text(v) not in texts for v in when):
        raise ValueError("%s : « when » %r : liste non vide de valeurs de « %s » parmi %r attendue" % (name, when, prop, values))
    return state_text(value) in [state_text(v) for v in when]


# --------------------------------------------------------------------------------------
# Géométrie des éléments (convention du jeu : +angle autour de x couche le haut vers le sud)
# --------------------------------------------------------------------------------------
EULER_AXES = ("x", "y", "z")


def rotation_steps(rot):
    """Rotations autour d'un axe fixe du modèle qui composent la rotation d'élément {@code rot}, dans l'ordre où elles
    s'appliquent : [(axe, angle en degrés)]. Deux formes, lues comme le jeu (CuboidModelElement) : mono-axe {"origin", "axis",
    "angle"} -> [(axe, angle)] ; forme d'Euler {"origin", "x", "y", "z"} (ni « axis » ni « angle » ; angle absent : 0) -> x, puis
    y, puis z (matrice Rz·Ry·Rx d'EulerXYZRotation : segment de cloche incliné, par exemple). Rotations directes (main droite).
    Rotation absente : []. Erreur (ValueError) : ni l'une ni l'autre forme, « axis » sans « angle » (ou l'inverse), axe inconnu."""
    if not rot:
        return []
    if "axis" in rot or "angle" in rot:
        if "axis" not in rot or "angle" not in rot:
            raise ValueError("rotation d'élément mono-axe incomplète (« axis » et « angle » vont ensemble) : %r" % (rot,))
        if rot["axis"] not in EULER_AXES:
            raise ValueError("rotation d'élément autour d'un axe inconnu %r (x, y ou z) : %r" % (rot["axis"], rot))
        return [(rot["axis"], float(rot["angle"]))]
    if any(k in rot for k in EULER_AXES):
        return [(k, float(rot.get(k, 0))) for k in EULER_AXES]
    raise ValueError("rotation d'élément sans « axis »/« angle » (un axe) ni « x »/« y »/« z » (forme d'Euler) : %r" % (rot,))


def _turn(v, axis, angle):
    """Vecteur {@code v} tourné de {@code angle} degrés autour de l'axe {@code axis} (rotation directe, main droite)."""
    a = math.radians(angle)
    c, s = math.cos(a), math.sin(a)
    x, y, z = v
    if axis == "x":
        y, z = y * c - z * s, y * s + z * c
    elif axis == "y":
        x, z = x * c + z * s, z * c - x * s
    else:
        x, y = x * c - y * s, x * s + y * c
    return (x, y, z)


def rotate(p, rot):
    """Point {@code p} tourné par la rotation d'élément {@code rot} autour de son « origin » (défaut : centre de la case) :
    p' = M (p − origin) + origin, M composée des rotations de {@link rotation_steps} (mono-axe, ou Euler : x, puis y, puis z)."""
    if not rot:
        return tuple(p)
    steps = rotation_steps(rot)
    ox, oy, oz = rot.get("origin", (8, 8, 8))
    v = (p[0] - ox, p[1] - oy, p[2] - oz)
    for axis, angle in steps:
        v = _turn(v, axis, angle)
    return (v[0] + ox, v[1] + oy, v[2] + oz)


def corners(el):
    frm, to = el["from"], el["to"]
    for x in (frm[0], to[0]):
        for y in (frm[1], to[1]):
            for z in (frm[2], to[2]):
                yield rotate((x, y, z), el.get("rotation"))


def element_overlaps_box(el, lo, hi):
    """Le volume de l'élément {@code el} (tourné ou non, rotation lue comme le jeu) entre-t-il de plus de EPS dans la boîte alignée
    [lo, hi] (mêmes coordonnées) ? Test exact des axes séparateurs (3 axes de la boîte, 3 de l'élément, 9 produits vectoriels) :
    un élément qui n'y touche que par une face, une arête ou un coin n'y entre pas ; un élément qui la traverse en diagonale, coins
    tous dehors, y entre. Élément plat compris (demi-épaisseur nulle)."""
    frm, to = el["from"], el["to"]
    rot = el.get("rotation")
    m = _rotation_matrix(rot)
    centre = rotate([(frm[a] + to[a]) / 2.0 for a in range(3)], rot)
    half = [(to[a] - frm[a]) / 2.0 for a in range(3)]
    axes_el = [(m[0][j], m[1][j], m[2][j]) for j in range(3)]          # images des axes de l'élément (colonnes de la matrice)
    axes_box = [(1.0, 0.0, 0.0), (0.0, 1.0, 0.0), (0.0, 0.0, 1.0)]
    box_centre = [(lo[a] + hi[a]) / 2.0 for a in range(3)]
    box_half = [(hi[a] - lo[a]) / 2.0 for a in range(3)]
    gap = [centre[a] - box_centre[a] for a in range(3)]
    crossed = [(e[1] * u[2] - e[2] * u[1], e[2] * u[0] - e[0] * u[2], e[0] * u[1] - e[1] * u[0]) for e in axes_box for u in axes_el]
    for axis in axes_box + axes_el + crossed:
        norm = math.sqrt(_dot3(axis, axis))
        if norm < 1e-9:
            continue                                         # axes parallèles : produit nul, déjà couvert par les autres axes
        axis = (axis[0] / norm, axis[1] / norm, axis[2] / norm)
        reach = sum(box_half[i] * abs(axis[i]) for i in range(3)) + sum(half[j] * abs(_dot3(axes_el[j], axis)) for j in range(3))
        if abs(_dot3(gap, axis)) >= reach - EPS:
            return False                                     # axe séparateur : au plus un contact sur EPS
    return True


def entered_absent_cell(el, footprint, cell=(0, 0, 0)):
    """Première case absente (ordre trié) où entre le volume de l'élément {@code el} ({@link element_overlaps_box} : arêtes, coins et
    diagonales compris), {@code el} en coordonnées de la case {@code cell} (défaut (0, 0, 0) : coordonnées du bloc entier) ; None
    s'il n'entre dans aucune."""
    for n in sorted(footprint.absent):
        lo = [16.0 * (n[a] - cell[a]) for a in range(3)]
        if element_overlaps_box(el, lo, [v + 16.0 for v in lo]):
            return n
    return None


def _cell_span(lo, hi):
    """Décalages de case que couvre l'intervalle [lo, hi] d'une coordonnée locale (px) : 0 pour la case, −1 ou +1 pour un débord
    (tranches de EPS au plus ignorées) ; un élément plat sur cet axe compte la seule case de son plan."""
    if hi - lo <= EPS:
        return (0,) if -EPS <= lo <= 16.0 + EPS else (int(math.floor(lo / 16.0)),)
    first = int(math.floor((lo + EPS) / 16.0))
    last = int(math.ceil((hi - EPS) / 16.0)) - 1
    return tuple(range(first, max(first, last) + 1))


def corner_cell(p, cell=(0, 0, 0)):
    """Case d'arrivée du point {@code p} (coordonnées de la case {@code cell}) sur les trois axes à la fois :
    cell[k] + floor(p[k] / 16), un écart de EPS au plus hors de la case ne comptant pas (point sur le bord : sa case)."""
    return tuple(cell[a] + (0 if -EPS <= p[a] <= 16.0 + EPS else int(math.floor(p[a] / 16.0))) for a in range(3))


def out_of_game_bounds(values):
    """Une coordonnée from/to hors de [−16, 32] : le jeu refuse alors tout le modèle (avant rotation, pas les coins tournés)."""
    return any(v < -16 - EPS or v > 32 + EPS for v in values)


def recentred(frm, to, rot):
    """Le même élément tourné décrit autour de son propre centre : boîte translatée sur son centre tourné, origine en ce centre,
    même rotation (axe et angle, ou angles d'Euler : M (p − o) + o ne dépend de o que par une translation ; géométrie identique ;
    sans « rescale »). Sert quand la boîte non tournée sort de [−16, 32] : un segment de couronne ou de cloche décrit autour d'un
    axe lointain, par exemple. Renvoie (from, to, origin)."""
    center = [(frm[a] + to[a]) / 2.0 for a in range(3)]
    moved = rotate(center, rot)
    return ([frm[a] - center[a] + moved[a] for a in range(3)], [to[a] - center[a] + moved[a] for a in range(3)], list(moved))


def face_dims(el, d):
    """Largeur et hauteur (px) de la face d (u, v) d'un élément non tourné."""
    dx = el["to"][0] - el["from"][0]
    dy = el["to"][1] - el["from"][1]
    dz = el["to"][2] - el["from"][2]
    return {"north": (dx, dy), "south": (dx, dy), "east": (dz, dy), "west": (dz, dy), "up": (dx, dz), "down": (dx, dz)}[d]


def face_plane(el, d):
    axis, sign = AXIS[d]
    return axis, (el["to"][axis] if sign > 0 else el["from"][axis])


def face_rect(el, d):
    """Rectangle de la face dans les deux autres axes : ((a0, a1), (b0, b1))."""
    axis, _ = AXIS[d]
    others = [a for a in range(3) if a != axis]
    return tuple((el["from"][a], el["to"][a]) for a in others)


# --------------------------------------------------------------------------------------
# Contrôle
# --------------------------------------------------------------------------------------
class Report:
    def __init__(self):
        self.errors = []
        self.warnings = []
        self.lines = []

    def error(self, msg):
        self.errors.append(msg)

    def warn(self, msg):
        self.warnings.append(msg)

    def info(self, msg):
        self.lines.append(msg)


def strip_emission(model):
    """Copie du gabarit sans light_emission et avec shade rendu à vrai : ce que doit être son _unlit."""
    out = copy.deepcopy(model)
    for el in out.get("elements", []):
        if "light_emission" in el:
            del el["light_emission"]
        if el.get("shade") is False:
            del el["shade"]
    return out


def without_comment(model):
    """Copie sans la clé __comment (commentaire libre, ignoré par le jeu et par la comparaison)."""
    return {k: v for k, v in model.items() if k != "__comment"}


def budget_for(footprint, cell, features):
    if BUDGET_OVERRIDE["quads"] is not None and not footprint.interior(cell):
        return BUDGET_OVERRIDE["quads"], "dérogation --quads"
    if footprint.interior(cell):
        return 0, "intérieure"
    if cell in features:
        return BUDGET_FEATURE, "idée forte"
    n = len(footprint.envelope(cell))
    return (BUDGET_SURFACE, "surface") if n <= 1 else (BUDGET_EDGE, "arête/coin")


def block_element_budget(parts):
    if BUDGET_OVERRIDE["elements"] is not None:
        return BUDGET_OVERRIDE["elements"]
    if parts == 1:
        return 40
    if parts == 2:
        return 60
    if parts <= 8:
        return 120
    return 300


def check_template(model, footprint, cell, slots, report, label, debug=False):
    """Contrôle un gabarit de case ; renvoie le nombre de quads (faces écrites)."""
    quads = 0
    if not isinstance(model.get("elements"), list):
        report.error("%s : pas d'éléments" % label)
        return 0
    planar = []
    for index, el in enumerate(model["elements"]):
        name = "%s #%d%s" % (label, index, (" (" + el["name"] + ")") if "name" in el else "")
        frm, to = el.get("from"), el.get("to")
        if not (isinstance(frm, list) and isinstance(to, list) and len(frm) == 3 and len(to) == 3):
            report.error("%s : from/to invalides" % name)
            continue
        if any(frm[a] > to[a] + EPS for a in range(3)):
            report.error("%s : from > to" % name)
        if any(v < -16 - EPS or v > 32 + EPS for v in list(frm) + list(to)):
            report.error("%s : from/to hors de [−16, 32] (le jeu refuse le modèle)" % name)
        rot = el.get("rotation")
        if rot:
            if rot.get("rescale"):
                report.error("%s : rotation avec rescale (densité 1:1 exigée)" % name)
            worst, outside, absent = 0.0, False, False
            for p in corners(el):
                worst = max([worst] + [max(-p[a], p[a] - 16) for a in range(3)])
                # Case d'arrivée du coin sur les trois axes à la fois (un coin parti en diagonale, par une arête ou un coin de la
                # case, arrive dans la case diagonale, pas dans la voisine d'un seul axe).
                n = corner_cell(p, cell)
                if n != tuple(cell) and not footprint.inside(n):
                    outside = True
                    absent = absent or footprint.in_box(n)
            if not absent and entered_absent_cell(el, footprint, cell) is not None:
                # Coins tous dans des cases présentes, mais volume qui traverse une case absente (barre en travers d'une arête).
                outside = absent = True
            if outside or worst > MAX_OVERHANG + EPS:
                where = (" (dans une case absente)" if absent else " (hors de l'emprise)") if outside else ""
                report.error("%s : coin d'un élément tourné hors de sa case de %.2f px%s" % (name, worst, where))
            elif worst > EPS:
                report.warn("%s : élément tourné qui déborde de %.2f px (GUIDE §4.2 : à justifier dans la fiche)" % (name, worst))
        else:
            for a in range(3):
                for value, outward in ((frm[a], -1), (to[a], 1)):
                    over = -value if outward < 0 else value - 16
                    if over <= EPS:
                        continue
                    d = [k for k, (ax, sg) in AXIS.items() if ax == a and sg == outward][0]
                    n = footprint.neighbour(cell, d)
                    within = footprint.inside(n)
                    if over <= MAX_OVERHANG + EPS and within:
                        report.warn("%s : déborde de %.2f px vers %s (dans l'emprise : à justifier dans la fiche)" % (name, over, d))
                    else:
                        where = "" if within else " (dans une case absente)" if footprint.in_box(n) else " (hors de l'emprise)"
                        report.error("%s : déborde de %.2f px vers %s%s" % (name, over, d, where))
            # Cases que la boîte chevauche en diagonale (produit des plages de chaque axe) : un débord vers deux ou trois voisines à
            # la fois passe par une arête ou un coin de la case, dans la case diagonale. Une case diagonale hors de la boîte a une
            # voisine d'un seul axe hors de la boîte, déjà signalée ci-dessus : seule la case absente reste à voir.
            for step in itertools.product(*(_cell_span(frm[a], to[a]) for a in range(3))):
                n = tuple(cell[k] + step[k] for k in range(3))
                if sum(1 for s in step if s) >= 2 and footprint.in_box(n) and not footprint.inside(n):
                    report.error("%s : déborde en diagonale dans la case absente %s (par une arête ou un coin)" % (name, cell_name(n)))
        faces = el.get("faces", {})
        for d, face in faces.items():
            fname = "%s/%s" % (name, d)
            if d not in AXIS:
                report.error("%s : direction inconnue" % fname)
                continue
            quads += 1
            tex = face.get("texture", "")
            if not tex.startswith("#") or tex[1:] not in slots:
                report.error("%s : texture %r hors des emplacements déclarés %s" % (fname, tex, sorted(slots)))
            uv = face.get("uv")
            if uv is None:
                report.error("%s : uv absente (toujours écrire uv)" % fname)
            elif len(uv) != 4 or any(v < -EPS or v > 16 + EPS for v in uv):
                report.error("%s : uv %r hors de [0, 16]" % (fname, uv))
            elif not rot and not debug:
                w, h = face_dims(el, d)
                if face.get("rotation", 0) in (90, 270):
                    w, h = h, w
                uw, vh = abs(uv[2] - uv[0]), abs(uv[3] - uv[1])
                if abs(uw - w) > EPS or abs(vh - h) > EPS:
                    report.error("%s : uv %r étirée (face de %.2f × %.2f px%s)" % (fname, uv, w, h,
                                                                                ", rotation %d" % face["rotation"] if face.get("rotation") else ""))
            cull = face.get("cullface")
            if rot:
                if cull:
                    report.error("%s : cullface sur un élément tourné" % fname)
                continue
            axis, plane = face_plane(el, d)
            _, sign = AXIS[d]
            on_boundary = abs(plane - (16 if sign > 0 else 0)) <= EPS
            if on_boundary and footprint.inside(footprint.neighbour(cell, d)):
                report.error("%s : face sur un plan de joint interne" % fname)
            if cull:
                if cull != d:
                    report.error("%s : cullface %s différent de la direction de la face" % (fname, cull))
                elif not on_boundary:
                    report.error("%s : cullface %s sur une face qui n'est pas au bord de la case" % (fname, cull))
                elif footprint.inside(footprint.neighbour(cell, d)):
                    report.error("%s : cullface %s vers une autre case du bloc" % (fname, cull))
            elif on_boundary and not footprint.inside(footprint.neighbour(cell, d)):
                report.warn("%s : face sur l'enveloppe sans cullface" % fname)
            planar.append((d, round(plane, 6), face_rect(el, d), fname))
    # Faces coplanaires superposées (même direction, même plan, aires qui se recouvrent).
    for i in range(len(planar)):
        for j in range(i + 1, len(planar)):
            a, b = planar[i], planar[j]
            if a[0] != b[0] or a[1] != b[1]:
                continue
            (a0, a1), (b0, b1) = a[2]
            (c0, c1), (e0, e1) = b[2]
            if min(a1, c1) - max(a0, c0) > EPS and min(b1, e1) - max(b0, e0) > EPS:
                report.error("faces coplanaires superposées : %s et %s" % (a[3], b[3]))
    return quads


def check(block, footprint, roles=(), features=(), debug=False, models=MODELS, state=None, rotor=None):
    """Contrôle des gabarits d'un bloc ; {@code state} = (propriété, valeurs) de son état visible (maquette), ou None ;
    {@code rotor} = (x, y, r) de l'hélice (px de la face avant du bloc entier), ou None."""
    report = Report()
    slots = set(COMMON_SLOTS) | set(roles)
    if debug:
        slots |= {"debug"}
    total_elements = 0
    total_quads = 0
    _check_absent_files(block, footprint, models, report)
    for cell in footprint.cells():
        path = template_path(block, cell, models=models)
        if footprint.interior(cell):
            if os.path.isfile(path):
                report.error("case intérieure %s : gabarit présent (attendu : aucun, modèle vide)" % cell_name(cell))
            report.info("  %s  intérieure : modèle vide" % cell_name(cell))
            continue
        if not os.path.isfile(path):
            report.error("case %s : gabarit manquant (%s)" % (cell_name(cell), os.path.basename(path)))
            continue
        with open(path, "r", encoding="utf-8") as fh:
            model = json.load(fh)
        label = "template_%s_%s" % (block, cell_name(cell))
        quads = check_template(model, footprint, cell, slots, report, label, debug)
        elements = len(model.get("elements", []))
        total_elements += elements
        total_quads += quads
        budget, kind = budget_for(footprint, cell, features)
        status = "ok" if quads <= budget else "HORS BUDGET"
        report.info("  %s  %-10s %2d éléments, %3d quads (budget %d) %s" % (cell_name(cell), kind, elements, quads, budget, status))
        if quads > budget:
            report.error("case %s : %d quads > budget %d (%s)" % (cell_name(cell), quads, budget, kind))
        emissive = any("light_emission" in el or el.get("shade") is False for el in model.get("elements", []))
        unlit = template_path(block, cell, "_unlit", models=models)
        if emissive:
            if not os.path.isfile(unlit):
                report.error("case %s : éléments émissifs sans gabarit _unlit" % cell_name(cell))
            else:
                with open(unlit, "r", encoding="utf-8") as fh:
                    unlit_model = json.load(fh)
                if without_comment(unlit_model) != without_comment(strip_emission(model)):
                    report.error("case %s : _unlit n'est pas la copie exacte du gabarit sans émission" % cell_name(cell))
        elif os.path.isfile(unlit):
            report.warn("case %s : _unlit inutile (aucun élément émissif)" % cell_name(cell))
        frame = template_path(block, cell, "_frame", models=models)
        if os.path.isfile(frame):
            with open(frame, "r", encoding="utf-8") as fh:
                frame_model = json.load(fh)
            check_template(frame_model, footprint, cell, slots, report, label + "_frame", True)
    if not debug:
        # Faces omises à tort (élément tourné qui découvre un coin, voisin absent) : un rayon traverse alors un volume plein.
        for name, direction, point in find_holes(assembled_elements(block, footprint, models), footprint.size):
            report.error("trou : un rayon de direction %s entre dans « %s » en %s sans rencontrer de face avant (face omise à "
                         "tort ?)" % (direction, name, point))
    limit = block_element_budget(footprint.parts())
    report.info("  total : %d éléments (plafond %d), %d quads" % (total_elements, limit, total_quads))
    if total_elements > limit:
        report.error("bloc : %d éléments > plafond %d (GUIDE §8)" % (total_elements, limit))
    if state is not None and not debug:
        _check_states(block, footprint, slots, features, models, state, report)
    _check_stray_files(block, footprint, models, state, report)
    check_rotor(block, footprint, models, rotor, report)
    return report


def check_rotor(block, footprint, models, rotor, report):
    """Marqueur de l'hélice dans tous les gabarits du bloc (base, _unlit, _frame, variantes d'état) : voir l'aide de « check »."""
    names = sorted(os.listdir(models)) if os.path.isdir(models) else []
    marked = 0
    lo = [math.inf, math.inf]
    hi = [-math.inf, -math.inf]
    for cell in footprint.cells():
        prefix = "template_%s_%s" % (block, cell_name(cell))
        for name in names:
            if not name.startswith(prefix) or not name.endswith(".json"):
                continue
            suffix = name[len(prefix):-len(".json")]
            if suffix and not suffix.startswith("_"):
                continue                                         # autre case ou autre bloc au nom plus long
            with open(os.path.join(models, name), "r", encoding="utf-8") as fh:
                model = json.load(fh)
            for index, el in enumerate(model.get("elements", [])):
                faces = el.get("faces", {})
                tints = [f.get("tintindex") for f in faces.values()]
                if all(t != ROTOR_TINT for t in tints):
                    continue                                     # pas d'hélice ici (une teinte ordinaire n'est pas concernée)
                label = "%s #%d%s" % (name[:-len(".json")], index, (" (" + el["name"] + ")") if "name" in el else "")
                if rotor is None:
                    report.error("%s : marqueur de l'hélice (tintindex %d) sans --rotor : permis seulement sur l'hélice d'un "
                                 "propulseur, contrôlée par --rotor x,y,r" % (label, ROTOR_TINT))
                    continue
                if any(t != ROTOR_TINT for t in tints):
                    report.error("%s : marqueur de l'hélice sur une partie seulement des faces (l'élément tournerait déchiré)" % label)
                rx, ry, r = rotor
                outside = None
                for p in corners(el):
                    x = 16.0 * cell[0] + p[0]
                    y = 16.0 * cell[1] + p[1]
                    lo[0], lo[1] = min(lo[0], x), min(lo[1], y)
                    hi[0], hi[1] = max(hi[0], x), max(hi[1], y)
                    if outside is None and math.hypot(x - rx, y - ry) > r + EPS:
                        outside = (x, y)
                if outside is not None:
                    report.error("%s : coin (%.2f, %.2f) hors du disque de l'hélice (%.2f, %.2f) de rayon %.2f px"
                                 % (label, outside[0], outside[1], rx, ry, r))
                marked += 1
    if rotor is None:
        return
    if marked == 0:
        report.error("--rotor déclaré, mais aucun élément marqué tintindex %d (moyeu et pales)" % ROTOR_TINT)
        return
    cx, cy = (lo[0] + hi[0]) / 2.0, (lo[1] + hi[1]) / 2.0
    if math.hypot(cx - rotor[0], cy - rotor[1]) > ROTOR_CENTRE_TOLERANCE:
        report.error("éléments marqués centrés en (%.2f, %.2f), pas sur l'axe déclaré (%.2f, %.2f) : ils ne tourneraient pas sur "
                     "eux-mêmes" % (cx, cy, rotor[0], rotor[1]))
    report.info("  hélice : %d élément(s) marqué(s) dans le disque (%.2f, %.2f) de rayon %.2f px" % (marked, rotor[0], rotor[1], rotor[2]))


def parse_rotor(text):
    """« x,y,r » (px) → (x, y, r), ou None."""
    if not text:
        return None
    parts = [float(v) for v in text.split(",")]
    if len(parts) != 3 or parts[2] <= 0:
        raise ValueError("--rotor attend x,y,r (rayon positif) : %r" % text)
    return tuple(parts)


def absent_files(block, footprint, models):
    """Fichiers template_<bloc>_<ijk>[_<suffixe>].json d'une case absente de l'empreinte (de base, _unlit, _frame, variante d'état ou
    tout autre suffixe), en [(case, nom)] : le datagen refuse le bloc s'il en existe un."""
    if not footprint.absent or not os.path.isdir(models):
        return []
    names = sorted(os.listdir(models))
    out = []
    for cell in sorted(footprint.absent):
        prefix = "template_%s_%s" % (block, cell_name(cell))
        for name in names:
            if not name.startswith(prefix) or not name.endswith(".json"):
                continue
            suffix = name[len(prefix):-len(".json")]
            if suffix and not suffix.startswith("_"):
                continue                                         # autre bloc au nom plus long
            out.append((cell, name))
    return out


def _check_absent_files(block, footprint, models, report):
    """Empreinte creuse : aucun fichier template_<bloc>_<ijk>[_<suffixe>].json pour une case absente (le datagen refuse le bloc)."""
    for cell, name in absent_files(block, footprint, models):
        report.error("case absente %s : gabarit %s présent (une case absente n'a aucun modèle)" % (cell_name(cell), name))


def _check_stray_files(block, footprint, models, state, report):
    """Fichiers template_<bloc>_<ijk>_<suffixe>.json qu'aucune règle n'attend : une variante d'état laissée par une maquette qui ne
    déclare plus d'état (ou une autre valeur), ou un suffixe inconnu ; le datagen ne les lirait jamais."""
    if not os.path.isdir(models):
        return
    allowed = {"", "_unlit", "_frame"}
    if state is not None:
        for value in state[1]:
            allowed.add(state_suffix(state[0], value))
            allowed.add(state_suffix(state[0], value) + "_unlit")
    names = set(os.listdir(models))
    for cell in footprint.cells():
        prefix = "template_%s_%s" % (block, cell_name(cell))
        for name in sorted(names):
            if not name.startswith(prefix) or not name.endswith(".json"):
                continue
            suffix = name[len(prefix):-len(".json")]
            if suffix and not suffix.startswith("_"):
                continue                                         # autre case ou autre bloc au nom plus long
            if suffix not in allowed:
                why = "sans état visible déclaré dans la maquette" if state is None else "suffixe inattendu pour l'état « %s »" % state[0]
                report.error("%s : fichier de variante %s (le datagen ne le lit pas)" % (name, why))


def _check_states(block, footprint, slots, features, models, state, report):
    """Variantes d'état : chacune contrôlée comme un gabarit (règles, budget de la case) ; bloc assemblé de chaque état (cases sans
    variante : gabarit de base) contrôlé pour les trous et le plafond d'éléments. Aucune variante du repos (c'est le gabarit de
    base) ; pas de _unlit de variante (le palier partiel montre le repos)."""
    prop, values = state
    limit = block_element_budget(footprint.parts())
    for cell in footprint.cells():
        if os.path.isfile(template_path(block, cell, state_suffix(prop, values[0]), models=models)):
            report.error("case %s : variante du repos %s=%s présente (le repos est le gabarit de base)"
                         % (cell_name(cell), prop, state_text(values[0])))
    for value in values[1:]:
        suffix = state_suffix(prop, value)
        found = False
        total_elements = 0
        total_quads = 0
        for cell in footprint.cells():
            if footprint.interior(cell):
                continue
            variant = template_path(block, cell, suffix, models=models)
            path = variant if os.path.isfile(variant) else template_path(block, cell, models=models)
            if not os.path.isfile(path):
                continue
            with open(path, "r", encoding="utf-8") as fh:
                model = json.load(fh)
            if path == variant:
                found = True
                quads = check_template(model, footprint, cell, slots, report, "template_%s_%s%s" % (block, cell_name(cell), suffix))
                budget, kind = budget_for(footprint, cell, features)
                status = "ok" if quads <= budget else "HORS BUDGET"
                report.info("  %s  %s=%-4s %2d éléments, %3d quads (budget %d) %s"
                            % (cell_name(cell), prop, state_text(value), len(model.get("elements", [])), quads, budget, status))
                if quads > budget:
                    report.error("case %s, état %s=%s : %d quads > budget %d (%s)" % (cell_name(cell), prop, state_text(value), quads,
                                                                                      budget, kind))
                if os.path.isfile(template_path(block, cell, suffix + "_unlit", models=models)):
                    report.warn("case %s, état %s=%s : _unlit inutile (le palier partiel montre le repos)"
                                % (cell_name(cell), prop, state_text(value)))
            else:
                quads = sum(len(el.get("faces", {})) for el in model.get("elements", []))
            total_elements += len(model.get("elements", []))
            total_quads += quads
        if not found:
            report.warn("état %s=%s : aucune variante (même modèle que le repos)" % (prop, state_text(value)))
            continue
        for name, direction, point in find_holes(assembled_elements(block, footprint, models, suffix), footprint.size):
            report.error("trou (état %s=%s) : un rayon de direction %s entre dans « %s » en %s sans rencontrer de face avant"
                         % (prop, state_text(value), direction, name, point))
        report.info("  état %s=%s : %d éléments (plafond %d), %d quads" % (prop, state_text(value), total_elements, limit, total_quads))
        if total_elements > limit:
            report.error("bloc, état %s=%s : %d éléments > plafond %d (GUIDE §8)" % (prop, state_text(value), total_elements, limit))


# --------------------------------------------------------------------------------------
# Icône composite
# --------------------------------------------------------------------------------------
BLOCK_DISPLAY = {
    "gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [0.625, 0.625, 0.625]},
    "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.25, 0.25, 0.25]},
    "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [0.5, 0.5, 0.5]},
    "thirdperson_righthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.375, 0.375, 0.375]},
    "firstperson_righthand": {"rotation": [0, 45, 0], "translation": [0, 0, 0], "scale": [0.4, 0.4, 0.4]},
    "firstperson_lefthand": {"rotation": [0, 225, 0], "translation": [0, 0, 0], "scale": [0.4, 0.4, 0.4]},
}


# Icônes des blocs dont le modèle a été tourné après validation de leur vue (degrés autour de la verticale) : les atmosphériques,
# retournés de 180° sans retouche (THRUSTER_DAMAGE_DESIGN §4.1, lot C). Les vues de l'objet tournent d'autant pour montrer
# exactement l'objet validé d'avant (hélice et lèvre vers le joueur, pas le dos rond) : voir item_display.
ITEM_TURN = {"atmospheric_thruster": 180, "large_atmospheric_thruster": 180}


def item_display(size, turn=0):
    """Vues de l'objet : celles de block/block mises à l'échelle (1/s_max ; icône et cadre : gui_scale) ; {@code turn} : demi-tour
    (ou quart) des éléments autour de la verticale passant par le centre de l'objet, compensé dans chaque vue. Le jeu applique
    T · Rx·Ry·Rz · S autour du centre : avec Rz nulle, ajouter {@code turn} à Ry revient à tourner les éléments de −turn d'abord,
    la vue est la même au pixel près (main gauche comprise : le jeu y oppose Ry). Les vues sans transformation (tête, étagère :
    objet posé tel quel) reçoivent la rotation seule."""
    display = copy.deepcopy(BLOCK_DISPLAY)
    k = 1.0 / max(size)
    k_gui = gui_scale(tuple(size))
    for name, view in display.items():
        factor = k_gui if name in ("gui", "fixed") else k
        view["scale"] = [round(s * factor, 5) for s in view["scale"]]
    if turn % 360:
        if turn % 90:
            raise ValueError("demi-tour d'icône de %r° : un multiple de 90° seulement" % turn)
        for name, view in display.items():
            if view["rotation"][2] != 0:
                raise ValueError("vue %s tournée autour de z : le demi-tour d'icône n'y serait pas exact" % name)
            view["rotation"][1] = (view["rotation"][1] + turn) % 360
        for name in ("head", "on_shelf"):
            display[name] = {"rotation": [0, turn % 360, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]}
    return display


def gui_scale(size):
    """Facteur d'échelle de l'icône (vue gui de block/block : x 30°, y 225°) pour que le bloc entier tienne dans la case comme un
    cube : largeur projetée (sx + sz)·cos 45° et hauteur sy·cos 30° + (sx + sz)·cos 45°·sin 30°, rapportées à celles d'un cube."""
    sx, sy, sz = size
    width = 2.0 / (sx + sz)
    height = (math.cos(math.radians(30)) + math.sqrt(0.5) * 2 * 0.5) / (sy * math.cos(math.radians(30)) + (sx + sz) * math.sqrt(0.5) * 0.5)
    return min(1.0, width, height)


def _cell_template(block, cell, suffix, models):
    """Gabarit de la case dans l'état de suffixe {@code suffix} : sa variante si elle existe, sinon le gabarit de base."""
    if suffix:
        variant = template_path(block, cell, suffix, models=models)
        if os.path.isfile(variant):
            return variant
    return template_path(block, cell, models=models)


def composite(block, footprint, models=MODELS, suffix="", attached=()):
    """Icône composite (cases assemblées) ; {@code suffix} : état visible montré (variantes des cases qui en ont) ;
    {@code attached} : gabarits de pièces mobiles ajoutés, repère de la case centrale d'un bloc de 3 × 3 × 3 cases."""
    if attached and tuple(footprint.size) != (3, 3, 3):
        raise ValueError("pièces ajoutées à l'icône : bloc de 3 × 3 × 3 cases seulement")
    if max(footprint.size) > 3:
        raise ValueError("bloc de plus de 3 cases dans une dimension : l'icône est une maquette au 1/2 écrite à la main")
    elements = []
    textures = {}
    for cell in footprint.cells():
        if footprint.interior(cell):
            continue
        with open(_cell_template(block, cell, suffix, models), "r", encoding="utf-8") as fh:
            model = json.load(fh)
        textures.update({k: v for k, v in model.get("textures", {}).items() if k != "particle"})
        offset = [16 * cell[a] - 8 * (footprint.size[a] - 1) for a in range(3)]
        for el in model.get("elements", []):
            el = copy.deepcopy(el)
            el["from"] = [el["from"][a] + offset[a] for a in range(3)]
            el["to"] = [el["to"][a] + offset[a] for a in range(3)]
            if el.get("rotation"):
                origin = el["rotation"].get("origin", [8, 8, 8])
                el["rotation"]["origin"] = [origin[a] + offset[a] for a in range(3)]
                if out_of_game_bounds(el["from"] + el["to"]) and not el["rotation"].get("rescale"):
                    frm, to, origin = recentred(el["from"], el["to"], el["rotation"])
                    el["from"], el["to"] = [_clean(v) for v in frm], [_clean(v) for v in to]
                    el["rotation"]["origin"] = [_clean(v) for v in origin]
            if out_of_game_bounds(el["from"] + el["to"]):
                raise ValueError("icône composite de %s : %s sort de [−16, 32] (limite du moteur)" % (block, el.get("name", "élément")))
            for face in el.get("faces", {}).values():
                face.pop("cullface", None)
            elements.append(el)
    for name in attached:
        with open(os.path.join(models, name + ".json"), "r", encoding="utf-8") as fh:
            elements.extend(json.load(fh)["elements"])
    display = item_display(footprint.size, ITEM_TURN.get(block, 0))
    out = {"__comment": "Icône composite de %s, générée par tools/multicell_models.py item (ne pas modifier à la main)." % block,
           "display": display, "elements": elements}
    if textures:
        out["textures"] = textures
    return out


def write_json(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(data, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")


# --------------------------------------------------------------------------------------
# Gabarits et texture de débogage
# --------------------------------------------------------------------------------------
DEBUG_TILE = 16         # px par tuile dans la texture de 256 px ; 1 unité d'uv = 16 px
DEBUG_FRONT = 64        # tuiles 64.. : face avant (ambre)
DEBUG_TOP = 128         # tuiles 128.. : dessus, flèche vers l'avant

DIGITS = {
    "0": ("###", "#.#", "#.#", "#.#", "###"), "1": (".#.", "##.", ".#.", ".#.", "###"),
    "2": ("###", "..#", "###", "#..", "###"), "3": ("###", "..#", "###", "..#", "###"),
    "4": ("#.#", "#.#", "###", "..#", "..#"), "5": ("###", "#..", "###", "..#", "###"),
    "6": ("###", "#..", "###", "#.#", "###"), "7": ("###", "..#", ".#.", ".#.", ".#."),
    "8": ("###", "#.#", "###", "#.#", "###"), "9": ("###", "#.#", "###", "..#", "###"),
}


def debug_uv(tile):
    u, v = tile % 16, tile // 16
    return [u, v, u + 1, v + 1]


def debug_templates(block, footprint, slabs=(), state=None, visual=None):
    """Gabarits {nom de fichier: modèle} des cases du bloc de test ; {@code state} = (propriété, [repos, v1, ...]) : variantes
    d'état des cases {@code visual} (défaut : toutes les cases non intérieures), même cube à light_emission croissante."""
    out = {}
    if state is not None:
        for cell in visual or ():
            if not footprint.inside(cell) or footprint.interior(cell):
                raise ValueError("case visuelle %s : hors de l'empreinte, absente ou intérieure (aucun gabarit)" % cell_name(cell))
    for cell in slabs:
        if footprint.in_box(cell) and not footprint.inside(cell):
            raise ValueError("demi-dalle %s : case absente (aucun gabarit)" % cell_name(cell))
    for cell in footprint.cells():
        if footprint.interior(cell):
            continue
        part = footprint.part(cell)
        slab = cell in slabs
        top = 8 if slab else 16
        faces = {}
        for d in footprint.envelope(cell):
            if slab and d == "up":
                continue
            tile = part + (DEBUG_FRONT if d == "north" else DEBUG_TOP if d == "up" else 0)
            faces[d] = {"uv": debug_uv(tile), "texture": "#debug", "cullface": d}
        if slab:
            faces["up"] = {"uv": debug_uv(part + DEBUG_TOP), "texture": "#debug"}
        model = {"__comment": "Gabarit de débogage (tools/multicell_models.py debug) : case %s, indice %d." % (cell_name(cell), part),
                 "textures": {"particle": "#debug"},
                 "elements": [{"from": [0, 0, 0], "to": [16, top, 16], "faces": faces}]}
        out["template_%s_%s.json" % (block, cell_name(cell))] = model
        if slab:
            frame = copy.deepcopy(model)
            frame["__comment"] = "Squelette de la case %s à collision réduite (demi-dalle)." % cell_name(cell)
            for face in frame["elements"][0]["faces"].values():
                face["uv"] = [0, 0, 16, 16]
            out["template_%s_%s_frame.json" % (block, cell_name(cell))] = frame
        if state is None or (visual and cell not in visual):
            continue
        prop, values = state
        for rank, value in enumerate(values[1:], start=1):
            variant = copy.deepcopy(model)
            variant["__comment"] = ("Gabarit provisoire (tools/multicell_models.py debug) : case %s, indice %d, état %s=%s."
                                    % (cell_name(cell), part, prop, state_text(value)))
            for el in variant["elements"]:
                el["light_emission"] = round(15 * rank / (len(values) - 1))
            out["template_%s_%s%s.json" % (block, cell_name(cell), state_suffix(prop, value))] = variant
    return out


def parse_state_values(text):
    """« propriété=repos,v1,... » de --state (check --debug, debug) -> (propriété, [repos, v1, ...]) ; valeurs écrites comme le jeu."""
    prop, _, values = (text or "").partition("=")
    values = [v for v in values.split(",") if v]
    if not prop or len(values) < 2 or len(set(values)) != len(values):
        raise SystemExit("--state %r : propriété=repos,v1,... attendu (au moins deux valeurs distinctes)" % text)
    return prop, values


def debug_texture():
    from PIL import Image
    size = 16 * DEBUG_TILE
    im = Image.new("RGBA", (size, size), (0, 0, 0, 255))
    px = im.load()
    variants = (
        ((96, 104, 118), (20, 22, 30), (214, 219, 224)),     # côtés : acier, chiffres clairs
        ((230, 158, 32), (150, 90, 18), (16, 18, 25)),       # avant : ambre, chiffres encre
        ((62, 160, 200), (18, 84, 138), (240, 250, 255)),    # dessus : bleu, flèche vers l'avant
    )
    for variant, (fill, edge, ink) in enumerate(variants):
        for part in range(64):
            tile = part + 64 * variant
            ox, oy = (tile % 16) * DEBUG_TILE, (tile // 16) * DEBUG_TILE
            for y in range(DEBUG_TILE):
                for x in range(DEBUG_TILE):
                    border = x == 0 or y == 0 or x == DEBUG_TILE - 1 or y == DEBUG_TILE - 1
                    px[ox + x, oy + y] = edge + (255,) if border else fill + (255,)
            text = "%02d" % part
            top = 4 if variant == 2 else 3
            for n, ch in enumerate(text):
                for j, row in enumerate(DIGITS[ch]):
                    for i, c in enumerate(row):
                        if c == "#":
                            for dy in range(2):
                                for dx in range(2):
                                    px[ox + 1 + 8 * n + 2 * i + dx, oy + top + 2 * j + dy] = ink + (255,)
            if variant == 2:
                # Flèche vers le haut de l'image = vers l'avant (dessus : haut de l'image = nord du modèle).
                for dx in range(-2, 2):
                    px[ox + 8 + dx, oy + 2] = ink + (255,)
                px[ox + 7, oy + 1] = ink + (255,)
                px[ox + 8, oy + 1] = ink + (255,)
    return im


# --------------------------------------------------------------------------------------
# Découpe d'une maquette dessinée d'un tenant (grand bloc) en gabarits par case
# --------------------------------------------------------------------------------------
MAQUETTES = os.path.join(HERE, "maquettes")


def face_uv_proj(frm, to, d):
    """uv projetée (GUIDE §1) d'une face d'un élément en coordonnées locales de sa case."""
    if d == "north":
        return [16 - to[0], 16 - to[1], 16 - frm[0], 16 - frm[1]]
    if d == "south":
        return [frm[0], 16 - to[1], to[0], 16 - frm[1]]
    if d == "east":
        return [16 - to[2], 16 - to[1], 16 - frm[2], 16 - frm[1]]
    if d == "west":
        return [frm[2], 16 - to[1], to[2], 16 - frm[1]]
    if d == "up":
        return [frm[0], frm[2], to[0], to[2]]
    return [frm[0], 16 - to[2], to[0], 16 - frm[2]]


def screen_corners(frm, to, d):
    """(P00, P10, P01) : coins haut-gauche, haut-droit, bas-gauche de la face vue de l'extérieur (sens des uv)."""
    x0, y0, z0 = frm
    x1, y1, z1 = to
    return {
        "north": ((x1, y1, z0), (x0, y1, z0), (x1, y0, z0)),
        "south": ((x0, y1, z1), (x1, y1, z1), (x0, y0, z1)),
        "west": ((x0, y1, z0), (x0, y1, z1), (x0, y0, z0)),
        "east": ((x1, y1, z1), (x1, y1, z0), (x1, y0, z1)),
        "up": ((x0, y1, z0), (x1, y1, z0), (x0, y1, z1)),
        "down": ((x0, y0, z1), (x1, y0, z1), (x0, y0, z0)),
    }[d]


def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _dot3(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def window_uv(uv, rotation, s0, s1, t0, t1):
    """Fenêtre de la zone {@code uv} (rotation de face comprise) qui couvre la portion [s0, s1] × [t0, t1] de la face (s : de
    gauche à droite, t : de haut en bas, vus de l'extérieur, dans [0, 1]). La rotation tourne la texture dans le sens horaire."""
    u0, v0, u1, v1 = uv
    du, dv = u1 - u0, v1 - v0
    r = (rotation // 90) % 4
    if r == 0:
        return [u0 + s0 * du, v0 + t0 * dv, u0 + s1 * du, v0 + t1 * dv]
    if r == 1:
        return [u0 + t0 * du, v1 - s1 * dv, u0 + t1 * du, v1 - s0 * dv]
    if r == 2:
        return [u1 - s1 * du, v1 - t1 * dv, u1 - s0 * du, v1 - t0 * dv]
    return [u1 - t1 * du, v0 + s0 * dv, u1 - t0 * du, v0 + s1 * dv]


def _clean(v):
    r = round(v, 4)
    return int(r) if r == int(r) else r


# Clés de face lues par split et half_item ; les autres (tintindex…) sont recopiées telles quelles.
FACE_KEYS = ("uv", "texture", "rotation", "cullface", "item_uv")


def _require_origin(el, name):
    rot = el.get("rotation")
    if rot and "origin" not in rot:
        raise ValueError("%s : élément tourné sans « origin » (dans une maquette, le centre de la case n'a pas de sens)" % name)


def _hidden_beyond(elements, index, axis, sign, plane, rect):
    """Le rectangle {@code rect} ((a0, a1), (b0, b1)) du plan {@code plane} est-il entièrement couvert, du côté {@code sign}, par
    d'autres éléments non tournés de la maquette (échantillons au quart de pixel) ?"""
    others = [a for a in range(3) if a != axis]
    probe = plane + sign * 0.125
    cover = [e for i, e in enumerate(elements) if i != index and not e.get("rotation")
             and e["from"][axis] < probe < e["to"][axis]]
    (a0, a1), (b0, b1) = rect
    steps_a = max(1, int(round((a1 - a0) * 4)))
    steps_b = max(1, int(round((b1 - b0) * 4)))
    for ia in range(steps_a):
        u = a0 + (ia + 0.5) * (a1 - a0) / steps_a
        for ib in range(steps_b):
            v = b0 + (ib + 0.5) * (b1 - b0) / steps_b
            if not any(e["from"][others[0]] <= u <= e["to"][others[0]] and e["from"][others[1]] <= v <= e["to"][others[1]] for e in cover):
                return False
    return True


def split(maquette, value=None, absent=()):
    """Gabarits par case {case: modèle} d'une maquette {block, size, particle, elements} en coordonnées du bloc entier ;
    {@code absent} : cases absentes de la boîte (empreinte creuse, --absent ; défaut : la clé « absent » de la maquette, voir
    {@link resolve_absent}), sans gabarit, où aucun élément n'entre ni ne déborde, même en diagonale par une arête ou un coin.

    Chaque élément non tourné est coupé aux plans des joints ; une face n'est gardée que dans la case où elle se trouve vraiment (les
    faces de coupe et les faces posées sur un joint interne disparaissent) ; cullface posé d'office sur les faces de l'enveloppe ; uv
    « proj » recalculée dans le repère local, uv explicite découpée en fenêtres contiguës (raccord exact au joint) ; clés de face
    inconnues (tintindex…) recopiées. Erreurs : élément plat (épaisseur nulle), face posée sur un joint interne qu'aucun élément ne
    couvre de l'autre côté (elle serait visible et le joint ne peut pas la porter), élément tourné sans « origin », qui sort de
    l'emprise ou déborde de plus de 4 px de la case du milieu de ses coins tournés (GUIDE §4.2), uv « proj » d'un élément tourné
    dont la boîte sort de sa case. Un élément tourné (mono-axe ou forme d'Euler, {@link rotation_steps}) n'est jamais coupé et
    garde sa rotation telle quelle, origine ramenée dans sa case ; si sa boîte locale sort de [−16, 32], elle est recentrée sur son
    centre tourné ({@link recentred}). Clé racine « ambientocclusion »: false recopiée dans chaque gabarit.

    État visible (clé « state ») : seuls les éléments présents dans l'état {@code value} (défaut : le repos) sont découpés ; un
    élément à « when » n'existe que dans les valeurs listées. Voir {@link split_states}.
    """
    footprint = Footprint(*maquette["size"], absent=resolve_absent(absent, maquette))
    particle = maquette.get("particle", "panel")
    state = maquette_state(maquette)
    if state is not None and value is None:
        value = state[1][0]
    elements = [el for index, el in enumerate(maquette["elements"]) if _present(el, state, value, el.get("name", "#%d" % index))]
    cells = {cell: [] for cell in footprint.cells()}
    for index, el in enumerate(elements):
        name = el.get("name", "#%d" % index)
        frm, to = el["from"], el["to"]
        rot = el.get("rotation")
        _require_origin(el, name)
        if not rot and any(to[a] - frm[a] <= EPS for a in range(3)):
            raise ValueError("%s : élément plat (épaisseur nulle) : split ne le prend pas en charge" % name)
        if rot:
            pts = list(corners(el))
            # Case : celle du milieu de la boîte des coins tournés (une pale d'hélice décrite le long d'un axe passant par un joint
            # tombe, une fois tournée, d'un seul côté de ce joint).
            center = [(min(p[a] for p in pts) + max(p[a] for p in pts)) / 2.0 for a in range(3)]
            cell = tuple(int(center[a] // 16) for a in range(3))
            lo = [16 * cell[a] for a in range(3)]
            size = [16 * footprint.size[a] for a in range(3)]
            over = max([lo[a] - p[a] for p in pts for a in range(3)] + [p[a] - lo[a] - 16 for p in pts for a in range(3)])
            if footprint.in_box(cell) and not footprint.inside(cell):
                raise ValueError("%s : élément tourné centré dans la case absente %s" % (name, cell_name(cell)))
            if not footprint.inside(cell) or any(p[a] < -EPS or p[a] > size[a] + EPS for p in pts for a in range(3)):
                raise ValueError("%s : élément tourné qui sort de l'emprise du bloc (coins tournés)" % name)
            if over > MAX_OVERHANG + EPS:
                raise ValueError("%s : élément tourné qui déborde de %.2f px de sa case %s (4 px au plus dans l'emprise, GUIDE §4.2)"
                                 % (name, over, cell_name(cell)))
            for p in pts:
                # Case d'arrivée du coin sur les trois axes à la fois (débord en diagonale par une arête ou un coin compris).
                n = corner_cell([p[a] - lo[a] for a in range(3)], cell)
                if not footprint.inside(n):
                    raise ValueError("%s : élément tourné qui déborde dans la case absente %s (coins tournés)" % (name, cell_name(n)))
            entered = entered_absent_cell(el, footprint)
            if entered is not None:
                raise ValueError("%s : élément tourné qui traverse la case absente %s (volume tourné, coins dehors)"
                                 % (name, cell_name(entered)))
            pieces = [(cell, frm, to)]
        else:
            ranges = []
            for a in range(3):
                first = int(frm[a] // 16)
                last = int(math.ceil(to[a] / 16.0)) - 1
                ranges.append(range(first, max(first, last) + 1))
            pieces = []
            for i in ranges[0]:
                for j in ranges[1]:
                    for k in ranges[2]:
                        cell = (i, j, k)
                        pf = [max(frm[a], 16 * cell[a]) for a in range(3)]
                        pt = [min(to[a], 16 * cell[a] + 16) for a in range(3)]
                        if any(pt[a] - pf[a] <= EPS for a in range(3)):
                            continue
                        if footprint.in_box(cell) and not footprint.inside(cell):
                            raise ValueError("%s : entre dans la case absente %s" % (name, cell_name(cell)))
                        if not footprint.inside(cell):
                            raise ValueError("%s : déborde de l'emprise du bloc (case %s)" % (name, cell))
                        pieces.append((cell, pf, pt))
        for cell, pf, pt in pieces:
            off = [16 * cell[a] for a in range(3)]
            faces = {}
            for d, spec in el.get("faces", {}).items():
                axis, sign = AXIS[d]
                plane = pt[axis] if sign > 0 else pf[axis]
                full_plane = to[axis] if sign > 0 else frm[axis]
                if not rot and abs(plane - full_plane) > EPS:
                    continue                                    # face de coupe
                local_plane = plane - off[axis]
                on_boundary = abs(local_plane - (16 if sign > 0 else 0)) <= EPS
                if not rot and on_boundary and footprint.inside(footprint.neighbour(cell, d)):
                    # Posée sur un joint interne : retirée si un élément la couvre de l'autre côté, sinon erreur (elle serait visible).
                    rect = face_rect({"from": pf, "to": pt}, d)
                    if not _hidden_beyond(elements, index, axis, sign, plane, rect):
                        raise ValueError("%s/%s : face posée sur le joint interne %s = %s, visible de l'autre côté : faire chevaucher "
                                         "le joint à l'élément ou retirer la face" % (name, d, "xyz"[axis], _clean(plane)))
                    continue
                lf = [pf[a] - off[a] for a in range(3)]
                lt = [pt[a] - off[a] for a in range(3)]
                uv = spec.get("uv", "proj")
                if uv == "proj":
                    if rot and any(v < -EPS or v > 16 + EPS for v in lf + lt):
                        raise ValueError("%s/%s : uv « proj » sur un élément tourné dont la boîte sort de sa case (uv hors de [0, 16]) : "
                                         "lui donner des uv explicites" % (name, d))
                    face_uv = face_uv_proj(lf, lt, d)
                else:
                    if rot:
                        face_uv = list(uv)
                    else:
                        p00, p10, p01 = screen_corners(frm, to, d)
                        q00, q10, q01 = screen_corners(pf, pt, d)
                        es, et = _sub(p10, p00), _sub(p01, p00)
                        ws, wt = _dot3(es, es), _dot3(et, et)
                        s0, s1 = _dot3(_sub(q00, p00), es) / ws, _dot3(_sub(q10, p00), es) / ws
                        t0, t1 = _dot3(_sub(q00, p00), et) / wt, _dot3(_sub(q01, p00), et) / wt
                        face_uv = window_uv(uv, spec.get("rotation", 0), s0, s1, t0, t1)
                face = {"uv": [_clean(v) for v in face_uv], "texture": spec["texture"]}
                if spec.get("rotation"):
                    face["rotation"] = spec["rotation"]
                face.update({k: v for k, v in spec.items() if k not in FACE_KEYS})
                if not rot and on_boundary and not footprint.inside(footprint.neighbour(cell, d)) and spec.get("cullface", True):
                    face["cullface"] = d
                faces[d] = face
            if not faces:
                continue
            origin = rot["origin"] if rot else None
            if rot and not rot.get("rescale") and out_of_game_bounds([v - o for v, o in zip(pf + pt, off + off)]):
                pf, pt, origin = recentred(pf, pt, rot)       # boîte locale hors de [−16, 32] : même géométrie, décrite autrement
            piece = {"name": "%s [%s]" % (name, cell_name(cell)), "from": [_clean(v - o) for v, o in zip(pf, off)],
                     "to": [_clean(v - o) for v, o in zip(pt, off)]}
            if rot:
                piece["rotation"] = dict(rot, origin=[_clean(origin[a] - off[a]) for a in range(3)])
            for key in ("light_emission", "shade"):
                if key in el:
                    piece[key] = el[key]
            piece["faces"] = faces
            cells[cell].append(piece)
    out = {}
    block = maquette["block"]
    where = "" if state is None or state_text(value) == state_text(state[1][0]) else ", état %s=%s" % (state[0], state_text(value))
    for cell, elements in cells.items():
        if footprint.interior(cell):
            if elements:
                raise ValueError("case intérieure %s : la maquette y met des éléments" % cell_name(cell))
            continue
        model = {"__comment": "Gabarit de la case %s de %s%s, découpé par tools/multicell_models.py split depuis tools/maquettes/%s.json "
                              "(ne pas modifier à la main)." % (cell_name(cell), block, where, block),
                 "textures": {"particle": "#" + particle}, "elements": elements}
        if maquette.get("ambientocclusion") is False:
            # Sans occlusion ambiante : sur un grand bloc, les faces en retrait de l'enveloppe sont entourées de cases du même bloc
            # (collision pleine) que l'occlusion ambiante du jeu compte comme opaques ; elles sortaient presque noires (GUIDE §11.5).
            model = dict(model, ambientocclusion=False)
        out[cell] = model
    return out


def split_states(maquette, absent=()):
    """Tous les gabarits d'une maquette : {suffixe: {case: modèle}}. Suffixe "" : le repos (toutes les cases présentes, comme
    {@link split}) ; pour chaque autre valeur de l'état visible, suffixe _<propriété>_<valeur> et seulement les cases dont le modèle
    diffère du repos (les autres gardent le gabarit de base dans cet état). Sans état visible : le seul repos."""
    rest = split(maquette, absent=absent)
    out = {"": rest}
    state = maquette_state(maquette)
    if state is None:
        return out
    prop, values = state
    for value in values[1:]:
        variant = split(maquette, value, absent=absent)
        changed = {cell: model for cell, model in variant.items() if model["elements"] != rest[cell]["elements"]}
        out[state_suffix(prop, value)] = changed
    return out


def half_item(maquette, value=None, absent=()):
    """Maquette au 1/2 pour l'icône d'un bloc de plus de 3 cases : coordonnées divisées par deux, centrées dans la case de l'objet
    (dans [−16, 32]) ; uv explicites gardées (texture serrée), uv « proj » remplacées par la tuile entière ; une face peut donner
    une « item_uv » propre à l'icône (une zone vive que la réduction ternirait, par exemple) ; affichages de block/block mis à
    l'échelle (icône : le bloc tient dans la case). Erreur si un élément sort de [−16, 32] (limite du moteur) ou si un élément tourné
    n'a pas d'« origin ». État visible : les éléments de l'état {@code value} (défaut : le repos). Empreinte creuse ({@code absent},
    défaut : la clé « absent » de la maquette) : l'icône dessine la maquette telle quelle, la case absente vide ; un élément qui y
    entre (même en diagonale) est une erreur, comme pour split."""
    size = maquette["size"]
    footprint = Footprint(*size, absent=resolve_absent(absent, maquette))
    half = [8.0 * s for s in size]
    shift = [8.0 - h / 2.0 for h in half]
    state = maquette_state(maquette)
    if state is not None and value is None:
        value = state[1][0]
    elements = []
    for index, el in enumerate(maquette["elements"]):
        name = el.get("name", "#%d" % index)
        if not _present(el, state, value, name):
            continue
        _require_origin(el, name)
        entered = entered_absent_cell(el, footprint)
        if entered is not None:
            raise ValueError("%s : entre dans la case absente %s (icône au 1/2)" % (name, cell_name(entered)))
        frm = [_clean(el["from"][a] / 2.0 + shift[a]) for a in range(3)]
        to = [_clean(el["to"][a] / 2.0 + shift[a]) for a in range(3)]
        item = {"name": el.get("name", ""), "from": frm, "to": to}
        if el.get("rotation"):
            rot = dict(el["rotation"])
            rot["origin"] = [_clean(rot["origin"][a] / 2.0 + shift[a]) for a in range(3)]
            item["rotation"] = rot
            if out_of_game_bounds(frm + to) and not rot.get("rescale"):
                frm, to, origin = recentred(frm, to, rot)
                item["from"], item["to"] = [_clean(v) for v in frm], [_clean(v) for v in to]
                rot["origin"] = [_clean(v) for v in origin]
        if out_of_game_bounds(item["from"] + item["to"]):
            raise ValueError("%s : from/to hors de [−16, 32] dans l'icône au 1/2" % name)
        for p in list(corners(item)):
            if any(c < -16 - EPS or c > 32 + EPS for c in p):
                raise ValueError("%s : sort de [−16, 32] dans l'icône au 1/2 (%s)" % (name, ", ".join("%.2f" % c for c in p)))
        for key in ("light_emission", "shade"):
            if key in el:
                item[key] = el[key]
        faces = {}
        for d, spec in el.get("faces", {}).items():
            uv = spec.get("item_uv", spec.get("uv", "proj"))
            face = {"uv": [0, 0, 16, 16] if uv == "proj" else list(uv), "texture": spec["texture"]}
            if spec.get("rotation"):
                face["rotation"] = spec["rotation"]
            face.update({k: v for k, v in spec.items() if k not in FACE_KEYS})
            faces[d] = face
        item["faces"] = faces
        elements.append(item)
    display = item_display([h / 16.0 for h in half], ITEM_TURN.get(maquette["block"], 0))
    return {"__comment": "Icône de %s : maquette au 1/2 tirée de tools/maquettes/%s.json par tools/multicell_models.py item "
                         "(ne pas modifier à la main)." % (maquette["block"], maquette["block"]),
            "textures": {"particle": "#" + maquette.get("particle", "panel")}, "display": display, "elements": elements}


def load_maquette(block, maquettes=MAQUETTES):
    path = os.path.join(maquettes, block + ".json")
    if not os.path.isfile(path):
        return None
    with open(path, "r", encoding="utf-8") as fh:
        return json.load(fh)


def refuse_obsolete(block, maquette):
    """Arrête si la maquette est marquée « obsolete » (périmée : d'une autre taille que le bloc, par exemple) : ses gabarits
    écraseraient ceux du bloc actuel."""
    reason = maquette.get("obsolete") if maquette else None
    if reason:
        raise SystemExit("maquette obsolète, rien n'est écrit : %s.json (%s)" % (block, reason))


# --------------------------------------------------------------------------------------
# Trous : lancer de rayons sur le bloc assemblé
# --------------------------------------------------------------------------------------
HOLE_DIRECTIONS = 48          # directions de vue (sphère de Fibonacci, aucune parallèle à un axe)
HOLE_SPACING = 0.5            # pas de la grille de rayons (px) ; 0,75 au-delà de 3 cases de diagonale
HOLE_DEPTH = 0.05             # traversée minimale d'un volume (px) : un rayon rasant n'est pas un trou
HOLE_TOLERANCE = 1e-3         # entrée et face avant confondues (px de paramètre)
NORMAL_VECTORS = {"north": (0, 0, -1), "south": (0, 0, 1), "west": (-1, 0, 0), "east": (1, 0, 0), "up": (0, 1, 0), "down": (0, -1, 0)}


def _axis_matrix(axis, angle):
    """Matrice 3 × 3 (lignes) de la rotation directe de {@code angle} degrés autour de l'axe {@code axis}."""
    a = math.radians(angle)
    c, s = math.cos(a), math.sin(a)
    if axis == "x":
        return ((1.0, 0.0, 0.0), (0.0, c, -s), (0.0, s, c))
    if axis == "y":
        return ((c, 0.0, s), (0.0, 1.0, 0.0), (-s, 0.0, c))
    return ((c, -s, 0.0), (s, c, 0.0), (0.0, 0.0, 1.0))


def _rotation_matrix(rot):
    """Matrice 3 × 3 (lignes) de la rotation d'élément {@code rot} (même sens que {@link rotate}) : celle de son axe, ou le
    produit Rz·Ry·Rx de la forme d'Euler ({@link rotation_steps})."""
    steps = rotation_steps(rot)
    if not steps:
        return ((1.0, 0.0, 0.0), (0.0, 1.0, 0.0), (0.0, 0.0, 1.0))
    m = _axis_matrix(*steps[0])
    for axis, angle in steps[1:]:
        r = _axis_matrix(axis, angle)
        m = tuple(tuple(sum(r[i][k] * m[k][j] for k in range(3)) for j in range(3)) for i in range(3))
    return m


def assembled_elements(block, footprint, models=MODELS, suffix=""):
    """Éléments de tous les gabarits du bloc, en coordonnées du bloc entier (origines de rotation comprises) ; {@code suffix} : état
    visible (variantes des cases qui en ont, gabarit de base ailleurs)."""
    out = []
    for cell in footprint.cells():
        path = _cell_template(block, cell, suffix, models)
        if footprint.interior(cell) or not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as fh:
            model = json.load(fh)
        off = [16 * cell[a] for a in range(3)]
        for el in model.get("elements", []):
            el = copy.deepcopy(el)
            el["from"] = [el["from"][a] + off[a] for a in range(3)]
            el["to"] = [el["to"][a] + off[a] for a in range(3)]
            if el.get("rotation"):
                origin = el["rotation"].get("origin", [8, 8, 8])
                el["rotation"]["origin"] = [origin[a] + off[a] for a in range(3)]
            el.setdefault("name", "#%d" % len(out))
            el["name"] = "%s (case %s)" % (el["name"], cell_name(cell))
            out.append(el)
    return out


def find_holes(elements, size, directions=HOLE_DIRECTIONS, spacing=None):
    """Trous d'un modèle : rayons venus de l'extérieur qui entrent dans le volume d'un élément (traversé sur plus de
    {@link HOLE_DEPTH}) avant d'avoir rencontré une face tournée vers eux. Une face omise parce que « cachée » qui ne l'est pas
    (élément tourné qui découvre un coin, voisin absent) laisse voir l'envers des faces de derrière, ou le fond. Renvoie une liste
    de (nom de l'élément, direction, point d'entrée), au plus un par élément."""
    import numpy as np
    size = [16.0 * s for s in size]
    center = np.array([s / 2.0 for s in size])
    radius = 0.5 * math.sqrt(sum(s * s for s in size)) + 2.0
    if spacing is None:
        spacing = HOLE_SPACING if radius <= 30.0 else 0.75
    faces = []
    for el in elements:
        rot = el.get("rotation")
        m = np.array(_rotation_matrix(rot))
        origin = np.array(rot["origin"] if rot else (0.0, 0.0, 0.0), dtype=float)
        for d in el.get("faces", {}):
            p00, p10, p01 = (np.array(p, dtype=float) for p in screen_corners(el["from"], el["to"], d))
            if rot:
                p00, p10, p01 = (m @ (p - origin) + origin for p in (p00, p10, p01))
            normal = np.array(NORMAL_VECTORS[d], dtype=float)
            if rot:
                normal = m @ normal
            faces.append((p00, p10 - p00, p01 - p00, normal))
    volumes = []
    for el in elements:
        rot = el.get("rotation")
        m = np.array(_rotation_matrix(rot))
        origin = np.array(rot["origin"] if rot else (0.0, 0.0, 0.0), dtype=float)
        volumes.append((el.get("name", "?"), m, origin, np.array(el["from"], dtype=float), np.array(el["to"], dtype=float)))
    found = {}
    golden = math.pi * (3.0 - math.sqrt(5.0))
    steps = int(2 * radius / spacing) + 1
    grid = (np.arange(steps) + 0.371) * spacing - radius
    gu, gv = np.meshgrid(grid, grid)
    gu, gv = gu.ravel(), gv.ravel()
    for k in range(directions):
        z = 1.0 - (k + 0.5) * 2.0 / directions
        r = math.sqrt(max(0.0, 1.0 - z * z))
        d = np.array([math.cos(golden * k) * r, z, math.sin(golden * k) * r])
        helper = np.array([0.0, 1.0, 0.0]) if abs(d[1]) < 0.9 else np.array([1.0, 0.0, 0.0])
        u = np.cross(d, helper)
        u /= np.linalg.norm(u)
        v = np.cross(d, u)
        origins = center - d * (radius + 1.0) + np.outer(gu, u) + np.outer(gv, v)
        t_face = np.full(len(origins), np.inf)
        for p00, e1, e2, normal in faces:
            denom = float(normal @ d)
            if denom >= -1e-9:
                continue                                     # face vue de dos ou par la tranche
            t = ((p00 - origins) @ normal) / denom
            hit = origins + np.outer(t, d) - p00
            s = hit @ e1 / float(e1 @ e1)
            w = hit @ e2 / float(e2 @ e2)
            ok = (t > 0) & (s >= -1e-6) & (s <= 1 + 1e-6) & (w >= -1e-6) & (w <= 1 + 1e-6)
            t_face = np.where(ok & (t < t_face), t, t_face)
        for name, m, origin, lo, hi in volumes:
            if name in found:
                continue
            local_o = (origins - origin) @ m + origin           # rotation inverse (m orthogonale : m⁻¹ = mᵀ)
            local_d = m.T @ d
            with np.errstate(divide="ignore", invalid="ignore"):
                t1 = (lo - local_o) / local_d
                t2 = (hi - local_o) / local_d
            near = np.where(np.isnan(t1), -np.inf, np.minimum(t1, t2))
            far = np.where(np.isnan(t2), np.inf, np.maximum(t1, t2))
            # Axe parallèle au rayon : dedans sur toute la longueur, ou jamais.
            parallel = np.abs(local_d) < 1e-12
            inside_slab = (local_o >= lo) & (local_o <= hi)
            near = np.where(parallel, np.where(inside_slab, -np.inf, np.inf), near)
            far = np.where(parallel, np.where(inside_slab, np.inf, -np.inf), far)
            t_near = near.max(axis=1)
            t_far = far.min(axis=1)
            enter = np.maximum(t_near, 0.0)
            through = (t_far - enter > HOLE_DEPTH) & (enter + HOLE_TOLERANCE < t_face)
            if through.any():
                i = int(np.argmax(through))
                point = origins[i] + d * enter[i]
                found[name] = (name, tuple(round(float(c), 3) for c in d), tuple(round(float(c), 2) for c in point))
    return list(found.values())


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def item_state(maquette, text):
    """(valeur, suffixe) de l'état visible montré par l'icône : « propriété=valeur » de la ligne de commande, sinon la valeur
    « item » de la maquette (défaut : le repos) ; (None, "") sans état visible. Suffixe "" pour le repos (gabarit de base)."""
    state = maquette_state(maquette)
    if not text:
        if state is None:
            return None, ""
        value = maquette_item_value(maquette)
        return value, "" if state_text(value) == state_text(state[1][0]) else state_suffix(state[0], value)
    prop, _, wanted = text.partition("=")
    if state is None or state[0] != prop:
        raise ValueError("--state %s : la maquette ne déclare pas l'état visible « %s »" % (text, prop))
    for value in state[1]:
        if state_text(value) == wanted:
            return value, "" if state_text(value) == state_text(state[1][0]) else state_suffix(prop, value)
    raise ValueError("--state %s : valeur inconnue (valeurs : %s)" % (text, ", ".join(state_text(v) for v in state[1])))


def parse_cells(values):
    cells = []
    for value in values or ():
        parts = [int(v) for v in value.split(",")]
        if len(parts) != 3:
            raise SystemExit("case attendue sous la forme i,j,k : %r" % value)
        cells.append(tuple(parts))
    return tuple(cells)


def absent_of(values, maquette):
    """Cases absentes d'une commande : --absent, sinon la clé « absent » de la maquette ; arrêt lisible si les deux diffèrent ou si
    la clé est mal écrite ({@link resolve_absent})."""
    try:
        return resolve_absent(parse_cells(values), maquette)
    except ValueError as exc:
        raise SystemExit(str(exc))


def footprint_of(size, absent):
    """Empreinte de la ligne de commande (--size, --absent) ; arrêt lisible si elle est invalide."""
    try:
        return Footprint(*size, absent=absent)
    except ValueError as exc:
        raise SystemExit("empreinte invalide : %s" % exc)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Modèles en relief des blocs de plusieurs cases (SpaceCraft).")
    sub = ap.add_subparsers(dest="command", required=True)
    for name in ("check", "item", "debug", "split"):
        p = sub.add_parser(name)
        p.add_argument("block")
        p.add_argument("--size", nargs=3, type=int, required=name != "split", metavar=("X", "Y", "Z"))
        p.add_argument("--maquettes", default=MAQUETTES, help="dossier des maquettes d'un tenant (défaut : tools/maquettes)")
        p.add_argument("--models", default=MODELS, help="dossier des gabarits (défaut : models/block du dépôt)")
        p.add_argument("--absent", action="append", default=[], metavar="I,J,K",
                       help="case absente de la boîte (empreinte creuse), répétable : ni gabarit, ni élément, ni débord")
        if name == "item":
            p.add_argument("--state", default=None, metavar="PROPRIÉTÉ=VALEUR",
                           help="état visible montré par l'icône (variantes de la maquette), défaut : le repos")
            p.add_argument("--with", dest="attached", nargs="*", default=(), metavar="GABARIT",
                           help="gabarits de pièces mobiles ajoutés à l'icône composite (bloc de 3 × 3 × 3 cases)")
            p.add_argument("--half", action="store_true",
                           help="maquette au 1/2 même pour un bloc de 3 cases au plus (icône composite hors de [−16, 32])")
        if name == "check":
            p.add_argument("--roles", default="", help="emplacements propres du bloc, séparés par des virgules")
            p.add_argument("--feature", nargs="*", default=(), help="cases de l'idée forte ou de la façade (budget 100)")
            p.add_argument("--debug", action="store_true", help="gabarits de débogage (uv de tuiles, emplacement #debug)")
            p.add_argument("--quads", type=int, default=None, help="dérogation : budget de quads par case non intérieure")
            p.add_argument("--elements", type=int, default=None, help="dérogation : plafond d'éléments du bloc")
            p.add_argument("--rotor", default=None, metavar="X,Y,R",
                           help="hélice d'un propulseur : axe (x, y) et rayon sur la face avant du bloc entier (px)")
        if name in ("check", "debug"):
            p.add_argument("--state", default=None, metavar="PROPRIÉTÉ=REPOS,V1,...",
                           help="état visible des gabarits de débogage (check : avec --debug, à la place de la maquette)")
        if name == "debug":
            p.add_argument("--slab", nargs="*", default=(), help="cases en demi-dalle basse (collision réduite)")
            p.add_argument("--visual", nargs="*", default=(), help="cases visuelles des variantes d'état (défaut : toutes)")
            p.add_argument("--textures", default=TEXTURES, help="dossier de la texture de débogage")
    args = ap.parse_args(argv)
    if args.command == "check":
        BUDGET_OVERRIDE["quads"] = args.quads
        BUDGET_OVERRIDE["elements"] = args.elements
    if args.command == "split":
        maquette = load_maquette(args.block, args.maquettes)
        if maquette is None:
            raise SystemExit("maquette introuvable : %s.json dans %s" % (args.block, args.maquettes))
        refuse_obsolete(args.block, maquette)
        absent = absent_of(args.absent, maquette)
        footprint = footprint_of(maquette["size"], absent)
        # Gabarit resté d'une case devenue absente (de base, _unlit, _frame, variante) : signalé, jamais retiré d'office (une case
        # absente donnée par erreur ferait sinon disparaître un gabarit écrit à la main) ; rien n'est écrit tant qu'il reste.
        stale = absent_files(args.block, footprint, args.models)
        if stale:
            raise SystemExit("cases absentes %s : gabarits restés d'avant dans %s, rien n'est écrit (le datagen refuserait le bloc) ; "
                             "les retirer à la main (git rm) si la case est bien absente : %s"
                             % (" ".join(cell_name(c) for c in sorted(footprint.absent)), args.models,
                                ", ".join(name for _, name in stale)))
        sets = split_states(maquette, absent)
        templates = sets[""]
        os.makedirs(args.models, exist_ok=True)
        unlit = 0
        for cell, model in templates.items():
            write_json(template_path(args.block, cell, models=args.models), model)
            path = template_path(args.block, cell, "_unlit", models=args.models)
            if any("light_emission" in el or el.get("shade") is False for el in model["elements"]):
                stripped = strip_emission(model)
                stripped["__comment"] = model["__comment"].replace("Gabarit de la case", "Gabarit sans émission de la case")
                write_json(path, stripped)
                unlit += 1
            elif os.path.isfile(path):
                os.remove(path)
        count = sum(len(m["elements"]) for m in templates.values())
        print("%d gabarits (%d éléments, %d _unlit) écrits pour %s" % (len(templates), count, unlit, args.block))
        # Variantes d'état : seulement les cases qui diffèrent du repos ; une variante devenue inutile est retirée, et jamais de
        # _unlit (le palier partiel montre le repos).
        for suffix, variants in sets.items():
            if not suffix:
                continue
            for cell in footprint.cells():
                path = template_path(args.block, cell, suffix, models=args.models)
                if cell in variants:
                    write_json(path, variants[cell])
                elif os.path.isfile(path):
                    os.remove(path)
                stale = template_path(args.block, cell, suffix + "_unlit", models=args.models)
                if os.path.isfile(stale):
                    os.remove(stale)
            print("  état %s : %d variante(s) de case (%d éléments)" % (suffix[1:], len(variants),
                                                                        sum(len(m["elements"]) for m in variants.values())))
        return 0
    if args.command == "check":
        maquette = load_maquette(args.block, args.maquettes)
        footprint = footprint_of(args.size, absent_of(args.absent, maquette))
        roles = [r for r in args.roles.split(",") if r]
        if args.state is not None and not args.debug:
            raise SystemExit("check --state : seulement avec --debug (sinon, l'état visible est celui de la maquette)")
        state = parse_state_values(args.state) if args.state is not None else maquette_state(maquette)
        report = check(args.block, footprint, roles, parse_cells(args.feature), args.debug, args.models, state, parse_rotor(args.rotor))
        print("Contrôle de %s (%s) :" % (args.block, footprint.describe()))
        for line in report.lines:
            print(line)
        for w in report.warnings:
            print("  AVERTISSEMENT : " + w)
        for e in report.errors:
            print("  ERREUR : " + e)
        print("  %s : %d erreur(s), %d avertissement(s)" % ("OK" if not report.errors else "ÉCHEC", len(report.errors), len(report.warnings)))
        return 1 if report.errors else 0
    if args.command == "item":
        maquette = load_maquette(args.block, args.maquettes)
        footprint = footprint_of(args.size, absent_of(args.absent, maquette))
        if args.half and maquette is None:
            raise SystemExit("item --half : maquette introuvable : %s.json dans %s" % (args.block, args.maquettes))
        half = maquette is not None and (args.half or max(footprint.size) > 3)
        if half and args.attached:
            raise SystemExit("item --with : icône composite seulement")
        if half:
            refuse_obsolete(args.block, maquette)
        try:
            value, suffix = item_state(maquette, args.state)
            model = half_item(maquette, value, footprint.absent) if half else composite(args.block, footprint, args.models, suffix, args.attached)
        except ValueError as exc:
            print(str(exc))
            return 2
        path = os.path.join(args.models, "template_%s_item.json" % args.block)
        write_json(path, model)
        print("Icône %s : %s (%d éléments)" % ("au 1/2" if half else "composite", path, len(model["elements"])))
        return 0
    footprint = footprint_of(args.size, parse_cells(args.absent))
    state = parse_state_values(args.state) if args.state is not None else None
    if args.visual and state is None:
        raise SystemExit("debug --visual : seulement avec --state")
    try:
        templates = debug_templates(args.block, footprint, parse_cells(args.slab), state, parse_cells(args.visual))
    except ValueError as exc:
        print(str(exc))
        return 2
    os.makedirs(args.models, exist_ok=True)
    for name, model in templates.items():
        write_json(os.path.join(args.models, name), model)
    os.makedirs(args.textures, exist_ok=True)
    debug_texture().save(os.path.join(args.textures, "multicell_debug.png"))
    print("%d gabarits de débogage et multicell_debug.png écrits" % len(templates))
    return 0


if __name__ == "__main__":
    sys.exit(main())
