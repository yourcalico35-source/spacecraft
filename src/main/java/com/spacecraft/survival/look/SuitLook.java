package com.spacecraft.survival.look;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * Apparence complète de la combinaison d'un joueur (docs/SUIT_LOOK_DESIGN.md) : purement visuelle, elle ne change ni l'armure, ni les
 * réserves, ni la masse. Toujours valide : le constructeur corrige ce qui vient du disque ou du réseau (modèle inconnu, couleur hors
 * bornes, accessoire de trop).
 *
 * @param enabled     la tenue se voit ; sinon le joueur garde l'apparence de Minecraft
 * @param pieces      une pièce par {@link SuitSlot}, dans l'ordre
 * @param accessories un bit par accessoire porté, {@link #MAX_ACCESSORIES} au plus ; ils partagent la peinture de {@link SuitSlot#ACCESSORY}
 * @param lights      couleur des voyants et des flammes (0xRRGGBB)
 */
public record SuitLook(boolean enabled, List<PieceLook> pieces, VisorLook visor, int accessories, int lights, Marking marking) {
	/**
	 * Accessoires portés à la fois : borne du quota de polygones d'une tenue (docs/models/GUIDE_STYLE.md §8.1, {@code SuitQuadBudgetTest}).
	 */
	public static final int MAX_ACCESSORIES = 4;
	public static final int DEFAULT_LIGHTS = 0xBDF3FF;
	/** Tenue de la version 0.1 de l'addon : un seul accessoire, dont le numéro était le choix de la pièce (0 = aucun). */
	private static final int FROM_PIECE = -1;
	public static final SuitLook DEFAULT = new SuitLook(false, List.of(), new VisorLook(VisorLook.Type.CLEAR, 0xF2A900, 55), 0, DEFAULT_LIGHTS,
		Marking.NONE);

	/** Mêmes champs que l'addon SpaceCraft Suit, dont les tenues se relisent telles quelles ({@link LegacySuit}). */
	public static final Codec<SuitLook> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.BOOL.fieldOf("enabled").forGetter(SuitLook::enabled),
		PieceLook.CODEC.listOf().fieldOf("pieces").forGetter(SuitLook::pieces),
		VisorLook.CODEC.fieldOf("visor").forGetter(SuitLook::visor),
		Codec.INT.optionalFieldOf("accessories", FROM_PIECE).forGetter(SuitLook::accessories),
		Codec.INT.optionalFieldOf("lights", DEFAULT_LIGHTS).forGetter(SuitLook::lights),
		Marking.CODEC.optionalFieldOf("marking", Marking.NONE).forGetter(SuitLook::marking)
	).apply(i, SuitLook::new));
	public static final StreamCodec<FriendlyByteBuf, SuitLook> STREAM_CODEC = StreamCodec.of(SuitLook::write, SuitLook::read);
	/** Octets d'une tenue sur le réseau, au plus : 1 + 10 pièces de 8 + 13 (vitre, accessoires, voyants, marquage) + texte de 10 caractères. */
	public static final int MAX_ENCODED_SIZE = 1 + 10 * 8 + 5 + 2 + 3 + 5 + 1 + Marking.MAX_LENGTH * 4;

	public SuitLook {
		if (accessories == FROM_PIECE) {
			int slot = SuitSlot.ACCESSORY.ordinal();
			int old = slot < pieces.size() ? pieces.get(slot).choice() : 0;
			accessories = old > 0 && old <= SuitSlot.ACCESSORY.models() ? 1 << old - 1 : 0;
		}
		accessories = firstAccessories(accessories & (1 << SuitSlot.ACCESSORY.models()) - 1);
		lights &= 0xFFFFFF;
		List<PieceLook> valid = new ArrayList<>(SuitSlot.ALL.length);
		for (SuitSlot slot : SuitSlot.ALL) {
			int i = slot.ordinal();
			PieceLook piece = i < pieces.size() ? pieces.get(i).validFor(slot) : defaultPiece(slot);
			valid.add(slot == SuitSlot.ACCESSORY ? piece.withChoice(0) : piece);
		}
		pieces = List.copyOf(valid);
	}

	/** Garde les {@link #MAX_ACCESSORIES} premiers accessoires : c'est ici, donc aussi au serveur, qu'un cinquième est refusé. */
	private static int firstAccessories(int bits) {
		while (Integer.bitCount(bits) > MAX_ACCESSORIES) {
			bits &= ~Integer.highestOneBit(bits);
		}
		return bits;
	}

	private static PieceLook defaultPiece(SuitSlot slot) {
		return new PieceLook(slot == SuitSlot.BACKPACK ? 1 : 0, 0xE8E8E4, 0xE07B1F, Finish.MATTE);
	}

	public PieceLook piece(SuitSlot slot) {
		return pieces.get(slot.ordinal());
	}

	public boolean wears(int accessory) {
		return (accessories & 1 << accessory) != 0;
	}

	/** Reste-t-il une place pour un accessoire de plus ? */
	public boolean hasRoomForAccessory() {
		return Integer.bitCount(accessories) < MAX_ACCESSORIES;
	}

	public SuitLook withEnabled(boolean value) {
		return new SuitLook(value, pieces, visor, accessories, lights, marking);
	}

	public SuitLook withPiece(SuitSlot slot, PieceLook piece) {
		List<PieceLook> copy = new ArrayList<>(pieces);
		copy.set(slot.ordinal(), piece);
		return new SuitLook(enabled, copy, visor, accessories, lights, marking);
	}

	public SuitLook withEveryPiece(UnaryOperator<PieceLook> change) {
		return new SuitLook(enabled, pieces.stream().map(change).toList(), visor, accessories, lights, marking);
	}

	public SuitLook withVisor(VisorLook value) {
		return new SuitLook(enabled, pieces, value, accessories, lights, marking);
	}

	public SuitLook withAccessories(int bits) {
		return new SuitLook(enabled, pieces, visor, bits, lights, marking);
	}

	public SuitLook withLights(int color) {
		return new SuitLook(enabled, pieces, visor, accessories, color, marking);
	}

	public SuitLook withMarking(Marking value) {
		return new SuitLook(enabled, pieces, visor, accessories, lights, value);
	}

	private static void write(FriendlyByteBuf buf, SuitLook look) {
		buf.writeBoolean(look.enabled);
		for (PieceLook piece : look.pieces) {
			buf.writeByte(piece.choice());
			buf.writeMedium(piece.main());
			buf.writeMedium(piece.detail());
			buf.writeByte(piece.finish().ordinal());
		}
		buf.writeByte(look.visor.type().ordinal());
		buf.writeMedium(look.visor.color());
		buf.writeByte(look.visor.opacity());
		buf.writeShort(look.accessories);
		buf.writeMedium(look.lights);
		buf.writeUtf(look.marking.text(), Marking.MAX_LENGTH * 2);
		buf.writeBoolean(look.marking.chest());
		buf.writeBoolean(look.marking.back());
		buf.writeMedium(look.marking.color());
	}

	private static SuitLook read(FriendlyByteBuf buf) {
		boolean enabled = buf.readBoolean();
		List<PieceLook> pieces = new ArrayList<>(SuitSlot.ALL.length);
		for (int i = 0; i < SuitSlot.ALL.length; i++) {
			pieces.add(new PieceLook(buf.readByte(), buf.readUnsignedMedium(), buf.readUnsignedMedium(), Finish.of(buf.readByte())));
		}
		VisorLook visor = VisorLook.of(buf.readByte(), buf.readUnsignedMedium(), buf.readByte());
		int accessories = buf.readUnsignedShort();
		int lights = buf.readUnsignedMedium();
		Marking marking = new Marking(buf.readUtf(Marking.MAX_LENGTH * 2), buf.readBoolean(), buf.readBoolean(), buf.readUnsignedMedium());
		return new SuitLook(enabled, pieces, visor, accessories, lights, marking);
	}
}
