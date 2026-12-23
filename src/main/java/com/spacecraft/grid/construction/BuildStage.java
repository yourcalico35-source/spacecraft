package com.spacecraft.grid.construction;

import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/**
 * Palier visuel d'un bloc constructible, porté par l'état de bloc (propriété {@code build_stage}, donc synchronisé aux
 * clients dans le monde comme à bord). {@link #COMPLETE} est la première valeur : c'est l'état par défaut
 * ({@code StateDefinition#any}) et celui des anciennes sauvegardes, qui n'avaient pas la propriété.
 */
public enum BuildStage implements StringRepresentable {
	/** Intégrité maximale, sans entrée de construction. */
	COMPLETE("complete"),
	/** En cours de montage ou de meulage, au-dessus du tiers de l'intégrité. */
	PARTIAL("partial"),
	/**
	 * Abîmé par un choc mais toutes ses unités en place (seule l'intégrité de la dernière a baissé) : il fonctionne
	 * toujours. Levé quand la soudure atteint 100 % ; un choc qui détruit des unités donne {@link #PARTIAL} ou {@link #FRAME}.
	 */
	DAMAGED("damaged"),
	/** Squelette : sous le tiers de l'intégrité. */
	FRAME("frame");

	public static final EnumProperty<BuildStage> PROPERTY = EnumProperty.create("build_stage", BuildStage.class);

	private final String name;

	BuildStage(String name) {
		this.name = name;
	}

	@Override
	public String getSerializedName() {
		return name;
	}

	/** Palier d'un état ; un état sans la propriété (bloc vanilla) est complet. */
	public static BuildStage of(BlockState state) {
		return state.hasProperty(PROPERTY) ? state.getValue(PROPERTY) : COMPLETE;
	}

	public static boolean isComplete(BlockState state) {
		return of(state) == COMPLETE;
	}

	/**
	 * Palier d'un bloc qui fonctionne sans lire son entrée : complet, ou endommagé avec toutes ses unités. C'est la seule
	 * règle des blocs sans block entity (convoyeurs, trains d'atterrissage, poste de pilotage), lisible côté client comme
	 * serveur dans l'état de bloc ; un état sans palier (bloc vanilla) fonctionne.
	 */
	public static boolean isOperational(BlockState state) {
		BuildStage stage = of(state);
		return stage == COMPLETE || stage == DAMAGED;
	}

	/** L'état porte-t-il un palier de construction (bloc constructible) ? */
	public static boolean isConstructible(BlockState state) {
		return state.hasProperty(PROPERTY);
	}
}
