#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons des blocs, lot 2 : les 22 sons qui restaient au tableau de docs/BLOCK_SOUNDS_DESIGN.md, quatre sons que le jeu joue aussi et
que le tableau oubliait (choc de vaisseau, peinture, clic d'écran, bouteille vidée), les portes de hangar et la gatling
lointaine. Lot d'ÉCOUTE : tout va dans build/sound_previews/, rien dans les ressources du mod.

Goût du joueur, tiré de ses choix au lot 1 bis : lourd, grave, mat, résonance courte ; rien qui tinte, rien d'aigu, rien qui se
répète à l'identique. Deux styles A et B seulement là où le doute est réel : pose et démontage de l'armure lourde, explosion,
réacteur.

  armure lourde   plaque deux fois plus basse que le métal courant (premier mode vers 52 Hz au lieu de 100), choc plus mou,
                  bascule plus lente ; un broiement bref entre 150 et 600 Hz la rend reconnaissable sur de petits haut-parleurs.
  vitre blindée   verre feuilleté : modes hauts (200 Hz et plus) mais amortis d'autant plus qu'ils sont hauts, par le plastique
                  collé entre les feuilles. Cela donne un « toc » épais, jamais un tintement.

« En situation » : chaque son est joué au volume que lui donnera le jeu, à la distance dite (block_sounds_plan.heard).

Synthèse pure à graine fixe, mêmes formats que les lots 1 et 1 bis, dont ce script reprend les briques.

Usage    : python -I -X utf8 tools/block_sounds_lot2.py [--out DOSSIER] [--previews DOSSIER] [--spectrograms DOSSIER]
                  [--only NOM ...] [--quiet]
Tests    : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds_lot2.py
"""
import argparse
import os
import sys
import tempfile
from collections import namedtuple

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import numpy as np  # noqa: E402
from scipy import signal  # noqa: E402

import block_sounds as bs  # noqa: E402
import block_sounds_lot1b as lot1b  # noqa: E402
import block_sounds_plan as plan  # noqa: E402
import thruster_sounds as ts  # noqa: E402
from block_sounds import SITUATION, TICK, add_at, burst, closing_noise, contact, convolve, count, grains, hull_tail, \
    noise, plate_ir, random_strike, struck, thump, times, unit_peak  # noqa: E402
from block_sounds_lot1b import centroid, jitter_db, muzzle_blast, saturate, space_ir, swap, with_space  # noqa: E402
from thruster_sounds import SR, db_to_gain, freqs, gain_to_db, highpass, lowpass, raised_cosine, rms, shaped_noise, \
    smoothstep, tilt  # noqa: E402

DEFAULT_OUT = os.path.join(ts.DEFAULT_PREVIEWS, "blocs_lot2")
PAGE = "ecoute_blocs_lot2.html"
HANGAR_SECONDS = 24 * TICK             # ancienne porte de hangar : 3 phases de 8 ticks (PressureSettings.hangarDoorPhaseTicks)
QUARTER = 2 * TICK                     # porte à caisson : un quart de case tous les 2 ticks (hangarShutterStepTicks)
SHUTTER_START = 8 * TICK               # le départ couvre une case
SHUTTER_LOOP = 32 * TICK               # la boucle, quatre cases


def rng_for(name):
    return bs.rng_for("lot2." + name)


SMALL_SPEAKER = signal.butter(4, 200, "high", fs=SR, output="sos")
MAX_LOSS_DB = 7.0                      # le démontage choisi par le joueur en perd 6,6


def small_speaker_loss(x):
    """Sonie perdue (dB) sur un petit haut-parleur, qui ne rend presque rien sous 200 Hz."""
    return bs.momentary_lufs(x) - bs.momentary_lufs(signal.sosfilt(SMALL_SPEAKER, x))


def low_shelf(x, hz, gain_db):
    """Plateau grave (biquad RBJ, pente 1) : `gain_db` sous `hz`, rien au-dessus."""
    a, w = 10 ** (gain_db / 40), 2 * np.pi * hz / SR
    c, k = np.cos(w), 2 * np.sqrt(a) * np.sin(w) / np.sqrt(2.0)
    b = a * np.array([a + 1 - (a - 1) * c + k, 2 * (a - 1 - (a + 1) * c), a + 1 - (a - 1) * c - k])
    d = np.array([a + 1 + (a - 1) * c + k, -2 * (a - 1 + (a + 1) * c), a + 1 + (a - 1) * c - k])
    return signal.lfilter(b / d[0], d / d[0], x)


def present(x):
    """Retient juste assez le grave pour que le son reste entendu sur un petit haut-parleur."""
    for cut in np.arange(0.0, 14.5, 0.5):
        y = low_shelf(x, 160.0, -cut)
        if small_speaker_loss(y) <= MAX_LOSS_DB:
            break
    return y


def shuttered_air(rng, seconds, cutoffs, closing, attack, tau, f_lo):
    """Souffle dont l'aigu se referme : ouvert au départ, il s'éteint en s'assourdissant. Crête 1."""
    n = count(seconds)
    t = times(n)
    x = closing_noise(n, rng, cutoffs, np.exp(-t / closing))
    x = ts.filter_in_context(x, lambda f: highpass(f, f_lo, 2))
    x *= np.maximum(0.0, 1.0 + 0.30 * noise(n, rng, 9, 60, -0.3))                  # turbulence : jamais un souffle lisse
    return unit_peak(x * raised_cosine(t / attack) * np.exp(-t / tau))


def groan(rng, seconds, start, end, plate, spread=0.35, width=0.0011):
    """Acier qui plie : contacts qui collent et glissent, de `start` à `end` par seconde, dans la plaque `plate`. Crête 1."""
    force = grains(rng, seconds, lambda t: start * (end / start) ** (t / seconds), width, spread)
    force *= np.interp(times(len(force)), (0, 0.25 * seconds, 0.7 * seconds, seconds), (0.35, 1.0, 0.8, 0.1))
    return unit_peak(convolve(force, plate))


# --------------------------------------------------------------------------------------
# Matières
# --------------------------------------------------------------------------------------
def body_fall(rng, out, plate, width, weight, gear, thud=1.0):
    """Un joueur en scaphandre qui tombe : bottes, puis genoux ou épaule, puis l'équipement qui suit. `weight` : hauteur du choc
    grave, `thud` : son niveau ; `gear` : niveau du harnais."""
    knees = rng.uniform(0.075, 0.115)
    add_at(out, struck(plate, width), 0.0, 1.0)
    add_at(out, struck(plate, width * 1.6), knees, rng.uniform(0.55, 0.75))
    add_at(out, thump(weight * 1.7, weight, 0.03, 0.055, 0.004), 0.0, 0.85 * thud)
    add_at(out, thump(weight * 1.5, weight, 0.03, 0.045, 0.005), knees, 0.50 * thud)
    add_at(out, burst(rng, 0.16, 180, 1100, 0.006, rng.uniform(0.020, 0.030), -0.4), knees - 0.010, 0.22)
    harness = plate_ir(rng, rng.uniform(260, 330), 0.12, 0.045, 1200, f_max=2600, strike=random_strike(rng), ring=0.1)
    rattle = convolve(grains(rng, 0.09, lambda t: 60.0, 0.0011), harness)
    add_at(out, unit_peak(rattle), knees + 0.015, gear)


def metal_fall(rng):
    """Chute sur le métal : la tôle courante, frappée bien plus fort qu'un pas."""
    out = np.zeros(count(0.6))
    plate = plate_ir(rng, bs.METAL_F0 * rng.uniform(0.80, 0.92), 0.4, rng.uniform(0.16, 0.20), 1100, f_max=4000,
                     strike=random_strike(rng), ring=0.2)
    body_fall(rng, out, plate, rng.uniform(0.0012, 0.0016), 56, 0.12)
    return hull_tail(saturate(out, 1.2), rng, 0.22, -20, f_lo=90, f_hi=1200)


HEAVY_F0 = 52.0                        # premier mode : plaque deux fois plus basse que METAL_F0


def heavy_plate(rng, seconds=0.4, t60=0.15, f_damp=800.0):
    return plate_ir(rng, HEAVY_F0 * rng.uniform(0.92, 1.10), seconds, t60 * rng.uniform(0.9, 1.1), f_damp, f_max=2600,
                    strike=random_strike(rng), ring=0.15, aspect=0.8)


def crush(rng, seconds=0.07):
    """Le broiement de deux surfaces d'acier sous des tonnes : bref, sans note. La signature de l'armure lourde."""
    n = count(seconds)
    x = noise(n, rng, 150, 620, -0.4) * np.maximum(0.0, 1.0 + 0.9 * noise(n, rng, 45, 170, 0.0))
    return unit_peak(x * np.hanning(n) ** 0.7)


def heavy_place_a(rng):
    """Une masse qui se pose : choc mou, bascule lente, broiement, presque aucune résonance."""
    out = np.zeros(count(0.7))
    plate = heavy_plate(rng)
    settle = rng.uniform(0.070, 0.095)
    add_at(out, struck(plate, rng.uniform(0.0013, 0.0017)), 0.0, 1.0)
    add_at(out, thump(rng.uniform(88, 98), 41, 0.035, 0.065, 0.004), 0.0, 0.95)
    add_at(out, crush(rng), 0.012, rng.uniform(0.62, 0.78))
    add_at(out, struck(plate, 0.0022), settle, rng.uniform(0.50, 0.65))
    add_at(out, thump(78, 40, 0.03, 0.045, 0.005), settle, 0.45)
    return hull_tail(saturate(out, 1.3), rng, 0.20, -21, f_lo=70, f_hi=800)


def heavy_place_b(rng):
    """La même masse, puis deux gros verrous qui la prennent, plus loin dans la coque."""
    out = np.zeros(count(0.9))
    add_at(out, heavy_place_a(rng), 0.0, 0.95)
    bolt = plate_ir(rng, rng.uniform(118, 138), 0.25, 0.13, 1300, f_max=3200, strike=random_strike(rng), ring=0.2)
    at = rng.uniform(0.185, 0.215)
    for gain in (0.62, 0.48):
        add_at(out, struck(bolt, rng.uniform(0.0009, 0.0012)), at, gain)
        add_at(out, thump(112, 66, 0.02, 0.030, 0.003), at, 0.55 * gain)
        at += rng.uniform(0.070, 0.090)
    return hull_tail(out, rng, 0.26, -19, f_lo=80, f_hi=1100)


def heavy_break_a(rng):
    """Démontage : la plaque quitte son logement et se pose. La famille du démontage gardé, deux fois plus basse."""
    out = np.zeros(count(0.75))
    plate = heavy_plate(rng, 0.4, 0.13, 700)
    settle = rng.uniform(0.090, 0.120)
    add_at(out, crush(rng, 0.075), 0.0, rng.uniform(0.66, 0.82))
    add_at(out, struck(plate, rng.uniform(0.0020, 0.0026)), 0.020, 0.95)
    add_at(out, thump(rng.uniform(78, 86), 39, 0.035, 0.065, 0.005), 0.020, 0.90)
    add_at(out, struck(plate, 0.0032), 0.020 + settle, rng.uniform(0.35, 0.48))
    add_at(out, thump(66, 38, 0.03, 0.05, 0.006), 0.020 + settle, 0.40)
    add_at(out, burst(rng, 0.35, 90, 520, 0.014, 0.060, -0.5), 0.025, 0.18)
    return hull_tail(saturate(out, 1.2), rng, 0.18, -23, f_lo=70, f_hi=600)


def heavy_break_b(rng):
    """L'acier plie et gémit un instant, très grave, puis la plaque tombe d'un coup."""
    out = np.zeros(count(0.95))
    plate = heavy_plate(rng, 0.45, 0.17, 800)
    length = rng.uniform(0.17, 0.22)
    add_at(out, groan(rng, length, rng.uniform(85, 105), rng.uniform(42, 52), plate, width=0.0016), 0.0, 0.52)
    drop = length + rng.uniform(0.005, 0.020)
    add_at(out, struck(plate, rng.uniform(0.0016, 0.0021)), drop, 1.0)
    add_at(out, thump(rng.uniform(84, 92), 38, 0.035, 0.070, 0.004), drop, 0.95)
    add_at(out, crush(rng, 0.06), drop + 0.008, 0.45)
    return hull_tail(saturate(out, 1.2), rng, 0.22, -21, f_lo=70, f_hi=700)


def heavy_step(rng):
    """Pas : la botte seule bouge, l'armure ne répond presque pas."""
    out = np.zeros(count(0.34))
    plate = plate_ir(rng, HEAVY_F0 * rng.uniform(1.15, 1.45), 0.2, rng.uniform(0.085, 0.11), 700, f_max=2200,
                     strike=random_strike(rng), ring=0.1)
    roll = rng.uniform(0.050, 0.080)
    add_at(out, struck(plate, rng.uniform(0.0014, 0.0020)), 0.0, 1.0)
    add_at(out, struck(plate, rng.uniform(0.0016, 0.0024)), roll, rng.uniform(0.34, 0.52))
    add_at(out, thump(rng.uniform(98, 112), 58, 0.02, 0.026, 0.004), 0.0, 0.60)
    sole = burst(rng, 0.08, 170, 800, 0.004, rng.uniform(0.011, 0.017), -0.4)
    add_at(out, sole, 0.0, rng.uniform(0.24, 0.34))
    add_at(out, sole, roll, rng.uniform(0.08, 0.14))
    return hull_tail(out, rng, 0.12, -23, f_lo=90, f_hi=700)


def heavy_hit(rng):
    """Frappe : le coup de gant gardé, sur plus épais ; la plaque absorbe tout."""
    out = np.zeros(count(0.3))
    slab = plate_ir(rng, rng.uniform(46, 80), 0.2, rng.uniform(0.045, 0.075), 500, f_max=1100, strike=random_strike(rng), ring=0.1)
    second = rng.uniform(0.014, 0.034)                             # le poing arrive en deux temps
    add_at(out, struck(slab, rng.uniform(0.0050, 0.0095)), 0.0, 0.75)
    add_at(out, struck(slab, rng.uniform(0.0050, 0.0080)), second, rng.uniform(0.15, 0.50))
    add_at(out, thump(rng.uniform(78, 116), 56, 0.02, rng.uniform(0.014, 0.026), 0.006), 0.0, rng.uniform(0.60, 0.85))
    leather = burst(rng, 0.10, rng.uniform(160, 230), rng.uniform(600, 850), 0.003, rng.uniform(0.010, 0.018), -0.3)
    add_at(out, leather, rng.uniform(0.0, 0.005), rng.uniform(0.45, 0.65))
    add_at(out, leather, second, rng.uniform(0.10, 0.35))
    return out


def heavy_fall(rng):
    out = np.zeros(count(0.65))
    body_fall(rng, out, heavy_plate(rng, 0.4, 0.12, 700), rng.uniform(0.0018, 0.0024), 43, 0.10)
    add_at(out, crush(rng, 0.065), 0.008, rng.uniform(0.60, 0.75))
    return hull_tail(saturate(out, 1.2), rng, 0.16, -23, f_lo=70, f_hi=700)


def pane(rng, f0, seconds=0.25, t60=0.20):
    """Verre feuilleté épais : l'amortissement croît avec la fréquence (f_damp bas), donc un « toc » et pas de tintement."""
    return plate_ir(rng, f0, seconds, t60, 330, f_max=3200, aspect=0.86, strike=random_strike(rng), ring=0.08)


def window_place(rng):
    """La vitre entre dans son cadre : toc épais, joint de caoutchouc qui s'écrase, cadre d'acier dessous."""
    out = np.zeros(count(0.5))
    f0 = rng.uniform(195, 235)
    settle = rng.uniform(0.038, 0.060)
    add_at(out, struck(pane(rng, f0), rng.uniform(0.0007, 0.0010)), 0.0, 1.0)
    add_at(out, struck(pane(rng, f0 * rng.uniform(1.08, 1.20)), 0.0012), settle, rng.uniform(0.40, 0.55))
    add_at(out, thump(rng.uniform(108, 122), 68, 0.025, 0.036, 0.004), 0.0, 0.75)
    rubber = noise(count(0.10), rng, 160, 750, -0.7) * np.hanning(count(0.10)) ** 0.8
    add_at(out, unit_peak(rubber), 0.012, rng.uniform(0.18, 0.26))
    return hull_tail(out, rng, 0.14, -23, f_lo=140, f_hi=1100)


def window_break(rng):
    """Démontage : le joint lâche d'un coup de ventouse, la vitre se dégage et se pose, entière."""
    out = np.zeros(count(0.6))
    f0 = rng.uniform(165, 195)
    add_at(out, thump(rng.uniform(150, 175), 92, 0.02, 0.020, 0.005), 0.0, 0.55)          # ventouse
    add_at(out, burst(rng, 0.12, 180, 900, 0.010, 0.022, -0.6), 0.0, 0.34)
    free = rng.uniform(0.060, 0.085)
    add_at(out, struck(pane(rng, f0, t60=0.17), rng.uniform(0.0012, 0.0016)), free, 1.0)
    add_at(out, thump(rng.uniform(88, 98), 54, 0.03, 0.045, 0.004), free, 0.85)
    add_at(out, struck(pane(rng, f0 * 1.1, t60=0.14), 0.0019), free + rng.uniform(0.055, 0.080), rng.uniform(0.28, 0.40))
    return hull_tail(out, rng, 0.14, -24, f_lo=110, f_hi=800)


def window_step(rng):
    """Pas sur la vitre : toc sourd de la semelle, un peu plus haut et plus sec que sur le métal."""
    out = np.zeros(count(0.3))
    f0 = rng.uniform(180, 235)
    roll = rng.uniform(0.050, 0.078)
    add_at(out, struck(pane(rng, f0, 0.2, 0.13), rng.uniform(0.0011, 0.0016)), 0.0, 1.0)
    add_at(out, struck(pane(rng, f0 * rng.uniform(1.05, 1.22), 0.2, 0.11), rng.uniform(0.0012, 0.0018)), roll, rng.uniform(0.34, 0.52))
    add_at(out, thump(rng.uniform(122, 138), 86, 0.02, 0.022, 0.004), 0.0, 0.50)
    add_at(out, burst(rng, 0.07, 250, 1100, 0.004, 0.012, -0.5), 0.0, rng.uniform(0.12, 0.20))
    return out


def window_hit(rng):
    """Frappe : le gant sur le verre, un toc étouffé."""
    out = np.zeros(count(0.25))
    glass = pane(rng, rng.uniform(160, 245), 0.2, rng.uniform(0.11, 0.17))
    add_at(out, struck(glass, rng.uniform(0.0026, 0.0048)), 0.0, 1.0)
    add_at(out, struck(glass, rng.uniform(0.0026, 0.0040)), rng.uniform(0.013, 0.032), rng.uniform(0.15, 0.55))
    add_at(out, thump(rng.uniform(130, 160), 96, 0.02, rng.uniform(0.012, 0.020), 0.005), 0.0, rng.uniform(0.28, 0.48))
    add_at(out, burst(rng, 0.09, 230, 950, 0.003, rng.uniform(0.008, 0.013), -0.3), rng.uniform(0.0, 0.004), rng.uniform(0.25, 0.38))
    return out


def window_fall(rng):
    out = np.zeros(count(0.55))
    body_fall(rng, out, pane(rng, rng.uniform(180, 220), 0.3, 0.19), rng.uniform(0.0010, 0.0014), 76, 0.12, 0.5)
    return hull_tail(out, rng, 0.16, -22, f_lo=110, f_hi=1000)


# --------------------------------------------------------------------------------------
# Commande et outils
# --------------------------------------------------------------------------------------
def vent_toggle(rng):
    """Les volets de la bouche basculent (trois lames, de plus en plus fermes), l'air change de sens, butée."""
    out = np.zeros(count(0.65))
    blade = plate_ir(rng, 215, 0.2, 0.085, 1300, f_max=3000, strike=random_strike(rng), ring=0.15)
    at = 0.0
    for gain in (0.42, 0.50, 0.90):
        add_at(out, struck(blade, rng.uniform(0.0009, 0.0012)), at, gain)
        at += rng.uniform(0.052, 0.066)
    add_at(out, thump(118, 72, 0.02, 0.030, 0.003), at - 0.058, 0.60)
    add_at(out, shuttered_air(rng, 0.45, (300, 600, 1200, 2400), 0.12, 0.045, 0.10, 170), 0.05, 0.42)
    return hull_tail(out, rng, 0.18, -21, f_lo=120, f_hi=1200)


def drill_texture(n, rng):
    """Foreuse au contact de la roche : dents qui mordent (26 par seconde, inégales), roche broyée dans une masse sourde,
    grondement du moteur dessous. Plus lente et plus grave que la meuleuse, plus lourde que la soudeuse."""
    f = freqs(n)
    slow = ts.lfo(n, rng, 0.4, 3.0, 0.6)
    _rate, phase, _cycles = ts.integer_cycles(26.0 * (1.0 + 0.09 * slow + 0.07 * ts.lfo(n, rng, 3.0, 12.0, 0.4)))
    bite = np.maximum(0.0, 1.0 + 0.45 * np.cos(phase) + 0.35 * ts.lfo(n, rng, 6.0, 40.0, 0.2))
    chips = np.zeros(n)                                            # éclats de roche : Poisson, 170 par seconde
    for at in rng.integers(0, n, int(170 * n / SR)):
        chips[at] += min(rng.lognormal(0.0, 0.6), 5.0) * rng.choice((-1.0, 1.0))
    rock = np.concatenate([plate_ir(rng, 145, 0.12, 0.050, 700, f_max=2600, ring=0.2, detune=0.05), np.zeros(n)])[:n]
    hammer = np.concatenate([contact(0.0013), np.zeros(n)])[:n]
    crunch = np.fft.irfft(np.fft.rfft(chips * bite) * np.fft.rfft(rock) * np.fft.rfft(hammer), n)
    grit = shaped_noise(n, rng, tilt(f, -0.6) * highpass(f, 220, 2) * lowpass(f, 1500, 2)) * bite
    rumble = shaped_noise(n, rng, tilt(f, -0.5) * highpass(f, 45, 2) * lowpass(f, 190, 2)) * (0.6 + 0.4 * bite)
    motor = np.zeros(n)
    for h, g in ((2, 0.0), (3, -1.0), (4, -3.0), (5, -5.0), (7, -8.0), (9, -11.0)):
        motor += db_to_gain(g) * np.sin(h * phase + 0.4 * np.pi * h * ts.lfo(n, rng, 2.0, 12.0, 0.4) + rng.uniform(0, 6.283))
    layers = ((crunch, 0.0), (grit, -4.0), (rumble, -1.5), (motor, -7.0))
    return sum(db_to_gain(g) * x / rms(x) for x, g in layers)


def weld_done(rng):
    """Bloc soudé jusqu'au bout : la pièce se verrouille d'un coup sourd, le métal chaud souffle un instant."""
    out = np.zeros(count(0.55))
    lock = plate_ir(rng, rng.uniform(150, 175), 0.3, 0.12, 1300, f_max=3200, strike=random_strike(rng), ring=0.2)
    add_at(out, struck(lock, 0.0011), 0.0, 0.38)
    seat = rng.uniform(0.055, 0.068)
    add_at(out, struck(lock, 0.0009), seat, 1.0)
    add_at(out, thump(rng.uniform(112, 124), 64, 0.025, 0.040, 0.003), seat, 0.80)
    add_at(out, shuttered_air(rng, 0.36, (300, 600, 1200, 2400), 0.09, 0.020, 0.075, 260), seat + 0.012, 0.20)
    return hull_tail(out, rng, 0.18, -21, f_lo=100, f_hi=1100)


def paint(rng):
    """Une giclée de peinture : gâchette, brouillard mou."""
    out = np.zeros(count(0.4))
    add_at(out, thump(210, 150, 0.01, 0.009, 0.002), 0.0, 0.30)
    n = count(0.32)
    t = times(n)
    mist = noise(n, rng, 330, 1900, -0.6) * (1.0 + 0.25 * noise(n, rng, 20, 90, 0.0))
    mist *= smoothstep(t / rng.uniform(0.028, 0.042)) * np.exp(-np.maximum(t - rng.uniform(0.07, 0.11), 0.0) / 0.040)
    add_at(out, unit_peak(mist), 0.006, 0.80)
    return out


def ui_click(rng):
    """Clic d'écran : une touche molle, sans aucune note."""
    out = np.zeros(count(0.12))
    key = plate_ir(rng, 330, 0.08, 0.026, 1200, f_max=2600, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(key, 0.0010), 0.0, 0.8)
    add_at(out, thump(190, 140, 0.01, 0.009, 0.002), 0.0, 0.6)
    return out


# --------------------------------------------------------------------------------------
# Armes et explosions
# --------------------------------------------------------------------------------------
def bullet_impact(rng):
    """Une balle s'écrase sur le blindage : claquement mat, plaque qui encaisse, un peu de poussière. Aucun ricochet."""
    out = np.zeros(count(0.32))
    plate = plate_ir(rng, rng.uniform(105, 165), 0.2, rng.uniform(0.065, 0.095), 1300, f_max=4200, strike=random_strike(rng), ring=0.15)
    add_at(out, struck(plate, rng.uniform(0.00050, 0.00080)), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, rng.uniform(0.0007, 0.0011), 0.05, 4, 0.004), 0.0, 0.45)
    add_at(out, thump(rng.uniform(140, 175), 78, 0.02, 0.024, 0.002), 0.0, 0.65)
    add_at(out, burst(rng, 0.14, 260, 1300, 0.004, rng.uniform(0.018, 0.030), -0.5), 0.003, rng.uniform(0.14, 0.24))
    return hull_tail(saturate(out, 1.3), rng, 0.14, -22, f_lo=120, f_hi=1200) * jitter_db(rng, 0.8)


