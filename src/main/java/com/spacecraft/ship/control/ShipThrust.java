package com.spacecraft.ship.control;

import com.spacecraft.content.block.ship.ThrusterType;
import io.netty.buffer.ByteBuf;

/**
 * Poussée d'un vaisseau à un tick, quantifiée pour le réseau (THRUSTER_EFFECTS_DESIGN §3.1 et §3.2) : la commande de chaque direction
 * de poussée ({@code Direction#ordinal}, sens de la force exercée sur le vaisseau, opposé à la tuyère) et un facteur par famille de
 * propulseurs ({@code ThrusterType#ordinal}), chacun sur 8 bits. L'intensité d'un propulseur s'en déduit côté client :
 * {@code commande[front.getOpposite()] × facteur[famille]} (l'allocation est par direction : tous les propulseurs d'un groupe ont la
 * même commande, seule leur famille les distingue, plus les exceptions de {@code ShipThrusterMutesPayload} : muets et bridés).
 *
 * <ul>
 *   <li>atmosphérique : {@code efficacité(densité) × énergie} ;</li>
 *   <li>ionique : {@code efficacité(densité) × énergie} ;</li>
 *   <li>hydrogène : carburant moyen servi aux propulseurs en service qui en reçoivent.</li>
 * </ul>
 *
 * <p>Valeur immuable : {@code throttles} (6 × 8 bits, direction {@code d} aux bits {@code 8d}) et {@code factors} (3 × 8 bits),
 * égalité triviale. Sur le fil (pose v4) : masque des directions non nulles, un octet par direction du masque, trois facteurs, soit 4
 * à 10 octets.
 */
public record ShipThrust(long throttles, int factors) {
	public static final int DIRECTIONS = 6;
	public static final int FAMILIES = 3;
	/** En dessous, une commande est nulle ; au-dessus, elle vaut au moins 1/255 (une flamme minuscule reste visible). */
	public static final double MIN_THROTTLE = 1.0e-3;

	public ShipThrust {
		throttles &= 0xFFFF_FFFF_FFFFL;
		factors &= 0xFF_FFFF;
	}

	/**
	 * Quantifie les commandes ({@code throttle}, 6 valeurs dans [0, 1]) et les facteurs des trois familles ({@code factors}, dans
	 * l'ordre de {@link ThrusterType#ordinal}).
	 */
	public static ShipThrust of(double[] throttle, double atmospheric, double ion, double hydrogen) {
		long packed = 0L;
		for (int d = 0; d < DIRECTIONS; d++) {
			packed |= (long) quantizeThrottle(throttle[d]) << (8 * d);
		}
		int packedFactors = quantizeFactor(atmospheric) | quantizeFactor(ion) << 8 | quantizeFactor(hydrogen) << 16;
		return new ShipThrust(packed, packedFactors);
	}

	/**
	 * Facteurs des familles électriques pour une densité d'air et un facteur d'énergie ({@code ShipController#powerFactor}) :
	 * {@code [atmosphérique, ionique]} = efficacité × énergie.
	 */
	public static double[] electricFactors(double airDensity, double power) {
		return new double[] {ThrusterType.ATMOSPHERIC.efficiency(airDensity) * power, ThrusterType.ION.efficiency(airDensity) * power};
	}

	/** {@code round(t × 255)}, au moins 1 si {@code t >} {@link #MIN_THROTTLE}, 0 sinon ou si {@code t} n'est pas fini. */
	public static int quantizeThrottle(double t) {
		if (!(t > MIN_THROTTLE)) {
			return 0;
		}
		return (int) Math.clamp(Math.round(t * 255.0), 1L, 255L);
	}

	/** {@code round(f × 255)} borné à [0, 255] (0 si {@code f} n'est pas fini). */
	public static int quantizeFactor(double f) {
		if (!(f > 0.0)) {
			return 0;
		}
		return (int) Math.clamp(Math.round(f * 255.0), 0L, 255L);
	}

	/** Commande quantifiée de la direction de poussée {@code direction} ({@code Direction#ordinal}), 0 à 255. */
	public int throttle(int direction) {
		return (int) (throttles >>> (8 * direction)) & 0xFF;
	}

	/** Commande de la direction de poussée {@code direction}, dans [0, 1]. */
	public double throttleFraction(int direction) {
		return throttle(direction) / 255.0;
	}

	/** Facteur quantifié de la famille {@code type}, 0 à 255. */
	public int factor(ThrusterType type) {
		return factors >>> (8 * type.ordinal()) & 0xFF;
	}

	/** Facteur de la famille {@code type}, dans [0, 1]. */
	public double factorFraction(ThrusterType type) {
		return factor(type) / 255.0;
	}

	/** Directions de poussée dont la commande n'est pas nulle (bit {@code Direction#ordinal}). */
	public int directionMask() {
		int mask = 0;
		for (int d = 0; d < DIRECTIONS; d++) {
			if (throttle(d) != 0) {
				mask |= 1 << d;
			}
		}
		return mask;
	}

	/** Aucune commande (les facteurs peuvent ne pas être nuls). */
	public boolean idle() {
		return throttles == 0L;
	}

	/** Mêmes facteurs, commandes nulles. */
	public ShipThrust withoutCommands() {
		return new ShipThrust(0L, factors);
	}

	/** Octets sur le fil : masque, une commande par direction non nulle, trois facteurs. */
	public int wireSize() {
		return 1 + Integer.bitCount(directionMask()) + FAMILIES;
	}

	public void write(ByteBuf buf) {
		int mask = directionMask();
		buf.writeByte(mask);
		for (int d = 0; d < DIRECTIONS; d++) {
			if ((mask & 1 << d) != 0) {
				buf.writeByte(throttle(d));
			}
		}
		for (int f = 0; f < FAMILIES; f++) {
			buf.writeByte(factors >>> (8 * f) & 0xFF);
		}
	}

	public static ShipThrust read(ByteBuf buf) {
		int mask = buf.readUnsignedByte() & 0x3F;
		long packed = 0L;
		for (int d = 0; d < DIRECTIONS; d++) {
			if ((mask & 1 << d) != 0) {
				packed |= (long) buf.readUnsignedByte() << (8 * d);
			}
		}
		int packedFactors = 0;
		for (int f = 0; f < FAMILIES; f++) {
			packedFactors |= buf.readUnsignedByte() << (8 * f);
		}
		return new ShipThrust(packed, packedFactors);
	}
}
