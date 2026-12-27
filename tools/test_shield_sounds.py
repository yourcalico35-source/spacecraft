#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/shield_sounds.py (sons du bouclier et du champ de force, en écoute). Les sons sont rendus une fois dans un dossier
temporaire, puis décodés comme le jeu les rend : formats, bords à zéro, niveaux, variantes distinctes, goût du joueur (grave, mat, rien
d'aigu ni de tenu), boucle sans couture, gestes et volumes du jeu, foule sous le plafond, page complète. Sautés sans ffmpeg/ffprobe.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_shield_sounds.py
"""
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
import block_sounds_install as install  # noqa: E402
import block_sounds_lot1b as lot1b  # noqa: E402
import block_sounds_lot2 as lot2  # noqa: E402
import block_sounds_plan as plan  # noqa: E402
import shield_sounds as shield  # noqa: E402
import thruster_sounds as ts  # noqa: E402

HAVE_FFMPEG = bool((os.environ.get("FFMPEG") or shutil.which("ffmpeg"))
                   and (os.environ.get("FFPROBE") or shutil.which("ffprobe")))


def held_note(x):
    """Raie la plus forte de 60 Hz à 3 kHz, en dB au-dessus de son voisinage (± un tiers d'octave)."""
    f, p = signal.welch(x, ts.SR, nperseg=8192, noverlap=6144)
    p = 10 * np.log10(p + 1e-20)
    return max(p[i] - np.median(p[(f > f[i] / 1.25) & (f < f[i] * 1.25)]) for i in np.flatnonzero((f > 60) & (f < 3000)))


class CatalogTest(unittest.TestCase):
    def test_two_styles_and_one_entry_per_sound(self):
        self.assertEqual(11, len(shield.SOUNDS))                   # ce que le mod fait entendre, rien de plus
        self.assertEqual(set(shield.SOUNDS), set(shield.ENTRIES))
        self.assertEqual(set(shield.SOUNDS), set(shield.VANILLA))
        self.assertEqual([i.sound for i in shield.ITEMS], list(dict.fromkeys(i.sound for i in shield.ITEMS)))
        self.assertEqual(set(shield.SOUNDS), {i.sound for i in shield.ITEMS})
        for name, s in shield.SOUNDS.items():
            self.assertEqual(len(shield.STYLES), len(s.builders), name)

    def test_entries_are_new_and_translated(self):
        events = [e.event for e in shield.ENTRIES.values()]
        self.assertEqual(len(events), len(set(events)))
        self.assertLessEqual(set(events), set(plan.BY_EVENT))
        for e in shield.ENTRIES.values():
            self.assertTrue(e.fr and e.en, e.event)
            self.assertAlmostEqual(1.0, e.pitch * e.j_pitch, delta=0.001)
            self.assertLessEqual(e.volume, e.now[0] * 1.2, e.event)      # la portée d'aujourd'hui, à peu près

    def test_nothing_goes_into_the_mod(self):
        self.assertIn(os.path.join("build", "sound_previews"), shield.DEFAULT_OUT)

    def test_pitched_plays_faster(self):
        x = np.sin(np.arange(4800) * 0.05)
        self.assertAlmostEqual(4800 / 1.5, len(shield.pitched(x, 1.5)), delta=2)
        self.assertIs(x, shield.pitched(x, 1.0))


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class RenderedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.mkdtemp(prefix="shield_sounds_test_")
        cls.folder = os.path.join(cls.temp, "sons")
        cls.audio = shield.render(cls.folder)
        cls.bank = shield.sound_bank(cls.folder, cls.audio, {})
        cls.played = shield.render_scenes(os.path.join(cls.folder, bs.SITUATION), cls.bank, shield.STYLES)
        cls.page = os.path.join(cls.temp, shield.PAGE)
        shield.write_page(cls.page, cls.folder, shield.STYLES)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.temp, ignore_errors=True)

    def every(self):
        for f, x in self.audio.items():
            yield f, x, os.path.join(self.folder, f + ".ogg")
        for f, x in self.played.items():
            yield bs.SITUATION + "/" + f, x, os.path.join(self.folder, bs.SITUATION, f + ".ogg")

    def takes(self, name):
        return [self.audio[f] for f in shield.files_of(name)]

    def test_format_and_peak(self):
        self.assertEqual(set(shield.FILES), set(self.audio))
        for name, x, path in self.every():
            info = ts.probe(path)
            self.assertEqual(("vorbis", 1, 48000), (info["codec"], info["channels"], info["sample_rate"]), name)
            self.assertLessEqual(float(ts.gain_to_db(np.max(np.abs(x)))), bs.PEAK_CEILING_DBFS, name)
        for name in shield.NAMES:
            self.assertEqual({bs.count(shield.SOUNDS[name[:-2]].seconds)}, {len(x) for x in self.takes(name)}, name)

    def test_the_mod_holds_what_the_player_heard(self):
        for sound in shield.SOUNDS:                                # la page d'écoute est tirée de ces mêmes fichiers
            chosen = install.CHOSEN[sound]
            self.assertEqual("%s_%s" % (sound, shield.PICKED), chosen.source)
            self.assertEqual(chosen.sha256, install.digest(self.folder, shield.files_of(chosen.source)), sound)

    def test_no_click_at_either_end(self):
        ms = bs.count(0.001)
        for name, x, _path in self.every():
            if name.startswith("shield_hum"):
                continue
            peak = np.max(np.abs(x))
            self.assertLess(abs(x[0]), 0.005 * peak, name)
            self.assertLess(np.max(np.abs(x[-ms:])), 0.004 * peak, name)

    def test_both_styles_are_equally_loud(self):
        for name in shield.NAMES:
            s = shield.SOUNDS[name[:-2]]
            hum = name.startswith("shield_hum")
            heard = [ts.loudness_lufs(x, circular=True) if hum else bs.momentary_lufs(x) for x in self.takes(name)]
            self.assertAlmostEqual(s.lufs, np.mean(heard), delta=0.4, msg=name)

    def test_variants_are_different(self):
        for name in shield.NAMES:
            group = self.takes(name)
            for i, a in enumerate(group):
                for b in group[i + 1:]:
                    gap, corr = bs.variant_distance(a, b)
                    self.assertGreater(gap, 1.0, name)
                    self.assertLess(corr, 0.90, name)

    def test_low_and_dull(self):
        for f, x in self.audio.items():
            share = bs.band_shares(x)
            self.assertLess(share["dur"], 0.03, (f, share))
            self.assertLess(share["air"], 0.005, (f, share))
            self.assertLess(lot1b.centroid(x), 330.0, f)
        for name, limit in (("shield_hit", 0.23), ("field_touch", 0.23), ("field_pass", 0.23), ("shield_full", 0.23)):
            for style in shield.STYLES:                            # résonance courte : ces sons reviennent souvent
                for x in self.takes("%s_%s" % (name, style)):
                    self.assertLess(bs.fall_time(x), limit, name)

    def test_nothing_rings(self):
        for f, x in self.audio.items():
            if len(x) >= bs.count(0.8):
                self.assertLess(held_note(x), 14.0, f)

    def test_still_heard_on_a_small_speaker(self):
        for f, x in self.audio.items():
            self.assertLess(lot2.small_speaker_loss(x), lot2.MAX_LOSS_DB + 0.6, f)

    def test_hum_is_one_quiet_continuous_sound(self):
        for name in ("shield_hum_a", "shield_hum_b"):
            x = self.audio[name]
            self.assertLess(held_note(x), 10.0, name)
            seam = ts.seam_stats(x)
            self.assertLess(seam["jump_percentile"], 99.0, name)
            self.assertLess(abs(seam["seam_rms_delta_db"]), 3.0, name)
            steps = [float(ts.gain_to_db(ts.rms(np.roll(x, -bs.count(t))[:bs.count(0.25)]))) for t in np.arange(0, shield.HUM_SECONDS, 0.25)]
            self.assertLess(max(steps) - min(steps), 7.0, name)
        entry = shield.ENTRIES["shield_hum"]
        self.assertLessEqual(shield.SOUNDS["shield_hum"].lufs + ts.gain_to_db(entry.volume), -33.0)

    def test_scenes_use_the_gestures_of_the_game(self):
        hits = [t for t, s in shield.scene("shield_hit", "a", self.bank).bits if s == "shield_hit"]
        self.assertGreaterEqual(min(np.diff(hits)), 0.2 - 0.021)
        for name in shield.SCENES:
            a, b = (shield.scene(name, style, self.bank).bits for style in shield.STYLES)
            self.assertEqual(a, b, name)                           # mêmes gestes pour les deux styles
            if name in shield.SOUNDS:
                self.assertIn(name, [s for _t, s in a])
        broken = [s for _t, s in shield.scene("shield_break", "a", self.bank).bits]
        self.assertEqual(["shield_break", "shield_down"], broken[-2:])

    def test_a_crowd_stays_under_control(self):
        for style in shield.STYLES:
            crowd = shield.scene("crowd_hits", style, self.bank)
            together = max(sum(t <= at < t + len(x) / ts.SR for t, x, _g in crowd.parts) for at in np.arange(0, 2.0, 0.01))
            self.assertLessEqual(together, 24)                     # Minecraft a environ 247 canaux
            one = max(np.max(np.abs(x)) * g for _t, x, g in crowd.parts)
            out = np.zeros(bs.count(3.0))
            for t, x, g in crowd.parts:
                bs.add_at(out, x, t, g)
            self.assertLess(ts.gain_to_db(np.max(np.abs(out)) / one), 9.0, style)

    def test_page_is_complete_and_standalone(self):
        with open(self.page, encoding="utf-8") as fh:
            text = fh.read()
        self.assertFalse(re.search(r"@[A-Z]+@", text))
        self.assertFalse(re.search(r"(src|href)\s*=\s*[\"']https?:", text))
        asked = set(re.findall(r'data-clip="([^"]+)"', text))
        clips = set(json.loads(re.search(r'\{"[a-z_/]+[^\n]*?"\}', text).group(0)))
        self.assertEqual(asked, clips)
        self.assertLessEqual(set(shield.FILES), clips)
        self.assertEqual(3 * len(shield.SOUNDS) - len(shield.SOUNDS), text.count('type="radio"'))


if __name__ == "__main__":
    unittest.main()
