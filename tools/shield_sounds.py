#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons du bouclier et du champ de force (docs/SHIELD_FIELD_DESIGN.md, « Sons ») : les onze que le mod fait entendre, en deux styles, à côté
de ceux de Minecraft qu'ils remplacent. Tout va dans build/sound_previews/ ; le joueur a choisi B, que block_sounds_install.py installe.

Goût du joueur (docs/BLOCK_SOUNDS_DESIGN.md) : lourd, grave, mat, résonance courte ; rien qui tinte, rien d'aigu, aucune note tenue, une
boucle discrète. Deux partis pris, du premier au dernier son, pour qu'on puisse aussi garder un style entier :

  A. électrique   contacteurs de puissance, courant qui gronde (surge) : décharges sourdes et irrégulières, de 10 à 110 par seconde,
                  dont la cadence dit l'effort. Trop irrégulières pour faire une note.
  B. pression     masse d'air et membrane tendue (membrane) : modes d'une peau, très amortis. Aucun grésillement.

« En situation » : chaque son est joué au moment, au volume et à la distance du jeu. La ligne « Avant » rejoue la même scène avec les sons
de Minecraft, lus sur ce PC dans les ressources du jeu : la page reste donc en local, elle ne se publie pas.

Synthèse pure à graine fixe, mêmes formats et mêmes contrôles que les sons des blocs, dont ce script reprend les briques.

Usage    : python -I -X utf8 tools/shield_sounds.py [--out DOSSIER] [--previews DOSSIER] [--assets DOSSIER] [--spectrograms DOSSIER]
                  [--only NOM ...] [--quiet]
Tests    : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_shield_sounds.py
"""
import argparse
import base64
import glob
import html
import json
import os
import sys
from collections import namedtuple

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import numpy as np  # noqa: E402

import block_sounds as bs  # noqa: E402
import block_sounds_lot1b as lot1b  # noqa: E402
import block_sounds_lot2 as lot2  # noqa: E402
import block_sounds_plan as plan  # noqa: E402
import thruster_sounds as ts  # noqa: E402
from block_sounds import SITUATION, TICK, add_at, burst, contact, convolve, count, grains, hull_tail, noise, plate_ir, \
    random_strike, struck, thump, times, unit_peak  # noqa: E402
from block_sounds_lot1b import jitter_db, muzzle_blast, saturate  # noqa: E402
from block_sounds_lot2 import crush, groan, present, shuttered_air  # noqa: E402
from thruster_sounds import SR, db_to_gain, freqs, gain_to_db, highpass, lowpass, raised_cosine, rms, shaped_noise, smoothstep, \
    tilt  # noqa: E402

DEFAULT_OUT = os.path.join(ts.DEFAULT_PREVIEWS, "bouclier_champ")
PAGE = "ecoute_bouclier_champ.html"
STYLES = ("a", "b")
HUM_SECONDS = 6.0                      # boucle du générateur
HUM_RANGE = plan.RANGES["shield.hum"]


def rng_for(name):
    return bs.rng_for("bouclier." + name)


# --------------------------------------------------------------------------------------
# Briques propres à ce lot
# --------------------------------------------------------------------------------------
def spark_kernels(rng, f_lo, f_hi, tau):
    """Trois décharges sourdes différentes : une seule, répétée, s'entendrait comme un grelot."""
    n = count(8 * tau)
    t = times(n)
    return [unit_peak(noise(n, rng, f_lo, f_hi, -0.6) * raised_cosine(t / 0.0012) * np.exp(-t / tau)) for _ in range(3)]


def surge(rng, seconds, start, end, f_lo=70, f_hi=620, tau=0.007, spread=0.40):
    """Courant qui gronde : décharges sourdes, de `start` à `end` par seconde, sur un lit de grave qui les suit. Crête 1."""
    out = np.zeros(count(seconds) + count(8 * tau) + count(0.02))
    for kernel in spark_kernels(rng, f_lo, f_hi, tau):
        force = grains(rng, seconds, lambda t: start * (end / start) ** (t / seconds) / 3.0, 0.0016, spread)
        add_at(out, convolve(force, kernel), 0.0)
    out = unit_peak(out)
    level = bs.envelope(out, 0.030, 0.002)
    bed = noise(len(out), rng, 45, 170, -0.6) * np.interp(times(len(out)), np.arange(len(level)) * 0.002, level)
    return unit_peak(out + 0.55 * bed / max(np.max(np.abs(bed)), 1e-9))


def shaped(x, points):
    """Enveloppe par segments [(instant, niveau)], sur toute la longueur de x."""
    at, level = zip(*points)
    return x * np.interp(times(len(x)), at, level)


def membrane(rng, f0, seconds=0.35, t60=0.20, f_damp=260.0):
    """Peau tendue (modes d'un tambour), si amortie qu'elle fait un coup sourd et pas une note. Énergie 1."""
    t = times(count(seconds))
    out = np.zeros(len(t))
    for i, ratio in enumerate((1.0, 1.594, 2.136, 2.296, 2.653, 2.918, 3.156, 3.501, 3.600, 4.060, 4.601)):
        f = f0 * ratio * (1.0 + 0.02 * rng.standard_normal())
        level = rng.lognormal(0.0, 0.35) / (1.0 + 0.45 * i) * rng.choice((-1.0, 1.0))
        out += level * np.sin(2 * np.pi * f * t) * np.exp(-6.91 * (1.0 + f / f_damp) / (t60 * rng.uniform(0.85, 1.15)) * t)
    return out / np.sqrt(np.sum(out * out))


def swell(rng, seconds, peak_at, f_lo, f_hi, power=1.6):
    """Masse d'air qui se pousse puis retombe : grave turbulent, sommet à `peak_at` s. Crête 1."""
    n = count(seconds)
    t = times(n)
    rise = np.minimum(1.0, t / peak_at) ** power
    fall = np.exp(-np.maximum(0.0, t - peak_at) / (0.22 * (seconds - peak_at)))
    rough = np.maximum(0.0, 1.0 + 0.35 * noise(n, rng, 6, 32, -0.3))
    return unit_peak(noise(n, rng, f_lo, f_hi, -0.8) * rough * rise * fall)


