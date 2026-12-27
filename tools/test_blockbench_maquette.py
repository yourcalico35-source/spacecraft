#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/blockbench_maquette.py (chaîne Blockbench des maquettes, GUIDE_STYLE §11) : import d'une maquette en modèle Java
(faces projetées sans uv, éléments mixtes coupés aux joints, états, transformation), post-traitement de l'export Java de Blockbench
(UV auto relative -> « proj », rotations d'Euler, rotations nulles, crédit, cohérence avec le .bbmodel) et aller-retour complet
contre un « Blockbench » simulé qui reproduit ce que fait le vrai codec (uv toujours écrites, Euler au-delà de 45° ou sur
plusieurs axes, crédit).

Usage : python -I tools/test_blockbench_maquette.py
"""
import contextlib
import copy
import io
import json
import os
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import blockbench_maquette as bm  # noqa: E402

PROJ = {"uv": "proj"}


def faces(texture, dirs=bm.DIRS, **over):
    out = {d: dict(PROJ, texture=texture) for d in dirs}
    out.update(over)
    return out


def maquette(elements, size=(1, 1, 2), **root):
    m = {"__comment": "Bloc de test.", "block": "bloc", "size": list(size), "particle": "shell", "elements": elements}
    m.update(root)
    return m


def blockbench_auto_uv(frm, to, d):
    """UV auto relative de Blockbench (cube.js, autouv 2) : la projection, décalée puis bornée à 16 si elle sort de la texture."""
    uv = {"north": [16 - to[0], 16 - to[1], 16 - frm[0], 16 - frm[1]], "south": [frm[0], 16 - to[1], to[0], 16 - frm[1]],
          "west": [frm[2], 16 - to[1], to[2], 16 - frm[1]], "east": [16 - to[2], 16 - to[1], 16 - frm[2], 16 - frm[1]],
          "up": [frm[0], frm[2], to[0], to[2]], "down": [frm[0], 16 - to[2], to[0], 16 - frm[2]]}[d]
    for i in (0, 1):
        lo, hi = min(uv[i], uv[i + 2]), max(uv[i], uv[i + 2])
        if hi > 16:
            uv[i], uv[i + 2] = uv[i] - (hi - 16), uv[i + 2] - (hi - 16)
        lo = min(uv[i], uv[i + 2])
        if lo < 0:
            uv[i], uv[i + 2] = uv[i] - lo, uv[i + 2] - lo
        uv[i + 2] = min(uv[i + 2], 16)
    return uv


def fake_blockbench(java):
    """(export Java, projet .bbmodel) que rendrait Blockbench après avoir ouvert {@code java} puis l'avoir réexporté."""
    elements, cubes, outliner = [], [], []
    for index, el in enumerate(java["elements"]):
        auto = any("uv" not in f for f in el["faces"].values())
        out = {"name": el["name"], "from": list(el["from"]), "to": list(el["to"])}
        for key in ("shade", "light_emission"):
            if key in el:
                out[key] = el[key]
        rot = el.get("rotation")
        if rot:
            if "axis" not in rot:                               # forme d'Euler (plusieurs axes) : réécrite telle quelle
                out["rotation"] = {"x": rot.get("x", 0), "y": rot.get("y", 0), "z": rot.get("z", 0), "origin": rot["origin"]}
            elif abs(rot["angle"]) > 45:
                out["rotation"] = {"x": 0, "y": 0, "z": 0, "origin": rot["origin"]}
                out["rotation"][rot["axis"]] = rot["angle"]
            else:
                out["rotation"] = {"angle": rot["angle"], "axis": rot["axis"], "origin": rot["origin"]}
        jfaces, bfaces = {}, {}
        for d in bm.DIRS:
            f = el["faces"].get(d)
            if f is None:
                bfaces[d] = {"uv": [0, 0, 0, 0], "texture": None}
                continue
            uv = blockbench_auto_uv(el["from"], el["to"], d) if auto else list(f["uv"])
            jf = {"uv": uv, "texture": f["texture"]}
            for key in ("rotation", "tintindex"):
                if key in f:
                    jf[key] = f[key]
            jfaces[d] = jf
            bfaces[d] = {"uv": uv, "texture": 0}
        out["faces"] = jfaces
        elements.append(out)
        uuid = "cube-%d" % index
        cubes.append({"name": el["name"], "from": list(el["from"]), "to": list(el["to"]), "autouv": 2 if auto else 0,
                      "faces": bfaces, "type": "cube", "uuid": uuid})
        outliner.append(uuid)
    export = {"format_version": "1.21.11", "credit": java.get("__comment") or bm.DEFAULT_CREDIT,
              "textures": dict(java["textures"]), "elements": elements}
    for key in bm.ROOT_KEYS + ("blockbench",):
        if key in java and not (key == "ambientocclusion" and java[key] is not False):   # case cochée : rien d'écrit
            export[key] = copy.deepcopy(java[key])
    # Projet : un groupe autour des deux premiers cubes (l'ordre de l'export suit l'arbre, pas la liste des éléments).
    if len(outliner) >= 2:
        outliner = [{"name": "groupe", "uuid": "g", "children": outliner[:2]}] + outliner[2:]
    project = {"meta": {"model_format": "java_block"}, "elements": list(reversed(cubes)), "outliner": outliner}
    return export, project


class ToJavaTest(unittest.TestCase):
    def test_all_proj_element_has_no_uv(self):
        java = bm.to_java(maquette([{"name": "corps", "from": [1, 1, 2], "to": [15, 15, 30], "faces": faces("#shell")}]))
        self.assertTrue(all("uv" not in f for f in java["elements"][0]["faces"].values()))
        self.assertEqual(java["textures"], {"shell": "spacecraft:block/bloc_shell"})
        self.assertEqual((java["block"], java["size"], java["particle"]), ("bloc", [1, 1, 2], "shell"))

    def test_common_slots_map_to_machine_textures(self):
        java = bm.to_java(maquette([{"name": "p", "from": [0, 0, 0], "to": [16, 2, 16], "faces": faces("#panel", up={"texture": "#frame", "uv": [0, 0, 2, 16]})}]))
        self.assertEqual(java["textures"], {"panel": "spacecraft:block/machine_panel", "frame": "spacecraft:block/machine_frame"})

    def test_se_materials_map_to_se_textures(self):
        java = bm.to_java(maquette([{"name": "p", "from": [0, 0, 0], "to": [16, 2, 16], "faces": faces("#se_plate", up={"texture": "#se_hazard", "uv": [0, 0, 2, 16]})}]))
        self.assertEqual(java["textures"], {"se_plate": "spacecraft:block/se_plate", "se_hazard": "spacecraft:block/se_hazard"})

    def test_mixed_element_in_one_case_gets_local_projection(self):
        el = {"name": "voyant", "from": [10, 15, 17], "to": [12, 16, 19], "faces": faces("#dark", up={"texture": "#detail", "uv": [0, 0, 2, 2]})}
        java = bm.to_java(maquette([el]))
        f = java["elements"][0]["faces"]
        self.assertEqual(f["up"]["uv"], [0, 0, 2, 2])
        self.assertEqual(f["north"]["uv"], [4, 0, 6, 1])        # projection dans la case (0, 0, 1)
        self.assertEqual(f["east"]["uv"], [13, 0, 15, 1])

    def test_mixed_element_across_joint_is_cut(self):
        el = {"name": "maille", "from": [5, 15, 12], "to": [11, 15.5, 18], "faces": faces("#dark", dirs=("north", "south", "east", "west"),
                                                                                       up={"texture": "#detail", "uv": [0, 0, 6, 6]})}
        java = bm.to_java(maquette([el]))
        names = [e["name"] for e in java["elements"]]
        self.assertEqual(names, ["maille, morceau 000", "maille, morceau 001"])
        front, back = java["elements"]
        self.assertNotIn("south", front["faces"])               # face de coupe
        self.assertNotIn("north", back["faces"])
        self.assertEqual(front["faces"]["up"]["uv"], [0, 0, 6, 4])
        self.assertEqual(back["faces"]["up"]["uv"], [0, 4, 6, 6])

    def test_when_goes_into_name(self):
        java = bm.to_java(maquette([{"name": "segment", "when": [2, 3], "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}],
                                   state={"property": "charge", "values": [0, 1, 2, 3]}))
        self.assertEqual(java["elements"][0]["name"], "segment {when=2,3}")
        self.assertEqual(java["state"]["property"], "charge")

    def test_unknown_face_key_is_refused(self):
        with self.assertRaises(ValueError):
            bm.to_java(maquette([{"name": "x", "from": [0, 0, 0], "to": [2, 2, 2],
                                  "faces": {"up": {"texture": "#shell", "uv": [0, 0, 2, 2], "item_uv": [0, 0, 4, 4]}}}]))

    def test_transform_divides_coordinates(self):
        el = {"name": "pale", "from": [32, 16, 4], "to": [36, 24, 6], "rotation": {"origin": [32, 16, 5], "axis": "z", "angle": 30},
              "faces": faces("#shell")}
        java = bm.to_java(maquette([el], size=(4, 3, 4)), scale=2.0, offset=(32, 0, 32))
        e = java["elements"][0]
        self.assertEqual((e["from"], e["to"], e["rotation"]["origin"]), ([0, 8, -14], [2, 12, -13], [0, 8, -13.5]))
        self.assertEqual(java["blockbench"], {"scale": 2, "offset": [32, 0, 32]})

    def test_euler_rotation_passes_through(self):
        # Forme d'Euler recopiée telle quelle (angles inchangés par l'échelle), seule l'origine suit la transformation.
        el = {"name": "cloche", "from": [32, 16, 4], "to": [36, 24, 6], "rotation": {"origin": [32, 16, 5], "x": 10, "y": 0, "z": 30},
              "faces": faces("#shell")}
        java = bm.to_java(maquette([el], size=(4, 3, 4)), scale=2.0, offset=(32, 0, 32))
        self.assertEqual({"origin": [0, 8, -13.5], "x": 10, "y": 0, "z": 30}, java["elements"][0]["rotation"])


class FromJavaTest(unittest.TestCase):
    def roundtrip(self, m):
        export, project = fake_blockbench(bm.to_java(m))
        return bm.from_java(export, project)

    def test_relative_auto_uv_becomes_proj(self):
        back = self.roundtrip(maquette([{"name": "corps", "from": [1, 1, 2], "to": [15, 15, 30], "faces": faces("#shell")}]))
        self.assertTrue(all(f["uv"] == "proj" for f in back["elements"][0]["faces"].values()))
        self.assertEqual(back["__comment"], "Bloc de test.")

    def test_explicit_uv_stays_explicit(self):
        back = self.roundtrip(maquette([{"name": "prise", "from": [15, 5, 25], "to": [16, 9, 29],
                                         "faces": {"east": {"texture": "#detail", "uv": [6, 0, 10, 4]}}}]))
        self.assertEqual(back["elements"][0]["faces"]["east"]["uv"], [6, 0, 10, 4])

    def test_euler_rotation_back_to_axis_angle(self):
        el = {"name": "pale", "from": [7, 9, 2], "to": [9, 13, 3], "rotation": {"origin": [8, 8, 2.5], "axis": "z", "angle": 135},
              "faces": faces("#shell")}
        for f in el["faces"].values():
            f["tintindex"] = 9
        back = self.roundtrip(maquette([el]))
        e = back["elements"][0]
        self.assertEqual(e["rotation"], {"origin": [8, 8, 2.5], "axis": "z", "angle": 135})
        self.assertTrue(all(f.get("tintindex") == 9 for f in e["faces"].values()))

    def test_null_rotation_is_dropped(self):
        self.assertIsNone(bm._normalize_rotation({"angle": 0, "axis": "y", "origin": [8, 8, 8]}, "x"))
        self.assertIsNone(bm._normalize_rotation({"x": 0, "y": 0, "z": 0, "origin": [3, 3, 3]}, "x"))

    def test_multi_axis_rotation_kept_in_euler_form(self):
        # Segment de cloche incliné (x puis z) : forme d'Euler du jeu gardée, angles nettoyés (absent : 0), rescale gardé.
        self.assertEqual({"origin": [11, 12, 15], "x": 10, "y": 0, "z": 30},
                         bm._normalize_rotation({"x": 10.000000001, "y": 0, "z": 30, "origin": [11, 12, 15]}, "x"))
        self.assertEqual({"origin": [0, 0, 0], "x": 10, "y": 20, "z": 0, "rescale": True},
                         bm._normalize_rotation({"x": 10, "y": 20, "origin": [0, 0, 0], "rescale": True}, "x"))
        # Un seul axe qui tourne : ramené à axis/angle comme avant ; une rotation mono-axe reste telle quelle.
        self.assertEqual({"origin": [8, 8, 2.5], "axis": "z", "angle": 135},
                         bm._normalize_rotation({"x": 0, "y": 0, "z": 135, "origin": [8, 8, 2.5]}, "x"))
        self.assertEqual({"origin": [8, 4, 2], "axis": "x", "angle": -22.5},
                         bm._normalize_rotation({"angle": -22.5, "axis": "x", "origin": [8, 4, 2]}, "x"))
        with self.assertRaises(ValueError):
            bm._normalize_rotation({"angle": 22.5, "origin": [8, 8, 8]}, "x")

    def test_malformed_rotation_rejected_even_when_null(self):
        for rot in ({"axis": "y", "origin": [8, 8, 8]}, {"angle": 0, "origin": [8, 8, 8]}, {"origin": [8, 8, 8]},
                    {"x": 10, "z": 30}, {"angle": 0, "axis": "y"}):
            with self.assertRaises(ValueError, msg=repr(rot)):
                bm._normalize_rotation(rot, "x")

    def test_when_and_state_survive(self):
        m = maquette([{"name": "segment", "when": [2, 3], "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}],
                     state={"property": "charge", "values": [0, 1, 2, 3], "item": 3})
        back = self.roundtrip(m)
        self.assertEqual(back["elements"][0]["when"], [2, 3])
        self.assertEqual(back["elements"][0]["name"], "segment")
        self.assertEqual(back["state"], m["state"])

    def test_ambient_occlusion_off_survives(self):
        # Case « Ambient Occlusion » décochée dans le projet : le codec Java écrit « ambientocclusion »: false à la racine.
        m = maquette([{"name": "cloche", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}], ambientocclusion=False)
        self.assertIs(False, self.roundtrip(m)["ambientocclusion"])
        self.assertNotIn("ambientocclusion", self.roundtrip(maquette([m["elements"][0]])))
        self.assertNotIn("ambientocclusion", self.roundtrip(dict(m, ambientocclusion=True)))

    def test_emission_and_shade_survive(self):
        back = self.roundtrip(maquette([{"name": "fond", "from": [2.5, 2.5, 3], "to": [13.5, 13.5, 3.5], "light_emission": 9,
                                         "shade": False, "faces": faces("#glow", dirs=("north",))}]))
        e = back["elements"][0]
        self.assertEqual((e["light_emission"], e["shade"], list(e["faces"])), (9, False, ["north"]))

    def test_transform_applied_on_export(self):
        el = {"name": "pale", "from": [32, 16, 4], "to": [36, 24, 6], "rotation": {"origin": [32, 16, 5], "axis": "z", "angle": 30},
              "faces": faces("#shell")}
        java = bm.to_java(maquette([el], size=(4, 3, 4)), scale=2.0, offset=(32, 0, 32))
        export, project = fake_blockbench(java)
        e = bm.from_java(export, project)["elements"][0]
        self.assertEqual((e["from"], e["to"], e["rotation"]["origin"]), ([32, 16, 4], [36, 24, 6], [32, 16, 5]))

    def test_default_credit_dropped(self):
        java = bm.to_java(maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}], __comment=""))
        export, project = fake_blockbench(java)
        self.assertNotIn("__comment", bm.from_java(export, project))

    def test_project_mismatch_is_refused(self):
        java = bm.to_java(maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")},
                                    {"name": "d", "from": [4, 0, 0], "to": [6, 2, 2], "faces": faces("#shell")}]))
        export, project = fake_blockbench(java)
        moved = copy.deepcopy(project)
        for cube in moved["elements"]:
            if cube["name"] == "d":
                cube["to"][0] = 7
        with self.assertRaises(ValueError):
            bm.from_java(export, moved)
        fewer = copy.deepcopy(export)
        fewer["elements"].pop()
        with self.assertRaises(ValueError):
            bm.from_java(fewer, project)

    def test_skipped_cubes_follow_the_codec(self):
        java = bm.to_java(maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}]))
        export, project = fake_blockbench(java)
        project["elements"].append({"name": "caché", "from": [0, 0, 0], "to": [1, 1, 1], "export": False, "autouv": 0,
                                    "faces": {"up": {"uv": [0, 0, 1, 1], "texture": 0}}, "type": "cube", "uuid": "h"})
        project["elements"].append({"name": "vide", "from": [0, 0, 0], "to": [1, 1, 1], "autouv": 0,
                                    "faces": {"up": {"uv": [0, 0, 0, 0], "texture": None}}, "type": "cube", "uuid": "v"})
        project["outliner"] += ["h", "v"]
        self.assertEqual(len(bm.from_java(export, project)["elements"]), 1)

    def test_simple_auto_uv_is_proj(self):
        java = bm.to_java(maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}]))
        export, project = fake_blockbench(java)
        project["elements"][0]["autouv"] = 1
        self.assertTrue(all(f["uv"] == "proj" for f in bm.from_java(export, project)["elements"][0]["faces"].values()))

    def test_untextured_face_is_omitted(self):
        java = bm.to_java(maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}]))
        export, project = fake_blockbench(java)
        export["elements"][0]["faces"]["up"]["texture"] = "#missing"
        self.assertNotIn("up", bm.from_java(export, project)["elements"][0]["faces"])


