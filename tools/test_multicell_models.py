#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/multicell_models.py (MULTICELL_DESIGN, étape 7) : chaque règle du contrôle échoue sur un gabarit fautif et passe
sur un gabarit correct ; l'icône composite est centrée et mise à l'échelle ; les gabarits de débogage passent le contrôle ; la
découpe, les trous et les états visibles (variantes de gabarit par valeur, décision 6) ont leurs cas d'échec ; les rotations
d'élément suivent le jeu (mono-axe, et forme d'Euler x puis y puis z) dans la découpe, le recentrage, le contrôle et les icônes ;
les empreintes creuses (--absent, COCKPIT_L_DESIGN lot 1) n'ont ni gabarit, ni élément, ni débord dans une case absente.

Usage : python -I tools/test_multicell_models.py
"""
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import multicell_models as mm  # noqa: E402


def face(uv, texture="#panel", cullface=None, rotation=None):
    f = {"uv": uv, "texture": texture}
    if cullface:
        f["cullface"] = cullface
    if rotation:
        f["rotation"] = rotation
    return f


def cube(frm, to, faces):
    return {"from": frm, "to": to, "faces": faces}


class TemplateCase(unittest.TestCase):
    """Gabarits d'essai d'un bloc 1×1×2 dans un dossier temporaire (contrôles)."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.models = self.dir.name
        self.fp = mm.Footprint(1, 1, 2)

    def tearDown(self):
        self.dir.cleanup()

    def write(self, cell, model, suffix=""):
        mm.write_json(mm.template_path("bloc", cell, suffix, models=self.models), model)

    def good_front(self):
        # Case avant (0,0,0) : socle plein sans face au sud (joint), faces de l'enveloppe avec cullface.
        return {"textures": {"particle": "#panel"}, "elements": [cube([0, 0, 0], [16, 4, 16], {
            "north": face([0, 12, 16, 16], cullface="north"),
            "east": face([0, 12, 16, 16], cullface="east"),
            "west": face([0, 12, 16, 16], cullface="west"),
            "up": face([0, 0, 16, 16]),
            "down": face([0, 0, 16, 16], cullface="down"),
        })]}

    def good_back(self):
        return {"textures": {"particle": "#panel"}, "elements": [cube([0, 0, 0], [16, 4, 16], {
            "south": face([0, 12, 16, 16], cullface="south"),
            "east": face([0, 12, 16, 16], cullface="east"),
            "west": face([0, 12, 16, 16], cullface="west"),
            "up": face([0, 0, 16, 16]),
            "down": face([0, 0, 16, 16], cullface="down"),
        })]}

    def run_check(self, **kw):
        return mm.check("bloc", self.fp, models=self.models, **kw)

    def assertError(self, report, fragment):
        self.assertTrue(any(fragment in e for e in report.errors), "erreur « %s » attendue : %r" % (fragment, report.errors))


class CheckTest(TemplateCase):
    def test_from_to_outside_game_bounds_is_an_error(self):
        # Coins tournés dans la case, mais boîte non tournée hors de [−16, 32] : le jeu refuserait le modèle.
        model = self.good_front()
        model["elements"].append({"from": [7, -49, 2], "to": [9, -47, 6], "rotation": {"angle": 180, "axis": "z", "origin": [8, -20, 8]},
                                  "faces": {"up": face([0, 0, 2, 4])}})
        self.write((0, 0, 0), model)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "hors de [−16, 32]")

    def test_good_templates_pass(self):
        self.write((0, 0, 0), self.good_front())
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertEqual([], report.errors)
        self.assertEqual([], report.warnings)

    def test_missing_template(self):
        self.write((0, 0, 0), self.good_front())
        self.assertError(self.run_check(), "gabarit manquant")

    def test_interior_cell_must_have_no_template(self):
        self.fp = mm.Footprint(3, 3, 3)
        for cell in self.fp.cells():
            if not self.fp.interior(cell):
                self.write(cell, {"elements": []})
        self.write((1, 1, 1), {"elements": []})
        self.assertError(self.run_check(), "case intérieure 111")

    def test_face_on_internal_joint(self):
        front = self.good_front()
        front["elements"][0]["faces"]["south"] = face([0, 12, 16, 16])
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "plan de joint interne")

    def test_cullface_toward_another_cell(self):
        back = self.good_back()
        back["elements"].append(cube([4, 4, 0], [12, 6, 2], {"north": face([4, 10, 12, 12], cullface="north"),
                                                              "up": face([4, 0, 12, 2])}))
        self.write((0, 0, 0), self.good_front())
        self.write((0, 0, 1), back)
        report = self.run_check()
        self.assertError(report, "cullface north vers une autre case")

    def test_cullface_off_the_boundary(self):
        front = self.good_front()
        front["elements"][0]["faces"]["up"] = face([0, 0, 16, 16], cullface="up")
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "pas au bord de la case")

    def test_overhang(self):
        front = self.good_front()
        front["elements"].append(cube([4, 4, 12], [12, 6, 18], {"up": face([4, 0, 12, 6])}))
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertEqual([], [e for e in report.errors if "déborde" in e])
        self.assertTrue(any("déborde de 2.00 px vers south" in w for w in report.warnings), report.warnings)
        front["elements"][-1]["to"] = [12, 6, 22]
        front["elements"][-1]["faces"]["up"] = face([4, 0, 12, 10])
        self.write((0, 0, 0), front)
        self.assertError(self.run_check(), "déborde de 6.00 px")
        front["elements"][-1] = cube([4, 4, -2], [12, 6, 4], {"up": face([4, 0, 12, 6])})
        self.write((0, 0, 0), front)
        self.assertError(self.run_check(), "hors de l'emprise")

    def test_rotated_corner_outside_the_cell(self):
        front = self.good_front()
        front["elements"].append({"from": [2, 4, 0], "to": [14, 8, 2], "rotation": {"angle": -22.5, "axis": "x", "origin": [8, 4, 2]},
                                  "faces": {"up": face([2, 0, 14, 2])}})
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "coin d'un élément tourné")

    def test_rotated_overhang_within_footprint_is_a_warning(self):
        # GUIDE §4.2 : un élément tourné peut déborder de 4 px au plus sur une case voisine du même bloc (avertissement).
        front = self.good_front()
        front["elements"].append({"from": [6, 6, 12], "to": [10, 8, 16], "rotation": {"angle": 22.5, "axis": "x", "origin": [8, 7, 14]},
                                  "faces": {"up": face([6, 0, 10, 4])}})
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertEqual([], [e for e in report.errors if "tourné" in e], report.errors)
        self.assertTrue(any("élément tourné qui déborde" in w for w in report.warnings), report.warnings)
        front["elements"][-1] = {"from": [6, 6, 8], "to": [10, 8, 24], "rotation": {"angle": 0.5, "axis": "x", "origin": [8, 7, 16]},
                                 "faces": {"up": face([6, 0, 10, 16])}}
        self.write((0, 0, 0), front)
        self.assertError(self.run_check(), "coin d'un élément tourné hors de sa case de 8")

    def test_coplanar_faces(self):
        front = self.good_front()
        front["elements"].append(cube([2, 2, 2], [6, 4, 6], {"up": face([2, 2, 6, 6])}))
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "coplanaires superposées")

    def test_stretched_uv_and_rotation(self):
        front = self.good_front()
        front["elements"][0]["faces"]["north"] = face([0, 12, 16, 15], cullface="north")
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "étirée")
        front["elements"][0]["faces"]["north"] = face([12, 0, 16, 16], cullface="north", rotation=90)
        self.write((0, 0, 0), front)
        self.assertEqual([], [e for e in self.run_check().errors if "étirée" in e])

    def test_missing_uv(self):
        front = self.good_front()
        del front["elements"][0]["faces"]["up"]["uv"]
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "uv absente")

    def test_undeclared_texture(self):
        front = self.good_front()
        front["elements"][0]["faces"]["up"]["texture"] = "#head"
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "hors des emplacements déclarés")
        self.assertEqual([], [e for e in self.run_check(roles=("head",)).errors if "emplacements" in e])

    def test_se_materials_are_implicit_slots(self):
        for slot in ("se_plate", "se_dark", "se_chrome", "se_copper", "se_hazard", "se_grate", "se_vent", "se_port"):
            self.assertIn(slot, mm.COMMON_SLOTS)
            front = self.good_front()
            front["elements"][0]["faces"]["up"]["texture"] = "#" + slot
            self.write((0, 0, 0), front)
            self.write((0, 0, 1), self.good_back())
            self.assertEqual([], [e for e in self.run_check().errors if "emplacements" in e], slot)

    def test_unlit_must_be_an_exact_copy(self):
        front = self.good_front()
        front["elements"].append(cube([4, 8, 1], [10, 12, 2], {"north": face([0, 0, 6, 4], texture="#common")}))
        front["elements"][-1]["light_emission"] = 10
        front["elements"][-1]["shade"] = False
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        self.assertError(self.run_check(), "sans gabarit _unlit")
        self.write((0, 0, 0), front, "_unlit")
        self.assertError(self.run_check(), "copie exacte")
        self.write((0, 0, 0), mm.strip_emission(front), "_unlit")
        self.assertEqual([], [e for e in self.run_check().errors if "_unlit" in e])

    def test_quad_budget(self):
        front = self.good_front()
        for i in range(60):
            front["elements"].append(cube([1, 4 + i * 0.1, 1], [2, 4.05 + i * 0.1, 2], {"up": face([1, 1, 2, 2])}))
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertError(report, "budget 60")
        self.assertError(report, "plafond 60")
        self.assertEqual([], [e for e in self.run_check(features=((0, 0, 0),)).errors if "budget" in e])

    def test_envelope_face_without_cullface_warns(self):
        front = self.good_front()
        del front["elements"][0]["faces"]["north"]["cullface"]
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertTrue(any("sans cullface" in w for w in report.warnings), report.warnings)

    def test_euler_rotation_is_checked_like_single_axis(self):
        # Segment incliné en forme d'Euler (x puis z) : coins tournés contrôlés, cullface et rescale refusés comme en mono-axe.
        front = self.good_front()
        tilted = {"from": [6, 6, 4], "to": [10, 8, 10], "rotation": {"origin": [8, 7, 7], "x": 10, "y": 0, "z": 30},
                  "faces": {d: face([0, 0, 4, 2]) for d in mm.DIRS}}
        front["elements"].append(tilted)
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())
        report = self.run_check()
        self.assertEqual([], report.errors)
        self.assertEqual([], report.warnings)
        tilted["faces"]["up"]["cullface"] = "up"
        tilted["rotation"]["rescale"] = True
        self.write((0, 0, 0), front)
        report = self.run_check()
        self.assertError(report, "cullface sur un élément tourné")
        self.assertError(report, "rotation avec rescale")
        # Contre la face avant de l'enveloppe : l'inclinaison autour de x fait sortir un coin vers le nord.
        front["elements"][-1] = {"from": [6, 6, 0], "to": [10, 8, 2], "rotation": {"origin": [8, 7, 1], "x": 10, "y": 0, "z": 30},
                                 "faces": {d: face([0, 0, 4, 2]) for d in mm.DIRS}}
        self.write((0, 0, 0), front)
        self.assertError(self.run_check(), "coin d'un élément tourné hors de sa case")


