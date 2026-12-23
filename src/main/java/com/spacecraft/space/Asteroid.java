package com.spacecraft.space;

import com.spacecraft.space.AsteroidMaterial.Ore;
import com.spacecraft.space.AsteroidMaterial.Rock;

/**
 * Un astéroïde, décrit comme une fonction de distance : ellipsoïde tourné, relief par bruit, cratères
 * sphériques, poches de roche secondaire, gisements de minerai et grains épars.
 * <p>Les calculs se font dans le repère local « normalisé » (rotation puis division par les demi-axes
 * relatifs), où l'astéroïde lisse est une sphère de rayon {@link #radius()}. Les gisements et les cratères
 * y sont donc étirés avec l'astéroïde, comme des veines qui suivent sa forme. Immuable : un même objet
 * peut être lu depuis plusieurs threads.
 */
public final class Asteroid {
	private static final double DETAIL_FREQUENCY = 1.0 / 5.0;
	private static final double PATCH_FREQUENCY = 1.0 / 7.0;
	/** Au-dessus de ce bruit, la roche secondaire remplace la roche principale (≈ 20 % du volume). */
	private static final double PATCH_THRESHOLD = 0.3;
	/** Sous ce rapport distance/rayon, on est dans le noyau. */
	private static final double CORE_RATIO = 0.55;
	/** Part de minerai dans un gisement, puis dans sa frange (rayon × 1,26) pour un bord irrégulier. */
	private static final double DEPOSIT_FILL = 0.8;
	private static final double DEPOSIT_EDGE_FILL = 0.3;
	private static final double DEPOSIT_EDGE_SCALE_SQ = 1.6;
	/** Grains de minerai épars dans toute la roche. */
	private static final double SCATTER_CHANCE = 0.008;
	private static final long DETAIL_SALT = 0x5DEECE66DL;
	private static final long PATCH_SALT = 0x2545F4914F6CDD1DL;
	private static final long ORE_SALT = 0x632BE59BD9B4E019L;

	private final double centerX;
	private final double centerY;
	private final double centerZ;
	private final double radius;
	private final double invAxisX;
	private final double invAxisY;
	private final double invAxisZ;
	/** Rotation monde → local, par lignes. */
	private final double m00, m01, m02, m10, m11, m12, m20, m21, m22;
	private final double roughness;
	private final double lumpFrequency;
	private final long noiseSeed;
	private final AsteroidKind kind;
	/** Gisements : x, y, z, rayon² (repère local normalisé), et leur minerai. */
	private final double[] deposits;
	private final Ore[] depositOres;
	/** Cratères : x, y, z, rayon² (repère local normalisé). */
	private final double[] craters;
	/** Distance au centre sous laquelle aucun cratère ne creuse. */
	private final double craterFloor;
	private final int minX, minY, minZ, maxX, maxY, maxZ;

