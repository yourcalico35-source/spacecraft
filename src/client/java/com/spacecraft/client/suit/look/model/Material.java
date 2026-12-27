package com.spacecraft.client.suit.look.model;

/** Matière d'un pavé de la tenue : elle décide de sa couleur et de son grain. */
public enum Material {
	/** Couleur principale choisie par le joueur. */
	MAIN(0),
	/** Couleur de détail choisie par le joueur. */
	DETAIL(0),
	/** Tissu et joints souples. */
	FABRIC(0x34373D),
	METAL(0xA4ACB5),
	/** Voyants et lampes : couleur choisie, visibles dans le noir. */
	GLOW(0),
	/** Yeux du casque repliable : la couleur de la visière, ou rouges si elle est transparente ; visibles dans le noir. */
	EYES(0),
	/** Flamme de propulseur : couleur des voyants, s'efface vers le bas. */
	FLAME(0),
	/** Vitre du casque. */
	GLASS(0);

	private final int fixedColor;

	Material(int fixedColor) {
		this.fixedColor = fixedColor;
	}

	/** Couleur (0xRRGGBB) des matières que le joueur ne peint pas ; 0 pour les autres. */
	public int fixedColor() {
		return fixedColor;
	}

	/** Une seule teinte unie : toutes ses faces partagent le même carreau de l'atlas. */
	boolean plain() {
		return this == GLOW || this == EYES || this == FLAME;
	}

	/** Éclaire d'elle-même : la lumière du monde n'y change rien. */
	public boolean shines() {
		return this == GLOW || this == EYES;
	}
}
