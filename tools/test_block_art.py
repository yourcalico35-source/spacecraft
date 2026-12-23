#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/art_common.py, tools/block_art.py et tools/planche.py (refonte des blocs, lot A) :
  - non-régression : les textures des six propulseurs, régénérées par thruster_art.texture_set, sont identiques au pixel aux PNG
    commités (validées par le joueur : pas un pixel ne change) ;
  - les matières se_* sont en 32 × 32, avec leurs paliers, complet et endommagé opaques, et se régénèrent à l'identique ;
  - les squelettes des blocs non encore peints n'écrasent aucune texture ;
  - kit de survie : rôles des livrées A et B, PNG commités = livrée B (la A jamais dans le mod), zones uv dans la tuile et disjointes,
    chaque uv explicite de la maquette dans une zone de son rôle à la taille de sa face, émission sur l'écran et le clavier seuls,
    faces de bout des tambours identiques aux trois paliers et jamais coplanaires entre boîtes voisines sur le disque à bandes,
    .bbmodel en chemins relatifs embarquant les textures commitées ;
  - batterie : rôles casing, flank, gauge, lid (aucun emplacement commun implicite, aucun nom d'ancienne texture), PNG commités =
    générateur, anciennes textures 16 × 16 gardées, zones dans la tuile, disjointes et petites zones dans un quadrant, uv de la
    maquette dans une zone à la taille de la face, émission 10 sans ombrage sur les 12 segments allumés seuls (aucune au repos),
    .bbmodel en chemins relatifs, version Java qui exporte « shade » ;
  - batterie avancée : mêmes contrôles (rôles casing, flank, gauge, lid, spine ; 24 segments allumés en 32 éléments) ;
  - petit réacteur : rôles casing, vessel, uranium, console (aucun nom d'ancienne texture, en particulier pas « core »), PNG
    commités = générateur, anciennes textures 16 × 16 gardées, zones dans la tuile, disjointes et petites zones dans un quadrant, uv
    de la maquette dans une zone à la taille de la face (communes dans la tuile, se_port dans ses zones), émission 15 sans ombrage
    sur les vitres « on » en marche seules, pièces droites dans une case et pièces tournées autour de l'axe de la cuve sans franchir
    y = 16, .bbmodel en chemins relatifs, version Java 1.21.11 ;
  - gros réacteur : rôles cradle, sphere, uranium, console (aucun nom d'ancienne texture), PNG commités = générateur, anciennes
    textures 16 × 16 gardées, zones dans la tuile, disjointes et petites zones dans un quadrant, zones unies d'une seule couleur aux
    trois paliers, uv de la maquette dans une zone à la taille de la face sauf les uv étirées (pièces tournées, zones unies
    seulement), émission 15 sans ombrage sur l'anneau « glow_on » et le voyant vert allumé seuls, pièces droites dans une case,
    .bbmodel en chemins relatifs, version Java 1.21.11 ;
  - raffinerie : rôles vessel, casing, hearth, console (aucun nom d'ancienne texture), PNG commités = générateur, anciennes textures
    16 × 16 gardées, zones dans la tuile, disjointes et petites zones dans un quadrant, uv de la maquette dans une zone à la taille de
    la face (communes dans la tuile, se_port dans ses zones), état visible « active » déclaré, émission sans ombrage en marche seule (13 sur la
    fonte et les fentes, « melt_hot » ; 15 sur le voyant vert, « lamp_on »), leurs jumeaux au repos (« melt_cold », « lamp_off ») aux
    mêmes bornes, conduites d'angle lisses
    (aucune bague, cuivre de la zone « pipe » d'un seul tenant de y 15 à 54), pièces dans une case, .bbmodel en chemins relatifs,
    version Java 1.21.11 ;
  - cockpit : rôles canopy, mass, seat, console (aucun emplacement commun, aucun nom réservé ni d'ancienne texture, supprimées),
    PNG commités = générateur, vitrage translucide (alpha partiel sur chaque texel, sans trou au palier endommagé) et le reste
    opaque, CANOPY_* et SCREEN_* = gen_textures, zones dans la tuile, disjointes et petites zones dans un quadrant, écran sur la
    trame dans la façade du pupitre, uv de la maquette à la taille de la face et dans une zone, vitrage sur les seules vitres,
    lisse marquée par la texture (flanc, dessus, dessous), tôle de la masse en uv projetées en miroir à l'est, émission sur l'écran
    (10) et les feux du nez (8) seuls, .bbmodel Java 1.21.11 en chemins relatifs (mannequin jamais exporté) ;
  - trieur de convoyeurs (bloc nouveau) : rôles casing, bay, ports (aucun emplacement commun ni nom réservé), PNG commités =
    générateur, zones dans la tuile, disjointes et petites zones dans un quadrant, uv de la maquette dans une zone à la taille de la
    face (se_port dans ses zones, se_dark dans la tuile), maquette invariante par quart de tour autour de l'axe z (géométrie, faces,
    rôles et zones : lisible quel que soit le roulis), ports au nord (sortie, vert) et au sud (entrée, se_port) seulement, émission 15
    sans ombrage sur le voyant seul, .bbmodel Java 1.21.11 en chemins relatifs ;
  - commande à distance et caméra (blocs nouveaux, contrôles communs de SmallBlockChecks) : rôles propres (casing, console, dish ;
    housing, optics), PNG commités = générateur, zones dans la tuile, disjointes et petites zones dans un quadrant, uv de la maquette
    dans une zone à la taille de la face (matières se_* dans la tuile), zones de façade au nord seulement (et de dos au sud
    seulement pour la commande), émission sur les voyants seuls et eux seuls sans ombrage (écran 10 et voyant 15 ; voyant 15),
    .bbmodel Java 1.21.11 en chemins relatifs ; commande : seules les cinq pièces de la parabole tournent, de 22,5° autour de x,
    sans sortir du cube, cornet devant le disque, lunette peinte aux bornes de l'écran et du voyant, aucun port ; caméra : aucune
    pièce tournée, l'enveloppe touchée par la seule platine au dos, lentille au nord derrière la bague et devant le fût en gradins
    de 1 px ;
  - la planche s'assemble.

Usage : python -I -X utf8 tools/test_block_art.py
"""
import base64
import io
import json
import math
import os
import re
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

from PIL import Image  # noqa: E402

import art_common as ac  # noqa: E402
import block_art as ba  # noqa: E402
import multicell_models as mm  # noqa: E402
import planche  # noqa: E402
import thruster_art as ta  # noqa: E402


def same_pixels(tex, path):
    committed = Image.open(path).convert("RGBA")
    return committed.size == (tex.n, tex.n) and committed.tobytes() == tex.image().tobytes()


class ThrusterRegressionTest(unittest.TestCase):
    def test_thruster_textures_are_pixel_identical(self):
        for block in ta.TEXTURE_BLOCKS:
            for role, fn in ta.texture_set(block).items():
                name = block + "_" + role
                t = fn(name)
                for suffix, tex in (("", t), ("_partial", ta.stage_partial(t, name)), ("_damaged", ta.stage_damaged(t, name))):
                    path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                    self.assertTrue(same_pixels(tex, path), path)


class MaterialsTest(unittest.TestCase):
    def test_materials_are_32_opaque_with_stages(self):
        self.assertEqual(8, len(ba.MATERIALS))
        for role, fn in ba.MATERIALS.items():
            name = "se_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):   # le partiel reprend le treillis de construction_frame (alpha comme les propulseurs)
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_materials_match_generator(self):
        for role, fn in ba.MATERIALS.items():
            name = "se_" + role
            self.assertTrue(same_pixels(fn(name), os.path.join(ac.TEXTURES, name + ".png")), name)

    def test_sand_luminance(self):
        r, g, b = ac.SAND
        self.assertTrue(165 <= 0.299 * r + 0.587 * g + 0.114 * b <= 180)

    def test_machine_textures_untouched(self):
        for name in ("machine_panel", "machine_panel_port", "machine_frame", "machine_parts"):
            self.assertEqual((16, 16), Image.open(os.path.join(ac.TEXTURES, name + ".png")).size)


JAVA = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "src", "client", "java", "com", "spacecraft", "client",
                    "datagen", "MultiCellModels.java")
MODELS = os.path.join(os.path.dirname(ac.TEXTURES), "..", "models", "block")
GENERATED = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "src", "main", "generated", "assets", "spacecraft",
                         "models", "block")


class SeSlotsTest(unittest.TestCase):
    def test_java_list_matches_generator_and_pngs(self):
        with open(JAVA, encoding="utf-8") as fh:
            text = fh.read()
        m = re.search(r"SE_MATERIALS\s*=\s*List\.of\(([^)]*)\)", text)
        self.assertIsNotNone(m)
        java = re.findall(r'"([^"]+)"', m.group(1))
        self.assertEqual(sorted("se_" + r for r in ba.MATERIALS), sorted(java))
        for name in java:
            for suffix in ("", "_partial", "_damaged"):
                self.assertTrue(os.path.isfile(os.path.join(ac.TEXTURES, name + suffix + ".png")), name + suffix)

    def test_generated_models_declare_se_only_when_a_template_uses_it(self):
        """Les modèles générés des blocs sans #se_* (dont les propulseurs validés) restent identiques à l'octet : aucun emplacement
        se_* n'y est déclaré tant qu'aucun gabarit ne l'utilise."""
        models = os.path.normpath(MODELS)
        used = set()
        for f in os.listdir(models):
            if f.startswith("template_") and f.endswith(".json"):
                with open(os.path.join(models, f), encoding="utf-8") as fh:
                    used |= set(re.findall(r'"#(se_[a-z]+)"', fh.read()))
        declared = set()
        for f in os.listdir(GENERATED):
            with open(os.path.join(GENERATED, f), encoding="utf-8") as fh:
                declared |= set(re.findall(r'"(se_[a-z]+)"\s*:', fh.read()))
        self.assertLessEqual(declared, used)


class ZoneTest(unittest.TestCase):
    def test_empty_or_missing_zone_table_raises(self):
        t = ac.Tex()
        with self.assertRaises(KeyError):
            ac.LiZone(t, "a", "b", {})
        with self.assertRaises(KeyError):
            ac.LiZone(t, "a", "b", {("a", "c"): (0, 0, 1, 1)})
        with self.assertRaises(KeyError):
            ac.AtZone(t, "a", "b", {("x", "y"): (0, 0, 1, 1)})


class SkeletonTest(unittest.TestCase):
    def test_twelve_blocks(self):
        self.assertEqual(("survival_kit", "battery", "advanced_battery", "small_reactor", "large_reactor", "assembler", "refinery",
                          "cockpit", "passenger_cabin", "conveyor_sorter", "remote_control", "camera"), ba.TEXTURE_BLOCKS)

    def test_skeletons_write_nothing(self):
        for block in ba.TEXTURE_BLOCKS:
            if block not in PAINTED:
                self.assertEqual({}, ba.texture_set(block), block)

    def test_write_set_never_overwrites(self):
        with tempfile.TemporaryDirectory() as d:
            marker = os.path.join(d, "x_a.png")
            Image.new("RGBA", (2, 2), (1, 2, 3, 255)).save(marker)
            count, _ = ac.write_set("x", {"a": lambda n: ac.Tex()}, ba.NS, d, overwrite=False)
            self.assertEqual(0, count)
            self.assertEqual((2, 2), Image.open(marker).size)
            count, _ = ac.write_set("x", {"a": lambda n: ac.Tex()}, ba.NS, d, overwrite=True)
            self.assertEqual(3, count)
            sub = os.path.join(d, "a", "b")
            count, _ = ac.write_set("y", {"a": lambda n: ac.Tex()}, ba.NS, sub)
            self.assertEqual(3, count)
            self.assertTrue(os.path.isfile(os.path.join(sub, "y_a.png")))


PAINTED = ("survival_kit", "battery", "advanced_battery", "small_reactor", "large_reactor", "refinery", "cockpit", "passenger_cabin",
           "conveyor_sorter", "remote_control", "camera")   # peintres complétés (les autres : squelettes)
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KIT_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "survival_kit.json")
KIT_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "survival_kit.bbmodel")
KIT_ROLES = {"paint", "drum", "screen", "sign"}
EPS = 1e-6


def face_size(element, face):
    """Taille (largeur, hauteur) d'une face en px de modèle, dans le repère de l'élément (la rotation d'élément ne change rien)."""
    (x0, y0, z0), (x1, y1, z1) = element["from"], element["to"]
    dx, dy, dz = x1 - x0, y1 - y0, z1 - z0
    return {"north": (dx, dy), "south": (dx, dy), "east": (dz, dy), "west": (dz, dy), "up": (dx, dz), "down": (dx, dz)}[face]


def zone_texels(rect, n=32):
    """Texels (x, y) couverts par une zone (u0, v0, u1, v1) en unités de modèle, pour une texture de n texels."""
    k = n / 16
    u0, v0, u1, v1 = rect
    return {(x, y) for x in range(math.floor(u0 * k), math.ceil(u1 * k)) for y in range(math.floor(v0 * k), math.ceil(v1 * k))}


def zones_of(role, uv, block="survival_kit"):
    """Zones d'un bloc (BLOCK_ZONES, PORT_ZONES pour se_port) qui contiennent le rectangle uv d'une face."""
    u0, v0, u1, v1 = uv
    lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
    table, key = (ba.PORT_ZONES, "port") if role == "se_port" else (ba.BLOCK_ZONES[block], role)
    return [z for (r, z), (a, b, c, d) in table.items()
            if r == key and a - EPS <= lo_u and hi_u <= c + EPS and b - EPS <= lo_v and hi_v <= d + EPS]


class SurvivalKitTest(unittest.TestCase):
    """Peintre du kit de survie : rôles des deux livrées, PNG commités (livrée A), zones uv et maquette."""

    def kit_faces(self):
        with open(KIT_MAQUETTE, encoding="utf-8") as fh:
            model = json.load(fh)
        for e in model["elements"]:
            for face, f in e["faces"].items():
                yield e, face, f

    def test_roles_of_both_liveries(self):
        self.assertEqual({"A", "B"}, set(ba.KIT_LIVERIES))
        self.assertEqual("B", ba.KIT_DEFAULT_LIVERY)   # gris SE, choisie par le joueur
        for livery in ba.KIT_LIVERIES:
            roles = ba.texture_set("survival_kit", livery)
            self.assertEqual(KIT_ROLES, set(roles), livery)
            for role, fn in roles.items():
                name = "survival_kit_" + role
                t = fn(name)
                self.assertEqual(32, t.n, name)
                for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                    self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), livery + " " + name)
                self.assertEqual(t.px, fn(name).px, livery + " " + name + " : génération non déterministe")

    def test_liveries_differ_only_in_paint_and_drum(self):
        a, b = ba.texture_set("survival_kit", "A"), ba.texture_set("survival_kit", "B")
        for role in KIT_ROLES:
            name = "survival_kit_" + role
            same = a[role](name).px == b[role](name).px
            self.assertEqual(role in ("screen", "sign"), same, role)

    def test_committed_pngs_are_the_default_livery(self):
        for role, fn in ba.texture_set("survival_kit", "B").items():
            name = "survival_kit_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_other_livery_is_written_outside_the_textures_only(self):
        with tempfile.TemporaryDirectory() as d:
            before = {f: os.path.getmtime(os.path.join(ac.TEXTURES, f)) for f in os.listdir(ac.TEXTURES) if f.startswith("survival_kit_")}
            ba.write_textures("survival_kit", force=True, livery="A", out_dir=d)
            self.assertEqual(12, len([f for f in os.listdir(d) if f.endswith(".png")]))
            with self.assertRaises(SystemExit):
                ba.write_textures("survival_kit", force=True, livery="A")   # jamais dans les textures du mod
            after = {f: os.path.getmtime(os.path.join(ac.TEXTURES, f)) for f in os.listdir(ac.TEXTURES) if f.startswith("survival_kit_")}
            self.assertEqual(before, after)

    def test_zones_inside_tile_and_disjoint(self):
        zones = ba.BLOCK_ZONES["survival_kit"]
        self.assertEqual({"drum", "screen", "sign"}, {role for role, _ in zones})
        for (role, zone), (u0, v0, u1, v1) in zones.items():
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv explicite tombe dans une zone de son rôle (BLOCK_ZONES, PORT_ZONES pour se_port) et a la taille de sa face, rotation
        de face comprise (aucun étirement) ; « paint » est en uv projetées sur toute la tuile."""
        count = 0
        for e, face, f in self.kit_faces():
            role = f["texture"][1:]
            if f["uv"] == "proj":
                self.assertIn(role, ("paint", "se_dark", "se_chrome", "se_vent", "se_grate"), e["name"])
                continue
            u0, v0, u1, v1 = f["uv"]
            lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
            w, h = face_size(e, face)
            if f.get("rotation", 0) in (90, 270):
                w, h = h, w
            label = "%s %s %s" % (e["name"], face, f["uv"])
            self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
            self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
            if role == "paint":
                self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                continue
            self.assertTrue(zones_of(role, f["uv"]), label)
            count += 1
        self.assertEqual(216, count)   # 200 faces de tambour, 10 de manchons, 5 d'écran et de clavier, 1 plaque

    def test_emission_only_on_screen_and_keys(self):
        """Écran en émission 10, clavier en 8, rien d'autre (le gabarit _unlit du palier partiel n'en garde aucune)."""
        expected = {"display": 10, "keys": 8}
        emissive = 0
        with open(KIT_MAQUETTE, encoding="utf-8") as fh:
            elements = json.load(fh)["elements"]
        for e in elements:
            zones = {z for f in e["faces"].values() if f["uv"] != "proj" for z in zones_of(f["texture"][1:], f["uv"])}
            want = [expected[z] for z in expected if z in zones]
            self.assertEqual(want[:1], [e["light_emission"]] if "light_emission" in e else [], e["name"])
            if "light_emission" in e:
                emissive += 1
                self.assertEqual({"#screen"}, {f["texture"] for f in e["faces"].values()}, e["name"])
        self.assertEqual(2, emissive)

    def test_drum_end_zones_are_identical_at_every_stage(self):
        """Les faces de bout des 8 boîtes d'un tambour se superposent : les zones « flank » et « groove » restent les mêmes aux trois
        paliers (le partiel garde leur colonne, aucune brûlure du palier endommagé n'y tombe), pour les deux livrées ; « groove » est unie."""
        zones = ba.BLOCK_ZONES["survival_kit"]
        texels = zone_texels(zones[("drum", "flank")])
        groove = zone_texels(zones[("drum", "groove")])
        for livery in ba.KIT_LIVERIES:
            name = "survival_kit_drum"
            t = ba.texture_set("survival_kit", livery)["drum"](name)
            for stage in (ac.stage_partial(t, name, ba.NS), ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(stage.get(x, y) == t.get(x, y) for x, y in texels | groove), livery)
            self.assertEqual(1, len({t.get(x, y) for x, y in groove}), livery)
            xs, rows = sorted({x for x, _ in texels}), sorted({y for _, y in texels})
            centre = int(2 * ba.KIT_FLANK_R)   # rangée du moyeu : bandes radiales symétriques, unies en travers
            for y in rows:
                self.assertEqual(1, len({t.get(x, y) for x in xs}), (livery, y))
                if 2 * centre - y in rows:
                    self.assertEqual(t.get(xs[0], y), t.get(xs[0], 2 * centre - y), (livery, y))

    def test_no_two_neighbour_boxes_share_a_painted_end_plane(self):
        """Faces de bout des jantes : sur le disque extérieur (zone « flank », à bandes), deux boîtes voisines (22,5° d'écart) ne sont jamais
        dans le même plan (les impaires sont allongées de 0,01 px) ; deux boîtes d'un même plan sont à 45° au moins, et ne se recouvrent
        alors qu'à moins de 3,3 px du moyeu, sombre. Les faces coplanaires restantes sont en zone « groove », unie."""
        planes = {}
        for e, face, f in self.kit_faces():
            if "jante" not in e["name"] or face not in ("east", "west"):
                continue
            x = round(e["to"][0] if face == "east" else e["from"][0], 4)
            zone = zones_of("drum", f["uv"])
            self.assertIn(zone, (["flank"], ["groove"]), e["name"])
            planes.setdefault((face, x, zone[0]), []).append(e["rotation"]["angle"])
        flank = [(k, angles) for k, angles in planes.items() if k[2] == "flank"]
        self.assertEqual(4, len(flank))   # deux plans par disque extérieur, deux disques
        for key, angles in flank:
            self.assertEqual(4, len(angles), key)
            for a in angles:
                for b in angles:
                    if a != b:
                        d = abs(a - b) % 180
                        self.assertGreaterEqual(min(d, 180 - d), 45 - EPS, key)

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        """Le .bbmodel ne garde que des chemins relatifs vers les textures du dépôt, et embarque la livrée commitée et les se_* (aucune
        texture provisoire)."""
        with open(KIT_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual(9, len(model["textures"]))
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


BAT_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "battery.json")
BAT_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "battery.bbmodel")
BAT_ROLES = {"casing", "flank", "gauge", "lid"}
BAT_OLD = ("cells", "front", "side", "top")   # anciennes textures 16 × 16 : jamais réutilisées, supprimées à l'installation (D9)
BAT_LIT = {"lit", "lit_cap", "lit_side"}