class RotationTest(unittest.TestCase):
    """Rotations d'élément : forme mono-axe et forme d'Euler du jeu (EulerXYZRotation : Rz·Ry·Rx, soit x, puis y, puis z)."""

    EULER = {"origin": [11, 12, 15], "x": 10, "y": 0, "z": 30}

    def assertClose(self, expected, actual, tol=1e-3):
        self.assertTrue(all(abs(expected[a] - actual[a]) <= tol for a in range(3)), "%r attendu, %r obtenu" % (expected, actual))

    def test_euler_reference_case(self):
        # Cas vérifié dans les sources du jeu : x d'abord, puis z (dans l'ordre inverse : (10.866, 13.330, 20.312)).
        self.assertClose((11.315, 13.454, 20.271), mm.rotate((12, 14, 20), self.EULER))
        self.assertEqual([("x", 10.0), ("y", 0.0), ("z", 30.0)], mm.rotation_steps(self.EULER))

    def test_euler_on_one_axis_matches_single_axis(self):
        # Angles absents : nuls. Les conventions mono-axe (main droite) sont celles du jeu, Euler les reprend axe par axe.
        for axis in mm.EULER_AXES:
            euler = {"origin": [3, 5, 7], axis: 22.5}
            single = {"origin": [3, 5, 7], "axis": axis, "angle": 22.5}
            self.assertClose(mm.rotate((9, 1, 4), single), mm.rotate((9, 1, 4), euler), 1e-12)
        self.assertEqual((9, 1, 4), mm.rotate((9, 1, 4), {"origin": [3, 5, 7], "x": 0, "y": 0, "z": 0}))

    def test_matrix_matches_rotate(self):
        m = mm._rotation_matrix(dict(self.EULER, y=15))
        p, o = (12, 14, 20), self.EULER["origin"]
        moved = tuple(sum(m[i][k] * (p[k] - o[k]) for k in range(3)) + o[i] for i in range(3))
        self.assertClose(mm.rotate(p, dict(self.EULER, y=15)), moved, 1e-9)
        for i in range(3):                                      # orthogonale : M Mᵀ = I
            for j in range(3):
                self.assertAlmostEqual(1.0 if i == j else 0.0, sum(m[i][k] * m[j][k] for k in range(3)), places=9)

    def test_unknown_rotation_form_is_an_error(self):
        with self.assertRaises(ValueError) as caught:
            mm.rotate((0, 0, 0), {"origin": [8, 8, 8]})
        self.assertIn("forme d'Euler", str(caught.exception))
        for rot in ({"origin": [8, 8, 8], "axis": "x"}, {"origin": [8, 8, 8], "angle": 22.5},
                    {"origin": [8, 8, 8], "axis": "w", "angle": 22.5}):
            with self.assertRaises(ValueError):
                mm.rotate((0, 0, 0), rot)
            with self.assertRaises(ValueError):
                mm._rotation_matrix(rot)


class RotorTest(TemplateCase):
    """Marqueur de l'hélice (THRUSTER_EFFECTS_DESIGN, « Convention pour les modèles ») : tintindex 9 seulement avec --rotor, sur toutes
    les faces de l'élément, dans le disque, autour de l'axe."""

    def tinted(self, frm, to, tint=mm.ROTOR_TINT, partial=False, rotation=None):
        faces = {"north": face([frm[0], 16 - to[1], to[0], 16 - frm[1]], texture="#panel"),
                 "east": face([0, 0, to[2] - frm[2], to[1] - frm[1]], texture="#panel")}
        for i, f in enumerate(faces.values()):
            if not (partial and i == 1):
                f["tintindex"] = tint
        el = {"from": frm, "to": to, "faces": faces}
        if rotation:
            el["rotation"] = rotation
        return el

    def front_with(self, *elements):
        front = self.good_front()
        front["elements"].extend(elements)
        self.write((0, 0, 0), front)
        self.write((0, 0, 1), self.good_back())

    def rotor_errors(self, report):
        return [e for e in report.errors if "hélice" in e or "tintindex" in e or "marqu" in e or "axe" in e]

    def test_marked_hub_and_blades_pass(self):
        hub = self.tinted([6, 6, 5], [10, 10, 8])
        blade = self.tinted([7, 10, 6], [9, 13, 7], rotation={"angle": 22.5, "axis": "y", "origin": [8, 11.5, 6.5]})
        low = self.tinted([7, 3, 6], [9, 6, 7], rotation={"angle": -22.5, "axis": "y", "origin": [8, 4.5, 6.5]})
        self.front_with(hub, blade, low)
        report = self.run_check(rotor=(8.0, 8.0, 5.2))
        self.assertEqual([], self.rotor_errors(report))
        self.assertTrue(any("hélice : 3 élément(s)" in line for line in report.lines), report.lines)

    def test_tint_without_rotor_is_an_error(self):
        self.front_with(self.tinted([6, 6, 5], [10, 10, 8]))
        self.assertError(self.run_check(), "sans --rotor")

    def test_ordinary_tint_is_not_a_rotor(self):
        # Une teinte ordinaire (indice autre que 9) n'est ni une hélice ni une erreur, avec ou sans --rotor.
        self.front_with(self.tinted([6, 6, 5], [10, 10, 8], tint=0))
        self.assertEqual([], self.rotor_errors(self.run_check()))
        report = self.run_check(rotor=(8.0, 8.0, 5.0))
        self.assertError(report, "aucun élément marqué")

    def test_partial_marker(self):
        mixed = self.tinted([6, 6, 5], [10, 10, 8])
        list(mixed["faces"].values())[1]["tintindex"] = 3
        self.front_with(mixed, self.tinted([7, 7, 8], [9, 9, 9], partial=True))
        report = self.run_check(rotor=(8.0, 8.0, 5.0))
        self.assertEqual(2, sum("une partie seulement" in e for e in report.errors), report.errors)

    def test_marked_element_outside_the_disc(self):
        self.front_with(self.tinted([6, 6, 5], [10, 10, 8]), self.tinted([7, 10, 6], [9, 15, 7]))
        self.assertError(self.run_check(rotor=(8.0, 8.0, 5.2)), "hors du disque")

    def test_marked_elements_off_the_axis(self):
        self.front_with(self.tinted([2, 2, 5], [6, 6, 8]))
        self.assertError(self.run_check(rotor=(8.0, 8.0, 8.0)), "pas sur l'axe")
        # 0,25 px de décalage : au-delà de la tolérance de 0,1 px.
        self.front_with(self.tinted([6.25, 6, 5], [10.25, 10, 8]))
        self.assertError(self.run_check(rotor=(8.0, 8.0, 5.0)), "pas sur l'axe")

    def test_rotor_without_marked_elements(self):
        self.front_with()
        self.assertError(self.run_check(rotor=(8.0, 8.0, 5.0)), "aucun élément marqué")


class CompositeTest(unittest.TestCase):
    def test_composite_is_centred_and_scaled(self):
        with tempfile.TemporaryDirectory() as models:
            fp = mm.Footprint(1, 1, 2)
            for cell in fp.cells():
                mm.write_json(mm.template_path("bloc", cell, models=models), {"textures": {"particle": "#panel"},
                    "elements": [{"from": [0, 0, 0], "to": [16, 16, 16], "rotation": {"angle": 22.5, "axis": "x", "origin": [8, 8, 8]},
                                  "faces": {"up": {"uv": [0, 0, 16, 16], "texture": "#panel", "cullface": "up"}}}]})
            model = mm.composite("bloc", fp, models)
            self.assertEqual([[0, 0, -8], [0, 0, 8]], [el["from"] for el in model["elements"]])
            self.assertEqual([8, 8, 0], model["elements"][0]["rotation"]["origin"])
            self.assertNotIn("cullface", model["elements"][0]["faces"]["up"])
            self.assertAlmostEqual(0.625 * 2.0 / 3.0, model["display"]["gui"]["scale"][0], places=4)
            self.assertAlmostEqual(0.375 / 2.0, model["display"]["thirdperson_righthand"]["scale"][0], places=4)
            with self.assertRaises(ValueError):
                mm.composite("bloc", mm.Footprint(2, 4, 2), models)

    def test_composite_takes_the_mobile_pieces(self):
        with tempfile.TemporaryDirectory() as models:
            cube = {"elements": [{"name": "tête", "from": [0, 0, -15], "to": [16, 16, 16], "faces": {"up": {"uv": [0, 0, 16, 16], "texture": "#t"}}}]}
            fp = mm.Footprint(3, 3, 3)
            for cell in fp.cells():
                if not fp.interior(cell):
                    mm.write_json(mm.template_path("bloc", cell, models=models), {"textures": {}, "elements": []})
            mm.write_json(os.path.join(models, "template_tete_yaw.json"), cube)
            self.assertEqual(cube["elements"], mm.composite("bloc", fp, models, attached=["template_tete_yaw"])["elements"])
            with self.assertRaises(ValueError):
                mm.composite("bloc", mm.Footprint(1, 1, 2), models, attached=["template_tete_yaw"])

    def test_composite_keeps_euler_rotation(self):
        with tempfile.TemporaryDirectory() as models:
            fp = mm.Footprint(1, 1, 2)
            for cell in fp.cells():
                mm.write_json(mm.template_path("bloc", cell, models=models), {"textures": {"particle": "#panel"},
                    "elements": [{"from": [6, 6, 4], "to": [10, 8, 10], "rotation": {"origin": [8, 7, 7], "x": 10, "y": 0, "z": 30},
                                  "faces": {"up": {"uv": [0, 0, 4, 6], "texture": "#panel"}}}]})
            model = mm.composite("bloc", fp, models)
            self.assertEqual([{"origin": [8, 7, -1], "x": 10, "y": 0, "z": 30}, {"origin": [8, 7, 15], "x": 10, "y": 0, "z": 30}],
                             [el["rotation"] for el in model["elements"]])


