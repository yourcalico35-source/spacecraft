#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de l'installation des sons de blocs (tools/block_sounds_install.py) : ce que le mod embarque est ce que le joueur a validé, à
l'octet près, et la table Java (SESound), sounds.json et les sous-titres générés disent la même chose que tools/block_sounds_plan.py.
Aucun rendu : quelques secondes. Le rendu des sons retenus est comparé aux mêmes empreintes par les tests de chaque lot.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds_install.py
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

import block_sounds as bs  # noqa: E402
import block_sounds_install as install  # noqa: E402
import block_sounds_lot1b as lot1b  # noqa: E402
import block_sounds_lot2 as lot2  # noqa: E402
import block_sounds_plan as plan  # noqa: E402
import shield_sounds as shield  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GENERATED = os.path.join(ROOT, "src", "main", "generated", "assets", "spacecraft")
TABLE = os.path.join(ROOT, "src", "main", "java", "com", "spacecraft", "registry", "SESound.java")
# METAL_PLACE("block.metal.place", "metal_place", 4, 1.0F, 0.8F, 0.6F, 1.25F)
ENTRY = re.compile(r'^\t([A-Z_]+)\("([a-z_.]+)", "([a-z_]+)", (\d+), ([0-9.F, ]+)\)[,;]$', re.M)


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


class InstallTest(unittest.TestCase):
    def test_every_planned_sound_is_chosen_once(self):
        self.assertEqual({e.sound for e in plan.PLAN}, set(install.CHOSEN))
        names = [f for s in install.CHOSEN for f in install.installed_files(s)]
        self.assertEqual(len(names), len(set(names)))

    def test_the_styles_are_the_ones_the_player_picked(self):
        picked = {"dismantle_b": "dismantle_b", "hit_a": "hit_a", "gatling_a": "gatling_a", "heavy_place": "heavy_place_b",
                  "heavy_break": "heavy_break_b", "explosion": "explosion_a", "reactor_blast": "reactor_a",
                  **{sound: "%s_%s" % (sound, shield.PICKED) for sound in shield.SOUNDS}}
        for sound, source in picked.items():
            self.assertEqual(source, install.CHOSEN[sound].source, sound)
        for sound, c in install.CHOSEN.items():
            if sound not in picked:
                self.assertEqual(sound, c.source)

    def test_the_mod_holds_the_validated_files(self):
        expected = {f + ".ogg" for s in install.CHOSEN for f in install.installed_files(s)}
        self.assertEqual(expected, set(os.listdir(install.OUT)))
        for sound, c in install.CHOSEN.items():
            self.assertEqual(c.sha256, install.digest(install.OUT, install.installed_files(sound)), sound)

    def test_a_changed_sound_is_never_installed(self):
        sound = "door_open"
        with tempfile.TemporaryDirectory() as folder:
            sources, out = os.path.join(folder, "sources"), os.path.join(folder, "mod")
            os.makedirs(sources)
            for s in install.CHOSEN:
                for src, dst in zip(install.source_files(s), install.installed_files(s)):
                    shutil.copyfile(os.path.join(install.OUT, dst + ".ogg"), os.path.join(sources, src + ".ogg"))
            folders = {lot: sources for lot in install.LOTS}
            self.assertEqual(set(os.listdir(install.OUT)), set(install.install(folders, out)))
            shutil.rmtree(out)
            with open(os.path.join(sources, install.source_files(sound)[0] + ".ogg"), "ab") as fh:
                fh.write(b"\0")
            with self.assertRaises(SystemExit) as refused:
                install.install(folders, out)
            self.assertIn(sound, str(refused.exception))
            self.assertFalse(os.path.exists(out))


class GameTest(unittest.TestCase):
    """La table Java et ce que `runDatagen` en a tiré."""

    def test_the_java_table_is_the_plan(self):
        rows = {}
        for _name, path, file, variants, numbers in ENTRY.findall(read(TABLE)):
            values = [float(n.strip().rstrip("F")) for n in numbers.split(",")]
            volume, pitch, j_volume, j_pitch = values if len(values) == 4 else values + [1.0, 1.0, 1.0]
            rows[path] = (file, int(variants), volume, pitch, j_volume, j_pitch)
        self.assertEqual(set(plan.BY_EVENT), set(rows))
        for e in plan.PLAN:
            c = install.CHOSEN[e.sound]
            file, variants, *values = rows[e.event]
            self.assertEqual((c.name, len(install.installed_files(e.sound))), (file, variants), e.event)
            for a, b in zip((e.volume, e.pitch, e.j_volume, e.j_pitch), values):
                self.assertAlmostEqual(a, b, delta=1e-4, msg=e.event)

    def test_sounds_json_is_the_plan(self):
        sounds = json.loads(read(os.path.join(GENERATED, "sounds.json")))
        for e in plan.PLAN:
            entry = sounds[e.event]
            self.assertEqual("subtitles.spacecraft." + e.event if e.fr else None, entry.get("subtitle"), e.event)
            files = [f if isinstance(f, dict) else {"name": f} for f in entry["sounds"]]
            self.assertEqual(["spacecraft:block/" + f for f in install.installed_files(e.sound)], [f["name"] for f in files], e.event)
            for f in files:
                self.assertAlmostEqual(e.j_volume, f.get("volume", 1.0), delta=1e-4, msg=e.event)
                self.assertAlmostEqual(e.j_pitch, f.get("pitch", 1.0), delta=1e-4, msg=e.event)
                self.assertEqual(plan.RANGES.get(e.event, plan.BLOCK_RANGE), f.get("attenuation_distance", 16), e.event)

    def test_subtitles_are_the_plan(self):
        for lang, texts in (("fr_fr", {e.event: e.fr for e in plan.PLAN}), ("en_us", {e.event: e.en for e in plan.PLAN})):
            generated = json.loads(read(os.path.join(GENERATED, "lang", lang + ".json")))
            for event, text in texts.items():
                self.assertEqual(text, generated.get("subtitles.spacecraft." + event), (lang, event))

    def test_breaches_were_lowered_after_the_page(self):
        self.assertEqual({"pressure.blowout"}, set(plan.ON_THE_PAGE))
        self.assertLess(plan.BY_EVENT["pressure.blowout"].volume, plan.ON_THE_PAGE["pressure.blowout"])


if __name__ == "__main__":
    unittest.main()
