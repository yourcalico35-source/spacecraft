#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Installe dans le mod les sons de blocs validés par le joueur (docs/BLOCK_SOUNDS_DESIGN.md) : rend chaque son retenu avec son générateur
(lots 1, 1 bis et 2, bouclier et champ de force) et le copie dans src/main/resources/assets/spacecraft/sounds/block/, sous son nom du jeu.

Les sons sont figés à l'octet près : CHOSEN porte l'empreinte de chacun, et l'installation refuse d'écrire un fichier différent. Les
événements, volumes, hauteurs et sous-titres sont dans block_sounds_plan.py, et côté Java dans SESound.

Usage : python -I -X utf8 -B tools/block_sounds_install.py [--from-previews]     (--from-previews : copie les fichiers déjà rendus dans
build/sound_previews/ au lieu de les synthétiser, environ 4 minutes)
"""
import argparse
import hashlib
import os
import shutil
import sys
import tempfile
from collections import namedtuple

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import block_sounds as bs  # noqa: E402
import block_sounds_lot1b as lot1b  # noqa: E402
import block_sounds_lot2 as lot2  # noqa: E402
import shield_sounds as shield  # noqa: E402
import thruster_sounds as ts  # noqa: E402

OUT = os.path.join(ts.ASSETS, "sounds", "block")
LOTS = (bs, lot1b, lot2, shield)
# source : nom dans son générateur, style compris ; name : nom dans le mod ; sha256 : variantes bout à bout, dans l'ordre
Chosen = namedtuple("Chosen", "lot source name sha256")
CHOSEN = {
    "metal_place": Chosen(bs, "metal_place", "metal_place", "a573731f375e44f87eab174fa42922078a1cdcbd682c4b8c436a550d11304c2d"),
    "dismantle_b": Chosen(lot1b, "dismantle_b", "metal_break", "30d9cd92c92c4a4fcf8b08370a830648c66fe0877d5d2e6f58be4da9b51801df"),
    "metal_step": Chosen(bs, "metal_step", "metal_step", "25070dfed03ba2520249547f5a8bc1039c7721dc38566d475d989b6df35505bd"),
    "hit_a": Chosen(lot1b, "hit_a", "metal_hit", "cd09151f135130ec54d3742736216d1e55149eb0fd7b2f4c14b363a0137c3f2c"),
    "metal_fall": Chosen(lot2, "metal_fall", "metal_fall", "714c1cb6f48e7bf991fba905d3aba394b7e163fc99d8ec360cc98891433f7f4b"),
    "heavy_place": Chosen(lot2, "heavy_place_b", "heavy_place", "c560d76f4f1e23f8fffac922817125335ea7fb6cc88ec3ff1dd41215b34070bc"),
    "heavy_break": Chosen(lot2, "heavy_break_b", "heavy_break", "0c8a02a39a7448787c8a34357cee9bed664d7004c6781097cc41281cd8d3edc4"),
    "heavy_step": Chosen(lot2, "heavy_step", "heavy_step", "5fc410c8a7a3fb888dad4e939fd3ad62ad7b4a0c17439fda1e73345a4a0ee7dc"),
    "heavy_hit": Chosen(lot2, "heavy_hit", "heavy_hit", "36682698518cdbc0f9f56a925d738ed55f63f13ca43752fedd92de03b59eb813"),
    "heavy_fall": Chosen(lot2, "heavy_fall", "heavy_fall", "3a7f818a360a6c5d2c85daf68c2a956efa8eefce40af053dfa58ac43cf1866f9"),
    "window_place": Chosen(lot2, "window_place", "window_place", "e358d6ec5807caa7ac8dee02ec3f1b09598d6344489d39726be0c835d849d0a7"),
    "window_break": Chosen(lot2, "window_break", "window_break", "e997311958fc946e833de4acec1f9a291c5e581befb6bb2c6c7e001da5c6eb59"),
    "window_step": Chosen(lot2, "window_step", "window_step", "162df2cb869edc04ca0ca50588b6321cb64f1bde6b62c742c7dd9c110bb22a4d"),
    "window_hit": Chosen(lot2, "window_hit", "window_hit", "aa7534223c62852d4f75c577cf99ea08e6fd1b3b51e53f8a4470bba685cc7c82"),
    "window_fall": Chosen(lot2, "window_fall", "window_fall", "a1b5f525d1fa9d3d5f1098e66dc5b016c5861762d4220c9c3e8069be9085cad1"),
    "door_open": Chosen(bs, "door_open", "door_open", "9ed994fe214294c59f38fae5cc557f40cd03730d526eeb72e9bee272a9a492e9"),
    "door_close": Chosen(bs, "door_close", "door_close", "054285df40c5cac650854d74f55b31070a63229cc00f7ef7c20ffaf4ff8dab94"),
    "hangar_open": Chosen(lot2, "hangar_open", "hangar_open", "8e49d1ea5f92ddc4576d608c47472f32c6e23c47fe2535ebd01f985f8e660ba6"),
    "hangar_close": Chosen(lot2, "hangar_close", "hangar_close", "3135f38c66cff540cc1ad3eabb5a4e64f69e50cb00a757f740a483bbdb1e5fbd"),
    "shutter_start": Chosen(lot2, "shutter_start", "shutter_start", "4d495f322c34004b89021940f773e5de4b6c8374eab4327eaac93e4c4597f260"),
    "shutter_loop": Chosen(lot2, "shutter_loop", "shutter_loop", "285c8ef94fe3d50e18ab20644a86a2fca9df9b7fd6c212d5b866bdc8269fd098"),
    "shutter_end": Chosen(lot2, "shutter_end", "shutter_end", "b33ceafc3f5ddc94891d3c04ddd067bfab5ebd4e86d811057c265d701bcd2920"),
    "button_accept": Chosen(bs, "button_accept", "button_accept", "509c4076c873f72e6b35f4bb2c2c8e1aaaf3793023f30083c088da3e3ff808ad"),
    "button_deny": Chosen(bs, "button_deny", "button_deny", "af1fb74324f7751f95701568f0814c6797d82c8c8182f62f5bce07727481b324"),
    "vent_toggle": Chosen(lot2, "vent_toggle", "vent_toggle", "8f6995b5bc2cf3d95f5fa80fc5100f04014047a6418f87cfcda9131c5b2ff041"),
    "ship_welder": Chosen(bs, "ship_welder", "welder", "91b414c46e392fd1bddc6c2ce368beb523139f60dcd55d1eb6e01c0b8848ee31"),
    "ship_grinder": Chosen(bs, "ship_grinder", "grinder", "292dd239d4475a8636c48b0aa24189cf128fe56abcb0c39196fef9676b6d9187"),
    "drill_contact": Chosen(lot2, "drill_contact", "drill_contact", "ae575b1e021334fcfbe387142bb06b533fd90ab819140d452060a9ad97f67e84"),
    "weld_done": Chosen(lot2, "weld_done", "weld_done", "747921bce8f632929b36d6fffa329ca260292d42b4dd8e3a8e5c265b3b6ef9fa"),
    "paint": Chosen(lot2, "paint", "paint", "85f037c9a0d7a236e4a36056d82e5e3b11f05bbfda1680ebc7829c4cf351b3f9"),
    "gatling_a": Chosen(lot1b, "gatling_a", "gatling", "1b52a8b8b0fef73dcb579cb4cbe958301231bfebc38fec3f8c09e0ab783838b1"),
    "gatling_far": Chosen(lot2, "gatling_far", "gatling_far", "9489146abfb540a25030041e42d06a51e6839732033186213407a9dd8d1c91bb"),
    "missile_launch": Chosen(bs, "missile_launch", "missile_launch", "fb44f701dd7417991d390abab366161e6978a59dc4d5ed0d35e0195ec3c33e8e"),
    "bullet_impact": Chosen(lot2, "bullet_impact", "bullet_impact", "74adca8ef7721ab6cf18a298c5c9ae4308280b5d8de5e409cd4ece4b276d1b30"),
    "explosion": Chosen(lot2, "explosion_a", "explosion", "fda61e8096a36fac0a0c0a12c5d09cee40f2c9798cc180eeee7aa3c91164ab3b"),
    "reactor_blast": Chosen(lot2, "reactor_a", "reactor", "fe51571f72897b48fcc38745c14e72b325ab6df71986c0dec43333d2f63120a0"),
    "reactor_fizzle": Chosen(lot2, "reactor_fizzle", "reactor_fizzle", "f9f248667b45d3b74982e9bbe29e30f797e849b48b0ffa301aba101105fdcaf4"),
    "collision": Chosen(lot2, "collision", "collision", "98ccd981ff81720315124089525bdafa1fe3265355536bcbc0d5700fd6b27752"),
    "connector_eject": Chosen(lot2, "connector_eject", "connector_eject", "a7313bd4dc46d734b58621eff15795dba067d8fd8d255593d19ed09be5148dc5"),
    "gear_break": Chosen(lot2, "gear_break", "gear_break", "9a24ffd297dcd3f0e60cf13d1398460a08c02e2b1c3a468a339cbd9fd84d28ea"),
    "decompression": Chosen(lot2, "decompression", "decompression", "fc0869cd0245c80945898acb19d5a85277bafd9f71f2144581a641da9fa0b9d2"),
    "bottle_fill": Chosen(lot2, "bottle_fill", "bottle_fill", "eb73e470ed72c52a486070a8646d4839de60d70d244a6feaf64153f31b0ab621"),
    "bottle_empty": Chosen(lot2, "bottle_empty", "bottle_empty", "702b76a50ef10f2573d5c9e7bfcb37d31d57378b9b87fa89715598ca276cb962"),
    "shield_raise": Chosen(shield, "shield_raise_b", "shield_raise", "55504267a33a44a97e5e1d2d46c00644d1bdd8d6ea1445b06f715a293128f05a"),
    "shield_full": Chosen(shield, "shield_full_b", "shield_full", "42e7c65edc0abb7492d112e97b506b5692d3ee8cade75917e85d292b4fced7e8"),
    "shield_hit": Chosen(shield, "shield_hit_b", "shield_hit", "610fc42af32ae2d108ae1c6b0a88f19c0a33445962adfcc446fe6a222d56ad0b"),
    "shield_break": Chosen(shield, "shield_break_b", "shield_break", "67d018424f9f27b821ba67156234fb0631f5d9ab5110ad167ef27f02be3f2917"),
    "shield_down": Chosen(shield, "shield_down_b", "shield_down", "5aef65f42ffd464df9672cb179b7d6a75ddf3412fba118fb7fef943770690ada"),
    "shield_hum": Chosen(shield, "shield_hum_b", "shield_hum", "83b33e53838e9fb75bc3e1ab9caf10f064bd8629961299e7a8d913378a165606"),
    "field_on": Chosen(shield, "field_on_b", "field_on", "578c62f2f8535120fe77c4fbb2b72b4a6ee4cc5a6b10237a75e2c9b5b3f23e21"),
    "field_off": Chosen(shield, "field_off_b", "field_off", "d0d2b76d4f6825add2de07d2ab96b6803677445721da2a96227a5cce9342f2d9"),
    "field_touch": Chosen(shield, "field_touch_b", "field_touch", "19fe8e005e7179759280e05bda1c20c7cbaba72d08eb0de81208ec56b4bbdfd4"),
    "field_pass": Chosen(shield, "field_pass_b", "field_pass", "8bb0313277d69f2035aeec8f6ef40d7c165eb03be02c4f9dfef8d0edf72ccd23"),
    "field_ship": Chosen(shield, "field_ship_b", "field_ship", "a3e0b150288e2c661c3f1ed95dff272bd97b54ec795ba23ddeaf6448a7f9007d"),
    "ui_click": Chosen(lot2, "ui_click", "ui_click", "028ebd424768096a5c959dca8d7c670df34120c9ab8eb10565bfd38e573f741a"),
}


def source_files(sound):
    """Fichiers du générateur, dans l'ordre des variantes."""
    c = CHOSEN[sound]
    if c.lot is lot2 and c.source in lot2.CONTINUOUS:
        return (c.source,)
    return tuple(c.lot.files_of(c.source))


