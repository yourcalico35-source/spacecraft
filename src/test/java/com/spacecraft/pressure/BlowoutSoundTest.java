package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.registry.SESound;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Volume du son d'une pièce percée (docs/BLOCK_SOUNDS_DESIGN.md §7.2) : plusieurs brèches restent sous une explosion au même endroit. Le
 * niveau est mesuré ici, sur les fichiers du jeu, avec les hauteurs, le nombre et les volumes du code : en changer un le refait.
 */
class BlowoutSoundTest {
	private static final int RATE = 48_000;
	/** Fenêtre de la sonie momentanée (ITU-R BS.1770). */
	private static final int WINDOW = RATE * 400 / 1000;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void breachesStayUnderAnExplosion() throws IOException {
		assertEquals(SESound.BLOWOUT.volume(), Blowout.soundVolume(1.0F, 1), 1.0e-6, "une brèche, pièce pleine");
		assertTrue(Blowout.BREACH_PITCHES.length >= Blowout.MAX_EMITTING_BREACHES, "une hauteur par brèche");
		double explosion = explosion();
		float[] same = new float[Blowout.MAX_EMITTING_BREACHES];
		Arrays.fill(same, 1.0F);
		for (int breaches = 1; breaches <= Blowout.MAX_EMITTING_BREACHES; breaches++) {
			double installed = worst(Blowout.BREACH_PITCHES, breaches, Blowout.soundVolume(1.0F, breaches));
			System.out.printf(Locale.ROOT, "[brèches] %d : %.1f LUFS installé, %.1f au volume 1 à la même hauteur, explosion %.1f%n", breaches, installed,
				worst(same, breaches, 1.0F), explosion);
			assertTrue(installed < explosion, breaches + " brèches : " + installed + " LUFS pour une explosion à " + explosion);
		}
		// Le contrôle a des dents : à la même hauteur, quatre tirages du même fichier s'ajoutent exactement et dépassent l'explosion.
		int most = Blowout.MAX_EMITTING_BREACHES;
		assertTrue(worst(same, most, Blowout.soundVolume(1.0F, most)) > explosion, "hauteurs égales : la mesure ne voit rien");
	}

	@Test
	void theVolumeFollowsTheStrengthOfTheRoom() {
		assertTrue(Blowout.soundVolume(0.1F, 1) < Blowout.soundVolume(1.0F, 1), "pièce à peine pressurisée, moins fort");
		assertTrue(Blowout.soundVolume(0.0F, 4) > 0.0F, "toujours audible");
	}

	/** Sonie momentanée de l'explosion la moins forte, à la source et à sa hauteur centrale. */
	private static double explosion() throws IOException {
		double quietest = Double.POSITIVE_INFINITY;
		for (String file : SESound.EXPLOSION.files()) {
			double[] heard = weighted(resample(decode(file), SESound.EXPLOSION.pitch() * SESound.EXPLOSION.jsonPitch()));
			quietest = Math.min(quietest, momentary(scale(heard, gain(SESound.EXPLOSION, SESound.EXPLOSION.volume()))));
		}
		return quietest;
	}

	/** Sonie momentanée de {@code breaches} brèches au même tick, au pire des tirages de fichier. */
	private static double worst(float[] pitches, int breaches, float volume) throws IOException {
		int variants = SESound.BLOWOUT.files().size();
		double[][][] tracks = new double[breaches][variants][];
		for (int i = 0; i < breaches; i++) {
			for (int file = 0; file < variants; file++) {
				tracks[i][file] = scale(weighted(resample(decode(SESound.BLOWOUT.files().get(file)), pitches[i] * SESound.BLOWOUT.jsonPitch())),
					gain(SESound.BLOWOUT, volume));
			}
		}
		double worst = Double.NEGATIVE_INFINITY;
		for (int draw = 0; draw < Math.pow(variants, breaches); draw++) {
			double[] sum = new double[0];
			for (int i = 0, left = draw; i < breaches; i++, left /= variants) {
				double[] track = tracks[i][left % variants];
				sum = Arrays.copyOf(sum, Math.max(sum.length, track.length));
				for (int n = 0; n < track.length; n++) {
					sum[n] += track[n];
				}
			}
			worst = Math.max(worst, momentary(sum));
		}
		return worst;
	}

	/** Volume entendu à la source, comme Minecraft le calcule. */
	private static double gain(SESound sound, float volume) {
		return Mth.clamp(volume * sound.jsonVolume(), 0.0F, 1.0F);
	}

	private static double[] decode(String file) throws IOException {
		try (InputStream input = SESound.class.getResourceAsStream("/assets/spacecraft/sounds/" + file + ".ogg")) {
			if (input == null) {
				throw new IOException("fichier absent : " + file);
			}
			FloatArrayList samples = new FloatArrayList();
			try (JOrbisAudioStream stream = new JOrbisAudioStream(input)) {
				assertEquals(RATE, (int) stream.getFormat().getSampleRate(), file);
				while (stream.readChunk(samples::add)) {
				}
			}
			double[] values = new double[samples.size()];
			Arrays.setAll(values, samples::getFloat);
			return values;
		}
	}

	/** Lecture à la hauteur {@code pitch} : plus vite, donc plus aigu et plus court. */
	private static double[] resample(double[] samples, double pitch) {
		double[] out = new double[(int) (samples.length / pitch)];
		for (int i = 0; i < out.length; i++) {
			double at = i * pitch;
			int before = (int) at;
			double next = before + 1 < samples.length ? samples[before + 1] : 0.0;
			out[i] = samples[before] + (at - before) * (next - samples[before]);
		}
		return out;
	}

	private static double[] scale(double[] samples, double gain) {
		return Arrays.stream(samples).map(sample -> sample * gain).toArray();
	}

	/** Pondération K de la norme ITU-R BS.1770 à 48 kHz : bosse des aigus, puis coupe des graves. */
	private static double[] weighted(double[] samples) {
		double[] shelf = biquad(samples, 1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, 0.73248077421585);
		return biquad(shelf, 1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621);
	}

	private static double[] biquad(double[] in, double b0, double b1, double b2, double a1, double a2) {
		double[] out = new double[in.length];
		double x1 = 0.0;
		double x2 = 0.0;
		double y1 = 0.0;
		double y2 = 0.0;
		for (int i = 0; i < in.length; i++) {
			double y = b0 * in[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
			x2 = x1;
			x1 = in[i];
			y2 = y1;
			y1 = y;
			out[i] = y;
		}
		return out;
	}

	/** Plus forte sonie sur 400 ms (LUFS) d'un signal déjà pondéré. */
	private static double momentary(double[] weighted) {
		double sum = 0.0;
		double most = 0.0;
		for (int i = 0; i < weighted.length; i++) {
			sum += weighted[i] * weighted[i];
			if (i >= WINDOW) {
				sum -= weighted[i - WINDOW] * weighted[i - WINDOW];
			}
			most = Math.max(most, sum);
		}
		return -0.691 + 10.0 * Math.log10(most / WINDOW);
	}
}
