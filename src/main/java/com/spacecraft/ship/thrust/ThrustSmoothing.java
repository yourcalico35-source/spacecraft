package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.control.ShipThrust;

/**
 * Lissage des effets de poussée (THRUSTER_EFFECTS_DESIGN §3.4), logique pure : une valeur par (direction de poussée, famille), avancée
 * une fois par tick client vers sa cible, {@code s += (cible − s)·(1 − e^(−dt/τ))}, asymétrique (montée plus vive que la descente),
 * puis interpolée entre les deux derniers ticks à la fraction d'image. Panache : τ 0,06 s à la montée, 0,15 s à la descente ; hélice :
 * 0,8 s et 2,0 s. Scintillement procédural des panaches (±6 % ionique, ±12 % hydrogène) et fondu d'un propulseur qui devient muet ou
 * le redevient ({@value #FADE_TICKS} ticks).
 */
public final class ThrustSmoothing {
	public static final double PLUME_RISE = 0.06;
	public static final double PLUME_FALL = 0.15;
	public static final double ROTOR_RISE = 0.8;
	public static final double ROTOR_FALL = 2.0;
	/** Fondu d'un propulseur qui devient muet ou cesse de l'être (ticks). */
	public static final int FADE_TICKS = 4;
	/** Canaux : 6 directions × 3 familles, indice {@code direction × 3 + famille}. */
	public static final int CHANNELS = ShipThrust.DIRECTIONS * ShipThrust.FAMILIES;

	private ThrustSmoothing() {
	}

	/** Indice du canal (direction de poussée {@code Direction#ordinal}, famille). */
	public static int channel(int direction, ThrusterType type) {
		return direction * ShipThrust.FAMILIES + type.ordinal();
	}

	/** Un pas de durée {@code dt} vers {@code target}, constante {@code rise} si la cible est au-dessus, {@code fall} sinon. */
	public static double step(double value, double target, double rise, double fall, double dt) {
		double tau = target > value ? rise : fall;
		double next = value + (target - value) * (1.0 - Math.exp(-dt / tau));
		// Sous le millième de la plus petite marche quantifiée, on rejoint la cible (pas de traîne infinie de valeurs minuscules).
		return Math.abs(next - target) < 1.0e-6 ? target : next;
	}

	/**
	 * Cibles des 18 canaux : commande de la direction × facteur de la famille. {@code commands} : 6 valeurs dans [0, 1] ;
	 * {@code factors} : 3 valeurs dans [0, 1] (ordre de {@link ThrusterType#ordinal}).
	 */
	public static void targets(double[] commands, double[] factors, double[] dest) {
		for (int d = 0; d < ShipThrust.DIRECTIONS; d++) {
			for (int f = 0; f < ShipThrust.FAMILIES; f++) {
				dest[d * ShipThrust.FAMILIES + f] = commands[d] * factors[f];
			}
		}
	}

	/**
	 * Scintillement relatif d'une image pour un propulseur ({@code seed}) au temps {@code time} (s) : somme de sinus incommensurables,
	 * bornée par l'amplitude du style ({@link PlumeStyle#flicker}).
	 */
	public static double flicker(PlumeStyle style, double time, float seed) {
		// Sinus tabulés (Mth) : trois par bouche et par image, bornés à [−1, 1].
		double n = net.minecraft.util.Mth.sin((float) (time * 41.0 + seed * 13.7)) * 0.5 + net.minecraft.util.Mth.sin((float) (time * 67.3 + seed * 5.1)) * 0.3
			+ net.minecraft.util.Mth.sin((float) (time * 113.9 + seed * 2.3)) * 0.2;
		return style.flicker() * n;
	}

	/** Valeurs lissées de 18 canaux, la courante et celle du tick précédent (interpolation à l'image). */
	public static final class Channels {
		private final double rise;
		private final double fall;
		private final double[] current = new double[CHANNELS];
		private final double[] previous = new double[CHANNELS];

		public Channels(double rise, double fall) {
			this.rise = rise;
			this.fall = fall;
		}

		/** Un tick de durée {@code dt} vers les cibles ({@link #CHANNELS} valeurs). */
		public void advance(double[] targets, double dt) {
			System.arraycopy(current, 0, previous, 0, CHANNELS);
			for (int c = 0; c < CHANNELS; c++) {
				current[c] = step(current[c], targets[c], rise, fall, dt);
			}
		}

		/** Valeur du canal {@code c} interpolée à la fraction d'image {@code partialTick}. */
		public double at(int c, float partialTick) {
			return previous[c] + (current[c] - previous[c]) * partialTick;
		}

		/** Valeur du canal au dernier tick. */
		public double current(int c) {
			return current[c];
		}

		/** Plus forte valeur courante. */
		public double max() {
			double max = 0.0;
			for (double value : current) {
				max = Math.max(max, value);
			}
			return max;
		}
	}
}
