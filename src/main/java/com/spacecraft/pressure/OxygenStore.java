package com.spacecraft.pressure;

/**
 * Enregistrements durables de l'O2 des pièces (P7_DESIGN §6) : une entrée par pièce étanche avec de l'O2, clé = sa graine
 * (plus petite case). Dans le monde, attachement du chunk de la graine ; à bord, rien en cours de jeu (l'O2 est relu des
 * pièces à chaque sauvegarde de l'entité) ; en test, une table en mémoire.
 */
public interface OxygenStore {
	/** Aucun enregistrement en cours de jeu (vaisseau). */
	OxygenStore NONE = new OxygenStore() {
		@Override
		public void write(long seed, double litres, boolean old) {
		}

		@Override
		public void erase(long seed) {
		}
	};

	/** @param old O2 d'avant la 0.4.0, encore à partager ({@code RoomManager#putDeposit(long, double, boolean)}) */
	void write(long seed, double litres, boolean old);

	void erase(long seed);
}