PUNCH_DB = 13.0


def fireball(rng, seconds, width, closing, tau):
    """Cœur d'une explosion : deux ondes de choc emmêlées, nettement devant, puis la boule de feu qui se referme."""
    out = np.zeros(count(seconds))
    add_at(out, muzzle_blast(rng, width, min(seconds, 0.6), 16, 0.045), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, width * 2.6, min(seconds, 0.8), 8, 0.070), 0.003, 0.90)
    fire = shuttered_air(rng, seconds, (70, 140, 280, 560, 1120, 2240, 4480), closing, 0.004, tau, 38)
    add_at(out, fire, 0.001, 0.95)
    add_at(out, thump(78, 36, 0.06, 0.09, 0.004), 0.0, 0.45)
    front = db_to_gain(PUNCH_DB * np.exp(-times(len(out)) / 0.06))                  # tout l'effort dans les premiers instants
    return np.tanh(1.3 * front * unit_peak(out))


def debris(rng, out, first, last, pieces, gain):
    """Morceaux de coque qui retombent, sourds et de plus en plus rares."""
    for i in range(pieces):
        plate = plate_ir(rng, rng.uniform(75, 190), 0.25, 0.10, 900, f_max=2200, strike=random_strike(rng), ring=0.1)
        at = first + (last - first) * ((i + rng.uniform(0.1, 0.9)) / pieces) ** 1.3
        add_at(out, struck(plate, rng.uniform(0.0014, 0.0026)), at, gain * rng.uniform(0.5, 1.0) * (1.0 - 0.6 * i / pieces))