def contactor(rng, out, at, gain, f0=128.0, weight=88.0):
    """Contacteur de puissance : deux masses d'acier qui se collent, l'une après l'autre."""
    pole = plate_ir(rng, f0 * rng.uniform(0.95, 1.05), 0.25, 0.10, 900, f_max=2600, strike=random_strike(rng), ring=0.15)
    add_at(out, struck(pole, 0.0014), at, 0.70 * gain)
    add_at(out, thump(weight, 0.55 * weight, 0.025, 0.040, 0.004), at, 0.90 * gain)
    add_at(out, struck(pole, 0.0019), at + rng.uniform(0.030, 0.042), 0.34 * gain)


# --------------------------------------------------------------------------------------
# Bouclier
# --------------------------------------------------------------------------------------
def raise_a(rng):
    """Le contacteur colle, le courant monte dans la coque et se tait d'un coup sourd : l'enveloppe est en place."""
    out = np.zeros(count(1.5))
    contactor(rng, out, 0.0, 0.85)
    add_at(out, shaped(surge(rng, 0.80, 24, 74), [(0.0, 0.10), (0.55, 1.0), (0.74, 0.80), (0.86, 0.0)]), 0.06, 0.62)
    seat = 0.80
    add_at(out, thump(84, 38, 0.035, 0.085, 0.005), seat, 1.0)
    add_at(out, burst(rng, 0.30, 80, 520, 0.008, 0.050, -0.6), seat, 0.34)
    return hull_tail(saturate(out, 1.3), rng, 0.30, -19, f_lo=70, f_hi=800)


def raise_b(rng):
    """L'air se pousse autour du vaisseau, puis la membrane se tend d'un coup."""
    out = np.zeros(count(1.5))
    add_at(out, swell(rng, 1.15, 0.66, 45, 520), 0.0, 0.70)
    seat = 0.70
    skin = membrane(rng, 47, 0.45, 0.30)
    add_at(out, struck(skin, 0.0050), seat, 0.95)
    add_at(out, thump(74, 36, 0.04, 0.090, 0.007), seat, 0.80)
    add_at(out, shuttered_air(rng, 0.5, (160, 320, 640, 1280), 0.10, 0.020, 0.090, 110), seat + 0.01, 0.30)
    return hull_tail(saturate(out, 1.2), rng, 0.34, -18, f_lo=60, f_hi=700)


def full_a(rng):
    """La charge s'arrête : le contacteur s'ouvre, le courant s'éteint."""
    out = np.zeros(count(0.75))
    add_at(out, shaped(surge(rng, 0.30, 62, 22, f_hi=480), [(0.0, 0.8), (0.10, 0.5), (0.32, 0.0)]), 0.0, 0.34)
    contactor(rng, out, 0.045, 0.95, 142, 96)
    return hull_tail(out, rng, 0.20, -21, f_lo=90, f_hi=800)


def full_b(rng):
    """La pression est faite : une soupape se ferme, sourde."""
    out = np.zeros(count(0.75))
    add_at(out, shuttered_air(rng, 0.35, (150, 300, 600, 1200), 0.07, 0.030, 0.050, 120), 0.0, 0.42)
    add_at(out, struck(membrane(rng, 72, 0.3, 0.17), 0.0040), 0.070, 0.85)
    add_at(out, thump(92, 50, 0.03, 0.050, 0.006), 0.070, 0.70)
    return hull_tail(out, rng, 0.20, -21, f_lo=80, f_hi=700)


def hit_a(rng):
    """Le coup s'écrase sur le courant : un choc grave, puis la décharge qui s'étale et meurt."""
    out = np.zeros(count(0.55))
    add_at(out, thump(rng.uniform(112, 134), rng.uniform(46, 54), 0.022, rng.uniform(0.038, 0.050), 0.003), 0.0, 1.0)
    add_at(out, burst(rng, 0.14, 110, rng.uniform(560, 760), 0.003, rng.uniform(0.016, 0.024), -0.5), 0.0, 0.62)
    length = rng.uniform(0.18, 0.26)
    crackle = surge(rng, length, rng.uniform(95, 120), rng.uniform(34, 46), 120, 850, 0.005, 0.5)
    add_at(out, shaped(crackle, [(0.0, 1.0), (0.5 * length, 0.45), (length, 0.0)]), rng.uniform(0.006, 0.014), rng.uniform(0.44, 0.58))
    return hull_tail(saturate(out, 1.4), rng, 0.18, -21, f_lo=80, f_hi=800) * jitter_db(rng, 0.7)


def hit_b(rng):
    """Le coup s'enfonce dans la pression : une peau énorme qui encaisse, l'air chassé."""
    out = np.zeros(count(0.55))
    skin = membrane(rng, rng.uniform(56, 74), 0.35, rng.uniform(0.15, 0.21))
    add_at(out, struck(skin, rng.uniform(0.0030, 0.0046)), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, rng.uniform(0.0028, 0.0040), 0.16, 4, 0.018), 0.0, 0.50)
    add_at(out, shuttered_air(rng, 0.3, (140, 280, 560, 1120), rng.uniform(0.03, 0.05), 0.006, rng.uniform(0.030, 0.046), 100), 0.004,
           rng.uniform(0.40, 0.55))
    return hull_tail(saturate(out, 1.3), rng, 0.18, -21, f_lo=70, f_hi=650) * jitter_db(rng, 0.7)


def break_a(rng):
    """Tout le courant part d'un coup : détonation sourde, puis les décharges s'espacent jusqu'au silence."""
    out = np.zeros(count(1.9))
    add_at(out, muzzle_blast(rng, rng.uniform(0.0042, 0.0050), 0.5, 10, 0.040), 0.0, 1.0)
    add_at(out, thump(98, 33, 0.05, 0.12, 0.004), 0.0, 1.0)
    add_at(out, crush(rng, 0.09), 0.010, 0.50)
    fall = surge(rng, 1.25, 110, 9, 80, 700, 0.008, 0.5)
    add_at(out, shaped(fall, [(0.0, 1.0), (0.35, 0.62), (0.9, 0.30), (1.3, 0.10)]), 0.03, 0.78)
    return hull_tail(saturate(out, 1.5), rng, 0.45, -16, f_lo=60, f_hi=900)


