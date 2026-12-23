package com.spacecraft.grid.gas;

/**
 * Block entity qui stocke ou fournit un gaz sur un réseau de convoyeurs : réservoir, tampon d'un générateur. Le stock
 * vit dans la block entity et y est sauvegardé ; le réseau n'en a qu'une vue transitoire ({@link GasPool}).
 *
 * <p>Un nœud qui fournit sans accepter (tampon de générateur) n'est jamais une destination : pas de double comptage.
 */
public interface GasNode {
	double gasAmount(GasType type);

	double gasCapacity(GasType type);

	/** Le réseau peut-il y déposer ce gaz (réservoirs) ? */
	boolean acceptsGas(GasType type);

	/** Le réseau peut-il y puiser ce gaz (réservoirs, tampons de générateur) ? */
	boolean providesGas(GasType type);

	/** Fixe le stock (borné par l'appelant à [0, capacité]) et marque la block entity modifiée. */
	void setGasAmount(GasType type, double litres);

	/** Ordre d'extraction : 0 = tampon de générateur, puisé en premier ; 1 = réservoir. */
	default int extractPriority() {
		return 1;
	}

	/**
	 * Vrai pour une block entity retirée ou déchargée : une grille en attente de reconstruction peut encore la référencer,
	 * et y puiser ou y déposer créerait ou détruirait du gaz. Satisfait par {@code BlockEntity#isRemoved}.
	 */
	boolean isRemoved();
}