def explosion_a(rng):
    """Coup de poing : tout est dit en une demi-seconde, puis quelques morceaux."""
    out = np.zeros(count(1.6))
    add_at(out, fireball(rng, 1.2, rng.uniform(0.0030, 0.0038), rng.uniform(0.09, 0.12), rng.uniform(0.15, 0.19)), 0.0, 1.0)
    debris(rng, out, 0.38, 1.15, 5, 0.16)
    place = space_ir(rng, 1.2, 1.5, 0.35, [(rng.uniform(0.09, 0.13), 0.30), (rng.uniform(0.21, 0.28), 0.22)])
    return with_space(out, place, -15.0, count(1.9))


def explosion_b(rng):
    """La même force, qui roule : la boule de feu dure et le relief la renvoie."""
    out = np.zeros(count(2.6))
    add_at(out, fireball(rng, 2.2, rng.uniform(0.0034, 0.0044), rng.uniform(0.20, 0.26), rng.uniform(0.34, 0.42)), 0.0, 1.0)
    debris(rng, out, 0.55, 2.0, 7, 0.13)
    place = space_ir(rng, 2.6, 3.0, 0.45, [(rng.uniform(0.14, 0.19), 0.40), (rng.uniform(0.33, 0.42), 0.34), (rng.uniform(0.62, 0.80), 0.24)])
    return with_space(out, place, -9.0, count(3.2))