class RoundTripTest(unittest.TestCase):
    def test_templates_identical_after_roundtrip(self):
        m = maquette([
            {"name": "corps", "from": [1, 1, 5], "to": [15, 15, 30], "faces": faces("#shell", dirs=("south", "east", "west", "up", "down"))},
            {"name": "maille", "from": [5, 15, 12], "to": [11, 15.5, 18],
             "faces": faces("#dark", dirs=("north", "south", "east", "west"), up={"texture": "#detail", "uv": [0, 0, 6, 6]})},
            {"name": "fond", "from": [2.5, 2.5, 3], "to": [13.5, 13.5, 5], "light_emission": 9, "shade": False,
             "faces": faces("#glow", dirs=("north",))},
            {"name": "pale", "from": [7, 9, 2], "to": [9, 13, 3], "rotation": {"origin": [8, 8, 2.5], "axis": "z", "angle": 75},
             "faces": {d: {"texture": "#shell", "uv": [2, 2, 4, 3], "tintindex": 9} for d in bm.DIRS}},
        ])
        export, project = fake_blockbench(bm.to_java(m))
        back = bm.from_java(export, project)
        diffs, split_diffs = bm.compare(m, back)
        self.assertEqual(split_diffs, [], diffs)

    def test_euler_element_survives_roundtrip(self):
        # Segment de cloche incliné (x puis z) : Blockbench le réexporte en forme d'Euler, la maquette la garde ; compare voit un
        # angle changé (élément et gabarit).
        segment = {"name": "segment", "from": [6, 6, 20], "to": [10, 8, 26],
                   "rotation": {"origin": [8, 7, 23], "x": 10, "y": 0, "z": 30}, "faces": faces("#shell")}
        pale = {"name": "pale", "from": [6, 6, 4], "to": [10, 8, 10], "rotation": {"origin": [8, 7, 7], "x": -12.5, "y": 22.5, "z": 0},
                "faces": {d: {"texture": "#shell", "uv": [2, 2, 6, 4]} for d in bm.DIRS}}
        m = maquette([segment, pale])
        export, project = fake_blockbench(bm.to_java(m))
        back = bm.from_java(export, project)
        self.assertEqual([segment["rotation"], pale["rotation"]], [e["rotation"] for e in back["elements"]])
        self.assertTrue(all(f["uv"] == "proj" for f in back["elements"][0]["faces"].values()))
        self.assertEqual(([], []), bm.compare(m, back))
        bent = copy.deepcopy(back)
        bent["elements"][0]["rotation"]["z"] = 31
        diffs, split_diffs = bm.compare(m, bent)
        self.assertTrue(any("rotation" in d for d in diffs), diffs)
        self.assertEqual(1, len(split_diffs), split_diffs)

    def test_text_format_is_stable(self):
        m = maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}])
        export, project = fake_blockbench(bm.to_java(m))
        text = bm.dumps_maquette(bm.from_java(export, project))
        self.assertIn('"from": [0, 0, 0]', text)
        self.assertIn('"north": {"texture": "#shell", "uv": "proj"}', text)

    def test_mobile_pieces_are_whole_models(self):
        source = maquette([
            {"name": "lacet, bras", "from": [20, 14, 20], "to": [24, 20, 24], "faces": faces("#se_dark")},
            {"name": "tangage, canon", "from": [22, 36, 1], "to": [26, 40, 20], "rotation": {"origin": [24, 38, 24], "axis": "x", "angle": 22.5},
             "faces": {"north": {"uv": [0, 0, 4, 4], "texture": "#barrel"}}}], size=(3, 3, 3), particle="se_plate")
        prefixes = {"yaw": "lacet", "pitch": "tangage"}
        pieces = bm.mobile_pieces(source, prefixes)
        # Uv projetées : coupées au joint comme par split, sans les faces de coupe.
        yaw = pieces["yaw"]["elements"]
        self.assertEqual([([4, -2, 4], [8, 0, 8]), ([4, 0, 4], [8, 4, 8])], [(el["from"], el["to"]) for el in yaw])
        self.assertEqual([5, 5], [len(el["faces"]) for el in yaw])
        self.assertEqual([8, 0, 12, 2], yaw[0]["faces"]["north"]["uv"])
        # Uv explicites : élément entier, dans le repère de la case centrale.
        barrel, = pieces["pitch"]["elements"]
        self.assertEqual(([6, 20, -15], [10, 24, 4], [8, 22, 8]), (barrel["from"], barrel["to"], barrel["rotation"]["origin"]))
        self.assertEqual({"particle": "#se_plate"}, pieces["pitch"]["textures"])
        with self.assertRaises(ValueError):
            bm.mobile_pieces(maquette([{"name": "socle", "from": [0, 0, 0], "to": [4, 4, 4], "faces": faces("#a")}], size=(3, 3, 3)), prefixes)
        with self.assertRaises(ValueError):
            bm.mobile_pieces(maquette(source["elements"]), prefixes)

    def test_successor_maquette_takes_the_sized_identifier(self):
        # --as : même maquette, à l'identifiant du successeur ; un identifiant d'une autre taille est refusé, rien n'est écrit.
        m = maquette([{"name": "c", "from": [0, 0, 0], "to": [2, 2, 2], "faces": faces("#shell")}])
        export, project = fake_blockbench(bm.to_java(m))
        name = "%s_%dx%dx%d" % ((m["block"],) + tuple(m["size"]))
        self.assertEqual(name, bm.successor_id(m))
        with tempfile.TemporaryDirectory() as folder:
            paths = {key: os.path.join(folder, key + ".json") for key in ("export", "project", "out", "refused")}
            for key, data in (("export", export), ("project", project)):
                with open(paths[key], "w", encoding="utf-8") as fh:
                    json.dump(data, fh)
            command = ["maquette", m["block"], "--export", paths["export"], "--bbmodel", paths["project"]]
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, bm.main(command + ["--as", name, "--out", paths["out"]]))
                self.assertEqual(2, bm.main(command + ["--as", m["block"] + "_9x9x9", "--out", paths["refused"]]))
            self.assertFalse(os.path.exists(paths["refused"]))
            with open(paths["out"], encoding="utf-8") as fh:
                written = json.load(fh)
        self.assertEqual(name, written.pop("block"))
        expected = bm.from_java(export, project)
        expected.pop("block")
        self.assertEqual(expected, written)


