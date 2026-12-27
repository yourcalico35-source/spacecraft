#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons des blocs, lot 1 bis : trois styles au choix (A, B, C) pour les trois sons du lot 1 que le joueur n'a pas aimés. Lot
d'ÉCOUTE, comme le lot 1 : tout va dans build/sound_previews/, rien dans les ressources du mod.

  démontage   le bloc disparaît sous la meuleuse (ancienne « casse »). En survie, un bloc de métal ne part pas autrement :
              A, la pièce se déboîte ; B, une plaque épaisse se pose, sourde ; C, un clac de fixation.
  frappe      on tape le bloc, main ou objet, sans jamais le casser ; joué par Minecraft au volume 0,25 (HIT_GAIN) :
              A, gant sur tôle épaisse ; B, petit choc d'outil ; C, à peine un contact.
  gatling     10 balles par seconde. A et C : un son tous les 4 ticks, comme aujourd'hui, qui contient les DEUX coups de ces
              4 ticks. B : son continu, en trois fichiers (départ, boucle, fin), à 50 coups par seconde comme un vrai canon
              rotatif.

Ce qui n'allait pas dans la gatling du lot 1, mesuré : enveloppes identiques d'un coup à l'autre (corrélation 0,95 et plus,
niveau au dixième de décibel), un grave fait d'un sinus qui glisse, 30 dB de chute en 150 ms (un trou entre deux coups, aucun
espace autour), et 5 coups par seconde pour 10 balles. D'où, dans les trois styles : une onde de bouche physique suivie de
ratés tirés au hasard (muzzle_blast) au lieu du sinus, des coups inégaux en niveau, en largeur et en couleur, un lieu autour
de l'arme (space_ir : échos francs, puis traîne dont l'aigu meurt le premier), et la bonne cadence.

Synthèse pure à graine fixe, mêmes formats que le lot 1 (voir block_sounds.py, dont ce script reprend les briques).

Usage    : python -I -X utf8 tools/block_sounds_lot1b.py [--out DOSSIER] [--previews DOSSIER] [--spectrograms DOSSIER]
                  [--quiet]
Tests    : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_block_sounds_lot1b.py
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
import thruster_sounds as ts  # noqa: E402
from block_sounds import SITUATION, TICK, add_at, burst, contact, convolve, count, grains, hull_tail, noise, plate_ir, \
    random_strike, struck, thump, times, unit_peak  # noqa: E402
from thruster_sounds import SR, db_to_gain, freqs, gain_to_db, raised_cosine, smoothstep  # noqa: E402

DEFAULT_OUT = os.path.join(ts.DEFAULT_PREVIEWS, "blocs_lot1b")
PAGE = "ecoute_blocs_lot1b.html"
HIT_GAIN = 0.25                        # MultiPlayerGameMode : (volume + 1) / 8
HIT_INTERVAL = 4 * TICK                # une frappe tous les 4 ticks tant que le bouton est tenu
SHOT = 2 * TICK                        # gatling : une balle tous les 2 ticks (BlockDefinitions.GATLING)
ROTARY_RATE = 50.0                     # style B : coups par seconde
ROTARY_BARRELS = 6
LOOP_SECONDS = 3.0                     # 150 coups, 25 tours de canons
START_SECONDS = 0.40                   # montée en régime, puis un tick de fondu vers la boucle
END_SECONDS = 2.40
FAR_DB = -20.0                         # gain à 40 blocs, le même pour les trois styles
SWAP = TICK                            # fondu entre deux fichiers du style B : un tick


def rng_for(name):
    return bs.rng_for("lot1b." + name)


# --------------------------------------------------------------------------------------
# Démontage terminé
# --------------------------------------------------------------------------------------
def small_steel(rng, f0, t60):
    """Petite pièce pleine (boulon, douille) : barre libre aux deux bouts, donc rangs 1 ; 2,76 ; 5,40."""
    t = times(count(0.2))
    out = np.zeros(len(t))
    for ratio, a in ((1.0, 1.0), (2.756, 0.45), (5.404, 0.16)):
        f = f0 * ratio * (1.0 + 0.01 * rng.standard_normal())
        out += a * np.sin(2 * np.pi * f * t) * np.exp(-6.91 * t * (1.0 + f / 6000.0) / t60)
    return out


def bounces(out, ir, width, t, gain, gap, rng, k=3):
    """Une pièce qui retombe : k rebonds de plus en plus rapprochés et faibles."""
    for _ in range(k):
        add_at(out, struck(ir, width * rng.uniform(0.85, 1.2)), t, gain * rng.uniform(0.8, 1.2))
        t += gap
        gap *= rng.uniform(0.55, 0.70)
        gain *= 0.42