def rolling(rng, seconds, rise, tau, f_hi):
    """Grondement : grave dense dont la force ondule lentement au hasard. Crête 1."""
    n = count(seconds)
    t = times(n)
    x = noise(n, rng, 28, f_hi, -0.9) * np.exp(0.45 * np.clip(noise(n, rng, 0.8, 5.0, -0.5), -2, 2))
    return unit_peak(x * smoothstep(t / rise) * np.exp(-np.maximum(t - rise, 0.0) / tau))


def reactor_a(rng):
    """Le réacteur éclate, puis un grondement énorme enfle et s'éloigne."""
    out = np.zeros(count(5.6))
    add_at(out, fireball(rng, 2.4, 0.0052, 0.22, 0.42), 0.0, 0.90)
    add_at(out, rolling(rng, 5.4, 0.55, 1.15, 230), 0.04, 1.05)
    debris(rng, out, 0.9, 3.0, 7, 0.10)
    place = space_ir(rng, 3.4, 4.2, 0.5, [(0.21, 0.42), (0.52, 0.36), (0.95, 0.26)], f_lo=40)
    return with_space(saturate(out, 1.6), place, -7.0, count(6.2))


def reactor_b(rng):
    """Deux détonations, la seconde plus forte, puis la coque qui se tord et s'effondre dans le grondement."""
    out = np.zeros(count(5.2))
    add_at(out, fireball(rng, 1.2, 0.0036, 0.12, 0.18), 0.0, 0.62)
    add_at(out, fireball(rng, 2.2, 0.0056, 0.24, 0.46), 0.34, 1.05)
    add_at(out, rolling(rng, 4.6, 0.40, 0.85, 200), 0.36, 0.75)
    hull = plate_ir(rng, 41, 0.6, 0.34, 700, f_max=1600, aspect=0.7, ring=0.2)
    add_at(out, groan(rng, 1.3, 46, 17, hull, width=0.0024), 0.85, 0.34)
    add_at(out, groan(rng, 0.8, 30, 13, hull, width=0.0030), 2.15, 0.20)
    debris(rng, out, 1.0, 3.2, 8, 0.13)
    place = space_ir(rng, 3.0, 3.6, 0.5, [(0.17, 0.40), (0.44, 0.34), (0.86, 0.24)], f_lo=40)
    return with_space(saturate(out, 1.6), place, -8.0, count(5.8))


def reactor_fizzle(rng):
    """Le réacteur s'étouffe : un coup sourd, la vapeur sort en « pschitt » bas et retombe en crachotant."""
    out = np.zeros(count(1.5))
    add_at(out, thump(92, 46, 0.03, 0.055, 0.005), 0.0, 0.75)
    n = count(1.4)
    t = times(n)
    steam = closing_noise(n, rng, (260, 520, 1040, 2080), np.exp(-t / 0.42))
    steam = ts.filter_in_context(steam, lambda f: highpass(f, 200, 2))
    sputter = np.maximum(0.0, 1.0 + smoothstep((t - 0.30) / 0.6) * noise(n, rng, 7, 26, 0.0))        # la pression manque
    add_at(out, unit_peak(steam * sputter * raised_cosine(t / 0.035) * np.exp(-t / 0.34)), 0.015, 0.85)
    return hull_tail(out, rng, 0.25, -20, f_lo=100, f_hi=1000)


def collision(rng):
    """Deux coques se percutent : choc, plaques qui se broient, structure qui gémit, morceaux."""
    out = np.zeros(count(1.9))
    plates = [plate_ir(rng, f * rng.uniform(0.92, 1.08), 0.5, 0.24, 800, f_max=2600, aspect=0.75, strike=random_strike(rng), ring=0.2)
              for f in (44.0, 68.0)]
    add_at(out, muzzle_blast(rng, rng.uniform(0.0038, 0.0050), 0.4, 8, 0.030), 0.0, 0.80)
    add_at(out, struck(plates[0], 0.0018), 0.0, 1.0)
    add_at(out, struck(plates[1], 0.0014), rng.uniform(0.020, 0.040), 0.75)
    add_at(out, thump(rng.uniform(82, 94), 35, 0.05, 0.11, 0.004), 0.0, 1.0)
    crushed = rng.uniform(0.34, 0.46)
    add_at(out, groan(rng, crushed, rng.uniform(150, 190), rng.uniform(38, 50), plates[1], 0.7, 0.0010), 0.03, 0.75)
    add_at(out, groan(rng, 0.5, 44, 18, plates[0], width=0.0024), crushed, 0.40)
    debris(rng, out, 0.45, 1.3, 5, 0.22)
    return hull_tail(saturate(out, 1.4), rng, 0.45, -16, f_lo=60, f_hi=900)


# --------------------------------------------------------------------------------------
# Air et amarrage
# --------------------------------------------------------------------------------------
def connector_eject(rng):
    """Une bouffée d'air pousse l'objet, le clapet retombe."""
    out = np.zeros(count(0.35))
    add_at(out, thump(rng.uniform(128, 146), 82, 0.02, 0.024, 0.004), 0.0, 0.70)
    add_at(out, shuttered_air(rng, 0.2, (300, 600, 1200, 2400), 0.040, 0.006, rng.uniform(0.026, 0.036), 200), 0.0, 0.60)
    flap = plate_ir(rng, rng.uniform(185, 235), 0.15, 0.065, 1200, f_max=2800, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(flap, 0.0011), rng.uniform(0.085, 0.110), rng.uniform(0.45, 0.60))
    return out


def gear_break(rng):
    """Les patins lâchent : rupture sèche et lourde, la jambe se tord, le vaisseau bascule et tout retombe."""
    out = np.zeros(count(1.35))
    leg = plate_ir(rng, 62, 0.45, 0.22, 950, f_max=2800, aspect=0.6, ring=0.2)
    pad = plate_ir(rng, 98, 0.35, 0.16, 1200, f_max=3200, ring=0.2)
    add_at(out, struck(pad, 0.0008), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, 0.0018, 0.15, 6, 0.012), 0.0, 0.55)
    add_at(out, thump(104, 42, 0.04, 0.080, 0.003), 0.0, 1.0)
    add_at(out, groan(rng, 0.42, 120, 34, leg, 0.5, 0.0013), 0.035, 0.62)
    add_at(out, struck(leg, 0.0020), 0.50, 0.62)
    add_at(out, thump(72, 40, 0.03, 0.055, 0.005), 0.50, 0.50)
    add_at(out, struck(pad, 0.0020), 0.66, 0.24)
    return hull_tail(saturate(out, 1.3), rng, 0.32, -18, f_lo=70, f_hi=1000)


def decompression(rng):
    """La paroi cède, l'air de la pièce se rue dehors pendant 0,6 s (12 ticks), puis traîne et s'éteint."""
    out = np.zeros(count(1.8))
    wall = plate_ir(rng, rng.uniform(66, 82), 0.35, 0.16, 900, f_max=2600, strike=random_strike(rng), ring=0.15)
    add_at(out, struck(wall, 0.0014), 0.0, 0.55)
    add_at(out, thump(rng.uniform(92, 106), 40, 0.05, 0.10, 0.005), 0.0, 0.85)
    n = count(1.7)
    t = times(n)
    push = smoothstep(t / 0.05) * (1.0 - smoothstep((t - 0.35) / rng.uniform(0.65, 0.80)))
    rush = closing_noise(n, rng, (90, 170, 330, 620, 1100, 1900), push ** 0.8)
    rush = ts.filter_in_context(rush, lambda f: highpass(f, 60, 2))
    buffet = np.maximum(0.0, 1.0 + 0.42 * noise(n, rng, 5, 24, -0.3))              # l'air bat contre les bords du trou
    add_at(out, unit_peak(rush * buffet * push), 0.0, 1.0)
    add_at(out, unit_peak(noise(n, rng, 40, 170, -0.8) * push * buffet), 0.0, 0.45)
    return hull_tail(saturate(out, 1.3), rng, 0.35, -20, f_lo=80, f_hi=900)


def bottle(rng, rising):
    """Gaz sous pression entre un réservoir et une bouteille : la cavité se remplit (la hauteur du souffle monte) ou se vide."""
    n = count(0.62)
    t = times(n)
    x = np.zeros(n)
    centers = (320.0, 400.0, 500.0, 620.0, 760.0)
    course = t / t[-1] * (len(centers) - 1)
    course = course if rising else (len(centers) - 1) - course
    f = freqs(n)
    for i, c in enumerate(centers):                                # résonance large, fondue d'une position à la suivante
        weight = np.sqrt(np.maximum(0.0, 1.0 - np.abs(course - i)))
        x += weight * shaped_noise(n, rng, np.exp(-0.5 * ((f - c) / (0.30 * c)) ** 2) + 0.25 * highpass(f, 250, 2) * lowpass(f, 1500, 2))
    x *= 1.0 + 0.16 * noise(n, rng, 12, 70, -0.3)
    return unit_peak(x * smoothstep(t / 0.06) * (1.0 - smoothstep((t - 0.48) / 0.13)))


