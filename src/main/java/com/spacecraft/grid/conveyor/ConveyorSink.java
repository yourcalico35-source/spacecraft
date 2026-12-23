package com.spacecraft.grid.conveyor;

import net.minecraft.world.item.ItemStack;

/**
 * Puits de dernier recours d'un réseau de convoyeurs (connecteur en mode Éjecter) : {@link ConveyorNetwork#push} lui donne ce que les
 * cargos n'ont pas pris, et {@link ConveyorNetwork#simulatePush} compte sa place. Un puits n'est jamais une source : ni
 * {@code pull}, ni {@code moveTo} ne lui prennent quoi que ce soit. Thread du serveur.
 *
 * <p>Contrat d'exactitude (la simulation doit égaler la poussée) : pendant un même tick, {@link #acceptFromConveyor} prend exactement
 * {@code min(conveyorSinkRoom(), stack.getCount())} objets, et la place diminue d'autant. Seule exception : le niveau refuse
 * l'entité (cas extrême) ; le puits prend alors moins et rend le reste, que l'appelant garde comme tout reste de poussée.
 */
public interface ConveyorSink {
	/** Objets acceptés maintenant, toutes sortes confondues (0 : aucun) ; sans effet de bord. */
	int conveyorSinkRoom();

	/** Accepte au plus {@link #conveyorSinkRoom()} objets de {@code stack} et rend le reste ; ne modifie pas {@code stack}. */
	ItemStack acceptFromConveyor(ItemStack stack);

	/**
	 * Le puits reçoit-il en principe (connecteur en mode Éjecter) ? Faux : il ne compte pas comme destination d'un trieur, même
	 * momentanément sans place.
	 */
	default boolean conveyorSinkEnabled() {
		return true;
	}

	/**
	 * Le puits accepterait, mais sa réserve de débit est épuisée pour l'instant ({@link #conveyorSinkRoom()} vaut 0 et remontera
	 * seul) : un trieur qui n'a plus que lui à l'avant attend son tour au lieu d'alerter « Côté avant plein ».
	 */
	default boolean conveyorSinkThrottled() {
		return false;
	}
}
