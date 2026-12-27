package com.spacecraft.pressure;

import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Étanchéité d'un état de bloc, face par face (P7_DESIGN §3.1). Immuable et canonique : {@link Airtightness} n'en crée
 * qu'une instance par combinaison (masque, demi-faces), si bien que deux états de même étanchéité (jauge d'une
 * batterie, torche posée) ont le <b>même</b> profil et qu'un changement de bloc entre eux ne recalcule aucune pièce.
 *
 * <ul>
 *   <li>{@link #sealed(Direction)} : la face est entièrement fermée ;</li>
 *   <li>{@link #wall()} : les six faces le sont, la case n'appartient jamais à une pièce ;</li>
 *   <li>{@link #partialFace(Direction)} : partie pleine de la face quand elle n'est ni vide ni entière (dalle, escalier, flanc
 *       d'une pente d'armure), utilisée seulement par le test d'union avec la demi-face voisine.</li>
 * </ul>
 */
public final class AirtightProfile {
	public static final int ALL_FACES = 0b111111;
	/** Aucune face étanche : air, torche, squelette. */
	public static final AirtightProfile EMPTY = new AirtightProfile(0, null);
	/** Six faces étanches : bloc plein. */
	public static final AirtightProfile WALL = new AirtightProfile(ALL_FACES, null);

	private final int sealedMask;
	private final AirtightFace @Nullable [] partialFaces;

	AirtightProfile(int sealedMask, AirtightFace @Nullable [] partialFaces) {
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

	/** Partie pleine d'une face ni vide ni entière, ou null. */
	public @Nullable AirtightFace partialFace(Direction direction) {
		return partialFaces == null ? null : partialFaces[direction.get3DDataValue()];
	}

	/** Clé d'internement : masque et demi-faces (internées par contenu, {@link AirtightFace}). */
	record Key(int sealedMask, @Nullable List<AirtightFace> faces) {
		static Key of(int sealedMask, AirtightFace @Nullable [] faces) {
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
