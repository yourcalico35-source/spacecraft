#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sons des propulseurs du mod « SpaceCraft » (modid spacecraft) : boucles de fonctionnement, allumage et coupure, en
version normale et « dans le vide » (son du vaisseau transmis par la coque).

Tout est SYNTHÉTISÉ ici, à partir d'une graine fixe (SEED) : aucun échantillon, aucun enregistrement, aucune réponse
impulsionnelle extérieure. Relancer le script redonne exactement les mêmes octets (bruits tirés d'un générateur à graine,
FFT déterministes, encodeur Vorbis et multiplexeur Ogg en mode « bitexact »).

Familles (fichiers de src/main/resources/assets/spacecraft/sounds/thruster/) :
  ionique       ion_loop, ion_stop : gros moteur de vaisseau entendu de l'intérieur, qui tremble. Grondement sombre et
                épais à base de bruit (40–600 Hz, culmine vers 80–160 Hz, presque rien au-dessus de 3 kHz), haché en
                permanence et irrégulièrement (~10 dB de crête à creux ; épisodes rapides et granuleux à 25–50 Hz et
                épisodes lents à à-coups de 2–5 Hz, de quelques secondes chacun), ronronnement faible (100–330 Hz) qui
                glisse d'une hauteur à l'autre. Aucune raie tenue au-dessus de 1 kHz (pas de « bip »). L'arrêt est le
                ralentissement : le hachage décélère, tout descend et s'éteint en ~3 s, sans choc.
                Deux variantes (ION_VARIANT choisit celle des ressources), mêmes graines : C1, grondement haché et
                ronronnement ; C2, le grondement haché seul. La variante non livrée est rendue pour l'écoute dans
                build/sound_previews/ion_<variante>/.
  hydrogène     hydrogen_loop, hydrogen_start, hydrogen_stop : moteur-fusée (grondement brun dominant, souffle large
                bande, crépitement de jet supersonique, modulations lentes) ; l'allumage finit EXACTEMENT sur la fin de
                la boucle, donc « start » puis « loop » s'enchaînent sans couture.
  atmosphérique atmospheric_loop : réacteur d'avion à régime constant (souffle de jet, sifflement de turbine, passage
                des pales de soufflante, grondement) ; le jeu fait la montée en régime en variant la hauteur.
  vide          <nom>_vacuum pour chacun des six sons : même contenu, passe-bas à phase nulle (~420 Hz, 12 dB/octave)
                et grave renforcé, aligné échantillon par échantillon sur le son normal, 6 LU plus bas.

Boucles sans couture : chaque couche est PÉRIODIQUE par construction. Bruits façonnés par FFT sur la longueur exacte de
la boucle, sinus à nombre entier de cycles par tour, vibratos intégrés analytiquement (moyenne nulle), filtres
circulaires à phase nulle, limiteur circulaire. Le raccord n'est donc qu'un passage d'échantillon ordinaire ; on choisit
en plus où « commencer » la boucle (rotation) pour que le niveau local au raccord soit celui de la boucle.
Ce que Vorbis y change, et comment on le neutralise :
  - fin de flux : l'encodeur reçoit, après la boucle (ou après l'allumage), sa vraie suite (le début de la boucle), puis
    le granule de la page de fin est ramené à la longueur du son (CRC recalculé) : le jeu coupe au même endroit que pour
    le rembourrage ordinaire de Vorbis, mais le dernier bloc a été codé avec sa suite au lieu d'un silence ;
  - erreur de codage : lente et faible, elle prend une valeur différente en fin et en début de flux ; on essaie dix
    raccords au bon niveau, chacun calé sur un passage par zéro de la boucle « vide » (pas de marche au premier
    lancement), et on garde celui dont les sauts DÉCODÉS (normal et vide) sont les plus ordinaires, le niveau local
    restant à ± 1 dB de celui de la boucle (choose_seams) ;
  - sonie : recalée d'après les boucles décodées, d'un même gain pour une boucle et ses sons ponctuels.

Formats : OGG Vorbis MONO (Minecraft ne spatialise que le mono), 48 kHz, -q:a 6. Sonie des boucles ≈ −16 LUFS intégrés
(ITU-R BS.1770, mesurée ici et contrôlée avec le filtre ffmpeg ebur128), pic d'échantillon décodé ≤ −1 dBFS.
Le décodeur du jeu (JOrbisAudioStream) rogne la fin au dernier granule Ogg : une boucle de N échantillons rejoue N
échantillons exactement.

Usage    : python -I -X utf8 tools/thruster_sounds.py [--out DOSSIER] [--previews DOSSIER | --no-previews]
                  [--ion-variant C1|C2] [--no-compare] [--spectrograms DOSSIER] [--quiet]
           Sans argument : écrit les 12 .ogg dans src/main/resources/assets/spacecraft/sounds/thruster/ (ionique :
           variante ION_VARIANT), les aperçus WAV dans build/sound_previews/ (hors dépôt), rend les autres variantes
           ioniques pour l'écoute comparée (sauf --no-compare ou --no-previews), puis affiche les mesures (durée, LUFS,
           pics, raccords, motifs). Pour livrer une autre variante : changer ION_VARIANT et relancer.
Dépend.  : Python 3.12, numpy, scipy ; ffmpeg (avec libvorbis) et ffprobe dans le PATH, ou désignés par les variables
           FFMPEG et FFPROBE. Aucun fichier d'octets compilés écrit dans le dépôt (sys.dont_write_bytecode).
Tests    : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_thruster_sounds.py
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import zlib

sys.dont_write_bytecode = True

import numpy as np  # noqa: E402
from scipy import ndimage, signal  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets", "spacecraft")
DEFAULT_OUT = os.path.join(ASSETS, "sounds", "thruster")
DEFAULT_PREVIEWS = os.path.join(ROOT, "build", "sound_previews")

SR = 48000
SEED = 2612                    # graine unique de toute la génération (une sous-graine par couche, voir rng_for)
TARGET_LUFS = -16.0            # sonie intégrée visée pour les trois boucles normales
VACUUM_DROP_LU = 6.0           # les variantes « vide » sont 6 LU sous leur boucle normale
PEAK_CEILING_DBFS = -1.0       # pic d'échantillon maximal toléré dans les .ogg DÉCODÉS
LIMIT_DBFS = -1.8              # plafond du limiteur avant encodage (marge pour les dépassements de Vorbis)
VORBIS_QUALITY = "6"
SEAM_WINDOW = 0.050            # fenêtre de contrôle du niveau autour du raccord (s)
SEAM_MAX_RMS_DB = 1.0          # écart de niveau toléré dans cette fenêtre lors du choix du raccord (dB)
ONESHOT_FADE_IN = 0.003        # fondu d'entrée des sons ponctuels qui commencent à plein niveau (s)
ION_VARIANTS = ("C1", "C2")    # ionique : C1 (grondement haché et ronronnement), C2 (grondement haché seul)
ION_VARIANT = "C1"             # variante ionique livrée dans les ressources (option --ion-variant pour un essai)

LOOP_SECONDS = {"ion": 8.0, "hydrogen": 7.0, "atmospheric": 6.5}
ONESHOT_SECONDS = {"ion_stop": 3.4, "hydrogen_start": 1.0, "hydrogen_stop": 0.8}
LOOPS = ("ion_loop", "hydrogen_loop", "atmospheric_loop")
ONESHOTS = ("ion_stop", "hydrogen_start", "hydrogen_stop")
BASE_SOUNDS = LOOPS + ONESHOTS
FILES = tuple(name for base in BASE_SOUNDS for name in (base, base + "_vacuum"))


def family_of(name):
    return name.split("_")[0]


def files_of(families):
    """Les fichiers des familles données, dans l'ordre de FILES."""
    return tuple(name for name in FILES if family_of(name) in families)


def continuation_of(name):
    """Son qui suit `name` en jeu, s'il le suit sans couture : la boucle elle-même, ou la boucle après l'allumage."""
    base = name[:-len("_vacuum")] if name.endswith("_vacuum") else name
    if base in LOOPS:
        return name
    if base == "hydrogen_start":
        return name.replace("hydrogen_start", "hydrogen_loop")
    return None


def expected_samples(name):
    """Longueur exacte (en échantillons) attendue pour un son, variante « vide » comprise."""
    base = name[:-len("_vacuum")] if name.endswith("_vacuum") else name
    if base in ONESHOT_SECONDS:
        return round(ONESHOT_SECONDS[base] * SR)
    return round(LOOP_SECONDS[base[:-len("_loop")]] * SR)


# --------------------------------------------------------------------------------------
# Outils de base
# --------------------------------------------------------------------------------------
def db_to_gain(db):
    return 10.0 ** (np.asarray(db, dtype=float) / 20.0)


def gain_to_db(g):
    return 20.0 * np.log10(np.maximum(np.abs(g), 1e-12))


def rms(x):
    return float(np.sqrt(np.mean(np.square(x))))


def rng_for(name):
    """Générateur propre à une couche : modifier une couche ne change pas le tirage des autres (crc32, pas hash())."""
    return np.random.default_rng([SEED, zlib.crc32(name.encode("utf-8"))])


def freqs(n):
    return np.fft.rfftfreq(n, 1.0 / SR)


def loop_freq(f, n):
    """Fréquence arrondie au nombre entier de cycles le plus proche sur n échantillons (sinus périodique sur la boucle)."""
    return round(f * n / SR) * SR / n


def smoothstep(x):
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


def raised_cosine(x):
    """0 → 1 en demi-cosinus sur x ∈ [0, 1] (bornée hors de l'intervalle)."""
    return 0.5 - 0.5 * np.cos(np.pi * np.clip(x, 0.0, 1.0))


# Réponses d'amplitude (tableaux sur freqs(n)), toutes réelles : filtrage à phase nulle, aucun retard.
def lowpass(f, fc, order=2):
    return 1.0 / np.sqrt(1.0 + (f / fc) ** (2 * order))


def highpass(f, fc, order=2):
    with np.errstate(divide="ignore", over="ignore"):
        ratio = np.where(f > 0, fc / np.maximum(f, 1e-12), np.inf)
        return 1.0 / np.sqrt(1.0 + ratio ** (2 * order))


def low_shelf(f, fc, gain_db):
    g = float(db_to_gain(gain_db))
    r = (f / fc) ** 2
    return np.sqrt((g * g + r) / (1.0 + r))


def tilt(f, exponent, f_ref=1000.0):
    """Pente spectrale en amplitude : −0,5 = bruit rose, −1 = bruit brun."""
    return np.where(f > 0, (np.maximum(f, 1e-9) / f_ref) ** exponent, 0.0)


