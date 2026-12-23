package com.spacecraft.content.block.armor.shape;

import java.util.stream.IntStream;

/**
 * Les 47 tuiles des textures connectées (ARMOR_SHAPES_DESIGN, « Textures connectées »), mathématiques pures partagées par le modèle
 * client et les tests.
 *
 * <p>Un masque de 8 bits dit où la surface continue autour d'une face, dans le sens des aiguilles d'une montre et dans le repère de sa
 * <b>texture</b> : haut, coin haut droit, droite… Un coin ne compte que si ses deux côtés continuent : c'est lui qui trace le coin
 * intérieur du cadre, d'où 47 cas utiles au lieu de 16. Le numéro d'une tuile est le rang de son masque parmi les masques utiles triés ;
 * {@code tools/gen_textures.py} ({@code connected_masks}) nomme les images avec la même table.
 */
public final class ConnectedTiles {
	public static final int TOP = 1;
	public static final int TOP_RIGHT = 1 << 1;
	public static final int RIGHT = 1 << 2;
	public static final int BOTTOM_RIGHT = 1 << 3;
	public static final int BOTTOM = 1 << 4;
	public static final int BOTTOM_LEFT = 1 << 5;
	public static final int LEFT = 1 << 6;
	public static final int TOP_LEFT = 1 << 7;

	private static final int[] MASKS = IntStream.range(0, 256).filter(mask -> normalize(mask) == mask).toArray();
	/** Nombre de tuiles. */
	public static final int COUNT = MASKS.length;
	private static final byte[] INDEX = new byte[256];

	static {
		for (int index = 0; index < COUNT; index++) {
			for (int mask = 0; mask < 256; mask++) {
				if (normalize(mask) == MASKS[index]) {
					INDEX[mask] = (byte) index;
				}
			}
		}
	}

	private ConnectedTiles() {
	}

	/** Bit du côté {@code side} (0 haut, 1 droite, 2 bas, 3 gauche). */
	static int side(int side) {
		return 1 << 2 * side;
	}

	/** Bit du coin entre le côté {@code side} et le suivant dans le sens des aiguilles d'une montre. */
	static int corner(int side) {
		return 2 << 2 * side;
	}

	/** Même masque sans les coins dont un des deux côtés s'arrête. */
	public static int normalize(int mask) {
		int result = mask & 0xFF;
		for (int side = 0; side < 4; side++) {
			if ((mask & side(side)) == 0 || (mask & side((side + 1) % 4)) == 0) {
				result &= ~corner(side);
			}
		}
		return result;
	}

	/** Numéro de la tuile d'un masque quelconque (normalisé ici). */
	public static int index(int mask) {
		return INDEX[mask & 0xFF];
	}

	/** Masque (normalisé) de la tuile {@code index}. */
	public static int mask(int index) {
		return MASKS[index];
	}
}
