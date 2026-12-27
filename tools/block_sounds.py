#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons des blocs du mod « SpaceCraft » (modid spacecraft), lot 1 : bloc de métal (pose, casse, pas, frappe), porte
coulissante, bouton de panneau, soudeuse et meuleuse de vaisseau, tirs de gatling et de missile. Lot d'ÉCOUTE : tout va
dans build/sound_previews/ (hors dépôt), rien dans les ressources du mod.

Tout est SYNTHÉTISÉ ici, à partir de la graine fixe de thruster_sounds.py : aucun échantillon, aucun enregistrement,
aucune réponse impulsionnelle extérieure. Relancer le script redonne exactement les mêmes octets.

Méthode, commune à toutes les familles (voir docs/BLOCK_SOUNDS_DESIGN.md) :
  corps       plaque d'acier rectangulaire (plate_ir) : modes f(m, n) ∝ m² + (a·n)², donc inharmoniques et denses comme
              ceux d'une vraie tôle épaisse, amortis d'autant plus vite qu'ils sont aigus ; résonance courte ;
  attaque     une force de contact (contact) : cloche de 0,5 ms (acier contre acier) à 5 ms (semelle), qui excite la plaque ;
              c'est sa durée qui règle la brillance, pas un filtre ajouté après coup ;
  matière     frottement, air comprimé, arc, gaz : bruits façonnés, passés dans la plaque quand c'est elle qui frotte ;
  poids       un choc grave bref (thump) ;
  queue       une réverbération très courte et sombre (hull_tail) : la coque autour.

Outils tenus (soudeuse, meuleuse) : le jeu relance un son tous les 4 ticks (ShipToolSettings.effectInterval). Chaque
variante est un extrait de 0,6 s d'une même texture, sous une fenêtre dont la PUISSANCE se complète exactement à ce pas
(tool_window) : trois sons se recouvrent toujours et leur somme garde un niveau constant.

Formats : OGG Vorbis MONO, 48 kHz, -q:a 6, comme les propulseurs ; pic décodé ≤ −1 dBFS ; premier et dernier échantillons
à zéro. Niveau : sonie momentanée maximale (fenêtre de 400 ms, BS.1770) des sons brefs, sonie tenue des outils.

Usage    : python -I -X utf8 tools/block_sounds.py [--out DOSSIER] [--previews DOSSIER | --no-previews]
                  [--spectrograms DOSSIER] [--quiet]
           Sans argument : écrit les .ogg dans build/sound_previews/blocs/, les enchaînements de jeu dans
           build/sound_previews/blocs/situation/, la page d'écoute build/sound_previews/ecoute_blocs_lot1.html, puis
           affiche les mesures.
Dépend.  : Python 3.12, numpy, scipy ; ffmpeg et ffprobe (voir thruster_sounds.py) ; Pillow pour --spectrograms.
Tests    : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds.py
"""
import argparse
import base64
import html
import json
import os
import sys
from collections import namedtuple

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import numpy as np  # noqa: E402
from scipy import signal  # noqa: E402

import thruster_sounds as ts  # noqa: E402
from thruster_sounds import SR, bank_mix, bump, db_to_gain, freqs, gain_to_db, highpass, lowpass, raised_cosine, rms, \
    shaped_noise, smoothstep, tilt  # noqa: E402

DEFAULT_OUT = os.path.join(ts.DEFAULT_PREVIEWS, "blocs")
DEFAULT_PREVIEWS = ts.DEFAULT_PREVIEWS
PAGE = "ecoute_blocs_lot1.html"
SITUATION = "situation"                # sous-dossier des enchaînements

TICK = 0.05                            # un tick de jeu (s)
TOOL_INTERVAL = 4 * TICK               # soudeuse et meuleuse : un son tous les 4 ticks (ShipToolSettings.effectInterval)
SHOT_INTERVAL = 4 * TICK               # gatling : 2 ticks par coup, un son un coup sur deux (WeaponService)
DOOR_SECONDS = 9 * TICK                # porte coulissante : 3 phases de 3 ticks (PressureSettings.doorPhaseTicks)
PEAK_CEILING_DBFS = ts.PEAK_CEILING_DBFS
LIMIT_DBFS = -2.2                      # plafond avant encodage : Vorbis dépasse un peu plus sur des chocs
PRE_ROLL = 0.0015                      # silence avant l'attaque : le premier échantillon est à zéro
MOMENTARY = 0.4                        # fenêtre de sonie momentanée (s)


def rng_for(name):
    """Tirage propre à un son du lot (même graine que les propulseurs, noms à part)."""
    return ts.rng_for("blocs." + name)


def count(seconds):
    return round(seconds * SR)


def times(n):
    return np.arange(n) / SR


# --------------------------------------------------------------------------------------
# Briques de synthèse
# --------------------------------------------------------------------------------------
def add_at(out, x, t, gain=1.0):
    """Ajoute x dans out à partir de l'instant t (s) ; ce qui dépasse la fin est coupé."""
    a = count(t)
    k = min(len(x), len(out) - a)
    if k > 0:
        out[a:a + k] += gain * x[:k]


def plate_ir(rng, f0, seconds, t60, f_damp=2500.0, f_max=9000.0, aspect=0.9, strike=(0.31, 0.43), ring=0.36, detune=0.012):
    """Réponse impulsionnelle d'une plaque d'acier rectangulaire appuyée sur ses bords, frappée en `strike`.
    Fréquences f0·(m² + (a·n)²)/(1 + a²) à ± detune près (raidisseurs, soudures) ; 96 Hz est le premier mode d'une tôle
    de 1 m × 1 m épaisse de 2 cm. Durée de résonance t60 dans le grave, divisée par deux à f_damp : l'aigu meurt d'abord.
    `ring` disperse la durée d'un mode à l'autre : quelques-uns survivent aux autres, c'est ce qui dit « acier » et non
    « caisse en bois ».
    Tous les modes partent en sinus : la réponse commence à zéro."""
    n = count(seconds)
    t = times(n)
    out = np.zeros(n)
    top = int(np.ceil(np.sqrt(f_max / f0 * (1.0 + aspect ** 2)) / min(aspect, 1.0))) + 1
    for m in range(1, top + 1):
        for k in range(1, top + 1):
            f = f0 * (m * m + (aspect * k) ** 2) / (1.0 + aspect ** 2) * (1.0 + detune * rng.standard_normal())
            a = np.sin(np.pi * m * strike[0]) * np.sin(np.pi * k * strike[1])
            a *= rng.lognormal(0.0, 0.30) * (1.0 if rng.uniform() < 0.5 else -1.0)
            hold = np.exp(ring * np.clip(rng.standard_normal(), -1.3, 1.3))
            if f > f_max:
                continue
            decay = 6.91 * (1.0 + f / f_damp) / (t60 * hold)
            out += a * np.sin(2 * np.pi * f * t) * np.exp(-decay * t)
    return out / np.sqrt(np.sum(out * out))


def contact(width):
    """Force de contact : cloche (Hann) de `width` s, d'aire 1. Plus elle est longue, plus le choc est sourd."""
    k = max(4, count(width))
    x = np.hanning(k + 2)[1:-1]
    return x / x.sum()


def convolve(a, b, n=None):
    y = signal.fftconvolve(a, b)
    return y if n is None else y[:n]


def unit_peak(x):
    return x / np.max(np.abs(x))


def struck(ir, width):
    """La plaque frappée par un contact de `width` s, crête 1."""
    return unit_peak(convolve(contact(width), ir))


def noise(n, rng, f_lo, f_hi, slope=-0.3, order=2):
    """Bruit façonné entre f_lo et f_hi, RMS 1."""
    f = freqs(n)
    return shaped_noise(n, rng, tilt(f, slope) * highpass(f, f_lo, order) * lowpass(f, f_hi, order))


