#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons de blocs installés dans le mod : pour chaque son, l'événement, les fichiers, l'appel Java, le volume et la hauteur du jeu et
leur compensation, les sous-titres. Une seule source pour quatre usages :

  - les enchaînements « en situation » du lot 2, joués aux volumes de cette table (heard) ;
  - le tableau de docs/BLOCK_SOUNDS_DESIGN.md §7 (markdown, vérifié par les tests) ;
  - la copie des fichiers dans les ressources (block_sounds_install.py) ;
  - le contrôle de ce que le mod embarque (test_block_sounds_install.py) : la table Java est SESound, mêmes valeurs.

Aucun fichier Java ni ressource n'est lu ou écrit ici.

Ce que fait Minecraft 26.2 (sources lues) : volume final = volume du code × volume de sounds.json, borné à 1 ; portée =
16 blocs × ce produit s'il dépasse 1, 16 sinon ; atténuation linéaire jusqu'à zéro à la portée ; hauteur = hauteur du code ×
hauteur de sounds.json, bornée à [0,5 ; 2].
"""
from collections import namedtuple

BLOCK_RANGE = 16.0
MATERIAL_VOLUME = 1.3          # ModSoundTypes.VOLUME : sounds.json ne peut que baisser un son, et un pas validé demande 0,195


def gestures(v):
    """Volumes et hauteurs que Minecraft applique aux cinq sons d'un SoundType de volume v et de hauteur 1."""
    return {
        "place": ((v + 1) / 2, 0.8),       # ConstructionService.play, comme BlockItem
        "break": ((v + 1) / 2, 0.8),       # LevelEventHandler, événement 2001
        "step": (v * 0.15, 1.0),           # Entity.playStepSound ; ClientAttachment à bord
        "hit": ((v + 1) / 8, 0.5),         # MultiPlayerGameMode ; ShipBreakController à bord
        "fall": (v * 0.5, 0.75),           # LivingEntity.playBlockFallSound
    }


GESTURES, BEFORE = gestures(MATERIAL_VOLUME), gestures(1.0)
# event : sans « spacecraft: » ; sound : nom du son dans les générateurs ; volume, pitch : ceux du code ; now : volume et hauteur du
# son de Minecraft remplacé ; j_volume, j_pitch : dans sounds.json ; site : classes qui le jouent
Entry = namedtuple("Entry", "event sound site now volume pitch j_volume j_pitch fr en")


def material(key, files, heard_volumes, site, fr, en, was=1.0):
    """Les cinq sons d'un SoundType : volume et hauteur du code sont ceux de Minecraft, sounds.json les ramène au volume validé.
    was : hauteur du SoundType de Minecraft remplacé."""
    return [Entry("block.%s.%s" % (key, gesture), files[gesture], site, (BEFORE[gesture][0], BEFORE[gesture][1] * was), round(volume, 4), pitch,
                  round(heard_volumes[gesture] / volume, 4), round(1.0 / pitch, 4), *text)
            for (gesture, (volume, pitch)), text in zip(GESTURES.items(), zip(fr, en))]


def shared(place, broken, step=0.195, hit=0.25, fall=0.5):
    """Volumes validés, à la source."""
    return {"place": place, "break": broken, "step": step, "hit": hit, "fall": fall}