class ProjectTest(unittest.TestCase):
    """Projet .bbmodel et export écrits depuis une maquette, sans Blockbench."""
    ELEMENTS = [{"name": "caisson", "from": [2, 0, 1], "to": [9, 7, 30], "faces": faces("#se_plate")},
                {"name": "bras", "from": [3, 5, 4], "to": [10.5, 8, 9], "rotation": {"origin": [7, 7, 5], "axis": "z", "angle": 67.5},
                 "faces": faces("#shell", north={"uv": [1, 2, 8.5, 5], "texture": "#shell", "rotation": 90})},
                {"name": "lampe", "from": [3, 3, 3], "to": [4, 4, 4], "rotation": {"origin": [3, 3, 3], "axis": "x", "angle": 12},
                 "shade": False, "light_emission": 13, "when": [True],
                 "faces": {"up": {"uv": [0, 0, 1, 1], "texture": "#glow", "tintindex": 9}}}]

    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.png("se_plate", 1), self.png("bloc_shell", 2), self.png("bloc_glow", 3)

    def png(self, name, size):
        """En-tête d'un PNG : seules ses dimensions sont lues."""
        with open(os.path.join(self.folder.name, name + ".png"), "wb") as fh:
            fh.write(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR" + size.to_bytes(4, "big") * 2)

    def test_same_export_as_blockbench(self):
        m = maquette(self.ELEMENTS, ambientocclusion=False, state={"property": "active", "values": [False, True], "item": True})
        project, export = bm.to_project(m, textures=self.folder.name)
        expected, _ = fake_blockbench(bm.to_java(m))
        self.assertEqual(expected, export)
        self.assertEqual(9, project["elements"][2]["faces"]["up"]["tint"])
        self.assertEqual([0, 0, 67.5], project["elements"][1]["rotation"])
        self.assertIs(False, project["ambientocclusion"])
        diffs, templates = bm.compare(m, bm.from_java(export, project))
        self.assertEqual([], templates, diffs)

    def test_large_block_fits_the_workspace_without_losing_a_position(self):
        # 4 cases : échelle 2, l'espace de travail s'arrête à 32 px ; une cote de quatre décimales survit à l'aller-retour.
        cube = {"name": "c", "from": [0.0005, 1, 40.3333], "to": [6.2217, 5, 63.9999], "faces": faces("#shell", ("up",), up={"uv": [0, 0, 6, 8],
                                                                                                                             "texture": "#shell"})}
        m = maquette([cube], size=(1, 1, 4))
        project, export = bm.to_project(m, textures=self.folder.name)
        self.assertEqual({"scale": 2, "offset": [0, 0, 0]}, export["blockbench"])
        self.assertLessEqual(max(export["elements"][0]["to"]), 32)
        back = bm.from_java(export, project)["elements"][0]
        self.assertEqual((cube["from"], cube["to"]), (back["from"], back["to"]))
        self.assertEqual((1.0, (0.0, 0.0, 16.0)), bm.workspace(maquette([cube], size=(1, 2, 3))))

    def test_textures_are_embedded_and_reloaded(self):
        project, _ = bm.to_project(maquette(self.ELEMENTS), textures=self.folder.name)
        self.assertEqual([("se_plate.png", 1), ("bloc_shell.png", 2), ("bloc_glow.png", 3)], [(t["name"], t["width"]) for t in project["textures"]])
        self.assertEqual([], bm.reload_textures(project, self.folder.name))
        self.png("bloc_shell", 32)
        self.assertEqual(["bloc_shell.png"], bm.reload_textures(project, self.folder.name))
        self.assertEqual(32, project["textures"][1]["width"])


if __name__ == "__main__":
    unittest.main()