def closing_noise(n, rng, cutoffs, control):
    """Bruit blanc sous un passe-bas qui se déplace : control = 1 → dernière coupure, 0 → première. RMS ~1 grand ouvert."""
    versions = ts.lowpass_bank(rng.standard_normal(n), cutoffs, circular=False)[:-1]
    return bank_mix([v / rms(v) for v in versions], control)


def burst(rng, seconds, f_lo, f_hi, attack, tau, slope=-0.3):
    """Bouffée de bruit : montée `attack`, puis extinction exponentielle, crête 1."""
    n = count(seconds)
    t = times(n)
    return unit_peak(noise(n, rng, f_lo, f_hi, slope) * raised_cosine(t / attack) * np.exp(-t / tau))


def thump(f_start, f_end, glide, tau, attack=0.003):
    """Choc grave : sinus dont la hauteur tombe de f_start à f_end (constante glide), extinction tau, crête ~1."""
    t = times(count(8 * tau))
    f = f_end + (f_start - f_end) * np.exp(-t / glide)
    return np.sin(2 * np.pi * np.cumsum(f) / SR) * raised_cosine(t / attack) * np.exp(-t / tau)


def grains(rng, seconds, rate, width, spread=0.5):
    """Force de contacts répétés et irréguliers (tôles qui s'entrechoquent, crans, frottement saccadé) : `rate` rend le
    nombre de contacts par seconde à l'instant t."""
    out = np.zeros(count(seconds) + count(0.01))
    t = 0.0
    while t < seconds:
        add_at(out, contact(width * rng.uniform(0.8, 1.25)), t, rng.lognormal(0.0, spread) * rng.choice((-1.0, 1.0)))
        t += rng.uniform(0.6, 1.4) / rate(t)
    return out


def hull_tail(x, rng, t60, level_db, f_lo=160.0, f_hi=2200.0, predelay=0.006):
    """Ajoute la queue : réverbération courte et sombre (bruit qui s'éteint en t60), level_db sous le son direct."""
    n = count(t60)
    t = times(n)
    ir = noise(n, rng, f_lo, f_hi, -0.5) * smoothstep(t / 0.008) * np.exp(-6.91 * t / t60)
    ir /= np.sqrt(np.sum(ir * ir))
    out = np.concatenate([x, np.zeros(n + count(predelay))])
    add_at(out, convolve(x, ir), predelay, float(db_to_gain(level_db)))
    return out


def soft_clip(x, drive):
    """Saturation douce : drive = niveau de crête présenté au tanh. Épaissit le corps, arrondit les pointes. Crête 1."""
    return unit_peak(np.tanh(drive * unit_peak(x)))


# --------------------------------------------------------------------------------------
# Bloc de métal : tôle épaisse de caisson. Les quatre sons frappent la même famille de plaques.
# --------------------------------------------------------------------------------------
METAL_F0 = 100.0


def random_strike(rng):
    return rng.uniform(0.28, 0.45), rng.uniform(0.28, 0.45)


def metal_place(rng):
    """Le bloc se pose, bascule sur l'autre bord, puis le verrou le prend."""
    n = count(0.5)
    out = np.zeros(n)
    f0 = METAL_F0 * rng.uniform(0.93, 1.08)
    first = plate_ir(rng, f0, 0.45, rng.uniform(0.30, 0.36), 2600, strike=random_strike(rng), ring=0.25)
    second = plate_ir(rng, f0 * rng.uniform(1.03, 1.10), 0.4, 0.26, 2400, strike=random_strike(rng), ring=0.25)
    latch = plate_ir(rng, rng.uniform(330, 410), 0.2, 0.13, 3500, strike=random_strike(rng))
    settle = rng.uniform(0.026, 0.046)
    lock = settle + rng.uniform(0.060, 0.085)
    add_at(out, struck(first, rng.uniform(0.00036, 0.00050)), 0.0, 1.0)
    add_at(out, struck(second, rng.uniform(0.00045, 0.00065)), settle, rng.uniform(0.40, 0.60))
    add_at(out, struck(latch, 0.00035), lock, rng.uniform(0.22, 0.30))
    add_at(out, thump(rng.uniform(105, 120), 62, 0.03, 0.040), 0.0, 0.70)
    return hull_tail(soft_clip(out, 1.3), rng, 0.25, -17)


def metal_break(rng):
    """Les boulons cèdent (rafale de contacts), la tôle se tord en grinçant, des morceaux retombent."""
    n = count(0.75)
    out = np.zeros(n)
    f0 = METAL_F0 * rng.uniform(1.0, 1.18)
    sheet = plate_ir(rng, f0, 0.6, rng.uniform(0.36, 0.44), 2600, strike=random_strike(rng))
    crack = convolve(grains(rng, 0.030, lambda t: 420.0, 0.00042), sheet)
    add_at(out, unit_peak(crack), 0.0, 1.0)
    start, end = rng.uniform(190, 240), rng.uniform(70, 95)      # tôle qui cède : contacts de plus en plus espacés
    length = rng.uniform(0.10, 0.14)
    creak = convolve(grains(rng, length, lambda t: start * (end / start) ** (t / length), 0.00055, 0.3), sheet)
    add_at(out, unit_peak(creak), 0.035, rng.uniform(0.40, 0.52))
    t = rng.uniform(0.11, 0.14)
    level = 0.42
    for _ in range(int(rng.integers(4, 6))):                       # morceaux : petites tôles, de plus en plus faibles
        piece = plate_ir(rng, rng.uniform(210, 420), 0.25, rng.uniform(0.17, 0.24), 3200, strike=random_strike(rng))
        add_at(out, struck(piece, rng.uniform(0.00045, 0.00065)), t, level * rng.uniform(0.75, 1.2))
        t += rng.uniform(0.045, 0.085)
        level *= 0.80
    add_at(out, thump(rng.uniform(100, 115), 48, 0.04, 0.055), 0.0, 0.60)
    return hull_tail(soft_clip(out, 1.5), rng, 0.28, -16)


def metal_step(rng):
    """Botte sur la tôle : talon, puis pointe, semelle épaisse. Le plus entendu de tous : sourd et rond."""
    n = count(0.36)
    out = np.zeros(n)
    f0 = METAL_F0 * rng.uniform(0.90, 1.12)
    heel = plate_ir(rng, f0, 0.3, rng.uniform(0.20, 0.26), 1800, f_max=6000, strike=random_strike(rng))
    toe = plate_ir(rng, f0 * rng.uniform(1.05, 1.25), 0.25, 0.18, 1800, f_max=6000, strike=random_strike(rng))
    roll = rng.uniform(0.050, 0.080)
    add_at(out, struck(heel, rng.uniform(0.00050, 0.00070)), 0.0, 1.0)
    add_at(out, struck(toe, rng.uniform(0.00045, 0.00065)), roll, rng.uniform(0.38, 0.58))
    scuff = convolve(noise(count(0.07), rng, 350, 2400, -0.6) * np.hanning(count(0.07)), heel)
    add_at(out, unit_peak(scuff), roll - 0.030, rng.uniform(0.07, 0.11))
    add_at(out, thump(rng.uniform(120, 140), 78, 0.02, 0.026, 0.004), 0.0, 0.42)
    return hull_tail(out, rng, 0.18, -19, f_hi=1600)