def break_b(rng):
    """La membrane se déchire, l'air se rue dedans et retombe."""
    out = np.zeros(count(1.9))
    skin = membrane(rng, 41, 0.6, 0.36)
    add_at(out, struck(skin, 0.0032), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, rng.uniform(0.0050, 0.0062), 0.5, 7, 0.050), 0.0, 0.85)
    add_at(out, groan(rng, 0.30, 90, 30, skin, 0.5, 0.0024), 0.02, 0.50)
    rush = shuttered_air(rng, 1.6, (90, 180, 360, 720, 1100), 0.30, 0.045, 0.34, 60)
    add_at(out, rush, 0.02, 0.85)
    add_at(out, thump(60, 34, 0.04, 0.10, 0.008), 0.62, 0.42)
    return hull_tail(saturate(out, 1.4), rng, 0.50, -16, f_lo=60, f_hi=800)


def down_a(rng):
    """Le générateur disjoncte : le courant ralentit comme une grosse machine qu'on coupe, le contacteur retombe."""
    out = np.zeros(count(1.75))
    contactor(rng, out, 0.0, 0.80, 118, 84)
    fall = surge(rng, 1.15, 58, 7, 60, 520, 0.009, 0.35)
    add_at(out, shaped(fall, [(0.0, 0.6), (0.08, 1.0), (0.7, 0.62), (1.2, 0.18)]), 0.02, 0.74)
    contactor(rng, out, 1.16, 0.60, 104, 74)
    return hull_tail(saturate(out, 1.2), rng, 0.32, -18, f_lo=60, f_hi=750)


def down_b(rng):
    """La pression du générateur tombe : l'air s'échappe de plus en plus bas, un clapet retombe."""
    out = np.zeros(count(1.75))
    add_at(out, struck(membrane(rng, 58, 0.35, 0.22), 0.0045), 0.0, 0.62)
    add_at(out, shuttered_air(rng, 1.5, (80, 160, 320, 640, 1100), 0.34, 0.030, 0.40, 65), 0.0, 0.85)
    add_at(out, struck(membrane(rng, 49, 0.4, 0.24), 0.0060), 1.02, 0.60)
    add_at(out, thump(70, 38, 0.03, 0.065, 0.007), 1.02, 0.62)
    return hull_tail(saturate(out, 1.2), rng, 0.34, -18, f_lo=60, f_hi=650)


def circular(x, ir):
    n = len(x)
    return np.fft.irfft(np.fft.rfft(x) * np.fft.rfft(np.concatenate([ir, np.zeros(n)])[:n]), n)


def hum_a(n, rng):
    """Ronron du générateur : le même courant, très bas et feutré, dont la cadence flotte autour de 38 par seconde."""
    out = np.zeros(n)
    t = 0.0
    kernels = spark_kernels(rng, 55, 330, 0.011)
    pulses = np.zeros((3, n))
    drift = ts.lfo(n, rng, 0.17, 1.4, 0.6)
    while t < n / SR - 0.012:
        pulses[int(rng.integers(0, 3)), count(t)] += rng.lognormal(0.0, 0.32) * rng.choice((-1.0, 1.0))
        t += rng.uniform(0.6, 1.4) / (38.0 * (1.0 + 0.22 * drift[count(t)]))
    for row, kernel in zip(pulses, kernels):
        out += circular(row, convolve(contact(0.0022), kernel))
    f = freqs(n)
    bed = shaped_noise(n, rng, tilt(f, -0.8) * highpass(f, 42, 2) * lowpass(f, 210, 2)) * (1.0 + 0.25 * ts.lfo(n, rng, 0.3, 3.0, 0.5))
    return out / rms(out) + 0.8 * bed


def hum_b(n, rng):
    """Souffle du générateur : une pression basse qui respire lentement, sans rien qui bat."""
    f = freqs(n)
    breath = 1.0 + 0.30 * ts.lfo(n, rng, 0.17, 0.9, 0.6)
    low = shaped_noise(n, rng, tilt(f, -0.9) * highpass(f, 42, 2) * lowpass(f, 190, 2)) * breath
    air = shaped_noise(n, rng, tilt(f, -0.9) * highpass(f, 130, 2) * lowpass(f, 560, 2)) * (1.0 + 0.35 * ts.lfo(n, rng, 0.3, 2.2, 0.5))
    return low + 0.42 * air


# --------------------------------------------------------------------------------------
# Champ de force : la même matière, plus légère que le bouclier
# --------------------------------------------------------------------------------------
def on_a(rng):
    """Le relais colle, le courant court dans le cadre et tend le voile."""
    out = np.zeros(count(1.05))
    contactor(rng, out, 0.0, 0.62, 172, 112)
    add_at(out, shaped(surge(rng, 0.52, 34, 92, 110, 820, 0.006), [(0.0, 0.15), (0.34, 1.0), (0.50, 0.55), (0.58, 0.0)]), 0.035, 0.56)
    add_at(out, thump(104, 54, 0.03, 0.055, 0.005), 0.50, 0.72)
    return hull_tail(out, rng, 0.22, -20, f_lo=90, f_hi=900)


def on_b(rng):
    """L'air prend sa place dans le cadre, la toile se tend."""
    out = np.zeros(count(1.05))
    add_at(out, swell(rng, 0.72, 0.36, 80, 760, 1.3), 0.0, 0.60)
    add_at(out, struck(membrane(rng, 82, 0.35, 0.20), 0.0034), 0.38, 0.90)
    add_at(out, thump(98, 56, 0.03, 0.050, 0.006), 0.38, 0.55)
    return hull_tail(out, rng, 0.24, -20, f_lo=80, f_hi=800)


def off_a(rng):
    """Le relais s'ouvre, le courant se vide du cadre."""
    out = np.zeros(count(0.95))
    contactor(rng, out, 0.0, 0.72, 158, 104)
    add_at(out, shaped(surge(rng, 0.55, 80, 13, 90, 640, 0.007), [(0.0, 0.9), (0.2, 0.6), (0.58, 0.05)]), 0.015, 0.58)
    return hull_tail(out, rng, 0.22, -20, f_lo=80, f_hi=800)


def off_b(rng):
    """La toile se relâche, l'air retombe."""
    out = np.zeros(count(0.95))
    add_at(out, struck(membrane(rng, 70, 0.35, 0.20), 0.0042), 0.0, 0.85)
    add_at(out, shuttered_air(rng, 0.7, (110, 220, 440, 880), 0.14, 0.018, 0.13, 85), 0.0, 0.62)
    return hull_tail(out, rng, 0.24, -20, f_lo=70, f_hi=700)