def dismantle_a(rng):
    """Deux crans du verrou, la plaque glisse et se libère, deux ou trois boulons retombent."""
    out = np.zeros(count(0.85))
    latch = plate_ir(rng, rng.uniform(270, 320), 0.2, 0.10, strike=random_strike(rng), ring=0.2)
    sheet = plate_ir(rng, rng.uniform(125, 150), 0.35, 0.20, 1800, f_max=6000, strike=random_strike(rng), ring=0.25)
    second = rng.uniform(0.036, 0.050)
    add_at(out, struck(latch, 0.00050), 0.0, 0.50)
    add_at(out, struck(latch, 0.00065), second, 0.80)
    slide = convolve(noise(count(0.11), rng, 250, 2200, -0.6) * np.hanning(count(0.11)), sheet)
    add_at(out, unit_peak(slide), second + 0.010, 0.30)
    free = second + rng.uniform(0.095, 0.120)
    add_at(out, struck(sheet, 0.0010), free, 0.62)
    add_at(out, thump(115, 74, 0.02, 0.028), free, 0.45)
    t = free + rng.uniform(0.085, 0.110)
    for _ in range(int(rng.integers(2, 4))):
        bounces(out, small_steel(rng, rng.uniform(640, 980), 0.11), 0.00045, t, 0.24, 0.060, rng)
        t += rng.uniform(0.055, 0.090)
    return hull_tail(out, rng, 0.22, -19)


def dismantle_b(rng):
    """Une plaque épaisse se pose : contact long, modes graves étouffés, un peu d'air chassé dessous."""
    out = np.zeros(count(0.6))
    slab = plate_ir(rng, rng.uniform(58, 68), 0.25, 0.095, 900, f_max=2400, strike=random_strike(rng), ring=0.1)
    settle = rng.uniform(0.055, 0.080)
    add_at(out, struck(slab, rng.uniform(0.0015, 0.0019)), 0.0, 0.95)
    add_at(out, struck(slab, 0.0028), settle, rng.uniform(0.28, 0.40))
    add_at(out, thump(rng.uniform(84, 94), 50, 0.03, 0.045, 0.004), 0.0, 0.62)
    add_at(out, burst(rng, 0.30, 120, 700, 0.012, 0.050, -0.5), 0.004, 0.20)
    return hull_tail(out, rng, 0.16, -24, f_lo=80, f_hi=500)


def dismantle_c(rng):
    """Un clac de fixation : deux contacts d'acier à une dizaine de millisecondes, et plus rien."""
    out = np.zeros(count(0.4))
    clip = plate_ir(rng, rng.uniform(430, 620), 0.12, 0.050, 4000, strike=random_strike(rng), ring=0.1)
    seat = plate_ir(rng, rng.uniform(250, 380), 0.12, 0.050, 3000, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(clip, 0.00036), 0.0, 0.60)
    add_at(out, struck(seat, 0.00048), rng.uniform(0.008, 0.016), 1.0)
    add_at(out, thump(185, 130, 0.01, 0.011, 0.002), 0.010, 0.35)
    return hull_tail(out, rng, 0.09, -26, f_lo=250)


# --------------------------------------------------------------------------------------
# Frappe
# --------------------------------------------------------------------------------------
def hit_a(rng):
    """Gant sur tôle épaisse : contact mou de 5 à 8 ms, la tôle bouge à peine, un peu de cuir."""
    out = np.zeros(count(0.3))
    slab = plate_ir(rng, rng.uniform(72, 118), 0.2, rng.uniform(0.055, 0.090), 600, f_max=1300,
                    strike=random_strike(rng), ring=0.1)
    add_at(out, struck(slab, rng.uniform(0.0050, 0.0085)), 0.0, 0.80)
    add_at(out, thump(rng.uniform(98, 136), 80, 0.02, rng.uniform(0.014, 0.024), 0.005), 0.0, rng.uniform(0.30, 0.55))
    leather = burst(rng, 0.10, 200, 850, 0.003, rng.uniform(0.009, 0.016), -0.3)
    add_at(out, leather, rng.uniform(0.0, 0.004), rng.uniform(0.38, 0.55))
    return out


def hit_b(rng):
    """Petit choc d'outil : l'acier répond, doux et court, sans aigu ni boum."""
    out = np.zeros(count(0.4))
    steel = plate_ir(rng, rng.uniform(108, 145), 0.3, rng.uniform(0.25, 0.32), 1500, f_max=2600,
                     strike=random_strike(rng), ring=0.3)
    add_at(out, struck(steel, rng.uniform(0.0010, 0.0013)), 0.0, 1.0)
    add_at(out, struck(steel, 0.0016), rng.uniform(0.017, 0.026), rng.uniform(0.16, 0.26))
    return signal.sosfilt(signal.butter(3, 290, "high", fs=SR, output="sos"), out)