def valve(rng, out, at, gain):
    body = plate_ir(rng, rng.uniform(235, 265), 0.15, 0.060, 1300, f_max=3000, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(body, 0.0009), at, gain)
    add_at(out, thump(150, 98, 0.015, 0.018, 0.003), at, 0.6 * gain)


def bottle_fill(rng):
    out = np.zeros(count(0.95))
    valve(rng, out, 0.0, 0.45)
    add_at(out, bottle(rng, True), 0.03, 0.60)
    valve(rng, out, 0.64, 0.75)
    return out


def bottle_empty(rng):
    out = np.zeros(count(0.95))
    valve(rng, out, 0.0, 0.70)
    add_at(out, bottle(rng, False), 0.02, 0.60)
    valve(rng, out, 0.64, 0.35)
    return out


# --------------------------------------------------------------------------------------
# Portes de hangar
# --------------------------------------------------------------------------------------
def hangar_panel(rng, t60=0.30):
    """Grand panneau : trois tôles mal accordées, pour qu'aucune note ne tienne pendant la course."""
    return unit_peak(sum(plate_ir(rng, f * rng.uniform(0.97, 1.03), 0.5, t60, 520, f_max=2400, aspect=0.55,
                                  strike=random_strike(rng), ring=0.2) for f in (45.0, 51.5, 59.0)))


def hangar_slide(rng, n, start, end, panel, f_idle, f_full):
    """Comme bs.door_slide, en plus long : sur 1,2 s un moteur régulier s'entendrait comme une note, il peine donc et varie."""
    t = times(n)
    run = smoothstep((t - start) / 0.12) * (1.0 - smoothstep((t - (end - 0.10)) / 0.10))
    strain = np.clip(noise(n, rng, 0.8, 7.0, -0.3), -2.0, 2.0)
    motor = bs.servo(rng, run * (1.0 + 0.10 * strain), f_idle, f_full)
    rolling = noise(n, rng, 70, 1100, -0.8) * (1.0 + 0.35 * noise(n, rng, 9, 40, 0.0)) * run
    in_panel = convolve(rolling, panel, n)
    return 0.15 * motor + 0.24 * in_panel / rms(in_panel) * np.sqrt(np.mean(run ** 2)) + 0.05 * rolling


def hangar_open(rng):
    """Verrou lourd, air qui s'échappe, le grand panneau roule 1,2 s, butée amortie."""
    out = np.zeros(count(1.95))
    panel, latch = hangar_panel(rng, 0.24), plate_ir(rng, 145, 0.25, 0.13, 1400, f_max=3400, ring=0.2)
    add_at(out, struck(latch, 0.0010), 0.0, 0.62)
    add_at(out, struck(latch, 0.0012), 0.055, 0.42)
    add_at(out, thump(98, 52, 0.03, 0.045, 0.004), 0.0, 0.60)
    add_at(out, shuttered_air(rng, 0.45, (300, 600, 1200, 2400), 0.12, 0.014, 0.095, 180), 0.02, 0.42)
    out += 1.15 * hangar_slide(rng, len(out), 0.05, HANGAR_SECONDS, panel, 42, 104)
    add_at(out, struck(panel, 0.0022), HANGAR_SECONDS - 0.004, 0.80)
    add_at(out, thump(76, 43, 0.03, 0.060, 0.005), HANGAR_SECONDS - 0.004, 0.65)
    return hull_tail(out, rng, 0.35, -18, f_lo=80, f_hi=1100)


def hangar_close(rng):
    """Le panneau descend 1,2 s et bute de tout son poids, le joint s'écrase, le verrou prend."""
    out = np.zeros(count(2.1))
    panel, latch = hangar_panel(rng), plate_ir(rng, 132, 0.25, 0.13, 1400, f_max=3400, ring=0.2)
    add_at(out, struck(latch, 0.0012), 0.0, 0.26)
    out += 1.05 * hangar_slide(rng, len(out), 0.0, HANGAR_SECONDS, panel, 40, 94)
    add_at(out, struck(panel, 0.0013), HANGAR_SECONDS - 0.002, 1.05)
    add_at(out, thump(88, 38, 0.04, 0.085, 0.004), HANGAR_SECONDS - 0.002, 0.95)
    add_at(out, shuttered_air(rng, 0.4, (200, 400, 800, 1600), 0.10, 0.025, 0.075, 150), HANGAR_SECONDS + 0.015, 0.34)
    add_at(out, struck(latch, 0.0010), HANGAR_SECONDS + 0.185, 0.46)
    add_at(out, thump(100, 60, 0.02, 0.030, 0.003), HANGAR_SECONDS + 0.185, 0.32)
    return hull_tail(out, rng, 0.38, -17, f_lo=80, f_hi=1100)


def shutter_drive(n, rng, speed):
    """Moteur du rideau et tablier d'acier qui frotte dans ses coulisses. `speed` : 0 à 1, constante pour la boucle."""
    f = freqs(n)
    _rate, phase, _cycles = ts.integer_cycles(47.0 * speed * (1.0 + 0.02 * ts.lfo(n, rng, 1.0, 9.0, 0.4)) + 1e-6)
    motor = np.zeros(n)
    for h, g in ((1, -3.0), (2, 0.0), (3, -2.0), (4, -4.0), (5, -7.0), (7, -10.0), (9, -13.0)):
        motor += db_to_gain(g) * np.sin(h * phase + 0.30 * np.pi * h * ts.lfo(n, rng, 2.0, 12.0, 0.4) + rng.uniform(0, 6.283))
    rub = shaped_noise(n, rng, tilt(f, -0.7) * highpass(f, 90, 2) * lowpass(f, 900, 2))
    return (0.20 * motor / rms(motor) + 0.20 * rub / rms(rub) * (1.0 + 0.3 * ts.lfo(n, rng, 4.0, 20.0, 0.3))) * speed ** 0.8


def slat(rng, first):
    """Une lame passe l'enroulement : un quart de case, plus appuyée au début de chaque case. Jamais deux fois la même."""
    out = np.zeros(count(0.2))
    plate = plate_ir(rng, rng.uniform(88, 132), 0.18, rng.uniform(0.060, 0.085), 900, f_max=2400, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(plate, rng.uniform(0.0013, 0.0021)), 0.0, (0.62 if first else 0.34) * rng.uniform(0.8, 1.2))
    if first:
        add_at(out, thump(92, 58, 0.02, 0.028, 0.004), 0.0, 0.30)
    return out


def shutter():
    """{partie: signal} de la porte à caisson, à la même échelle : « start » (une case), « loop » (quatre cases, périodique),
    « end » (butée). Une lame passe tous les 2 ticks, comme le rideau avance d'un quart de case."""
    rng = rng_for("shutter")
    n = count(SHUTTER_LOOP)
    room = space_ir(rng, 0.45, 0.5, 0.2, [(0.028, 0.3)], f_lo=70)
    loop = shutter_drive(n, rng, np.ones(n))
    for i in range(round(SHUTTER_LOOP / QUARTER)):
        x = slat(rng, i % 4 == 0)
        a = count(i * QUARTER + 0.004 + rng.uniform(0.0, 0.010))
        loop[(a + np.arange(len(x))) % n] += x
    wet = np.fft.irfft(np.fft.rfft(loop) * np.fft.rfft(np.concatenate([room, np.zeros(n)])[:n]), n)
    loop = loop + float(db_to_gain(-15.0)) * wet
    scale = float(db_to_gain(SOUNDS["shutter"].lufs - ts.loudness_lufs(loop, circular=True)))

    m = count(SHUTTER_START + lot1b.SWAP)
    t = times(m)
    start = shutter_drive(m, rng, np.maximum(smoothstep((t - 0.03) / 0.25), 1e-3))
    lock = plate_ir(rng, 128, 0.25, 0.12, 1300, f_max=3200, ring=0.2)
    add_at(start, struck(lock, 0.0010), 2 * bs.PRE_ROLL, 0.85)
    add_at(start, thump(100, 54, 0.03, 0.045, 0.004), 2 * bs.PRE_ROLL, 0.75)
    for i in range(1, 5):
        add_at(start, slat(rng, i == 4), i * QUARTER + 0.004, 0.5 + 0.12 * i)
    start = with_space(start, room, -15.0, m)
    start[:count(0.004)] *= raised_cosine(np.arange(count(0.004)) / count(0.004))
    start[-count(lot1b.SWAP):] *= swap()[1]

    m = count(1.15)
    t = times(m)
    end = 0.9 * shutter_drive(m, rng, np.maximum(1.0 - smoothstep(t / 0.16), 1e-3)) * (1.0 - smoothstep(t / 0.20))
    stop = hangar_panel(rng, 0.24)
    add_at(end, struck(stop, 0.0014), 0.055, 1.25)
    add_at(end, thump(86, 40, 0.035, 0.075, 0.004), 0.055, 1.10)
    add_at(end, crush(rng), 0.060, 0.60)
    add_at(end, struck(lock, 0.0011), 0.235, 0.50)
    add_at(end, thump(98, 60, 0.02, 0.030, 0.003), 0.235, 0.32)
    end = with_space(end, room, -14.0, m)
    end[:count(lot1b.SWAP)] *= swap()[0]
    fade = count(0.3)
    end[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)

    parts = {"start": np.concatenate([start, np.zeros(count(0.04))]), "loop": loop, "end": end}
    return {k: x * scale * ts.limiter_gain(x * scale, bs.LIMIT_DBFS, window=0.006, circular=k == "loop") for k, x in parts.items()}


