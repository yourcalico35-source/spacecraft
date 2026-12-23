package com.spacecraft.pressure;

/**
 * Redistribution de l'O2 après un recalcul de pièces (P7_DESIGN §5.4, D6), pure.
 *
 * <p>Pour chaque ancienne pièce {@code o} et chaque nouvelle région {@code i}, {@code n(o,i)} est le nombre de cases
 * communes et {@code T(o) = Σi n(o,i)} :
 * <ul>
 *   <li>{@code T(o) = 0} (toutes ses cases sont devenues des parois) : son O2 est perdu ;</li>
 *   <li>sinon la région {@code i} reçoit {@code O(o) × n(o,i) / T(o)} (la dernière part est le reste : la somme des parts
 *       vaut exactement l'O2 de départ) ;</li>
 *   <li>région étanche : somme des parts et des dépôts absorbés, bornée à sa capacité (air comprimé par des blocs posés :
 *       l'excédent est perdu) ;</li>
 *   <li>région qui fuit : tout est perdu.</li>
 * </ul>
 * Conséquences : une fusion additionne, une scission répartit au prorata des volumes, une brèche perd tout, et
 * avant = après + perdu.
 */
public final class OxygenRedistribution {
	/**
	 * Nouvelle région.
	 *
	 * @param sealed   étanche (sinon elle fuit)
	 * @param capacity capacité en litres (région étanche)
	 * @param deposits litres des dépôts absorbés (O2 sauvegardé d'une pièce déchargée)
	 */
	public record Region(boolean sealed, double capacity, double deposits) {
	}

	/**
	 * Résultat.
	 *
	 * @param oxygen      O2 de chaque nouvelle région (0 pour une région qui fuit)
	 * @param lost        total perdu (fuites, parois, excédent comprimé)
	 * @param leakedInto  O2 perdu par chaque région qui fuit (parts reçues et dépôts) : intensité d'une décompression
	 */
	public record Result(double[] oxygen, double lost, double[] leakedInto) {
	}

	private OxygenRedistribution() {
	}

	/**
	 * @param oldOxygen O2 de chaque ancienne pièce
	 * @param overlap   {@code overlap[o][i]} = cases communes à l'ancienne pièce {@code o} et à la région {@code i}
	 * @param regions   nouvelles régions
	 */
	public static Result redistribute(double[] oldOxygen, int[][] overlap, Region[] regions) {
		double[] received = new double[regions.length];
		double lost = 0.0;
		for (int o = 0; o < oldOxygen.length; o++) {
			double oxygen = Math.max(0.0, oldOxygen[o]);
			long total = 0;
			int last = -1;
			for (int i = 0; i < regions.length; i++) {
				if (overlap[o][i] > 0) {
					total += overlap[o][i];
					last = i;
				}
			}
			if (total == 0) {
				lost += oxygen;
				continue;
			}
			double given = 0.0;
			for (int i = 0; i < regions.length; i++) {
				if (overlap[o][i] <= 0) {
					continue;
				}
				double share = i == last ? oxygen - given : oxygen * overlap[o][i] / total;
				given += share;
				received[i] += share;
			}
		}
		double[] result = new double[regions.length];
		double[] leakedInto = new double[regions.length];
		for (int i = 0; i < regions.length; i++) {
			Region region = regions[i];
			double amount = received[i] + Math.max(0.0, region.deposits());
			if (!region.sealed()) {
				leakedInto[i] = amount;
				lost += amount;
				continue;
			}
			double capacity = Math.max(0.0, region.capacity());
			if (amount > capacity) {
				lost += amount - capacity;
				amount = capacity;
			}
			result[i] = amount;
		}
		return new Result(result, lost, leakedInto);
	}
}