def metal_hit(rng):
    """Main ou objet qui tape le bloc, sans jamais le casser : un seul choc, mat, qui laisse la place au suivant."""
    n = count(0.3)
    out = np.zeros(n)
    f0 = METAL_F0 * rng.uniform(1.15, 1.40)
    sheet = plate_ir(rng, f0, 0.25, rng.uniform(0.16, 0.21), 2400, f_max=7000, strike=random_strike(rng))
    tool = plate_ir(rng, rng.uniform(430, 560), 0.12, 0.09, 3000, f_max=7000, strike=random_strike(rng))
    add_at(out, struck(sheet, rng.uniform(0.00040, 0.00058)), 0.0, 1.0)
    add_at(out, struck(tool, rng.uniform(0.0004, 0.0006)), rng.uniform(0.001, 0.004), rng.uniform(0.20, 0.32))
    add_at(out, thump(rng.uniform(135, 155), 90, 0.02, 0.022), 0.0, 0.45)
    return hull_tail(out, rng, 0.14, -20, f_hi=1800)


# --------------------------------------------------------------------------------------
# Porte coulissante : verrou et air comprimé, servomoteur, panneau sur son rail. Le mouvement dure DOOR_SECONDS.
# --------------------------------------------------------------------------------------
def servo(rng, speed, f_idle, f_full):
    """Servomoteur : engrènement riche en harmoniques dont la hauteur suit la vitesse (0 à 1), légèrement instable."""
    n = len(speed)
    f = (f_idle + (f_full - f_idle) * speed) * (1.0 + 0.010 * noise(n, rng, 8, 70, -0.5))
    phase = 2 * np.pi * np.cumsum(f) / SR
    out = np.zeros(n)
    for h in range(1, 15):
        out += h ** -0.75 * rng.lognormal(0.0, 0.3) / (1.0 + (h * f / 1100.0) ** 2) * np.sin(h * phase + rng.uniform(0, 6.283))
    out *= 1.0 + 0.22 * noise(n, rng, 15, 90, -0.3)               # charge irrégulière : ce n'est pas une note tenue
    return out / rms(out) * speed ** 0.7


def door_slide(rng, n, start, end, panel, f_idle, f_full):
    """Le panneau en mouvement entre start et end : servomoteur et roulement sur le rail, dans la tôle du panneau."""
    t = times(n)
    speed = smoothstep((t - start) / 0.09) * (1.0 - smoothstep((t - (end - 0.08)) / 0.08))
    motor = servo(rng, speed, f_idle, f_full)
    rolling = noise(n, rng, 120, 1800, -0.7) * (1.0 + 0.35 * noise(n, rng, 20, 60, 0.0)) * speed
    in_panel = convolve(rolling, panel, n)
    return 0.21 * motor + 0.20 * in_panel / rms(in_panel) * np.sqrt(np.mean(speed ** 2)) + 0.05 * rolling


def door_open(rng):
    """Le joint se décolle (air), le verrou lâche, le panneau file, butée amortie à la fin de la course."""
    n = count(0.95)
    out = np.zeros(n)
    panel = plate_ir(rng, 78, 0.35, 0.20, 1800, f_max=6000, aspect=0.6)
    latch = plate_ir(rng, 300, 0.18, 0.11, 3000, strike=(0.27, 0.38))
    add_at(out, struck(latch, 0.00040), 0.0, 0.55)
    add_at(out, struck(latch, 0.00050), 0.034, 0.38)
    add_at(out, thump(110, 70, 0.02, 0.03), 0.0, 0.40)
    k = count(0.24)
    t = times(k)
    air = closing_noise(k, rng, (600, 1200, 2400, 4800), np.exp(-t / 0.07))
    air = ts.filter_in_context(air, lambda f: highpass(f, 260, 2)) * raised_cosine(t / 0.010) * np.exp(-t / 0.055)
    add_at(out, unit_peak(air), 0.008, 0.52)
    out += door_slide(rng, n, 0.03, DOOR_SECONDS, panel, 85, 205)
    add_at(out, struck(panel, 0.0012), DOOR_SECONDS - 0.004, 0.60)
    add_at(out, thump(95, 64, 0.02, 0.035, 0.004), DOOR_SECONDS - 0.004, 0.40)
    return hull_tail(out, rng, 0.25, -18)


def door_close(rng):
    """Le panneau file, bute lourdement en fin de course, le joint se presse (air qui s'écrase), le verrou prend."""
    n = count(1.05)
    out = np.zeros(n)
    panel = plate_ir(rng, 78, 0.45, 0.30, 1800, f_max=6000, aspect=0.6)
    latch = plate_ir(rng, 270, 0.18, 0.12, 3000, strike=(0.27, 0.38))
    add_at(out, struck(latch, 0.00050), 0.0, 0.22)
    out += 0.9 * door_slide(rng, n, 0.0, DOOR_SECONDS, panel, 80, 180)
    add_at(out, struck(panel, 0.00060), DOOR_SECONDS - 0.002, 1.0)
    add_at(out, thump(105, 52, 0.03, 0.050), DOOR_SECONDS - 0.002, 0.70)
    k = count(0.22)
    t = times(k)
    air = closing_noise(k, rng, (400, 800, 1600, 3200), np.exp(-t / 0.06))
    air = ts.filter_in_context(air, lambda f: highpass(f, 220, 2)) * raised_cosine(t / 0.022) * np.exp(-t / 0.050)
    add_at(out, unit_peak(air), DOOR_SECONDS + 0.012, 0.40)
    add_at(out, struck(latch, 0.00040), DOOR_SECONDS + 0.105, 0.36)
    add_at(out, thump(120, 80, 0.02, 0.022), DOOR_SECONDS + 0.105, 0.22)
    return hull_tail(out, rng, 0.28, -17)


# --------------------------------------------------------------------------------------
# Bouton de panneau : même enfoncement, puis le relais qui colle (accepté) ou qui broute et retombe (refusé)
# --------------------------------------------------------------------------------------
def button_press(out, seed):
    """Enfoncement du poussoir : commun aux deux réponses."""
    rng = rng_for(seed)
    cap = plate_ir(rng, 390, 0.12, 0.060, 3000, f_max=7000, strike=(0.33, 0.41), ring=0.2)
    add_at(out, struck(cap, 0.00045), 0.0, 0.50)
    add_at(out, thump(210, 150, 0.01, 0.012, 0.002), 0.0, 0.34)


def button_accept(rng):
    """Clic, puis relais qui colle franchement : deux temps secs, le second plus clair et plus ferme."""
    out = np.zeros(count(0.32))
    button_press(out, "button.press")
    relay = plate_ir(rng, 340, 0.14, 0.070, 3000, f_max=7000, strike=(0.36, 0.44), ring=0.1)
    add_at(out, struck(relay, 0.00036), 0.062, 0.85)
    add_at(out, struck(relay, 0.00045), 0.0685, 0.28)              # rebond des contacts
    add_at(out, thump(190, 125, 0.015, 0.020, 0.002), 0.062, 0.50)
    return hull_tail(out, rng, 0.12, -20, f_lo=250)


def button_deny(rng):
    """Clic, puis relais qui broute au rythme du secteur sans coller, et retombe : sourd et descendant."""
    out = np.zeros(count(0.46))
    button_press(out, "button.press")
    relay = plate_ir(rng, 215, 0.16, 0.090, 1500, f_max=5000, strike=(0.29, 0.37), ring=0.2)
    t = 0.055
    while t < 0.205:                                               # armature qui bat 100 fois par seconde, puis faiblit
        add_at(out, struck(relay, rng.uniform(0.0007, 0.0009)), t, 0.40 * (0.35 + 0.65 * np.sin(np.pi * (t - 0.045) / 0.18)))
        t += 0.010 * rng.uniform(0.94, 1.06)
    add_at(out, struck(relay, 0.00065), 0.232, 0.75)
    add_at(out, thump(125, 72, 0.02, 0.030, 0.003), 0.232, 0.85)
    return hull_tail(out, rng, 0.14, -20, f_lo=150, f_hi=1400)