# --------------------------------------------------------------------------------------
# Catalogue
# --------------------------------------------------------------------------------------
FAR_SECONDS = 1.6
Sound = namedtuple("Sound", "variants seconds lufs build")     # comme block_sounds.Sound
SOUNDS = {
    "metal_fall": Sound(3, 0.55, -21.0, metal_fall),
    "heavy_place_a": Sound(4, 0.55, -20.0, heavy_place_a),
    "heavy_place_b": Sound(4, 0.75, -20.0, heavy_place_b),
    "heavy_break_a": Sound(3, 0.55, -21.0, heavy_break_a),
    "heavy_break_b": Sound(3, 0.80, -21.0, heavy_break_b),
    "heavy_step": Sound(5, 0.26, -25.5, heavy_step),
    "heavy_hit": Sound(4, 0.20, -25.0, heavy_hit),
    "heavy_fall": Sound(3, 0.55, -20.0, heavy_fall),
    "window_place": Sound(4, 0.36, -22.0, window_place),
    "window_break": Sound(3, 0.42, -22.0, window_break),
    "window_step": Sound(5, 0.22, -26.5, window_step),
    "window_hit": Sound(4, 0.17, -25.5, window_hit),
    "window_fall": Sound(3, 0.50, -21.0, window_fall),
    "vent_toggle": Sound(1, 0.55, -24.0, vent_toggle),
    "drill_contact": Sound(5, bs.TOOL_SECONDS, -21.5, None),
    "weld_done": Sound(3, 0.45, -24.0, weld_done),
    "bullet_impact": Sound(5, 0.24, -23.0, bullet_impact),
    "explosion_a": Sound(3, 1.60, -17.0, explosion_a),
    "explosion_b": Sound(3, 2.80, -16.5, explosion_b),
    "reactor_a": Sound(1, 5.80, -13.5, reactor_a),
    "reactor_b": Sound(1, 5.40, -13.5, reactor_b),
    "reactor_fizzle": Sound(1, 1.40, -21.0, reactor_fizzle),
    "connector_eject": Sound(4, 0.24, -25.0, connector_eject),
    "gear_break": Sound(1, 1.25, -17.0, gear_break),
    "decompression": Sound(3, 1.70, -17.0, decompression),
    "bottle_fill": Sound(1, 0.85, -25.0, bottle_fill),
    "bottle_empty": Sound(1, 0.85, -26.0, bottle_empty),
    "collision": Sound(3, 1.70, -15.0, collision),
    "paint": Sound(3, 0.26, -29.0, paint),
    "ui_click": Sound(1, 0.07, -27.0, ui_click),
    "hangar_open": Sound(1, 1.80, -21.0, hangar_open),
    "hangar_close": Sound(1, 1.95, -20.0, hangar_close),
    "shutter": Sound(1, SHUTTER_LOOP, -23.0, None),
    "gatling_far": Sound(5, FAR_SECONDS, -26.0, None),
}
STYLED = {"heavy_place": "a", "heavy_break": "a", "explosion": "b", "reactor_blast": "a"}      # style joué dans les scènes mêlées
SHUTTER_PARTS = ("start", "loop", "end")
CONTINUOUS = tuple("shutter_" + part for part in SHUTTER_PARTS)


def files_of(name):
    if name == "shutter":
        return CONTINUOUS
    k = SOUNDS[name].variants
    return (name,) if k == 1 else tuple("%s_%d" % (name, i + 1) for i in range(k))


FILES = tuple(f for name in SOUNDS for f in files_of(name))


def gatling_far():
    """La gatling A gardée, entendue de loin : chaque fichier passe par le même filtre et le même lieu (lot1b.from_afar), et le
    même gain pour tous, pour que les coups gardent leurs écarts."""
    near = lot1b.synthesize(("gatling_a",))
    far = [bs.trimmed(lot1b.from_afar(near[f]), count(FAR_SECONDS)) for f in lot1b.files_of("gatling_a")]
    gain = float(db_to_gain(SOUNDS["gatling_far"].lufs - np.mean([bs.momentary_lufs(x) for x in far])))
    return {f: x * gain * ts.limiter_gain(x * gain, bs.LIMIT_DBFS) for f, x in zip(files_of("gatling_far"), far)}


def synthesize(names=None):
    """{fichier: signal avant encodage}."""
    out = {}
    for name in names or SOUNDS:
        s = SOUNDS[name]
        if name == "shutter":
            out.update({"shutter_" + part: x for part, x in shutter().items()})
        elif name == "gatling_far":
            out.update(gatling_far())
        elif name == "drill_contact":
            out.update(bs.tool_takes(bs.tool_texture("lot2." + name, s.lufs, drill_texture), files_of(name)))
        else:
            for f in files_of(name):
                out[f] = bs.leveled(present(bs.trimmed(s.build(rng_for(f)), count(s.seconds))), s.lufs)
    return out


def render(folder, names=None):
    os.makedirs(folder, exist_ok=True)
    return {f: lot1b.write(x, os.path.join(folder, f + ".ogg"), f == "shutter_loop") for f, x in synthesize(names).items()}


# --------------------------------------------------------------------------------------
# En situation : gestes, cadences, volumes et distances du jeu
# --------------------------------------------------------------------------------------
KEPT_LOT1 = ("metal_place", "metal_step", "door_open", "door_close", "button_accept", "button_deny", "ship_welder", "ship_grinder",
             "missile_launch")
KEPT_LOT1B = ("dismantle_b", "hit_a", "gatling_a")
GRIND_SECONDS = {"metal": 1.0, "heavy": 3.0, "window": 1.5}        # ArmorMaterial.fullSeconds / ConstructionSettings.grinderSpeed
WELD_SECONDS = 2.0                                                # bloc de métal courant, soudeuse à main


def files_for(sound, style=None):
    """Fichiers du son d'une ligne du plan, quel que soit son lot ; style : celui des sons à deux styles."""
    base = {"reactor_blast": "reactor"}.get(sound, sound)
    if sound in STYLED:
        return files_of("%s_%s" % (base, style or STYLED[sound]))
    if sound in lot1b.SOUNDS:
        return lot1b.files_of(sound)
    return bs.files_of(sound) if sound in bs.SOUNDS else (sound,) if sound in CONTINUOUS else files_of(sound)


class Scene:
    """Enchaînement en construction : `play` pose un événement du plan à un instant et à une distance."""

    def __init__(self, name):
        self.rng, self.events, self.last = rng_for("situation." + name), [], {}

    def play(self, t, event, blocks=1.5, style=None):
        sound = plan.BY_EVENT[event].sound
        files = [f for f in files_for(sound, style) if f != self.last.get(sound)] or files_for(sound, style)
        self.last[sound] = f = files[int(self.rng.integers(0, len(files)))]
        self.events.append((t, f, plan.heard(event, blocks)))

    def hold(self, t, event, seconds, blocks=1.5, interval=bs.TOOL_INTERVAL):
        """Son relancé à intervalle fixe ; le moteur audio démarre chaque son avec jusqu'à 20 ms de retard."""
        for i in range(round(seconds / interval)):
            self.play(t + i * interval + self.rng.uniform(0, 0.02), event, blocks)

    def walk(self, t, event, steps):
        for i in range(steps):                                     # 4,3 blocs/s, un pas tous les 1,67 bloc, sur un tick
            self.play(t + round(i * 0.386 / TICK) * TICK, event, 0.0)

    def grind(self, t, material, event, blocks=2.0, style=None):
        """La meuleuse à main jusqu'au retrait du bloc ; rend l'instant du retrait."""
        self.hold(t, "tool.hand_grinder", GRIND_SECONDS[material], blocks)
        self.play(t + GRIND_SECONDS[material], event, blocks, style)
        return t + GRIND_SECONDS[material]

    def gunfire(self, t, seconds, near=None, far=None):
        for i in range(round(seconds / bs.SHOT_INTERVAL)):
            at = t + i * bs.SHOT_INTERVAL + self.rng.uniform(0, 0.02)
            if near is not None:
                self.play(at, "weapon.gatling", near)
            if far is not None:
                self.play(at, "weapon.gatling_far", far)

    def impacts(self, t, seconds, blocks):
        for i in range(round(seconds / lot1b.SHOT)):               # une balle tous les 2 ticks, un son une fois sur trois
            if self.rng.integers(0, 3) == 0:
                self.play(t + i * lot1b.SHOT, "weapon.bullet_impact", blocks)


def stitched(audio, prefix, lead, seconds):
    """Son continu tel que le jeu le monterait : départ de `lead` s, boucle en fondu d'un tick, puis la fin en un tick."""
    start, loop, end = (audio[prefix + part] for part in ("start", "loop", "end"))
    a, n, k = count(lead), count(seconds), count(lot1b.SWAP)
    out = np.zeros(n + len(end))
    add_at(out, start[:n + k], 0.0)
    body = np.resize(loop, max(0, n + k - a))
    body[:k] *= swap()[0][:len(body)]
    add_at(out, body, a / SR)
    out[n:n + k] *= swap()[1]
    out[n + k:] = 0.0
    add_at(out, end, n / SR)
    return out