PLAN = tuple(
    material("metal", {"place": "metal_place", "break": "dismantle_b", "step": "metal_step", "hit": "hit_a", "fall": "metal_fall"},
             shared(0.6, 0.7), "ModSoundTypes.METAL",
             ("Bloc de métal posé", "Bloc de métal démonté", "Pas sur le métal", "Coup sur le métal", "Chute sur le métal"),
             ("Metal block placed", "Metal block dismantled", "Footsteps on metal", "Metal struck", "Fall on metal"), was=1.5)
    + material("heavy_armor", {g: "heavy_" + g for g in GESTURES}, shared(0.7, 0.8), "ModSoundTypes.HEAVY_ARMOR",
               ("Armure lourde posée", "Armure lourde démontée", "Pas sur l'armure lourde", "Coup sur l'armure lourde",
                "Chute sur l'armure lourde"),
               ("Heavy armor placed", "Heavy armor dismantled", "Footsteps on heavy armor", "Heavy armor struck",
                "Fall on heavy armor"))
    + material("armored_glass", {g: "window_" + g for g in GESTURES}, shared(0.6, 0.7), "ModSoundTypes.ARMORED_GLASS",
               ("Vitre blindée posée", "Vitre blindée démontée", "Pas sur une vitre blindée", "Coup sur une vitre blindée",
                "Chute sur une vitre blindée"),
               ("Armored glass placed", "Armored glass dismantled", "Footsteps on armored glass", "Armored glass struck",
                "Fall on armored glass"))
    + [
        Entry("door.sliding.open", "door_open", "SlidingDoorBlockEntity", (0.6, 1.1), 0.6, 1.0, 1.0, 1.0,
              "La porte coulissante s'ouvre", "Sliding door opens"),
        Entry("door.sliding.close", "door_close", "SlidingDoorBlockEntity", (0.6, 1.1), 0.6, 1.0, 1.0, 1.0,
              "La porte coulissante se ferme", "Sliding door closes"),
        Entry("door.hangar.open", "hangar_open", "SlidingDoorBlockEntity", (0.6, 0.6), 0.8, 1.0, 1.0, 1.0,
              "La porte de hangar s'ouvre", "Hangar door opens"),
        Entry("door.hangar.close", "hangar_close", "SlidingDoorBlockEntity", (0.6, 0.6), 0.8, 1.0, 1.0, 1.0,
              "La porte de hangar se ferme", "Hangar door closes"),
        Entry("door.shutter.start", "shutter_start", "ShutterSounds", (0.6, 0.6), 0.8, 1.0, 1.0, 1.0,
              "Le rideau du hangar démarre", "Hangar shutter starts"),
        Entry("door.shutter.loop", "shutter_loop", "ShutterSounds", (0.6, 0.6), 0.8, 1.0, 1.0, 1.0,
              "Le rideau du hangar défile", "Hangar shutter rolls"),
        Entry("door.shutter.end", "shutter_end", "ShutterSounds", (0.6, 0.6), 0.8, 1.0, 1.0, 1.0,
              "Le rideau du hangar bute", "Hangar shutter stops"),
        Entry("button.accept", "button_accept", "ButtonPanelBlockEntity", (0.4, 1.3), 0.4, 1.0, 1.0, 1.0,
              "Un bouton répond", "Button responds"),
        Entry("button.deny", "button_deny", "ButtonPanelBlockEntity", (0.3, 0.5), 0.4, 1.0, 1.0, 1.0,
              "Un bouton refuse", "Button refuses"),
        Entry("air_vent.toggle", "vent_toggle", "AirVentBlock", (0.8, 1.0), 0.6, 1.0, 1.0, 1.0,
              "La bouche d'aération bascule", "Air vent switches"),
        Entry("tool.hand_welder", "ship_welder", "WelderItem, ToolEffects", (0.15, 1.75), 0.3, 1.0, 1.0, 1.0,
              "La soudeuse crépite", "Welder crackles"),
        Entry("tool.ship_welder", "ship_welder", "ShipWelder", (0.12, 1.75), 0.35, 1.0, 1.0, 1.0, "La soudeuse crépite", "Welder crackles"),
        Entry("tool.hand_grinder", "ship_grinder", "GrinderItem, ToolEffects", (0.3, 1.3), 0.3, 1.0, 1.0, 1.0,
              "La meuleuse racle", "Grinder grinds"),
        Entry("tool.ship_grinder", "ship_grinder", "ShipGrinder", (0.3, 1.2), 0.35, 1.0, 1.0, 1.0, "La meuleuse racle", "Grinder grinds"),
        Entry("tool.hand_drill", "drill_contact", "HandDrill, ToolEffects", (0.5, 0.7), 0.35, 1.0, 1.0, 1.0,
              "La foreuse mord", "Drill bites"),
        Entry("tool.ship_drill", "drill_contact", "ShipDrill", (0.67, 0.6), 0.6, 1.0, 1.0, 1.0, "La foreuse mord", "Drill bites"),
        Entry("tool.weld_complete", "weld_done", "WelderItem, ShipWelder", (0.6, 1.4), 0.6, 1.0, 1.0, 1.0,
              "Bloc soudé", "Block fully welded"),
        Entry("tool.paint", "paint", "PaintGunItem", (0.5, 1.4), 0.5, 1.0, 1.0, 1.0, "Peinture projetée", "Paint sprayed"),
        Entry("weapon.gatling", "gatling_a", "WeaponService", (1.2, 1.8), 1.2, 1.0, 1.0, 1.0, "La gatling tire", "Gatling fires"),
        Entry("weapon.gatling_far", "gatling_far", "aucune : prête, inactive", (0.0, 1.0), 8.0, 1.0, 1.0, 1.0,
              "Une gatling tire au loin", "Gatling fires far away"),
        Entry("weapon.missile_launch", "missile_launch", "WeaponService", (2.0, 0.6), 2.0, 1.0, 1.0, 1.0,
              "Un missile part", "Missile launches"),
        Entry("weapon.bullet_impact", "bullet_impact", "BulletSystem", (0.6, 1.55), 0.6, 1.0, 1.0, 1.0,
              "Une balle frappe", "Bullet hits"),
        Entry("explosion.blast", "explosion", "ModExplosions",
              (4.0, 0.7), 4.0, 0.7, 1.0, 1.4286, "Explosion", "Explosion"),
        Entry("explosion.reactor", "reactor_blast", "BlastJobs", (8.0, 0.6), 8.0, 1.0, 1.0, 1.0,
              "Un réacteur explose", "Reactor explodes"),
        Entry("explosion.reactor_fizzle", "reactor_fizzle", "BlastJobs", (1.0, 1.0), 1.0, 1.0, 1.0, 1.0,
              "Un réacteur s'étouffe", "Reactor fizzles out"),
        Entry("explosion.collision", "collision", "CrashEffects", (4.0, 0.9), 4.0, 1.0, 1.0, 1.0,
              "Un vaisseau percute un obstacle", "Ship crashes"),
        Entry("connector.eject", "connector_eject", "ConnectorEject", (0.25, 1.4), 0.35, 1.0, 1.0, 1.0,
              "Le connecteur éjecte", "Connector ejects"),
        Entry("landing_gear.break", "gear_break", "GearBreakaway", (1.5, 0.5), 1.5, 1.0, 1.0, 1.0,
              "Un train d'atterrissage est arraché", "Landing gear tears loose"),
        Entry("pressure.blowout", "decompression", "Blowout", (1.0, 0.7), 0.7, 1.0, 1.0, 1.0,
              "Une pièce se vide de son air", "Room decompresses"),
        Entry("gas_bottle.fill", "bottle_fill", "GasBottleItem", (0.8, 1.0), 0.6, 1.0, 1.0, 1.0,
              "Bouteille de gaz remplie", "Gas bottle filled"),
        Entry("gas_bottle.empty", "bottle_empty", "GasBottleItem", (0.8, 1.0), 0.6, 1.0, 1.0, 1.0,
              "Bouteille de gaz vidée", "Gas bottle emptied"),
        # Bouclier et champ de force (tools/shield_sounds.py, docs/SHIELD_FIELD_DESIGN.md)
        Entry("shield.raise", "shield_raise", "ShieldGeneratorBlockEntity", (0.8, 1.2), 0.8, 1.0, 1.0, 1.0,
              "Un bouclier se lève", "Shield rises"),
        Entry("shield.full", "shield_full", "ShieldGeneratorBlockEntity", (0.7, 1.3), 0.6, 1.0, 1.0, 1.0,
              "Un bouclier est plein", "Shield fully charged"),
        Entry("shield.hit", "shield_hit", "ShieldGeneratorBlockEntity", (1.6, 0.85), 1.4, 1.0, 1.0, 1.0,
              "Un bouclier encaisse", "Shield takes a hit"),
        Entry("shield.break", "shield_break", "ShieldGeneratorBlockEntity", (2.0, 0.6), 2.0, 1.0, 1.0, 1.0,
              "Un bouclier cède", "Shield breaks"),
        Entry("shield.down", "shield_down", "ShieldGeneratorBlockEntity", (1.5, 0.8), 1.5, 1.0, 1.0, 1.0,
              "Un générateur de bouclier disjoncte", "Shield generator shuts down"),
        Entry("shield.hum", "shield_hum", "ShieldHum", (0.54, 1.4), 0.4, 1.0, 1.0, 1.0,
              "Un générateur de bouclier ronronne", "Shield generator hums"),
        Entry("force_field.on", "field_on", "ForceFieldFrameBlockEntity", (0.8, 1.4), 0.7, 1.0, 1.0, 1.0,
              "Un champ de force s'allume", "Force field turns on"),
        Entry("force_field.off", "field_off", "ForceFieldFrameBlockEntity", (0.8, 1.2), 0.7, 1.0, 1.0, 1.0,
              "Un champ de force s'éteint", "Force field turns off"),
        Entry("force_field.touch", "field_touch", "ForceFieldCrossings", (0.5, 1.5), 0.5, 1.0, 1.0, 1.0,
              "Un champ de force est touché", "Force field touched"),
        Entry("force_field.pass", "field_pass", "ForceFieldCrossings", (0.35, 1.6), 0.4, 1.0, 1.0, 1.0,
              "Un champ de force est traversé", "Force field crossed"),
        Entry("force_field.ship", "field_ship", "ForceFieldCrossings", (1.2, 0.6), 1.4, 1.0, 1.0, 1.0,
              "Un vaisseau entre dans un champ de force", "Ship enters a force field"),
        Entry("ui.click", "ui_click", "SEScreen et les autres écrans, ConstructionShortcuts", (0.25, 1.0), 0.25, 1.0, 1.0, 1.0,
              None, None),      # comme le clic de Minecraft : un sous-titre s'afficherait à chaque clic
    ])