def hit_c(rng):
    """À peine un contact : un frôlement bref et étouffé, sans résonance."""
    out = np.zeros(count(0.2))
    add_at(out, burst(rng, 0.06, 240, 1050, 0.0025, rng.uniform(0.0055, 0.0080), -0.5), 0.0, 1.0)
    dead = plate_ir(rng, rng.uniform(170, 210), 0.08, 0.030, 900, f_max=1500, strike=random_strike(rng), ring=0.1)
    add_at(out, struck(dead, 0.0030), 0.001, 0.55)
    return out


# --------------------------------------------------------------------------------------
# Gatling : matière commune
# --------------------------------------------------------------------------------------
def muzzle_blast(rng, width, seconds, after, decay):
    """Un coup de canon. L'onde de bouche est celle de Friedlander, (1 − t/w)·e^(−t/w) : front raide, dépression lente,
    énergie autour de 1/(2πw) Hz et corps grave sans aucun sinus. La suivent `after` ondes plus petites, au hasard sur
    `decay` s : gaz qui se rallument, rebonds du souffle. C'est leur désordre qui rend chaque coup différent."""
    n = count(seconds)
    t = times(n)

    def wave(w):
        k = count(9 * w)
        return (1.0 - t[:k] / w) * np.exp(-t[:k] / w) * raised_cosine(t[:k] / 0.00012)
    out = np.zeros(n)
    add_at(out, wave(width), 0.0)
    for _ in range(after):
        at = min(rng.exponential(decay), seconds * 0.8)
        add_at(out, wave(width * rng.uniform(0.18, 0.75)), at,
               0.55 * np.exp(-at / decay) * rng.lognormal(0.0, 0.4) * rng.choice((-1.0, 1.0)))
    return out


def gas(rng, seconds, f_lo, f_hi, tau):
    """Souffle turbulent : bruit dont le niveau tremble lui-même, pas une bouffée lisse."""
    n = count(seconds)
    t = times(n)
    rough = np.maximum(0.0, 1.0 + 0.55 * noise(n, rng, 40, 260, 0.0))
    return unit_peak(noise(n, rng, f_lo, f_hi, -0.6) * rough * raised_cosine(t / 0.0015) * np.exp(-t / tau))


def space_ir(rng, seconds, t60_low, t60_high, echoes, f_lo=50.0):
    """Le lieu autour de l'arme, sans le son direct, énergie 1 : échos francs [(retard, gain)] étalés sur quelques
    millisecondes, puis traîne diffuse par octaves, de t60_low (63 Hz) à t60_high (4 kHz)."""
    n = count(seconds)
    t = times(n)
    out = np.zeros(n)
    for i, c in enumerate((63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0)):
        if c * 1.4 > f_lo:
            t60 = t60_low * (t60_high / t60_low) ** (i / 6.0)
            out += c ** 0.10 * noise(n, rng, c / 1.41, c * 1.41, 0.0, 3) * np.exp(-6.91 * t / t60)
    out *= smoothstep(t / 0.045)
    out /= np.sqrt(np.sum(out * out))
    for delay, gain in echoes:
        k = count(0.012)
        smear = noise(k, rng, 90, 1800.0 * np.exp(-delay / 0.15) + 300.0, -0.7) * np.hanning(k)
        add_at(out, smear / np.sqrt(np.sum(smear ** 2)), delay, gain)
    out *= 1.0 - raised_cosine((t - 0.75 * seconds) / (0.25 * seconds))
    return out / np.sqrt(np.sum(out * out))


def with_space(x, ir, level_db, n):
    """Le son direct et ce que le lieu renvoie (niveau d'énergie relatif), sur n échantillons."""
    out = np.zeros(n)
    add_at(out, x, 0.0)
    add_at(out, convolve(x, ir), 0.0, float(db_to_gain(level_db)))
    return out


def saturate(x, drive):
    """Saturation douce qui garde l'échelle : épaissit les crêtes, laisse la traîne intacte."""
    return np.tanh(drive * x) / drive


def jitter_db(rng, spread):
    return float(db_to_gain(spread * np.clip(rng.standard_normal(), -1.8, 1.8)))


