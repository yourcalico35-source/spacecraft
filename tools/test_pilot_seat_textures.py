#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/pilot_seat_textures.py (siège de pilotage et siège passager) : les rotations d'élément du contrôle du modèle et des vues sont lues comme celles des
gabarits à empreinte (tools/multicell_models.py, rotation_steps : mono-axe ou forme d'Euler x puis y puis z), centre forcé pour
les normales ; un élément tourné à la mode d'Euler passe le contrôle au lieu de le faire planter ; une forme inconnue est refusée.

Usage : python -I tools/test_pilot_seat_textures.py
"""
import json
import math
import os
import sys
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import multicell_models as mm  # noqa: E402
import pilot_seat_textures as ps  # noqa: E402
from PIL import Image  # noqa: E402


class RotationTest(unittest.TestCase):
    EULER = {"origin": [11, 12, 15], "x": 10, "y": 0, "z": 30}

    def assertClose(self, expected, actual, tol=1e-9):
        self.assertTrue(all(abs(expected[a] - actual[a]) <= tol for a in range(3)), "%r attendu, %r obtenu" % (expected, actual))

    def test_single_axis_is_unchanged(self):
        # +90° autour de y : l'est passe au nord (main droite), autour de x : le haut passe au sud (convention du jeu).
        self.assertClose((8.0, 8.0, 0.0), ps.rotate((16, 8, 8), {"origin": [8, 8, 8], "axis": "y", "angle": 90}))
        self.assertClose((8.0, 8.0, 16.0), ps.rotate((8, 16, 8), {"origin": [8, 8, 8], "axis": "x", "angle": 90}))
        self.assertEqual((1, 2, 3), ps.rotate((1, 2, 3), None))

    def test_euler_form_is_read_like_the_templates(self):
        self.assertClose((11.315, 13.454, 20.271), ps.rotate((12, 14, 20), self.EULER), 1e-3)
        for point in ((0, 0, 0), (12, 14, 20), (16, 3, 9)):
            self.assertClose(mm.rotate(point, self.EULER), ps.rotate(point, self.EULER))
            single = {"origin": [3, 5, 7], "axis": "z", "angle": 22.5}
            self.assertClose(mm.rotate(point, single), ps.rotate(point, single))

    def test_normals_turn_about_the_forced_origin(self):
        normal = ps.rotate(ps.NORMALS["up"], {"origin": [8, 8, 8], "axis": "x", "angle": 90}, origin=(0.0, 0.0, 0.0))
        self.assertClose((0.0, 0.0, 1.0), normal)
        turned = ps.rotate(ps.NORMALS["north"], self.EULER, origin=(0.0, 0.0, 0.0))
        self.assertAlmostEqual(1.0, math.sqrt(sum(c * c for c in turned)), places=12)

    def test_euler_element_passes_the_model_check(self):
        uv = [0, 0, 2, 2]
        model = {"elements": [{"from": [7, 7, 7], "to": [9, 9, 9], "rotation": {"origin": [8, 8, 8], "x": 22.5, "y": 0, "z": 22.5},
                               "faces": {d: {"uv": uv, "texture": "#base"} for d in ps.NORMALS}}]}
        faces = list(ps.model_faces(model))
        self.assertEqual(6, len(faces))
        for _name, _d, _face, p00, p10, p01, n in faces:
            self.assertAlmostEqual(2.0, math.dist(p00, p10), places=9)
            self.assertAlmostEqual(2.0, math.dist(p00, p01), places=9)
            self.assertAlmostEqual(1.0, math.sqrt(sum(c * c for c in n)), places=9)
        warns = ps.check_model(model)
        self.assertFalse(any("debordement" in w or "etire" in w for w in warns), warns)

    def test_unknown_rotation_form_is_refused(self):
        for rot in ({"origin": [8, 8, 8]}, {"origin": [8, 8, 8], "axis": "x"}, {"origin": [8, 8, 8], "axis": "w", "angle": 22.5}):
            with self.assertRaises(ValueError):
                ps.rotate((0, 0, 0), rot)


class PassengerSeatTest(unittest.TestCase):
    """Siège passager : le siège de pilotage sans commandes, cuir bleu ; gabarit sans alerte, PNG commités à jour."""

    @staticmethod
    def model(path):
        with open(path, encoding="utf-8") as fh:
            return json.load(fh)

    def test_template_is_the_pilot_seat_without_controls(self):
        pilot, passenger = self.model(ps.DEFAULT_MODEL), self.model(ps.PASSENGER_MODEL)
        expected = [e for e in pilot["elements"] if not e["name"].startswith(("console_", "stick_"))]
        text = json.dumps(expected).replace("#controls", "#arms")
        self.assertEqual(json.loads(text), passenger["elements"])
        self.assertEqual(16, len(passenger["elements"]))

    def test_templates_fit_their_atlases(self):
        ps.check_regions()
        self.assertEqual([], ps.check_model(self.model(ps.DEFAULT_MODEL)))
        self.assertEqual([], ps.check_model(self.model(ps.PASSENGER_MODEL), ps.PASSENGER_SLOTS))

    def test_committed_pngs_match_generator(self):
        for name, tex in ps.build_textures().items():
            path = os.path.join(ps.DEFAULT_OUT, name + ".png")
            with Image.open(path) as im:
                self.assertEqual(tex.image().tobytes(), im.convert("RGBA").tobytes(), path)


if __name__ == "__main__":
    unittest.main()