class TurnedIconTest(unittest.TestCase):
    """Icône d'un bloc tourné après validation (ITEM_TURN) : mêmes vues que l'objet d'avant, au pixel près."""

    @staticmethod
    def shown(view, left, point):
        """Point de l'objet (px) porté par une vue comme le jeu (ItemTransform.apply : T · Rx·Ry·Rz · S · (v − ½), main gauche :
        tx, ry, rz opposés ; vue absente : v − ½)."""
        import math
        p = [point[a] / 16.0 - 0.5 for a in range(3)]
        if view is None:
            return p
        rx, ry, rz = view["rotation"]
        tx, ty, tz = [t / 16.0 for t in view["translation"]]
        if left:
            tx, ry, rz = -tx, -ry, -rz
        x, y, z = [p[a] * view["scale"][a] for a in range(3)]
        for axis, deg in (("z", rz), ("y", ry), ("x", rx)):
            c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
            if axis == "z":
                x, y = c * x - s * y, s * x + c * y
            elif axis == "y":
                x, z = c * x + s * z, -s * x + c * z
            else:
                y, z = c * y - s * z, s * y + c * z
        return [x + tx, y + ty, z + tz]

    def test_turned_icon_shows_the_validated_view(self):
        # Élément quelconque (tourné en Euler, hors du centre) et le même retourné de 180° autour de la verticale du bloc (lot C).
        before = {"from": [2, 1, 3], "to": [7, 12, 30], "rotation": {"origin": [4, 6, 10], "x": 10, "y": 20, "z": 30},
                  "faces": {"up": {"uv": [0, 0, 4, 6], "texture": "#panel"}}}
        after = {"from": [16 - 7, 1, 32 - 30], "to": [16 - 2, 12, 32 - 3], "rotation": {"origin": [12, 6, 22], "x": -10, "y": 20, "z": -30},
                 "faces": {"up": {"uv": [0, 0, 4, 6], "texture": "#panel"}}}
        fp = mm.Footprint(1, 1, 2)
        icons = {}
        for name, el in (("avant", before), ("apres", after)):
            with tempfile.TemporaryDirectory() as models:
                for cell in fp.cells():
                    offset = 16 * cell[2]
                    local = {"from": [el["from"][0], el["from"][1], el["from"][2] - offset], "to": [el["to"][0], el["to"][1], el["to"][2] - offset],
                             "rotation": dict(el["rotation"], origin=[el["rotation"]["origin"][0], el["rotation"]["origin"][1],
                                                                       el["rotation"]["origin"][2] - offset]), "faces": el["faces"]}
                    mm.write_json(mm.template_path(name, cell, models=models), {"textures": {"particle": "#panel"},
                                                                                "elements": [local] if cell[2] == 0 else []})
                turns = dict(mm.ITEM_TURN)
                try:
                    mm.ITEM_TURN["apres"] = 180
                    icons[name] = mm.composite(name, fp, models)
                finally:
                    mm.ITEM_TURN.clear()
                    mm.ITEM_TURN.update(turns)
        self.assertEqual([30, 45, 0], icons["apres"]["display"]["gui"]["rotation"])
        self.assertEqual(icons["avant"]["display"]["gui"]["scale"], icons["apres"]["display"]["gui"]["scale"])
        for context in ("thirdperson_lefthand", "thirdperson_righthand", "firstperson_lefthand", "firstperson_righthand", "head", "gui",
                        "ground", "fixed", "on_shelf"):
            left = "lefthand" in context
            seen = []
            for name in ("avant", "apres"):
                display = icons[name]["display"]
                view = display.get(context) or (display.get(context.replace("left", "right")) if left else None)
                (el,) = icons[name]["elements"]
                seen.append(sorted(tuple(round(v, 6) + 0.0 for v in self.shown(view, left, c)) for c in mm.corners(el)))
            self.assertEqual(seen[0], seen[1], context)

    def test_turn_is_a_quarter_multiple_without_z_rotation(self):
        with self.assertRaises(ValueError):
            mm.item_display((1, 1, 2), 45)
        self.assertEqual(mm.item_display((1, 1, 2)), mm.item_display((1, 1, 2), 360))
        self.assertNotIn("head", mm.item_display((1, 1, 2)))