def bump(f, fc, gain_db, width_oct):
    """Bosse douce en cloche (en octaves) : résonance large sans sonnerie."""
    lf = np.log2(np.maximum(f, 1e-9) / fc)
    return db_to_gain(gain_db * np.exp(-0.5 * (lf / width_oct) ** 2))


def band(f, f_lo, f_hi):
    return ((f >= f_lo) & (f <= f_hi) & (f > 0)).astype(float)


def shaped_noise(n, rng, mag):
    """Bruit gaussien PÉRIODIQUE de période n (il se reboucle sans couture), de spectre d'amplitude mag, RMS 1."""
    m = len(mag)
    spec = (rng.standard_normal(m) + 1j * rng.standard_normal(m)) * mag
    spec[0] = 0.0
    x = np.fft.irfft(spec, n)
    return x / rms(x)


def lfo(n, rng, f_lo, f_hi, slope=1.0):
    """Modulation lente aléatoire et périodique (partiels entiers de la boucle entre f_lo et f_hi), crête 1."""
    f = freqs(n)
    sel = band(f, f_lo - 1e-9, f_hi + 1e-9) > 0
    if not sel.any():
        raise ValueError("aucun partiel entre %.3f et %.3f Hz sur %d échantillons" % (f_lo, f_hi, n))
    mag = np.zeros_like(f)
    mag[sel] = f[sel] ** -slope
    x = shaped_noise(n, rng, mag)
    return x / np.max(np.abs(x))


def fft_filter(x, mag):
    """Filtrage circulaire à phase nulle (pour les boucles : aucun bord, aucun retard)."""
    return np.fft.irfft(np.fft.rfft(x) * mag, len(x))


def filter_in_context(x, mag_fn, before=None, after=None, pad=0.25):
    """Filtrage à phase nulle d'un son ponctuel, entouré de ce qui le précède/suit en jeu (ou de silence)."""
    before = np.zeros(0) if before is None else before
    after = np.zeros(0) if after is None else after
    p = round(pad * SR)
    whole = np.concatenate([np.zeros(p), before, x, after, np.zeros(p)])
    y = fft_filter(whole, mag_fn(freqs(len(whole))))
    start = p + len(before)
    return y[start:start + len(x)]


def integrate_periodic(x):
    """Primitive périodique (en secondes) d'un signal périodique de moyenne nulle : vibrato sans dérive de phase."""
    n = len(x)
    spec = np.fft.rfft(x)
    f = freqs(n)
    spec[0] = 0.0
    spec[1:] /= 2j * np.pi * f[1:]
    return np.fft.irfft(spec, n)


def bank_mix(versions, control):
    """Filtre variable : fondu, échantillon par échantillon, entre versions filtrées (alignées) d'un même signal.
    control ∈ [0, 1] parcourt la liste ; control = 1 rend exactement la dernière version."""
    stack = np.stack(versions)
    pos = np.clip(control, 0.0, 1.0) * (len(versions) - 1)
    i = np.minimum(np.floor(pos).astype(int), len(versions) - 2)
    w = pos - i
    cols = np.arange(stack.shape[1])
    return (1.0 - w) * stack[i, cols] + w * stack[i + 1, cols]


def limiter_gain(x, ceiling_db=LIMIT_DBFS, window=0.008, circular=False):
    """Gain d'un limiteur à anticipation : minimum glissant puis moyenne glissante de même largeur, centrés.
    Chaque gain moyenné ne mélange que des minimums dont la fenêtre contient l'échantillon : |x·g| ≤ plafond, garanti.
    Avec circular=True, le gain est périodique (la boucle reste sans couture)."""
    ceiling = float(db_to_gain(ceiling_db))
    need = np.minimum(1.0, ceiling / np.maximum(np.abs(x), 1e-12))
    size = round(window * SR) | 1
    mode = "wrap" if circular else "nearest"
    g = ndimage.minimum_filter1d(need, size=size, mode=mode)
    g = ndimage.uniform_filter1d(g, size=size, mode=mode)
    return np.minimum(g, need)


# --------------------------------------------------------------------------------------
# Sonie ITU-R BS.1770-4 (mono) : pondération K, blocs de 400 ms à 75 % de recouvrement, portes −70 LUFS et −10 LU
# --------------------------------------------------------------------------------------
K_SHELF = ([1.53512485958697, -2.69169618940638, 1.19839281085285], [1.0, -1.69065929318241, 0.73248077421585])
K_HIGHPASS = ([1.0, -2.0, 1.0], [1.0, -1.99004745483398, 0.99007225036621])


def k_weight(x):
    return signal.lfilter(*K_HIGHPASS, signal.lfilter(*K_SHELF, x))


def loudness_lufs(x, circular=False):
    """Sonie intégrée. circular=True : mesurée sur la boucle telle qu'elle est rejouée (filtres et blocs bouclés)."""
    x = np.asarray(x, dtype=float)
    n = len(x)
    block, step = round(0.4 * SR), round(0.1 * SR)
    if circular:
        y = k_weight(np.concatenate([x, x]))[n:]
        y2 = np.concatenate([y, y[:block]]) ** 2
        starts = np.arange(0, n, step)
    else:
        if n < block:
            return float("-inf")
        y2 = k_weight(x) ** 2
        starts = np.arange(0, n - block + 1, step)
    cs = np.concatenate([[0.0], np.cumsum(y2)])
    z = (cs[starts + block] - cs[starts]) / block
    lj = -0.691 + 10.0 * np.log10(np.maximum(z, 1e-20))
    z = z[lj > -70.0]
    if not len(z):
        return float("-inf")
    rel = -0.691 + 10.0 * np.log10(np.mean(z)) - 10.0
    z = z[-0.691 + 10.0 * np.log10(z) > rel]
    return float(-0.691 + 10.0 * np.log10(np.mean(z)))


# --------------------------------------------------------------------------------------
# Mesures de boucle
# --------------------------------------------------------------------------------------
def seam_stats(x):
    """Raccord d'une boucle : saut |dernier − premier| comparé aux sauts ordinaires, et niveau des 50 ms autour."""
    x = np.asarray(x, dtype=float)
    d = np.abs(np.diff(x))
    jump = abs(float(x[0] - x[-1]))
    h = round(SEAM_WINDOW / 2 * SR)
    around = np.concatenate([x[-h:], x[:h]])
    return {
        "jump": jump,
        "jump_percentile": float(100.0 * np.mean(d < jump)),
        "diff_median": float(np.median(d)),
        "diff_p99": float(np.percentile(d, 99)),
        "diff_max": float(d.max()),
        "seam_rms_delta_db": float(gain_to_db(rms(around) / rms(x))),
    }


def rotation_candidates(loops, count=10, step=0.005, spacing=0.25, max_dev_db=0.5):
    """Débuts de boucle possibles (raccords, en échantillons), communs à des boucles alignées (normale et « vide ») :
    là où le niveau sur 50 ms autour du raccord est le plus proche du niveau moyen pour toutes, au moins `spacing` s
    les uns des autres, du meilleur au moins bon. Le premier est le choix sans essai d'encodage. Chaque raccord est
    ensuite déplacé (± 12 ms, une demi-période à 40 Hz) sur le passage par zéro le plus proche de la DERNIÈRE boucle (la plus lisse, « vide ») :
    le premier lancement, depuis le silence, ne fait pas de marche."""
    n = len(loops[0])
    h = round(SEAM_WINDOW / 2 * SR)
    r = np.arange(0, n, round(step * SR))
    dev = np.zeros(len(r))
    for x in loops:
        p = np.concatenate([x[-h:], x, x[:h]]) ** 2
        cs = np.concatenate([[0.0], np.cumsum(p)])
        local = (cs[r + 2 * h] - cs[r]) / (2 * h)
        dev = np.maximum(dev, np.abs(10.0 * np.log10(np.maximum(local, 1e-20) / np.mean(x * x))))
    chosen = []
    for i in np.argsort(dev, kind="stable"):
        if chosen and dev[i] > max_dev_db:
            break
        if all(min(abs(int(r[i]) - c), n - abs(int(r[i]) - c)) >= spacing * SR for c in chosen):
            chosen.append(int(r[i]))
            if len(chosen) == count:
                break
    smooth = loops[-1]
    reach = round(0.012 * SR)
    refined = []
    for c in chosen:
        k = (c + np.arange(-reach, reach + 1)) % n
        crossing = np.sign(smooth[k]) != np.sign(smooth[(k - 1) % n])
        refined.append(int(k[np.argmin(np.where(crossing, np.abs(smooth[k]), np.inf))]) if crossing.any() else c)
    return refined


def repetition_scores(x, min_lag=0.3, detrend=1.5):
    """Recherche de motif répétitif : autocorrélation circulaire de l'enveloppe (énergie en dB, trames de 20 ms au pas
    de 10 ms), par bande, une fois la tendance lente (> detrend s) retirée. Rend {bande: (valeur max, retard en s)}
    pour les retards situés après le premier passage à zéro de l'autocorrélation (et au moins min_lag), jusqu'à la
    demi-boucle : une enveloppe seulement lente ne compte pas, un motif qui revient donne un pic tardif franc (≳ 0,5)."""
    n = len(x)
    hop, frame = round(0.010 * SR), round(0.020 * SR)
    m = n // hop
    f = freqs(n)
    bands = {"large": None, "<300 Hz": (0, 300), "300-3k": (300, 3000), ">3 kHz": (3000, SR / 2)}
    lags = np.arange(m) * hop / SR
    sel = (lags >= min_lag) & (lags <= n / SR / 2)
    out = {}
    for label, lim in bands.items():
        y = x if lim is None else fft_filter(x, band(f, lim[0], lim[1]))
        e2 = np.concatenate([y, y[:frame]]) ** 2
        cs = np.concatenate([[0.0], np.cumsum(e2)])
        starts = np.arange(m) * hop
        env = 10.0 * np.log10(np.maximum((cs[starts + frame] - cs[starts]) / frame, 1e-20))
        d = env - ndimage.uniform_filter1d(env, size=round(detrend / 0.010), mode="wrap")
        ac = np.fft.irfft(np.abs(np.fft.rfft(d)) ** 2, m)
        if ac[0] <= 0:
            out[label] = (0.0, 0.0)
            continue
        ac /= ac[0]
        first_zero = int(np.argmax(ac <= 0.0)) if np.any(ac <= 0.0) else m
        ok = sel & (np.arange(m) >= first_zero)
        if not ok.any():
            out[label] = (0.0, 0.0)
            continue
        i = int(np.argmax(np.where(ok, ac, -np.inf)))
        out[label] = (float(ac[i]), float(lags[i]))
    return out


