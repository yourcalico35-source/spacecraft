#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/block_sounds_lot2.py (sons restants, portes de hangar, gatling lointaine) et de tools/block_sounds_plan.py (plan
d'installation). Les sons sont rendus une fois dans un dossier temporaire, puis décodés comme le jeu les rend.

Catalogue et plan complets, en accord avec la documentation ; formats, bords à zéro, niveaux, mêmes octets à chaque lancement ;
variantes distinctes ; goût du joueur (grave, mat, rien d'aigu ni de tenu) ; armure plus basse que le métal, vitre plus haute mais
aussi courte ; outils et rideau sans trou ; gestes et volumes du jeu ; page autonome et complète. Sautés sans ffmpeg/ffprobe.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds_lot2.py
"""
import base64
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
import block_sounds_lot2 as lot  # noqa: E402
import block_sounds_plan as plan  # noqa: E402
import shield_sounds as shield  # noqa: E402
import thruster_sounds as ts  # noqa: E402

HAVE_FFMPEG = bool((os.environ.get("FFMPEG") or shutil.which("ffmpeg"))
                   and (os.environ.get("FFPROBE") or shutil.which("ffprobe")))
DOC = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "docs", "BLOCK_SOUNDS_DESIGN.md")
GESTURES = ("place", "break", "step", "hit", "fall")
SOFT = ("heavy_", "window_", "metal_fall", "weld_done", "bullet_impact", "shutter", "gatling_far", "collision", "gear_break", "hangar")


def level(x, a, b):
    """Niveau efficace (dB) entre a et b secondes."""
    return float(ts.gain_to_db(ts.rms(x[bs.count(a):bs.count(b)]) + 1e-9))


def held_note(x):
    """Raie la plus forte de 60 Hz à 3 kHz, en dB au-dessus de son voisinage (± un tiers d'octave)."""
    f, p = signal.welch(x, ts.SR, nperseg=8192, noverlap=6144)
    p = 10 * np.log10(p + 1e-20)
    return max(p[i] - np.median(p[(f > f[i] / 1.25) & (f < f[i] * 1.25)]) for i in np.flatnonzero((f > 60) & (f < 3000)))


class PlanTest(unittest.TestCase):
    def test_every_sound_asked_for_exists(self):
        asked = {"metal_fall", "vent_toggle", "drill_contact", "weld_done", "bullet_impact", "reactor_fizzle", "connector_eject",
                 "gear_break", "decompression", "bottle_fill", "hangar_open", "hangar_close", "shutter", "gatling_far"}
        for material in ("heavy", "window"):
            asked |= {"%s_%s" % (material, g) for g in GESTURES}
        names = {re.sub(r"_[ab]$", "", n) for n in lot.SOUNDS} | {"reactor_blast"}
        self.assertLessEqual(asked | {"explosion", "reactor_blast"}, names)
        self.assertLessEqual(len(lot.STYLED), 5)                   # deux styles pour cinq sons au plus

    def test_every_sound_is_in_the_plan_once(self):
        self.assertEqual(len(plan.PLAN), len(plan.BY_EVENT))
        planned = {f for e in plan.PLAN if e.sound not in shield.SOUNDS for style in ("a", "b") for f in lot.files_for(e.sound, style)}
        self.assertLessEqual(set(lot.FILES), planned)
        for name in lot.KEPT_LOT1:
            self.assertLessEqual(set(bs.files_of(name)), planned, name)
        for name in lot.KEPT_LOT1B:
            self.assertLessEqual(set(lot1b.files_of(name)), planned, name)
        refused = {"metal_break", "metal_hit", "gatling_shot", "dismantle_a", "dismantle_c", "hit_b", "hit_c", "gatling_b", "gatling_c"}
        self.assertFalse(refused & {e.sound for e in plan.PLAN})

    def test_pitch_is_compensated_and_volume_audible(self):
        for e in plan.PLAN:
            self.assertAlmostEqual(1.0, e.pitch * e.j_pitch, delta=0.001, msg=e.event)      # on entend ce qui a été validé
            self.assertTrue(0.0 < plan.loudness(e.event) <= 1.0, e.event)
            self.assertEqual(e.event != "ui.click", bool(e.fr and e.en), e.event)          # le clic d'écran, sans sous-titre

    def test_one_sound_type_per_material(self):
        for material in ("metal", "heavy_armor", "armored_glass"):
            events = [e for e in plan.PLAN if e.event.startswith("block.%s." % material)]
            self.assertEqual(list(GESTURES), [e.event.rsplit(".", 1)[1] for e in events])
            self.assertEqual(1, len({e.site for e in events}))

    def test_range_follows_the_game(self):
        self.assertEqual(16.0, plan.reach("tool.hand_grinder"))
        self.assertAlmostEqual(19.2, plan.reach("weapon.gatling"))
        self.assertEqual(64.0, plan.reach("explosion.blast"))
        self.assertEqual(0.0, plan.heard("weapon.gatling", 20.0))
        self.assertGreater(plan.heard("weapon.gatling_far", 90.0), 0.2)

    def test_documentation_holds_the_plan(self):
        with open(DOC, encoding="utf-8") as fh:
            text = fh.read()
        missing = [row for row in plan.markdown().split("\n") if row not in text]
        self.assertEqual([], missing)                              # recopier la sortie de tools/block_sounds_plan.py

    def test_nothing_goes_into_the_mod(self):
        self.assertIn(os.path.join("build", "sound_previews"), lot.DEFAULT_OUT)


class SceneTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.scenes = lot.scenes()

    def times(self, scene, prefix):
        return np.array([t for t, f, _g in self.scenes[scene].events if f.startswith(prefix)])

    def test_dismantling_takes_the_time_of_the_hand_grinder(self):
        for scene, seconds, block in (("heavy_break_a", 3.0, "heavy_break"), ("heavy_break_b", 3.0, "heavy_break"),
                                      ("window_break", 1.5, "window_break")):
            gone = self.times(scene, block)
            self.assertAlmostEqual(seconds, gone[0], places=6)
            grinder = self.times(scene, "ship_grinder")
            self.assertEqual(round(seconds / 0.2), int(np.sum(grinder < gone[0])), scene)
        self.assertEqual({"metal": 1.0, "heavy": 3.0, "window": 1.5}, lot.GRIND_SECONDS)

    def test_hand_tools_are_played_at_their_real_volume(self):
        for scene, sound, volume in (("heavy_break_a", "ship_grinder", 0.3), ("weld_done", "ship_welder", 0.3)):
            gains = {g for _t, f, g in self.scenes[scene].events if f.startswith(sound)}
            self.assertEqual({volume * (1 - 2.0 / 16.0)}, gains, scene)

    def test_rhythms(self):
        for scene in ("heavy_place_a", "window_place"):
            np.testing.assert_allclose(np.diff(self.times(scene, scene))[:4], 0.2, atol=1e-6)
        np.testing.assert_allclose(np.diff(self.times("heavy_hit", "heavy_hit")), 0.2, atol=0.021)
        np.testing.assert_allclose(np.diff(self.times("connector_eject", "connector_eject")), 0.5, atol=0.021)

    def test_never_the_same_take_twice_in_a_row(self):
        for name, scene in self.scenes.items():
            last = {}
            for _t, f, _g in sorted(scene.events):
                sound = re.sub(r"_\d+$", "", f)
                if sound != f:
                    self.assertNotEqual(last.get(sound), f, (name, f))
                last[sound] = f

    def test_mixed_scenes_play_old_and_new_sounds(self):
        old = {f for n in lot.KEPT_LOT1 for f in bs.files_of(n)} | {f for n in lot.KEPT_LOT1B for f in lot1b.files_of(n)}
        for name in ("mix_wall", "mix_build", "mix_fight"):
            used = {f for _t, f, _g in self.scenes[name].events}
            self.assertGreaterEqual(len(used & old), 3, name)
            self.assertGreaterEqual(len(used - old), 3, name)


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class RenderedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.mkdtemp(prefix="block_sounds_lot2_test_")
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
        for name, s in lot.SOUNDS.items():
            if name != "shutter":
                self.assertEqual({bs.count(s.seconds)}, {len(x) for x in self.takes(name)}, name)

    def test_no_click_at_either_end(self):
        ms = bs.count(0.001)
        for name, x, _path in self.every():
            if name == "shutter_loop":
                continue
            peak = np.max(np.abs(x))
            self.assertLess(abs(x[0]), 0.005 * peak, name)
            self.assertLess(np.max(np.abs(x[-ms:])), 0.004 * peak, name)

    def test_loudness(self):
        for name, s in lot.SOUNDS.items():
            if name not in ("shutter", "drill_contact"):
                self.assertAlmostEqual(s.lufs, np.mean([bs.momentary_lufs(x) for x in self.takes(name)]), delta=0.4, msg=name)

    def test_variants_are_different(self):
        for name in lot.SOUNDS:
            group = self.takes(name) if name != "shutter" else []
            for i, a in enumerate(group):
                for b in group[i + 1:]:
                    gap, corr = bs.variant_distance(a, b)
                    self.assertGreater(gap, 1.0, name)
                    self.assertLess(corr, 0.90, name)

    def test_nothing_harsh(self):
        for f, x in self.audio.items():
            share = bs.band_shares(x)
            self.assertLess(share["dur"], 0.16, (f, share))
            self.assertLess(share["air"], 0.03, (f, share))
            if f.startswith(SOFT):
                self.assertLess(share["dur"], 0.03, (f, share))

    def test_dull_like_the_chosen_styles(self):
        for name in ("heavy_place_a", "heavy_break_a", "heavy_step", "heavy_hit", "window_place", "window_break", "window_step", "window_hit"):
            for x in self.takes(name):
                self.assertLess(bs.fall_time(x), 0.23, name)       # résonance courte

    def test_still_heard_on_a_small_speaker(self):
        for name in lot.SOUNDS:
            if name not in ("shutter", "gatling_far", "drill_contact"):
                for x in self.takes(name):
                    self.assertLess(lot.small_speaker_loss(x), lot.MAX_LOSS_DB + 0.6, name)

    def test_materials_are_told_apart(self):
        kept = {**bs.synthesize(("metal_place", "metal_step")), **lot1b.synthesize(("hit_a", "dismantle_b"))}

        def center(sounds):
            return float(np.mean([lot1b.centroid(x) for x in sounds]))
        metal = {"place": [kept[f] for f in bs.files_of("metal_place")], "step": [kept[f] for f in bs.files_of("metal_step")]}
        for gesture, sounds in metal.items():                      # l'armure est bien plus basse que le métal courant
            heavy = "heavy_place_a" if gesture == "place" else "heavy_step"
            self.assertLess(center(self.takes(heavy)), 0.65 * center(sounds), gesture)
        for gesture in ("place", "break", "step", "fall"):         # la vitre est plus haute que l'armure
            heavy = "heavy_%s%s" % (gesture, "_a" if gesture in ("place", "break") else "")
            self.assertGreater(center(self.takes("window_" + gesture)), 1.15 * center(self.takes(heavy)), gesture)

    def test_doors_have_no_held_note(self):
        for f, a, b in (("hangar_open", 0.15, 1.1), ("hangar_close", 0.1, 1.1), ("shutter_loop", 0.0, 1.6)):
            self.assertLess(held_note(self.audio[f][bs.count(a):bs.count(b)]), 14.0, f)

    def test_hangar_door_follows_the_panel(self):
        x = self.audio["hangar_close"]
        slam = bs.count(0.25)
        self.assertAlmostEqual(lot.HANGAR_SECONDS, (np.argmax(np.abs(x[bs.count(1.1):bs.count(1.1) + slam])) / ts.SR) + 1.1, delta=0.06)
        self.assertLess(level(self.audio["hangar_open"], 1.55, 1.75), level(self.audio["hangar_open"], 0.3, 1.0) - 18.0)

    def test_drill_has_no_gap(self):
        x = self.scenes["drill_contact"]
        for a, b in ((0.3, 2.2), (3.7, 5.6)):                      # à main, puis de vaisseau
            steps = [level(x, t, t + 0.05) for t in np.arange(a, b, 0.05)]
            self.assertLess(np.median(steps) - min(steps), 6.0)

    def test_shutter_is_one_continuous_sound(self):
        seam = ts.seam_stats(self.audio["shutter_loop"])
        self.assertLess(seam["jump_percentile"], 99.0)
        self.assertLess(abs(seam["seam_rms_delta_db"]), 3.0)
        self.assertEqual(bs.count(lot.SHUTTER_LOOP), len(self.audio["shutter_loop"]))
        x = lot.stitched(self.audio, "shutter_", lot.SHUTTER_START, 4.0)
        steady = level(x, 1.0, 3.8)
        for at in (lot.SHUTTER_START, lot.SHUTTER_START + lot.SHUTTER_LOOP, 4.0):
            self.assertLess(abs(level(x, at - 0.02, at + 0.08) - steady), 5.0, at)

    def test_explosions_strike_first(self):
        b, a = signal.butter(2, 150, "high", fs=ts.SR)
        for name, drop in (("explosion_a", 8.0), ("explosion_b", 2.0)):
            for x in self.takes(name):
                y = signal.lfilter(b, a, x)
                self.assertGreater(level(y, 0.0, 0.05) - level(y, 0.2, 0.3), drop, name)
        self.assertGreater(min(bs.fall_time(x) for x in self.takes("explosion_b")), 1.3 * max(bs.fall_time(x) for x in self.takes("explosion_a")))
        self.assertGreater(min(bs.fall_time(self.audio["reactor_" + s]) for s in "ab"), 2.0)

    def test_far_gatling_is_dull_and_soft(self):
        near, far = self.scenes["gatling_near"], self.scenes["gatling_far"]
        self.assertLess(lot1b.centroid(far), 0.5 * lot1b.centroid(near))
        self.assertLess(bs.momentary_lufs(far), bs.momentary_lufs(near) - 6.0)

    def test_order_of_loudness_in_the_game(self):
        loud = {k: bs.momentary_lufs(x) for k, x in self.scenes.items()}
        self.assertLess(loud["heavy_step"], loud["heavy_place_a"] - 10.0)
        self.assertLess(loud["heavy_hit"], loud["heavy_break_a"] - 6.0)
        self.assertGreater(loud["explosion_b"], max(loud["heavy_place_a"], loud["gear_break"]))
        self.assertLess(max(loud["paint"], loud["ui_click"], loud["connector_eject"]), -30.0)

    def test_kept_sounds_never_change(self):
        """Les sons du lot que le joueur a gardés, style choisi compris : ceux du mod, à l'octet près."""
        kept = {s: c for s, c in install.CHOSEN.items() if c.lot is lot}
        self.assertGreater(len(kept), 25)
        for sound, c in kept.items():
            self.assertEqual(c.sha256, install.digest(self.folder, install.source_files(sound)), sound)

    def test_same_bytes_again(self):
        again = os.path.join(self.temp, "encore")
        lot.render(again, ("heavy_hit", "explosion_a", "drill_contact", "shutter", "gatling_far", "bottle_fill"))
        for f in os.listdir(again):
            with open(os.path.join(again, f), "rb") as a, open(os.path.join(self.folder, f), "rb") as b:
                self.assertEqual(a.read(), b.read(), f)

    def test_page_is_self_contained_and_complete(self):
        with open(self.page, encoding="utf-8") as fh:
            text = fh.read()
        self.assertLess(os.path.getsize(self.page), 8_000_000)
        self.assertIsNone(re.search(r"https?://|\bsrc=|\bhref=|@import|url\(", text))
        clips = json.loads(re.search(r"const CLIPS = (\{.*?\});", text).group(1))
        self.assertEqual({name for name, _x, _path in self.every()}, set(clips))
        self.assertEqual(set(clips), set(re.findall(r'data-clip="([^"]+)"', text)))
        for name, _x, path in self.every():
            with open(path, "rb") as fh:
                self.assertEqual(fh.read(), base64.b64decode(clips[name]), name)
        words = re.sub(r"const CLIPS = .*", "", text)
        self.assertIsNone(re.search(r"@[A-Z]+@", words))
        self.assertIn("Rien n&#x27;est encore installé" if "&#x27;" in words else "Rien n'est encore installé", words)


if __name__ == "__main__":
    unittest.main()
