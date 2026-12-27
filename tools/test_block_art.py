#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/art_common.py, tools/block_art.py et tools/planche.py (refonte des blocs, lot A) :
  - non-régression : les textures des six propulseurs, régénérées par thruster_art.texture_set, sont identiques au pixel aux PNG
    commités (validées par le joueur : pas un pixel ne change) ;
  - les matières se_* sont en 32 × 32, avec leurs paliers, complet et endommagé opaques, et se régénèrent à l'identique ;
  - tous les blocs peints : PNG du mod = générateur, paliers des pièces rondes repris compris (art_retouches), zones uv dans la tuile,
    projet .bbmodel au nom du bloc, chemins relatifs et textures en service embarquées ;
  - les 18 anciens blocs redessinés le 2026-12-24 : zones disjointes, deux texels par pixel sur chaque face, émissions des lampes seules
    et seulement dans leur état, cabine qui partage verrière et coque du cockpit, vitrage translucide, assise et dossier des sièges là
    où le joueur est posé ;
  - la planche s'assemble.

Usage : python -I -X utf8 tools/test_block_art.py
"""
import base64
import contextlib
import io
import json
import os
import re
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

from PIL import Image  # noqa: E402

import art_common as ac  # noqa: E402
import art_retouches  # noqa: E402
import block_art as ba  # noqa: E402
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
    def test_blocks(self):
        """L'assembleur, puis les blocs des familles, chacun une seule fois et peint par un seul module."""
        self.assertEqual("assembler", ba.TEXTURE_BLOCKS[0])
        self.assertEqual(len(ba.TEXTURE_BLOCKS), len(set(ba.TEXTURE_BLOCKS)))
        self.assertEqual(set(ba.TEXTURE_BLOCKS[1:]), {b for f in ba.FAMILIES for b in f.BLOCK_ROLES})
        self.assertLessEqual(set(REDESIGNED) | {"passenger_cabin"}, set(ba.TEXTURE_BLOCKS))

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


ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class FamilyBlocksTest(unittest.TestCase):
    """Tous les blocs peints ici ou par une famille (ba.FAMILIES) : contrôles communs, sans rien figer du dessin."""

    def test_textures_are_generated_and_zones_fit(self):
        """Chaque PNG du mod est celui que le générateur écrit, paliers repris par art_retouches compris."""
        with tempfile.TemporaryDirectory() as d, contextlib.redirect_stdout(io.StringIO()):
            for block in ba.TEXTURE_BLOCKS:
                roles = ba.texture_set(block)
                for (role, zone), (u0, v0, u1, v1) in ba.BLOCK_ZONES[block].items():
                    self.assertIn(role, ba.texture_set("cockpit") if block == "passenger_cabin" else roles, (block, zone))
                    self.assertTrue(0 <= u0 < u1 <= 16 and 0 <= v0 < v1 <= 16, (block, role, zone))
                ba.write_textures(block, True, d)
            names = sorted(os.listdir(d))
            self.assertEqual(3 * sum(len(ba.texture_set(block)) for block in ba.TEXTURE_BLOCKS), len(names))
            for name in names:
                painted, committed = (Image.open(os.path.join(folder, name)).convert("RGBA") for folder in (d, ac.TEXTURES))
                self.assertEqual((painted.size, painted.tobytes()), (committed.size, committed.tobytes()), name)

    def test_round_pieces_keep_their_reworked_stages(self):
        """Les paliers repris diffèrent bien du dérivé standard : l'appel qui suit write_set n'est pas perdu."""
        with tempfile.TemporaryDirectory() as d, contextlib.redirect_stdout(io.StringIO()):
            for block in ("gyroscope", "survival_kit", "large_hydrogen_thruster"):
                ac.write_set(block, ba.texture_set(block), ba.NS, d)
                standard = {name: Image.open(os.path.join(d, name)).convert("RGBA").tobytes() for name in os.listdir(d)}
                reworked = art_retouches.corriger_paliers(block, d)
                self.assertTrue(reworked, block)
                for name in reworked:
                    self.assertNotEqual(standard[name + ".png"], Image.open(os.path.join(d, name + ".png")).convert("RGBA").tobytes(), name)

    def test_bbmodels_embed_current_textures_with_relative_paths(self):
        for block in ba.TEXTURE_BLOCKS:
            if block == "passenger_cabin":      # gabarits et projet du cockpit
                continue
            with open(os.path.join(ROOT, "tools", "maquettes", "blockbench", block + ".bbmodel"), encoding="utf-8") as fh:
                project = json.load(fh)
            self.assertEqual("java_block", project["meta"]["model_format"], block)
            self.assertEqual(block, project["name"])
            names = {t["name"] for t in project["textures"]}
            for t in project["textures"]:
                self.assertFalse(t.get("path"), (block, t["name"]))
                self.assertEqual("../../../src/main/resources/assets/spacecraft/textures/block/" + t["name"], t["relative_path"])
                embedded = Image.open(io.BytesIO(base64.b64decode(t["source"].split(",", 1)[1]))).convert("RGBA")
                self.assertEqual(Image.open(os.path.join(ac.TEXTURES, t["name"])).convert("RGBA").tobytes(), embedded.tobytes(), (block, t["name"]))
            for role in ba.texture_set(block):
                self.assertIn("%s_%s.png" % (block, role), names, "rôle peint mais inutilisé")


