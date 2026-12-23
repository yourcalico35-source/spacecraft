package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;

/**
 * Client vers serveur : nouvelle sélection de l'outil de construction tenu dans {@code hand} (palette G, pipette à bord,
 * orientation R). {@code facing} : indice de {@code Direction}, ou −1 pour l'orientation automatique ; {@code orientation} :
 * indice de {@code ShapeOrientation} pour une forme d'armure (ARMOR_SHAPES_DESIGN §5.5), ou −1 pour la pose automatique. Le
 * serveur vérifie l'outil, la définition du bloc et les orientations, puis écrit le composant
 * {@code spacecraft:construction_selection}.
 */
public record ConstructionSelectPayload(InteractionHand hand, Identifier block, byte facing, byte orientation) implements CustomPacketPayload {
	public static final byte AUTO = -1;

	public static final Type<ConstructionSelectPayload> TYPE = new Type<>(SpaceCraft.id("construction_select"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ConstructionSelectPayload> CODEC = CustomPacketPayload.codec(
		ConstructionSelectPayload::write, ConstructionSelectPayload::read);

	/** Sélection sans orientation de forme imposée. */
	public ConstructionSelectPayload(InteractionHand hand, Identifier block, byte facing) {
		this(hand, block, facing, AUTO);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeEnum(hand);
		buf.writeIdentifier(block);
		buf.writeByte(facing);
		buf.writeByte(orientation);
	}

	private static ConstructionSelectPayload read(RegistryFriendlyByteBuf buf) {
		return new ConstructionSelectPayload(buf.readEnum(InteractionHand.class), buf.readIdentifier(), buf.readByte(), buf.readByte());
	}

	@Override
	public Type<ConstructionSelectPayload> type() {
		return TYPE;
	}
}
