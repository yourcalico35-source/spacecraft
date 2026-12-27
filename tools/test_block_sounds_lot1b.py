#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/block_sounds_lot1b.py (trois styles au choix pour le démontage, la frappe et la gatling). Les sons sont rendus
une fois dans un dossier temporaire, puis décodés comme le jeu les rend.

Formats et niveaux, bords à zéro, mêmes octets à chaque lancement ; variantes distinctes, et styles nettement plus éloignés
entre eux que leurs variantes ; ce qui fait chaque style (graves, durée, cadence, moteur) ; frappe discrète ; raccord du son
continu ; page autonome, complète, et qui dit vrai sur le jeu. Sautés si ffmpeg/ffprobe sont introuvables.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds_lot1b.py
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
from scipy import signal  # noqa: E402

import block_sounds as bs  # noqa: E402
import block_sounds_lot1b as lot  # noqa: E402
import thruster_sounds as ts  # noqa: E402

HAVE_FFMPEG = bool((os.environ.get("FFMPEG") or shutil.which("ffmpeg"))
                   and (os.environ.get("FFPROBE") or shutil.which("ffprobe")))
CONTINUOUS = lot.files_of("gatling_b")
# Styles choisis par le joueur le 2026-12-24 : figés à l'octet près
KEPT = {
    "dismantle_b": "30d9cd92c92c4a4fcf8b08370a830648c66fe0877d5d2e6f58be4da9b51801df",
    "hit_a": "cd09151f135130ec54d3742736216d1e55149eb0fd7b2f4c14b363a0137c3f2c",
    "gatling_a": "1b52a8b8b0fef73dcb579cb4cbe958301231bfebc38fec3f8c09e0ab783838b1",
}


def level(x, a, b):
    """Niveau efficace (dB) entre a et b secondes."""
    return float(ts.gain_to_db(ts.rms(x[bs.count(a):bs.count(b)]) + 1e-9))