# Blocs redessinés le 2026-12-24 : émissions (rôle : niveaux) de la maquette, et celles qui n'existent que dans un état visible.
REDESIGNED = {
    "cockpit": ({"livree": {10, 13}}, False), "camera": ({"viseur": {15}}, False), "remote_control": ({"liaison": {10, 15}}, False),
    "conveyor_sorter": ({"manchon": {15}}, False), "pilot_seat": ({"commandes": {9}}, False), "passenger_seat": ({}, False),
    "battery": ({"meter": {12}}, True), "advanced_battery": ({"meter": {12}}, True), "refinery": ({"melt": {14}}, True),
    "small_reactor": ({"core": {15}}, True), "large_reactor": ({"belt": {15}}, True), "survival_kit": ({"desk": {11}}, False),
    "atmospheric_thruster": ({}, False), "large_atmospheric_thruster": ({}, False),
    "ion_thruster": ({"buse": {12, 14, 15}}, False), "large_ion_thruster": ({"emission": {12, 14, 15}}, False),
    "hydrogen_thruster": ({"gorge": {13}}, False), "large_hydrogen_thruster": ({"lueur": {13}, "echine": {12}}, False)}
EPS = 1e-3


def face_size(element, face):
    """Taille (largeur, hauteur) d'une face en px de modèle, dans le repère de l'élément (la rotation d'élément ne change rien)."""
    (x0, y0, z0), (x1, y1, z1) = element["from"], element["to"]
    dx, dy, dz = x1 - x0, y1 - y0, z1 - z0
    return {"north": (dx, dy), "south": (dx, dy), "east": (dz, dy), "west": (dz, dy), "up": (dx, dz), "down": (dx, dz)}[face]


def maquette(block):
    with open(os.path.join(ROOT, "tools", "maquettes", block + ".json"), encoding="utf-8") as fh:
        return json.load(fh)


def own_faces(block):
    """Faces (élément, direction, face, rôle) peintes par un rôle propre au bloc."""
    for e in maquette(block)["elements"]:
        for d, f in e["faces"].items():
            role = f["texture"].lstrip("#")
            if not role.startswith("se_"):
                yield e, d, f, role


