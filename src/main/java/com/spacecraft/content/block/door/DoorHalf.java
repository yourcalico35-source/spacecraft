package com.spacecraft.content.block.door;

import net.minecraft.util.StringRepresentable;

/**
 * Moitié d'une porte coulissante (P7_DESIGN §9.6), sur le modèle de {@code DoubleBlockHalf} vanilla avec une troisième valeur.
 * {@link #SINGLE} est la <b>première</b> valeur et celle de l'état par défaut : c'est donc celle que prennent les portes
 * sauvegardées avant la porte de 2 blocs (état sans la propriété, dans le monde comme dans le stockage des vaisseaux et des
 * plans), qui gardent ainsi exactement l'ancien comportement (une case, groupes de blocs, trappe permise).
 */
public enum DoorHalf implements StringRepresentable {
	/** Ancienne porte d'une case (posée avant la porte de 2 blocs) : ni moitié basse ni moitié haute. */
	SINGLE("single"),
	/** Moitié basse d'une porte de 2 blocs : case principale (entrée de construction, block entity). */
	LOWER("lower"),
	/** Moitié haute d'une porte de 2 blocs : suit la moitié basse, sans entrée de construction ni block entity. */
	UPPER("upper");

	private final String name;

	DoorHalf(String name) {
		this.name = name;
	}

	@Override
	public String getSerializedName() {
		return name;
	}

	/** Moitié d'une porte de 2 blocs ({@link #LOWER} ou {@link #UPPER}) ? */
	public boolean isTall() {
		return this != SINGLE;
	}
}