# --------------------------------------------------------------------------------------
# Gatling A : canon automatique lourd
# --------------------------------------------------------------------------------------
def heavy_shot(rng):
    out = np.zeros(count(0.24))
    w = rng.uniform(0.0014, 0.0019)
    add_at(out, muzzle_blast(rng, w, 0.16, 8, 0.009), 0.0, 1.0)
    add_at(out, muzzle_blast(rng, rng.uniform(0.0036, 0.0044), 0.16, 2, 0.010), 0.0008, 0.60)     # la poussée dans la poitrine
    add_at(out, gas(rng, 0.20, 130, rng.uniform(2000, 3000), rng.uniform(0.010, 0.014)), 0.001, rng.uniform(0.65, 0.85))
    breech = plate_ir(rng, rng.uniform(105, 125), 0.16, 0.10, 1500, f_max=4500, strike=random_strike(rng), ring=0.2)
    add_at(out, struck(breech, 0.0008), rng.uniform(0.030, 0.042), rng.uniform(0.13, 0.20))
    return out * jitter_db(rng, 0.9)


def gatling_a(rng):
    """Deux coups à 0,1 s, le second un peu plus sourd ; le lieu renvoie un grondement d'une seconde."""
    out = np.zeros(count(0.40))
    add_at(out, heavy_shot(rng), 0.0, 1.0)
    second = signal.sosfilt(signal.butter(1, 3200, "low", fs=SR, output="sos"), heavy_shot(rng))
    add_at(out, second, SHOT + rng.uniform(-0.002, 0.002), 0.90)
    place = space_ir(rng, 1.1, 1.5, 0.35, [(rng.uniform(0.11, 0.14), 0.32), (rng.uniform(0.24, 0.30), 0.24)])
    return with_space(saturate(out, 1.3), place, -15.0, count(1.3))


# --------------------------------------------------------------------------------------
# Gatling C : mitrailleuse sèche et mécanique
# --------------------------------------------------------------------------------------
def dry_shot(rng):
    out = np.zeros(count(0.12))
    add_at(out, muzzle_blast(rng, rng.uniform(0.00040, 0.00054), 0.05, 6, 0.004), 0.0, 1.0)
    add_at(out, gas(rng, 0.06, 420, rng.uniform(2200, 3200), rng.uniform(0.007, 0.010)), 0.0005, rng.uniform(0.35, 0.50))
    bolt = plate_ir(rng, rng.uniform(170, 260), 0.10, 0.045, 3000, f_max=6000, strike=random_strike(rng), ring=0.2)
    back = rng.uniform(0.022, 0.028)
    add_at(out, struck(bolt, 0.00050), back, rng.uniform(0.42, 0.58))              # la culasse recule
    add_at(out, struck(bolt, 0.00042), back + rng.uniform(0.028, 0.034), rng.uniform(0.55, 0.75))    # et revient
    return out * jitter_db(rng, 0.8)


def gatling_c(rng):
    """Deux coups à 0,1 s ; un lieu proche et court : l'écho de la coque."""
    out = np.zeros(count(0.25))
    add_at(out, dry_shot(rng), 0.0, 1.0)
    add_at(out, dry_shot(rng), SHOT + rng.uniform(-0.002, 0.002), 1.0)
    out = signal.sosfilt(signal.butter(2, 240, "high", fs=SR, output="sos"), out)
    place = space_ir(rng, 0.48, 0.55, 0.28, [(rng.uniform(0.030, 0.045), 0.35)], f_lo=250)
    return with_space(saturate(out, 1.2), place, -13.0, count(0.72))


# --------------------------------------------------------------------------------------
# Gatling B : canon rotatif, son continu
# --------------------------------------------------------------------------------------
WHINE_HZ = 415.0                       # moteur à plein régime
WHINE_PARTIALS = ((0.5, 0.35), (1.0, 1.0), (1.51, 0.30), (2.0, 0.55), (3.0, 0.30), (4.02, 0.14), (5.0, 0.07))


def whine(phase, rng):
    """Moteur électrique et engrenages : partiels sur une même phase, celle de la rotation."""
    return sum(a * np.sin(r * phase + rng.uniform(0, 6.283)) for r, a in WHINE_PARTIALS)


def rotary_shot(rng, barrel):
    """Un coup parmi cinquante par seconde ; chacun des six canons a sa largeur et son niveau."""
    own = bs.rng_for("lot1b.barrel.%d" % (barrel % ROTARY_BARRELS))
    w, level = 0.00085 * own.uniform(0.85, 1.20), own.uniform(0.85, 1.15)
    out = np.zeros(count(0.09))
    add_at(out, muzzle_blast(rng, w * rng.uniform(0.94, 1.06), 0.06, 5, 0.007), 0.0, 1.0)
    add_at(out, gas(rng, 0.08, 160, 3400, 0.012), 0.0005, 0.50)
    return out * level * jitter_db(rng, 0.7)


def swap():
    """(montée, descente) d'un fondu d'un tick à puissance constante, sans cassure à ses bouts."""
    angle = 0.5 * np.pi * raised_cosine(np.arange(count(SWAP)) / count(SWAP))
    return np.sin(angle), np.cos(angle)