def touch_a(rng):
    """Un corps entre dans le voile : le courant s'écarte, feutré."""
    out = np.zeros(count(0.42))
    length = rng.uniform(0.17, 0.23)
    field = surge(rng, length, rng.uniform(52, 66), rng.uniform(74, 96), 120, 700, 0.006, 0.45)
    add_at(out, shaped(field, [(0.0, 0.0), (0.05, 1.0), (0.6 * length, 0.6), (length, 0.0)]), 0.0, 0.62)
    add_at(out, thump(rng.uniform(118, 140), rng.uniform(66, 78), 0.025, rng.uniform(0.030, 0.042), 0.008), 0.004, 0.80)
    return hull_tail(out, rng, 0.14, -22, f_lo=100, f_hi=800)


def touch_b(rng):
    """Un corps pousse une toile épaisse."""
    out = np.zeros(count(0.42))
    add_at(out, struck(membrane(rng, rng.uniform(88, 112), 0.25, rng.uniform(0.11, 0.15)), rng.uniform(0.0055, 0.0080)), 0.0, 0.90)
    add_at(out, burst(rng, 0.24, rng.uniform(110, 150), rng.uniform(420, 620), rng.uniform(0.018, 0.028), rng.uniform(0.030, 0.045), -0.6), 0.0,
           rng.uniform(0.42, 0.55))
    return hull_tail(out, rng, 0.14, -22, f_lo=90, f_hi=700)


def pass_a(rng):
    """Le corps est de l'autre côté : le courant se referme derrière lui."""
    out = np.zeros(count(0.40))
    length = rng.uniform(0.15, 0.20)
    field = surge(rng, length, rng.uniform(100, 120), rng.uniform(46, 60), 130, 760, 0.005, 0.45)
    add_at(out, shaped(field, [(0.0, 0.3), (0.03, 1.0), (length, 0.0)]), 0.0, 0.66)
    add_at(out, thump(rng.uniform(100, 118), rng.uniform(58, 68), 0.02, 0.030, 0.006), rng.uniform(0.060, 0.085), 0.72)
    return hull_tail(out, rng, 0.14, -22, f_lo=100, f_hi=800)


def pass_b(rng):
    """L'air se referme derrière lui : un « foup » mat."""
    out = np.zeros(count(0.40))
    add_at(out, swell(rng, 0.24, rng.uniform(0.050, 0.070), 100, rng.uniform(620, 820), 1.2), 0.0, 0.62)
    close = rng.uniform(0.058, 0.078)
    add_at(out, struck(membrane(rng, rng.uniform(98, 122), 0.22, 0.11), 0.0050), close, 0.85)
    return hull_tail(out, rng, 0.14, -22, f_lo=90, f_hi=700)


def ship_a(rng):
    """Un vaisseau entre dans le voile : tout le courant du cadre se jette sur la coque et gronde."""
    out = np.zeros(count(1.95))
    add_at(out, thump(82, 36, 0.05, 0.12, 0.010), 0.0, 0.95)
    field = surge(rng, 1.45, rng.uniform(64, 72), rng.uniform(20, 26), 60, 560, 0.009, 0.5)
    add_at(out, shaped(field, [(0.0, 0.35), (0.16, 1.0), (0.75, 0.62), (1.45, 0.0)]), 0.01, 0.86)
    return hull_tail(saturate(out, 1.3), rng, 0.40, -17, f_lo=60, f_hi=750)


def ship_b(rng):
    """Un vaisseau enfonce la toile : la masse d'air pousse, la coque répond très bas."""
    out = np.zeros(count(1.95))
    add_at(out, struck(membrane(rng, 38, 0.6, 0.40), 0.0090), 0.0, 0.85)
    add_at(out, swell(rng, 1.65, 0.34, 42, 430, 1.0), 0.0, 0.95)
    hull = plate_ir(rng, 46, 0.45, 0.24, 520, f_max=1200, aspect=0.7, ring=0.15)
    add_at(out, groan(rng, 0.75, 34, 15, hull, 0.4, 0.0036), 0.28, 0.24)
    return hull_tail(saturate(out, 1.2), rng, 0.42, -17, f_lo=55, f_hi=650)


# --------------------------------------------------------------------------------------
# Catalogue
# --------------------------------------------------------------------------------------
Sound = namedtuple("Sound", "variants seconds lufs builders")
SOUNDS = {
    "shield_raise": Sound(1, 1.40, -20.0, (raise_a, raise_b)),
    "shield_full": Sound(1, 0.60, -24.0, (full_a, full_b)),
    "shield_hit": Sound(5, 0.45, -22.0, (hit_a, hit_b)),
    "shield_break": Sound(2, 1.80, -17.0, (break_a, break_b)),
    "shield_down": Sound(1, 1.65, -20.0, (down_a, down_b)),
    "shield_hum": Sound(1, HUM_SECONDS, -26.0, (hum_a, hum_b)),
    "field_on": Sound(1, 0.95, -23.0, (on_a, on_b)),
    "field_off": Sound(1, 0.85, -23.0, (off_a, off_b)),
    "field_touch": Sound(4, 0.34, -26.0, (touch_a, touch_b)),
    "field_pass": Sound(3, 0.32, -27.0, (pass_a, pass_b)),
    "field_ship": Sound(2, 1.80, -19.0, (ship_a, ship_b)),
}
ENTRIES = {e.sound: e for e in plan.PLAN if e.sound in SOUNDS}
PICKED = "b"                           # style choisi par le joueur le 2026-12-26, pour les onze
ITEM_VOLUME = 0.15                     # objet au sol qui traverse (0,5 pour un corps)
LOW_CHARGE_PITCH = 0.85                # coup sur un bouclier presque vide ; 1 quand il est plein


def files_of(name):
    """Fichiers d'un son et d'un style : « shield_hit_a » → shield_hit_a_1…"""
    k = SOUNDS[name[:-2]].variants
    return (name,) if k == 1 else tuple("%s_%d" % (name, i + 1) for i in range(k))


NAMES = tuple("%s_%s" % (sound, style) for sound in SOUNDS for style in STYLES)
FILES = tuple(f for name in NAMES for f in files_of(name))


def hum(name):
    """Boucle périodique au niveau voulu, pointes arrondies."""
    s = SOUNDS["shield_hum"]
    x = s.builders[STYLES.index(name[-1])](count(HUM_SECONDS), rng_for(name))
    x = 2.6 * np.tanh(x / rms(x) / 2.6)
    return x * float(db_to_gain(s.lufs - ts.loudness_lufs(x, circular=True)))


