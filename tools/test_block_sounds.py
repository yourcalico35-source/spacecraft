#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/block_sounds.py (sons des blocs, lot 1). Les sons ne sont pas dans le dépôt : ils sont rendus une fois
dans un dossier temporaire, puis décodés comme le jeu les rend.

Sur les fichiers : OGG Vorbis mono 48 kHz, durée exacte, pic ≤ −1 dBFS, niveau, début et fin à zéro, variantes vraiment
distinctes, équilibre grave / médium / aigu, aucune raie qui ferait un « bip », caractère de la porte et des boutons,
outils qui s'enchaînent sans battement ni trou, coups de gatling détachés, page d'écoute autonome et complète. Les neuf sons
que le joueur a gardés sont figés à l'octet près.
Sautés si ffmpeg/ffprobe sont introuvables. Sans ffmpeg : déterminisme, fenêtre des outils, plaque, catalogue.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds.py
        (ou : python -I -X utf8 tools/test_block_sounds.py)
"""
import base64
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import numpy as np  # noqa: E402

import block_sounds as bs  # noqa: E402
import thruster_sounds as ts  # noqa: E402

HAVE_FFMPEG = bool((os.environ.get("FFMPEG") or shutil.which("ffmpeg"))
                   and (os.environ.get("FFPROBE") or shutil.which("ffprobe")))
REPEATED = ("metal_place", "metal_break", "metal_step", "metal_hit", "ship_welder", "ship_grinder", "gatling_shot",
            "missile_launch")
# Les neuf sons gardés par le joueur : sha256 des variantes puis de l'enchaînement, bout à bout. Établi avec numpy 2.5.2,
# scipy 1.18.0 et ffmpeg 8.1.1 ; avec d'autres versions, un écart peut venir de l'outil et non du générateur.
KEPT = {
    "metal_place": "5ebe7c8b649b22ad973191ea80ab71fa0fb4878676865f4d5afec1025128550a",
    "metal_step": "71e117bdf6119efd14da9cbda3ca1671432639aa34331461958b45b81b9a7da3",
    "door_open": "5b3733c01e212168b3c999732b6372f4f0aa3b3315e95a6896b26874e4be7005",
    "door_close": "d3a180e18bc27ae2b08ae44a37cf69d2b3cc9114c400e0c6fcb29d82c341b953",
    "button_accept": "0fce1dc22b1e61cfed1a1df9e100635881878a42ead8786b429c24b27f95b27e",
    "button_deny": "b31e841d1a03b70895a77b3833d222d7e797e5fb22557eaf0f9fac2dca5baeca",
    "ship_welder": "b012854cc36b29731519bd7dd8f9791b5e2e2aa1ae4ce60eed08cda3b909568f",
    "ship_grinder": "7f8a00a7c9f9477c436a8993597e4e01117e100667100b08693f32514c3def8b",
    "missile_launch": "f107d1dd429662661fd2df0323dcd58e442f05162e3763e5649301afa3c7b02a",
}


def line_share(x, f_min=1000.0, skip=0.02):
    """Part de l'énergie (pondérée K, après l'attaque) tenue par la raie la plus forte au-dessus de f_min, à ± 3 %."""
    y = ts.k_weight(np.concatenate([x[bs.count(skip):], np.zeros(ts.SR)]))
    p = np.abs(np.fft.rfft(y)) ** 2
    f = ts.freqs(len(y))
    top = f[np.argmax(np.where(f >= f_min, p, 0.0))]
    return float(p[np.abs(f - top) < 0.03 * top].sum() / p.sum())


class CatalogueTest(unittest.TestCase):
    def test_twelve_sounds_with_enough_variants(self):
        self.assertEqual(12, len(bs.SOUNDS))
        for name in REPEATED:
            self.assertTrue(3 <= bs.SOUNDS[name].variants <= 5, name)
        self.assertEqual(sorted(bs.FILES), sorted(set(bs.FILES)))
        self.assertEqual(set(bs.SOUNDS), {name for _family, rows in bs.PAGE_ROWS for name, *_rest in rows})
        self.assertEqual(set(bs.SOUNDS), set(bs.situations()))

    def test_game_durations(self):
        for name, (lo, hi) in {"metal_step": (0.15, 0.30), "metal_place": (0.20, 0.40), "metal_hit": (0.10, 0.20),
                               "gatling_shot": (0.20, 0.35)}.items():
            self.assertTrue(lo <= bs.SOUNDS[name].seconds <= hi, name)
        self.assertAlmostEqual(0.45, bs.DOOR_SECONDS)
        for name in ("door_open", "door_close"):
            self.assertGreater(bs.SOUNDS[name].seconds, bs.DOOR_SECONDS + 0.15, name)

    def test_nothing_goes_into_the_mod(self):
        # lot d'écoute : la sortie par défaut est dans build/, jamais dans les ressources
        build = os.path.join(ts.ROOT, "build") + os.sep
        self.assertTrue(bs.DEFAULT_OUT.startswith(build) and bs.DEFAULT_PREVIEWS.startswith(build))

    def test_command_line_takes_no_audio_source(self):
        with self.assertRaises(SystemExit):
            bs.main(["--source", "quelconque.wav", "--quiet"])


class SynthesisTest(unittest.TestCase):
    def test_deterministic_and_independent(self):
        # même graine, mêmes échantillons ; et un son rendu seul est celui du lot complet
        whole = bs.synthesize()
        self.assertEqual(set(bs.FILES), set(whole))
        for name in bs.SOUNDS:
            for f, x in bs.synthesize((name,)).items():
                self.assertTrue(np.array_equal(whole[f], x), f)

    def test_tool_window_powers_add_up_to_one(self):
        w = bs.tool_window()
        step = bs.count(bs.TOOL_INTERVAL)
        self.assertEqual(bs.count(bs.TOOL_SECONDS), len(w))
        total = sum(w[i * step:(i + 1) * step] ** 2 for i in range(len(w) // step))
        self.assertTrue(np.allclose(total, 1.0, atol=1e-9))
        self.assertLess(max(w[0], w[-1]), 1e-2)

    def test_plate_is_inharmonic_and_loses_its_treble_first(self):
        x = bs.plate_ir(np.random.default_rng(1), 100.0, 0.5, 0.35)
        self.assertEqual(0.0, x[0])

        def treble(a, b):
            seg = x[bs.count(a):bs.count(b)] * np.hanning(bs.count(b) - bs.count(a))
            p, f = np.abs(np.fft.rfft(seg)) ** 2, ts.freqs(len(seg))
            return p[f > 2000].sum() / p.sum()
        self.assertLess(treble(0.10, 0.15), 0.5 * treble(0.0, 0.05))

    def test_repeat_measure_hears_a_gap(self):
        # le contrôle des outils voit bien un défaut : le même bruit coupé 50 ms à chaque répétition
        n = 3 * ts.SR
        x = ts.shaped_noise(n, np.random.default_rng(2), ts.lowpass(ts.freqs(n), 2000, 2))
        ripple, hole = bs.repeat_ripple(x, 0.2, 0.2)
        self.assertTrue(ripple < 1.0 and hole > -3.0, (ripple, hole))
        ripple, hole = bs.repeat_ripple(x * (np.arange(n) % bs.count(0.2) > bs.count(0.05)), 0.2, 0.2)
        self.assertTrue(ripple > 4.0 and hole < -10.0, (ripple, hole))


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class RenderedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.mkdtemp(prefix="block_sounds_test_")
        cls.folder = os.path.join(cls.temp, "blocs")
        cls.audio = bs.render(cls.folder)
        cls.scenes = bs.render_situations(os.path.join(cls.folder, bs.SITUATION), cls.audio)
        cls.page = os.path.join(cls.temp, bs.PAGE)
        bs.write_lot1_page(cls.page, cls.folder)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.temp, ignore_errors=True)

    def every(self):
        """(nom, signal, chemin) de tous les .ogg : variantes et enchaînements."""
        for f, x in self.audio.items():
            yield f, x, os.path.join(self.folder, f + ".ogg")
        for f, x in self.scenes.items():
            yield bs.SITUATION + "/" + f, x, os.path.join(self.folder, bs.SITUATION, f + ".ogg")

    def test_vorbis_mono_48k_with_exact_length(self):
        for name, x, path in self.every():
            info = ts.probe(path)
            self.assertEqual(("vorbis", 1, 48000), (info["codec"], info["channels"], info["sample_rate"]), name)
            self.assertEqual(1, x.ndim, name)
        for f, x in self.audio.items():
            self.assertEqual(bs.expected_samples(f), len(x), f)

    def test_peak_at_most_minus_one_dbfs(self):
        for name, x, _path in self.every():
            self.assertLessEqual(float(ts.gain_to_db(np.max(np.abs(x)))), bs.PEAK_CEILING_DBFS, name)

    def test_starts_and_ends_at_zero(self):
        ms = bs.count(0.001)
        for name, x, _path in self.every():
            peak = np.max(np.abs(x))
            self.assertLess(abs(x[0]), 0.005 * peak, name)                   # −46 dB, 1,5 ms avant l'attaque
            self.assertLess(np.max(np.abs(x[-ms:])), 0.002 * peak, name)     # −54 dB sur la dernière milliseconde

    def test_loudness(self):
        for f, x in self.audio.items():
            sound = bs.SOUNDS[bs.sound_of(f)]
            if bs.sound_of(f) not in bs.TOOLS:
                self.assertAlmostEqual(sound.lufs, bs.momentary_lufs(x), delta=0.4, msg=f)
        for name in bs.TOOLS:
            steady = ts.loudness_lufs(bs.steady_part(name, self.scenes[name]))
            self.assertAlmostEqual(bs.SOUNDS[name].lufs, steady, delta=1.0, msg=name)

    def test_variants_are_really_different(self):
        for name in REPEATED:
            group = bs.files_of(name)
            for i, a in enumerate(group):
                for b in group[i + 1:]:
                    gap, corr = bs.variant_distance(self.audio[a], self.audio[b])
                    self.assertGreater(gap, 1.5, (a, b))
                    self.assertLess(corr, 0.7, (a, b))

    def test_balance(self):
        # du corps dans le grave, pas d'aigu agressif : au plus un cinquième de l'énergie perçue entre 2 et 5 kHz
        for f, x in self.audio.items():
            share = bs.band_shares(x)
            self.assertGreater(share["grave"], 0.12, (f, share))
            self.assertLess(share["dur"], 0.20, (f, share))
            self.assertLess(share["air"], 0.15, (f, share))

    def test_no_beep(self):
        for f, x in self.audio.items():
            self.assertLess(line_share(x), 0.22, f)
        # ni raie fine et tenue dans le travail continu des outils (12 dB : 2 s de bruit donnent un spectre moyen moins
        # lisse que les boucles de propulseurs, jugées à 10 dB)
        for name in bs.TOOLS:
            self.assertEqual([], ts.tonal_peaks(self.scenes[name], f_min=700.0, contrast_db=12.0), name)

    def test_tools_flow_without_gap_nor_beat(self):
        for name in bs.TOOLS:
            for k in range(6):                                               # six tirages de variantes, comme en jeu
                x = bs.mixdown(bs.repeated(name, 14, bs.TOOL_INTERVAL, np.random.default_rng(k)), self.audio)
                ripple, hole = bs.repeat_ripple(x, bs.TOOL_INTERVAL, bs.TOOL_SECONDS)
                self.assertLess(ripple, 2.5, (name, k))
                self.assertGreater(hole, -6.0, (name, k))

    def test_gatling_shots_stay_separate(self):
        x = self.scenes["gatling_shot"]
        e = bs.envelope(x, 0.02)
        shot = round(bs.SHOT_INTERVAL / 0.002)
        for i in range(9):
            cycle = e[i * shot:(i + 1) * shot]
            self.assertGreater(float(ts.gain_to_db(cycle.max() / cycle.min())), 12.0, i)

    def test_door_follows_its_movement(self):
        for name in ("door_open", "door_close"):
            x = self.audio[name]
            e = bs.envelope(x, 0.02)
            moving = np.median(e[round(0.12 / 0.002):round(0.36 / 0.002)])
            self.assertLess(float(ts.gain_to_db(e[round(0.62 / 0.002)] / moving)), -8.0, name)
        # la fermeture se termine par son choc le plus fort, au bout de la course
        e = bs.envelope(self.audio["door_close"], 0.02)
        self.assertAlmostEqual(bs.DOOR_SECONDS, np.argmax(e) * 0.002, delta=0.03)
        self.assertGreater(float(ts.gain_to_db(e.max() / np.median(e[round(0.12 / 0.002):round(0.36 / 0.002)]))), 5.0)

    def test_buttons_tell_yes_from_no(self):
        yes, no = self.audio["button_accept"], self.audio["button_deny"]
        self.assertGreater(bs.band_shares(yes)["dur"], 5 * bs.band_shares(no)["dur"])     # clair contre sourd
        self.assertGreater(bs.band_shares(no)["grave"], bs.band_shares(yes)["grave"])
        self.assertGreater(len(no), 1.3 * len(yes))

    def test_kept_sounds_are_untouched(self):
        for name, expected in KEPT.items():
            digest = hashlib.sha256()
            for f in bs.files_of(name) + (bs.SITUATION + "/" + name,):
                with open(os.path.join(self.folder, *f.split("/")) + ".ogg", "rb") as fh:
                    digest.update(fh.read())
            self.assertEqual(expected, digest.hexdigest(), name)

    def test_page_tells_when_the_sounds_are_really_heard(self):
        # un bloc de métal ne se mine pas : il part à la meuleuse, et la frappe ne le casse jamais
        with open(self.page, encoding="utf-8") as fh:
            text = re.sub(r"const CLIPS = .*", "", fh.read())
        self.assertIsNone(re.search(r"\bmin(e|es|és?|er|age)\b", text))
        self.assertIn("La meuleuse finit de démonter le bloc", text)
        self.assertEqual(3, text.count(bs.REDONE))
        used = [f for _t, f, _g in bs.situations()["metal_break"]]
        self.assertEqual({"ship_grinder", "metal_break"}, {bs.sound_of(f) for f in used})

    def test_same_bytes_again(self):
        again = os.path.join(self.temp, "encore")
        bs.render(again, ("metal_step", "ship_welder", "door_close"))
        for f in os.listdir(again):
            with open(os.path.join(again, f), "rb") as a, open(os.path.join(self.folder, f), "rb") as b:
                self.assertEqual(a.read(), b.read(), f)

    def test_page_is_self_contained(self):
        with open(self.page, encoding="utf-8") as fh:
            text = fh.read()
        self.assertLess(os.path.getsize(self.page), 8_000_000)
        self.assertIsNone(re.search(r"https?://|\bsrc=|\bhref=|@import|url\(", text))
        clips = json.loads(re.search(r"const CLIPS = (\{.*?\});", text).group(1))
        self.assertEqual({name for name, _x, _path in self.every()}, set(clips))
        self.assertEqual(sorted(clips), sorted(re.findall(r'data-clip="([^"]+)"', text)))
        for name, _x, path in self.every():
            with open(path, "rb") as fh:
                self.assertEqual(fh.read(), base64.b64decode(clips[name]), name)


if __name__ == "__main__":
    unittest.main()
