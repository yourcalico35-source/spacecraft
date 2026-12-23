package com.spacecraft.space.sky;

import java.util.SplittableRandom;

/**
 * Catalogue procédural des étoiles de l'espace (P6C_DESIGN, « Voie lactée »), dessinées en géométrie (nettes à toute
 * résolution) devant le fond nébuleux. Graine fixe : même ciel pour tout le monde.
 *
 * <ul>
 *   <li><b>Magnitudes</b> de {@value #BRIGHTEST} à {@value #FAINTEST}, loi de comptage {@code N(< m) ∝ 10^(0,4·m)} : beaucoup
 *       de faibles, peu de brillantes (sur 11 000 : ≈ 50 plus brillantes que 1, ≈ 280 que 3, de l'ordre du ciel réel à l'œil nu).</li>
 *   <li><b>Directions</b> : tirage uniforme sur la sphère avec rejet, acceptation {@code (1 + c(m)·D)/(1 + c(m)·D_max)} où D
 *       est la densité d'étoiles du modèle ({@link GalaxyModel#starDensity} : bande, nuages, transmission de la poussière) et
 *       {@code c(m)} croît avec la magnitude : les brillantes (proches) sont presque isotropes, les faibles se serrent dans la
 *       bande et manquent dans les bandes sombres.</li>
 *   <li><b>Couleurs</b> selon la température (bleu-blanc → blanc → jaune → orange-rouge), loi de Planck approchée, un peu
 *       désaturée ; proportions des types spectraux d'un ciel vu à l'œil nu.</li>
 *   <li><b>Apparence</b> : demi-taille angulaire fixe ({@link #halfSize}), intensité ({@link #intensity}) croissante avec
 *       l'éclat puis saturée, cœur qui grossit au-delà ; halo léger ({@link #haloIntensity}) pour les plus brillantes.</li>
 * </ul>
 */
public final class GalaxyStars {
	public static final int DEFAULT_COUNT = 11000;
	public static final long SEED = GalaxyModel.SEED ^ 0x57A2_5L;
	public static final double BRIGHTEST = -1.5;
	public static final double FAINTEST = 7.0;
	/** Pente de la loi de comptage : {@code log10 N(< m)} croît de 0,4 par magnitude. */
	public static final double SLOPE = 0.4;
	/** Demi-taille angulaire d'une étoile faible (radians) : 0,12°, ≈ 1,9 pixel en 1080p à 70° de champ. */
	public static final double BASE_HALF_SIZE = Math.toRadians(0.12);
	/** Magnitude sous laquelle une étoile a un halo. */
	public static final double HALO_MAGNITUDE = 1.5;

	private final float[] x;
	private final float[] y;
	private final float[] z;
	private final float[] magnitude;
	private final int[] rgb;

	private GalaxyStars(int count) {
		this.x = new float[count];
		this.y = new float[count];
		this.z = new float[count];
		this.magnitude = new float[count];
		this.rgb = new int[count];
	}

	/** Catalogue de {@code count} étoiles (graine fixe), le modèle donnant la densité de la bande. */
	public static GalaxyStars generate(GalaxyModel model, int count) {
		return generate(model, count, SEED);
	}

	public static GalaxyStars generate(GalaxyModel model, int count, long seed) {
		GalaxyStars stars = new GalaxyStars(count);
		SplittableRandom random = new SplittableRandom(seed);
		GalaxyModel.Sample sample = new GalaxyModel.Sample();
		double span = Math.pow(10.0, SLOPE * (FAINTEST - BRIGHTEST));
		for (int s = 0; s < count; s++) {
			// Magnitude : inverse de la loi de comptage tronquée.
			double m = BRIGHTEST + Math.log10(1.0 + random.nextDouble() * (span - 1.0)) / SLOPE;
			double c = 0.3 + 30.0 * GalaxyModel.smooth(1.0, 7.0, m);
			double floor = 1.0 / (1.0 + c * GalaxyModel.STAR_DENSITY_MAX);
			double dx;
			double dy;
			double dz;
			while (true) {
				// Direction uniforme (méthode de Marsaglia : point uniforme du disque relevé sur la sphère).
				double u;
				double v;
				double q;
				do {
					u = random.nextDouble() * 2.0 - 1.0;
					v = random.nextDouble() * 2.0 - 1.0;
					q = u * u + v * v;
				} while (q >= 1.0 || q < 1.0e-12);
				double root = Math.sqrt(1.0 - q);
				dx = 2.0 * u * root;
				dy = 2.0 * v * root;
				dz = 1.0 - 2.0 * q;
				double test = random.nextDouble();
				if (test < floor) {
					break;
				}
				double density = model.starDensity(dx, dy, dz, sample);
				if (test < (1.0 + c * density) * floor) {
					break;
				}
			}
			stars.x[s] = (float) dx;
			stars.y[s] = (float) dy;
			stars.z[s] = (float) dz;
			stars.magnitude[s] = (float) m;
			stars.rgb[s] = color(temperature(random), m);
		}
		return stars;
	}