def gatling_b():
    """{partie: signal} du canon rotatif, à la même échelle : « start » (montée en régime, tire dès l'instant 0), « loop »
    (périodique), « end » (l'écho des derniers coups, le moteur qui retombe, les canons qui s'arrêtent, les douilles)."""
    rng = rng_for("gatling_b")
    n = count(LOOP_SECONDS)
    place = space_ir(rng, 1.3, 1.5, 0.35, [(0.085, 0.30), (0.19, 0.25)])
    far = float(db_to_gain(-8.0))

    # boucle : coups et lieu posés circulairement, moteur à nombre entier de tours
    shots = np.zeros(n)
    total = round(LOOP_SECONDS * ROTARY_RATE)
    for i in range(total):
        x = rotary_shot(rng, i)
        a = count(i / ROTARY_RATE + rng.normal(0.0, 0.0007))
        shots[(a + np.arange(len(x))) % n] += x
    shots = saturate(shots, 0.8)
    wet = np.fft.irfft(np.fft.rfft(shots) * np.fft.rfft(np.concatenate([place, np.zeros(n)])[:n]), n)
    _rate, phase, _k = ts.integer_cycles(WHINE_HZ * (1.0 + 0.006 * ts.lfo(n, rng, 0.4, 9.0, 0.6)))
    phase = 2.0 * np.round(phase[-1] / (4 * np.pi)) * 2 * np.pi * phase / (phase[-1] + phase[1])     # tours pairs (rang 0,5)
    motor = sum(a * np.sin(round(2 * r) / 2 * phase + p) for (r, a), p in zip(WHINE_PARTIALS, (0, 1, 2, 3, 4, 5, 6)))
    air = ts.shaped_noise(n, rng, ts.highpass(freqs(n), 500, 2) * ts.lowpass(freqs(n), 1500, 2))
    motor_level = 0.055
    loop = shots + far * wet + motor_level * (motor + 0.4 * air)
    scale = float(db_to_gain(SOUNDS["gatling_b"].lufs - ts.loudness_lufs(loop, circular=True)))
    for _ in range(4):
        y = loop * scale
        y = y * ts.limiter_gain(y, bs.LIMIT_DBFS, window=0.006, circular=True)
        scale *= float(db_to_gain(SOUNDS["gatling_b"].lufs - ts.loudness_lufs(y, circular=True)))
    parts = {"loop": loop * scale * ts.limiter_gain(loop * scale, bs.LIMIT_DBFS, window=0.006, circular=True)}

    # départ : la cadence et le moteur montent ensemble ; le premier coup part tout de suite
    m = count(START_SECONDS + SWAP)
    t = times(m)
    speed = 0.22 + 0.78 * smoothstep(t / 0.38)
    dry = np.zeros(m)
    at, i = 2 * bs.PRE_ROLL, 0                                                     # marge pour le pré-écho du codage
    while at < m / SR:
        add_at(dry, rotary_shot(rng, i), at, 1.15 if i == 0 else 1.0)
        at += 1.0 / (ROTARY_RATE * speed[min(count(at), m - 1)]) * rng.uniform(0.95, 1.05)
        i += 1
    dry = saturate(dry, 0.8)
    turn = 2 * np.pi * np.cumsum(WHINE_HZ * speed) / SR
    lead = 1.0 + 3.5 * (1.0 - smoothstep((t - 0.12) / 0.28))                      # moteur devant, puis couvert par le tir
    start = with_space(dry, place, -8.0, m) + motor_level * lead * whine(turn, rng) * raised_cosine(t / 0.04)
    start[-count(SWAP):] *= swap()[1]
    parts["start"] = np.concatenate([start, np.zeros(count(0.04))]) * scale        # un bloc Vorbis de silence : fin nette

    # fin : une seconde de tir passé résonne encore ; la suite est mécanique
    m = count(END_SECONDS)
    t = times(m)
    past = np.zeros(count(1.0))
    for i in range(round(ROTARY_RATE) - 3):
        add_at(past, rotary_shot(rng, i), i / ROTARY_RATE)
    echo = convolve(saturate(past, 0.8), place)[len(past):][:m]
    end = np.zeros(m)
    add_at(end, echo, 0.0, far)
    speed = np.exp(-t / 0.50) * (1.0 - smoothstep((t - 1.05) / 0.45))
    turn = 2 * np.pi * np.cumsum(WHINE_HZ * speed * (1.0 + 0.004 * noise(m, rng, 4, 30, -0.5))) / SR
    end += motor_level * 1.7 * whine(turn, rng) * speed ** 0.45 * (1.0 - smoothstep((t - 0.95) / 0.55))
    barrels = plate_ir(rng, 330, 0.12, 0.06, 2200, f_max=5000, ring=0.2)
    clicks = convolve(grains(rng, 1.35, lambda s: ROTARY_RATE * max(0.10, float(np.exp(-s / 0.50))), 0.0006, 0.3), barrels)
    add_at(end, unit_peak(clicks), 0.02, 0.16)
    add_at(end, struck(barrels, 0.0009), 1.42, 0.22)
    add_at(end, thump(120, 78, 0.02, 0.03), 1.42, 0.20)
    at = 0.10
    for _ in range(9):                                                             # douilles de laiton, sur la coque
        bounces(end, small_steel(rng, rng.uniform(1150, 1900), rng.uniform(0.09, 0.14)), 0.00025, at, 0.085, 0.085, rng, 4)
        at += rng.uniform(0.07, 0.21)
    end[:count(SWAP)] *= swap()[0]
    fade = count(0.5)
    end[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)
    parts["end"] = end * scale
    for part in ("start", "end"):
        parts[part] = parts[part] * ts.limiter_gain(parts[part], bs.LIMIT_DBFS, window=0.006)
    return parts