def scenes():
    """{enchaînement: Scene}. Chaque geste, cadence et distance est celui du jeu ; ce que dit la page vient d'ici."""
    out = {}

    def scene(name):
        out[name] = Scene(name)
        return out[name]

    def material(key, event, styles=("",)):
        """Pose, démontage, pas, frappe et chute d'une matière."""
        block = "block.%s." % event
        for style in styles:
            tail = "_" + style if style else ""
            s = scene(key + "_place" + tail)
            for t in (0.0, 0.2, 0.4, 0.6, 0.8, 1.5):               # clic tenu : un bloc tous les 4 ticks
                s.play(t, block + "place", 2.0, style or None)
            s = scene(key + "_break" + tail)
            done = s.grind(0.0, key, block + "break", 2.0, style or None)
            s.grind(done + 0.9, key, block + "break", 2.0, style or None)
        scene(key + "_step").walk(0.0, block + "step", 8)
        scene(key + "_hit").hold(0.0, block + "hit", 2.0, 2.0, lot1b.HIT_INTERVAL)
        fall(key, block)

    def fall(key, block):
        s = scene(key + "_fall")
        s.walk(0.0, block + "step", 4)
        s.play(2.1, block + "fall", 0.0)                            # six blocs de chute : 0,9 s dans le vide
        s.walk(3.1, block + "step", 4)

    fall("metal", "block.metal.")
    material("heavy", "heavy_armor", ("a", "b"))
    material("window", "armored_glass")

    s = scene("vent_toggle")
    s.play(0.0, "air_vent.toggle", 2.0)
    s.play(1.4, "air_vent.toggle", 2.0)
    s = scene("drill_contact")
    s.hold(0.0, "tool.hand_drill", 2.4, 2.0)
    s.hold(3.4, "tool.ship_drill", 2.4, 4.0)
    s = scene("weld_done")
    for t in (0.0, 2.6):
        s.hold(t, "tool.hand_welder", WELD_SECONDS, 2.0)
        s.play(t + WELD_SECONDS, "tool.weld_complete", 2.0)
    s = scene("bullet_impact")                                     # on te tire dessus : l'arme à 14 blocs, les balles à 3
    s.gunfire(0.0, 2.6, 14.0)
    s.impacts(0.05, 2.6, 3.0)
    for style in "ab":
        s = scene("explosion_" + style)
        s.play(0.0, "weapon.missile_launch", 2.0)
        s.play(0.4, "explosion.blast", 40.0, style)                # 50 m/s, puis 300 m/s² : 40 blocs en 8 ticks
        s.play(4.2, "explosion.blast", 8.0, style)
        s = scene("reactor_" + style)
        s.play(0.0, "explosion.blast", 40.0)
        s.play(0.0, "explosion.reactor", 40.0, style)
    s = scene("reactor_fizzle")
    s.play(0.0, "explosion.reactor_fizzle", 6.0)
    s = scene("connector_eject")
    s.hold(0.0, "connector.eject", 4.0, 3.0, 10 * TICK)
    s = scene("gear_break")
    s.play(0.0, "landing_gear.break", 5.0)
    s = scene("decompression")                                     # trois brèches le même tick, un son chacune
    for blocks in (3.0, 4.0, 5.0):
        s.play(0.0, "pressure.blowout", blocks)
    s = scene("bottle_fill")
    s.play(0.0, "gas_bottle.fill", 0.0)
    s.play(1.6, "gas_bottle.empty", 0.0)
    s = scene("collision")
    s.play(0.0, "explosion.collision", 12.0)
    s.play(2.6, "explosion.collision", 12.0)
    s = scene("paint")
    for i in range(7):
        s.play(0.35 * i, "tool.paint", 2.0)
    s = scene("ui_click")
    for t in (0.0, 0.5, 0.8, 1.6):
        s.play(t, "ui.click", 0.0)
    s = scene("hangar_open")
    s.play(0.0, "door.hangar.open", 5.0)
    s.play(3.0, "door.hangar.close", 5.0)
    s = scene("gatling_far")
    s.gunfire(0.0, 2.6, far=40.0)
    s.gunfire(5.0, 2.6, far=90.0)
    s = scene("gatling_near")
    s.gunfire(0.0, 2.6, near=3.0)

    # Scènes mêlées : sons gardés des lots 1 et 1 bis, et sons de ce lot
    s = scene("mix_wall")
    t = 0.0
    for _ in range(2):
        t = s.grind(t, "heavy", "block.heavy_armor.break") + 0.35
    s.walk(t + 0.5, "block.heavy_armor.step", 6)
    s.walk(t + 2.9, "block.metal.step", 5)
    s = scene("mix_build")
    for i, event in enumerate(("metal", "metal", "heavy_armor", "heavy_armor", "armored_glass", "armored_glass")):
        s.play(0.45 * i, "block.%s.place" % event, 2.0)
    s.hold(3.2, "tool.hand_welder", WELD_SECONDS, 2.0)
    s.play(3.2 + WELD_SECONDS, "tool.weld_complete", 2.0)
    s.walk(6.0, "block.metal.step", 3)
    s.walk(7.2, "block.heavy_armor.step", 3)
    s.walk(8.4, "block.armored_glass.step", 3)
    s.play(9.7, "button.accept", 1.5)
    s.play(9.75, "door.sliding.open", 2.0)
    s = scene("mix_fight")
    s.gunfire(0.0, 1.8, near=3.0)
    s.play(2.3, "weapon.missile_launch", 3.0)
    s.play(2.75, "explosion.blast", 45.0)
    s.impacts(4.2, 1.6, 4.0)
    s.play(5.9, "explosion.blast", 10.0)
    s.play(6.0, "pressure.blowout", 5.0)
    s.play(6.0, "pressure.blowout", 6.0)
    s.play(7.6, "button.accept", 1.5)
    s.play(7.65, "door.sliding.close", 3.0)
    return out


def shutter_scene(audio):
    """Une porte de quatre blocs se ferme (1,6 s), puis se rouvre."""
    out = np.zeros(count(6.2))
    for t in (0.0, 3.2):
        add_at(out, stitched(audio, "shutter_", SHUTTER_START, 4 * 8 * TICK), t, plan.heard("door.shutter.loop", 5.0))
    return out


def render_scenes(folder, audio):
    os.makedirs(folder, exist_ok=True)
    with tempfile.TemporaryDirectory() as aside:
        everything = {**bs.render(aside, KEPT_LOT1), **lot1b.render(aside, KEPT_LOT1B), **audio}
    mixed = {name: bs.mixdown(s.events, everything) for name, s in scenes().items()}
    mixed["shutter"] = shutter_scene(audio)
    return {name: bs.write_ogg(x, os.path.join(folder, name + ".ogg")) for name, x in mixed.items()}


# --------------------------------------------------------------------------------------
# Mesures
# --------------------------------------------------------------------------------------
def report(say, audio, played):
    say("%-20s %5s %7s %8s %7s %7s %6s %6s %6s %6s  %s" % ("fichier", "durée", "LUFS", "pic dBFS", "-20 dB", "centre", "grave", "médium",
                                                          "dur", "air", "variante la plus proche"))
    groups = {f: files_of(name) for name in SOUNDS if name != "shutter" for f in files_of(name)}
    for f, x in list(audio.items()) + [("> " + k, v) for k, v in played.items()]:
        b = bs.band_shares(x)
        near = min((bs.variant_distance(x, audio[g]) for g in groups.get(f, ()) if g != f and g in audio), default=None)
        say("%-20s %4.2fs %7.1f %8.1f %5.0fms %5.0fHz %5.0f%% %5.0f%% %5.0f%% %5.0f%%  %s" % (
            f, len(x) / SR, bs.momentary_lufs(x), gain_to_db(np.max(np.abs(x))), 1000 * bs.fall_time(x), centroid(x),
            *(100 * b[k] for k, _lo, _hi in bs.BANDS), "" if near is None else "%.1f dB / %.2f" % near))


# --------------------------------------------------------------------------------------
# Page d'écoute
# --------------------------------------------------------------------------------------
TITLE = "Sons des blocs, lot 2"
INTRO = ("Le reste des sons, dans le goût de tes derniers choix : lourd, grave, mat. Les numéros sont des enregistrements différents du "
         "même son. « En situation » le joue avec les vrais gestes, au volume et à la distance du jeu : c'est donc souvent plus bas. "
         "Quand il y a un A et un B, garde celui que tu préfères. Rien n'est encore installé dans le mod.")