	/** Température (K) d'une étoile vue à l'œil nu : types O-B, A, F, G, K, M dans les proportions approchées du ciel visible. */
	private static double temperature(SplittableRandom random) {
		double pick = random.nextDouble();
		double t = random.nextDouble();
		if (pick < 0.10) {
			return 10_000.0 * Math.pow(2.8, t);
		}
		if (pick < 0.30) {
			return 7_500.0 + 2_500.0 * t;
		}
		if (pick < 0.52) {
			return 6_000.0 + 1_500.0 * t;
		}
		if (pick < 0.70) {
			return 5_200.0 + 800.0 * t;
		}
		if (pick < 0.90) {
			return 3_900.0 + 1_300.0 * t;
		}
		return 2_700.0 + 1_200.0 * t;
	}

	/**
	 * Couleur RVB d'une température (approximation du corps noir de Tanner Helland), ramenée à un maximum de 1 puis
	 * désaturée vers le blanc (les étoiles faibles paraissent moins colorées).
	 */
	static int color(double kelvin, double magnitude) {
		double t = kelvin / 100.0;
		double r = t <= 66.0 ? 255.0 : 329.698727446 * Math.pow(t - 60.0, -0.1332047592);
		double g = t <= 66.0 ? 99.4708025861 * Math.log(t) - 161.1195681661 : 288.1221695283 * Math.pow(t - 60.0, -0.0755148492);
		double b = t >= 66.0 ? 255.0 : t <= 19.0 ? 0.0 : 138.5177312231 * Math.log(t - 10.0) - 305.0447927307;
		r = Math.clamp(r, 0.0, 255.0);
		g = Math.clamp(g, 0.0, 255.0);
		b = Math.clamp(b, 0.0, 255.0);
		double max = Math.max(r, Math.max(g, b));
		double saturation = 0.85 - 0.25 * GalaxyModel.smooth(2.0, 7.0, magnitude);
		int ri = (int) Math.round(255.0 * (1.0 - saturation * (1.0 - r / max)));
		int gi = (int) Math.round(255.0 * (1.0 - saturation * (1.0 - g / max)));
		int bi = (int) Math.round(255.0 * (1.0 - saturation * (1.0 - b / max)));
		return ri << 16 | gi << 8 | bi;
	}

	/** Flux relatif à l'étoile la plus faible. */
	public static double flux(double magnitude) {
		return Math.pow(10.0, -0.4 * (magnitude - FAINTEST));
	}

	/** Intensité du cœur (alpha du mélange additif, dans [0 ; 1]) : croît avec le flux, saturée vers la magnitude 3,3. */
	public static double intensity(double magnitude) {
		return Math.min(1.0, 0.24 * Math.pow(flux(magnitude), 0.42));
	}

	/** Demi-taille angulaire du quad du cœur (radians) : fixe pour les faibles, croissante au-delà de la saturation. */
	public static double halfSize(double magnitude) {
		return BASE_HALF_SIZE * Math.max(1.0, Math.pow(flux(magnitude) / 30.0, 0.22));
	}

	/** Intensité du halo (0 : pas de halo) : seulement sous la magnitude {@value #HALO_MAGNITUDE}. */
	public static double haloIntensity(double magnitude) {
		return magnitude >= HALO_MAGNITUDE ? 0.0 : 0.35 * GalaxyModel.smooth(HALO_MAGNITUDE, BRIGHTEST, magnitude) + 0.05;
	}

	/** Demi-taille angulaire du quad du halo (radians). */
	public static double haloHalfSize(double magnitude) {
		return 5.0 * halfSize(magnitude);
	}

	/**
	 * Profil du sprite du cœur (alpha dans [0 ; 1]) à la distance {@code r} du centre, en demi-tailles du quad : gaussienne
	 * d'écart type 0,3 (≈ 0,6 pixel en 1080p pour une étoile faible : pas de scintillement en tournant), nulle au bord.
	 */
	public static double coreProfile(double r) {
		if (r >= 1.0) {
			return 0.0;
		}
		return Math.exp(-r * r / (2.0 * 0.30 * 0.30)) * (1.0 - GalaxyModel.smooth(0.75, 1.0, r));
	}

	/** Profil du sprite du halo : lueur douce, décroissance exponentielle, nulle au bord. */
	public static double haloProfile(double r) {
		if (r >= 1.0) {
			return 0.0;
		}
		return Math.exp(-r / 0.16) * (1.0 - r) * (1.0 - r);
	}

	public int count() {
		return magnitude.length;
	}

	public float x(int i) {
		return x[i];
	}

	public float y(int i) {
		return y[i];
	}

	public float z(int i) {
		return z[i];
	}

	public float magnitude(int i) {
		return magnitude[i];
	}

	/** Couleur RVB {@code 0xRRGGBB}. */
	public int rgb(int i) {
		return rgb[i];
	}

	/** Étoiles avec un halo. */
	public int haloCount() {
		int n = 0;
		for (float m : magnitude) {
			if (haloIntensity(m) > 0.0) {
				n++;
			}
		}
		return n;
	}
}