# --------------------------------------------------------------------------------------
# Normalisation commune des boucles
# --------------------------------------------------------------------------------------
def normalize_loop(stems, gains_db):
    """Mixe les couches (RMS 1) avec leurs gains et normalise à TARGET_LUFS sous limiteur circulaire.
    Rend un matériau de famille : boucle, couches finales (gain, normalisation et limiteur compris : leur somme est la
    boucle, et les sons ponctuels qui en dérivent s'enchaînent exactement avec elle), gain de normalisation, limiteur."""
    mix = sum(db_to_gain(gains_db[k]) * stems[k] for k in stems)
    scale = float(db_to_gain(TARGET_LUFS - loudness_lufs(mix, circular=True)))
    for _ in range(6):
        lim = limiter_gain(mix * scale, circular=True)
        scale *= float(db_to_gain(TARGET_LUFS - loudness_lufs(mix * scale * lim, circular=True)))
    lim = limiter_gain(mix * scale, circular=True)
    final = {k: db_to_gain(gains_db[k]) * stems[k] * scale * lim for k in stems}
    info = {"limiter_max_gr_db": float(-gain_to_db(lim.min())),
            "limiter_active_pct": float(100.0 * np.mean(lim < db_to_gain(-0.1)))}
    return {"loop": mix * scale * lim, "final": final, "scale": scale, "lim": lim, "info": info}


# --------------------------------------------------------------------------------------
# Ionique : gros moteur de vaisseau entendu de l'intérieur. Grondement sombre et épais (bruit, 40–600 Hz), haché en
# permanence et irrégulièrement (épisodes rapides et granuleux, épisodes lents à à-coups), ronronnement faible qui
# glisse d'une hauteur à l'autre. Ni grésillement, ni crépitement, ni arc, ni raie aiguë tenue (entendue comme un bip).
# --------------------------------------------------------------------------------------
# densité spectrale du grondement (Hz, dB par Hz) : culmine entre 63 et 160 Hz, chute de 10 à 20 dB par octave vers
# 1 kHz, ~ −40 dB vers 2,5 kHz, presque rien au-dessus de 3 kHz
ION_RUMBLE_DB = ((10.0, -60.0), (25.0, -18.0), (40.0, -6.0), (63.0, 0.0), (160.0, 0.0), (250.0, -5.0), (500.0, -13.0),
                 (1000.0, -27.0), (2000.0, -44.0), (3000.0, -62.0), (6000.0, -95.0), (24000.0, -140.0))
ION_FAST_HZ = (25.0, 50.0)     # hachage rapide : granuleux, un moteur qui tourne rond mais rugueux
ION_SLOW_HZ = (2.0, 5.0)       # hachage lent : à-coups
ION_FAST_SECONDS = (1.6, 3.0)  # durée des épisodes rapides, puis lents (avant mise à l'échelle sur le tour)
ION_SLOW_SECONDS = (1.0, 2.2)
ION_PURR_HZ = ((106.0, 0.0), (159.0, -3.0), (212.0, -6.0), (318.0, -9.0))   # ronronnement (Hz, dB)
ION_STOP_HOLD = 0.04           # dans ion_stop : la boucle telle quelle, puis le ralentissement (s)
ION_STOP_END = 3.2             # fin du ralentissement : silence ensuite (s)
# C1 : grondement haché et ronronnement ; C2 : le grondement haché seul. Même graine (seed) : C2 est exactement C1 sans
# le ronronnement. depth_db : profondeur médiane du gain de hachage (crête à creux ; mesurée sur la boucle, elle ressort
# un peu plus bas : le ronronnement est moins haché) ; gains : couches présentes (RMS 1) les unes par rapport aux autres
ION_STYLES = {
    "C1": {"seed": "C", "depth_db": 11.0, "gains_db": {"rumble": 0.0, "mid": -13.0, "purr": -12.0}},
    "C2": {"seed": "C", "depth_db": 11.0, "gains_db": {"rumble": 0.0, "mid": -13.0}},
}
ION_CHOP_SHARE = {"rumble": 1.0, "mid": 1.3, "purr": 0.5}   # part du hachage subie par chaque couche


def interp_db(f, table):
    """Réponse d'amplitude d'après une table (Hz, dB de densité), interpolée linéairement en log-fréquence."""
    fx = np.log(np.array([p[0] for p in table]))
    db = np.array([p[1] for p in table])
    return 10.0 ** (np.interp(np.log(np.maximum(f, 1e-3)), fx, db) / 20.0)