def synthesize(names=None):
    """{fichier: signal avant encodage}."""
    out = {}
    for name in names or NAMES:
        s = SOUNDS[name[:-2]]
        if name.startswith("shield_hum"):
            out[name] = hum(name)
            continue
        build = s.builders[STYLES.index(name[-1])]
        for f in files_of(name):
            out[f] = bs.leveled(present(bs.trimmed(build(rng_for(f)), count(s.seconds))), s.lufs)
    return out


def render(folder, names=None):
    os.makedirs(folder, exist_ok=True)
    return {f: lot1b.write(x, os.path.join(folder, f + ".ogg"), f.startswith("shield_hum")) for f, x in synthesize(names).items()}


# --------------------------------------------------------------------------------------
# Sons de Minecraft remplacés, lus sur ce PC pour la comparaison
# --------------------------------------------------------------------------------------
# son : [(fichiers de Minecraft, volume du code × volume de sounds.json, hauteur, portée en blocs à volume 1)]
VANILLA = {
    "shield_raise": (("block/beacon/activate",), 0.8, 1.2, 16.0),
    "shield_full": (("block/beacon/power1", "block/beacon/power2", "block/beacon/power3"), 0.7, 1.3, 16.0),
    "shield_hit": (tuple("block/amethyst/step%d" % (i + 1) for i in range(12)), 1.6, 1.1, 16.0),
    "shield_break": (("random/glass1", "random/glass2", "random/glass3"), 2.0, 0.6, 16.0),
    "shield_down": (("block/beacon/deactivate",), 1.5, 0.8, 16.0),
    "shield_hum": (("block/beacon/ambient",), 0.54, 1.4, 7.0),
    "field_on": (("block/beacon/activate",), 0.8, 1.4, 16.0),
    "field_off": (("block/beacon/deactivate",), 0.8, 1.2, 16.0),
    "field_touch": (tuple("block/amethyst/resonate%d" % (i + 1) for i in range(4)), 0.5, 1.5, 48.0),
    "field_pass": (("mob/illusion_illager/mirror_move1", "mob/illusion_illager/mirror_move2"), 0.35, 1.6, 16.0),
    "field_ship": (("block/beacon/power1", "block/beacon/power2", "block/beacon/power3"), 1.2, 0.6, 16.0),
}
DEFAULT_ASSETS = os.path.join(os.path.expanduser("~"), ".gradle", "caches", "fabric-loom", "assets")


def pitched(x, pitch):
    """Le son joué à une autre hauteur, comme le moteur audio : plus vite ou plus lentement."""
    if pitch == 1.0:
        return x
    at = np.arange(0, len(x) - 1, pitch)
    return np.interp(at, np.arange(len(x)), x)


def vanilla(assets):
    """{fichier de Minecraft: signal mono à 48 kHz} ; vide si les ressources du jeu ne sont pas sur ce PC."""
    indexes = sorted(glob.glob(os.path.join(assets, "indexes", "26.2-*.json")))
    if not indexes:
        return {}
    with open(indexes[-1], encoding="utf-8") as fh:
        objects = json.load(fh)["objects"]
    out = {}
    for files, _volume, _pitch, _range in VANILLA.values():
        for f in files:
            if f not in out:
                digest = objects["minecraft/sounds/%s.ogg" % f]["hash"]
                raw = ts.run([ts.tool("ffmpeg"), "-v", "error", "-i", os.path.join(assets, "objects", digest[:2], digest), "-f", "f32le",
                              "-ac", "1", "-ar", str(SR), "-"]).stdout
                out[f] = np.frombuffer(raw, dtype="<f4").astype(float)
    return out


# --------------------------------------------------------------------------------------
# En situation : moments, volumes et distances du jeu
# --------------------------------------------------------------------------------------
HIT_GAP = 4 * TICK                     # un son de coup tous les 4 ticks au plus (ShieldGeneratorBlockEntity.SOUND_GAP)
RISE_SECONDS = 3.0                     # 5 % de la réserve, à 60 s pour la remplir
CROSSING = 3 * TICK                    # du contact au passage du centre du corps, à la marche (0,65 bloc à 4,3 blocs/s)


class Scene:
    """Enchaînement : `style` vaut « a », « b » ou « avant » (sons de Minecraft)."""

    def __init__(self, name, style, bank):
        self.rng, self.style, self.bank, self.last = rng_for("situation." + name), style, bank, {}
        self.parts, self.bits = [], []

    def put(self, t, x, gain):
        self.parts.append((t, x, gain))

    def kept(self, t, event, blocks):
        """Un son du mod déjà choisi."""
        files = lot2.files_for(plan.BY_EVENT[event].sound)
        files = [f for f in files if f != self.last.get(event)] or files
        self.last[event] = f = files[int(self.rng.integers(0, len(files)))]
        self.put(t, self.bank[f], plan.heard(event, blocks))

    def play(self, t, sound, blocks, volume=None, pitch=1.0):
        """Un son de ce lot ; `pitch` : hauteur relative, 1 pour la hauteur ordinaire."""
        draw = self.rng.random()                                   # même tirage pour les trois versions
        if self.style == "avant":
            files, full, base, reach = VANILLA[sound]
            pitch, scale = base * pitch, 1.0
        else:
            files, entry = files_of("%s_%s" % (sound, self.style)), ENTRIES[sound]
            full, reach, scale = entry.volume, plan.BLOCK_RANGE, 1.0
        files = [f for f in files if f != self.last.get(sound)] or list(files)
        self.last[sound] = f = files[int(draw * len(files))]
        level = (full if volume is None else volume) * scale
        gain = min(1.0, level) * max(0.0, 1.0 - blocks / (reach * max(1.0, level)))
        self.bits.append((t, sound))
        self.put(t, pitched(self.bank[f], pitch), gain)

    def hum(self, t, seconds, blocks):
        """Le ronron tel que le jeu le joue : une boucle fondue ici, un son relancé toutes les 3 s avant."""
        if self.style == "avant":
            for i in range(int(np.ceil(seconds / 3.0))):
                self.play(t + 3.0 * i, "shield_hum", blocks)
            return
        x = np.resize(self.bank["shield_hum_" + self.style], count(seconds)).copy()
        fade = count(0.5)
        x[:fade] *= raised_cosine(np.arange(fade) / fade)
        x[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)
        self.bits.append((t, "shield_hum"))
        self.put(t, x, ENTRIES["shield_hum"].volume * max(0.0, 1.0 - blocks / HUM_RANGE))

    def walk(self, t, steps, event="block.metal.step"):
        for i in range(steps):
            self.kept(t + round(i * 0.386 / TICK) * TICK, event, 0.0)

    def cross(self, t, blocks=0.5):
        """Un corps passe : contact, puis passage du centre."""
        self.play(t, "field_touch", blocks)
        self.play(t + CROSSING, "field_pass", blocks)

    def hits(self, t, seconds, blocks, charge_from, charge_to):
        """Rafale sur le bouclier : un son par fenêtre de 4 ticks, plus grave quand la réserve baisse."""
        k = round(seconds / HIT_GAP)
        for i in range(k):
            charge = charge_from + (charge_to - charge_from) * i / max(1, k - 1)
            if self.style == "avant":
                pitch = (0.6 + 0.5 * charge) / VANILLA["shield_hit"][2]
            else:
                pitch = LOW_CHARGE_PITCH + (1.0 - LOW_CHARGE_PITCH) * charge
            self.play(t + i * HIT_GAP + self.rng.uniform(0, 0.02), "shield_hit", blocks, pitch=pitch)

    def gunfire(self, t, seconds, blocks):
        for i in range(round(seconds / bs.SHOT_INTERVAL)):
            self.kept(t + i * bs.SHOT_INTERVAL + self.rng.uniform(0, 0.02), "weapon.gatling", blocks)

    def mix(self):
        out = np.zeros(count(max(t + len(x) / SR for t, x, _g in self.parts) + 0.05))
        for t, x, gain in self.parts:
            add_at(out, x, t, gain)
        k = count(0.004)
        out[:k] *= raised_cosine(np.arange(k) / k)
        fade = count(0.05)
        out[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)
        return out * ts.limiter_gain(out, bs.LIMIT_DBFS)