	/**
	 * @param axisX demi-axes relatifs (1 = sphère) ; l'étendue réelle sur l'axe local x vaut {@code radius · axisX}
	 * @param yaw rotation (radians) appliquée dans l'ordre lacet, tangage, roulis
	 * @param roughness amplitude du relief, en blocs du repère normalisé
	 * @param deposits gisements x, y, z, rayon (repère normalisé), quatre valeurs par gisement
	 * @param craters cratères x, y, z, rayon (repère normalisé), quatre valeurs par cratère
	 */
	Asteroid(double centerX, double centerY, double centerZ, double radius, double axisX, double axisY, double axisZ,
		double yaw, double pitch, double roll, double roughness, AsteroidKind kind, long noiseSeed,
		double[] deposits, Ore[] depositOres, double[] craters) {
		this.centerX = centerX;
		this.centerY = centerY;
		this.centerZ = centerZ;
		this.radius = radius;
		this.invAxisX = 1.0 / axisX;
		this.invAxisY = 1.0 / axisY;
		this.invAxisZ = 1.0 / axisZ;
		this.roughness = roughness;
		this.lumpFrequency = 1.0 / (radius * 0.55 + 3.0);
		this.kind = kind;
		this.noiseSeed = noiseSeed;
		this.depositOres = depositOres;
		this.deposits = squareRadii(deposits);
		this.craters = squareRadii(craters);
		this.craterFloor = craterFloor(craters, radius);

		double[] m = rotation(yaw, pitch, roll);
		m00 = m[0]; m01 = m[1]; m02 = m[2];
		m10 = m[3]; m11 = m[4]; m12 = m[5];
		m20 = m[6]; m21 = m[7]; m22 = m[8];

		// Boîte englobante de l'ellipsoïde extérieur : demi-étendue monde i = √Σ_j (M_ji · s_j)².
		double outer = radius + roughness;
		double sx = outer * axisX;
		double sy = outer * axisY;
		double sz = outer * axisZ;
		double ex = Math.sqrt(sq(m00 * sx) + sq(m10 * sy) + sq(m20 * sz));
		double ey = Math.sqrt(sq(m01 * sx) + sq(m11 * sy) + sq(m21 * sz));
		double ez = Math.sqrt(sq(m02 * sx) + sq(m12 * sy) + sq(m22 * sz));
		minX = (int) Math.floor(centerX - ex);
		minY = (int) Math.floor(centerY - ey);
		minZ = (int) Math.floor(centerZ - ez);
		maxX = (int) Math.floor(centerX + ex);
		maxY = (int) Math.floor(centerY + ey);
		maxZ = (int) Math.floor(centerZ + ez);
	}

	/**
	 * Matériau du bloc (x, y, z), {@link AsteroidMaterial#EMPTY} hors de l'astéroïde. Un bloc est plein si son
	 * centre est sous la surface.
	 */
	public int material(int x, int y, int z) {
		double px = x + 0.5 - centerX;
		double py = y + 0.5 - centerY;
		double pz = z + 0.5 - centerZ;
		double lx = (m00 * px + m01 * py + m02 * pz) * invAxisX;
		double ly = (m10 * px + m11 * py + m12 * pz) * invAxisY;
		double lz = (m20 * px + m21 * py + m22 * pz) * invAxisZ;
		double distSq = lx * lx + ly * ly + lz * lz;
		double outer = radius + roughness;
		if (distSq >= outer * outer) {
			return AsteroidMaterial.EMPTY;
		}
		double dist = Math.sqrt(distSq);
		// Relief = 0,75 × bosses + 0,25 × détail, chaque bruit dans [-1, 1]. Le bruit n'est évalué que dans la
		// coquille où la surface peut passer, et le détail seulement à moins de 0,25 × relief de la surface des bosses.
		if (dist > radius - roughness) {
			double lumps = radius + roughness * 0.75 * AsteroidNoise.gradient(noiseSeed, x * lumpFrequency, y * lumpFrequency, z * lumpFrequency);
			double detailAmplitude = roughness * 0.25;
			if (dist > lumps + detailAmplitude) {
				return AsteroidMaterial.EMPTY;
			}
			if (dist > lumps - detailAmplitude && dist > lumps + detailAmplitude
				* AsteroidNoise.gradient(noiseSeed ^ DETAIL_SALT, x * DETAIL_FREQUENCY, y * DETAIL_FREQUENCY, z * DETAIL_FREQUENCY)) {
				return AsteroidMaterial.EMPTY;
			}
		}
		if (dist > craterFloor) {
			for (int i = 0; i < craters.length; i += 4) {
				if (sq(lx - craters[i]) + sq(ly - craters[i + 1]) + sq(lz - craters[i + 2]) < craters[i + 3]) {
					return AsteroidMaterial.EMPTY;
				}
			}
		}
		return composition(x, y, z, lx, ly, lz, dist);
	}