# --------------------------------------------------------------------------------------
# Outils tenus : une texture périodique par outil, découpée en variantes
# --------------------------------------------------------------------------------------
TEXTURE_SECONDS = 6.0
TOOL_SECONDS = 3 * TOOL_INTERVAL       # trois sons se recouvrent en permanence


def tool_window(n=None, interval=TOOL_INTERVAL):
    """Fenêtre d'AMPLITUDE d'un son d'outil. Sa puissance est un créneau d'un intervalle lissé par une cloche
    dissymétrique (montée plus rapide que la descente) : décalée d'un intervalle et sommée, elle vaut exactement 1."""
    step = count(interval)
    n = 3 * step if n is None else n
    u = (np.arange(n - step) + 0.5) / (n - step)
    bell = np.sin(np.pi * u ** 0.75) ** 2
    power = np.convolve(np.ones(step), bell / bell.sum())
    return np.sqrt(np.concatenate([power, np.zeros(n - len(power))]))


def welder_texture(n, rng):
    """Arc électrique : ronflement du poste (bandes à 100 Hz et harmoniques), souffle de l'arc haché par les courts-circuits
    du métal fondu (environ 75 par seconde, irréguliers), chacun avec son petit claquement grave ; grésillement discret."""
    f = freqs(n)
    hum = sum(db_to_gain(g) * shaped_noise(n, rng, np.exp(-0.5 * ((f - c) / (0.14 * c)) ** 2))
              for c, g in ((100.0, 0.0), (200.0, -1.0), (300.0, -5.0), (400.0, -8.0), (600.0, -12.0)))
    drops = np.zeros(n)                                            # courts-circuits : instants et forces
    t = 0.0
    while t < n / SR - 0.004:
        drops[count(t)] += min(rng.lognormal(0.0, 0.45), 4.0) * rng.choice((-1.0, 1.0))
        t += rng.gamma(3.0, 1.0 / 3.0) / 75.0
    pool = plate_ir(rng, 260, 0.05, 0.035, 3000, f_max=6000)       # le bain et la tôle, très amortis
    pops = np.fft.irfft(np.fft.rfft(drops) * np.fft.rfft(np.concatenate([struck(pool, 0.00040), np.zeros(n)])[:n]), n)
    k = np.arange(n) / SR
    gate = np.exp(-np.minimum(k, n / SR - k) / 0.0035)             # après chaque goutte, l'arc se rallume et souffle
    gate = np.fft.irfft(np.fft.rfft(np.minimum(np.abs(drops), 3.0)) * np.fft.rfft(gate), n)
    gate = np.maximum(gate, 0.0) / np.mean(gate)
    roar = shaped_noise(n, rng, tilt(f, -0.5) * highpass(f, 180, 2) * lowpass(f, 1500, 2)) * (0.6 + 0.4 * gate)
    sizzle = shaped_noise(n, rng, highpass(f, 1800, 2) * lowpass(f, 7500, 2) * bump(f, 3300, -7.0, 0.5)) * (0.25 + 0.75 * gate)
    layers = ((hum, -4.5), (pops, 0.0), (roar, -1.0), (sizzle, -7.5))
    return sum(db_to_gain(g) * x / rms(x) for x, g in layers)


def grinder_texture(n, rng):
    """Disque sur métal : la tôle râpée résonne (bruit de frottement dans la plaque), rugosité au rythme du disque, moteur
    chargé dessous. Continu et râpeux là où la soudeuse crépite."""
    f = freqs(n)
    slow = ts.lfo(n, rng, 0.4, 3.0, 0.7)
    rate, phase, _cycles = ts.integer_cycles(74.0 * (1.0 + 0.045 * slow + 0.03 * ts.lfo(n, rng, 5.0, 25.0, 0.3)))
    grit = 1.0 + 0.55 * np.cos(phase) + 0.20 * np.cos(2 * phase + 1.0)       # le disque n'est jamais parfaitement rond
    sheet = np.concatenate([plate_ir(rng, 165, 0.3, 0.075, 1500, f_max=6000, strike=(0.27, 0.36)), np.zeros(n)])[:n]
    rub = shaped_noise(n, rng, tilt(f, -0.35) * highpass(f, 250, 2) * lowpass(f, 2600, 2) * bump(f, 3200, -5.0, 0.5)) * grit
    ring = np.fft.irfft(np.fft.rfft(rub) * np.fft.rfft(sheet), n)
    bite = shaped_noise(n, rng, highpass(f, 700, 2) * lowpass(f, 2100, 3)) * grit * (1.0 + 0.15 * slow)
    motor = np.zeros(n)
    for h, g in ((1, -2.0), (2, 0.0), (3, -3.0), (4, -6.0), (5, -9.0), (6, -11.0), (8, -14.0)):
        wander = 0.35 * np.pi * h * ts.lfo(n, rng, 2.0, 14.0, 0.4)           # phase instable : pas de note tenue
        motor += db_to_gain(g) * np.sin(h * phase + wander + rng.uniform(0, 6.283))
    spark = shaped_noise(n, rng, highpass(f, 5000, 2) * lowpass(f, 9000, 2)) * grit
    layers = ((ring, 0.0), (bite, -7.0), (motor, -4.0), (spark, -22.0))
    return sum(db_to_gain(g) * x / rms(x) for x, g in layers)


def tool_takes(texture, files):
    """Découpe une texture d'outil en variantes prêtes à se recouvrir."""
    stride, n = len(texture) // len(files), count(TOOL_SECONDS)
    return {f: texture[i * stride:i * stride + n] * tool_window() for i, f in enumerate(files)}


TEXTURES = {"ship_welder": welder_texture, "ship_grinder": grinder_texture}


def tool_texture(name, lufs, build=None):
    """Texture d'outil au niveau voulu (sonie tenue), pointes arrondies ; `build` : une texture hors de ce lot."""
    n = count(TEXTURE_SECONDS)
    x = (build or TEXTURES[name])(n, rng_for(name))
    x /= rms(x)
    x = 3.2 * np.tanh(x / 3.2)
    return x * float(db_to_gain(lufs - ts.loudness_lufs(x, circular=True)))


# --------------------------------------------------------------------------------------
# Armes
# --------------------------------------------------------------------------------------
def gatling_shot(rng):
    """Un coup : claquement de bouche bref, souffle qui se referme aussitôt, coup au ventre, culasse d'acier derrière."""
    n = count(0.42)
    t = times(n)
    out = np.zeros(n)
    blast = (1.0 - t / 0.0016) * np.exp(-t / 0.0011) * raised_cosine(t / 0.0003)     # onde de bouche
    blast = signal.sosfilt(signal.butter(2, 5200, "low", fs=SR, output="sos"), blast)
    add_at(out, unit_peak(blast), 0.0, 0.80)
    gas = closing_noise(n, rng, (220, 440, 880, 1760, 3520, 7040), np.exp(-t / rng.uniform(0.022, 0.029)))
    add_at(out, unit_peak(gas * raised_cosine(t / 0.0012) * np.exp(-t / rng.uniform(0.024, 0.030))), 0.0, 0.95)
    add_at(out, thump(rng.uniform(165, 185), rng.uniform(56, 64), 0.022, 0.030, 0.0015), 0.0, 0.52)
    barrel = plate_ir(rng, rng.uniform(235, 262), 0.2, 0.11, 3000, f_max=7000, strike=random_strike(rng), ring=0.15)
    add_at(out, struck(barrel, 0.00040), rng.uniform(0.010, 0.014), 0.34)
    add_at(out, struck(barrel, 0.00050), rng.uniform(0.050, 0.062), 0.20)              # retour de culasse
    return hull_tail(soft_clip(out, 2.2), rng, 0.22, -17, f_lo=120, f_hi=1800)


