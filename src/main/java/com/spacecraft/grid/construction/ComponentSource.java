package com.spacecraft.grid.construction;

import net.minecraft.world.item.Item;

/**
 * Inventaire qui fournit les composants soudés et reçoit les composants meulés. Les règles pures n'y touchent qu'à travers
 * cette interface ; {@code tryTake} et {@code reserve} sont appelés au plus une fois par unité.
 */
public interface ComponentSource {
	/** Source infinie qui ne reçoit rien (commandes d'opérateur) : rien n'est consommé ni rendu. */
	ComponentSource CREATIVE = new ComponentSource() {
		@Override
		public boolean tryTake(Item item) {
			return true;
		}

		@Override
		public boolean canAccept(Item item) {
			return true;
		}

		@Override
		public void reserve(Item item) {
		}

		@Override
		public void commit() {
		}

		@Override
		public boolean infinite() {
			return true;
		}

		@Override
		public boolean receivesItems() {
			return false;
		}
	};

	/** Prélève une unité ; faux si l'inventaire n'en a pas (rien n'est alors retiré). Une source infinie réussit toujours. */
	boolean tryTake(Item item);

	/** L'inventaire peut-il recevoir une unité de plus, compte tenu de celles déjà réservées ce tick ? */
	boolean canAccept(Item item);

	/**
	 * Réserve une unité démontée : elle est donnée par l'appelant après l'écriture de l'état du bloc (règle A2), par
	 * {@link #commit}. Une source qui ne reçoit rien (créatif) l'oublie.
	 */
	void reserve(Item item);

	/** Donne les unités réservées (à appeler après l'écriture de l'état). */
	void commit();

	/** Créatif : rien n'est consommé. */
	boolean infinite();

	/** Faux si les unités démontées ne sont pas rendues (créatif). */
	boolean receivesItems();
}
