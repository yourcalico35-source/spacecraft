package com.spacecraft.ship.thrust.sound;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import java.util.Arrays;

/**
 * Acoustique précalculée d'un vaisseau (THRUSTER_SOUNDS_DESIGN §4.2) : pour chaque direction de poussée {@code d} et chaque voix
 * {@code v} (famille × taille), le poids {@code W[d][v] = Σ échelle_i} et le moment {@code M[d][v] = Σ échelle_i × p_i}, où
 * {@code p_i} est le centre moyen des bouches du propulseur dans le repère local du vaisseau. Par tick, {@link #evaluate} combine ces
 * 36 poids avec les 18 canaux lissés de {@code ClientThrust} : aucun parcours des propulseurs. On reconstruit ({@link #clear} puis
 * {@link #add} pour chaque propulseur) quand l'index, les muets ou l'objet du vaisseau changent.
 *
 * <p>Voix : {@code v = famille.ordinal() × 2 + (gros ? 1 : 0)}, {@link #VOICES} au plus. Échelle d'un propulseur :
 * {@code définition.maxThrustN / famille.definition().maxThrustN}, soit 1 pour un petit ; il est gros dès
 * {@value #LARGE_SCALE_MIN}. Un propulseur bridé garde sa voix et pèse à la mesure de sa limite de puissance.
 * Réutilisable, sans allocation après la construction.
 */
public final class ThrusterAcoustics {
	/** Voix d'un vaisseau : 3 familles × 2 tailles. */
	public static final int VOICES = ShipThrust.FAMILIES * 2;
	/** Échelle dès laquelle un propulseur est gros (petit : 1 ; gros : 6,67 pour l'hydrogène, 10 pour les deux autres). */
	public static final double LARGE_SCALE_MIN = 2.0;
	/** En dessous, S est quasi nul : le barycentre n'est pas recalculé. */
	private static final double SUM_EPSILON = 1.0e-9;
	/** Familles par ordinal ({@code values()} alloue un tableau à chaque appel). */
	private static final ThrusterType[] TYPES = ThrusterType.values();

	private final double[] weight = new double[ShipThrust.DIRECTIONS * VOICES];
	private final double[] moment = new double[ShipThrust.DIRECTIONS * VOICES * 3];
	private final double[] voiceWeight = new double[VOICES];
	private final double[] voiceMoment = new double[VOICES * 3];
	private final double[] last = new double[VOICES * 3];
	private final boolean[] known = new boolean[VOICES];

	/** Sortie de {@link #evaluate}, réutilisable. */
	public static final class Evaluation {
		private double sum;
		private double regime;
		private double x;
		private double y;
		private double z;

		/** Poussée S de la voix en petits propulseurs : {@code Σ_d c_d·W[d][v]}, ≥ 0. */
		public double sum() {
			return sum;
		}

		/** Régime des directions actives : {@code Σ_d c_d²·W / Σ_d c_d·W}, dans [0, 1] ; 0 si S est quasi nul. */
		public double regime() {
			return regime;
		}

		/** Barycentre des bouches pondéré par la poussée, repère local du vaisseau (blocs). */
		public double x() {
			return x;
		}

		public double y() {
			return y;
		}

		public double z() {
			return z;
		}
	}

	/** Indice de la voix (famille, taille), dans [0, {@link #VOICES}). */
	public static int voice(ThrusterType type, boolean large) {
		return type.ordinal() * 2 + (large ? 1 : 0);
	}

	/** Famille de la voix {@code v}. */
	public static ThrusterType type(int v) {
		return TYPES[v >> 1];
	}

	/** Vrai si la voix {@code v} est celle des gros propulseurs. */
	public static boolean large(int v) {
		return (v & 1) != 0;
	}

	/** Vrai si un propulseur d'échelle {@code scale} est gros. */
	public static boolean isLarge(double scale) {
		return scale >= LARGE_SCALE_MIN;
	}

	/**
	 * Vrai si la famille se lit sur les canaux lents de l'hélice ({@code rotor}) plutôt que sur ceux du panache ({@code plume}) : la
	 * montée et la descente en régime de l'atmosphérique passent par là (§4.2).
	 */
	public static boolean usesRotor(ThrusterType type) {
		return type == ThrusterType.ATMOSPHERIC;
	}

	/** Oublie tous les propulseurs ; garde le dernier barycentre de chaque voix (même vaisseau, membres changés). */
	public void clear() {
		Arrays.fill(weight, 0.0);
		Arrays.fill(moment, 0.0);
		Arrays.fill(voiceWeight, 0.0);
		Arrays.fill(voiceMoment, 0.0);
	}

	/**
	 * Ajoute un propulseur qui compte : direction de poussée {@code push} ({@code Direction#ordinal}, dans [0, 6)), famille, échelle
	 * (&gt; 0, voir la classe) et centre moyen de ses bouches (repère local, blocs). Une échelle nulle, négative ou non finie n'ajoute
	 * rien. Renvoie vrai si le propulseur a été ajouté.
	 *
	 * @throws IllegalArgumentException si {@code push} n'est pas une direction
	 */
	public boolean add(int push, ThrusterType type, double scale, double x, double y, double z) {
		return add(push, type, scale, true, 1.0, x, y, z);
	}

