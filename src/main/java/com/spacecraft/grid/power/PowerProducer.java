package com.spacecraft.grid.power;

/**
 * Source d'énergie d'un réseau. Les valeurs sont lues une fois par résolution : l'implémentation
 * doit renvoyer une valeur déjà calculée (pas d'accès au monde ici).
 */
public interface PowerProducer {
	/** Renouvelable (solaire) ou à carburant (réacteur, moteur H2). */
	PowerSource source();

	/** Puissance disponible pour ce tick, en MW (négatif traité comme 0). */
	double availableOutput();

	/** Puissance réellement prélevée au dernier tick, en MW (un générateur à carburant brûle en proportion). */
	default void onOutput(double outputMW) {
	}

	enum PowerSource {
		/** Gratuite : utilisée en premier, le surplus est perdu s'il ne recharge rien. */
		RENEWABLE,
		/** Consomme une ressource : n'est sollicitée qu'après le renouvelable. */
		FUEL
	}
}