class BatteryTest(unittest.TestCase):
    """Peintre de la batterie : rôles, PNG commités, zones uv, maquette (uv, émission) et .bbmodel."""

    def elements(self):
        with open(BAT_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def test_roles(self):
        roles = ba.texture_set("battery")
        self.assertEqual(BAT_ROLES, set(roles))
        self.assertFalse(BAT_ROLES & set(mm.COMMON_SLOTS))     # #frame, #panel… sont des emplacements communs implicites
        self.assertFalse(BAT_ROLES & set(BAT_OLD))
        for role, fn in roles.items():
            name = "battery_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("battery").items():
            name = "battery_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        """Bloc installé : ses anciennes textures, orphelines, sont supprimées (D9) ; aucun peintre ne les recrée."""
        for old in BAT_OLD:
            for suffix in ("", "_partial", "_damaged"):
                path = os.path.join(ac.TEXTURES, "battery_" + old + suffix + ".png")
                self.assertFalse(os.path.exists(path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        """Zones dans la tuile, sur la grille des texels, disjointes par rôle ; une zone de moins de 8 px tient dans un quadrant (le
        palier partiel la garde ou la remplace entière)."""
        zones = ba.BLOCK_ZONES["battery"]
        self.assertEqual(BAT_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv explicite d'un rôle propre tombe dans une zone de ce rôle et a la taille de sa face (rotation comprise) ; les
        faces se_dark et se_vent sont en projection explicite dans la tuile."""
        own = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in ("se_dark", "se_vent"):
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    continue
                self.assertIn(role, BAT_ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], "battery"), label)
                own += 1
        self.assertEqual(291, own)   # 300 faces à la charge 3, dont 9 en se_dark (noyau, couvercle) et se_vent (dessous)

    def test_emission_only_on_lit_segments(self):
        """Les 12 segments allumés (3 par flanc) et eux seuls : émission 10, sans ombrage, rien que des zones « lit » de #gauge, jamais
        visibles au repos (charge 0, gabarit du palier partiel)."""
        emissive = 0
        for e in self.elements():
            zones = {z for f in e["faces"].values() for z in zones_of(f["texture"][1:], f["uv"], "battery")}
            lit = bool(zones & BAT_LIT)
            self.assertEqual(lit, "light_emission" in e, e["name"])
            if not lit:
                continue
            emissive += 1
            self.assertEqual(10, e["light_emission"], e["name"])
            self.assertIs(False, e.get("shade"), e["name"])
            self.assertEqual({"#gauge"}, {f["texture"] for f in e["faces"].values()}, e["name"])
            self.assertLessEqual(zones, BAT_LIT, e["name"])
            self.assertTrue(e.get("when") and 0 not in e["when"], e["name"])
        self.assertEqual(12, emissive)

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        """Chemins relatifs seulement, textures commitées embarquées (aucune provisoire) ; version Java 1.21.11 comme le kit (la 26.3
        remplace « shade »: false par shade_direction_override et le perd à l'export)."""
        with open(BAT_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({"se_dark.png", "se_vent.png"} | {"battery_%s.png" % r for r in BAT_ROLES}, {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


ADV_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "advanced_battery.json")
ADV_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "advanced_battery.bbmodel")
ADV_ROLES = {"casing", "flank", "gauge", "lid", "spine"}
ADV_OLD = ("cells", "front", "side", "top")   # anciennes textures 16 × 16 : jamais réutilisées, supprimées à l'installation (D9)


class AdvancedBatteryTest(unittest.TestCase):
    """Peintre de la batterie avancée 2×2×2 : rôles, PNG commités, zones uv, maquette (uv, émission) et .bbmodel."""

    def elements(self):
        with open(ADV_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def test_roles(self):
        roles = ba.texture_set("advanced_battery")
        self.assertEqual(ADV_ROLES, set(roles))
        self.assertFalse(ADV_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(ADV_ROLES & set(ADV_OLD))
        for role, fn in roles.items():
            name = "advanced_battery_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("advanced_battery").items():
            name = "advanced_battery_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        for old in ADV_OLD:
            for suffix in ("", "_partial", "_damaged"):
                path = os.path.join(ac.TEXTURES, "advanced_battery_" + old + suffix + ".png")
                self.assertFalse(os.path.exists(path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["advanced_battery"]
        self.assertEqual(ADV_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv explicite d'un rôle propre tombe dans une zone de ce rôle et a la taille de sa face (rotation comprise) ; les
        faces se_dark (noyau) et se_vent (dessous) restent dans la tuile."""
        own = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in ("se_dark", "se_vent"):
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    continue
                self.assertIn(role, ADV_ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], "advanced_battery"), label)
                own += 1
        self.assertEqual(664, own)   # 684 faces à la charge 3, dont 16 en se_dark (noyau) et 4 en se_vent (dessous)

    def test_emission_only_on_lit_segments(self):
        """Les 24 segments allumés (2 jauges × 3 par flanc ; le 2, coupé au joint, en deux morceaux : 32 éléments) et eux seuls :
        émission 10, sans ombrage, rien que des zones « lit » de #gauge, jamais visibles au repos (charge 0, palier partiel)."""
        emissive = 0
        for e in self.elements():
            zones = {z for f in e["faces"].values() for z in zones_of(f["texture"][1:], f["uv"], "advanced_battery")}
            lit = bool(zones & BAT_LIT)
            self.assertEqual(lit, "light_emission" in e, e["name"])
            if not lit:
                continue
            emissive += 1
            self.assertEqual(10, e["light_emission"], e["name"])
            self.assertIs(False, e.get("shade"), e["name"])
            self.assertEqual({"#gauge"}, {f["texture"] for f in e["faces"].values()}, e["name"])
            self.assertLessEqual(zones, BAT_LIT, e["name"])
            self.assertTrue(e.get("when") and 0 not in e["when"], e["name"])
        self.assertEqual(32, emissive)

    def test_no_element_crosses_a_joint(self):
        """Pièces coupées aux plans de joint x, y, z = 16 (chaque élément tient dans une case : fenêtres uv maîtrisées)."""
        for e in self.elements():
            for a in range(3):
                lo, hi = e["from"][a], e["to"][a]
                self.assertTrue(hi <= 16 + EPS or lo >= 16 - EPS, e["name"])

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        """Chemins relatifs seulement, textures commitées embarquées ; version Java 1.21.11 (« shade »: false exporté)."""
        with open(ADV_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({"se_dark.png", "se_vent.png"} | {"advanced_battery_%s.png" % r for r in ADV_ROLES},
                         {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


SR_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "small_reactor.json")
SR_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "small_reactor.bbmodel")
SR_ROLES = {"casing", "vessel", "uranium", "console"}
SR_OLD = ("core", "front", "side", "top")   # anciennes textures 16 × 16 : jamais réutilisées, supprimées à l'installation (D9)
SR_OLD_BASE_ONLY = ("front_idle",)          # sans paliers
SR_COMMONS = {"se_plate", "se_dark", "se_chrome", "se_copper", "se_vent", "se_port"}


class SmallReactorTest(unittest.TestCase):
    """Peintre du petit réacteur 2×2×2 : rôles, PNG commités, zones uv, maquette (uv, émission, pièces tournées) et .bbmodel."""

    def elements(self):
        with open(SR_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def test_roles(self):
        roles = ba.texture_set("small_reactor")
        self.assertEqual(SR_ROLES, set(roles))
        self.assertFalse(SR_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(SR_ROLES & set(SR_OLD + SR_OLD_BASE_ONLY))
        for role, fn in roles.items():
            name = "small_reactor_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("small_reactor").items():
            name = "small_reactor_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        olds = [o + s for o in SR_OLD for s in ("", "_partial", "_damaged")] + list(SR_OLD_BASE_ONLY)
        for old in olds:
            path = os.path.join(ac.TEXTURES, "small_reactor_" + old + ".png")
            self.assertFalse(os.path.exists(path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["small_reactor"]
        self.assertEqual(SR_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv explicite d'un rôle propre tombe dans une zone de ce rôle et a la taille de sa face (rotation de face comprise) ;
        les communes restent dans la tuile (se_port dans ses zones)."""
        own = common = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in SR_COMMONS:
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    if role == "se_port":
                        self.assertTrue(zones_of(role, f["uv"]), label)
                    common += 1
                    continue
                self.assertIn(role, SR_ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], "small_reactor"), label)
                own += 1
        self.assertEqual(481, own)      # 585 faces (les 16 vitres en double : repos et marche)
        self.assertEqual(104, common)

    def test_emission_only_on_lit_glass(self):
        """Les quatre vitres en marche (deux colonnes, morceaux haut et bas : 16 éléments) et elles seules : émission 15, sans
        ombrage, rien que la zone « on » de #uranium, jamais au repos (le palier partiel montre le repos) ; leurs jumelles au repos
        (« off ») aux mêmes bornes."""
        lit, rest = {}, {}
        for e in self.elements():
            textures = {f["texture"] for f in e["faces"].values()}
            zones = {z for f in e["faces"].values() for z in zones_of(f["texture"][1:], f["uv"], "small_reactor")}
            on = textures == {"#uranium"} and "on" in zones
            self.assertEqual(on, "light_emission" in e, e["name"])
            if textures == {"#uranium"} and "off" in zones:
                self.assertEqual([False], e.get("when"), e["name"])
                self.assertNotIn("light_emission", e, e["name"])
                rest[(tuple(e["from"]), tuple(e["to"]))] = e
            if not on:
                continue
            self.assertEqual(15, e["light_emission"], e["name"])
            self.assertIs(False, e.get("shade"), e["name"])
            self.assertEqual({"on"}, zones, e["name"])
            self.assertEqual([True], e.get("when"), e["name"])
            lit[(tuple(e["from"]), tuple(e["to"]))] = e
        self.assertEqual(16, len(lit))
        self.assertEqual(set(lit), set(rest))

    def test_pieces_inside_a_cell(self):
        """Pièces droites coupées aux plans de joint x, y, z = 16 ; pièces tournées (cuve) autour de l'axe vertical de la cuve, d'un
        angle d'au plus 45°, jamais à cheval sur y = 16 (split les range dans la case de leur milieu)."""
        rotated = 0
        for e in self.elements():
            rot = e.get("rotation")
            for a in (range(3) if rot is None else (1,)):
                lo, hi = e["from"][a], e["to"][a]
                self.assertTrue(hi <= 16 + EPS or lo >= 16 - EPS, e["name"])
            if rot is None:
                continue
            rotated += 1
            self.assertEqual("y", rot["axis"], e["name"])
            self.assertEqual([16, e["from"][1], 16], rot["origin"], e["name"])
            self.assertTrue(0 < abs(rot["angle"]) <= 45, e["name"])
        self.assertEqual(104, rotated)

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        """Chemins relatifs seulement, textures commitées embarquées ; version Java 1.21.11 (« shade »: false exporté)."""
        with open(SR_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({c + ".png" for c in SR_COMMONS} | {"small_reactor_%s.png" % r for r in SR_ROLES},
                         {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


LR_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "large_reactor.json")
LR_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "large_reactor.bbmodel")
LR_ROLES = {"cradle", "sphere", "uranium", "console"}
LR_OLD = ("front", "side", "top")           # anciennes textures 16 × 16 : jamais réutilisées, supprimées à l'installation (D9)
LR_OLD_BASE_ONLY = ("front_idle",)          # sans paliers
LR_COMMONS = {"se_plate", "se_dark", "se_chrome", "se_grate", "se_port"}


class LargeReactorTest(unittest.TestCase):
    """Peintre du gros réacteur 3×3×3 : rôles, PNG commités, zones uv (dont les zones unies étirées), maquette et .bbmodel."""

    def elements(self):
        with open(LR_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def test_roles(self):
        roles = ba.texture_set("large_reactor")
        self.assertEqual(LR_ROLES, set(roles))
        self.assertFalse(LR_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(LR_ROLES & set(LR_OLD + LR_OLD_BASE_ONLY))
        for role, fn in roles.items():
            name = "large_reactor_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("large_reactor").items():
            name = "large_reactor_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        olds = [o + s for o in LR_OLD for s in ("", "_partial", "_damaged")] + list(LR_OLD_BASE_ONLY)
        for old in olds:
            path = os.path.join(ac.TEXTURES, "large_reactor_" + old + ".png")
            self.assertFalse(os.path.exists(path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["large_reactor"]
        self.assertEqual(LR_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_uniform_zones_stay_uniform_at_every_stage(self):
        """Zones unies (dessus des barres superposées, gradins des lèvres) : une seule couleur opaque aux trois paliers, donc dans un
        quadrant que le palier partiel garde et hors des brûlures et fissures du palier endommagé."""
        roles = ba.texture_set("large_reactor")
        for role, zone in ba.LR_UNIFORM:
            name = "large_reactor_" + role
            t = roles[role](name)
            cells = zone_texels(ba.BLOCK_ZONES["large_reactor"][(role, zone)])
            colors = set()
            for tex in (t, ac.stage_partial(t, name, ba.NS), ac.stage_damaged(t, name, ba.NS)):
                colors |= {tuple(tex.px[y][x]) for x, y in cells}
            self.assertEqual(1, len(colors), (role, zone))
            self.assertEqual(255, next(iter(colors))[3], (role, zone))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv d'un rôle propre tombe dans une zone de ce rôle et a la taille de sa face (rotation de face comprise), sauf les
        uv étirées : pièces tournées seulement (check ne contrôle l'étirement que des pièces alignées), zones unies seulement ;
        communes à la taille de la face dans la tuile, se_port dans ses zones."""
        own = common = stretched = 0
        uniform = {z for _, z in ba.LR_UNIFORM}
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                if role in LR_COMMONS:
                    self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                    self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    if role == "se_port":
                        self.assertTrue(zones_of(role, f["uv"]), label)
                    common += 1
                    continue
                self.assertIn(role, LR_ROLES, label)
                zones = zones_of(role, f["uv"], "large_reactor")
                self.assertTrue(zones, label)
                if abs(w - (hi_u - lo_u)) > 1e-3 or abs(h - (hi_v - lo_v)) > 1e-3:
                    self.assertIn("rotation", e, label)
                    self.assertTrue(set(zones) <= uniform, label)
                    stretched += 1
                    continue
                own += 1
        self.assertEqual(96, stretched)   # dessus et dessous des 32 lèvres et des 8 barres du couvercle, une face des 16 barres de calotte
        self.assertEqual(148, common)
        self.assertEqual(1028 - 148 - 96, own)   # 1 028 faces (l'anneau et le voyant vert en double : repos et marche)

    def test_emission_only_on_lit_glow_and_green_lamp(self):
        """Les 16 segments de l'anneau en marche et le voyant vert allumé, et eux seuls : émission 15, sans ombrage, rien que les
        zones « glow_on » et « lamp_on » de #uranium, jamais au repos ; leurs jumeaux au repos aux mêmes bornes."""
        lit, rest = {}, {}
        for e in self.elements():
            textures = {f["texture"] for f in e["faces"].values()}
            zones = {z for f in e["faces"].values() for z in zones_of(f["texture"][1:], f["uv"], "large_reactor")}
            key = (tuple(e["from"]), tuple(e["to"]), json.dumps(e.get("rotation"), sort_keys=True))
            on = textures == {"#uranium"} and bool(zones & {"glow_on", "lamp_on"})
            self.assertEqual(on, "light_emission" in e, e["name"])
            if textures == {"#uranium"} and zones & {"glow_off", "lamp_off"}:
                self.assertEqual([False], e.get("when"), e["name"])
                self.assertNotIn("light_emission", e, e["name"])
                rest[key] = e
            if not on:
                continue
            self.assertEqual(15, e["light_emission"], e["name"])
            self.assertIs(False, e.get("shade"), e["name"])
            self.assertTrue(zones <= {"glow_on", "lamp_on"}, e["name"])
            self.assertEqual([True], e.get("when"), e["name"])
            lit[key] = e
        self.assertEqual(17, len(lit))
        self.assertEqual(set(lit), set(rest))

    def test_straight_pieces_inside_a_cell(self):
        """Pièces droites coupées aux plans de joint x, y, z = 16 et 32 ; pièces tournées comptées (pans, barres, frette, bras, limons)."""
        rotated = 0
        for e in self.elements():
            if "rotation" in e:
                rotated += 1
                continue
            for a in range(3):
                lo, hi = e["from"][a], e["to"][a]
                self.assertEqual(min(2, int(lo // 16)), min(2, int((hi - EPS) // 16)), (e["name"], a))
        self.assertEqual(96 + 32 + 64 + 3 + 2, rotated)

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        with open(LR_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({c + ".png" for c in LR_COMMONS} | {"large_reactor_%s.png" % r for r in LR_ROLES},
                         {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


RF_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "refinery.json")
RF_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "refinery.bbmodel")
RF_ROLES = {"vessel", "casing", "hearth", "console"}
RF_OLD = ("tank", "furnace", "parts")        # anciennes textures 16 × 16 : jamais réutilisées, supprimées à l'installation (D9)
RF_COMMONS = {"se_plate", "se_dark", "se_chrome", "se_vent", "se_port"}


class RefineryTest(unittest.TestCase):
    """Peintre de la raffinerie 2×4×2 : rôles, PNG commités, zones uv, maquette (uv, état, émission, conduites) et .bbmodel."""

    def maquette(self):
        with open(RF_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)

    def elements(self):
        return self.maquette()["elements"]

    def test_roles(self):
        roles = ba.texture_set("refinery")
        self.assertEqual(RF_ROLES, set(roles))
        self.assertFalse(RF_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(RF_ROLES & set(RF_OLD))
        for role, fn in roles.items():
            name = "refinery_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("refinery").items():
            name = "refinery_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        for old in (o + s for o in RF_OLD for s in ("", "_partial", "_damaged")):
            path = os.path.join(ac.TEXTURES, "refinery_" + old + ".png")
            self.assertFalse(os.path.exists(path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["refinery"]
        self.assertEqual(RF_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv d'un rôle propre tombe dans une zone de ce rôle et a la taille de sa face (rotation de face comprise : aucune uv
        étirée, aucune pièce tournée) ; communes à la taille de la face dans la tuile, se_port dans ses zones."""
        own = common = 0
        for e in self.elements():
            self.assertNotIn("rotation", e, e["name"])
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in RF_COMMONS:
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    if role == "se_port":
                        self.assertTrue(zones_of(role, f["uv"]), label)
                    common += 1
                    continue
                self.assertIn(role, RF_ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], "refinery"), label)
                own += 1
        self.assertEqual(657, own + common)     # 215 éléments : la fonte, les fentes et le voyant vert en double (repos, marche)
        self.assertGreater(own, 0)
        self.assertGreater(common, 0)

    def test_state_declared(self):
        self.assertEqual({"property": "active", "values": [False, True], "item": True}, self.maquette()["state"])

    def test_emission_only_when_running(self):
        """En marche seule, et rien d'autre : la fonte (deux morceaux, à cheval sur x = 16) et la plaque des fentes, émission 13 sans
        ombrage, rien que la zone « melt_hot » de #hearth ; le voyant vert du pupitre, émission 15 sans ombrage, rien que « lamp_on »
        de #console (comme le gros réacteur). Leurs jumeaux au repos (« melt_cold », « lamp_off », sans émission) aux mêmes bornes."""
        lit, rest = {}, {}
        hot = {("#hearth", "melt_hot"): ("melt_cold", 13), ("#console", "lamp_on"): ("lamp_off", 15)}
        cold = {twin for twin, _ in hot.values()}
        for e in self.elements():
            textures = {f["texture"] for f in e["faces"].values()}
            zones = {z for f in e["faces"].values() for z in zones_of(f["texture"][1:], f["uv"], "refinery")}
            key = (tuple(e["from"]), tuple(e["to"]))
            kind = next(((t, z) for t, z in hot if textures == {t} and z in zones), None)
            on = kind is not None
            self.assertEqual(on, "light_emission" in e, e["name"])
            self.assertEqual(on, e.get("shade") is False, e["name"])
            if zones & cold:
                self.assertEqual(1, len(textures), e["name"])
                self.assertEqual(1, len(zones), e["name"])
                self.assertTrue(zones <= cold, e["name"])
                self.assertEqual([False], e.get("when"), e["name"])
                rest[key] = next(iter(zones))
            if not on:
                self.assertNotEqual([True], e.get("when"), e["name"])
                continue
            twin, level = hot[kind]
            self.assertEqual(level, e["light_emission"], e["name"])
            self.assertEqual({kind[1]}, zones, e["name"])
            self.assertEqual([True], e.get("when"), e["name"])
            lit[key] = twin
        self.assertEqual(4, len(lit))
        self.assertEqual(lit, rest)

    def test_smooth_corner_conduits(self):
        """Retour du joueur : aucune bague ; chaque conduite d'angle est d'un seul tenant de y 15 (pied) à 54 (chapeau), même emprise
        2 × 2 px, toutes ses faces dans la zone « pipe » de #console tournée de 90° (u le long du tube)."""
        self.assertFalse([e["name"] for e in self.elements() if "bague" in e["name"]])
        runs = {}
        for e in self.elements():
            m = re.match(r"conduite (\S+) \d+$", e["name"])
            if not m:
                continue
            runs.setdefault(m.group(1), []).append(e)
            for f in e["faces"].values():
                self.assertEqual("#console", f["texture"], e["name"])
                self.assertEqual(90, f.get("rotation"), e["name"])
                self.assertEqual(["pipe"], zones_of("console", f["uv"], "refinery"), e["name"])
        self.assertEqual({"nord-ouest", "nord-est", "sud-ouest", "sud-est"}, set(runs))
        for corner, pieces in runs.items():
            pieces.sort(key=lambda e: e["from"][1])
            self.assertEqual(1, len({(e["from"][0], e["from"][2], e["to"][0], e["to"][2]) for e in pieces}), corner)
            self.assertEqual(15, pieces[0]["from"][1], corner)
            self.assertEqual(54, pieces[-1]["to"][1], corner)
            for a, b in zip(pieces, pieces[1:]):
                self.assertEqual(a["to"][1], b["from"][1], corner)

    def test_straight_pieces_inside_a_cell(self):
        for e in self.elements():
            for a, n in enumerate((2, 4, 2)):
                lo, hi = e["from"][a], e["to"][a]
                self.assertEqual(min(n - 1, int(lo // 16)), min(n - 1, int((hi - EPS) // 16)), (e["name"], a))

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        with open(RF_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({c + ".png" for c in RF_COMMONS} | {"refinery_%s.png" % r for r in RF_ROLES},
                         {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


CK_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "cockpit.json")
CK_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "cockpit.bbmodel")
CK_ROLES = {"canopy", "mass", "seat", "console"}
CK_OLD = ("back", "front", "side", "top")    # anciennes textures 16 × 16 du cockpit : supprimées à l'installation (M8)
CK_COMMONS = {"se_plate", "se_dark", "se_chrome", "se_hazard", "se_vent", "se_port"}
CK_RAILS = ("lisse [000]", "lisse [001]", "lisse, masse [001]", "lisse, masse [002]",
            "lisse est [000]", "lisse est [001]", "lisse, masse est [001]", "lisse, masse est [002]")


def ck_local(element):
    """Bornes d'un élément non tourné dans sa case (coordonnées locales 0..16)."""
    off = [16 * math.floor(element["from"][a] / 16 + EPS) for a in range(3)]
    return [element["from"][a] - off[a] for a in range(3)], [element["to"][a] - off[a] for a in range(3)]


class CockpitTest(unittest.TestCase):
    """Peintre du cockpit 1×2×3 : rôles, PNG commités, vitrage translucide, zones uv, maquette (uv, lisse, émission, projection de
    la masse) et .bbmodel."""

    def elements(self):
        with open(CK_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def test_roles(self):
        """Quatre rôles (plafond du GUIDE §7.1 jusqu'à 8 cases), ni emplacement commun, ni nom réservé, ni ancienne texture. Vitrage :
        alpha partiel sur chaque texel (couche translucide sur tout quad), aucun trou au palier endommagé ; le reste opaque."""
        roles = ba.texture_set("cockpit")
        self.assertEqual(CK_ROLES, set(roles))
        self.assertFalse(CK_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(CK_ROLES & {"frame", "panel", "top", "core"})
        self.assertFalse(CK_ROLES & set(CK_OLD))
        for role, fn in roles.items():
            name = "cockpit_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            full = [p[3] for row in t.px for p in row]
            damaged = [p[3] for row in ac.stage_damaged(t, name, ba.NS).px for p in row]
            if role == "canopy":
                self.assertTrue(all(0 < a < 255 for a in full), name)
                self.assertTrue(all(a > 0 for a in damaged), name)
            else:
                self.assertTrue(all(a == 255 for a in full + damaged), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("cockpit").items():
            name = "cockpit_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_old_textures_removed(self):
        """Bloc installé (M8) : ses anciennes textures, orphelines, sont supprimées ; aucun peintre ne les recrée."""
        for old in (o + s for o in CK_OLD for s in ("", "_partial", "_damaged")):
            path = os.path.join(ac.TEXTURES, "cockpit_" + old + ".png")
            self.assertFalse(os.path.exists(path), path)

    def test_palette_matches_gen_textures(self):
        """CANOPY_* (GUIDE §6.5) et SCREEN_* reprennent les constantes de tools/gen_textures.py."""
        with open(os.path.join(ROOT, "tools", "gen_textures.py"), encoding="utf-8") as fh:
            src = fh.read()
        for const in ("CANOPY_D", "CANOPY", "CANOPY_L", "SCREEN_D", "SCREEN", "SCREEN_L", "SCREEN_G"):
            m = re.search(r"^%s = rgba\((\d+), (\d+), (\d+)\)" % const, src, re.M)
            self.assertIsNotNone(m, const)
            self.assertEqual(tuple(int(g) for g in m.groups()), getattr(ba, const), const)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["cockpit"]
        self.assertEqual(CK_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))
        su0, sv0, su1, sv1 = ba.CK_SCREEN                   # l'écran est peint dans la façade du pupitre, sur la trame des texels
        pu0, pv0, pu1, pv1 = zones[("console", "panel")]
        self.assertTrue(pu0 <= su0 < su1 <= pu1 and pv0 <= sv0 < sv1 <= pv1)
        self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in ba.CK_SCREEN))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Chaque uv est à la taille de sa face (rotation de face 90/270 permutée) ; rôles propres dans une zone de leur rôle, communes
        dans la tuile, se_port dans ses zones."""
        own = common = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in CK_COMMONS:
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    if role == "se_port":
                        self.assertTrue(zones_of(role, f["uv"]), label)
                    common += 1
                    continue
                self.assertIn(role, CK_ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], "cockpit"), label)
                own += 1
        self.assertEqual(540, own + common)     # 208 éléments : la forme (206, 530 quads) et les deux feux du nez (5 faces chacun)
        self.assertGreater(own, 0)

    def test_canopy_only_on_glass(self):
        """Le vitrage translucide ne couvre que les vitres (pare-brise, toit, vitres latérales), et toutes leurs faces."""
        glass = [e for e in self.elements() if e["name"] in ("pare-brise, pied", "pare-brise, bas", "pare-brise, haut", "toit, vitrage")
                 or e["name"].startswith("vitre latérale")]
        self.assertEqual(24, len(glass))
        for e in self.elements():
            textures = {f["texture"] for f in e["faces"].values()}
            self.assertEqual(e in glass, "#canopy" in textures, e["name"])
            if e in glass:
                self.assertEqual({"#canopy"}, textures, e["name"])

    def test_rail_marked_by_texture(self):
        """Lisse du flanc (y 8..10,5, saillie de 0,5 px) : flanc et bout dans « rail_side » (u = z dans la case, retournée à l'est :
        boulons aux mêmes z des deux côtés), dessus dans « rail_top », dessous dans « rail_under », tournés de 90°."""
        rails = {e["name"]: e for e in self.elements() if e["name"] in CK_RAILS}
        self.assertEqual(set(CK_RAILS), set(rails))
        for name, e in rails.items():
            self.assertEqual((8, 10.5), (e["from"][1], e["to"][1]), name)
            outer = "east" if " est" in name else "west"
            (_, _, z0), (_, _, z1) = ck_local(e)
            uv = e["faces"][outer]["uv"]
            self.assertEqual(["rail_side"], zones_of("console", uv, "cockpit"), name)
            self.assertEqual([z1, 0, z0, 2.5] if outer == "east" else [z0, 0, z1, 2.5], uv, name)
            for face, zone in (("up", "rail_top"), ("down", "rail_under")):
                self.assertEqual("#console", e["faces"][face]["texture"], name)
                self.assertEqual(90, e["faces"][face].get("rotation"), name)
                self.assertEqual([zone], zones_of("console", e["faces"][face]["uv"], "cockpit"), name)

    def test_mass_projection_mirrored_east(self):
        """Tôle de la masse en uv projetées : flanc ouest u = z, v = 16 − y (dans la case) ; flanc est en miroir (u retournée) ; dos
        u = x ; dessus u = x, v = z. Les joints et rivets tombent donc aux mêmes z des deux côtés."""
        count = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                if f["texture"] != "#mass":
                    continue
                self.assertNotIn("rotation", e, e["name"])
                (x0, y0, z0), (x1, y1, z1) = ck_local(e)
                expected = {"west": [z0, 16 - y1, z1, 16 - y0], "east": [z1, 16 - y1, z0, 16 - y0],
                            "south": [x0, 16 - y1, x1, 16 - y0], "up": [x0, z0, x1, z1]}[face]
                for a, b in zip(expected, f["uv"]):
                    self.assertAlmostEqual(a, b, places=3, msg="%s %s" % (e["name"], face))
                count += 1
        self.assertEqual(52, count)

    def test_emission_on_screen_and_nose_lamps_only(self):
        """Écran du pupitre (émission 10, la fenêtre CK_SCREEN de la façade) et feux ronds du nez (émission 8, zone « lamp »), sans
        ombrage ; rien d'autre n'émet ni ne perd son ombrage."""
        lit = {}
        for e in self.elements():
            on = "light_emission" in e
            self.assertEqual(on, e.get("shade") is False, e["name"])
            if on:
                lit[e["name"]] = e["light_emission"]
                for f in e["faces"].values():
                    self.assertEqual("#console", f["texture"], e["name"])
                    if e["name"] == "pupitre, écran":
                        self.assertEqual(list(ba.CK_SCREEN), f["uv"])
                    else:
                        self.assertEqual(["lamp"], zones_of("console", f["uv"], "cockpit"), e["name"])
        self.assertEqual({"pupitre, écran": 10, "nez, feu ouest": 8, "nez, feu est": 8}, lit)

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        """Projet Java 1.21.11 (« shade »: false exporté) ; textures communes et propres en chemins relatifs, embarquées identiques
        aux PNG commités ; la texture du mannequin (repère de cotes, jamais exportée) seule n'a pas de fichier."""
        with open(CK_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({c + ".png" for c in CK_COMMONS} | {"cockpit_%s.png" % r for r in CK_ROLES} | {"cockpit_mannequin.png"},
                         {t["name"] for t in model["textures"]})
        mannequin = next(i for i, t in enumerate(model["textures"]) if t["name"] == "cockpit_mannequin.png")
        for e in model["elements"]:
            if any(f.get("texture") == mannequin for f in e["faces"].values()):
                self.assertIs(False, e.get("export"), e["name"])
        for t in model["textures"]:
            if t["name"] == "cockpit_mannequin.png":
                continue
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.size, embedded.size, t["name"])
            a, b = committed.tobytes(), embedded.tobytes()
            for k0 in range(0, len(a), 4):                  # le canvas de Blockbench prémultiplie l'alpha : ±2 sur le RVB des
                p, q = a[k0:k0 + 4], b[k0:k0 + 4]           # texels translucides, alpha exact
                tol = 0 if p[3] == 255 else 2
                self.assertEqual(p[3], q[3], t["name"])
                self.assertTrue(all(abs(p[k] - q[k]) <= tol for k in range(3)), (t["name"], p, q))


CS_MAQUETTE = os.path.join(ROOT, "tools", "maquettes", "conveyor_sorter.json")
CS_BBMODEL = os.path.join(ROOT, "tools", "maquettes", "blockbench", "conveyor_sorter.bbmodel")
CS_ROLES = {"casing", "bay", "ports"}
CS_LED = {"led", "led_side"}
CS_OUT = {"out_face", "out_collar", "out_flange", "out_flange_side"}
CS_IN = {"in_flange", "in_flange_side"}
# quart de tour (x, y, z) -> (16 - y, x, z) autour de l'axe z : direction des faces, axe et signe des rotations d'élément
CS_TURN_FACE = {"north": "north", "south": "south", "up": "west", "west": "down", "down": "east", "east": "up"}
CS_TURN_AXIS = {"x": ("y", 1), "y": ("x", -1), "z": ("z", 1)}



class PassengerCabinTest(unittest.TestCase):
    """Peintre de la cabine passager : deux rôles repeints dans les zones du cockpit, vitrage et tôle laissés au cockpit."""

    def test_only_two_roles_are_repainted(self):
        """Capitonnage et pupitre seulement, opaques, déterministes, et différents de ceux du cockpit."""
        roles, cockpit = ba.texture_set("passenger_cabin"), ba.texture_set("cockpit")
        self.assertEqual({"seat", "console"}, set(roles))
        for role, fn in roles.items():
            name = "passenger_cabin_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            self.assertTrue(all(p[3] == 255 for row in t.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")
            other = cockpit[role]("cockpit_" + role)
            changed = sum(a != b for ra, rb in zip(t.px, other.px) for a, b in zip(ra, rb))
            self.assertGreater(changed, 300, name)

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("passenger_cabin").items():
            name = "passenger_cabin_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_shared_textures_are_not_copied(self):
        """Le vitrage et la tôle sont ceux du cockpit (MultiCellModels, sharedRoles) : aucune copie sous le nom de la cabine passager."""
        for role in ("canopy", "mass"):
            for suffix in ("", "_partial", "_damaged"):
                path = os.path.join(ac.TEXTURES, "passenger_cabin_" + role + suffix + ".png")
                self.assertFalse(os.path.exists(path), path)


class ConveyorSorterTest(unittest.TestCase):
    """Peintre et maquette du trieur de convoyeurs : rôles, PNG commités, zones uv, invariance par roulis, ports, émission et
    .bbmodel."""

    def elements(self):
        with open(CS_MAQUETTE, encoding="utf-8") as fh:
            return json.load(fh)["elements"]

    def face_zones(self, f):
        role = f["texture"][1:]
        return role, tuple(sorted(zones_of(role, f["uv"], "conveyor_sorter"))) if role != "se_dark" else ()

    def test_roles(self):
        roles = ba.texture_set("conveyor_sorter")
        self.assertEqual(CS_ROLES, set(roles))
        self.assertFalse(CS_ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(CS_ROLES & {"frame", "panel", "top", "core"})
        for role, fn in roles.items():
            name = "conveyor_sorter_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set("conveyor_sorter").items():
            name = "conveyor_sorter_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES["conveyor_sorter"]
        self.assertEqual(CS_ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Uv explicites partout, à la taille de la face (rotation comprise) ; rôles propres et se_port dans une zone de leur rôle,
        se_dark (bouts du noyau) dans la tuile."""
        own = 0
        for e in self.elements():
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role == "se_dark":
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    continue
                self.assertIn(role, CS_ROLES | {"se_port"}, label)
                self.assertTrue(zones_of(role, f["uv"], "conveyor_sorter"), label)
                own += role != "se_port"
        self.assertEqual(136, own)   # 143 faces, dont 2 en se_dark (bouts du noyau) et 5 en se_port (manchon d'entrée)

    def test_invariant_under_a_quarter_turn_about_z(self):
        """Hors voyant, la maquette se superpose à elle-même tournée d'un quart de tour autour de l'axe z (boîtes, rotations
        d'élément, faces, rôles et zones) : les quatre flancs sont identiques et disent le sens quel que soit le roulis."""
        def r3(v):
            return tuple(round(c, 3) for c in v)

        def signature(e, turn):
            (x0, y0, z0), (x1, y1, z1) = e["from"], e["to"]
            box = ((16 - y1, x0, z0), (16 - y0, x1, z1)) if turn else (tuple(e["from"]), tuple(e["to"]))
            rot = e.get("rotation")
            if rot and rot.get("angle"):
                axis, angle, origin = rot["axis"], rot["angle"], rot["origin"]
                if turn:
                    axis, sign = CS_TURN_AXIS[axis]
                    angle, origin = sign * angle, (16 - origin[1], origin[0], origin[2])
                rot = (axis, angle, r3(origin))
            else:
                rot = None
            faces = tuple(sorted((CS_TURN_FACE[d] if turn else d,) + self.face_zones(f) for d, f in e["faces"].items()))
            return r3(box[0]), r3(box[1]), rot, faces

        body = [e for e in self.elements() if "light_emission" not in e]
        self.assertEqual(sorted(map(repr, (signature(e, False) for e in body))),
                         sorted(map(repr, (signature(e, True) for e in body))))

    def test_ports_at_the_ends_only(self):
        """Sortie (zones out_*) dans la baie avant (z <= 3), entrée (se_port, zones in_*) dans la baie arrière (z >= 13), toutes deux
        dans la zone réservée 8 × 8 du port (4..12) : aucun manchon sur les flancs."""
        seen = set()
        for e in self.elements():
            (x0, y0, z0), (x1, y1, z1) = e["from"], e["to"]
            for f in e["faces"].values():
                role, zones = self.face_zones(f)
                end = "out" if set(zones) & CS_OUT else "in" if role == "se_port" or set(zones) & CS_IN else None
                if end is None:
                    continue
                seen.add(end)
                self.assertTrue(4 <= x0 and x1 <= 12 and 4 <= y0 and y1 <= 12, e["name"])
                self.assertTrue(z1 <= 3 if end == "out" else z0 >= 13, e["name"])
        self.assertEqual({"out", "in"}, seen)

    def test_emission_only_on_the_led(self):
        elements = self.elements()
        emissive = [e for e in elements if "light_emission" in e]
        self.assertEqual(1, len(emissive))
        led = emissive[0]
        self.assertEqual(15, led["light_emission"])
        self.assertIs(False, led.get("shade"))
        self.assertEqual({"#ports"}, {f["texture"] for f in led["faces"].values()})
        for e in elements:
            for f in e["faces"].values():
                lit = bool(set(self.face_zones(f)[1]) & CS_LED)
                self.assertEqual(e is led, lit, e["name"])

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        with open(CS_BBMODEL, encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({"block": "conveyor_sorter", "size": [1, 1, 1], "particle": "casing"}, model.get("unhandled_root_fields"))
        self.assertEqual({"se_dark.png", "se_port.png"} | {"conveyor_sorter_%s.png" % r for r in CS_ROLES},
                         {t["name"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


class SmallBlockChecks:
    """Contrôles communs aux blocs 1 × 1 × 1 nouveaux, modelés dans Blockbench (commande à distance, caméra) : rôles, PNG commités,
    zones uv, uv de la maquette dans une zone à la taille de la face, voyants seuls émissifs et seuls sans ombrage, zones de façade
    au nord et de dos au sud, .bbmodel. Chaque classe fixe BLOCK, ROLES, COMMONS (matières se_* en uv projetées), OWN_FACES,
    PARTICLE, LIT ({nom d'élément : (émission, zones)}), NORTH_ONLY et SOUTH_ONLY (ensembles de (rôle, zone))."""
    BLOCK = ROLES = COMMONS = OWN_FACES = PARTICLE = LIT = None
    NORTH_ONLY = SOUTH_ONLY = frozenset()

    @staticmethod
    def turns(e):
        """Rotations non nulles d'un élément, formes mono-axe et d'Euler comprises (lues comme le jeu) : [(axe, angle)]."""
        return [(axis, angle) for axis, angle in mm.rotation_steps(e.get("rotation")) if abs(angle) > EPS]

    def maquette(self):
        with open(os.path.join(ROOT, "tools", "maquettes", self.BLOCK + ".json"), encoding="utf-8") as fh:
            return json.load(fh)

    def elements(self):
        return self.maquette()["elements"]

    def face_zones(self, f):
        role = f["texture"][1:]
        return role, tuple(sorted(zones_of(role, f["uv"], self.BLOCK))) if role in self.ROLES else ()

    def test_roles(self):
        roles = ba.texture_set(self.BLOCK)
        self.assertEqual(self.ROLES, set(roles))
        self.assertFalse(self.ROLES & set(mm.COMMON_SLOTS))
        self.assertFalse(self.ROLES & {"frame", "panel", "top", "core"})
        for role, fn in roles.items():
            name = self.BLOCK + "_" + role
            t = fn(name)
            self.assertEqual(32, t.n, name)
            for tex in (t, ac.stage_damaged(t, name, ba.NS)):
                self.assertTrue(all(p[3] == 255 for row in tex.px for p in row), name)
            self.assertEqual(t.px, fn(name).px, name + " : génération non déterministe")

    def test_committed_pngs_match_generator(self):
        for role, fn in ba.texture_set(self.BLOCK).items():
            name = self.BLOCK + "_" + role
            t = fn(name)
            for suffix, tex in (("", t), ("_partial", ac.stage_partial(t, name, ba.NS)), ("_damaged", ac.stage_damaged(t, name, ba.NS))):
                path = os.path.join(ac.TEXTURES, name + suffix + ".png")
                self.assertTrue(same_pixels(tex, path), path)

    def test_zones_inside_tile_disjoint_and_small_ones_in_a_quadrant(self):
        zones = ba.BLOCK_ZONES[self.BLOCK]
        self.assertEqual(self.ROLES, {role for role, _ in zones})
        for (role, zone), rect in zones.items():
            u0, v0, u1, v1 = rect
            self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (role, zone))
            self.assertTrue(all(abs(2 * c - round(2 * c)) < EPS for c in rect), (role, zone))
            if max(u1 - u0, v1 - v0) < 8:
                self.assertEqual(1, len({(x // 16, y // 16) for x, y in zone_texels(rect)}), (role, zone))
        for (r1, z1), rect1 in zones.items():
            for (r2, z2), rect2 in zones.items():
                if r1 == r2 and z1 < z2:
                    self.assertFalse(zone_texels(rect1) & zone_texels(rect2), (r1, z1, z2))

    def test_maquette_uvs_inside_their_zone_at_face_size(self):
        """Uv explicites partout, à la taille de la face (rotation comprise) ; rôles propres dans une zone de leur rôle, matières
        communes dans la tuile ; maquette 1 × 1 × 1 dont chaque pièce, une fois tournée, reste dans le cube ; particule sur la
        carrosserie."""
        m = self.maquette()
        self.assertEqual([1, 1, 1], m["size"])
        self.assertEqual(self.PARTICLE, m["particle"])
        own = 0
        for e in m["elements"]:
            self.assertTrue(all(-EPS <= c <= 16 + EPS for q in mm.corners(e) for c in q), e["name"])   # rotation comprise
            for face, f in e["faces"].items():
                role = f["texture"][1:]
                self.assertNotEqual("proj", f["uv"], e["name"])
                u0, v0, u1, v1 = f["uv"]
                lo_u, hi_u, lo_v, hi_v = min(u0, u1), max(u0, u1), min(v0, v1), max(v0, v1)
                w, h = face_size(e, face)
                if f.get("rotation", 0) in (90, 270):
                    w, h = h, w
                label = "%s %s %s" % (e["name"], face, f["uv"])
                self.assertAlmostEqual(w, hi_u - lo_u, places=3, msg=label)
                self.assertAlmostEqual(h, hi_v - lo_v, places=3, msg=label)
                if role in self.COMMONS:
                    self.assertTrue(0 <= lo_u and hi_u <= 16 and 0 <= lo_v and hi_v <= 16, label)
                    continue
                self.assertIn(role, self.ROLES, label)
                self.assertTrue(zones_of(role, f["uv"], self.BLOCK), label)
                own += 1
        self.assertEqual(self.OWN_FACES, own)
        self.assertLessEqual(sum(len(e["faces"]) for e in m["elements"]), mm.BUDGET_FEATURE)

    def test_emission_only_on_the_lights(self):
        """Seuls les éléments de LIT émettent, eux seuls sont sans ombrage (GUIDE §6.3), et eux seuls portent leurs zones (aucune
        vitre allumée ailleurs)."""
        elements = self.elements()
        self.assertEqual(set(self.LIT), {e["name"] for e in elements if "light_emission" in e})
        self.assertEqual(set(self.LIT), {e["name"] for e in elements if e.get("shade") is False})
        lit_zones = set().union(*(zones for _, zones in self.LIT.values()))
        for e in elements:
            zones = {z for f in e["faces"].values() for z in self.face_zones(f)[1]}
            if e["name"] in self.LIT:
                level, own = self.LIT[e["name"]]
                self.assertEqual(level, e["light_emission"], e["name"])
                self.assertIs(False, e.get("shade"), e["name"])
                self.assertTrue(zones and zones <= own, (e["name"], zones))
            else:
                self.assertFalse(zones & lit_zones, e["name"])

    def test_faces_by_zone_point_where_they_should(self):
        """Les zones de façade ne servent qu'au nord (avant du bloc), celles du dos qu'au sud."""
        for e in self.elements():
            for d, f in e["faces"].items():
                role, zones = self.face_zones(f)
                for z in zones:
                    if (role, z) in self.NORTH_ONLY:
                        self.assertEqual("north", d, (e["name"], z))
                    if (role, z) in self.SOUTH_ONLY:
                        self.assertEqual("south", d, (e["name"], z))

    def test_bbmodel_embeds_committed_textures_with_relative_paths(self):
        with open(os.path.join(ROOT, "tools", "maquettes", "blockbench", self.BLOCK + ".bbmodel"), encoding="utf-8") as fh:
            model = json.load(fh)
        self.assertEqual("java_block", model["meta"]["model_format"])
        self.assertEqual("1.21.11", model.get("java_block_version"))
        self.assertEqual({"block": self.BLOCK, "size": [1, 1, 1], "particle": self.PARTICLE}, model.get("unhandled_root_fields"))
        self.assertEqual({c + ".png" for c in self.COMMONS} | {"%s_%s.png" % (self.BLOCK, r) for r in self.ROLES},
                         {t["name"] for t in model["textures"]})
        self.assertEqual(self.ROLES | self.COMMONS, {t["id"] for t in model["textures"]})
        for t in model["textures"]:
            self.assertFalse(t.get("path"), t["name"])
            rel = t["relative_path"]
            self.assertTrue(rel.startswith("../../../src/main/resources/assets/spacecraft/textures/block/"), rel)
            embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
            committed = Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA")
            self.assertEqual(committed.tobytes(), embedded.tobytes(), t["name"])


class RemoteControlTest(SmallBlockChecks, unittest.TestCase):
    """Commande à distance (bloc nouveau) : caisson à cadre, baie avant à écran de liaison et voyant, parabole inclinée vers l'avant
    sur deux étriers ambre."""
    BLOCK, PARTICLE, OWN_FACES = "remote_control", "casing", 89   # 94 faces, dont 5 en se_plate (plaque basse, flancs et pont)
    ROLES, COMMONS = {"casing", "console", "dish"}, {"se_plate"}
    LIT = {"écran": (10, {"screen", "screen_side"}), "voyant": (15, {"led", "led_side"})}
    NORTH_ONLY = {("console", "bay"), ("console", "screen"), ("console", "led"), ("dish", "face")}
    SOUTH_ONLY = {("casing", "back"), ("dish", "back"), ("dish", "hub")}
    DISH = {"parabole, bras horizontal", "parabole, bras vertical", "moyeu", "hampe du cornet", "cornet"}

    def test_dish_tilted_forward_on_one_axis_inside_the_cube(self):
        """Les cinq pièces de la parabole, et elles seules, tournent de 22,5° autour du même axe x (une seule rotation chacune,
        formes d'Euler comprises) : la tête radio regarde l'avant et le haut, cornet devant le disque, sans sortir du cube."""
        elements = self.elements()
        tilted = {e["name"]: e for e in elements if self.turns(e)}
        self.assertEqual(self.DISH, set(tilted))
        for e in tilted.values():
            self.assertEqual([("x", 22.5)], self.turns(e), e["name"])
            self.assertEqual([8, 12.3, 8], e["rotation"]["origin"], e["name"])
            self.assertTrue(all(-EPS <= c <= 16 + EPS for p in mm.corners(e) for c in p), e["name"])
        horn = max(p[2] for p in mm.corners(tilted["cornet"]))
        disc = min(p[2] for p in mm.corners(tilted["parabole, bras horizontal"]))
        self.assertLess(horn, disc)

    def test_painted_bezel_matches_the_screen_and_the_led(self):
        """RC_SCREEN et RC_LED (lunette et logement peints sur le fond de baie) suivent l'écran et le voyant de la maquette."""
        by_name = {e["name"]: e for e in self.elements()}
        for name, rect in (("écran", ba.RC_SCREEN), ("voyant", ba.RC_LED)):
            e = by_name[name]
            self.assertEqual(tuple(rect), (e["from"][0], e["from"][1], e["to"][0], e["to"][1]), name)

    def test_no_conveyor_port(self):
        self.assertFalse({f["texture"] for e in self.elements() for f in e["faces"].values()} & {"#se_port", "#panel_port"})


class CameraTest(SmallBlockChecks, unittest.TestCase):
    """Caméra (bloc nouveau) : caméra de surveillance sur platine, lentille au nord, qui ne remplit pas le cube."""
    BLOCK, PARTICLE, OWN_FACES = "camera", "housing", 62   # 74 faces, dont 6 en se_dark, 4 en se_chrome et 2 en se_plate
    ROLES, COMMONS = {"housing", "optics"}, {"se_dark", "se_plate", "se_chrome"}
    LIT = {"voyant": (15, {"led", "led_side"})}
    NORTH_ONLY = {("optics", "lens"), ("optics", "ring_front"), ("housing", "rf_front")}

    def test_small_on_a_plate_and_looking_north(self):
        """Aucune pièce tournée (formes d'Euler comprises) ; seule la platine touche l'enveloppe, et seulement au dos (z = 16, côté
        support) ; lentille d'une seule face, au nord, au centre, en retrait derrière l'avant de la bague et devant tous les avants du
        fût ; avants du fût en gradins de 1 px (GUIDE §3.5)."""
        elements = self.elements()
        self.assertFalse([e["name"] for e in elements if self.turns(e)])
        for e in elements:
            (x0, y0, z0), (x1, y1, z1) = e["from"], e["to"]
            touches = {x0 <= 0, x1 >= 16, y0 <= 0, y1 >= 16, z0 <= 0}
            self.assertNotIn(True, touches, e["name"])
            self.assertEqual(e["name"] == "platine", z1 >= 16, e["name"])
        lens = [e for e in elements if any(self.face_zones(f)[1] == ("lens",) for f in e["faces"].values())]
        self.assertEqual(["lentille"], [e["name"] for e in lens])
        self.assertEqual(["north"], list(lens[0]["faces"]))
        lens_z = lens[0]["from"][2]
        ring = [e for e in elements if any(self.face_zones(f)[1] == ("ring_front",) for f in e["faces"].values())]
        self.assertEqual(4, len(ring))
        self.assertLess(max(e["from"][2] for e in ring), lens_z)          # la bague déborde devant la lentille
        barrel = sorted(e["from"][2] for e in elements if self.face_zones(e["faces"].get("north", {"texture": "#x", "uv": [0] * 4}))[1]
                        == ("cap",))
        self.assertEqual([3, 4, 5], barrel)                               # cœur C, bras B, bras A : gradins de 1 px
        self.assertLess(lens_z, barrel[0])
        self.assertTrue(4 <= lens[0]["from"][0] and lens[0]["to"][0] <= 12 and 4 <= lens[0]["from"][1] and lens[0]["to"][1] <= 12)


class PlancheTest(unittest.TestCase):
    def test_build(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "a.png")
            Image.new("RGBA", (32, 32), (200, 100, 50, 255)).save(p)
            sheet = planche.build([planche.split_item(p + "::Titre"), ("absent.png", "manquante")], "Planche", 2, 128)
            self.assertEqual(sheet.size[0], 16 + 2 * (128 + 16))


if __name__ == "__main__":
    unittest.main()