class RedesignedBlocksTest(unittest.TestCase):
    """Les 18 anciens blocs redessinés : ce que leur maquette et leurs textures doivent garder, sans rien figer du dessin."""

    def test_zones_of_a_role_are_disjoint(self):
        for block in REDESIGNED:
            zones = sorted(ba.BLOCK_ZONES[block].items())
            for i, ((role, name), a) in enumerate(zones):
                for (role2, name2), b in zones[i + 1:]:
                    # Petit ionique : le bord de la tuyère reprend exprès une rangée de son disque.
                    if role == role2 and block != "ion_thruster":
                        apart = min(a[2], b[2]) - max(a[0], b[0]) <= EPS or min(a[3], b[3]) - max(a[1], b[1]) <= EPS
                        self.assertTrue(apart, (block, role, name, name2))

    def test_texels_keep_their_size_on_every_face(self):
        """Deux texels par pixel partout : l'uv d'une face a la taille de la face, dans la tuile."""
        for block in REDESIGNED:
            roles = set(ba.texture_set(block))
            for e, d, f, role in own_faces(block):
                self.assertIn(role, roles, (block, e["name"], d))
                if f["uv"] == "proj":
                    continue
                u0, v0, u1, v1 = f["uv"]
                self.assertTrue(all(-EPS <= v <= 16 + EPS for v in f["uv"]), (block, e["name"], d, f["uv"]))
                w, h = face_size(e, d)
                if f.get("rotation", 0) % 180 == 90:
                    w, h = h, w
                self.assertTrue(abs(abs(u1 - u0) - w) <= 0.02 and abs(abs(v1 - v0) - h) <= 0.02, (block, e["name"], d, f["uv"], (w, h)))

    def test_emission(self):
        """Seules les lampes émettent, sans ombrage ; celles d'un état visible (charge, marche) manquent au repos."""
        for block, (expected, state_only) in REDESIGNED.items():
            model = maquette(block)
            levels = {}
            for e in model["elements"]:
                if not e.get("light_emission"):
                    self.assertNotEqual(False, e.get("shade"), (block, e["name"]))
                    continue
                self.assertIs(False, e.get("shade"), (block, e["name"]))
                self.assertEqual(state_only, "when" in e, (block, e["name"]))
                if state_only:
                    self.assertNotIn(model["state"]["values"][0], e["when"], (block, e["name"]))
                for f in e["faces"].values():
                    levels.setdefault(f["texture"].lstrip("#"), set()).add(e["light_emission"])
            self.assertEqual(expected, levels, block)

    def test_cabin_paints_only_its_livery_and_its_seat(self):
        self.assertEqual({"livree", "siege"}, set(ba.texture_set("passenger_cabin")))
        self.assertEqual({"livree", "siege", "coque", "verriere"}, set(ba.texture_set("cockpit")))
        for shared in ("coque", "verriere"):
            self.assertFalse(os.path.exists(os.path.join(ac.TEXTURES, "passenger_cabin_%s.png" % shared)), shared)

    def test_canopy_is_glass_and_nothing_else_is(self):
        """Vitrage teinté : aucun texel vide (couche translucide), ni plein sauf l'éclat d'un vitrage endommagé ; les autres rôles sont pleins."""
        for role in ba.texture_set("cockpit"):
            for suffix in ("", "_damaged"):
                alphas = Image.open(os.path.join(ac.TEXTURES, "cockpit_%s%s.png" % (role, suffix))).convert("RGBA").getchannel("A").getextrema()
                glass = 0 < alphas[0] < 255 and (alphas[1] < 255 or suffix)
                self.assertTrue(glass if role == "verriere" else alphas == (255, 255), (role, suffix, alphas))

    def test_seats_share_the_shape_that_the_passenger_leans_on(self):
        """Assise à 7 px et dossier incliné de 12° au même endroit sur les deux sièges : PilotSeatBlock y pose le joueur."""
        for block in ("pilot_seat", "passenger_seat"):
            pieces = {e["name"]: e for e in maquette(block)["elements"]}
            self.assertEqual(7, pieces["coussin d'assise"]["to"][1], block)
            back = pieces["coussin de dossier"]
            self.assertEqual((10, 12, [8, 5.5, 11]), (back["from"][2], back["rotation"]["angle"], back["rotation"]["origin"]), block)


class PlancheTest(unittest.TestCase):
    def test_build(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "a.png")
            Image.new("RGBA", (32, 32), (200, 100, 50, 255)).save(p)
            sheet = planche.build([planche.split_item(p + "::Titre"), ("absent.png", "manquante")], "Planche", 2, 128)
            self.assertEqual(sheet.size[0], 16 + 2 * (128 + 16))


if __name__ == "__main__":
    unittest.main()
