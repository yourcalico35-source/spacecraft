#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/compare_screenshots.py (MULTICELL_L2_DESIGN §9 et §12.7) : le script est lancé comme en usage réel, sur des
dossiers temporaires d'images Pillow synthétiques, et son code de retour est vérifié. Cas : rien de comparé (dossiers vides,
captures restées dans un sous-dossier « screenshots », filtre --only trop étroit) ; noms différents, en paire et en série ;
dossiers identiques ; série (écart systématique, écart disjoint sous du bruit, bruit commun aux deux côtés) ; tailles
différentes ; masque de bruit au-delà de 1 % en paire.

Usage : python -I -X utf8 tools/test_compare_screenshots.py
"""
import os
import subprocess
import sys
import tempfile
import unittest

from PIL import Image

sys.dont_write_bytecode = True
TOOL = os.path.join(os.path.dirname(os.path.abspath(__file__)), "compare_screenshots.py")
BASE = (10, 20, 30, 255)


class CompareCase(unittest.TestCase):
	"""Dossiers de captures synthétiques de 8×8 pixels dans un dossier temporaire."""

	def setUp(self):
		self.tmp = tempfile.TemporaryDirectory()
		self.addCleanup(self.tmp.cleanup)

	def folder(self, name, shots=None, size=(8, 8)):
		"""Crée le dossier <name> ; shots : {nom de fichier: {(x, y): couleur}}."""
		path = os.path.join(self.tmp.name, name)
		os.makedirs(path, exist_ok=True)
		for file, pixels in (shots or {}).items():
			image = Image.new("RGBA", size, BASE)
			for position, color in pixels.items():
				image.putpixel(position, color)
			image.save(os.path.join(path, file))
		return path

	def run_tool(self, *args):
		result = subprocess.run([sys.executable, "-I", "-X", "utf8", TOOL, *args], capture_output=True, text=True, encoding="utf-8")
		return result.returncode, result.stdout + result.stderr

	def series(self, before, after):
		"""Série à deux passages de chaque côté ; before et after : deux dicts {nom de fichier: pixels}."""
		b = [self.folder(f"b{i}", shots) for i, shots in enumerate(before)]
		a = [self.folder(f"a{i}", shots) for i, shots in enumerate(after)]
		return self.run_tool("--systematic", "--before", *b, "--after", *a)

	# --- rien de comparé ---

	def test_empty_folders(self):
		code, out = self.run_tool(self.folder("e1"), self.folder("e2"))
		self.assertEqual(code, 1, out)
		self.assertIn("aucune capture comparée", out)

	def test_nested_screenshots_folder_gives_hint(self):
		nested = self.folder("n1")
		self.folder(os.path.join("n1", "screenshots"), {"0001_a.png": {}})
		code, out = self.run_tool(nested, self.folder("n2"))
		self.assertEqual(code, 1, out)
		self.assertIn("sous-dossier « screenshots »", out)
		self.assertIn(nested, out)

	def test_only_filter_too_narrow(self):
		a = self.folder("a", {"0001_x.png": {}})
		b = self.folder("b", {"0009_x.png": {}})
		code, out = self.run_tool(a, b, "--only", "zzz")
		self.assertEqual(code, 1, out)
		self.assertIn("aucune capture comparée", out)

	def test_missing_folder_gives_2(self):
		code, _ = self.run_tool(self.folder("a"), os.path.join(self.tmp.name, "absent"))
		self.assertEqual(code, 2)

	# --- noms ---

	def test_pair_names_differ(self):
		a = self.folder("a", {"0001_x.png": {}, "0002_y.png": {}})
		b = self.folder("b", {"0005_x.png": {}})
		code, out = self.run_tool(a, b)
		self.assertEqual(code, 1, out)
		self.assertIn("absente(s) ici : y", out)

	def test_series_names_differ(self):
		both = {"0001_x.png": {}, "0002_y.png": {}}
		code, out = self.series([both, both], [both, {"0001_x.png": {}}])
		self.assertEqual(code, 1, out)
		self.assertIn("absente(s) ici : y", out)

	# --- paire ---

	def test_pair_identical_ignores_counter(self):
		code, out = self.run_tool(self.folder("a", {"0001_x.png": {}}), self.folder("b", {"0009_x.png": {}}))
		self.assertEqual(code, 0, out)
		self.assertIn("1 captures comparées, 0 pixels hors masque", out)

	def test_pair_difference_outside_mask(self):
		a = self.folder("a", {"0001_x.png": {}})
		b = self.folder("b", {"0001_x.png": {(1, 1): (0, 0, 0, 255)}})
		a2 = self.folder("a2", {"0001_x.png": {}})
		code, out = self.run_tool(a, b, "--mask-from", a2)
		self.assertEqual(code, 1, out)
		self.assertIn("1 pixels d'écart hors masque", out)

	def test_pair_different_sizes(self):
		a = self.folder("a", {"0001_x.png": {}})
		b = self.folder("b", {"0001_x.png": {}}, size=(8, 9))
		code, out = self.run_tool(a, b)
		self.assertEqual(code, 1, out)
		self.assertIn("tailles différentes", out)

	def test_pair_mask_above_one_percent_fails_even_when_covering_the_difference(self):
		# Un pixel sur 64 (1,6 %) : le masque couvre l'écart (0 pixel hors masque) mais dépasse 1 %, d'où l'échec.
		a = self.folder("a", {"0001_x.png": {}})
		a2 = self.folder("a2", {"0001_x.png": {(0, 0): (9, 9, 9, 255)}})
		b = self.folder("b", {"0001_x.png": {(0, 0): (8, 8, 8, 255)}})
		code, out = self.run_tool(a, b, "--mask-from", a2)
		self.assertEqual(code, 1, out)
		self.assertIn("masque de bruit", out)
		self.assertNotIn("pixels d'écart hors masque", out)

	# --- série ---

	def test_series_systematic_difference(self):
		code, out = self.series([{"0001_x.png": {}}] * 2, [{"0001_x.png": {(1, 1): (0, 0, 0, 255)}}] * 2)
		self.assertEqual(code, 1, out)
		self.assertIn("1 pixels d'écart systématique", out)

	def test_series_disjoint_difference_under_noise(self):
		def shot(value):
			return {"0001_x.png": {(2, 2): (value, 0, 0, 255)}}
		code, out = self.series([shot(1), shot(2)], [shot(3), shot(4)])
		self.assertEqual(code, 1, out)
		self.assertIn("écart disjoint", out)
		self.assertNotIn("pixels d'écart systématique", out)

	def test_series_shared_noise_passes(self):
		def shot(value):
			return {"0001_x.png": {(2, 2): (value, 0, 0, 255)}}
		code, out = self.series([shot(1), shot(2)], [shot(2), shot(1)])
		self.assertEqual(code, 0, out)

	def test_series_identical_passes(self):
		code, out = self.series([{"0001_x.png": {}}] * 2, [{"0009_x.png": {}}] * 2)
		self.assertEqual(code, 0, out)

	def test_series_different_sizes(self):
		before = [self.folder("b0", {"0001_x.png": {}}), self.folder("b1", {"0001_x.png": {}})]
		after = [self.folder("a0", {"0001_x.png": {}}), self.folder("a1", {"0001_x.png": {}}, size=(9, 8))]
		code, out = self.run_tool("--systematic", "--before", *before, "--after", *after)
		self.assertEqual(code, 1, out)
		self.assertIn("tailles différentes", out)

	def test_series_unstable_above_one_percent_is_warned_not_failed(self):
		# Deux pixels instables sur 64 (3 %) de façon identique des deux côtés : ni systématique ni disjoint, simple avertissement.
		one = {"0001_x.png": {(x, 0): (x + 1, 0, 0, 255) for x in range(2)}}
		two = {"0001_x.png": {(x, 0): (x + 50, 0, 0, 255) for x in range(2)}}
		code, out = self.series([one, two], [one, two])
		self.assertEqual(code, 0, out)
		self.assertIn("pixels instables", out)

	def test_series_needs_two_runs_per_side(self):
		code, _ = self.run_tool("--systematic", "--before", self.folder("b0"), "--after", self.folder("a0"), self.folder("a1"))
		self.assertEqual(code, 2)  # argparse.error


if __name__ == "__main__":
	unittest.main(verbosity=1)