def missile_launch(rng):
    """Mise à feu dans le tube (choc et souffle), puis le moteur-fusée qui part et s'éloigne : il baisse et s'assombrit."""
    n = count(1.9)
    t = times(n)
    out = np.zeros(n)
    clamp = plate_ir(rng, rng.uniform(170, 200), 0.3, 0.18, 2800, strike=random_strike(rng))
    add_at(out, struck(clamp, 0.00045), 0.0, 0.42)
    fire = 0.022
    add_at(out, thump(rng.uniform(125, 140), 43, 0.06, 0.11, 0.006), fire, 0.62)
    tube = sum(a * np.sin(2 * np.pi * f * t + p) * np.exp(-t / tau)                   # tube fermé d'un côté : rangs impairs
               for f, a, tau, p in ((88, 1.0, 0.07, 0.0), (266, 0.5, 0.045, 1.0), (441, 0.3, 0.030, 2.0)))
    add_at(out, unit_peak(tube * raised_cosine(t / 0.004)), fire, 0.35)
    ts_away = np.maximum(t - fire, 0.0)
    distance = 8.0 + 50.0 * ts_away + 150.0 * ts_away ** 2                         # 50 m/s puis 300 m/s² (BlockDefinitions)
    near = (8.0 / distance) ** 0.60
    opening = near ** 0.6
    jet = closing_noise(n, rng, (160, 320, 640, 1280, 2560, 5120), opening)
    jet *= raised_cosine(ts_away / 0.070) * near * (1.0 + 0.18 * noise(n, rng, 4, 22, -0.3))
    add_at(out, unit_peak(jet), 0.0, 0.95)
    m = max(n, count(2.0))
    crackle = ts.crackle_layer(m, rng, 110.0)[0][:n]
    crackle = ts.filter_in_context(crackle, lambda f: lowpass(f, 3800, 2))
    add_at(out, unit_peak(crackle * raised_cosine(ts_away / 0.05) * near ** 1.5), 0.0, 0.30)
    roar = noise(n, rng, 45, 260, -1.0) * raised_cosine(ts_away / 0.05) * near ** 0.8
    add_at(out, unit_peak(roar), 0.0, 0.60)
    return hull_tail(soft_clip(out, 1.7), rng, 0.4, -20, f_lo=100, f_hi=1500)


# --------------------------------------------------------------------------------------
# Catalogue
# --------------------------------------------------------------------------------------
# lufs : sonie momentanée maximale d'un son bref ; sonie tenue (sons enchaînés au rythme du jeu) d'un outil
Sound = namedtuple("Sound", "variants seconds lufs build")
SOUNDS = {
    "metal_place": Sound(4, 0.38, -21.0, metal_place),
    "metal_break": Sound(4, 0.60, -19.5, metal_break),
    "metal_step": Sound(5, 0.26, -26.0, metal_step),
    "metal_hit": Sound(4, 0.19, -25.0, metal_hit),
    "door_open": Sound(1, 0.70, -22.0, door_open),
    "door_close": Sound(1, 0.80, -21.0, door_close),
    "button_accept": Sound(1, 0.24, -27.0, button_accept),
    "button_deny": Sound(1, 0.38, -26.0, button_deny),
    "ship_welder": Sound(5, TOOL_SECONDS, -22.0, None),
    "ship_grinder": Sound(5, TOOL_SECONDS, -21.0, None),
    "gatling_shot": Sound(5, 0.30, -19.0, gatling_shot),
    "missile_launch": Sound(3, 1.60, -16.5, missile_launch),
}
TOOLS = tuple(TEXTURES)


def files_of(name):
    """Fichiers d'un son : nom seul s'il n'a qu'un enregistrement, nom_1, nom_2… sinon."""
    k = SOUNDS[name].variants
    return (name,) if k == 1 else tuple("%s_%d" % (name, i + 1) for i in range(k))


FILES = tuple(f for name in SOUNDS for f in files_of(name))


def sound_of(filename):
    return next(name for name in SOUNDS if filename in files_of(name))


def expected_samples(filename):
    return count(SOUNDS[sound_of(filename)].seconds)


# --------------------------------------------------------------------------------------
# Niveau, bords, rendu
# --------------------------------------------------------------------------------------
def momentary_lufs(x):
    """Sonie momentanée maximale (fenêtre de 400 ms au pas de 5 ms), le son entouré de silence : pour les sons brefs."""
    pad = np.zeros(count(MOMENTARY))
    y2 = ts.k_weight(np.concatenate([pad, x, pad])) ** 2
    cs = np.concatenate([[0.0], np.cumsum(y2)])
    a = np.arange(0, len(y2) - len(pad) + 1, count(0.005))
    return float(-0.691 + 10.0 * np.log10(np.max(cs[a + len(pad)] - cs[a]) / len(pad) + 1e-20))