class SplitTest(unittest.TestCase):
    EULER = {"x": 10, "y": 0, "z": 30}
    def maquette(self, elements):
        return {"block": "essai", "size": [1, 1, 2], "particle": "panel", "elements": elements}

    def test_obsolete_maquette_is_refused_without_writing(self):
        # Maquette périmée (petit réacteur d'une case, bloc devenu 2×2×2) : split refuse, les gabarits en place restent.
        element = {"name": "cube", "from": [0, 0, 0], "to": [16, 16, 32], "faces": {d: {"texture": "#panel"} for d in mm.DIRS}}
        with tempfile.TemporaryDirectory() as maquettes, tempfile.TemporaryDirectory() as models:
            mm.write_json(os.path.join(maquettes, "essai.json"), dict(self.maquette([element]), obsolete="bloc devenu 2×2×2"))
            kept = mm.template_path("essai", (0, 0, 0), models=models)
            mm.write_json(kept, {"elements": []})
            with self.assertRaises(SystemExit) as caught:
                mm.main(["split", "essai", "--maquettes", maquettes, "--models", models])
            self.assertIn("maquette obsolète", str(caught.exception.code))
            self.assertEqual(["template_essai_000.json"], sorted(os.listdir(models)))
            with open(kept, encoding="utf-8") as fh:
                self.assertEqual({"elements": []}, json.load(fh))

    def test_element_across_the_joint_is_cut_without_joint_faces(self):
        # Établi de 10 × 12 posé de z 14 à 26 : 2 rangs dans la case avant, 10 dans la case arrière (fenêtres contiguës).
        templates = mm.split(self.maquette([{"name": "établi", "from": [3, 4, 14], "to": [13, 6, 26], "faces": {
            "up": {"uv": [0, 0, 10, 12], "texture": "#cell"},
            "east": {"uv": [0, 12, 12, 14], "texture": "#cell"},
            "north": {"texture": "#panel"}, "south": {"texture": "#panel"}}}]))
        front = templates[(0, 0, 0)]["elements"][0]
        back = templates[(0, 0, 1)]["elements"][0]
        self.assertEqual([3, 4, 14], front["from"])
        self.assertEqual([13, 6, 16], front["to"])
        self.assertEqual([3, 4, 0], back["from"])
        self.assertEqual([0, 0, 10, 2], front["faces"]["up"]["uv"])
        self.assertEqual([0, 2, 10, 12], back["faces"]["up"]["uv"])
        # Flanc est vu de l'est : l'arrière (z grand) à gauche.
        self.assertEqual([10, 12, 12, 14], front["faces"]["east"]["uv"])
        self.assertEqual([0, 12, 10, 14], back["faces"]["east"]["uv"])
        self.assertNotIn("south", front["faces"], "face de coupe gardée")
        self.assertNotIn("north", back["faces"], "face de coupe gardée")
        self.assertEqual([3, 10, 13, 12], front["faces"]["north"]["uv"], "uv projetée locale")
        self.assertNotIn("cullface", front["faces"]["north"])

    def test_rotated_element_may_overhang_four_px(self):
        # Segment tourné centré dans la case avant, qui déborde de 1 px sur la case arrière : gardé entier dans la case avant.
        seg = {"name": "segment", "from": [6, 6, 12], "to": [10, 8, 17], "rotation": {"angle": 22.5, "axis": "z", "origin": [8, 8, 14]},
               "faces": {"up": {"uv": [0, 0, 4, 5], "texture": "#panel"}}}
        templates = mm.split(self.maquette([seg]))
        self.assertEqual(1, len(templates[(0, 0, 0)]["elements"]))
        self.assertEqual([], templates[(0, 0, 1)]["elements"])
        too_far = dict(seg, **{"from": [6, 6, 10], "to": [10, 8, 22]})
        with self.assertRaises(ValueError):
            mm.split(self.maquette([too_far]))
        outside = dict(seg, **{"from": [6, 6, -1], "to": [10, 8, 3]})
        with self.assertRaises(ValueError):
            mm.split(self.maquette([outside]))

    def test_ambient_occlusion_key_reaches_every_template(self):
        plate = {"name": "plaque", "from": [4, 4, 10], "to": [12, 6, 20], "faces": {"up": {"texture": "#panel"}}}
        templates = mm.split(dict(self.maquette([plate]), ambientocclusion=False))
        self.assertEqual([False, False], [templates[c].get("ambientocclusion") for c in ((0, 0, 0), (0, 0, 1))])
        self.assertNotIn("ambientocclusion", mm.split(self.maquette([plate]))[(0, 0, 0)])
        self.assertNotIn("ambientocclusion", mm.split(dict(self.maquette([plate]), ambientocclusion=True))[(0, 0, 0)])

    def test_far_rotated_segment_is_recentred_within_game_bounds(self):
        # Segment de couronne décrit au-dessus d'un axe lointain (y = -20) puis tourné de 180° : il retombe dans la case avant, mais
        # sa boîte non tournée (y -49..-47) sortirait de [−16, 32]. Recentré sur son centre tourné, même angle, même géométrie.
        seg = {"name": "segment", "from": [7, -49, 2], "to": [9, -47, 6], "rotation": {"angle": 180, "axis": "z", "origin": [8, -20, 8]},
               "faces": {"up": {"uv": [0, 0, 2, 4], "texture": "#panel"}}}
        piece = mm.split(self.maquette([seg]))[(0, 0, 0)]["elements"][0]
        self.assertEqual([7, 7, 2], piece["from"])
        self.assertEqual([9, 9, 6], piece["to"])
        self.assertEqual([8, 8, 4], piece["rotation"]["origin"])
        self.assertEqual(180, piece["rotation"]["angle"])
        before = sorted(tuple(round(c, 6) for c in p) for p in mm.corners(seg))
        after = sorted(tuple(round(c, 6) for c in p) for p in mm.corners(piece))
        self.assertEqual(before, after, "géométrie changée par le recentrage")
        # Angle quelconque, axe x, origine lointaine (-40, -40) : boîte 2 × 2 × 4 qui retombe centrée en (8, 8, 8) ; même géométrie
        # au millième près.
        back = mm.rotate((8, 8, 8), {"angle": -22.5, "axis": "x", "origin": [8, -40, -40]})
        tilted = {"name": "segment", "from": [round(back[0] - 1, 4), round(back[1] - 1, 4), round(back[2] - 2, 4)],
                  "to": [round(back[0] + 1, 4), round(back[1] + 1, 4), round(back[2] + 2, 4)],
                  "rotation": {"angle": 22.5, "axis": "x", "origin": [8, -40, -40]},
                  "faces": {"up": {"uv": [0, 0, 2, 4], "texture": "#panel"}}}
        self.assertTrue(mm.out_of_game_bounds(tilted["from"] + tilted["to"]), "le cas d'essai doit sortir des bornes")
        cell, = [c for c, t in mm.split(self.maquette([tilted])).items() if t["elements"]]
        piece = mm.split(self.maquette([tilted]))[cell]["elements"][0]
        self.assertFalse(mm.out_of_game_bounds(piece["from"] + piece["to"]))
        off = [16 * c for c in cell]
        moved = [tuple(p[a] + off[a] for a in range(3)) for p in mm.corners(piece)]
        for p, q in zip(sorted(mm.corners(tilted)), sorted(moved)):
            self.assertTrue(all(abs(p[a] - q[a]) < 1e-3 for a in range(3)), (p, q))
        # Avec « rescale », pas de recentrage (la géométrie changerait) : la boîte reste hors bornes, check le dira.
        scaled = dict(seg, rotation=dict(seg["rotation"], rescale=True))
        self.assertEqual([7, -49, 2], mm.split(self.maquette([scaled]))[(0, 0, 0)]["elements"][0]["from"])
        # Un segment déjà dans les bornes garde sa description (gabarits existants inchangés).
        near = {"name": "segment", "from": [6, 6, 12], "to": [10, 8, 15], "rotation": {"angle": 22.5, "axis": "z", "origin": [8, 8, 12]},
                "faces": {"up": {"uv": [0, 0, 4, 3], "texture": "#panel"}}}
        kept = mm.split(self.maquette([near]))[(0, 0, 0)]["elements"][0]
        self.assertEqual([6, 6, 12], kept["from"])
        self.assertEqual([8, 8, 12], kept["rotation"]["origin"])

    def test_euler_element_is_kept_whole_in_its_centre_cell(self):
        # Segment de cloche incliné (x puis z) dans la case arrière : pas coupé, forme d'Euler gardée, origine ramenée dans la case,
        # uv « proj » locales (boîte dans sa case), aucun cullface ; le gabarit passe le contrôle (trous compris).
        seg = {"name": "segment", "from": [6, 6, 20], "to": [10, 8, 26], "rotation": dict(self.EULER, origin=[8, 7, 23]),
               "faces": {d: {"texture": "#panel"} for d in mm.DIRS}}
        templates = mm.split(self.maquette([seg]))
        self.assertEqual([], templates[(0, 0, 0)]["elements"])
        piece, = templates[(0, 0, 1)]["elements"]
        self.assertEqual({"origin": [8, 7, 7], "x": 10, "y": 0, "z": 30}, piece["rotation"])
        self.assertEqual(([6, 6, 4], [10, 8, 10]), (piece["from"], piece["to"]))
        self.assertEqual([6, 4, 10, 10], piece["faces"]["up"]["uv"])
        self.assertTrue(all("cullface" not in f for f in piece["faces"].values()))
        with tempfile.TemporaryDirectory() as models:
            for cell, model in templates.items():
                mm.write_json(mm.template_path("essai", cell, models=models), model)
            report = mm.check("essai", mm.Footprint(1, 1, 2), models=models)
            self.assertEqual(([], []), (report.errors, report.warnings))

    def test_euler_element_may_overhang_four_px(self):
        # À cheval sur le joint z = 16, centré dans la case avant : débord de 2,13 px gardé entier dans la case avant (check
        # avertit) ; centré sur le joint, il déborde de 8 px de sa case : refusé.
        seg = {"name": "segment", "from": [6, 6, 12], "to": [10, 8, 18], "rotation": dict(self.EULER, origin=[8, 7, 15]),
               "faces": {d: {"texture": "#panel", "uv": [0, 0, 4, 2]} for d in mm.DIRS}}
        templates = mm.split(self.maquette([seg]))
        self.assertEqual(1, len(templates[(0, 0, 0)]["elements"]))
        self.assertEqual([], templates[(0, 0, 1)]["elements"])
        with tempfile.TemporaryDirectory() as models:
            for cell, model in templates.items():
                mm.write_json(mm.template_path("essai", cell, models=models), model)
            report = mm.check("essai", mm.Footprint(1, 1, 2), models=models)
            self.assertEqual([], report.errors)
            self.assertTrue(any("élément tourné qui déborde de 2.13 px" in w for w in report.warnings), report.warnings)
        far = dict(seg, **{"from": [6, 6, 8], "to": [10, 8, 24], "rotation": dict(self.EULER, origin=[8, 7, 16])})
        with self.assertRaises(ValueError) as caught:
            mm.split(self.maquette([far]))
        self.assertIn("déborde de 8.05 px de sa case 001", str(caught.exception))

    def test_far_euler_segment_is_recentred_within_game_bounds(self):
        # Segment de cloche décrit loin de son pivot (y = -40) puis incliné sur trois axes : il retombe centré en (8, 8, 8), mais sa
        # boîte non tournée sort de [−16, 32]. Recentré sur son centre tourné : mêmes angles d'Euler, même géométrie.
        rot = {"origin": [8, -40, 8], "x": 20, "y": 15, "z": 60}
        back = (8, 8, 8)
        for axis, angle in (("z", -60), ("y", -15), ("x", -20)):        # rotation inverse : z, puis y, puis x, angles opposés
            back = mm.rotate(back, {"origin": rot["origin"], "axis": axis, "angle": angle})
        seg = {"name": "segment", "from": [round(back[0] - 1, 4), round(back[1] - 1, 4), round(back[2] - 2, 4)],
               "to": [round(back[0] + 1, 4), round(back[1] + 1, 4), round(back[2] + 2, 4)], "rotation": rot,
               "faces": {"up": {"uv": [0, 0, 2, 4], "texture": "#panel"}}}
        self.assertTrue(mm.out_of_game_bounds(seg["from"] + seg["to"]), "le cas d'essai doit sortir des bornes")
        frm, to, origin = mm.recentred(seg["from"], seg["to"], rot)
        exact = dict(seg, **{"from": frm, "to": to, "rotation": dict(rot, origin=origin)})
        for p, q in zip(sorted(mm.corners(seg)), sorted(mm.corners(exact))):
            self.assertTrue(all(abs(p[a] - q[a]) < 1e-9 for a in range(3)), (p, q))
        piece, = mm.split(self.maquette([seg]))[(0, 0, 0)]["elements"]
        self.assertFalse(mm.out_of_game_bounds(piece["from"] + piece["to"]))
        self.assertEqual({"x": 20, "y": 15, "z": 60}, {k: v for k, v in piece["rotation"].items() if k != "origin"})
        for p, q in zip(sorted(mm.corners(seg)), sorted(mm.corners(piece))):
            self.assertTrue(all(abs(p[a] - q[a]) < 1e-3 for a in range(3)), (p, q))

    def test_half_item_keeps_euler_rotation(self):
        model = mm.half_item({"block": "tour", "size": [2, 4, 2], "elements": [
            {"name": "segment", "from": [10, 20, 10], "to": [14, 24, 16], "rotation": dict(self.EULER, origin=[12, 22, 13]),
             "faces": {"up": {"texture": "#panel"}}}]})
        self.assertEqual({"origin": [6, 3, 6.5], "x": 10, "y": 0, "z": 30}, model["elements"][0]["rotation"])

    def test_proj_uv_on_rotated_element_outside_its_cell_is_refused(self):
        # Segment qui déborde de 1 px sur la case arrière : une uv « proj » sortirait de [0, 16].
        seg = {"name": "segment", "from": [6, 6, 12], "to": [10, 8, 17], "rotation": {"angle": 22.5, "axis": "z", "origin": [8, 8, 14]},
               "faces": {"up": {"texture": "#panel"}}}
        with self.assertRaises(ValueError) as caught:
            mm.split(self.maquette([seg]))
        self.assertIn("uv « proj »", str(caught.exception))
        inside = dict(seg, **{"to": [10, 8, 15]})
        self.assertEqual(1, len(mm.split(self.maquette([inside]))[(0, 0, 0)]["elements"]))

    def test_envelope_faces_get_cullface_and_joint_faces_vanish(self):
        # La face sud de la plaque est sur le joint z = 16, couverte de l'autre côté par la plaque arrière : retirée.
        templates = mm.split(self.maquette([
            {"name": "socle", "from": [0, 0, 0], "to": [16, 4, 32], "faces": {d: {"texture": "#panel"} for d in mm.DIRS}},
            {"name": "plaque", "from": [4, 4, 10], "to": [12, 6, 16],
             "faces": {d: {"texture": "#panel"} for d in ("north", "south", "east", "west", "up")}},
            {"name": "plaque arrière", "from": [4, 4, 16], "to": [12, 6, 20],
             "faces": {d: {"texture": "#panel"} for d in ("south", "east", "west", "up")}}]))
        front = templates[(0, 0, 0)]["elements"]
        socle = front[0]["faces"]
        self.assertEqual("down", socle["down"]["cullface"])
        self.assertEqual("north", socle["north"]["cullface"])
        self.assertNotIn("south", socle)
        self.assertNotIn("cullface", socle["up"])
        self.assertNotIn("south", front[1]["faces"], "face posée sur le joint interne gardée")
        with tempfile.TemporaryDirectory() as models:
            for cell, model in templates.items():
                mm.write_json(mm.template_path("essai", cell, models=models), model)
            self.assertEqual([], mm.check("essai", mm.Footprint(1, 1, 2), models=models).errors)

    def test_uncovered_joint_face_flat_element_and_missing_origin_are_errors(self):
        # Face posée sur le joint, rien derrière : elle serait visible, le joint ne peut pas la porter.
        with self.assertRaises(ValueError):
            mm.split(self.maquette([
                {"name": "socle", "from": [0, 0, 0], "to": [16, 4, 32], "faces": {"up": {"texture": "#panel"}}},
                {"name": "plaque", "from": [4, 4, 10], "to": [12, 6, 16], "faces": {"south": {"texture": "#panel"}}}]))
        # Couverte seulement en partie : erreur aussi.
        with self.assertRaises(ValueError):
            mm.split(self.maquette([
                {"name": "plaque", "from": [4, 4, 10], "to": [12, 6, 16], "faces": {"south": {"texture": "#panel"}}},
                {"name": "demi", "from": [4, 4, 16], "to": [8, 6, 20], "faces": {"up": {"texture": "#panel"}}}]))
        with self.assertRaises(ValueError):
            mm.split(self.maquette([{"name": "décalque", "from": [4, 4, 0], "to": [12, 8, 0], "faces": {"north": {"texture": "#panel"}}}]))
        with self.assertRaises(ValueError):
            mm.split(self.maquette([{"name": "bras", "from": [7, 7, 20], "to": [9, 9, 24], "rotation": {"angle": 22.5, "axis": "x"},
                                     "faces": {"up": {"texture": "#cell"}}}]))
        with self.assertRaises(ValueError):
            mm.half_item({"block": "tour", "size": [2, 4, 2], "elements": [
                {"name": "bras", "from": [7, 7, 20], "to": [9, 9, 24], "rotation": {"angle": 22.5, "axis": "x"}, "faces": {}}]})

    def test_unknown_face_keys_are_copied(self):
        maquette = self.maquette([{"name": "voyant", "from": [4, 4, 0], "to": [6, 6, 1],
                                   "faces": {"north": {"texture": "#panel", "tintindex": 0}}}])
        self.assertEqual(0, mm.split(maquette)[(0, 0, 0)]["elements"][0]["faces"]["north"]["tintindex"])
        self.assertEqual(0, mm.half_item(maquette)["elements"][0]["faces"]["north"]["tintindex"])

    def test_half_item_stays_within_engine_bounds(self):
        # Un élément tourné dont un coin sortirait de [−16, 32] une fois réduit et centré : refusé.
        with self.assertRaises(ValueError):
            mm.half_item({"block": "long", "size": [1, 1, 9], "elements": [
                {"name": "mât", "from": [0, 0, 0], "to": [16, 16, 144], "rotation": {"angle": 45, "axis": "y", "origin": [8, 8, 72]},
                 "faces": {}}]})

    def test_rotated_faces_keep_contiguous_windows(self):
        # Lisse de 32 px en r90 (zone verticale de 2 × 32 impossible : 2 × 16 répétée) : fenêtres raccordées au joint.
        uv = mm.window_uv([1, 0, 3, 16], 90, 0.0, 0.5, 0.0, 1.0)
        self.assertEqual([1, 8, 3, 16], uv)
        self.assertEqual([1, 0, 3, 8], mm.window_uv([1, 0, 3, 16], 90, 0.5, 1.0, 0.0, 1.0))

    def test_rotated_element_must_fit_one_cell(self):
        # À cheval sur le joint de plus de 4 px de part et d'autre : refusé (GUIDE §4.2 : 4 px de débord au plus).
        with self.assertRaises(ValueError):
            mm.split(self.maquette([{"name": "bras", "from": [7, 7, 10], "to": [9, 9, 22], "rotation": {"angle": 30, "axis": "x",
                                     "origin": [8, 8, 16]}, "faces": {"up": {"texture": "#cell"}}}]))
        templates = mm.split(self.maquette([{"name": "bras", "from": [7, 7, 20], "to": [9, 9, 24], "rotation": {"angle": 22.5, "axis": "x",
                                              "origin": [8, 8, 22]}, "faces": {"up": {"texture": "#cell"}}}]))
        piece = templates[(0, 0, 1)]["elements"][0]
        self.assertEqual([8, 8, 6], piece["rotation"]["origin"])
        self.assertEqual([7, 7, 4], piece["from"])

    def test_half_item_is_centred(self):
        model = mm.half_item({"block": "tour", "size": [2, 4, 2], "elements": [
            {"name": "fût", "from": [0, 0, 0], "to": [32, 64, 32], "faces": {"north": {"texture": "#panel"}}}]})
        self.assertEqual([0, -8, 0], model["elements"][0]["from"])
        self.assertEqual([16, 24, 16], model["elements"][0]["to"])
        self.assertEqual([0, 0, 16, 16], model["elements"][0]["faces"]["north"]["uv"])
        self.assertLess(model["display"]["gui"]["scale"][0], 0.625)

    def test_half_option_writes_the_half_icon_of_a_three_cell_block(self):
        # Gros réacteur : un limon tourné à 45° dont la boîte avant rotation sort de l'emprise (x < 0), coins tournés dedans. L'icône
        # composite à l'échelle 1 ne peut pas le décrire dans [−16, 32] ; --half écrit la maquette au 1/2, centrée, vues au 1/1,5.
        limon = {"name": "limon", "from": [-0.9, 5.85, 0.5], "to": [12.1, 7.35, 1], "rotation": {"origin": [5.6, 6.6, 0.75], "axis": "z",
                 "angle": 45}, "faces": {"north": {"uv": [0, 0, 13, 1.5], "texture": "#cradle"}}}
        maquette = {"block": "sphere", "size": [3, 3, 3], "particle": "cradle", "elements": [limon]}
        with tempfile.TemporaryDirectory() as maquettes, tempfile.TemporaryDirectory() as models:
            mm.write_json(os.path.join(maquettes, "sphere.json"), maquette)
            for cell, model in mm.split(maquette).items():
                mm.write_json(mm.template_path("sphere", cell, models=models), model)
            with self.assertRaises(ValueError):
                mm.composite("sphere", mm.Footprint(3, 3, 3), models)
            argv = ["item", "sphere", "--size", "3", "3", "3", "--maquettes", maquettes, "--models", models]
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, mm.main(argv + ["--half"]))
            with open(os.path.join(models, "template_sphere_item.json"), encoding="utf-8") as fh:
                icon = json.load(fh)
            self.assertEqual([[-4.45, -1.075, -3.75]], [el["from"] for el in icon["elements"]])
            self.assertEqual([-1.2, -0.7, -3.625], icon["elements"][0]["rotation"]["origin"])
            self.assertAlmostEqual(0.625 / 1.5, icon["display"]["gui"]["scale"][0], places=4)
            self.assertAlmostEqual(0.375 / 1.5, icon["display"]["thirdperson_righthand"]["scale"][0], places=4)
            with self.assertRaises(SystemExit):
                mm.main(["item", "absent", "--size", "3", "3", "3", "--half", "--maquettes", maquettes, "--models", models])

    def test_item_uv_overrides_the_icon_only(self):
        maquette = {"block": "tour", "size": [1, 1, 1], "elements": [
            {"name": "fonte", "from": [4, 4, 0], "to": [12, 8, 1],
             "faces": {"north": {"texture": "#hot", "uv": [0, 0, 8, 4], "item_uv": [0, 2, 8, 4]}}}]}
        self.assertEqual([0, 2, 8, 4], mm.half_item(maquette)["elements"][0]["faces"]["north"]["uv"])
        self.assertEqual([0, 0, 8, 4], mm.split(maquette)[(0, 0, 0)]["elements"][0]["faces"]["north"]["uv"])