class CatalogueTest(unittest.TestCase):
    def test_three_styles_for_each_sound(self):
        self.assertEqual({s + "_" + style for s in ("dismantle", "hit", "gatling") for style in "abc"}, set(lot.SOUNDS))
        for name, style in lot.SOUNDS.items():
            if name != "gatling_b":
                self.assertGreaterEqual(style.variants, 3, name)
        for name in ("dismantle_a", "dismantle_b", "dismantle_c"):
            self.assertTrue(0.3 <= lot.SOUNDS[name].seconds <= 0.6, name)

    def test_game_rhythm(self):
        self.assertAlmostEqual(0.1, lot.SHOT)                      # 10 balles par seconde
        self.assertAlmostEqual(2 * lot.SHOT, bs.SHOT_INTERVAL)     # un son tous les 4 ticks : deux coups par fichier
        self.assertAlmostEqual(0.2, lot.HIT_INTERVAL)
        self.assertEqual(0.25, lot.HIT_GAIN)

    def test_nothing_goes_into_the_mod(self):
        self.assertIn(os.path.join("build", "sound_previews"), lot.DEFAULT_OUT)


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class RenderedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.mkdtemp(prefix="block_sounds_lot1b_test_")
        cls.folder = os.path.join(cls.temp, "sons")
        cls.audio = lot.render(cls.folder)
        cls.scenes = lot.render_scenes(os.path.join(cls.folder, bs.SITUATION), cls.audio)
        cls.page = os.path.join(cls.temp, lot.PAGE)
        lot.write_page(cls.page, cls.folder)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.temp, ignore_errors=True)

    def every(self):
        for f, x in self.audio.items():
            yield f, x, os.path.join(self.folder, f + ".ogg")
        for f, x in self.scenes.items():
            yield bs.SITUATION + "/" + f, x, os.path.join(self.folder, bs.SITUATION, f + ".ogg")

    def takes(self, name):
        return [self.audio[f] for f in lot.files_of(name)]

    def test_format_and_peak(self):
        self.assertEqual(set(lot.FILES), set(self.audio))
        for name, x, path in self.every():
            info = ts.probe(path)
            self.assertEqual(("vorbis", 1, 48000), (info["codec"], info["channels"], info["sample_rate"]), name)
            self.assertLessEqual(float(ts.gain_to_db(np.max(np.abs(x)))), bs.PEAK_CEILING_DBFS, name)
        for f, x in self.audio.items():
            if f not in CONTINUOUS:
                self.assertEqual(bs.count(lot.SOUNDS[f.rsplit("_", 1)[0]].seconds), len(x), f)

    def test_no_click_at_either_end(self):
        ms = bs.count(0.001)
        for name, x, _path in self.every():
            if name == "gatling_b_loop":
                continue
            peak = np.max(np.abs(x))
            self.assertLess(abs(x[0]), 0.005 * peak, name)
            self.assertLess(np.max(np.abs(x[-ms:])), 0.003 * peak, name)

    def test_loudness(self):
        for f, x in self.audio.items():
            if f not in CONTINUOUS:
                self.assertAlmostEqual(lot.SOUNDS[f.rsplit("_", 1)[0]].lufs, bs.momentary_lufs(x), delta=0.4, msg=f)

    def test_styles_are_further_apart_than_their_variants(self):
        for sound in ("dismantle", "hit", "gatling"):
            styles = {s: self.takes("%s_%s" % (sound, s)) for s in "abc"}
            styles["b"] = [self.audio["gatling_b_loop"]] if sound == "gatling" else styles["b"]
            for s, group in styles.items():
                for i, a in enumerate(group):
                    for b in group[i + 1:]:
                        gap, corr = bs.variant_distance(a, b)
                        self.assertGreater(gap, 1.0, (sound, s))
                        self.assertLess(corr, 0.75, (sound, s))
            for p, q in ("ab", "ac", "bc"):
                nearest = min(bs.variant_distance(a, b)[0] for a in styles[p] for b in styles[q])
                self.assertGreater(nearest, 6.0, (sound, p, q))

    def test_nothing_harsh(self):
        for f, x in self.audio.items():
            share = bs.band_shares(x)
            self.assertLess(share["dur"], 0.26, (f, share))
            self.assertLess(share["air"], 0.03, (f, share))
            if f.startswith(("hit", "dismantle_b")):
                self.assertLess(share["dur"], 0.06, (f, share))

    def test_dismantling_styles(self):
        a, b, c = (self.takes("dismantle_" + s) for s in "abc")
        for x in a:                                                # la pièce part en plusieurs temps
            self.assertGreater(bs.fall_time(x), 0.18)
        for x in b:                                                # grave, et vite éteint
            self.assertGreater(bs.band_shares(x)["grave"], 0.70)
            self.assertLess(bs.fall_time(x), 0.13)
        for x in c:                                                # un clac, rien d'autre
            self.assertLess(bs.fall_time(x), 0.045)
            self.assertLess(bs.band_shares(x)["grave"], 0.25)

    def test_dismantling_is_heard_over_the_grinder(self):
        grinder = bs.synthesize(("ship_grinder",))
        floor = np.concatenate(list(grinder.values()))
        for name in ("dismantle_a", "dismantle_b", "dismantle_c"):
            for x in self.takes(name):
                self.assertGreater(float(ts.gain_to_db(bs.envelope(x, 0.01).max() / ts.rms(floor))), 8.0, name)

    def test_hitting_is_discreet(self):
        for s, ceiling in (("a", -32.0), ("b", -34.0), ("c", -39.0)):
            self.assertLess(bs.momentary_lufs(self.scenes["hit_" + s]), ceiling, s)
        a, b, c = (self.takes("hit_" + s) for s in "abc")
        self.assertGreater(min(bs.band_shares(x)["grave"] for x in a), 3 * max(bs.band_shares(x)["grave"] for x in b))
        self.assertGreater(min(bs.fall_time(x) for x in b), 1.4 * max(bs.fall_time(x) for x in a))
        self.assertLess(max(bs.fall_time(x) for x in c), 0.025)

    def test_gatling_rhythm_and_space(self):
        start, seconds = lot.BURSTS[1]
        depth = {s: lot.pulse_depth(self.scenes["gatling_" + s], start + 0.5, start + 2.4) for s in "abc"}
        self.assertGreater(depth["a"], 5.0)                        # coups détachés malgré la traîne
        self.assertGreater(depth["c"], 6.0)
        self.assertLess(depth["b"], 3.0)                           # presque continue
        after = {s: level(self.scenes["gatling_" + s], start + seconds + 0.3, start + seconds + 0.4)
                 - level(self.scenes["gatling_" + s], start + 1.0, start + 2.0) for s in "abc"}
        for s in "ab":
            self.assertGreater(after[s], -20.0, s)                 # le lieu répond encore
        self.assertTrue(-50.0 < after["c"] < -25.0, after)
        self.assertGreater(min(bs.band_shares(x)["grave"] for x in self.takes("gatling_a")), 0.35)
        self.assertLess(max(bs.band_shares(x)["grave"] for x in self.takes("gatling_c")), 0.20)

    def test_gatling_shots_are_not_clones(self):
        # défaut de la première version : enveloppes corrélées à 0,95 et plus d'un coup à l'autre
        for name in ("gatling_a", "gatling_c"):
            shots = [bs.envelope(x[bs.count(i * lot.SHOT):bs.count((i + 1) * lot.SHOT)], 0.005)
                     for x in self.takes(name) for i in (0, 1)]
            corr = np.corrcoef(np.array([e[:45] for e in shots]))
            self.assertLess(float(np.median(corr[np.triu_indices(len(shots), 1)])), 0.93, name)

    def test_rotary_gun_is_one_continuous_sound(self):
        seam = ts.seam_stats(self.audio["gatling_b_loop"])
        self.assertLess(seam["jump_percentile"], 99.0)
        self.assertLess(abs(seam["seam_rms_delta_db"]), 2.0)
        self.assertEqual(bs.count(lot.LOOP_SECONDS), len(self.audio["gatling_b_loop"]))
        # aux deux fondus d'un tick (départ vers boucle, boucle vers fin), ni trou ni bosse
        x = lot.rotary_burst(self.audio, 1.5)
        steady = level(x, 0.7, 1.4)
        self.assertLess(abs(level(x, lot.START_SECONDS, lot.START_SECONDS + lot.SWAP) - steady), 3.0)
        self.assertGreater(level(x, 1.5, 1.5 + lot.SWAP) - steady, -8.0)

    def line(self, x, at, hz):
        """Contraste (dB) de la raie la plus forte à 10 % de `hz`, sur 85 ms autour de `at`, au-dessus de la médiane 60–1000 Hz."""
        f, t, z = signal.stft(x, ts.SR, nperseg=4096, noverlap=4096 - 480)
        m = np.abs(z[:, np.argmin(np.abs(t - at))])
        return float(ts.gain_to_db(m[np.abs(f / hz - 1.0) < 0.10].max() / np.median(m[(f > 60) & (f < 1000)])))

    def test_rotary_motor_spins_up_then_down(self):
        for at, hz in ((0.08, 129.0), (0.13, 176.0), (0.18, 234.0)):
            self.assertGreater(self.line(self.audio["gatling_b_start"], at, hz), 8.0, at)
        for at in (0.15, 0.45, 0.8):
            self.assertGreater(self.line(self.audio["gatling_b_end"], at, lot.WHINE_HZ * np.exp(-at / 0.5)), 8.0, at)

    def test_from_afar_is_duller_and_quieter(self):
        for s in "abc":
            near, far = self.scenes["gatling_" + s], self.scenes["gatling_%s_40" % s]
            self.assertLess(bs.momentary_lufs(far), bs.momentary_lufs(near) - 6.0, s)
            self.assertLess(lot.centroid(far), 0.5 * lot.centroid(near), s)

    def test_same_bytes_again(self):
        again = os.path.join(self.temp, "encore")
        lot.render(again, ("dismantle_a", "hit_c", "gatling_b", "gatling_c"))
        for f in os.listdir(again):
            with open(os.path.join(again, f), "rb") as a, open(os.path.join(self.folder, f), "rb") as b:
                self.assertEqual(a.read(), b.read(), f)

    def test_chosen_styles_are_frozen(self):
        for name, expected in KEPT.items():
            digest = hashlib.sha256()
            for f in lot.files_of(name):
                with open(os.path.join(self.folder, f + ".ogg"), "rb") as fh:
                    digest.update(fh.read())
            self.assertEqual(expected, digest.hexdigest(), name)

    def test_page_is_self_contained_and_true(self):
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
        words = re.sub(r"const CLIPS = .*", "", text)
        self.assertIsNone(re.search(r"\bmin(e|es|és?|er|age)\b|@[A-Z]+@", words))
        self.assertIn("ni à la main, ni à la foreuse", words)


if __name__ == "__main__":
    unittest.main()