def scene(name, style, bank):
    """L'enchaînement `name` ; chaque geste, cadence et distance est celui du jeu, et ce que dit la page vient d'ici."""
    s = Scene(name, style, bank)
    if name == "shield_raise":
        s.kept(0.0, "ui.click", 0.0)
        s.hum(0.1, 5.4, 3.0)
        s.play(RISE_SECONDS, "shield_raise", 3.0)
    elif name == "shield_full":
        s.hum(0.0, 4.5, 3.0)
        s.play(1.5, "shield_full", 3.0)
    elif name == "shield_hit":
        s.gunfire(0.0, 2.6, 14.0)
        s.hits(0.05, 2.6, 4.0, 1.0, 0.55)
        s.play(3.6, "shield_hit", 4.0, pitch=1.0)
    elif name == "shield_break":
        s.hits(0.0, 1.4, 4.0, 0.25, 0.0)
        s.play(1.4, "shield_break", 4.0)
        s.play(1.4, "shield_down", 10.0)
    elif name == "shield_down":
        s.hum(0.0, 1.5, 2.0)
        s.play(1.5, "shield_break", 18.0)
        s.play(1.5, "shield_down", 2.0)
    elif name == "shield_hum":
        s.hum(0.0, 6.0, 2.0)
        s.hum(6.0, 5.0, 6.0)
    elif name in ("field_on", "field_off"):
        s.play(0.0, "field_on", 2.0)
        s.play(2.2, "field_off", 2.0)
    elif name in ("field_touch", "field_pass"):
        for t in (0.0, 3.0):
            s.walk(t, 5)
            s.cross(t + 0.95)
    elif name == "field_ship":
        s.play(0.0, "field_ship", 8.0)
        s.play(0.6, "field_pass", 8.0)
    elif name == "mix_attack":
        s.hum(0.0, 6.4, 5.0)
        s.gunfire(0.8, 2.4, 14.0)
        s.hits(0.85, 2.4, 5.0, 0.9, 0.5)
        s.kept(3.7, "weapon.missile_launch", 24.0)
        s.play(4.3, "shield_hit", 6.0, pitch=0.9)
        s.gunfire(5.0, 1.4, 14.0)
        s.hits(5.05, 1.4, 5.0, 0.3, 0.0)
        s.play(6.45, "shield_break", 5.0)
        s.play(6.45, "shield_down", 5.0)
        s.kept(7.6, "weapon.bullet_impact", 4.0)
        s.kept(7.9, "weapon.bullet_impact", 4.0)
    elif name == "mix_hangar":
        s.play(0.0, "field_on", 4.0)
        s.walk(1.4, 6)
        s.cross(2.75)
        for i, t in enumerate((4.3, 4.5, 4.6)):                    # trois objets jetés à travers
            s.play(t, "field_touch", 2.0 + 0.5 * i, ITEM_VOLUME)
        s.play(5.6, "field_ship", 7.0)
        s.play(6.3, "field_pass", 7.0)
        s.play(8.6, "field_off", 4.0)
    elif name == "crowd_hits":                                     # dix vaisseaux sous le feu, plafonds du jeu appliqués
        for i in range(round(2.0 / HIT_GAP)):
            for j in range(MAX_HITS_NEAR):
                s.play(i * HIT_GAP + 0.005 * j, "shield_hit", 4.0 + 2.0 * j, pitch=LOW_CHARGE_PITCH + 0.03 * j)
    else:
        raise KeyError(name)
    return s


MAX_HITS_NEAR = 6                      # sons de coup par fenêtre de 4 ticks à portée d'oreille (ShieldSounds.MAX_HITS)
SCENES = tuple(SOUNDS) + ("mix_attack", "mix_hangar")


def sound_bank(folder, audio, originals):
    """Tout ce que jouent les enchaînements : ce lot, les sons du mod déjà choisis, ceux de Minecraft."""
    aside = os.path.join(folder, "gardes")
    kept = {**bs.render(aside, ("metal_step",)), **lot1b.render(aside, ("gatling_a",))}
    kept.update({f: ts.decode(kept_file(f)) for f in ("ui_click",) + tuple("bullet_impact_%d" % (i + 1) for i in range(5))
                 + tuple("missile_launch_%d" % (i + 1) for i in range(3))})
    return {**kept, **audio, **originals}


def kept_file(name):
    """Son installé dans le mod."""
    return os.path.join(ts.ASSETS, "sounds", "block", name + ".ogg")