class HoleTest(unittest.TestCase):
    """Lancer de rayons (relecture du kit de survie) : une face omise à tort laisse traverser un volume plein."""

    @staticmethod
    def box(frm, to, faces=mm.DIRS, rotation=None):
        el = {"name": "boîte", "from": frm, "to": to, "faces": {d: {"texture": "#panel", "uv": [0, 0, 1, 1]} for d in faces}}
        if rotation:
            el["rotation"] = rotation
        return el

    def test_closed_boxes_have_no_hole(self):
        self.assertEqual([], mm.find_holes([self.box([2, 2, 2], [14, 10, 14])], (1, 1, 1)))

    def test_missing_visible_face_is_a_hole(self):
        holes = mm.find_holes([self.box([2, 2, 2], [14, 10, 14], faces=("south", "east", "west", "up", "down"))], (1, 1, 1))
        self.assertEqual(1, len(holes))

    def test_face_hidden_before_rotation_but_uncovered_after(self):
        # Le couvercle du kit : face du dessous omise parce que posée sur le coffre avant rotation ; tourné, il découvre un coin.
        lid = {"angle": 22.5, "axis": "x", "origin": [8, 10, 12]}
        chest = self.box([2, 4, 2], [14, 10, 12], faces=("north", "east", "west", "up", "down"))
        back = self.box([2, 4, 12], [14, 12, 15], faces=("south", "east", "west", "up", "down"))
        open_lid = self.box([2, 10, 10], [14, 15, 12], faces=("north", "south", "east", "west", "up"), rotation=lid)
        holes = mm.find_holes([chest, back, open_lid], (1, 1, 1))
        self.assertTrue(holes, "le coin découvert sous le couvercle n'est pas vu")
        closed_lid = self.box([2, 10, 10], [14, 15, 12], rotation=lid)
        self.assertEqual([], mm.find_holes([chest, back, closed_lid], (1, 1, 1)))

    def test_euler_rotated_box(self):
        # Boîte tournée sur trois axes (forme d'Euler) : fermée, aucun trou ; sans sa face du dessous, le rayon la traverse.
        euler = {"origin": [8, 8, 8], "x": 10, "y": 15, "z": 30}
        self.assertEqual([], mm.find_holes([self.box([4, 5, 4], [12, 11, 12], rotation=euler)], (1, 1, 1)))
        open_box = self.box([4, 5, 4], [12, 11, 12], faces=("north", "south", "east", "west", "up"), rotation=euler)
        self.assertEqual(1, len(mm.find_holes([open_box], (1, 1, 1))))


