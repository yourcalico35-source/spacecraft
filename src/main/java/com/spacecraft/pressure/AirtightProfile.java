package com.spacecraft.pressure;

import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Étanchéité d'un état de bloc, face par face (P7_DESIGN §3.1). Immuable et canonique : {@link Airtightness} n'en crée
 * qu'une instance par combinaison (masque, formes de demi-face), si bien que deux états de même étanchéité (jauge d'une
 * batterie, torche posée) ont le <b>même</b> profil et qu'un changement de bloc entre eux ne recalcule aucune pièce.
 *
 * <ul>
 *   <li>{@link #sealed(Direction)} : la face est entièrement fermée ;</li>
 *   <li>{@link #wall()} : les six faces le sont, la case n'appartient jamais à une pièce ;</li>
 *   <li>{@link #partialFace(Direction)} : forme de la face au bord de la case quand elle n'est ni vide ni pleine (dalle,
 *       escalier), utilisée seulement par le test d'union avec la demi-face voisine.</li>
 * </ul>
 */
public final class AirtightProfile {
	public static final int ALL_FACES = 0b111111;
	/** Aucune face étanche : air, torche, squelette. */
	public static final AirtightProfile EMPTY = new AirtightProfile(0, null);
	/** Six faces étanches : bloc plein. */
	public static final AirtightProfile WALL = new AirtightProfile(ALL_FACES, null);

	private final int sealedMask;
	private final VoxelShape @Nullable [] partialFaces;

	AirtightProfile(int sealedMask, VoxelShape @Nullable [] partialFaces) {
		this.sealedMask = sealedMask;
		this.partialFaces = partialFaces;
	}

	/** Masque des faces étanches ({@code 1 << Direction#get3DDataValue()}). */
	public int sealedMask() {
		return sealedMask;
	}

	public boolean wall() {
		return sealedMask == ALL_FACES;
	}

	public boolean sealed(Direction direction) {
		return (sealedMask & (1 << direction.get3DDataValue())) != 0;
	}

	/** Forme partielle de la face (ni vide ni pleine), ou null. */
	public @Nullable VoxelShape partialFace(Direction direction) {
		return partialFaces == null ? null : partialFaces[direction.get3DDataValue()];
	}

	/** Clé d'internement : masque et identité des formes de face (les formes vanilla sont en cache par état). */
	record Key(int sealedMask, java.util.@Nullable List<VoxelShape> faces) {
		static Key of(int sealedMask, VoxelShape @Nullable [] faces) {
			return new Key(sealedMask, faces == null ? null : Arrays.asList(faces));
		}
	}

	@Override
	public String toString() {
		if (this == EMPTY) {
			return "AirtightProfile[vide]";
		}
		if (this == WALL) {
			return "AirtightProfile[paroi]";
		}
		StringBuilder builder = new StringBuilder("AirtightProfile[");
		for (Direction direction : Direction.values()) {
			builder.append(direction.getSerializedName().charAt(0)).append(sealed(direction) ? '#' : partialFace(direction) != null ? '~' : '.');
		}
		return builder.append(']').toString();
	}
}