def render_scenes(folder, bank, styles):
    os.makedirs(folder, exist_ok=True)
    out = {}
    for name in SCENES:
        for style in styles:
            f = "%s_%s" % (name, style)
            out[f] = bs.write_ogg(scene(name, style, bank).mix(), os.path.join(folder, f + ".ogg"))
    return out


# --------------------------------------------------------------------------------------
# Mesures
# --------------------------------------------------------------------------------------
def report(say, audio, played):
    say("%-20s %5s %7s %8s %7s %7s %6s %6s %6s %6s  %s" % ("fichier", "durée", "LUFS", "pic dBFS", "-20 dB", "centre", "grave", "médium",
                                                          "dur", "air", "petit HP ; variante la plus proche"))
    groups = {f: files_of(name) for name in NAMES for f in files_of(name)}
    for f, x in list(audio.items()) + [("> " + k, v) for k, v in played.items()]:
        b = bs.band_shares(x)
        loud = ts.loudness_lufs(x, circular=True) if f.startswith("shield_hum") else bs.momentary_lufs(x)
        near = min((bs.variant_distance(x, audio[g]) for g in groups.get(f, ()) if g != f and g in audio), default=None)
        say("%-20s %4.2fs %7.1f %8.1f %5.0fms %5.0fHz %5.0f%% %5.0f%% %5.0f%% %5.0f%%  %4.1f dB %s" % (
            f, len(x) / SR, loud, gain_to_db(np.max(np.abs(x))), 1000 * bs.fall_time(x), lot1b.centroid(x),
            *(100 * b[k] for k, _lo, _hi in bs.BANDS), lot2.small_speaker_loss(x), "" if near is None else "; %.1f dB / %.2f" % near))


# --------------------------------------------------------------------------------------
# Page d'écoute
# --------------------------------------------------------------------------------------
TITLE = "Bouclier et champ de force"
INTRO = ("Onze sons à choisir, un par moment du jeu. A est électrique : contacteurs, courant qui gronde. B est fait de pression : masse d'air, "
         "toile tendue. « En situation » joue le vrai geste, au volume et à la distance du jeu : c'est donc souvent plus bas. « Avant » est le "
         "son de Minecraft d'aujourd'hui, dans la même scène. Rien n'est encore installé dans le mod.")
Item = namedtuple("Item", "sound title when scene a b")
FAMILIES = (
    ("Bouclier", (
        Item("shield_raise", "Le bouclier se lève", "Trois secondes après l'allumage, ou quand il revient après avoir cédé.",
             "clic, ronron, puis le bouclier se lève, à 3 blocs", "Le courant monte, puis se pose d'un coup sourd.",
             "L'air se pousse, puis la membrane se tend."),
        Item("shield_full", "Réserve pleine", "La charge arrive à 100 %.", "le générateur à 3 blocs", "Le contacteur s'ouvre.", "Une soupape se ferme."),
        Item("shield_hit", "Il encaisse un coup", "Tir, explosion ou choc arrêté. Quatre ticks au moins entre deux sons, plus grave quand la réserve baisse.",
             "une gatling te vise à 14 blocs, les coups tombent à 4, puis un coup seul", "Un choc grave et la décharge qui s'étale.",
             "Une peau énorme qui encaisse."),
        Item("shield_break", "Il cède", "La réserve est vide. On l'entend là où le dernier coup a porté.",
             "la fin d'une rafale, le bouclier cède, le générateur disjoncte à 10 blocs", "Détonation sourde, les décharges s'espacent.",
             "La membrane se déchire, l'air se rue dedans."),
        Item("shield_down", "Le générateur disjoncte", "Au même instant, mais au générateur.", "tu es à 2 blocs du générateur",
             "Le courant ralentit comme une grosse machine qu'on coupe.", "La pression tombe, un clapet retombe."),
        Item("shield_hum", "Ronron du générateur", "En boucle, tant qu'il tourne. Il doit se faire oublier.", "six secondes à 2 blocs, puis à 6 blocs",
             "Un courant très bas et feutré.", "Une pression basse qui respire."))),
    ("Champ de force", (
        Item("field_on", "Le champ s'allume", "Clic sur le cadre, ou retour du courant.", "allumé, puis éteint, à 2 blocs",
             "Le relais colle, le courant court dans le cadre.", "L'air prend sa place, la toile se tend."),
        Item("field_off", "Le champ s'éteint", "Clic sur le cadre, ou réserve vide.", "allumé, puis éteint, à 2 blocs",
             "Le relais s'ouvre, le courant se vide.", "La toile se relâche."),
        Item("field_touch", "On entre dans le voile", "Joueur ou créature. Un objet jeté s'entend trois fois moins fort.",
             "tu traverses à la marche, deux fois : entrée, puis sortie", "Le courant s'écarte, feutré.", "Un corps pousse une toile épaisse."),
        Item("field_pass", "On ressort du voile", "Un instant après l'entrée.", "la même marche : entrée, puis sortie",
             "Le courant se referme.", "L'air se referme : un « foup » mat."),
        Item("field_ship", "Un vaisseau entre dans le voile", "Une fois par traversée.", "un vaisseau passe à 8 blocs",
             "Tout le courant du cadre gronde sur la coque.", "La toile s'enfonce, la coque répond très bas."))),
)
TOGETHER = (
    ("mix_attack", "Une attaque", "Ronron, rafale, missile arrêté, seconde rafale, le bouclier cède, les balles atteignent la coque."),
    ("mix_hangar", "Un passage de hangar", "Le champ s'allume, tu le traverses, trois objets jetés, un vaisseau entre, le champ s'éteint."),
)
ITEMS = tuple(item for _family, items in FAMILIES for item in items)
STYLE_TEXT = {"a": "A", "b": "B", "avant": "Avant"}