class StateTest(unittest.TestCase):
    """États visibles (batterie) : éléments à « when », variantes de gabarit par valeur, contrôle et icône de chaque état."""

    @staticmethod
    def closed(name, frm, to, **extra):
        el = {"name": name, "from": frm, "to": to, "faces": {d: {"texture": "#panel"} for d in mm.DIRS}}
        el.update(extra)
        return el

    def maquette(self, size=(1, 1, 2), **state):
        # Socle plein sur toute l'emprise ; un voyant dans la case avant, éteint au repos, allumé (émissif) dans l'état 1.
        return {"block": "essai", "size": list(size), "state": dict({"property": "charge", "values": [0, 1]}, **state), "elements": [
            self.closed("socle", [0, 0, 0], [16, 4, 16 * size[2]]),
            self.closed("voyant éteint", [6, 4, 2], [8, 6, 4], when=[0]),
            self.closed("voyant allumé", [5, 4, 2], [9, 6, 4], when=[1], light_emission=10, shade=False)]}

    def test_variants_only_for_the_cells_that_differ(self):
        sets = mm.split_states(self.maquette())
        self.assertEqual(["", "_charge_1"], sorted(sets))
        rest = sets[""]
        self.assertEqual({(0, 0, 0), (0, 0, 1)}, set(rest))
        self.assertEqual(["socle [000]", "voyant éteint [000]"], [el["name"] for el in rest[(0, 0, 0)]["elements"]])
        self.assertEqual([(0, 0, 0)], list(sets["_charge_1"]), "la case arrière n'a pas de variante")
        lit = sets["_charge_1"][(0, 0, 0)]["elements"]
        self.assertEqual(["socle [000]", "voyant allumé [000]"], [el["name"] for el in lit])
        self.assertEqual(10, lit[1]["light_emission"])
        self.assertTrue(all("when" not in el for model in rest.values() for el in model["elements"]), "« when » recopié")
        self.assertEqual("_active_true", mm.state_suffix("active", True))

    def test_bad_declarations_are_errors(self):
        with self.assertRaises(ValueError):
            mm.split({"block": "essai", "size": [1, 1, 1], "elements": [self.closed("voyant", [6, 4, 2], [8, 6, 4], when=[1])]})
        unknown = self.maquette()
        unknown["elements"][1]["when"] = [2]
        with self.assertRaises(ValueError):
            mm.split(unknown)
        with self.assertRaises(ValueError):
            mm.split(self.maquette(values=[0]))
        with self.assertRaises(ValueError):
            mm.item_state(self.maquette(item=5), None)

    def write(self, models, maquette):
        for suffix, templates in mm.split_states(maquette).items():
            for cell, model in templates.items():
                mm.write_json(mm.template_path("essai", cell, suffix, models=models), model)

    def test_check_controls_each_variant(self):
        maquette = self.maquette()
        state = mm.maquette_state(maquette)
        fp = mm.Footprint(1, 1, 2)
        with tempfile.TemporaryDirectory() as models:
            self.write(models, maquette)
            report = mm.check("essai", fp, models=models, state=state)
            self.assertEqual([], report.errors)
            self.assertTrue(any("charge=1" in line for line in report.lines), "variante non rapportée")
            # Variante trouée (face avant du voyant omise) : seul l'état 1 la montre.
            path = mm.template_path("essai", (0, 0, 0), "_charge_1", models=models)
            with open(path, encoding="utf-8") as fh:
                variant = json.load(fh)
            del variant["elements"][1]["faces"]["north"]
            mm.write_json(path, variant)
            self.assertTrue(any("trou (état charge=1)" in e for e in mm.check("essai", fp, models=models, state=state).errors))
            # Variante du repos : interdite (le repos est le gabarit de base) ; _unlit de variante : inutile.
            self.write(models, maquette)
            mm.write_json(mm.template_path("essai", (0, 0, 0), "_charge_0", models=models), variant)
            mm.write_json(mm.template_path("essai", (0, 0, 0), "_charge_1_unlit", models=models), variant)
            report = mm.check("essai", fp, models=models, state=state)
            self.assertTrue(any("variante du repos" in e for e in report.errors))
            self.assertTrue(any("_unlit inutile" in w for w in report.warnings))

    def test_stray_variant_files_are_errors(self):
        # Une variante restée sur disque alors que la maquette ne déclare plus d'état (ou une valeur qu'elle ne déclare pas).
        maquette = self.maquette()
        fp = mm.Footprint(1, 1, 2)
        with tempfile.TemporaryDirectory() as models:
            self.write(models, maquette)
            self.assertEqual([], mm.check("essai", fp, models=models, state=mm.maquette_state(maquette)).errors)
            stray = mm.check("essai", fp, models=models, state=None).errors
            self.assertTrue(any("template_essai_000_charge_1.json" in e and "sans état visible" in e for e in stray), stray)
            mm.write_json(mm.template_path("essai", (0, 0, 1), "_charge_7", models=models), {"elements": []})
            errors = mm.check("essai", fp, models=models, state=mm.maquette_state(maquette)).errors
            self.assertTrue(any("template_essai_001_charge_7.json" in e for e in errors), errors)

    def test_icon_shows_the_declared_state(self):
        maquette = self.maquette(size=(1, 1, 1), item=1)
        self.assertEqual((1, "_charge_1"), mm.item_state(maquette, None))
        self.assertEqual((0, ""), mm.item_state(maquette, "charge=0"))
        with self.assertRaises(ValueError):
            mm.item_state(maquette, "charge=7")
        with tempfile.TemporaryDirectory() as models:
            self.write(models, maquette)
            icon = mm.composite("essai", mm.Footprint(1, 1, 1), models=models, suffix="_charge_1")
            self.assertEqual(["socle [000]", "voyant allumé [000]"], [el["name"] for el in icon["elements"]])
        half = mm.half_item({"block": "tour", "size": [2, 4, 2], "state": {"property": "charge", "values": [0, 1]},
                             "elements": [self.closed("fût", [0, 0, 0], [32, 64, 32]), self.closed("voyant", [4, 4, 0], [8, 8, 1], when=[1])]}, 1)
        self.assertEqual(2, len(half["elements"]))


class DebugTest(unittest.TestCase):
    def test_debug_templates_pass_the_check(self):
        with tempfile.TemporaryDirectory() as models:
            fp = mm.Footprint(2, 3, 4)
            for name, model in mm.debug_templates("essai", fp, ((1, 2, 3),)).items():
                mm.write_json(os.path.join(models, name), model)
            report = mm.check("essai", fp, debug=True, models=models)
            self.assertEqual([], report.errors)
            with open(os.path.join(models, "template_essai_123_frame.json"), encoding="utf-8") as fh:
                self.assertEqual(8, json.load(fh)["elements"][0]["to"][1])

    def test_debug_state_variants(self):
        """Gabarits provisoires à état visible : une variante par valeur hors repos sur chaque case visuelle, même cube à
        light_emission croissante ; le contrôle les accepte avec --state, et les signale comme égarées sans."""
        fp = mm.Footprint(3, 3, 3)
        state = ("active", ["false", "true"])
        belt = ((0, 1, 0), (1, 1, 0), (2, 1, 0), (0, 1, 1), (2, 1, 1), (0, 1, 2), (1, 1, 2), (2, 1, 2))
        templates = mm.debug_templates("essai", fp, state=state, visual=belt)
        variants = sorted(name for name in templates if name.endswith("_active_true.json"))
        self.assertEqual(sorted("template_essai_%s_active_true.json" % mm.cell_name(c) for c in belt), variants)
        self.assertNotIn("template_essai_111.json", templates)
        self.assertFalse(any(name.endswith("_active_false.json") or "_unlit" in name for name in templates))
        variant = templates["template_essai_010_active_true.json"]
        base = templates["template_essai_010.json"]
        self.assertEqual(15, variant["elements"][0]["light_emission"])
        self.assertEqual(base["elements"][0]["faces"], variant["elements"][0]["faces"])
        self.assertNotIn("light_emission", base["elements"][0])
        charge = mm.debug_templates("essai", mm.Footprint(2, 2, 2), state=("charge", ["0", "1", "2", "3"]))
        self.assertEqual([5, 10, 15], [charge["template_essai_000_charge_%d.json" % v]["elements"][0]["light_emission"] for v in (1, 2, 3)])
        self.assertEqual(8 * 4, len(charge))
        with self.assertRaises(ValueError):
            mm.debug_templates("essai", fp, state=state, visual=((1, 1, 1),))
        with tempfile.TemporaryDirectory() as models:
            for name, model in templates.items():
                mm.write_json(os.path.join(models, name), model)
            self.assertEqual([], mm.check("essai", fp, debug=True, models=models, state=state).errors)
            stray = mm.check("essai", fp, debug=True, models=models).errors
            self.assertEqual(len(belt), len(stray))
            self.assertTrue(all("fichier de variante" in e for e in stray))
        self.assertEqual(("charge", ["0", "1", "2", "3"]), mm.parse_state_values("charge=0,1,2,3"))
        for bad in ("charge", "charge=0", "charge=0,0", "=0,1"):
            with self.assertRaises(SystemExit):
                mm.parse_state_values(bad)