BY_EVENT = {e.event: e for e in PLAN}
# Portée à volume 1 (attenuation_distance de sounds.json), quand ce n'est pas celle de Minecraft : le ronron ne remplit pas tout le vaisseau.
RANGES = {"shield.hum": 8.0}
# Volume des enchaînements de la page d'écoute, quand l'installation l'a baissé ensuite : la page du joueur ne change pas.
ON_THE_PAGE = {"pressure.blowout": 1.0}


def loudness(event):
    """Volume final (0 à 1) à côté de la source."""
    e = BY_EVENT[event]
    return min(1.0, e.volume * e.j_volume)


def reach(event):
    """Portée (blocs) : au-delà, silence."""
    e = BY_EVENT[event]
    return RANGES.get(event, BLOCK_RANGE) * max(1.0, e.volume * e.j_volume)


def heard(event, blocks):
    """Gain entendu à `blocks` blocs de la source, dans les enchaînements de la page d'écoute."""
    e = BY_EVENT[event]
    volume = ON_THE_PAGE.get(event, e.volume) * e.j_volume
    return min(1.0, volume) * max(0.0, 1.0 - blocks / (RANGES.get(event, BLOCK_RANGE) * max(1.0, volume)))


def number(x):
    return ("%.3f" % x).rstrip("0").rstrip(".").replace(".", ",")


def markdown():
    """Tableau du plan, tel qu'il figure dans la documentation."""
    rows = ["| Événement | Son | Joué par | Avant (volume, hauteur) | Code (volume, hauteur) | `sounds.json` (volume, hauteur) | "
            "Portée | Sous-titre |", "|---|---|---|---|---|---|---|---|"]
    for e in PLAN:
        code = "%s ; %s" % (number(e.volume), number(e.pitch))
        now = "aucun" if not e.now[0] else "%s ; %s" % (number(e.now[0]), number(e.now[1]))
        rows.append("| `%s` | `%s` | %s | %s | %s | %s ; %s | %d | %s |" % (
            e.event, e.sound, e.site, now, code, number(e.j_volume), number(e.j_pitch), round(reach(e.event)),
            "%s / %s" % (e.fr, e.en) if e.fr else "aucun"))
    return "\n".join(rows)


if __name__ == "__main__":
    print(markdown())
