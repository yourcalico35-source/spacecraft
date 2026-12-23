package com.spacecraft.paint;

import com.mojang.serialization.Codec;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;

/**
 * Finitions de la peinture (docs/PAINT_DESIGN.md), reprises de SC Painter de g0shtj0sh (licence MIT, {@code LICENSE_SC_PAINTER}).
 * <b>L'ordre est sauvegardé</b> (rang dans la valeur de peinture, {@link Paint}) : ajouter à la fin, ne jamais déplacer ni retirer ; 32
 * au plus. Même ordre que dans SC Painter, pour relire ses mondes.
 */
public enum PaintFinish implements StringRepresentable {
	/** Les textures du bloc, teintées. */
	STANDARD(false, 0),
	MATTE(true, 0),
	SATIN(true, 0),
	GLOSSY(true, 0),
	BRUSHED(true, 0),
	CHROME(true, 0),
	POLISHED(true, 0),
	CARBON(false, 0),
	RUBBER(false, 0),
	CERAMIC(false, 0),
	ANODIZED(true, 0),
	PEARL(true, 0),
	RUST(true, 0),
	CAMOUFLAGE(false, 0),
	HAZARD(false, 0),
	/** Brille dans le noir (n'éclaire pas les blocs autour). */
	NEON(true, 15);

	public static final Codec<PaintFinish> CODEC = StringRepresentable.fromEnum(PaintFinish::values);
	private static final PaintFinish[] VALUES = values();

	private final String id = name().toLowerCase(Locale.ROOT);
	private final boolean framed;
	private final int emission;

	PaintFinish(boolean framed, int emission) {
		this.framed = framed;
		this.emission = emission;
	}

	/** Finition de rang {@code index}, ou {@link #STANDARD} si le rang est inconnu (sauvegarde d'une version plus récente). */
	public static PaintFinish byIndex(int index) {
		return index >= 0 && index < VALUES.length ? VALUES[index] : STANDARD;
	}

	/** A des bordures, qui s'effacent entre blocs peints pareil ; sinon son motif couvre tout. */
	public boolean framed() {
		return framed;
	}

	/** Lumière propre au rendu (0 à 15). */
	public int emission() {
		return emission;
	}

	public Component displayName() {
		return Component.translatable("paint.spacecraft.finish." + id);
	}

	@Override
	public String getSerializedName() {
		return id;
	}
}