# --------------------------------------------------------------------------------------
# Catalogue
# --------------------------------------------------------------------------------------
Style = namedtuple("Style", "variants seconds lufs build")     # comme block_sounds.Sound ; gatling_b : sonie tenue
SOUNDS = {
    "dismantle_a": Style(3, 0.60, -22.0, dismantle_a),
    "dismantle_b": Style(3, 0.40, -22.0, dismantle_b),
    "dismantle_c": Style(3, 0.30, -26.0, dismantle_c),
    "hit_a": Style(4, 0.18, -25.0, hit_a),
    "hit_b": Style(4, 0.20, -27.0, hit_b),
    "hit_c": Style(4, 0.10, -32.0, hit_c),
    "gatling_a": Style(5, 1.20, -18.5, gatling_a),
    "gatling_b": Style(1, LOOP_SECONDS, -16.0, None),
    "gatling_c": Style(5, 0.65, -20.0, gatling_c),
}
ROTARY_PARTS = ("start", "loop", "end")


def files_of(name):
    if name == "gatling_b":
        return tuple("gatling_b_" + part for part in ROTARY_PARTS)
    return tuple("%s_%d" % (name, i + 1) for i in range(SOUNDS[name].variants))


FILES = tuple(f for name in SOUNDS for f in files_of(name))


def synthesize(names=None):
    """{fichier: signal avant encodage}."""
    out = {}
    for name in names or SOUNDS:
        s = SOUNDS[name]
        if name == "gatling_b":
            out.update({"gatling_b_" + part: x for part, x in gatling_b().items()})
            continue
        for f in files_of(name):
            out[f] = bs.leveled(bs.trimmed(s.build(rng_for(f)), count(s.seconds)), s.lufs)
    return out


def write(x, path, loop=False):
    """Encode et contrôle ; une boucle est codée avec sa propre suite, pour un raccord sans saut."""
    if not loop:
        return bs.write_ogg(x, path)
    ts.encode_ogg(x, path, x)
    y = ts.decode(path)
    if len(y) != len(x) or gain_to_db(np.max(np.abs(y))) > bs.PEAK_CEILING_DBFS:
        raise SystemExit("%s : boucle hors normes" % path)
    return y


def render(folder, names=None):
    os.makedirs(folder, exist_ok=True)
    return {f: write(x, os.path.join(folder, f + ".ogg"), f == "gatling_b_loop") for f, x in synthesize(names).items()}


# --------------------------------------------------------------------------------------
# En situation
# --------------------------------------------------------------------------------------
BURSTS = ((0.0, 0.5), (1.9, 2.5))      # (début, durée) : une rafale courte, une longue


def rotary_burst(audio, seconds):
    """Une rafale du style B telle que le jeu la monterait : départ, boucle en fondu d'un tick, puis la fin en un tick."""
    start, loop, end = (audio["gatling_b_" + part] for part in ROTARY_PARTS)
    a, n, k = count(START_SECONDS), count(seconds), count(SWAP)
    out = np.zeros(n + len(end))
    add_at(out, start[:n + k], 0.0)                                                # rafale très courte : départ interrompu
    body = np.resize(loop, max(0, n + k - a))
    body[:k] *= swap()[0]
    add_at(out, body, a / SR)
    out[n:n + k] *= swap()[1]
    out[n + k:] = 0.0
    add_at(out, end, n / SR)
    return out