	/**
	 * Comme {@link #add(int, ThrusterType, double, double, double, double)}, filtré comme le fondu des propulseurs de
	 * {@code ClientThrust} : un propulseur non opérationnel (squelette, partiel) ne compte pas, un autre compte pour la part
	 * {@code share} de sa poussée qu'il peut donner (0 : muet ; limite de puissance s'il est bridé ; 1 sinon). Le choix de la voix ne
	 * dépend que de l'échelle, le poids est {@code échelle × part} ; une part nulle ou non finie n'ajoute rien.
	 */
	public boolean add(int push, ThrusterType type, double scale, boolean operational, double share, double x, double y, double z) {
		if (push < 0 || push >= ShipThrust.DIRECTIONS) {
			throw new IllegalArgumentException("direction de poussée hors bornes : " + push);
		}
		double part = scale * share;
		if (!operational || !(part > 0.0) || !Double.isFinite(part)) {
			return false;
		}
		int v = voice(type, isLarge(scale));
		int slot = push * VOICES + v;
		weight[slot] += part;
		moment[slot * 3] += part * x;
		moment[slot * 3 + 1] += part * y;
		moment[slot * 3 + 2] += part * z;
		voiceWeight[v] += part;
		voiceMoment[v * 3] += part * x;
		voiceMoment[v * 3 + 1] += part * y;
		voiceMoment[v * 3 + 2] += part * z;
		return true;
	}

	/** Vrai si la voix {@code v} a au moins un propulseur. */
	public boolean has(int v) {
		return voiceWeight[v] > 0.0;
	}

	/** Vrai si aucune voix n'a de propulseur. */
	public boolean isEmpty() {
		for (double w : voiceWeight) {
			if (w > 0.0) {
				return false;
			}
		}
		return true;
	}

	/** Poids {@code W[d][v]} : somme des échelles des propulseurs de la voix {@code v} qui poussent dans la direction {@code push}. */
	public double weight(int push, int v) {
		return weight[push * VOICES + v];
	}

	/**
	 * Poussée S de la voix {@code v} pour des canaux donnés, sans rien retenir : {@code Σ_d c_d·W[d][v]}. Sert au volume d'un start,
	 * calculé sur les cibles ({@link ThrustSmoothing#targets}) plutôt que sur les canaux lissés.
	 */
	public double sum(int v, double[] channels) {
		ThrusterType type = type(v);
		double sum = 0.0;
		for (int d = 0; d < ShipThrust.DIRECTIONS; d++) {
			double w = weight[d * VOICES + v];
			if (w > 0.0) {
				sum += channel(channels, d, type) * w;
			}
		}
		return sum;
	}

	/**
	 * Évalue la voix {@code v} et remplit {@code out} (réutilisable, partageable entre voix) : S, régime et barycentre local.
	 * {@code channels} : les {@link ThrustSmoothing#CHANNELS} canaux d'indice {@link ThrustSmoothing#channel}, valeurs dans [0, 1] ;
	 * ceux de l'hélice si {@link #usesRotor} pour la famille de {@code v}, ceux du panache sinon. Si S est quasi nul, le barycentre est
	 * le dernier calculé pour cette voix (retenu ici, pas dans {@code out}), ou à défaut le centre de ses propulseurs (l'origine si
	 * elle n'en a aucun). Renvoie {@code out}.
	 */
	public Evaluation evaluate(int v, double[] channels, Evaluation out) {
		ThrusterType type = type(v);
		double sum = 0.0;
		double square = 0.0;
		double mx = 0.0;
		double my = 0.0;
		double mz = 0.0;
		for (int d = 0; d < ShipThrust.DIRECTIONS; d++) {
			int slot = d * VOICES + v;
			double w = weight[slot];
			if (w <= 0.0) {
				continue;
			}
			double c = channel(channels, d, type);
			if (c <= 0.0) {
				continue;
			}
			sum += c * w;
			square += c * c * w;
			mx += c * moment[slot * 3];
			my += c * moment[slot * 3 + 1];
			mz += c * moment[slot * 3 + 2];
		}
		out.sum = sum;
		if (sum > SUM_EPSILON) {
			out.regime = Math.min(1.0, square / sum);
			last[v * 3] = mx / sum;
			last[v * 3 + 1] = my / sum;
			last[v * 3 + 2] = mz / sum;
			known[v] = true;
		} else {
			out.regime = 0.0;
			if (!known[v] && voiceWeight[v] > 0.0) {
				// Jamais poussé : le centre des propulseurs de la voix, plutôt que l'origine du vaisseau.
				last[v * 3] = voiceMoment[v * 3] / voiceWeight[v];
				last[v * 3 + 1] = voiceMoment[v * 3 + 1] / voiceWeight[v];
				last[v * 3 + 2] = voiceMoment[v * 3 + 2] / voiceWeight[v];
			}
		}
		out.x = last[v * 3];
		out.y = last[v * 3 + 1];
		out.z = last[v * 3 + 2];
		return out;
	}

	/** Canal (direction, famille), ramené dans [0, 1] (NaN : 0). */
	private static double channel(double[] channels, int direction, ThrusterType type) {
		double c = channels[ThrustSmoothing.channel(direction, type)];
		return c > 0.0 ? Math.min(1.0, c) : 0.0;
	}
}