EXTRA_CSS = """
.sound { border-top: 1px solid var(--line); padding: 1rem 0 .4rem; }
.sound > h3 { font-size: 1.05rem; font-weight: 600; margin: 0 0 .1rem; }
.sound .row { border-top: 0; padding: .5rem 0; }
.keep { display: inline-flex; align-items: center; gap: .5rem; min-height: 2.75rem; cursor: pointer; font-weight: 600; }
.keep input { width: 1.15rem; height: 1.15rem; accent-color: var(--on); margin: 0; }
.keep span { font-weight: 400; color: var(--dim); font-size: .9rem; }
.none { color: var(--dim); font-weight: 400; }
.bottom { position: sticky; bottom: 0; background: var(--bg); border-top: 1px solid var(--line); }
.bottom > div { max-width: 60rem; margin: 0 auto; padding: .7rem 1.25rem; display: flex; gap: .9rem; align-items: center; flex-wrap: wrap; }
.bottom input { flex: 1 1 16rem; min-width: 0; font: inherit; color: var(--text); background: var(--key); border: 1px solid var(--line);
  border-radius: 4px; min-height: 2.75rem; padding: 0 .8rem; }
"""
BOTTOM = """<div class="bottom"><div><label for="answer">Ton choix</label>
<input id="answer" type="text" readonly placeholder="Coche A ou B pour chaque son">
<button id="copy" type="button">Copier</button></div></div>"""
EXTRA_JS = """
const answer = document.getElementById("answer"), copy = document.getElementById("copy");
document.addEventListener("change", e => {
  if (e.target.type !== "radio") return;
  answer.value = [...document.querySelectorAll("input[type=radio]:checked")].map(r => r.name.slice(3) + r.value).join("  ");
  copy.textContent = "Copier";
});
copy.addEventListener("click", async () => {
  answer.select();
  try { await navigator.clipboard.writeText(answer.value); } catch (e) { document.execCommand("copy"); }
  copy.textContent = "Copié";
});
"""


def write_page(path, folder, styles):
    """Page autonome : un bloc par son, une ligne par style et la ligne « Avant » ; le choix se copie en une ligne."""
    clips, out = {}, []

    def button(clip, text, label, detail=None):
        with open(os.path.join(folder, *clip.split("/")) + ".ogg", "rb") as fh:
            clips[clip] = base64.b64encode(fh.read()).decode("ascii")
        inner = html.escape(text) + ("<small>%s</small>" % html.escape(detail) if detail else "")
        return '<button type="button" data-clip="%s"%s aria-label="%s">%s</button>' % (clip, ' class="scene"' if detail else "",
                                                                                     html.escape(label), inner)

    out.append("<h2>Ensemble</h2><p>Les nouveaux sons parmi ceux du mod que tu as déjà choisis.</p>")
    for name, title, when in TOGETHER:
        out.append('<div class="sound"><h3>%s</h3><p>%s</p><div class="takes" style="justify-content:flex-start;padding:.6rem 0">%s</div></div>' % (
            html.escape(title), html.escape(when),
            "".join(button("%s/%s_%s" % (SITUATION, name, s), "Tout en " + STYLE_TEXT[s] if s in STYLES else "Avant",
                           "%s, %s" % (title, STYLE_TEXT[s])) for s in styles)))
    number = 0
    for family, items in FAMILIES:
        out.append("<h2>%s</h2>" % html.escape(family))
        for item in items:
            number += 1
            rows = []
            for style in styles:
                clip = "%s/%s_%s" % (SITUATION, item.sound, style)
                label = "%s, %s" % (item.title, STYLE_TEXT[style])
                if style in STYLES:
                    files = files_of("%s_%s" % (item.sound, style))
                    takes = "".join(button(f, "Écouter" if len(files) == 1 else str(i + 1), "%s, prise %d" % (label, i + 1))
                                    for i, f in enumerate(files))
                    head = '<label class="keep"><input type="radio" name="son%d" value="%s">%s <span>%s</span></label>' % (
                        number, STYLE_TEXT[style], STYLE_TEXT[style], html.escape(getattr(item, style)))
                    detail = item.scene
                else:
                    takes, detail = "", "la même scène, son de Minecraft"
                    head = '<label class="keep none"><input type="radio" name="son%d" value=" à refaire">Avant <span>Le son de Minecraft. Coche ici si ni A ni B ne te va.</span></label>' % number
                rows.append('<div class="row"><div>%s</div><div class="takes">%s</div><div class="scenes">%s</div></div>' % (
                    head, takes, button(clip, "En situation" if style in STYLES else "Avant", label + ", en situation", detail)))
            out.append('<div class="sound"><h3>%d. %s</h3><p>%s</p>%s</div>' % (number, html.escape(item.title), html.escape(item.when), "".join(rows)))
    text = bs.PAGE_HTML.replace("</style>", EXTRA_CSS + "</style>").replace("</main>", "</main>\n" + BOTTOM).replace("</script>", EXTRA_JS + "</script>")
    for key, value in (("TITLE", html.escape(TITLE)), ("INTRO", html.escape(INTRO)), ("VOLUME", "55"), ("ROWS", "\n".join(out)),
                       ("CLIPS", json.dumps(clips))):
        text = text.replace("@%s@" % key, value)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    return os.path.getsize(path)


# --------------------------------------------------------------------------------------
# Programme
# --------------------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Génère les sons du bouclier et du champ de force (synthèse pure, graine fixe).")
    ap.add_argument("--out", default=DEFAULT_OUT, help="dossier des .ogg (défaut : build/sound_previews/bouclier_champ)")
    ap.add_argument("--previews", default=ts.DEFAULT_PREVIEWS, help="dossier de la page (défaut : build/sound_previews)")
    ap.add_argument("--assets", default=DEFAULT_ASSETS, help="ressources de Minecraft, pour les lignes « Avant »")
    ap.add_argument("--spectrograms", metavar="DOSSIER", help="écrire aussi un spectrogramme PNG par son")
    ap.add_argument("--only", nargs="+", choices=NAMES, help="ne rendre que ces sons (ni enchaînements ni page)")
    ap.add_argument("--quiet", action="store_true", help="n'afficher que les erreurs")
    args = ap.parse_args(argv)
    say = (lambda *a: None) if args.quiet else print

    audio, played = render(args.out, args.only), {}
    if not args.only:
        originals = vanilla(args.assets)
        styles = STYLES + (("avant",) if originals else ())
        played = render_scenes(os.path.join(args.out, SITUATION), sound_bank(args.out, audio, originals), styles)
    say("Sons : %s" % args.out)
    report(say, audio, played)
    if not args.only:
        os.makedirs(args.previews, exist_ok=True)
        path = os.path.join(args.previews, PAGE)
        say("Page d'écoute : %s (%.2f Mo)" % (path, write_page(path, args.out, styles) / 1e6))
    if args.spectrograms:
        os.makedirs(args.spectrograms, exist_ok=True)
        for f, x in audio.items():
            bs.spectrogram_png(x, os.path.join(args.spectrograms, f + ".png"), f)
        say("Spectrogrammes : %s" % args.spectrograms)
    return 0


if __name__ == "__main__":
    sys.exit(main())