	private int composition(int x, int y, int z, double lx, double ly, double lz, double dist) {
		boolean core = dist < radius * CORE_RATIO;
		Rock rock = core ? kind.core : kind.shell;
		if (AsteroidNoise.gradient(noiseSeed ^ PATCH_SALT, x * PATCH_FREQUENCY, y * PATCH_FREQUENCY, z * PATCH_FREQUENCY) > PATCH_THRESHOLD) {
			rock = core ? kind.corePatch : kind.shellPatch;
		}
		if (!kind.hasOres()) {
			return rock.code();
		}
		long hash = AsteroidNoise.hash(noiseSeed ^ ORE_SALT, x, y, z);
		double roll = AsteroidNoise.unit(hash);
		for (int i = 0; i < deposits.length; i += 4) {
			double distanceSq = sq(lx - deposits[i]) + sq(ly - deposits[i + 1]) + sq(lz - deposits[i + 2]);
			double radiusSq = deposits[i + 3];
			if (distanceSq < radiusSq ? roll < DEPOSIT_FILL : distanceSq < radiusSq * DEPOSIT_EDGE_SCALE_SQ && roll < DEPOSIT_EDGE_FILL) {
				return depositOres[i / 4].code(rock.deepHost());
			}
		}
		if (roll >= 1.0 - SCATTER_CHANCE) {
			return kind.pickOre(AsteroidNoise.unit(AsteroidNoise.mix(hash))).code(rock.deepHost());
		}
		return rock.code();
	}

	public boolean intersects(int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
		return maxX >= fromX && minX <= toX && maxY >= fromY && minY <= toY && maxZ >= fromZ && minZ <= toZ;
	}

	public AsteroidKind kind() {
		return kind;
	}

	public double radius() {
		return radius;
	}

	public double centerX() {
		return centerX;
	}

	public double centerY() {
		return centerY;
	}

	public double centerZ() {
		return centerZ;
	}

	public int minX() {
		return minX;
	}

	public int minY() {
		return minY;
	}

	public int minZ() {
		return minZ;
	}

	public int maxX() {
		return maxX;
	}

	public int maxY() {
		return maxY;
	}

	public int maxZ() {
		return maxZ;
	}

	/** Matrice monde → local (lignes), rotations successives autour de y (lacet), x (tangage) puis z (roulis). */
	private static double[] rotation(double yaw, double pitch, double roll) {
		double cy = Math.cos(yaw), sy = Math.sin(yaw);
		double cp = Math.cos(pitch), sp = Math.sin(pitch);
		double cr = Math.cos(roll), sr = Math.sin(roll);
		double[] ry = {cy, 0, sy, 0, 1, 0, -sy, 0, cy};
		double[] rx = {1, 0, 0, 0, cp, -sp, 0, sp, cp};
		double[] rz = {cr, -sr, 0, sr, cr, 0, 0, 0, 1};
		return multiply(rz, multiply(rx, ry));
	}

	private static double[] multiply(double[] a, double[] b) {
		double[] result = new double[9];
		for (int row = 0; row < 3; row++) {
			for (int column = 0; column < 3; column++) {
				result[row * 3 + column] = a[row * 3] * b[column] + a[row * 3 + 1] * b[3 + column] + a[row * 3 + 2] * b[6 + column];
			}
		}
		return result;
	}

	private static double[] squareRadii(double[] spheres) {
		double[] copy = spheres.clone();
		for (int i = 3; i < copy.length; i += 4) {
			copy[i] = copy[i] * copy[i];
		}
		return copy;
	}

	private static double craterFloor(double[] craters, double radius) {
		double floor = radius * 2;
		for (int i = 0; i < craters.length; i += 4) {
			double centerDistance = Math.sqrt(sq(craters[i]) + sq(craters[i + 1]) + sq(craters[i + 2]));
			floor = Math.min(floor, centerDistance - craters[i + 3]);
		}
		return floor;
	}

	private static double sq(double value) {
		return value * value;
	}
}