class AbsentTest(unittest.TestCase):
    """Empreinte creuse (COCKPIT_L_DESIGN, lot 1) : le L du cockpit, boîte 1×2×2 sans sa case 010 (--absent 0,1,0). Indices
    compacts, empreintes invalides, aucun gabarit ni débord dans la case absente, faces tournées vers elle sur l'enveloppe (cullface,
    rayons qui la traversent), découpe, icône et gabarits de débogage."""
    ABSENT = ((0, 1, 0),)
    CELLS = ((0, 0, 0), (0, 0, 1), (0, 1, 1))

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.models = self.dir.name
        self.fp = mm.Footprint(1, 2, 2, absent=self.ABSENT)

    def tearDown(self):
        self.dir.cleanup()

    @staticmethod
    def closed(cell, faces):
        """Cube plein de la case, faces données (cullface sur chacune : ce sont toutes des faces de l'enveloppe)."""
        return {"textures": {"particle": "#panel"},
                "elements": [cube([0, 0, 0], [16, 16, 16], {d: face([0, 0, 16, 16], cullface=d) for d in faces})]}

    def write_l(self, skip=()):
        # Nez : sans sa face sud (joint avec le siège) ; siège : sans nord ni haut ; verrière : sans bas. Dessus du nez et avant de la
        # verrière : tournés vers la case absente, donc sur l'enveloppe.
        faces = {(0, 0, 0): ("north", "east", "west", "up", "down"), (0, 0, 1): ("south", "east", "west", "down"),
                 (0, 1, 1): ("north", "south", "east", "west", "up")}
        for cell, directions in faces.items():
            mm.write_json(mm.template_path("essai", cell, models=self.models),
                          self.closed(cell, [d for d in directions if (cell, d) not in skip]))

    def test_present_cells_are_numbered_compactly(self):
        self.assertEqual(list(self.CELLS), list(self.fp.cells()))
        self.assertEqual(3, self.fp.parts())
        self.assertEqual([0, 1, 2], [self.fp.part(c) for c in self.fp.cells()])
        with self.assertRaises(ValueError):
            self.fp.part((0, 1, 0))
        self.assertTrue(self.fp.in_box((0, 1, 0)))
        self.assertFalse(self.fp.inside((0, 1, 0)))
        self.assertIn("up", self.fp.envelope((0, 0, 0)))
        self.assertIn("north", self.fp.envelope((0, 1, 1)))
        self.assertEqual(14, sum(len(self.fp.envelope(c)) for c in self.fp.cells()))
        self.assertEqual("1x2x2, cases absentes 010", self.fp.describe())
        full = mm.Footprint(2, 3, 4)
        self.assertEqual(list(range(24)), [full.part(c) for c in full.cells()], "pavé plein : indice dense")
        self.assertEqual("2x3x4", full.describe())

    def test_invalid_footprints_are_refused(self):
        for size, absent in (((1, 2, 2), ((0, 2, 0),)),                 # hors de la boîte
                             ((3, 1, 1), ((1, 0, 0),)),                 # deux cases détachées
                             ((2, 2, 1), ((1, 0, 0), (0, 1, 0))),       # diagonale : une arête seulement
                             ((1, 1, 2), ((0, 0, 1),)),                 # tranche z = 1 vide
                             ((1, 1, 1), ((0, 0, 0),))):                # aucune case
            with self.assertRaises(ValueError, msg="%r sans %r" % (size, absent)):
                mm.Footprint(*size, absent=absent)
        with self.assertRaises(SystemExit) as caught, contextlib.redirect_stdout(io.StringIO()):
            mm.main(["check", "essai", "--size", "3", "1", "1", "--absent", "1,0,0", "--models", self.models])
        self.assertIn("non connexes", str(caught.exception.code))

    def test_good_l_passes_and_faces_toward_the_absent_cell_are_envelope(self):
        self.write_l()
        report = mm.check("essai", self.fp, models=self.models)
        self.assertEqual([], report.errors)
        self.assertEqual([], report.warnings)
        # Sans --absent, la case 010 manque, et les faces tournées vers elle seraient sur un joint interne.
        full = mm.check("essai", mm.Footprint(1, 2, 2), models=self.models)
        self.assertTrue(any("case 010 : gabarit manquant" in e for e in full.errors), full.errors)
        self.assertTrue(any("plan de joint interne" in e for e in full.errors), full.errors)

    def test_missing_face_toward_the_absent_cell_is_a_hole(self):
        # Dessus du nez omis : les rayons qui traversent la case absente entrent dans le nez sans rencontrer de face.
        self.write_l(skip=(((0, 0, 0), "up"),))
        errors = mm.check("essai", self.fp, models=self.models).errors
        self.assertTrue(any(e.startswith("trou") and "case 000" in e for e in errors), errors)

    def test_template_of_the_absent_cell_is_an_error(self):
        self.write_l()
        for suffix in ("", "_unlit", "_frame", "_active_true"):
            path = mm.template_path("essai", (0, 1, 0), suffix, models=self.models)
            mm.write_json(path, {"elements": []})
            errors = mm.check("essai", self.fp, models=self.models).errors
            self.assertTrue(any("case absente 010" in e and os.path.basename(path) in e for e in errors), errors)
            os.remove(path)
        self.assertEqual([], mm.check("essai", self.fp, models=self.models).errors)

    def test_overhang_into_the_absent_cell_is_an_error(self):
        self.write_l()
        nose = self.closed((0, 0, 0), ("north", "east", "west", "up", "down"))
        nose["elements"].append(cube([4, 14, 4], [12, 18, 12], {"up": face([4, 4, 12, 12])}))
        mm.write_json(mm.template_path("essai", (0, 0, 0), models=self.models), nose)
        errors = mm.check("essai", self.fp, models=self.models).errors
        self.assertTrue(any("déborde de 2.00 px vers up (dans une case absente)" in e for e in errors), errors)
        # Même débord vers une case présente : un avertissement seulement.
        self.write_l()
        seat = self.closed((0, 0, 1), ("south", "east", "west", "down"))
        seat["elements"].append(cube([4, 14, 4], [12, 18, 12], {"up": face([4, 4, 12, 12])}))
        mm.write_json(mm.template_path("essai", (0, 0, 1), models=self.models), seat)
        report = mm.check("essai", self.fp, models=self.models)
        self.assertFalse(any("déborde" in e for e in report.errors), report.errors)
        self.assertTrue(any("déborde de 2.00 px vers up" in w for w in report.warnings), report.warnings)
        # Élément tourné de la verrière dont un coin passe devant elle, dans la case absente.
        self.write_l()
        canopy = self.closed((0, 1, 1), ("north", "south", "east", "west", "up"))
        canopy["elements"].append({"from": [6, 6, 0], "to": [10, 10, 2], "rotation": {"angle": 45, "axis": "y", "origin": [8, 8, 1]},
                                   "faces": {"up": face([0, 0, 4, 2])}})
        mm.write_json(mm.template_path("essai", (0, 1, 1), models=self.models), canopy)
        errors = mm.check("essai", self.fp, models=self.models).errors
        self.assertTrue(any("élément tourné hors de sa case" in e and "(dans une case absente)" in e for e in errors), errors)

    def check_seat(self, element):
        """Rapport du contrôle du gabarit de la case siège (0,0,1) seule, augmenté de {@code element} (coordonnées de la case)."""
        seat = self.closed((0, 0, 1), ("south", "east", "west", "down"))
        seat["elements"].append(element)
        report = mm.Report()
        mm.check_template(seat, self.fp, (0, 0, 1), set(mm.COMMON_SLOTS), report, "siege")
        return report

    def test_diagonal_overhang_into_the_absent_cell_is_an_error(self):
        # Relecture du lot 1 (I1) : le siège déborde de 2 px vers le haut (verrière) et de 2 px vers le nord (nez) à la fois ; le coin
        # haut-nord de sa boîte est dans la case absente 010, par l'arête commune. Chaque axe seul vise une case présente.
        report = self.check_seat(cube([4, 14, -2], [12, 18, 4], {"up": face([4, 4, 12, 10])}))
        self.assertEqual(["siege #1 : déborde en diagonale dans la case absente 010 (par une arête ou un coin)"], report.errors)
        self.assertEqual(2, len(report.warnings), "débords vers des cases présentes : avertissements, comme avant")
        # Même boîte sans le débord vers le nord : vers la seule verrière, avertissement seulement.
        report = self.check_seat(cube([4, 14, 0], [12, 18, 4], {"up": face([4, 0, 12, 4])}))
        self.assertEqual([], report.errors)
        # Élément tourné de −45° autour de x : ses coins (y > 16, z < 0) arrivent dans 010 sur les deux axes à la fois. De +45° : coins
        # vers la verrière ou vers le nez seulement, volume hors de 010 : avertissement de débord seulement.
        bar = {"from": [6, 10, 1], "to": [10, 18, 3], "faces": {"up": face([0, 0, 4, 2])}}
        report = self.check_seat(dict(bar, rotation={"angle": -45, "axis": "x", "origin": [8, 14, 2]}))
        self.assertEqual(["siege #1 : coin d'un élément tourné hors de sa case de 1.54 px (dans une case absente)"], report.errors)
        report = self.check_seat(dict(bar, rotation={"angle": 45, "axis": "x", "origin": [8, 14, 2]}))
        self.assertEqual([], report.errors)
        self.assertTrue(any("déborde de 1.54 px" in w for w in report.warnings), report.warnings)

    def test_rotated_bar_across_the_absent_cell_with_every_corner_outside_is_an_error(self):
        # Barre fine tournée de 45° autour de x, centrée dans la case absente juste au-dessus de l'arête nez-verrière : ses coins sont
        # tous dans la verrière ou dans le nez, mais son volume traverse 010. Seul le test du volume (axes séparateurs) le voit.
        bar = {"from": [6, 14.5, -0.75], "to": [10, 18.5, -0.25], "rotation": {"angle": 45, "axis": "x", "origin": [8, 16.5, -0.5]},
               "faces": {"up": face([0, 0, 4, 0.5])}}
        arrivals = {mm.corner_cell(p, (0, 0, 1)) for p in mm.corners(bar)}
        self.assertEqual({(0, 1, 1), (0, 0, 0)}, arrivals, "coins dans la verrière et dans le nez seulement")
        self.assertEqual((0, 1, 0), mm.entered_absent_cell(bar, self.fp, (0, 0, 1)))
        report = self.check_seat(bar)
        self.assertTrue(any("(dans une case absente)" in e for e in report.errors), report.errors)

    def test_volume_test_ignores_contact_by_a_face_an_edge_or_a_corner(self):
        box = ([0, 0, 0], [16, 16, 16])
        self.assertFalse(mm.element_overlaps_box(cube([16, 0, 0], [20, 16, 16], {}), *box), "face contre face")
        self.assertFalse(mm.element_overlaps_box(cube([16, 16, 0], [20, 20, 16], {}), *box), "arête contre arête")
        self.assertFalse(mm.element_overlaps_box(cube([16, 16, 16], [20, 20, 20], {}), *box), "coin contre coin")
        self.assertTrue(mm.element_overlaps_box(cube([15, 15, 15], [20, 20, 20], {}), *box), "coin qui entre de 1 px")
        diamond = {"from": [6, 6, 6], "to": [10, 10, 10], "rotation": {"angle": 45, "axis": "z", "origin": [8, 8, 8]}}
        self.assertFalse(mm.element_overlaps_box(diamond, [8 + 2 * 2 ** 0.5, 0, 0], [30, 16, 16]), "pointe du losange au contact")
        self.assertTrue(mm.element_overlaps_box(diamond, [8 + 2 * 2 ** 0.5 - 0.1, 0, 0], [30, 16, 16]), "pointe qui entre")
        flat = {"from": [0, 16, 0], "to": [16, 16, 16]}
        self.assertFalse(mm.element_overlaps_box(flat, [0, 16, 0], [16, 32, 16]), "élément plat posé sur la face")

    def maquette(self, *extra):
        whole = {d: {"texture": "#panel"} for d in mm.DIRS}
        return {"block": "essai", "size": [1, 2, 2], "particle": "panel", "elements": [
            {"name": "nez", "from": [0, 0, 0], "to": [16, 16, 16], "faces": dict(whole)},
            {"name": "siège", "from": [0, 0, 16], "to": [16, 16, 32], "faces": dict(whole)},
            {"name": "verrière", "from": [0, 16, 16], "to": [16, 32, 32], "faces": dict(whole)}] + list(extra)}

    def test_split_writes_the_present_cells_only(self):
        templates = mm.split(self.maquette(), absent=self.ABSENT)
        self.assertEqual(set(self.CELLS), set(templates))
        nose = templates[(0, 0, 0)]["elements"][0]["faces"]
        canopy = templates[(0, 1, 1)]["elements"][0]["faces"]
        self.assertEqual("up", nose["up"]["cullface"], "dessus du nez : face de l'enveloppe")
        self.assertEqual("north", canopy["north"]["cullface"], "pare-brise : face de l'enveloppe")
        self.assertNotIn("south", nose, "joint nez-siège retiré")
        self.assertNotIn("down", canopy, "joint siège-verrière retiré")
        for cell, model in templates.items():
            mm.write_json(mm.template_path("essai", cell, models=self.models), model)
        self.assertEqual([], mm.check("essai", self.fp, models=self.models).errors)
        # Sans --absent, la même maquette couvre la case 010 d'une face posée sur un joint interne qu'aucun élément ne cache.
        with self.assertRaises(ValueError):
            mm.split(self.maquette())

    def test_split_refuses_elements_in_the_absent_cell(self):
        cases = (
            {"name": "antenne", "from": [6, 16, 4], "to": [10, 20, 8], "faces": {"up": {"texture": "#panel"}}},
            {"name": "capot", "from": [0, 0, 0], "to": [16, 18, 16], "faces": {"up": {"texture": "#panel"}}},
            {"name": "pale", "from": [6, 20, 6], "to": [10, 22, 10], "rotation": {"angle": 22.5, "axis": "y", "origin": [8, 21, 8]},
             "faces": {"up": {"uv": [0, 0, 4, 4], "texture": "#panel"}}},
            {"name": "aileron", "from": [6, 22, 16], "to": [10, 26, 18], "rotation": {"angle": 45, "axis": "y", "origin": [8, 24, 17]},
             "faces": {"up": {"uv": [0, 0, 4, 2], "texture": "#panel"}}},
            # Relecture du lot 1 (I1) : barre du siège tournée de −45° autour de x, coins (y > 16, z < 16) dans 010 en diagonale.
            {"name": "barre", "from": [6, 10, 17], "to": [10, 18, 19], "rotation": {"angle": -45, "axis": "x", "origin": [8, 14, 18]},
             "faces": {"up": {"uv": [0, 0, 4, 2], "texture": "#panel"}}},
            # Barre fine du nez vers la verrière en travers de l'arête du joint : centrée dans le nez, coins dans le nez et la verrière,
            # volume dans 010 (l'arrivée des coins seule l'accepterait).
            {"name": "travers", "from": [6, 9.75, 13.0], "to": [10, 18.75, 13.5],
             "rotation": {"angle": 45, "axis": "x", "origin": [8, 14.25, 13.25]}, "faces": {"up": {"uv": [0, 0, 4, 0.5], "texture": "#panel"}}},
        )
        for element in cases:
            with self.assertRaises(ValueError, msg=element["name"]) as caught:
                mm.split(self.maquette(element), absent=self.ABSENT)
            self.assertIn("absente", str(caught.exception), element["name"])
        crossing = cases[-1]
        self.assertEqual({(0, 0, 0), (0, 1, 1)}, {mm.corner_cell(p) for p in mm.corners(crossing)}, "coins dans des cases présentes")
        # La même barre de +45° (coins vers le nez ou la verrière, volume hors de 010) : acceptée, gardée entière dans le siège.
        turned = dict(cases[-2], rotation={"angle": 45, "axis": "x", "origin": [8, 14, 18]})
        templates = mm.split(self.maquette(turned), absent=self.ABSENT)
        self.assertEqual(2, len(templates[(0, 0, 1)]["elements"]))

    def test_maquette_declares_its_absent_cells(self):
        # M2 : clé « absent » de la maquette, lue par split, check et item comme « state » ; --absent doit alors donner les mêmes cases.
        maquette = dict(self.maquette(), absent=[[0, 1, 0]])
        self.assertEqual(set(self.CELLS), set(mm.split(maquette)))
        self.assertEqual(set(self.CELLS), set(mm.split(maquette, absent=self.ABSENT)))
        with self.assertRaises(ValueError) as caught:
            mm.split(maquette, absent=((0, 0, 0),))
        self.assertIn("différent", str(caught.exception))
        for bad in ([0, 1, 0], [[0, 1]], [[0, 1, "0"]], [[0, True, 0]]):
            with self.assertRaises(ValueError, msg=repr(bad)):
                mm.split(dict(self.maquette(), absent=bad))
        self.assertIsNone(mm.maquette_absent(dict(maquette, obsolete="autre taille")), "maquette obsolète : clé ignorée")
        # Ligne de commande : split sans --absent lit la clé ; check aussi ; --absent différent : arrêt.
        maquettes = os.path.join(self.models, "maquettes")
        os.makedirs(maquettes)
        mm.write_json(os.path.join(maquettes, "essai.json"), maquette)
        common = ["--maquettes", maquettes, "--models", self.models]
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, mm.main(["split", "essai"] + common))
            self.assertEqual(0, mm.main(["split", "essai", "--absent", "0,1,0"] + common))
            self.assertEqual(0, mm.main(["check", "essai", "--size", "1", "2", "2"] + common))
            self.assertEqual(0, mm.main(["check", "essai", "--size", "1", "2", "2", "--absent", "0,1,0"] + common))
            self.assertEqual(0, mm.main(["item", "essai", "--size", "1", "2", "2"] + common))
        for command in (["split", "essai"], ["check", "essai", "--size", "1", "2", "2"], ["item", "essai", "--size", "1", "2", "2"]):
            with self.assertRaises(SystemExit, msg=command[0]) as caught, contextlib.redirect_stdout(io.StringIO()):
                mm.main(command + ["--absent", "0,0,0"] + common)
            self.assertIn("différent de la clé « absent »", str(caught.exception.code), command[0])
        self.assertFalse(os.path.isfile(mm.template_path("essai", (0, 1, 0), models=self.models)))

    def test_split_stops_on_a_template_left_for_an_absent_cell(self):
        # M2 : un gabarit resté d'une case devenue absente est signalé et n'est pas retiré ; rien n'est écrit tant qu'il reste.
        maquettes = os.path.join(self.models, "maquettes")
        os.makedirs(maquettes)
        mm.write_json(os.path.join(maquettes, "essai.json"), self.maquette())
        for suffix in ("", "_frame", "_active_true"):
            stale = mm.template_path("essai", (0, 1, 0), suffix, models=self.models)
            mm.write_json(stale, {"elements": []})
            with self.assertRaises(SystemExit) as caught, contextlib.redirect_stdout(io.StringIO()):
                mm.main(["split", "essai", "--absent", "0,1,0", "--maquettes", maquettes, "--models", self.models])
            self.assertIn(os.path.basename(stale), str(caught.exception.code))
            self.assertIn("rien n'est écrit", str(caught.exception.code))
            self.assertTrue(os.path.isfile(stale), "jamais retiré d'office")
            self.assertFalse(any(os.path.isfile(mm.template_path("essai", c, models=self.models)) for c in self.CELLS))
            os.remove(stale)
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, mm.main(["split", "essai", "--absent", "0,1,0", "--maquettes", maquettes, "--models", self.models]))
        self.assertTrue(all(os.path.isfile(mm.template_path("essai", c, models=self.models)) for c in self.CELLS))

    def test_half_item_honours_the_absent_cells(self):
        # M2 : l'icône au 1/2 (bloc de plus de 3 cases) n'ignore plus --absent : un élément qui entre dans une case absente est refusé.
        whole = {d: {"texture": "#panel"} for d in mm.DIRS}
        long_l = {"block": "essai", "size": [1, 2, 4], "particle": "panel", "elements": [
            {"name": "bas", "from": [0, 0, 0], "to": [16, 16, 64], "faces": dict(whole)},
            {"name": "haut", "from": [0, 16, 16], "to": [16, 32, 64], "faces": dict(whole)}]}
        self.assertEqual(2, len(mm.half_item(long_l, absent=((0, 1, 0),))["elements"]))
        bump = {"name": "bosse", "from": [6, 15, 14], "to": [10, 17, 17], "faces": {"up": {"texture": "#panel"}}}
        bad = dict(long_l, elements=long_l["elements"] + [bump])
        self.assertEqual(3, len(mm.half_item(bad)["elements"]), "pavé plein : la bosse est permise")
        with self.assertRaises(ValueError) as caught:
            mm.half_item(bad, absent=((0, 1, 0),))
        self.assertIn("case absente 010", str(caught.exception))
        maquettes = os.path.join(self.models, "maquettes")
        os.makedirs(maquettes)
        mm.write_json(os.path.join(maquettes, "essai.json"), bad)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(2, mm.main(["item", "essai", "--size", "1", "2", "4", "--absent", "0,1,0", "--maquettes", maquettes,
                                         "--models", self.models]))
        self.assertIn("case absente 010", out.getvalue())
        self.assertFalse(os.path.isfile(os.path.join(self.models, "template_essai_item.json")))

    def test_icon_and_debug_templates_use_the_present_cells(self):
        self.write_l()
        icon = mm.composite("essai", self.fp, models=self.models)
        self.assertEqual(3, len(icon["elements"]))
        templates = mm.debug_templates("essai", self.fp)
        self.assertEqual(sorted("template_essai_%s.json" % mm.cell_name(c) for c in self.CELLS), sorted(templates))
        canopy = templates["template_essai_011.json"]
        self.assertIn("indice 2", canopy["__comment"], "numéro de case : indice compact")
        self.assertEqual(mm.debug_uv(2 + mm.DEBUG_FRONT), canopy["elements"][0]["faces"]["north"]["uv"], "pare-brise numéroté 2")
        self.assertIn("up", templates["template_essai_000.json"]["elements"][0]["faces"], "dessus du nez dessiné")
        with self.assertRaises(ValueError):
            mm.debug_templates("essai", self.fp, slabs=((0, 1, 0),))
        # Ligne de commande : debug puis check --debug avec --absent ; sans --absent, la case 010 manque.
        textures = os.path.join(self.models, "textures")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            mm.main(["debug", "essai", "--size", "1", "2", "2", "--absent", "0,1,0", "--models", self.models, "--textures", textures])
            self.assertFalse(os.path.isfile(mm.template_path("essai", (0, 1, 0), models=self.models)))
            self.assertEqual(0, mm.main(["check", "essai", "--size", "1", "2", "2", "--absent", "0,1,0", "--debug", "--models", self.models]))
            self.assertEqual(1, mm.main(["check", "essai", "--size", "1", "2", "2", "--debug", "--models", self.models]))
        self.assertIn("Contrôle de essai (1x2x2, cases absentes 010) :", out.getvalue())


if __name__ == "__main__":
    unittest.main(verbosity=1)