def gatling_scene(name, audio):
    """Rafale de 0,5 s, pause, rafale de 2,5 s et sa fin."""
    rng = rng_for("situation." + name)
    out = np.zeros(count(BURSTS[-1][0] + BURSTS[-1][1] + END_SECONDS + 0.1))
    for start, seconds in BURSTS:
        if name == "gatling_b":
            add_at(out, rotary_burst(audio, seconds), start)
        else:
            k = round(seconds / bs.SHOT_INTERVAL + 0.49)
            for i, f in enumerate(bs.pick_from(files_of(name), k, rng)):
                add_at(out, audio[f], start + i * bs.SHOT_INTERVAL + rng.uniform(0, 0.02))
    return out[:np.nonzero(np.abs(out) > 1e-5)[0][-1] + count(0.05)]


def from_afar(x):
    """La même chose entendue de loin : l'air et le relief mangent l'aigu et le claquement, l'écho prend le dessus.
    Filtre et réverbération seulement (linéaire) : appliqué aux fichiers un par un, il donnerait le même résultat."""
    y = signal.sosfilt(signal.butter(1, 700, "low", fs=SR, output="sos"), x)
    y = signal.sosfilt(signal.butter(1, 2600, "low", fs=SR, output="sos"), y)
    y = signal.sosfilt(signal.butter(2, 45, "high", fs=SR, output="sos"), y)
    place = space_ir(rng_for("afar"), 1.8, 1.9, 0.40, [(0.13, 0.35), (0.31, 0.30), (0.52, 0.18)])
    n = len(x) + len(place)
    out = with_space(y, place, -3.0, n) * float(db_to_gain(FAR_DB))
    fade = count(0.3)
    out[-fade:] *= raised_cosine(np.arange(fade)[::-1] / fade)
    return out


def limited(x):
    return x * ts.limiter_gain(x, bs.LIMIT_DBFS)


def scenes(audio, lot1):
    """{enchaînement: signal} ; lot1 : sons décodés du lot 1 (la meuleuse)."""
    out = {}
    everything = {**lot1, **audio}
    for style in "abc":
        name = "dismantle_" + style
        rng = rng_for("situation." + name)
        out[name] = bs.mixdown(bs.grinding(bs.pick_from(files_of(name), 2, rng)), everything)
        name = "hit_" + style
        rng = rng_for("situation." + name)
        out[name] = bs.mixdown([(i * HIT_INTERVAL, f, HIT_GAIN)
                                for i, f in enumerate(bs.pick_from(files_of(name), 10, rng))], audio)
        name = "gatling_" + style
        near = gatling_scene(name, audio)
        out[name], out[name + "_40"] = limited(near), limited(from_afar(near))
    return out


def render_scenes(folder, audio):
    os.makedirs(folder, exist_ok=True)
    with tempfile.TemporaryDirectory() as aside:
        grinder = bs.render(aside, ("ship_grinder",))
    return {name: bs.write_ogg(x, os.path.join(folder, name + ".ogg")) for name, x in scenes(audio, grinder).items()}