def periodic_steps(n, rng, values, durations, smooth):
    """Fonction en paliers PÉRIODIQUE : values[i] pendant durations[i] (mises à l'échelle sur le tour), à partir d'un
    instant tiré au hasard, raccords adoucis par une fenêtre de Hann circulaire de `smooth` s."""
    d = np.asarray(durations, dtype=float)
    edges = np.concatenate([[0.0], np.cumsum(d / d.sum())]) * n
    x = np.empty(n)
    for v, a, b in zip(values, edges[:-1], edges[1:]):
        x[round(a):round(b)] = v
    x = np.roll(x, int(rng.integers(0, n)))
    k = round(smooth * SR) | 1
    w = np.zeros(n)
    w[:k] = np.hanning(k + 2)[1:-1]
    w = np.roll(w, -(k // 2)) / w.sum()
    return np.fft.irfft(np.fft.rfft(x) * np.fft.rfft(w), n)


def tame_crest(x, limit=2.3, rounds=12):
    """Abaisse le facteur de crête d'un bruit SANS changer son spectre d'amplitude : écrêtage à `limit` fois le RMS, puis
    chaque raie reprend son amplitude d'origine (avec la phase obtenue), plusieurs fois. Reste périodique. RMS 1."""
    target = np.abs(np.fft.rfft(x))
    y = x / rms(x)
    for _ in range(rounds):
        spec = np.fft.rfft(np.clip(y, -limit, limit))
        y = np.fft.irfft(target * np.exp(1j * np.angle(spec)), len(x))
        y /= rms(y)
    return y


def integer_cycles(rate):
    """Fréquence instantanée (Hz, tableau périodique) légèrement mise à l'échelle pour faire un nombre ENTIER de cycles
    sur la boucle ; rend (fréquence, phase en radians partant de 0, nombre de cycles)."""
    total = float(np.sum(rate)) / SR
    cycles = max(1, round(total))
    rate = rate * (cycles / total)
    phase = 2 * np.pi * np.concatenate([[0.0], np.cumsum(rate[:-1])]) / SR
    return rate, phase, cycles


def ion_chop(n, rng, depth_db):
    """Le hachage (« saccadé ») : gain en dB, ≤ 0, périodique sur la boucle.
    Cadence : épisodes rapides (ION_FAST_HZ) et lents (ION_SLOW_HZ) alternés, quelques secondes chacun, fondus
    en ~0,4 s ; dans chaque épisode la cadence erre (modulation lente aléatoire). Nombre entier de cycles par tour.
    Forme d'un cycle : lisse (cosinus surélevé), de plus en plus pointue et dissymétrique dans les épisodes lents (montée
    rapide, retombée lente : des à-coups), sans aucun angle (pas de clic). Profondeur tirée cycle par cycle
    (log-normale autour de depth_db), interpolée en douceur d'un cycle à l'autre."""
    T = n / SR
    durations = [rng.uniform(*ION_FAST_SECONDS), rng.uniform(*ION_SLOW_SECONDS),
                 rng.uniform(*ION_FAST_SECONDS), rng.uniform(*ION_SLOW_SECONDS)]
    fast = periodic_steps(n, rng, (1.0, 0.0, 1.0, 0.0), durations, 0.4)
    log_fast = np.log(np.sqrt(ION_FAST_HZ[0] * ION_FAST_HZ[1])) + 0.5 * np.log(ION_FAST_HZ[1] / ION_FAST_HZ[0]) \
        * lfo(n, rng, 0.15, 1.5, 0.5)
    log_slow = np.log(np.sqrt(ION_SLOW_HZ[0] * ION_SLOW_HZ[1])) + 0.5 * np.log(ION_SLOW_HZ[1] / ION_SLOW_HZ[0]) \
        * lfo(n, rng, 0.2, 1.2, 0.5)
    rate, phase, cycles = integer_cycles(np.exp(fast * log_fast + (1.0 - fast) * log_slow))
    skew = 0.2 * fast + 0.6 * (1.0 - fast)
    sharp = 1.0 * fast + 2.2 * (1.0 - fast)
    warped = phase + skew * np.cos(phase)            # crête en warped ≡ 0, creux en warped ≡ π (mod 2π)
    shape = ((1.0 + np.cos(warped)) / 2.0) ** sharp
    per_cycle = depth_db * np.clip(rng.lognormal(0.0, 0.2, cycles), 0.6, 1.6)
    k = np.floor(phase / (2 * np.pi)).astype(int) % cycles
    frac = phase / (2 * np.pi) - np.floor(phase / (2 * np.pi))
    depth = per_cycle[k] + (per_cycle[(k + 1) % cycles] - per_cycle[k]) * raised_cosine(frac)
    return {"gain_db": -depth * (1.0 - shape), "phase": phase, "warped": warped, "rate": rate, "fast": fast,
            "cycles": cycles, "period_s": T}


def ion_rumble(n, rng, mag):
    """Bruit façonné (spectre `mag`), crête adoucie, avec une lente respiration de niveau (± 1 dB)."""
    x = tame_crest(shaped_noise(n, rng, mag))
    return x * db_to_gain(1.0 * lfo(n, rng, 1.0 / (n / SR), 0.6, 0.5))


def ion_purr(n, rng):
    """Ronronnement : quelques partiels de 100 à 330 Hz qui glissent lentement d'une hauteur à l'autre (paliers de ± 5 %
    reliés par des glissandos d'environ une seconde), avec un léger flottement (FM aléatoire de ± 0,4 %, 2–10 Hz) et
    un niveau qui erre : un moteur, pas un accord. Chaque partiel fait un nombre entier de cycles par tour."""
    y = np.zeros(n)
    for f0, level_db in ION_PURR_HZ:
        steps = rng.uniform(-80.0, 80.0, 3)
        cents = periodic_steps(n, rng, steps, rng.uniform(1.0, 2.0, 3), 1.2)
        wobble = 0.004 * lfo(n, rng, 2.0, 10.0, 0.5)
        _rate, phase, _cycles = integer_cycles(f0 * 2.0 ** (cents / 1200.0) * (1.0 + wobble))
        amp = db_to_gain(level_db + 2.0 * lfo(n, rng, 0.1, 0.8, 0.5))
        y += amp * np.sin(phase + rng.uniform(0, 2 * np.pi))
    return y / rms(y)


def ion_build(n, variant):
    """Couches de la boucle ionique (variante de ION_STYLES) : (moteur, couches RMS 1 hachées, gains en dB)."""
    style = ION_STYLES[variant]
    gains = dict(style["gains_db"])
    f = freqs(n)
    # tirages dans un ordre fixe (hachage, grondement, médium, ronronnement) : une couche omise en fin de liste ne
    # change rien aux précédentes, d'où des variantes identiques à couches près
    rng = rng_for("ion.%s" % style["seed"])
    chop = ion_chop(n, rng, style["depth_db"])
    raw = {"rumble": ion_rumble(n, rng, interp_db(f, ION_RUMBLE_DB))}
    # médium : le même grondement vu entre 300 et 850 Hz, haché plus profond (les coups « s'ouvrent » un peu)
    raw["mid"] = tame_crest(shaped_noise(n, rng, highpass(f, 300.0, 3) * lowpass(f, 850.0, 2)
                                         * interp_db(f, ION_RUMBLE_DB)))
    if "purr" in gains:
        raw["purr"] = ion_purr(n, rng)
    stems = {}
    for name, x in raw.items():
        y = x * db_to_gain(ION_CHOP_SHARE[name] * chop["gain_db"])
        # les bruits hachés : crêtes encore arrondies (spectre inchangé), sans quoi le limiteur travaillerait aux coups
        stems[name] = tame_crest(y, limit=3.0, rounds=8) if name in ("rumble", "mid") else y / rms(y)
    return {"n": n, "chop": chop}, stems, gains


def ion_stop(loop, rot):
    """Arrêt : le ralentissement. La boucle telle quelle (depuis son début, rot), puis relue à vitesse décroissante
    (hauteur ET tempo, comme un moteur qui perd ses tours : le hachage décélère, grondement et ronronnement
    descendent ensemble, d'environ 1,4 octave) en s'éteignant ; silence à partir de ION_STOP_END. Aucun choc."""
    S = round(ONESHOT_SECONDS["ion_stop"] * SR)
    t = np.arange(S) / SR
    tc = np.maximum(t - ION_STOP_HOLD, 0.0)
    speed = 1.0 - 0.64 * (1.0 - np.exp(-tc / 1.0))     # 1 exactement avant ION_STOP_HOLD, puis vers 0,36
    out = varispeed(np.roll(loop, -rot), speed)
    tail = ION_STOP_END - ION_STOP_HOLD
    env = (db_to_gain(-3.0 * smoothstep(tc / 0.3)) * np.exp(-tc / 1.4)
           * (1.0 - raised_cosine((tc - (tail - 1.0)) / 1.0)))
    return out * env


def ion_chop_measures(loop, chop):
    """Hachage MESURÉ sur une boucle (non tournée, alignée sur `chop`), au-dessus de 150 Hz (là où une fenêtre d'un quart
    de cycle contient plusieurs périodes du bruit) : profondeur crête-creux de chaque cycle (RMS du quart de cycle
    autour de la crête contre celui autour du creux), et cadence dominante de l'enveloppe par fenêtres de 1 s."""
    x = fft_filter(loop, highpass(freqs(len(loop)), 150.0, 2))
    turns = chop["warped"] / (2 * np.pi)
    k = np.floor(turns).astype(int)
    k -= k.min()
    frac = turns - np.floor(turns)
    e2 = x * x
    crest = (frac < 0.125) | (frac >= 0.875)
    trough = (frac >= 0.375) & (frac < 0.625)
    count = k.max() + 1
    c = np.bincount(k[crest], e2[crest], count) / np.maximum(np.bincount(k[crest], None, count), 1)
    tr = np.bincount(k[trough], e2[trough], count) / np.maximum(np.bincount(k[trough], None, count), 1)
    ok = (c > 0) & (tr > 0)
    depth = 10.0 * np.log10(c[ok] / tr[ok])
    return {"depth_db": depth, "cadence_hz": envelope_cadence(x)}


def envelope_cadence(x, window=1.0, step=0.25, lo=1.5, hi=60.0):
    """Cadence dominante de l'enveloppe (dB, trames de 4 ms au pas de 2 ms), par fenêtres circulaires de `window` s au
    pas de `step` s : fréquence du pic du spectre de modulation entre lo et hi Hz. Rend un tableau (Hz)."""
    hop, frame = round(0.002 * SR), round(0.004 * SR)
    m = len(x) // hop
    e2 = np.concatenate([x, x[:frame]]) ** 2
    cs = np.concatenate([[0.0], np.cumsum(e2)])
    starts = np.arange(m) * hop
    env = 10.0 * np.log10(np.maximum((cs[starts + frame] - cs[starts]) / frame, 1e-20))
    w = round(window / 0.002)
    pad = 8 * w
    fm = np.fft.rfftfreq(pad, 0.002)
    sel = (fm >= lo) & (fm <= hi)
    out = []
    for s in range(0, m, round(step / 0.002)):
        seg = env[(s + np.arange(w)) % m]
        seg = (seg - seg.mean()) * np.hanning(w)
        out.append(fm[sel][np.argmax(np.abs(np.fft.rfft(seg, pad))[sel])])
    return np.array(out)


def tonal_peaks(x, f_min=1000.0, f_max=20000.0, seg=0.5, contrast_db=10.0, floor_db=-100.0, ref_power=None):
    """Raies fines et TENUES de x (ce que l'oreille entend comme un « bip ») : spectre moyen de Welch (segments de `seg` s,
    Hann, recouvrement de moitié), chaque raie comparée à la médiane de son voisinage (± 100 Hz). Rend la liste
    [(Hz, saillie dB, niveau dB)] des maxima locaux entre f_min et f_max qui dépassent leur voisinage d'au moins
    contrast_db, et dont le niveau (par rapport à ref_power, par défaut la puissance moyenne de x) dépasse floor_db."""
    nper = round(seg * SR)
    f, p = signal.welch(x, SR, window="hann", nperseg=nper, noverlap=nper // 2, detrend=False, scaling="spectrum")
    med = ndimage.median_filter(p, size=2 * round(100.0 / f[1]) + 1, mode="nearest")
    ref = float(np.mean(np.square(x))) if ref_power is None else ref_power
    out = []
    for i in np.nonzero((f >= f_min) & (f <= f_max))[0]:
        if 0 < i < len(p) - 1 and p[i] >= p[i - 1] and p[i] >= p[i + 1]:
            sal = 10.0 * np.log10(p[i] / max(med[i], 1e-300))
            level = 10.0 * np.log10(max(p[i], 1e-300) / ref)
            if sal >= contrast_db and level >= floor_db:
                out.append((float(f[i]), float(sal), float(level)))
    return out


def tonal_peaks_over_time(x, chunk=0.4, hop=0.2, seg=0.1, contrast_db=12.0, **kw):
    """tonal_peaks par tranches de `chunk` s (au pas de `hop`), niveaux rapportés à la puissance moyenne de tout x : pour
    un son qui évolue (un arrêt), où une raie qui glisse doit être prise sur le fait. Rend [(début s, Hz, saillie, niveau)]."""
    ref = float(np.mean(np.square(x)))
    out = []
    n, step = round(chunk * SR), round(hop * SR)
    for a in range(0, len(x) - n + 1, step):
        for fq, sal, level in tonal_peaks(x[a:a + n], seg=seg, contrast_db=contrast_db, ref_power=ref, **kw):
            out.append((a / SR, fq, sal, level))
    return out


def octave_bands_db(x, centers=(31.5, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)):
    """Énergie par bande d'octave (dB, relative à la bande la plus forte) : {centre: dB}."""
    f = freqs(len(x))
    spec = np.abs(np.fft.rfft(x)) ** 2
    e = {c: float(spec[(f >= c / np.sqrt(2)) & (f < c * np.sqrt(2))].sum()) for c in centers}
    top = max(e.values())
    return {c: float(10.0 * np.log10(max(v, 1e-30) / top)) for c, v in e.items()}


# --------------------------------------------------------------------------------------
# Hydrogène : moteur-fusée
# --------------------------------------------------------------------------------------
HYDROGEN_GAINS_DB = {"rumble": 0.0, "mid": -5.0, "hiss": -10.5, "crackle": -12.0}


def alpha_pulse(t, tau):
    """Impulsion alpha (t/τ)·e^(1−t/τ) : crête 1 en t = τ, aire τ·e."""
    return (t / tau) * np.exp(1.0 - t / tau)


def crackle_layer(n, rng, mean_rate=120.0, variants=12):
    """Crépitement de jet supersonique : impulsions éparses et aléatoires (processus de Poisson à densité modulée,
    ~60 à 210 par seconde), asymétriques (front positif raide, retour négatif lent et faible), d'amplitude à queue
    lourde, posées circulairement puis filtrées (600 Hz – 9 kHz). Rend (couche RMS 1, impulsions par seconde)."""
    f = freqs(n)
    rate = np.exp(0.6 * lfo(n, rng, 0.12, 2.5, slope=0.6))
    rate *= mean_rate / rate.mean()
    lam_max = rate.max()
    pos = rng.integers(0, n, rng.poisson(lam_max * n / SR))
    pos = pos[rng.uniform(size=len(pos)) < rate[pos] / lam_max]
    amp = rng.lognormal(0.0, 0.6, len(pos))
    amp = 3.0 * np.tanh(amp / 3.0) * np.where(rng.uniform(size=len(pos)) < 0.85, 1.0, -0.6)   # queue lourde bornée
    kind = rng.integers(0, variants, len(pos))
    length = round(0.008 * SR)
    tk = np.arange(length) / SR
    spec = np.zeros(len(f), dtype=complex)
    for v in range(variants):
        tau1 = 0.000025 * (1.0 + 3.8 * v / (variants - 1))          # 0,025 à 0,12 ms : du « tic » sec au « poc »
        tau2 = tau1 * rng.uniform(4.0, 8.0)
        kern = np.zeros(n)
        kern[:length] = alpha_pulse(tk, tau1) - (tau1 / tau2) * alpha_pulse(tk, tau2)
        train = np.zeros(n)
        np.add.at(train, pos[kind == v], amp[kind == v])
        spec += np.fft.rfft(train) * np.fft.rfft(kern)
    out = np.fft.irfft(spec * highpass(f, 600, 2) * lowpass(f, 9000, 2), n)
    out /= rms(out)
    out = 3.5 * np.tanh(out / 3.5)                     # les plus gros « cracks » arrondis : le limiteur reste au repos
    return out / rms(out), len(pos) * SR / n


def hydrogen_stems(n):
    rng = rng_for("hydrogen")
    f = freqs(n)
    T = n / SR
    slow = lfo(n, rng, 1 / T, 0.7, 0.8)                                    # respiration lente commune
    flutter = shaped_noise(n, rng, band(f, 3.0, 14.0))                    # turbulence du panache (3–14 Hz)
    # grondement : bruit brun 35–230 Hz, bosse vers 70 Hz (audible sur des enceintes ordinaires, pas de sub inutile),
    # spectre qui s'assombrit et s'éclaircit lentement
    base = shaped_noise(n, rng, tilt(f, -1.0, 100) * highpass(f, 35, 3) * lowpass(f, 230, 3) * bump(f, 70, 4.0, 1.2))
    dark = fft_filter(base, lowpass(f, 110, 2))
    w = 0.3 + 0.3 * lfo(n, rng, 1 / T, 0.9, 0.7)
    rumble = ((1 - w) * base + w * dark / rms(dark)) * np.maximum(0.15, 1.0 + 0.2 * flutter) * (1.0 + 0.12 * slow)
    rumble /= rms(rumble)
    rumble = 2.4 * np.tanh(rumble / 2.4)                                   # saturation douce : pointes du grave arrondies
    # médium : le corps du rugissement (110 Hz – 1,1 kHz)
    mid = shaped_noise(n, rng, tilt(f, -0.7, 300) * highpass(f, 110, 2) * lowpass(f, 1100, 2))
    mid *= (1.0 + 0.15 * lfo(n, rng, 0.2, 2.0)) * (1.0 + 0.10 * flutter) * (1.0 + 0.10 * slow)
    # souffle large bande jusqu'à ~6 kHz, dont la brillance varie lentement
    hb = shaped_noise(n, rng, tilt(f, -0.4, 1000) * highpass(f, 420, 2) * lowpass(f, 5800, 3))
    hd = fft_filter(hb, lowpass(f, 2600, 2))
    w2 = 0.45 + 0.4 * lfo(n, rng, 1 / T, 1.2, 0.6)
    hiss = ((1 - w2) * hb + w2 * hd / rms(hd)) * (1.0 + 0.12 * lfo(n, rng, 0.15, 1.5)) * (1.0 + 0.08 * slow)
    crackle, rate = crackle_layer(n, rng)
    stems = {"rumble": rumble / rms(rumble), "mid": mid / rms(mid), "hiss": hiss / rms(hiss), "crackle": crackle}
    return stems, {"crackle_per_s": rate}


def lowpass_bank(x, cutoffs, circular=True):
    """Versions passe-bas (2e ordre, phase nulle) d'un signal, puis le signal lui-même : pour bank_mix."""
    if circular:
        f = freqs(len(x))
        return [fft_filter(x, lowpass(f, fc, 2)) for fc in cutoffs] + [x]
    return [filter_in_context(x, lambda f, fc=fc: lowpass(f, fc, 2)) for fc in cutoffs] + [x]


def hydrogen_start(final, n):
    """Allumage (1 s) : « whoomp » grave à attaque rapide, puis le souffle de la boucle qui s'ouvre et monte.
    Le souffle est la FIN de la boucle, filtrée par un passe-bas qui s'ouvre jusqu'à disparaître : le dernier
    échantillon de l'allumage est le dernier de la boucle, qui peut donc suivre sans couture."""
    S = round(ONESHOT_SECONDS["hydrogen_start"] * SR)
    t = np.arange(S) / SR
    t_end = t[-1]
    rng = rng_for("hydrogen.start")
    opening = smoothstep((t - 0.02) / 0.88)                                 # 1 (filtre ouvert) dès 0,90 s
    cutoffs = (150, 300, 600, 1200, 2400, 4800, 9600)
    plan = {"rumble": (0.010, 0.9), "mid": (0.05, 1.4), "hiss": (0.12, 1.8), "crackle": (0.30, 2.4)}
    out = np.zeros(S)
    for name, (t_on, power) in plan.items():
        tail = bank_mix([v[n - S:] for v in lowpass_bank(final[name], cutoffs)], opening)
        out += tail * smoothstep((t - t_on) / (t_end - t_on)) ** power
    # « whoomp » : sinus grave dont la hauteur tombe (120 → 45 Hz) + bruit dont le filtre se referme (voyelle « ou »)
    tt = np.maximum(t - 0.012, 0.0)
    att = smoothstep(tt / 0.007) * (t >= 0.012)
    thump = np.sin(2 * np.pi * np.cumsum(45.0 + 75.0 * np.exp(-tt / 0.08)) / SR) * np.exp(-tt / 0.20)
    noise = rng.standard_normal(S)
    woosh = bank_mix(lowpass_bank(noise, (160, 320, 640, 1280, 2560), circular=False)[:-1], np.exp(-tt / 0.07))
    woosh *= np.exp(-tt / 0.15) / rms(woosh[:round(0.1 * SR)])
    whoomp = (thump + 0.55 * woosh) * att * (1.0 - raised_cosine((t - 0.55) / 0.30))
    out += whoomp * (0.95 * float(db_to_gain(LIMIT_DBFS)) / np.max(np.abs(whoomp)))
    return out


def hydrogen_stop(final):
    """Coupure (0,8 s) : la flamme s'éteint vite, l'aigu d'abord, sous un passe-bas qui se referme, avec un petit
    « flump » grave quand le panache s'effondre. Commence par le début de la boucle."""
    S = round(ONESHOT_SECONDS["hydrogen_stop"] * SR)
    t = np.arange(S) / SR
    rng = rng_for("hydrogen.stop")
    closing = 1.0 - smoothstep((t - 0.025) / 0.42)
    cutoffs = (80, 160, 320, 640, 1280, 2560, 5120)
    plan = {"rumble": (0.035, 0.17), "mid": (0.03, 0.10), "hiss": (0.025, 0.07), "crackle": (0.02, 0.025)}
    out = np.zeros(S)
    for name, (hold, tau) in plan.items():
        head = bank_mix([v[:S] for v in lowpass_bank(final[name], cutoffs)], closing)
        out += head * np.where(t < hold, 1.0, np.exp(-(t - hold) / tau))
    tf = np.maximum(t - 0.03, 0.0)
    flump = np.sin(2 * np.pi * np.cumsum(30.0 + 18.0 * np.exp(-tf / 0.06)) / SR + rng.uniform(0, 2 * np.pi))
    flump *= smoothstep(tf / 0.015) * np.exp(-tf / 0.14) * (t >= 0.03)
    out += flump * 1.1 * rms(final["rumble"])
    return out * (1.0 - raised_cosine((t - 0.55) / (t[-1] - 0.55)))


# --------------------------------------------------------------------------------------
# Atmosphérique : réacteur d'avion
# --------------------------------------------------------------------------------------
ATMOS_GAINS_DB = {"roar": 0.0, "whine": -7.0, "buzz": -11.0, "rumble": -7.0}
FAN_BLADES = 22


def atmospheric_stems(n):
    rng = rng_for("atmospheric")
    f = freqs(n)
    T = n / SR
    t = np.arange(n) / SR
    # souffle de jet : 170 Hz – 3,8 kHz, centre vers 900 Hz, brillance lentement variable
    rb = shaped_noise(n, rng, tilt(f, -0.3, 1000) * highpass(f, 170, 2) * lowpass(f, 3800, 2) * bump(f, 900, 2.0, 1.5))
    rd = fft_filter(rb, lowpass(f, 2200, 2))
    w = 0.4 + 0.35 * lfo(n, rng, 1 / T, 1.0, 0.7)
    roar = ((1 - w) * rb + w * rd / rms(rd)) * (1.0 + 0.10 * lfo(n, rng, 0.15, 1.2))
    # sifflement de turbine : trois sons (2,2 / 2,7 / 3,4 kHz) et leurs harmoniques, chacun doublé d'un partiel
    # désaccordé (battements de 0,3 à 0,8 Hz) ; vibrato lent ≤ 0,35 % porté par la vitesse du corps haute pression
    hp_speed = 0.0035 * lfo(n, rng, 1 / T, 0.9, 0.5)
    hp_warp = t + integrate_periodic(hp_speed)
    whine = np.zeros(n)
    for f0, harmonics, twin_cycles, twin_share in ((2730.0, ((1, 1.0), (2, 0.32), (3, 0.08)), 3, 0.30),
                                                   (3410.0, ((1, 0.6), (2, 0.15)), -2, 0.35),
                                                   (2205.0, ((1, 0.45), (2, 0.10)), 5, 0.25)):
        f0 = loop_freq(f0, n)
        am = (1.0 + 0.15 * lfo(n, rng, 0.2, 1.5)) * (1.0 + 0.08 * shaped_noise(n, rng, band(f, 5.0, 25.0)))
        for h, a in harmonics:
            whine += a * am * np.sin(2 * np.pi * h * f0 * hp_warp + rng.uniform(0, 2 * np.pi))
            whine += a * twin_share * am * np.sin(2 * np.pi * h * (f0 + twin_cycles / T) * hp_warp
                                                  + rng.uniform(0, 2 * np.pi))
    # passage des pales de soufflante : fondamentale ~210 Hz (22 pales) riche en harmoniques, plus les « dents de
    # scie » aux multiples de la rotation de l'arbre (~9,5 Hz), vibrato propre au corps basse pression
    shaft = round(9.55 * T) / T
    bpf = FAN_BLADES * shaft
    fan_speed = 0.6 * hp_speed + 0.0012 * lfo(n, rng, 1 / T, 0.7, 0.5)
    fan_warp = t + integrate_periodic(fan_speed - fan_speed.mean())
    buzz = np.zeros(n)
    for m in range(1, 15):
        a = m ** -0.85 * rng.lognormal(0.0, 0.25)
        buzz += a * (1.0 + 0.2 * lfo(n, rng, 0.2, 2.0)) * np.sin(2 * np.pi * m * bpf * fan_warp + rng.uniform(0, 2 * np.pi))
    for m in range(8, 71):
        if m % FAN_BLADES == 0:
            continue
        a = 0.12 * rng.lognormal(0.0, 0.5) * (m / FAN_BLADES) ** -0.5
        buzz += a * (1.0 + 0.3 * lfo(n, rng, 0.2, 2.0)) * np.sin(2 * np.pi * m * shaft * fan_warp + rng.uniform(0, 2 * np.pi))
    # grondement grave modéré
    rumble = shaped_noise(n, rng, tilt(f, -1.0, 60) * highpass(f, 30, 2) * lowpass(f, 140, 2))
    rumble *= 1.0 + 0.12 * shaped_noise(n, rng, band(f, 2.0, 10.0))
    stems = {"roar": roar / rms(roar), "whine": whine / rms(whine), "buzz": buzz / rms(buzz), "rumble": rumble / rms(rumble)}
    return stems, {"bpf_hz": bpf, "shaft_hz": shaft, "vibrato_max_pct": float(100 * np.max(np.abs(hp_speed)))}


# --------------------------------------------------------------------------------------
# Variante « dans le vide »
# --------------------------------------------------------------------------------------
def vacuum_mag(f):
    """Son transmis par la coque : passe-bas doux (420 Hz, 12 dB/octave), grave renforcé de 3 dB sous ~110 Hz."""
    return lowpass(f, 420, 2) * low_shelf(f, 110, 3.0) * highpass(f, 22, 1)


def with_fade_in(x, seconds=ONESHOT_FADE_IN):
    y = x.copy()
    k = round(seconds * SR)
    y[:k] *= raised_cosine(np.arange(k) / k)
    return y


# --------------------------------------------------------------------------------------
# Rendu complet : synthèse (une fois), puis assemblage pour un raccord et un recalage de sonie donnés
# --------------------------------------------------------------------------------------
FAMILIES = ("ion", "hydrogen", "atmospheric")


def synthesize(ion_variant=ION_VARIANT, families=FAMILIES):
    """Matériau des familles demandées (toutes par défaut), avant le choix du raccord : boucle, couches finales, boucle
    « vide » et son gain. L'ionique est construite selon `ion_variant` (voir ION_STYLES)."""
    if ion_variant not in ION_STYLES:
        raise ValueError("variante ionique inconnue : %r (attendu : %s)" % (ion_variant, ", ".join(ION_VARIANTS)))
    mat = {}
    if "ion" in families:
        n = round(LOOP_SECONDS["ion"] * SR)
        eng, stems, gains = ion_build(n, ion_variant)
        mat["ion"] = normalize_loop(stems, gains)
        mat["ion"]["eng"] = eng
        mat["ion"]["variant"] = ion_variant
        chop = eng["chop"]
        measured = ion_chop_measures(mat["ion"]["loop"], chop)
        cad = measured["cadence_hz"]
        mat["ion"]["info"].update({
            "variant": ion_variant,
            "chop_cycles": chop["cycles"],
            "chop_fast_time_pct": float(100.0 * np.mean(chop["fast"] > 0.5)),
            "chop_rate_hz_fast": [float(np.min(chop["rate"][chop["fast"] > 0.99])),
                                  float(np.max(chop["rate"][chop["fast"] > 0.99]))],
            "chop_rate_hz_slow": [float(np.min(chop["rate"][chop["fast"] < 0.01])),
                                  float(np.max(chop["rate"][chop["fast"] < 0.01]))],
            "chop_depth_db_measured": [float(np.percentile(measured["depth_db"], q)) for q in (25, 50, 75)],
            "cadence_hz_measured": [float(np.min(cad)), float(np.median(cad)), float(np.max(cad))],
            "cadence_slow_pct": float(100.0 * np.mean(cad < 6.0)),
            "cadence_fast_pct": float(100.0 * np.mean(cad > 20.0)),
        })
    if "hydrogen" in families:
        n = round(LOOP_SECONDS["hydrogen"] * SR)
        stems, extra = hydrogen_stems(n)
        mat["hydrogen"] = normalize_loop(stems, HYDROGEN_GAINS_DB)
        mat["hydrogen"]["info"].update(extra)
    if "atmospheric" in families:
        n = round(LOOP_SECONDS["atmospheric"] * SR)
        stems, extra = atmospheric_stems(n)
        mat["atmospheric"] = normalize_loop(stems, ATMOS_GAINS_DB)
        mat["atmospheric"]["info"].update(extra)
    for m in mat.values():
        loop = m["loop"]
        muffled = fft_filter(loop, vacuum_mag(freqs(len(loop))))
        m["vacuum_gain"] = float(db_to_gain(loudness_lufs(loop, circular=True) - VACUUM_DROP_LU
                                            - loudness_lufs(muffled, circular=True)))
        m["vacuum"] = muffled * m["vacuum_gain"]
        m["info"]["vacuum_gain_db"] = float(gain_to_db(m["vacuum_gain"]))
    return mat


def family_loops(m, rot, trim=(0.0, 0.0)):
    """(boucle normale, boucle « vide ») d'une famille commençant à l'échantillon rot, recalages (dB) appliqués."""
    return (np.roll(m["loop"], -rot) * float(db_to_gain(trim[0])),
            np.roll(m["vacuum"], -rot) * float(db_to_gain(trim[1])))


def assemble(mat, rotations, trims=None):
    """Les sons des familles présentes dans `mat` (les 12 pour un matériau complet ; signaux flottants avant encodage)
    pour des raccords donnés (échantillons, par famille) et des recalages de sonie (dB, normal et « vide », par
    famille). Les sons ponctuels sont limités hors boucle, puis filtrés pour le vide dans leur contexte de jeu (la
    boucle qui précède ou qui suit), avec le gain « vide » de leur boucle. Un même recalage vaut pour une boucle et ses
    sons ponctuels : les enchaînements restent exacts."""
    trims = trims or {}
    sounds = {}
    families = [f for f in FAMILIES if f in mat]
    for family in families:
        m, rot = mat[family], rotations[family]
        loop, vac = family_loops(m, rot)
        sounds[family + "_loop"], sounds[family + "_loop_vacuum"] = loop, vac
        g = m["vacuum_gain"]
        if family == "ion":
            stop = ion_stop(m["loop"], rot)
            sounds["ion_stop"] = stop * limiter_gain(stop)
            sounds["ion_stop_vacuum"] = g * filter_in_context(sounds["ion_stop"], vacuum_mag, before=loop)
        elif family == "hydrogen":
            final = {k: np.roll(v, -rot) for k, v in m["final"].items()}
            start = hydrogen_start(final, len(loop))
            sounds["hydrogen_start"] = start * limiter_gain(start)
            stop = hydrogen_stop(final)
            sounds["hydrogen_stop"] = stop * limiter_gain(stop)
            sounds["hydrogen_start_vacuum"] = g * filter_in_context(sounds["hydrogen_start"], vacuum_mag, after=loop)
            sounds["hydrogen_stop_vacuum"] = g * filter_in_context(sounds["hydrogen_stop"], vacuum_mag, before=loop)
    for name in ONESHOTS:
        if family_of(name) not in families:
            continue
        for variant in (name, name + "_vacuum"):
            sounds[variant] = with_fade_in(sounds[variant])
    for name in files_of(families):
        trim = trims.get(family_of(name), (0.0, 0.0))[1 if name.endswith("_vacuum") else 0]
        sounds[name] = sounds[name] * float(db_to_gain(trim))
        x = sounds[name]
        if len(x) != expected_samples(name):
            raise AssertionError("%s : %d échantillons au lieu de %d" % (name, len(x), expected_samples(name)))
        if gain_to_db(np.max(np.abs(x))) > PEAK_CEILING_DBFS - 0.3:
            # garde-fou (variantes « vide » surtout) : un limiteur non circulaire casserait une boucle, on refuse
            raise AssertionError("%s dépasse le plafond avant encodage (%.2f dBFS)" % (name, gain_to_db(np.max(np.abs(x)))))
    return sounds


# --------------------------------------------------------------------------------------
# ffmpeg : encodage, décodage, mesures
# --------------------------------------------------------------------------------------
def tool(name):
    exe = os.environ.get(name.upper()) or shutil.which(name)
    if not exe:
        raise SystemExit("%s introuvable : l'ajouter au PATH ou définir la variable %s" % (name, name.upper()))
    return exe


def run(cmd, data=None):
    r = subprocess.run(cmd, input=data, capture_output=True)
    if r.returncode != 0:
        raise RuntimeError("échec de %s : %s" % (os.path.basename(cmd[0]), r.stderr.decode("utf-8", "replace")[-800:]))
    return r


def _ogg_crc_table():
    table = []
    for i in range(256):
        r = i << 24
        for _ in range(8):
            r = ((r << 1) ^ 0x04C11DB7) if r & 0x80000000 else (r << 1)
        table.append(r & 0xFFFFFFFF)
    return table


OGG_CRC_TABLE = _ogg_crc_table()


def ogg_crc(data):
    """CRC des pages Ogg (polynôme 0x04C11DB7, sans réflexion, valeur initiale 0)."""
    crc = 0
    for b in data:
        crc = ((crc << 8) & 0xFFFFFFFF) ^ OGG_CRC_TABLE[((crc >> 24) ^ b) & 0xFF]
    return crc


def ogg_pages(data):
    """[(début, longueur, granule, drapeaux)] des pages d'un flux Ogg."""
    import struct
    pages, i = [], 0
    while i + 27 <= len(data):
        if data[i:i + 4] != b"OggS":
            raise ValueError("page Ogg invalide à l'octet %d" % i)
        nseg = data[i + 26]
        size = 27 + nseg + sum(data[i + 27:i + 27 + nseg])
        pages.append((i, size, struct.unpack_from("<q", data, i + 6)[0], data[i + 5]))
        i += size
    return pages


def set_end_granule(data, total):
    """Ramène le granule de la page de fin à `total` (CRC recalculé). Le décodeur rogne alors au même endroit que pour
    le rembourrage habituel de Vorbis. Rend None si un paquet audio au-delà de `total` n'est pas sur la dernière page."""
    import struct
    pages = ogg_pages(data)
    start, size, _granule, flags = pages[-1]
    if not flags & 0x04:
        raise ValueError("la dernière page Ogg n'est pas une fin de flux")
    if len(pages) > 1 and pages[-2][2] > total:
        return None
    page = bytearray(data[start:start + size])
    stored = struct.unpack_from("<I", page, 22)[0]
    page[22:26] = b"\0\0\0\0"
    if ogg_crc(page) != stored:
        raise ValueError("CRC Ogg inattendu (page de fin)")
    struct.pack_into("<q", page, 6, total)
    struct.pack_into("<I", page, 22, ogg_crc(page))
    return bytes(data[:start]) + bytes(page)


def encode_ogg(x, path, continuation=None):
    """OGG Vorbis mono 48 kHz -q:a 6, octets reproductibles (bitexact : numéro de série fixe, pas de version).
    continuation : ce qui suit le son en jeu (le début de la boucle pour une boucle ou pour l'allumage). L'encodeur
    le reçoit après la fin, puis le granule de fin est ramené à len(x) : le jeu ne le joue pas, mais le dernier bloc
    Vorbis est codé avec sa vraie suite au lieu d'un silence, et le raccord ne prend pas de saut de codage."""
    tmp = path + ".part"
    cmd = [tool("ffmpeg"), "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
           "-f", "f32le", "-ar", str(SR), "-ac", "1", "-i", "pipe:0",
           "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact",
           "-c:a", "libvorbis", "-q:a", VORBIS_QUALITY, "-f", "ogg", tmp]
    data = None
    for extra in ((4096, 3072, 2048, 1536, 1024) if continuation is not None else ()):
        run(cmd, np.concatenate([x, np.resize(continuation, extra)]).astype("<f4").tobytes())
        with open(tmp, "rb") as fh:
            data = set_end_granule(fh.read(), len(x))
        if data is not None:
            break
    if data is None:
        run(cmd, np.asarray(x, dtype="<f4").tobytes())
        with open(tmp, "rb") as fh:
            data = fh.read()
    with open(tmp, "wb") as fh:
        fh.write(data)
    os.replace(tmp, path)


def probe(path):
    r = run([tool("ffprobe"), "-v", "error", "-show_streams", "-of", "json", path])
    s = json.loads(r.stdout.decode("utf-8"))["streams"][0]
    return {"codec": s.get("codec_name"), "channels": int(s.get("channels", 0)), "sample_rate": int(s.get("sample_rate", 0))}


def ogg_end_granule(path):
    """Granule de la page de fin de flux : le nombre exact d'échantillons que rend le décodeur du jeu."""
    with open(path, "rb") as fh:
        pages = ogg_pages(fh.read())
    if not pages:
        raise ValueError("%s : aucune page Ogg" % path)
    return pages[-1][2]


def decode(path):
    """Échantillons décodés (float64) comme les rend le jeu : du premier échantillon jusqu'au dernier granule Ogg
    (JOrbisAudioStream s'arrête à la position de la page de fin). Le démultiplexeur ffmpeg rogne mal les sons dont
    l'audio tient dans une page ; on décode donc sans rognage (-flags2 +skip_manual), on retrouve le début dans le
    décodage normal (mêmes paquets, mêmes valeurs) et on coupe au granule. Canaux en colonnes si le son n'est pas mono."""
    channels = probe(path)["channels"]
    base = [tool("ffmpeg"), "-nostdin", "-v", "error"]
    tail = ["-i", path, "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1"]
    normal = np.frombuffer(run(base + tail).stdout, dtype="<f4").reshape(-1, channels)
    raw = np.frombuffer(run(base + ["-flags2", "+skip_manual"] + tail).stdout, dtype="<f4").reshape(-1, channels)
    k = min(64, len(normal))
    skip = None
    for s in range(0, min(8192, len(raw) - k + 1)):
        # tout le recouvrement doit coïncider : un début silencieux ne suffit pas à fixer le décalage
        m = min(len(normal), len(raw) - s)
        if np.array_equal(raw[s:s + k], normal[:k]) and np.array_equal(raw[s:s + m], normal[:m]):
            skip = s
            break
    total = ogg_end_granule(path)
    if skip is None or skip + total > len(raw):
        raise RuntimeError("%s : décodage incohérent (début %s, %d échantillons pour %d attendus)"
                           % (path, skip, len(raw), total))
    x = raw[skip:skip + total].astype(float)
    return x[:, 0] if channels == 1 else x


def ffmpeg_ebur128(path):
    """(sonie intégrée LUFS, pic d'échantillon dBFS, pic vrai dBTP) selon le filtre ffmpeg ebur128."""
    r = subprocess.run([tool("ffmpeg"), "-nostdin", "-hide_banner", "-i", path, "-af", "ebur128=peak=sample+true",
                        "-f", "null", "-"], capture_output=True)
    text = r.stderr.decode("utf-8", "replace").split("Summary:")[-1]
    integ = re.search(r"I:\s*(-?[\d.]+|-inf)\s*LUFS", text)
    peaks = re.findall(r"Peak:\s*(-?[\d.]+|-inf)\s*dBFS", text)
    num = lambda s: float("-inf") if s == "-inf" else float(s)  # noqa: E731
    return (num(integ.group(1)) if integ else float("nan"),
            num(peaks[0]) if len(peaks) > 0 else float("nan"),
            num(peaks[1]) if len(peaks) > 1 else float("nan"))


def spectrogram(path, png):
    run([tool("ffmpeg"), "-nostdin", "-v", "error", "-y", "-i", path, "-lavfi",
         "showspectrumpic=s=1200x500:scale=log:fscale=log:legend=1", png])


# --------------------------------------------------------------------------------------
# Aperçus pour le joueur (WAV 48 kHz 16 bits, rendus depuis les .ogg décodés : ce que le jeu jouera)
# --------------------------------------------------------------------------------------
def varispeed(loop, rates):
    """Lecture à vitesse variable d'une boucle (hauteur ET tempo, comme AL_PITCH), interpolation de Catmull-Rom."""
    n = len(loop)
    pos = np.concatenate([[0.0], np.cumsum(rates[:-1])])
    i = np.floor(pos).astype(int)
    fr = pos - i
    xm1, x0, x1, x2 = loop[(i - 1) % n], loop[i % n], loop[(i + 1) % n], loop[(i + 2) % n]
    return x0 + 0.5 * fr * (x1 - xm1 + fr * (2 * xm1 - 5 * x0 + 4 * x1 - x2 + fr * (3 * (x0 - x1) + x2 - xm1)))


def silence(seconds):
    return np.zeros(round(seconds * SR))


def crossfade_append(a, b, seconds=0.015):
    """a puis b, avec un fondu enchaîné à puissance constante de quelques ms (passage boucle → coupure en jeu)."""
    k = round(seconds * SR)
    u = np.arange(k) / k
    mid = a[-k:] * np.cos(0.5 * np.pi * u) + b[:k] * np.sin(0.5 * np.pi * u)
    return np.concatenate([a[:-k], mid, b[k:]])


def sequence_hydrogen(d, suffix=""):
    loop = d["hydrogen_loop" + suffix]
    body = np.concatenate([d["hydrogen_start" + suffix], loop, loop, loop])
    return crossfade_append(body, d["hydrogen_stop" + suffix])


def sequence_ion(d, suffix=""):
    loop = d["ion_loop" + suffix]
    body = np.tile(loop, 3)
    k = round(0.3 * SR)
    body[:k] *= raised_cosine(np.arange(k) / k)
    return crossfade_append(body, d["ion_stop" + suffix])


def sequence_atmospheric(d, suffix=""):
    """3 tours de boucle ; la hauteur monte de 0,6× à 1,0× sur les 2 premières secondes et redescend sur les 2
    dernières (le volume suit : −9 dB à 0,6×), comme une montée et une descente en régime."""
    loop = d["atmospheric_loop" + suffix]
    n = len(loop)
    k = round(2.0 * SR)
    ramp = 0.6 + 0.4 * smoothstep(np.arange(k) / (k - 1))
    flat = int(round(3 * n - 2 * ramp.sum()))
    rates = np.concatenate([ramp, np.ones(flat), ramp[::-1]])
    y = varispeed(loop, rates) * db_to_gain(-9.0 * (1.0 - rates) / 0.4)
    a, b = round(0.25 * SR), round(0.6 * SR)
    y[:a] *= raised_cosine(np.arange(a) / a)
    y[-b:] *= raised_cosine(np.arange(b)[::-1] / b)
    return y


def write_wav16(path, x, rng):
    """WAV PCM 16 bits mono 48 kHz, avec dither triangulaire (tiré d'un générateur à graine)."""
    from scipy.io import wavfile
    y = x * 32767.0 + rng.uniform(-0.5, 0.5, len(x)) + rng.uniform(-0.5, 0.5, len(x))
    wavfile.write(path, SR, np.clip(np.round(y), -32768, 32767).astype("<i2"))


def write_previews(decoded, folder, ion_variant=ION_VARIANT):
    """Aperçus des sons livrés : hydrogène, atmosphérique, ionique (nommé d'après sa variante) et tout le vide."""
    os.makedirs(folder, exist_ok=True)
    rng = rng_for("previews")
    pad_in, pad_out = silence(0.5), silence(0.8)
    gap = silence(1.2)
    previews = {
        "apercu_hydrogene.wav": sequence_hydrogen(decoded),
        "apercu_atmospherique.wav": sequence_atmospheric(decoded),
        "apercu_ionique_%s.wav" % ion_variant: sequence_ion(decoded),
        "apercu_vide.wav": np.concatenate([sequence_hydrogen(decoded, "_vacuum"), gap,
                                           sequence_atmospheric(decoded, "_vacuum"), gap,
                                           sequence_ion(decoded, "_vacuum")]),
    }
    paths = []
    for name, body in previews.items():
        path = os.path.join(folder, name)
        write_wav16(path, np.concatenate([pad_in, body, pad_out]), rng)
        paths.append((path, (len(body) + len(pad_in) + len(pad_out)) / SR))
    return paths


def write_ion_previews(decoded, folder, variant, normal=True):
    """Aperçus d'écoute comparée d'une variante ionique : 3 tours de boucle puis l'arrêt, normal (sauf normal=False :
    déjà écrit par write_previews pour la variante livrée) et dans le vide. Un générateur de dither par fichier."""
    os.makedirs(folder, exist_ok=True)
    pad_in, pad_out = silence(0.5), silence(0.8)
    paths = []
    for suffix, label in ((("", ""),) if normal else ()) + (("_vacuum", "_vide"),):
        name = "apercu_ionique_%s%s.wav" % (variant, label)
        body = np.concatenate([pad_in, sequence_ion(decoded, suffix), pad_out])
        path = os.path.join(folder, name)
        write_wav16(path, body, rng_for("previews.ion.%s%s" % (variant, label)))
        paths.append((path, len(body) / SR))
    return paths


# --------------------------------------------------------------------------------------
# Choix du raccord par essais d'encodage
# --------------------------------------------------------------------------------------
def encode_decode(x, folder, continuation=None):
    path = os.path.join(folder, "essai.ogg")
    encode_ogg(x, path, continuation)
    return decode(path)


def choose_seams(mat, count=10):
    """Recalage de sonie puis raccord de chaque famille, d'après les boucles DÉCODÉES.
    1) Vorbis déplace un peu la sonie : on mesure l'écart sur la boucle normale et la boucle « vide » décodées.
    2) Vorbis ajoute une erreur lente et faible (~0,3 % du signal) qui prend une valeur différente en fin et en début de
       flux : elle se voit au raccord des boucles « vide », très lisses. Parmi `count` raccords où le niveau local est bon,
       on garde celui dont les sauts décodés (normal et vide) sont les plus ordinaires, parmi ceux dont le niveau
       décodé des 50 ms autour du raccord reste à ± SEAM_MAX_RMS_DB de celui de la boucle (s'il y en a : un son très
       haché, comme l'ionique, n'a pas partout le niveau moyen). Déterministe (encodeur bitexact).
    Rend (raccords, recalages, essais {famille: [(raccord, centile normal, centile vide, écart normal, écart vide)]})."""
    import tempfile
    rotations, trims, trials = {}, {}, {}
    with tempfile.TemporaryDirectory(prefix="thruster_sounds_") as tmp:
        for family in [f for f in FAMILIES if f in mat]:
            m = mat[family]
            cands = rotation_candidates(list(family_loops(m, 0)), count=count)
            normal, vac = family_loops(m, cands[0])
            trim = (TARGET_LUFS - loudness_lufs(encode_decode(normal, tmp, normal), circular=True),
                    TARGET_LUFS - VACUUM_DROP_LU - loudness_lufs(encode_decode(vac, tmp, vac), circular=True))
            results = []
            for r in cands:
                normal, vac = family_loops(m, r, trim)
                sn = seam_stats(encode_decode(normal, tmp, normal))
                sv = seam_stats(encode_decode(vac, tmp, vac))
                results.append((r, sn["jump_percentile"], sv["jump_percentile"], sn["seam_rms_delta_db"],
                                sv["seam_rms_delta_db"]))
            level_ok = [e for e in results if max(abs(e[3]), abs(e[4])) <= SEAM_MAX_RMS_DB] or results
            best = min(level_ok, key=lambda e: (max(e[1], e[2]), e[1] + e[2]))
            rotations[family], trims[family], trials[family] = best[0], trim, results
    return rotations, trims, trials


# --------------------------------------------------------------------------------------
# Programme
# --------------------------------------------------------------------------------------
def encode_all(sounds, names, folder):
    """Encode `names` dans `folder` (avec leur suite de jeu), relit les .ogg et refuse durée ou pic hors normes."""
    os.makedirs(folder, exist_ok=True)
    decoded = {}
    for name in names:
        path = os.path.join(folder, name + ".ogg")
        follow = continuation_of(name)
        encode_ogg(sounds[name], path, sounds[follow] if follow else None)
        decoded[name] = decode(path)
    problems = []
    for name in names:
        y = decoded[name]
        if y.ndim != 1 or len(y) != expected_samples(name):
            problems.append("%s : %s échantillons décodés au lieu de %d" % (name, y.shape, expected_samples(name)))
        elif gain_to_db(np.max(np.abs(y))) > PEAK_CEILING_DBFS:
            problems.append("%s : pic décodé %.2f dBFS > %.1f" % (name, gain_to_db(np.max(np.abs(y))), PEAK_CEILING_DBFS))
    if problems:
        raise SystemExit("\n".join(problems))
    return decoded


def render(folder, ion_variant=ION_VARIANT, families=FAMILIES):
    """Synthèse, choix des raccords, assemblage et encodage des familles demandées dans `folder`.
    Rend (sons décodés, mesures de synthèse, raccords, essais de raccord)."""
    mat = synthesize(ion_variant, families)
    rotations, trims, trials = choose_seams(mat)
    sounds = assemble(mat, rotations, trims)
    decoded = encode_all(sounds, files_of(families), folder)
    info = {f: dict(mat[f]["info"], rotation_s=rotations[f] / SR, trim_db=trims[f]) for f in mat}
    return decoded, info, rotations, trials


def render_ion(variant, folder):
    """Une variante ionique seule (ion_loop, ion_stop et leurs variantes « vide ») dans `folder`, hors ressources :
    mêmes octets que si elle était livrée (chaque famille est indépendante)."""
    return render(folder, variant, ("ion",))


def report(say, folder, decoded, info, rotations, trials, ion_variant):
    names = [x for x in FILES if x in decoded]
    loops = [x for x in LOOPS if x in decoded]
    say("Fichiers (%s) :" % folder)
    say("  %-26s %7s %9s %9s %9s %9s" % ("nom", "durée", "LUFS", "ffmpeg I", "pic dBFS", "vrai dBTP"))
    for name in names:
        y = decoded[name]
        integ, _sp, tp = ffmpeg_ebur128(os.path.join(folder, name + ".ogg"))
        say("  %-26s %6.3fs %9.2f %9.1f %9.2f %9.1f" % (name, len(y) / SR, loudness_lufs(y, circular=name in LOOPS
                                                       or name[:-7] in LOOPS), integ, gain_to_db(np.max(np.abs(y))), tp))
    say("Raccords (sur les .ogg décodés) :")
    for name in [x for x in names if x in LOOPS or x[:-7] in LOOPS]:
        s = seam_stats(decoded[name])
        say("  %-26s saut %.5f (centile %.1f des sauts ; médiane %.5f, 99e %.5f, max %.5f) ; RMS ±25 ms %+.2f dB"
            % (name, s["jump"], s["jump_percentile"], s["diff_median"], s["diff_p99"], s["diff_max"],
               s["seam_rms_delta_db"]))
    if "hydrogen_start" in decoded:
        for suffix in ("", "_vacuum"):
            a, b = decoded["hydrogen_start" + suffix], decoded["hydrogen_loop" + suffix]
            say("  hydrogen_start%s -> loop%s : saut %.5f (99e centile des sauts de la boucle %.5f)"
                % (suffix, suffix, abs(a[-1] - b[0]), np.percentile(np.abs(np.diff(b)), 99)))
    say("Motifs (autocorrélation de l'enveloppe, max entre 0,3 s et la demi-boucle) :")
    for name in loops:
        sc = repetition_scores(decoded[name])
        say("  %-18s " % name + " ; ".join("%s %.2f @ %.2f s" % (k, v, lag) for k, (v, lag) in sc.items()))
    for name in [x for x in ("ion_loop",) if x in decoded]:
        say("  %-18s spectre par octave (dB sous la plus forte) : " % name
            + " ; ".join("%g Hz %+.1f" % (c, v) for c, v in octave_bands_db(decoded[name]).items()))
    say("Raies tenues (« bips ») : saillie ≥ 10 dB sur ± 100 Hz, niveau ≥ −100 dB ; dans les arrêts, par tranches :")
    for name in [x for x in ("ion_loop", "ion_stop") if x in decoded]:
        found = (tonal_peaks(decoded[name], f_min=20.0) if name == "ion_loop"
                 else [(fq, sal, lv) for _t, fq, sal, lv in tonal_peaks_over_time(decoded[name], f_min=20.0)])
        high = [e for e in found if e[0] > 1000.0]
        say("  %-18s au-dessus de 1 kHz : %s ; en dessous : %s" % (
            name, "aucune" if not high else ", ".join("%.0f Hz" % e[0] for e in high[:12]),
            "aucune" if len(found) == len(high) else "%d (%.0f à %.0f Hz)" % (
                len(found) - len(high), min(e[0] for e in found if e[0] <= 1000.0),
                max(e[0] for e in found if e[0] <= 1000.0))))
    say("Choix des raccords (essais d'encodage ; centiles des sauts décodés normal / vide, écarts de niveau en dB) :")
    for family in [f for f in FAMILIES if f in rotations]:
        say("  %-12s " % family + " ; ".join("%s%.3f s : %.1f / %.1f (%+.1f / %+.1f)"
                                            % ("*" if r == rotations[family] else "", r / SR, pn, pv, dn, dv)
                                            for r, pn, pv, dn, dv in trials[family]))
    say("Synthèse : " + json.dumps(info, ensure_ascii=False, default=float))


def main(argv=None):
    ap = argparse.ArgumentParser(description="Génère les sons des propulseurs (synthèse pure, graine fixe).")
    ap.add_argument("--out", default=DEFAULT_OUT, help="dossier des .ogg (défaut : ressources du mod)")
    ap.add_argument("--previews", default=DEFAULT_PREVIEWS, help="dossier des aperçus WAV (défaut : build/sound_previews)")
    ap.add_argument("--no-previews", action="store_true", help="ne pas écrire les aperçus")
    ap.add_argument("--ion-variant", choices=ION_VARIANTS, default=ION_VARIANT, metavar="|".join(ION_VARIANTS),
                    help="variante ionique écrite dans --out (défaut : %s, constante ION_VARIANT)" % ION_VARIANT)
    ap.add_argument("--no-compare", action="store_true",
                    help="ne pas rendre les autres variantes ioniques (écoute comparée, dans <previews>/ion_<variante>)")
    ap.add_argument("--spectrograms", metavar="DOSSIER", help="écrire aussi un spectrogramme PNG par fichier")
    ap.add_argument("--quiet", action="store_true", help="n'afficher que les erreurs")
    args = ap.parse_args(argv)
    say = (lambda *a: None) if args.quiet else print
    if args.ion_variant != ION_VARIANT:
        print("Attention : variante ionique %s au lieu de %s (constante ION_VARIANT) : les .ogg ioniques de %s ne "
              "correspondront plus à la génération par défaut." % (args.ion_variant, ION_VARIANT, args.out),
              file=sys.stderr)

    decoded, info, rotations, trials = render(args.out, args.ion_variant)
    say("Variante ionique livrée : %s" % args.ion_variant)
    report(say, args.out, decoded, info, rotations, trials, args.ion_variant)
    compared = {}
    if not args.no_previews:
        for path, dur in (write_previews(decoded, args.previews, args.ion_variant)
                          + write_ion_previews(decoded, args.previews, args.ion_variant, normal=False)):
            say("Aperçu : %s (%.1f s)" % (path, dur))
        if not args.no_compare:
            for variant in [v for v in ION_VARIANTS if v != args.ion_variant]:
                folder = os.path.join(args.previews, "ion_" + variant)
                d, inf, rot, tr = render_ion(variant, folder)
                compared[variant] = folder
                say("Variante ionique %s (écoute comparée, hors ressources) :" % variant)
                report(say, folder, d, inf, rot, tr, variant)
                for path, dur in write_ion_previews(d, args.previews, variant):
                    say("Aperçu : %s (%.1f s)" % (path, dur))
    if args.spectrograms:
        os.makedirs(args.spectrograms, exist_ok=True)
        for name in FILES:
            spectrogram(os.path.join(args.out, name + ".ogg"), os.path.join(args.spectrograms, name + ".png"))
        for variant, folder in compared.items():
            sub = os.path.join(args.spectrograms, "ion_" + variant)
            os.makedirs(sub, exist_ok=True)
            for name in files_of(("ion",)):
                spectrogram(os.path.join(folder, name + ".ogg"), os.path.join(sub, name + ".png"))
        say("Spectrogrammes : %s" % args.spectrograms)
    return 0


if __name__ == "__main__":
    sys.exit(main())