def installed_files(sound):
    """Fichiers du mod, sans .ogg : nom seul, ou nom_1, nom_2… comme SESound.files()."""
    c, k = CHOSEN[sound], len(source_files(sound))
    return (c.name,) if k == 1 else tuple("%s_%d" % (c.name, i + 1) for i in range(k))


def digest(folder, files):
    h = hashlib.sha256()
    for f in files:
        with open(os.path.join(folder, f + ".ogg"), "rb") as fh:
            h.update(fh.read())
    return h.hexdigest()


def render(folder):
    """Rend les sons retenus dans `folder`, un sous-dossier par lot."""
    for lot in LOTS:
        names = tuple(dict.fromkeys("shutter" if c.source in lot2.CONTINUOUS else c.source for c in CHOSEN.values() if c.lot is lot))
        lot.render(os.path.join(folder, lot.__name__), names)
    return {lot: os.path.join(folder, lot.__name__) for lot in LOTS}


def install(folders, out=OUT):
    """Copie les fichiers retenus ; rien n'est écrit si l'un d'eux a changé. Le dossier ne garde que des sons installés."""
    changed = [s for s, c in CHOSEN.items() if digest(folders[c.lot], source_files(s)) != c.sha256]
    if changed:
        raise SystemExit("Sons différents de ceux que le joueur a validés, rien n'est installé : " + ", ".join(changed))
    os.makedirs(out, exist_ok=True)
    written = {}
    for sound, c in CHOSEN.items():
        for src, dst in zip(source_files(sound), installed_files(sound)):
            path = os.path.join(out, dst + ".ogg")
            shutil.copyfile(os.path.join(folders[c.lot], src + ".ogg"), path)
            written[dst + ".ogg"] = os.path.getsize(path)
    for f in os.listdir(out):
        if f.endswith(".ogg") and f not in written:
            os.remove(os.path.join(out, f))
    return written


def main(argv=None):
    parser = argparse.ArgumentParser(description="Installe les sons de blocs validés dans les ressources du mod.")
    parser.add_argument("--from-previews", action="store_true", help="copier les fichiers déjà rendus dans build/sound_previews/")
    args = parser.parse_args(argv)
    if args.from_previews:
        written = install({lot: lot.DEFAULT_OUT for lot in LOTS})
    else:
        with tempfile.TemporaryDirectory(prefix="block_sounds_") as folder:
            written = install(render(folder))
    print("%d fichiers, %d octets, dans %s" % (len(written), sum(written.values()), OUT))


if __name__ == "__main__":
    main()