WEAR = "On l'entend en marchant, sans s'accroupir."
FALL = "On l'entend quand une chute te blesse, donc au-delà de trois blocs, en plus du son de blessure de Minecraft."
STRIKE = "On l'entend quand tu tapes le bloc, main ou objet, tant que tu tiens le bouton. En survie, il ne casse jamais ainsi."
GONE = "On l'entend quand la meuleuse, à main ou de vaisseau, finit de démonter le bloc. En créatif, au premier clic."
# (famille, phrase, [(titre, quand, son, [(titre du bouton, détail, enchaînement)])])
CHOICES = (
    ("Ensemble", "Des sons gardés des lots 1 et 1 bis mêlés aux nouveaux, au volume du jeu.", (
        ("Démonter un mur, puis marcher dessus", "Deux blocs d'armure lourde à la meuleuse à main, trois secondes chacun.", None,
         (("Écouter", "meuleuse, démontage, pas sur l'armure puis sur le métal", "mix_wall"),)),
        ("Construire", "Métal, armure lourde, vitre blindée, soudure, puis la porte.", None,
         (("Écouter", "six poses, soudure, pas sur les trois matières, bouton, porte", "mix_build"),)),
        ("Se battre", "Gatling, missile, balles reçues, explosion, coque percée.", None,
         (("Écouter", "rafale, missile, impacts, explosion, air qui fuit, porte", "mix_fight"),)))),
    ("Armure lourde", "Plus massive que le bloc de métal, mêmes gestes.", (
        ("Pose A. La masse seule", "Elle se pose, bascule, et c'est tout.", "heavy_place_a", (("En situation", "clic tenu, puis un bloc seul", "heavy_place_a"),)),
        ("Pose B. La masse et ses verrous", "La même, puis deux gros verrous la prennent.", "heavy_place_b",
         (("En situation", "clic tenu, puis un bloc seul", "heavy_place_b"),)),
        ("Démontage A. Sourd", GONE, "heavy_break_a", (("En situation", "trois secondes de meuleuse à main, deux fois", "heavy_break_a"),)),
        ("Démontage B. L'acier plie", "La même occasion : un gémissement très grave, puis la chute.", "heavy_break_b",
         (("En situation", "trois secondes de meuleuse à main, deux fois", "heavy_break_b"),)),
        ("Pas", WEAR, "heavy_step", (("En situation", "huit pas à la marche", "heavy_step"),)),
        ("Frappe", STRIKE, "heavy_hit", (("En situation", "deux secondes, bouton tenu", "heavy_hit"),)),
        ("Chute", FALL, "heavy_fall", (("En situation", "quatre pas, six blocs de chute, quatre pas", "heavy_fall"),)))),
    ("Vitre blindée", "Verre feuilleté épais : un toc, jamais un bris clair.", (
        ("Pose", "La vitre entre dans son cadre.", "window_place", (("En situation", "clic tenu, puis une vitre seule", "window_place"),)),
        ("Démontage", GONE, "window_break", (("En situation", "une seconde et demie de meuleuse à main, deux fois", "window_break"),)),
        ("Pas", WEAR, "window_step", (("En situation", "huit pas à la marche", "window_step"),)),
        ("Frappe", STRIKE, "window_hit", (("En situation", "deux secondes, bouton tenu", "window_hit"),)),
        ("Chute", FALL, "window_fall", (("En situation", "quatre pas, six blocs de chute, quatre pas", "window_fall"),)))),
    ("Bloc de métal", "", (
        ("Chute", FALL, "metal_fall", (("En situation", "quatre pas, six blocs de chute, quatre pas", "metal_fall"),)),)),
    ("Portes de hangar", "", (
        ("Porte à caisson", "La porte de hangar actuelle : le rideau descend d'un bloc toutes les 0,4 s. Départ, mouvement qui dure le temps "
         "qu'il faut, arrivée.", "shutter", (("En situation", "quatre blocs : fermeture, puis ouverture", "shutter"),)),
        ("Ancienne porte : ouverture", "Celle des anciens mondes. Le panneau met 1,2 s.", "hangar_open",
         (("En situation", "ouverture, puis fermeture", "hangar_open"),)),
        ("Ancienne porte : fermeture", "Le panneau bute de tout son poids, puis le verrou prend.", "hangar_close", ()))),
    ("Explosions", "", (
        ("Explosion A. Coup de poing", "Un missile qui touche, ou un réservoir qui saute.", "explosion_a",
         (("En situation", "missile tiré, explosion à 40 blocs, puis une autre à 8 blocs", "explosion_a"),)),
        ("Explosion B. Qui roule", "La même occasion, avec un long roulement.", "explosion_b",
         (("En situation", "missile tiré, explosion à 40 blocs, puis une autre à 8 blocs", "explosion_b"),)),
        ("Réacteur A. Grondement qui enfle", "Un réacteur chargé est détruit. S'ajoute à l'explosion ordinaire.", "reactor_a",
         (("En situation", "petit réacteur, à 40 blocs", "reactor_a"),)),
        ("Réacteur B. Double détonation", "La même occasion : deux coups, puis la coque qui se tord.", "reactor_b",
         (("En situation", "petit réacteur, à 40 blocs", "reactor_b"),)),
        ("Réacteur étouffé", "Trop de réacteurs sautent à la suite : celui-ci ne fait que de la fumée.", "reactor_fizzle",
         (("En situation", "à 6 blocs", "reactor_fizzle"),)),
        ("Choc de vaisseau", "Un vaisseau percute quelque chose et y perd au moins un bloc.", "collision",
         (("En situation", "deux chocs, à 12 blocs", "collision"),)))),
    ("Armes", "", (
        ("Impact d'une balle", "Une balle touche un bloc, quel qu'il soit : une fois sur trois. Au-delà de 16 blocs, on n'entend rien.",
         "bullet_impact", (("En situation", "on te tire dessus : l'arme à 14 blocs, les balles à 3", "bullet_impact"),)),
        ("Gatling au loin", "La gatling que tu as choisie, entendue de loin. Rien n'est décidé : aujourd'hui elle se tait à 19 blocs.",
         "gatling_far", (("De près", "la rafale à 3 blocs, pour comparer", "gatling_near"),
                         ("De loin", "la même à 40 blocs, puis à 90", "gatling_far"))))),
    ("Outils", "", (
        ("Foreuse au contact", "La foreuse mord la roche ou le minerai. Le bruit de la pierre qui casse reste celui de Minecraft.",
         "drill_contact", (("En situation", "foreuse à main, puis foreuse de vaisseau à 4 blocs", "drill_contact"),)),
        ("Soudure achevée", "Le bloc est entièrement soudé.", "weld_done", (("En situation", "deux blocs soudés à la main", "weld_done"),)),
        ("Peinture", "Le pistolet à peinture change la couleur d'un bloc.", "paint", (("En situation", "sept blocs peints à la suite", "paint"),)))),
    ("Air et amarrage", "", (
        ("Bouche d'aération", "Clic accroupi sur la bouche, ou commande d'un terminal : elle change de sens.", "vent_toggle",
         (("En situation", "deux bascules", "vent_toggle"),)),
        ("Pièce percée", "Une pièce sous pression s'ouvre sur le vide. Un son par brèche, quatre au plus.", "decompression",
         (("En situation", "trois brèches d'un coup, à 3, 4 et 5 blocs", "decompression"),)),
        ("Éjection du connecteur", "Le connecteur jette des objets dehors : un son toutes les demi-secondes au plus.", "connector_eject",
         (("En situation", "quatre secondes d'éjection, à 3 blocs", "connector_eject"),)),
        ("Train d'atterrissage arraché", "Les patins cèdent sous l'effort.", "gear_break", (("En situation", "à 5 blocs", "gear_break"),)),
        ("Bouteille remplie", "Clic avec une bouteille sur un réservoir, un générateur ou une salle médicale.", "bottle_fill",
         (("En situation", "remplie, puis vidée dans la combinaison", "bottle_fill"),)),
        ("Bouteille vidée", "Tu verses la bouteille dans ta combinaison.", "bottle_empty", ()))),
    ("Écrans", "", (
        ("Clic", "Un bouton d'un écran du mod. Facultatif : garder le clic de Minecraft est tout aussi cohérent.", "ui_click",
         (("En situation", "quatre clics", "ui_click"),)),)),
)
PART_TEXT = {"shutter_start": "Départ", "shutter_loop": "Mouvement", "shutter_end": "Arrivée"}


def write_page(path, folder):
    families = []
    for family, note, sounds in CHOICES:
        rows = []
        for label, when, sound, played in sounds:
            files = files_of(sound) if sound else ()
            takes = [(PART_TEXT.get(f, "Écouter" if len(files) == 1 else str(i + 1)), f) for i, f in enumerate(files)]
            rows.append(bs.Row(label, when, takes, [(name, detail, SITUATION + "/" + clip) for name, detail, clip in played]))
        families.append((family, note, rows))
    return bs.write_page(path, folder, TITLE, INTRO, families, 45)


# --------------------------------------------------------------------------------------
# Programme
# --------------------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Génère les sons des blocs, lot 2 (synthèse pure, graine fixe).")
    ap.add_argument("--out", default=DEFAULT_OUT, help="dossier des .ogg (défaut : build/sound_previews/blocs_lot2)")
    ap.add_argument("--previews", default=ts.DEFAULT_PREVIEWS, help="dossier de la page (défaut : build/sound_previews)")
    ap.add_argument("--spectrograms", metavar="DOSSIER", help="écrire aussi un spectrogramme PNG par son")
    ap.add_argument("--only", nargs="+", choices=tuple(SOUNDS), help="ne rendre que ces sons (ni enchaînements ni page)")
    ap.add_argument("--quiet", action="store_true", help="n'afficher que les erreurs")
    args = ap.parse_args(argv)
    say = (lambda *a: None) if args.quiet else print

    audio = render(args.out, args.only)
    played = {} if args.only else render_scenes(os.path.join(args.out, SITUATION), audio)
    say("Sons : %s" % args.out)
    report(say, audio, played)
    if not args.only:
        os.makedirs(args.previews, exist_ok=True)
        path = os.path.join(args.previews, PAGE)
        say("Page d'écoute : %s (%.2f Mo)" % (path, write_page(path, args.out) / 1e6))
    if args.spectrograms:
        os.makedirs(args.spectrograms, exist_ok=True)
        for f, x in list(audio.items()) + [("situation_" + k, v) for k, v in played.items()]:
            bs.spectrogram_png(x, os.path.join(args.spectrograms, f + ".png"), f)
        say("Spectrogrammes : %s" % args.spectrograms)
    return 0


if __name__ == "__main__":
    sys.exit(main())