# --------------------------------------------------------------------------------------
# Mesures
# --------------------------------------------------------------------------------------
def centroid(x):
    """Centre de gravité (Hz) du spectre pondéré K : sourd ou clair."""
    y = ts.k_weight(np.concatenate([x, np.zeros(SR // 10)]))
    p, f = np.abs(np.fft.rfft(y)) ** 2, freqs(len(y))
    return float((f * p).sum() / p.sum())


def pulse_depth(x, a, b):
    """Cadence des balles (10 par seconde) dans l'enveloppe entre a et b (s) : écart (dB) entre le haut et le creux moyens
    d'une période, toutes périodes superposées."""
    e = bs.envelope(x[count(a):count(b)], 0.012) ** 2
    k = round(SHOT / 0.002)
    period = e[:len(e) // k * k].reshape(-1, k).mean(0)
    return float(10.0 * np.log10(period.max() / period.min()))


def report(say, audio, played):
    say("%-18s %5s %7s %8s %7s %7s %6s %6s %6s %6s" % ("fichier", "durée", "LUFS", "pic dBFS", "-20 dB", "centre", "grave",
                                                      "médium", "dur", "air"))
    for f, x in list(audio.items()) + [("> " + k, v) for k, v in played.items()]:
        b = bs.band_shares(x)
        say("%-18s %4.2fs %7.1f %8.1f %5.0fms %5.0fHz %5.0f%% %5.0f%% %5.0f%% %5.0f%%" % (
            f, len(x) / SR, bs.momentary_lufs(x), gain_to_db(np.max(np.abs(x))), 1000 * bs.fall_time(x), centroid(x),
            *(100 * b[k] for k, _lo, _hi in bs.BANDS)))
    for style in "abc":
        x = played["gatling_" + style]
        long = BURSTS[1][0]
        say("gatling %s : cadence marquée de %.1f dB à 10 coups/s ; 0,3 s après la fin %.1f dB" % (
            style.upper(), pulse_depth(x, long + 0.5, long + 2.4),
            gain_to_db(ts.rms(x[count(long + 2.8):count(long + 2.9)]) / ts.rms(x[count(long + 1.0):count(long + 2.0)]))))
    say("raccord de la boucle B : %r" % ts.seam_stats(audio["gatling_b_loop"]))


# --------------------------------------------------------------------------------------
# Page d'écoute
# --------------------------------------------------------------------------------------
TITLE = "Sons des blocs, lot 1 bis"
INTRO = ("Trois styles, A, B et C, pour chacun des trois sons à refaire : il suffit d'en garder un par son, ou aucun. Les "
         "numéros sont des enregistrements différents du même style. Rien n'est encore installé dans le mod.")
CHOICES = (
    ("Bloc démonté", "dismantle",
     "On l'entend quand la meuleuse, à main ou de vaisseau, finit de démonter le bloc et qu'il disparaît. En survie, un "
     "bloc de métal ne s'enlève pas autrement : ni à la main, ni à la foreuse. En créatif, le même son sort au premier clic.",
     (("A. La pièce se déboîte", "Le verrou lâche, la plaque se détache, deux ou trois boulons retombent."),
      ("B. Lourd et sourd", "Une plaque épaisse se pose, presque sans résonance."),
      ("C. Un clac", "Une fixation qui saute, nette et discrète."))),
    ("Frappe", "hit",
     "On l'entend quand tu tapes le bloc, à main nue ou avec un objet, tant que tu tiens le bouton. En survie, il ne casse "
     "jamais ainsi. La foreuse à main braquée sur un bloc de métal posé au sol le joue aussi, sans l'entamer. « En "
     "situation » est au vrai volume du jeu, très bas ; les numéros sont joués plus fort, pour bien comparer.",
     (("A. Gant sur la tôle", "Mat et rond."),
      ("B. Petit choc d'outil", "L'acier répond, doux, sans aigu."),
      ("C. À peine un contact", "Presque rien."))),
    ("Tir de gatling", "gatling",
     "On l'entend quand une gatling ou sa tourelle tire. Aujourd'hui, le jeu coupe ce son au-delà de 19 blocs : l'écoute à 40 "
     "blocs montre ce qu'on aurait en allongeant sa portée.",
     (("A. Canon lourd", "Chaque coup se sent dans la poitrine, la cadence est bien marquée."),
      ("B. Canon rotatif", "Rafale presque continue ; le moteur siffle au départ et à la fin, les douilles tombent."),
      ("C. Mitrailleuse sèche", "Coup bref, culasse, peu de grave."))),
)
SCENE_TEXT = {"dismantle": "meuleuse, puis le bloc part, deux fois", "hit": "deux secondes, bouton tenu",
              "gatling": "rafale courte, puis longue"}
ROTARY_TEXT = {"start": "Départ", "loop": "Tir", "end": "Fin"}


def write_page(path, folder):
    families = []
    for family, sound, note, styles in CHOICES:
        rows = []
        for style, (label, text) in zip("abc", styles):
            name = "%s_%s" % (sound, style)
            takes = [(ROTARY_TEXT[f.rsplit("_", 1)[1]] if name == "gatling_b" else str(i + 1), f)
                     for i, f in enumerate(files_of(name))]
            played = [("En situation", SCENE_TEXT[sound], SITUATION + "/" + name)]
            if sound == "gatling":
                played.append(("À 40 blocs", "les mêmes rafales, de loin", SITUATION + "/" + name + "_40"))
            rows.append(bs.Row(label, text, takes, played))
        families.append((family, note, rows))
    return bs.write_page(path, folder, TITLE, INTRO, families, 40)


# --------------------------------------------------------------------------------------
# Programme
# --------------------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Génère les trois styles au choix du lot 1 bis (synthèse pure, graine fixe).")
    ap.add_argument("--out", default=DEFAULT_OUT, help="dossier des .ogg (défaut : build/sound_previews/blocs_lot1b)")
    ap.add_argument("--previews", default=ts.DEFAULT_PREVIEWS, help="dossier de la page (défaut : build/sound_previews)")
    ap.add_argument("--spectrograms", metavar="DOSSIER", help="écrire aussi un spectrogramme PNG par son")
    ap.add_argument("--quiet", action="store_true", help="n'afficher que les erreurs")
    args = ap.parse_args(argv)
    say = (lambda *a: None) if args.quiet else print

    audio = render(args.out)
    played = render_scenes(os.path.join(args.out, SITUATION), audio)
    say("Sons : %s" % args.out)
    report(say, audio, played)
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