def trimmed(x, n):
    """Met un son bref à sa longueur : grave inutile ôté, silence d'entrée, bords fondus jusqu'à zéro."""
    y = signal.sosfilt(signal.butter(2, 32, "high", fs=SR, output="sos"), x)
    out = np.zeros(n)
    add_at(out, y, PRE_ROLL)
    k = count(0.0008)
    a = count(PRE_ROLL)
    out[a:a + k] *= raised_cosine(np.arange(k) / k)
    fade = max(count(0.02), n // 4)
    out[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)
    return out


def leveled(x, lufs):
    """Amène un son bref à sa sonie, sous le limiteur."""
    scale = float(db_to_gain(lufs - momentary_lufs(x)))
    for _ in range(6):
        y = x * scale
        y = y * ts.limiter_gain(y, LIMIT_DBFS, window=0.004)
        scale *= float(db_to_gain(lufs - momentary_lufs(y)))
    y = x * scale
    return y * ts.limiter_gain(y, LIMIT_DBFS, window=0.004)


def synthesize(names=None):
    """{fichier: signal avant encodage} pour les sons demandés (tous par défaut)."""
    out = {}
    for name in names or SOUNDS:
        s = SOUNDS[name]
        n = count(s.seconds)
        if name in TOOLS:
            out.update(tool_takes(tool_texture(name, s.lufs), files_of(name)))
        else:
            for filename in files_of(name):
                out[filename] = leveled(trimmed(s.build(rng_for(filename)), n), s.lufs)
    return out


def write_ogg(x, path):
    """Encode, relit et refuse un son hors normes ; rend le signal décodé."""
    ts.encode_ogg(x, path)
    y = ts.decode(path)
    peak = float(gain_to_db(np.max(np.abs(y))))
    if y.ndim != 1 or len(y) != len(x):
        raise SystemExit("%s : %s échantillons décodés au lieu de %d" % (path, y.shape, len(x)))
    if peak > PEAK_CEILING_DBFS:
        raise SystemExit("%s : pic décodé %.2f dBFS > %.1f" % (path, peak, PEAK_CEILING_DBFS))
    return y


def render(folder, names=None):
    """Synthèse et encodage dans `folder` ; rend {fichier: signal décodé}."""
    os.makedirs(folder, exist_ok=True)
    return {f: write_ogg(x, os.path.join(folder, f + ".ogg")) for f, x in synthesize(names).items()}


# --------------------------------------------------------------------------------------
# Enchaînements de jeu, montés à partir des .ogg décodés
# --------------------------------------------------------------------------------------
def pick_from(files, k, rng, repeats=False):
    """k fichiers tirés au hasard ; repeats=False : jamais deux fois de suite le même."""
    out = []
    while len(out) < k:
        f = files[int(rng.integers(0, len(files)))]
        if repeats or not out or f != out[-1] or len(files) == 1:
            out.append(f)
    return out


def picks(name, k, rng, repeats=True):
    """k variantes tirées comme le jeu (au hasard, répétitions possibles)."""
    return pick_from(files_of(name), k, rng, repeats)


def repeated(name, k, interval, rng, jitter=0.02):
    """k déclenchements réguliers, chacun retardé de 0 à `jitter` s (le moteur audio démarre un son par paquets)."""
    return [(i * interval + rng.uniform(0, jitter), f, 1.0) for i, f in enumerate(picks(name, k, rng))]


def grinding(removals):
    """Meuleuse à main pendant 2 s, puis le bloc disparaît (son de `removals`), une fois par son donné."""
    rng, events = rng_for("situation.grinding"), []
    for i, f in enumerate(removals):
        start = 3.0 * i
        events += [(start + t, g, 1.0) for t, g, _gain in repeated("ship_grinder", 10, TOOL_INTERVAL, rng)]
        events.append((start + 10 * TOOL_INTERVAL, f, 1.0))
    return events


def situations():
    """{son: [(instant, fichier, gain)]} : ce que l'on entend vraiment en jeu."""
    out = {}
    rng = rng_for("situation")
    # pose : cinq blocs à la suite (Minecraft répète la pose tous les 4 ticks), puis un dernier plus tard
    at = [0.0, 0.2, 0.4, 0.6, 0.8, 1.45]
    out["metal_place"] = [(t, f, 1.0) for t, f in zip(at, picks("metal_place", 6, rng, False))]
    # casse : un bloc de métal ne part qu'à la meuleuse, et c'est à ce moment-là qu'on entend ce son. Les deux tirages de
    # frappes ne servent plus, mais restent : sans eux, les enchaînements suivants, déjà écoutés, changeraient
    for _ in range(2):
        picks("metal_hit", 6, rng, False)
    out["metal_break"] = grinding(picks("metal_break", 2, rng, False))
    # pas : huit pas à la marche (un pas tous les 1,67 bloc à 4,3 blocs/s, déclenché sur un tick)
    out["metal_step"] = [(round(i * 0.386 / TICK) * TICK, f, 1.0) for i, f in enumerate(picks("metal_step", 8, rng, False))]
    out["metal_hit"] = [(0.2 * i, f, 1.0) for i, f in enumerate(picks("metal_hit", 10, rng, False))]
    # porte : ouverture, on passe, fermeture ; la fermeture seule est donnée deux fois pour bien l'écouter
    out["door_open"] = [(0.0, "door_open", 1.0), (1.8, "door_close", 1.0)]
    out["door_close"] = [(0.0, "door_close", 1.0), (1.5, "door_close", 1.0)]
    # boutons : la porte part au tick suivant ; refus insistant
    out["button_accept"] = [(0.0, "button_accept", 1.0), (TICK, "door_open", 1.0), (1.8, "button_accept", 1.0),
                            (1.8 + TICK, "door_close", 1.0)]
    out["button_deny"] = [(0.0, "button_deny", 1.0), (0.65, "button_deny", 1.0), (1.15, "button_deny", 1.0)]
    for name in TOOLS:
        out[name] = repeated(name, 10, TOOL_INTERVAL, rng)
    out["gatling_shot"] = repeated("gatling_shot", 10, SHOT_INTERVAL, rng)
    out["missile_launch"] = [(i * 1.0, f, 1.0) for i, f in enumerate(picks("missile_launch", 3, rng, False))]
    return out


def mixdown(events, decoded):
    """Mélange un enchaînement ; limiteur seulement si la somme dépasse le plafond."""
    end = max(t + len(decoded[f]) / SR for t, f, _g in events)
    out = np.zeros(count(end) + count(0.05))
    for t, f, g in events:
        add_at(out, decoded[f], t, g)
    return out * ts.limiter_gain(out, LIMIT_DBFS)


def render_situations(folder, decoded):
    os.makedirs(folder, exist_ok=True)
    return {name: write_ogg(mixdown(events, decoded), os.path.join(folder, name + ".ogg"))
            for name, events in situations().items()}


# --------------------------------------------------------------------------------------
# Mesures : ce que l'oreille jugerait, en chiffres
# --------------------------------------------------------------------------------------
BANDS = (("grave", 20.0, 250.0), ("médium", 250.0, 2000.0), ("dur", 2000.0, 5000.0), ("air", 5000.0, 20000.0))


def band_shares(x):
    """Part (0 à 1) de l'énergie pondérée K (celle de la sonie) dans chaque bande : l'oreille, pas le voltmètre."""
    y = ts.k_weight(np.concatenate([x, np.zeros(count(0.1))]))
    f = freqs(len(y))
    p = np.abs(np.fft.rfft(y)) ** 2
    return {k: float(p[(f >= lo) & (f < hi)].sum() / p.sum()) for k, lo, hi in BANDS}


def envelope(x, frame=0.010, hop=0.002):
    """Niveau RMS glissant (linéaire)."""
    k, h = count(frame), count(hop)
    cs = np.concatenate([[0.0], np.cumsum(np.concatenate([x, np.zeros(k)]) ** 2)])
    a = np.arange(0, len(x), h)
    return np.sqrt(np.maximum(cs[a + k] - cs[a], 0.0) / k)


def fall_time(x, drop_db=20.0):
    """Durée (s) entre la crête d'enveloppe et le dernier instant à moins de drop_db sous elle : résonance perçue."""
    e = envelope(x)
    i = int(np.argmax(e))
    return float((np.nonzero(e >= e[i] * db_to_gain(-drop_db))[0][-1] - i) * 0.002)


def band_levels(x, frame=0.02, per_octave=3):
    """Image grossière du son : niveau (dB, plancher 50 dB sous la crête) par tiers d'octave et par trame de 20 ms."""
    k = count(frame)
    m = int(np.ceil(len(x) / k))
    w = np.hanning(2 * k)
    y = np.concatenate([np.zeros(k // 2), x, np.zeros(3 * k)])
    p = np.stack([np.abs(np.fft.rfft(y[i * k:i * k + 2 * k] * w)) ** 2 for i in range(m)])
    f = np.fft.rfftfreq(2 * k, 1.0 / SR)
    centers = 100.0 * 2.0 ** (np.arange(0, 6 * per_octave + 1) / per_octave)
    e = np.stack([p[:, (f >= c * 2 ** (-0.5 / per_octave)) & (f < c * 2 ** (0.5 / per_octave) + 25.0)].sum(1) for c in centers])
    db = 10.0 * np.log10(e + 1e-20)
    return np.maximum(db, db.max() - 50.0)


def variant_distance(a, b):
    """(écart moyen en dB entre deux images de band_levels, corrélation maximale des formes d'onde)."""
    n = min(len(a), len(b))
    corr = np.max(np.abs(signal.fftconvolve(a, b[::-1]))) / np.sqrt(np.sum(a * a) * np.sum(b * b))
    return float(np.mean(np.abs(band_levels(a[:n]) - band_levels(b[:n])))), float(corr)


def repeat_ripple(x, interval, skip):
    """Battement d'un son répété : profondeur (dB, crête à creux) de la composante de l'enveloppe au rythme de répétition,
    et creux le plus profond (dB sous la médiane, trames de 40 ms), hors établissement et extinction (skip s)."""
    e = envelope(x, 0.040, 0.002)
    e = e[round(skip / 0.002):len(e) - round((skip + 0.04) / 0.002)]
    p = e ** 2
    k = int(len(p) // round(interval / 0.002)) * round(interval / 0.002)
    t = np.arange(k) * 0.002
    m = 2.0 * abs(np.mean(p[:k] * np.exp(-2j * np.pi * t / interval))) / np.mean(p[:k])
    return float(10.0 * np.log10((1.0 + m) / max(1.0 - m, 1e-3))), float(gain_to_db(e.min() / np.median(e)))


def steady_part(name, x):
    """Partie établie d'un enchaînement d'outil (les trois sons se recouvrent)."""
    return x[count(TOOL_SECONDS):-count(TOOL_SECONDS)]


def report(say, decoded, scenes):
    say("%-18s %5s %7s %8s %6s %7s %6s %6s %6s  %s" % (
        "fichier", "durée", "LUFS", "pic dBFS", "-20 dB", "grave", "médium", "dur", "air", "variante la plus proche : écart / corrélation"))
    for name in SOUNDS:
        group = files_of(name)
        for f in group:
            x = decoded[f]
            b = band_shares(x)
            near = min((variant_distance(x, decoded[g]) for g in group if g != f), default=None)
            say("%-18s %4.2fs %7.1f %8.1f %5.0fms %6.0f%% %5.0f%% %5.0f%% %5.0f%%  %s" % (
                f, len(x) / SR, momentary_lufs(x), gain_to_db(np.max(np.abs(x))), 1000 * fall_time(x),
                *(100 * b[k] for k, _lo, _hi in BANDS), "" if near is None else "%.1f dB / %.2f" % near))
    for name, x in scenes.items():
        extra = ""
        if name in TOOLS or name == "gatling_shot":
            ripple, hole = repeat_ripple(x, TOOL_INTERVAL, TOOL_SECONDS)
            extra = "battement à %.0f Hz %.1f dB, creux %.1f dB" % (1 / TOOL_INTERVAL, ripple, hole)
            if name in TOOLS:
                extra += ", sonie tenue %.1f LUFS" % ts.loudness_lufs(steady_part(name, x))
        say("en situation %-16s %4.2fs  momentanée max %.1f LUFS, pic %.1f dBFS %s" % (
            name, len(x) / SR, momentary_lufs(x), gain_to_db(np.max(np.abs(x))), extra))


def spectrogram_png(x, path, title=""):
    """Spectrogramme lisible pour des sons très brefs : fréquence logarithmique (40 Hz – 16 kHz), 70 dB, enveloppe dessous."""
    from PIL import Image, ImageDraw
    width, height, low = 460, 300, 46
    win = 2048
    y = np.concatenate([np.zeros(win // 2), x, np.zeros(win)])
    starts = np.linspace(0, len(x) - 1, width).astype(int)
    w = signal.windows.gaussian(win, win / 9.0)
    p = np.stack([np.abs(np.fft.rfft(y[a:a + win] * w)) for a in starts], 1)
    f = 40.0 * (16000.0 / 40.0) ** (np.arange(height)[::-1] / (height - 1))
    img = gain_to_db(p[np.minimum(np.round(f * win / SR).astype(int), win // 2)] / p.max())
    v = np.clip(1.0 + img / 70.0, 0.0, 1.0)
    rgb = np.stack([np.interp(v, (0, .35, .65, .85, 1), c) for c in
                    ((8, 60, 200, 250, 255), (10, 25, 60, 160, 250), (20, 95, 70, 40, 200))], -1)
    canvas = Image.new("RGB", (width + 44, height + low + 20), (18, 20, 24))
    canvas.paste(Image.fromarray(rgb.astype(np.uint8)), (40, 18))
    d = ImageDraw.Draw(canvas)
    d.text((42, 3), "%s  %.2f s" % (title, len(x) / SR), fill=(230, 230, 230))
    for hz in (50, 100, 250, 500, 1000, 2000, 5000, 10000):
        row = 18 + round((height - 1) * (1.0 - np.log(hz / 40.0) / np.log(400.0)))
        d.line((36, row, 40, row), fill=(200, 200, 200))
        d.text((2, row - 6), "%gk" % (hz / 1000) if hz >= 1000 else str(hz), fill=(170, 170, 170))
    for tenth in range(1, int(len(x) / SR / 0.1) + 1):
        col = 40 + round(tenth * 0.1 * SR / len(x) * width)
        d.line((col, 18 + height, col, 22 + height), fill=(200, 200, 200))
    mid = 18 + height + low // 2 + 2
    for i, (a, b) in enumerate(zip(starts, np.append(starts[1:], len(x)))):
        seg = x[a:max(b, a + 1)]
        d.line((40 + i, mid - seg.max() * 20, 40 + i, mid - seg.min() * 20), fill=(120, 190, 230))
    canvas.save(path)


# --------------------------------------------------------------------------------------
# Page d'écoute
# --------------------------------------------------------------------------------------
# (titre de famille, [(son, nom affiché, quand on l'entend, ce que joue « en situation »)])
REDONE = "Refait en trois styles dans la page du lot 1 bis."
PAGE_ROWS = (
    ("Bloc de métal", (
        ("metal_place", "Pose", "Tu poses un bloc de métal.", "six blocs posés à la suite"),
        ("metal_break", "Casse", "La meuleuse finit de démonter le bloc : il disparaît. " + REDONE,
         "meuleuse, puis le bloc part, deux fois"),
        ("metal_step", "Pas", "Tu marches sur une coque ou un plancher.", "huit pas à la marche"),
        ("metal_hit", "Frappe", "Tu tapes le bloc, main ou objet. En survie, il ne casse jamais ainsi. " + REDONE,
         "deux secondes, bouton tenu"))),
    ("Porte coulissante", (
        ("door_open", "Ouverture", "Le verrou lâche, l'air s'échappe, le panneau file.", "ouverture, passage, fermeture"),
        ("door_close", "Fermeture", "Le panneau bute, le joint se presse, le verrou prend.", "deux fermetures"))),
    ("Bouton de panneau", (
        ("button_accept", "Accepté", "Le relais colle : l'action part.", "bouton puis porte, à l'aller et au retour"),
        ("button_deny", "Refusé", "Pas le droit, ou pas de courant : le relais retombe.", "trois essais d'affilée"))),
    ("Outils de vaisseau", (
        ("ship_welder", "Soudeuse", "La soudeuse travaille sur un bloc.", "deux secondes de soudure"),
        ("ship_grinder", "Meuleuse", "La meuleuse attaque un bloc.", "deux secondes de meulage"))),
    ("Armes", (
        ("gatling_shot", "Tir de gatling", "Une gatling ou sa tourelle tire. " + REDONE, "deux secondes de rafale"),
        ("missile_launch", "Tir de missile", "Un missile quitte son tube et s'éloigne.", "trois missiles, un par seconde"))),
)

PAGE_HTML = """<!DOCTYPE html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>SpaceCraft : @TITLE@</title>
<style>
:root { color-scheme: dark; --bg: #14171a; --line: #2b3137; --text: #e4e7e9; --dim: #98a2aa; --key: #242a2f;
  --key-hi: #303840; --on: #e59a3c; --on-text: #17120a; }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--text); font: 16px/1.45 "Segoe UI", system-ui, sans-serif; }
main, .bar > div { max-width: 60rem; margin: 0 auto; padding: 0 1.25rem; }
main { padding-top: 2rem; padding-bottom: 4rem; }
h1 { font-size: 1.6rem; font-weight: 600; margin: 0 0 .4rem; }
p { margin: 0; color: var(--dim); max-width: 44rem; }
h2 { font-size: 1.05rem; font-weight: 600; margin: 2.4rem 0 .3rem; }
h2 + p { margin-bottom: .8rem; }
.bar { position: sticky; top: 0; background: var(--bg); border-bottom: 1px solid var(--line); z-index: 1; }
.bar > div { display: flex; align-items: center; gap: .9rem; padding-top: .7rem; padding-bottom: .7rem; }
.bar input { flex: 0 1 16rem; accent-color: var(--on); }
.bar output { width: 3.2rem; color: var(--dim); font-variant-numeric: tabular-nums; }
.bar .stop { margin-left: auto; }
.row { display: grid; grid-template-columns: minmax(12rem, 1fr) auto 13.5rem; gap: .5rem 1.25rem; align-items: center;
  padding: .8rem 0; border-top: 1px solid var(--line); }
.row h3 { font-size: 1rem; font-weight: 600; margin: 0; }
.row p { font-size: .9rem; }
.takes { display: flex; gap: .4rem; justify-content: flex-end; }
.scenes { display: grid; gap: .4rem; }
button { font: inherit; color: var(--text); background: var(--key); border: 1px solid var(--line); border-radius: 4px;
  min-height: 2.75rem; padding: .3rem .8rem; cursor: pointer; }
button:hover { background: var(--key-hi); }
button:focus-visible, input:focus-visible { outline: 2px solid var(--on); outline-offset: 2px; }
.takes button { min-width: 2.75rem; }
.scene { width: 100%; text-align: left; line-height: 1.2; }
.scene small { display: block; color: var(--dim); font-size: .8rem; }
button.on { background: var(--on); border-color: var(--on); color: var(--on-text); }
button.on small { color: inherit; }
#error { color: #f0a08c; }
@media (max-width: 46rem) {
  .row { grid-template-columns: 1fr; }
  .takes { justify-content: flex-start; flex-wrap: wrap; }
}
</style>
</head>
<body>
<div class="bar"><div>
<label for="volume">Volume</label>
<input id="volume" type="range" min="0" max="100" value="@VOLUME@">
<output id="level" for="volume">@VOLUME@ %</output>
<button class="stop" id="stop" type="button">Tout arrêter</button>
</div></div>
<main>
<h1>@TITLE@</h1>
<p>@INTRO@</p>
<p id="error" role="alert"></p>
@ROWS@
</main>
<script>
const CLIPS = @CLIPS@;
const slider = document.getElementById("volume"), level = document.getElementById("level");
const playing = new Map();
const decoded = new Map();
let ctx, master;
function gain() { return Math.pow(slider.value / 100, 2); }
function audio() {
  if (!ctx) {
    ctx = new AudioContext();
    master = ctx.createGain();
    master.gain.value = gain();
    master.connect(ctx.destination);
  }
  ctx.resume();
  return ctx;
}
function load(id) {
  if (!decoded.has(id)) {
    const raw = Uint8Array.from(atob(CLIPS[id]), c => c.charCodeAt(0));
    decoded.set(id, audio().decodeAudioData(raw.buffer));
  }
  return decoded.get(id);
}
function halt(button) {
  const source = playing.get(button);
  if (source) { source.onended = null; source.stop(); }
  playing.delete(button);
  button.classList.remove("on");
}
function haltAll() { for (const button of [...playing.keys()]) halt(button); }
async function play(button) {
  try {
    audio();
    const buffer = await load(button.dataset.clip);
    haltAll();
    const source = ctx.createBufferSource();
    source.buffer = buffer;
    source.connect(master);
    source.onended = () => halt(button);
    playing.set(button, source);
    button.classList.add("on");
    source.start();
  } catch (e) {
    document.getElementById("error").textContent = "Lecture impossible dans ce navigateur (" + e.message + "). Essaie Firefox, Chrome ou Edge.";
  }
}
slider.addEventListener("input", () => {
  level.textContent = slider.value + " %";
  if (master) master.gain.setTargetAtTime(gain(), ctx.currentTime, 0.02);
});
document.addEventListener("click", e => {
  const button = e.target.closest("button[data-clip]");
  if (!button) return;
  if (button.classList.contains("scene") && playing.has(button)) halt(button); else play(button);
});
document.getElementById("stop").addEventListener("click", haltAll);
document.addEventListener("keydown", e => { if (e.key === "Escape") haltAll(); });
</script>
</body>
</html>
"""


# takes : [(texte, fichier)] ; scenes : [(titre, détail, fichier)]
Row = namedtuple("Row", "label when takes scenes")


def write_page(path, folder, title, intro, families, volume):
    """Page d'écoute autonome. families : [(titre, phrase ou "", [Row])] ; les fichiers sont pris dans `folder` et
    embarqués en base64."""
    clips, out = {}, []

    def button(clip, attributes, inner):
        with open(os.path.join(folder, *clip.split("/")) + ".ogg", "rb") as fh:
            clips[clip] = base64.b64encode(fh.read()).decode("ascii")
        return '<button type="button" data-clip="%s"%s>%s</button>' % (clip, attributes, inner)

    for family, note, rows in families:
        out.append("<h2>%s</h2>" % html.escape(family) + ("<p>%s</p>" % html.escape(note) if note else ""))
        for row in rows:
            takes = "".join(button(clip, ' aria-label="%s"' % html.escape("%s, %s, %s" % (family, row.label, text)),
                                   html.escape(text)) for text, clip in row.takes)
            scenes = "".join(button(clip, ' class="scene"', "%s<small>%s</small>" % (html.escape(name), html.escape(detail)))
                             for name, detail, clip in row.scenes)
            out.append('<div class="row"><div><h3>%s</h3><p>%s</p></div><div class="takes">%s</div>'
                       '<div class="scenes">%s</div></div>' % (html.escape(row.label), html.escape(row.when), takes, scenes))
    text = PAGE_HTML
    for key, value in (("TITLE", html.escape(title)), ("INTRO", html.escape(intro)), ("VOLUME", str(volume)),
                       ("ROWS", "\n".join(out)), ("CLIPS", json.dumps(clips))):
        text = text.replace("@%s@" % key, value)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    return os.path.getsize(path)


def write_lot1_page(path, folder):
    families = []
    for family, sounds in PAGE_ROWS:
        rows = []
        for name, label, when, scene in sounds:
            takes = [("Écouter" if SOUNDS[name].variants == 1 else str(i + 1), f) for i, f in enumerate(files_of(name))]
            rows.append(Row(label, when, takes, [("En situation", scene, SITUATION + "/" + name)]))
        families.append((family, "", rows))
    return write_page(path, folder, "Sons des blocs, lot 1",
                      "Les numéros sont des enregistrements différents du même son : le jeu en tire un au hasard à chaque "
                      "fois. « En situation » joue l'enchaînement tel qu'il se produit en jeu. Rien n'est encore installé "
                      "dans le mod.", families, 35)


# --------------------------------------------------------------------------------------
# Programme
# --------------------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Génère les sons des blocs, lot 1 (synthèse pure, graine fixe).")
    ap.add_argument("--out", default=DEFAULT_OUT, help="dossier des .ogg (défaut : build/sound_previews/blocs)")
    ap.add_argument("--previews", default=DEFAULT_PREVIEWS, help="dossier de la page d'écoute (défaut : build/sound_previews)")
    ap.add_argument("--no-previews", action="store_true", help="ne pas écrire la page d'écoute")
    ap.add_argument("--spectrograms", metavar="DOSSIER", help="écrire aussi un spectrogramme PNG par son")
    ap.add_argument("--quiet", action="store_true", help="n'afficher que les erreurs")
    args = ap.parse_args(argv)
    say = (lambda *a: None) if args.quiet else print

    decoded = render(args.out)
    scenes = render_situations(os.path.join(args.out, SITUATION), decoded)
    say("Sons : %s" % args.out)
    report(say, decoded, scenes)
    if not args.no_previews:
        os.makedirs(args.previews, exist_ok=True)
        path = os.path.join(args.previews, PAGE)
        say("Page d'écoute : %s (%.2f Mo)" % (path, write_lot1_page(path, args.out) / 1e6))
    if args.spectrograms:
        os.makedirs(args.spectrograms, exist_ok=True)
        for f, x in decoded.items():
            spectrogram_png(x, os.path.join(args.spectrograms, f + ".png"), f)
        for f, x in scenes.items():
            spectrogram_png(x, os.path.join(args.spectrograms, "situation_%s.png" % f), "situation " + f)
        say("Spectrogrammes : %s" % args.spectrograms)
    return 0


if __name__ == "__main__":
    sys.exit(main())
