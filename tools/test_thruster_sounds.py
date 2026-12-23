#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Tests de tools/thruster_sounds.py et des 12 sons qu'il écrit dans src/main/resources/assets/spacecraft/sounds/thruster/.

Sur les fichiers (décodés comme le jeu les rend, jusqu'au dernier granule Ogg) : présence de tous les fichiers et d'eux
seuls, OGG Vorbis mono 48 kHz, durée exacte, pic ≤ −1 dBFS, raccord de boucle sans saut (saut comparable aux sauts
ordinaires du signal, RMS des 50 ms autour du raccord à ±1,5 dB de celui de la boucle), sonie des boucles (−16 LUFS,
variantes « vide » 6 LU plus bas), variantes « vide » alignées échantillon par échantillon et étouffées, allumage qui
s'enchaîne avec la boucle, pas de motif répétitif, pages Ogg valides (CRC). Les 8 sons validés à l'écoute (hydrogène et
atmosphérique) sont figés à l'octet ; les 4 sons ioniques sont ceux de la variante ION_VARIANT.
Variantes ioniques (C1, C2) : rendues dans un dossier temporaire et soumises aux mêmes contrôles, plus leur caractère :
grondement sombre (octave de 125 Hz en tête, chute vers 1 kHz, presque rien au-dessus de 3 kHz), aucune raie fine et
tenue au-dessus de 1 kHz (le « bip ») ni dans la boucle ni dans l'arrêt, sans rapport avec la fusée et le réacteur.
Sautés si ffmpeg/ffprobe sont introuvables.
Sans ffmpeg : le hachage mesuré (profondeur crête-creux, cadence errante entre épisodes lents et rapides, irrégularité,
fronts sans clic), l'arrêt qui ralentit et s'éteint, mesure de sonie (BS.1770), limiteur, bruits et modulations
périodiques (couches ioniques comprises), mesure du raccord, déterminisme de la synthèse (graine fixe), ligne de
commande (aucune source audio extérieure, variantes C1 et C2 seulement), C2 = C1 sans le ronronnement.

Usage : python -I -X utf8 -B -m pytest -p no:cacheprovider tools/test_thruster_sounds.py
        (ou : python -I -X utf8 tools/test_thruster_sounds.py) ; -B : pytest n'écrit pas de __pycache__ dans le dépôt
"""
import hashlib
import os
import shutil
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.append(os.path.dirname(os.path.abspath(__file__)))

import numpy as np  # noqa: E402

import thruster_sounds as ts  # noqa: E402

HAVE_FFMPEG = bool((os.environ.get("FFMPEG") or shutil.which("ffmpeg"))
                   and (os.environ.get("FFPROBE") or shutil.which("ffprobe")))
ION_FILES = ts.files_of(("ion",))

# sons validés à l'écoute par le joueur : ni leurs fichiers ni leurs paramètres ne doivent changer
VALIDATED_SHA256 = {
    "atmospheric_loop": "84cf11f90498201be8fd29d8ceea67bd6d286494f581b2cbd1182a5741b11456",
    "atmospheric_loop_vacuum": "daefd757924f6ba74fb60cda41c168acac05d896483e750ec7fbdf3ac712ae7a",
    "hydrogen_loop": "1a9a6418fc62cc72a3c1292aebfb6f53c875509b288698b9aa8b736971184f89",
    "hydrogen_loop_vacuum": "13812880ad32404e983380fbe9c4af68e59a418a78267cd3f474e94e2cc8d9f4",
    "hydrogen_start": "5f977b5c1ce18fcf0e5e2a7e12d8acdc83570250573b20de2a3f0ba55557b129",
    "hydrogen_start_vacuum": "5394e0f3deb67ece63092ee3bff613fa22c7f5140eede28dd88ea8e8432d7f35",
    "hydrogen_stop": "4eb9e330b2e2f9032b9d8e1a41c573919a6bec03a6b6ff80dbc8ddd00e336014",
    "hydrogen_stop_vacuum": "3cf4c3699e7f52a9888f362bcacff53fdb43143694f38a674815479fecb8519d",
}

_RENDERS = {}
_TEMP = []


def rendered(variant):
    """Variante ionique rendue une fois par session de test, dans un dossier temporaire : (dossier, sons décodés)."""
    if variant not in _RENDERS:
        if not _TEMP:
            _TEMP.append(tempfile.mkdtemp(prefix="thruster_sounds_test_"))
        folder = os.path.join(_TEMP[0], "ion_" + variant)
        _RENDERS[variant] = (folder, ts.render_ion(variant, folder)[0])
    return _RENDERS[variant]


def tearDownModule():
    for folder in _TEMP:
        shutil.rmtree(folder, ignore_errors=True)


def db_to_ratio(db):
    return float(10.0 ** (db / 20.0))


def sha256_of(path):
    with open(path, "rb") as fh:
        return hashlib.sha256(fh.read()).hexdigest()


def band_db(x, lo, hi):
    """Part (dB) de l'énergie entre lo et hi."""
    f = ts.freqs(len(x))
    spec = np.abs(np.fft.rfft(x)) ** 2
    return float(10 * np.log10(spec[(f >= lo) & (f < hi)].sum() / spec.sum()))


class SoundFilesPresentTest(unittest.TestCase):
    def test_all_files_and_only_them(self):
        self.assertTrue(os.path.isdir(ts.DEFAULT_OUT), ts.DEFAULT_OUT)
        found = {f for f in os.listdir(ts.DEFAULT_OUT) if f.endswith(".ogg")}
        self.assertEqual({n + ".ogg" for n in ts.FILES}, found)
        self.assertEqual(12, len(ts.FILES))
        self.assertFalse([f for f in os.listdir(ts.DEFAULT_OUT) if f.endswith(".part")])

    def test_validated_sounds_are_unchanged(self):
        self.assertEqual(set(ts.files_of(("hydrogen", "atmospheric"))), set(VALIDATED_SHA256))
        for name, digest in VALIDATED_SHA256.items():
            self.assertEqual(digest, sha256_of(os.path.join(ts.DEFAULT_OUT, name + ".ogg")), name)


class DecodedChecks:
    """Contrôles d'un jeu de sons décodés. La classe de test fournit : names (les fichiers), folder (où sont les .ogg)
    et audio {nom: signal décodé}, rempli dans setUpClass."""
    names = ()
    folder = None
    audio = {}

    def path_of(self, name):
        return os.path.join(self.folder, name + ".ogg")

    def get(self, name):
        if name not in self.audio:
            self.fail("%s.ogg manquant" % name)
        return self.audio[name]

    def loop_names(self):
        return [n for n in self.names if ts.continuation_of(n) == n]

    def base_names(self):
        return [b for b in ts.BASE_SOUNDS if b in self.names]

    def test_vorbis_mono_48k(self):
        for name in self.names:
            info = ts.probe(self.path_of(name))
            self.assertEqual(("vorbis", 1, 48000), (info["codec"], info["channels"], info["sample_rate"]), name)
            self.assertEqual(1, self.get(name).ndim, name)

    def test_exact_durations(self):
        for name in self.names:
            self.assertEqual(ts.expected_samples(name), len(self.get(name)), name)
        for name in self.loop_names():
            self.assertTrue(6.0 <= len(self.get(name)) / ts.SR <= 8.0, name)
        for name, (lo, hi) in {"hydrogen_start": (0.9, 1.1), "hydrogen_stop": (0.7, 0.9), "ion_stop": (3.0, 4.0)}.items():
            if name in self.names:
                self.assertTrue(lo <= len(self.get(name)) / ts.SR <= hi, name)

    def test_peak_at_most_minus_one_dbfs(self):
        for name in self.names:
            peak = float(ts.gain_to_db(np.max(np.abs(self.get(name)))))
            self.assertLessEqual(peak, ts.PEAK_CEILING_DBFS, "%s : pic %.2f dBFS" % (name, peak))

    def test_loop_seams_have_no_jump(self):
        for name in self.loop_names():
            s = ts.seam_stats(self.get(name))
            # le saut du raccord est un saut ordinaire : pas plus grand que 99 % des sauts entre échantillons voisins
            self.assertLessEqual(s["jump_percentile"], 99.0, "%s : %r" % (name, s))
            self.assertLessEqual(s["jump"], s["diff_p99"], "%s : %r" % (name, s))
            self.assertLessEqual(abs(s["seam_rms_delta_db"]), 1.5, "%s : %r" % (name, s))

    def test_vacuum_loops_start_on_a_zero_crossing(self):
        # le premier lancement d'une boucle étouffée, depuis le silence, ne doit pas faire de marche audible
        for name in self.loop_names():
            if name.endswith("_vacuum"):
                x = self.get(name)
                self.assertLessEqual(abs(x[0]), 0.05 * ts.rms(x), name)

    def test_loop_loudness(self):
        for loop in [x for x in ts.LOOPS if x in self.names]:
            normal = ts.loudness_lufs(self.get(loop), circular=True)
            vacuum = ts.loudness_lufs(self.get(loop + "_vacuum"), circular=True)
            self.assertAlmostEqual(ts.TARGET_LUFS, normal, delta=0.5, msg=loop)
            self.assertAlmostEqual(ts.VACUUM_DROP_LU, normal - vacuum, delta=0.5, msg=loop)

    def test_vacuum_variants_are_aligned_and_muffled(self):
        for base in self.base_names():
            normal, vacuum = self.get(base), self.get(base + "_vacuum")
            self.assertEqual(len(normal), len(vacuum), base)
            # même contenu filtré : très corrélé, sans décalage, à la version normale passée au filtre « vide » (les sons
            # ponctuels dans leur contexte de jeu : la boucle qui précède un arrêt, celle qui suit l'allumage)
            if base in ts.LOOPS:
                ref = ts.fft_filter(normal, ts.vacuum_mag(ts.freqs(len(normal))))
            else:
                loop = self.get(ts.family_of(base) + "_loop")
                context = {"after": loop} if base == "hydrogen_start" else {"before": loop}
                ref = ts.filter_in_context(normal, ts.vacuum_mag, **context)
            self.assertGreater(np.dot(vacuum, ref) / np.sqrt(np.dot(vacuum, vacuum) * np.dot(ref, ref)), 0.98, base)
            # aligné à l'échantillon : le résidu (au meilleur gain) est minimal sans décalage, parmi −3 … +3
            residual = {}
            for k in range(-3, 4):
                a = np.roll(ref, k)
                g = np.dot(vacuum, a) / np.dot(a, a)
                residual[k] = float(np.sum((vacuum - g * a) ** 2))
            self.assertEqual(0, min(residual, key=residual.get), "%s : %r" % (base, residual))
            # étouffé : presque plus rien au-dessus de 2 kHz, et bien moins que dans la version normale
            f = ts.freqs(len(vacuum))

            def high_share_db(x):
                spec = np.abs(np.fft.rfft(x)) ** 2
                return 10 * np.log10(spec[f > 2000].sum() / spec.sum())
            self.assertLess(high_share_db(vacuum), -30.0, base)
            self.assertLess(high_share_db(vacuum), high_share_db(normal) - 20.0, base)

    def test_oneshots_start_softly_and_end_in_silence(self):
        for base in [b for b in ("ion_stop", "hydrogen_stop") if b in self.names]:
            for name in (base, base + "_vacuum"):
                x = self.get(name)
                self.assertLess(abs(x[0]), 0.01, name)
                self.assertLess(float(np.max(np.abs(x[-480:]))), 1e-3, name)  # 10 dernières ms silencieuses

    def test_no_repetitive_motif(self):
        for name in [x for x in ts.LOOPS if x in self.names]:
            for band, (value, lag) in ts.repetition_scores(self.get(name)).items():
                self.assertLess(value, 0.5, "%s, bande %s : %.2f à %.2f s" % (name, band, value, lag))

    def test_ogg_pages_have_valid_crc(self):
        import struct
        for name in self.names:
            with open(self.path_of(name), "rb") as fh:
                data = fh.read()
            pages = ts.ogg_pages(data)
            self.assertTrue(pages[-1][3] & 0x04, name)                        # page de fin de flux
            for start, size, _granule, _flags in pages:
                page = bytearray(data[start:start + size])
                stored = struct.unpack_from("<I", page, 22)[0]
                page[22:26] = b"\0\0\0\0"
                self.assertEqual(stored, ts.ogg_crc(page), name)
            self.assertEqual(ts.expected_samples(name), pages[-1][2], name)


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class SoundFilesTest(DecodedChecks, unittest.TestCase):
    """Les 12 sons livrés dans les ressources du mod."""
    names = ts.FILES
    folder = ts.DEFAULT_OUT

    @classmethod
    def setUpClass(cls):
        cls.audio = {n: ts.decode(os.path.join(cls.folder, n + ".ogg")) for n in ts.FILES
                     if os.path.isfile(os.path.join(cls.folder, n + ".ogg"))}

    def test_hydrogen_start_flows_into_loop(self):
        for suffix in ("", "_vacuum"):
            start, loop = self.get("hydrogen_start" + suffix), self.get("hydrogen_loop" + suffix)
            jump = abs(start[-1] - loop[0])
            self.assertLessEqual(jump, np.percentile(np.abs(np.diff(loop)), 99), suffix)
            self.assertLess(abs(start[0]), 1e-3, suffix)                      # commence dans le silence

    def test_ion_files_are_the_chosen_variant(self):
        # les sons ioniques livrés sont, à l'octet, ceux que donne la variante ION_VARIANT (chaque famille est rendue
        # indépendamment : un rendu de l'ionique seule donne les mêmes octets)
        folder, _decoded = rendered(ts.ION_VARIANT)
        for name in ION_FILES:
            self.assertEqual(sha256_of(os.path.join(folder, name + ".ogg")), sha256_of(self.path_of(name)), name)


class IonVariantChecks(DecodedChecks):
    names = ION_FILES

    @classmethod
    def setUpClass(cls):
        cls.folder, cls.audio = rendered(cls.ion_variant)

    def test_dark_rumble_spectrum(self):
        # grondement sombre : l'octave de 125 Hz (88–177 Hz) en tête, chute de 10 à 20 dB vers 1 kHz, ≥ 25 dB à 2 kHz,
        # presque rien au-dessus de 3 kHz
        loop = self.get("ion_loop")
        bands = ts.octave_bands_db(loop)
        self.assertGreater(bands[125.0], -1.0, bands)
        self.assertTrue(-20.0 <= bands[1000.0] <= -10.0, bands)
        self.assertLess(bands[2000.0], -25.0, bands)
        self.assertLess(band_db(loop, 3000, 24000), -50.0, band_db(loop, 3000, 24000))
        self.assertGreater(band_db(loop, 40, 600), -0.5)                   # ≥ 89 % de l'énergie entre 40 et 600 Hz

    def test_no_sustained_tone_above_1khz(self):
        # pas de « bip » : aucune raie fine et tenue au-dessus de 1 kHz, ni dans la boucle (spectre moyen sur le tour),
        # ni dans l'arrêt (par tranches de 0,4 s, pour une raie qui glisserait), normal comme dans le vide
        for suffix in ("", "_vacuum"):
            self.assertEqual([], ts.tonal_peaks(self.get("ion_loop" + suffix)), suffix)
            self.assertEqual([], ts.tonal_peaks_over_time(self.get("ion_stop" + suffix)), suffix)


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class IonVariantC1Test(IonVariantChecks, unittest.TestCase):
    """C1 : grondement haché et ronronnement (la variante livrée)."""
    ion_variant = "C1"


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class IonVariantC2Test(IonVariantChecks, unittest.TestCase):
    """C2 : le grondement haché seul."""
    ion_variant = "C2"


@unittest.skipUnless(HAVE_FFMPEG, "ffmpeg/ffprobe introuvables")
class IonVariantsCompareTest(unittest.TestCase):
    def test_tone_detector_finds_a_faint_beep(self):
        # le contrôle des raies voit bien un « bip » : une raie de 6 kHz à −55 dB sous la boucle C1
        loop = rendered("C1")[1]["ion_loop"]
        n = len(loop)
        beep = ts.rms(loop) * db_to_ratio(-55.0) * np.sqrt(2) * np.sin(
            2 * np.pi * ts.loop_freq(6000.0, n) * np.arange(n) / ts.SR)
        found = ts.tonal_peaks(loop + beep)
        self.assertEqual(1, len(found), found)
        self.assertAlmostEqual(6000.0, found[0][0], delta=3.0)

    def test_ion_is_distinct_from_rocket_and_jet(self):
        # l'ionique est un grondement sombre (rien au-dessus de 3 kHz, presque tout sous 600 Hz) ; la fusée a son souffle
        # large bande et son crépitement, le réacteur son sifflement : spectres sans rapport
        for variant in ts.ION_VARIANTS:
            loop = rendered(variant)[1]["ion_loop"]
            self.assertLess(band_db(loop, 3000, 24000), -26.0, variant)
            self.assertLess(ts.octave_bands_db(loop)[1000.0], -10.0, variant)
        for name in ("hydrogen_loop", "atmospheric_loop"):
            x = ts.decode(os.path.join(ts.DEFAULT_OUT, name + ".ogg"))
            self.assertGreater(band_db(x, 3000, 24000), -22.0, name)
            self.assertGreater(ts.octave_bands_db(x)[1000.0], -10.0, name)


class IonCharacterTest(unittest.TestCase):
    """Le hachage, mesuré sur la boucle synthétisée (avant encodage, alignée sur la phase du hachage)."""

    @classmethod
    def setUpClass(cls):
        cls.material = {v: ts.synthesize(v, ("ion",))["ion"] for v in ts.ION_VARIANTS}

    def test_chop_depth_and_cadence(self):
        depth = {}
        for variant, m in self.material.items():
            chop = m["eng"]["chop"]
            measured = ts.ion_chop_measures(m["loop"], chop)
            depth[variant] = float(np.median(measured["depth_db"]))
            # cadence errante : des épisodes lents (à-coups, < 6 Hz) et rapides (granuleux, > 20 Hz), chacun sur au
            # moins un cinquième du tour, dans les plages voulues
            cad = measured["cadence_hz"]
            self.assertGreater(np.mean(cad < 6.0), 0.2, (variant, cad))
            self.assertGreater(np.mean(cad > 20.0), 0.2, (variant, cad))
            self.assertTrue(1.5 <= cad.min() and cad.max() <= 55.0, (variant, cad))
            fast, rate = chop["fast"], chop["rate"]
            self.assertTrue(np.all((rate[fast > 0.99] >= 0.98 * ts.ION_FAST_HZ[0])
                                   & (rate[fast > 0.99] <= 1.02 * ts.ION_FAST_HZ[1])), variant)
            self.assertTrue(np.all((rate[fast < 0.01] >= 0.98 * ts.ION_SLOW_HZ[0])
                                   & (rate[fast < 0.01] <= 1.02 * ts.ION_SLOW_HZ[1])), variant)
            # irrégulier : la profondeur varie d'un cycle à l'autre
            self.assertGreater(np.std(measured["depth_db"]), 1.0, variant)
            # sans clic : pas d'angle dans le gain (au plus 3,5 dB par ms, soit des fronts d'au moins ~3 ms)
            self.assertLess(np.max(np.abs(np.diff(chop["gain_db"]))) * ts.SR / 1000.0, 3.5, variant)
            # le limiteur n'a presque rien à faire
            self.assertLess(m["info"]["limiter_max_gr_db"], 1.0, variant)
        # ~ 9 à 10 dB de crête à creux
        for variant, value in depth.items():
            self.assertTrue(8.5 <= value <= 11.0, depth)

    def test_stop_slows_down_and_dies_out(self):
        m = self.material[ts.ION_VARIANT]
        stop = ts.ion_stop(m["loop"], 0)
        hold = round(ts.ION_STOP_HOLD * ts.SR)
        self.assertTrue(np.array_equal(stop[:hold], m["loop"][:hold]))       # commence exactement comme la boucle
        end = round(ts.ION_STOP_END * ts.SR)
        self.assertLess(float(np.max(np.abs(stop[end:]))), 1e-12)          # silence ensuite
        self.assertTrue(2.5 <= ts.ION_STOP_END <= 3.5)
        # ralentit : la cadence du hachage et le centre de gravité du spectre baissent nettement
        f = ts.freqs(round(0.5 * ts.SR))
        early, late = stop[hold:hold + len(f) * 2 - 2], stop[round(1.6 * ts.SR):round(1.6 * ts.SR) + len(f) * 2 - 2]

        def centroid(x):
            spec = np.abs(np.fft.rfft(x)) ** 2
            return float((f * spec).sum() / spec.sum())
        self.assertLess(centroid(late), 0.75 * centroid(early))
        # et s'éteint : jamais plus fort qu'au début, au moins 15 dB plus bas dans la dernière demi-seconde sonore
        levels = [ts.rms(stop[round(a * ts.SR):round((a + 0.5) * ts.SR)]) for a in (0.0, 0.5, 1.0, 1.5, 2.0, 2.5)]
        self.assertTrue(levels[-1] < db_to_ratio(-15.0) * levels[0], levels)
        self.assertTrue(max(levels[1:]) < levels[0], levels)


class DspTest(unittest.TestCase):
    def test_loudness_of_reference_sine(self):
        # BS.1770 : un sinus de 997 Hz à 0 dBFS crête sur un canal vaut −3,01 LUFS
        t = np.arange(10 * ts.SR) / ts.SR
        x = 0.1 * np.sin(2 * np.pi * 997.0 * t)
        self.assertAlmostEqual(-23.01, ts.loudness_lufs(x), delta=0.05)
        self.assertAlmostEqual(-23.01, ts.loudness_lufs(x, circular=True), delta=0.05)

    def test_circular_loudness_matches_repeated_loop(self):
        rng = np.random.default_rng(1)
        n = 3 * ts.SR
        x = ts.shaped_noise(n, rng, ts.lowpass(ts.freqs(n), 500, 2)) * 0.1
        self.assertAlmostEqual(ts.loudness_lufs(np.tile(x, 8)), ts.loudness_lufs(x, circular=True), delta=0.05)

    def test_limiter_never_exceeds_ceiling_and_leaves_quiet_parts(self):
        rng = np.random.default_rng(2)
        x = 0.05 * rng.standard_normal(ts.SR)
        x[rng.integers(0, ts.SR, 40)] = rng.uniform(-3, 3, 40)
        x[:4800] = 0.05 * rng.standard_normal(4800)                         # 100 ms sans pointe
        for circular in (False, True):
            g = ts.limiter_gain(x, -1.8, circular=circular)
            self.assertLessEqual(float(np.max(np.abs(x * g))), float(ts.db_to_gain(-1.8)) + 1e-12)
            self.assertTrue(np.all(g <= 1.0))
        g = ts.limiter_gain(x[:4000], -1.8)
        self.assertTrue(np.allclose(g, 1.0))

    def test_periodic_layers_close_on_themselves(self):
        rng = np.random.default_rng(3)
        n = 2 * ts.SR
        f = ts.freqs(n)
        for x in (ts.shaped_noise(n, rng, ts.lowpass(f, 300, 2)), ts.lfo(n, rng, 0.5, 3.0),
                  np.sin(2 * np.pi * ts.loop_freq(2731.3, n) * np.arange(n) / ts.SR)):
            s = ts.seam_stats(x)
            self.assertLessEqual(s["jump"], s["diff_p99"])
        # un vibrato intégré reste périodique : primitive de moyenne nulle, même valeur aux deux bouts
        d = ts.integrate_periodic(ts.lfo(n, rng, 0.5, 2.0))
        self.assertLess(abs(d[0] - d[-1]), 1e-4)

    def test_ion_layers_close_on_themselves(self):
        # toute modulation de l'ionique fait un nombre entier de cycles par tour : la phase du hachage revient à un
        # multiple de 2π, chaque couche se raccorde, et la crête adoucie garde le spectre d'amplitude exact
        n = round(ts.LOOP_SECONDS["ion"] * ts.SR)
        for variant in ts.ION_VARIANTS:
            eng, stems, _gains = ts.ion_build(n, variant)
            chop = eng["chop"]
            closing = chop["phase"][-1] + 2 * np.pi * chop["rate"][-1] / ts.SR - chop["phase"][0]
            self.assertAlmostEqual(float(chop["cycles"]), closing / (2 * np.pi), delta=1e-6, msg=variant)
            jump = abs(chop["gain_db"][0] - chop["gain_db"][-1])
            self.assertLessEqual(jump, np.percentile(np.abs(np.diff(chop["gain_db"])), 99.9), variant)
            for name, x in stems.items():
                s = ts.seam_stats(x)
                self.assertLessEqual(s["jump"], s["diff_p99"], "%s.%s : %r" % (variant, name, s))
        rate, phase, cycles = ts.integer_cycles(np.full(n, 106.37))
        self.assertAlmostEqual(cycles, float(np.sum(rate)) / ts.SR, delta=1e-6)
        rng = np.random.default_rng(5)
        x = ts.shaped_noise(n, rng, ts.lowpass(ts.freqs(n), 200, 2))
        y = ts.tame_crest(x)
        self.assertTrue(np.allclose(np.abs(np.fft.rfft(y)), np.abs(np.fft.rfft(x)) / ts.rms(x) * 1.0, rtol=1e-6,
                                    atol=1e-6 * np.abs(np.fft.rfft(x)).max()))
        self.assertLess(np.max(np.abs(y)), 0.8 * np.max(np.abs(x / ts.rms(x))))

    def test_c2_is_c1_without_the_purr(self):
        # mêmes graines : même hachage, mêmes bruits ; C2 n'a simplement pas de ronronnement
        n = 3 * ts.SR
        eng1, stems1, gains1 = ts.ion_build(n, "C1")
        eng2, stems2, gains2 = ts.ion_build(n, "C2")
        self.assertEqual({"rumble", "mid", "purr"}, set(stems1))
        self.assertEqual({"rumble", "mid"}, set(stems2))
        self.assertTrue(np.array_equal(eng1["chop"]["gain_db"], eng2["chop"]["gain_db"]))
        for name in ("rumble", "mid"):
            self.assertTrue(np.array_equal(stems1[name], stems2[name]), name)
            self.assertEqual(gains1[name], gains2[name], name)

    def test_seam_metric_detects_a_broken_loop(self):
        t = np.arange(ts.SR) / ts.SR
        good = np.sin(2 * np.pi * 100.0 * t + 1.2)                          # 100 cycles entiers, raccord à mi-pente
        bad = np.sin(2 * np.pi * 100.37 * t + 1.2)                          # coupé en plein cycle
        self.assertLess(ts.seam_stats(good)["jump_percentile"], 99.0)
        self.assertGreater(ts.seam_stats(bad)["jump_percentile"], 99.0)
        self.assertGreater(ts.seam_stats(bad)["jump"], 10 * ts.seam_stats(bad)["diff_max"])
        self.assertLess(abs(ts.seam_stats(good)["seam_rms_delta_db"]), 0.2)

    def test_synthesis_is_deterministic(self):
        n = 3 * ts.SR                                                       # assez long pour les modulations lentes
        builds = [lambda: ts.hydrogen_stems(n)[0], lambda: ts.atmospheric_stems(n)[0]]
        builds += [lambda v=v: ts.ion_build(n, v)[1] for v in ts.ION_VARIANTS]
        for build in builds:
            a, b = build(), build()
            self.assertEqual(set(a), set(b))
            for k in a:
                self.assertTrue(np.array_equal(a[k], b[k]), k)

    def test_vacuum_filter_is_muffled_with_bass_lift(self):
        f = np.array([50.0, 420.0, 2000.0, 6000.0])
        mag = ts.gain_to_db(ts.vacuum_mag(f))
        self.assertGreater(mag[0], 1.0)                                     # grave renforcé
        self.assertAlmostEqual(-3.0, mag[1], delta=1.0)                     # coupure ~420 Hz
        self.assertLess(mag[2], -25.0)
        self.assertLess(mag[3], -45.0)

    def test_command_line_takes_no_audio_source(self):
        # synthèse pure : aucune source audio extérieure n'est acceptée (argparse refuse avant tout calcul)
        with self.assertRaises(SystemExit):
            ts.main(["--ion-source", "quelconque.wav", "--quiet"])

    def test_ion_variant_choice(self):
        self.assertEqual(("C1", "C2"), ts.ION_VARIANTS)
        self.assertEqual("C1", ts.ION_VARIANT)
        self.assertEqual(set(ts.ION_VARIANTS), set(ts.ION_STYLES))
        for old in ("v1", "A", "B", "B-", "B--", "C", "D"):                 # variantes rejetées : plus acceptées
            with self.assertRaises(SystemExit):
                ts.main(["--ion-variant", old, "--quiet"])
            with self.assertRaises(ValueError):
                ts.synthesize(old, ("ion",))


if __name__ == "__main__":
    unittest.main()
