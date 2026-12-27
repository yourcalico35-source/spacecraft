package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.Item;

/**
 * Serveur vers client (P8_DESIGN §5.7 bis) : le connecteur {@code pos} vient de détruire des objets en mode Éjecter ; le client en montre
 * {@code pieces}, pris parmi {@code kinds} à tour de rôle, qui sortent du port. Ce n'est qu'une image : aucune quantité réelle, aucun
 * composant d'objet. {@code shipId} : identifiant d'entité du vaisseau, ou {@link #WORLD} (position monde).
 */
public record ConnectorEjectPayload(int shipId, BlockPos pos, List<Item> kinds, int pieces) implements CustomPacketPayload {
	public static final int WORLD = -1;
	/** Sortes d'objets montrées au plus par paquet. */
	public static final int MAX_KINDS = 4;
	/** Objets montrés au plus par paquet, quel que soit le débit. */
	public static final int MAX_PIECES = 5;
	/** Portée (blocs) au-delà de laquelle le paquet n'est pas envoyé. */
	public static final double RANGE = 64.0;
	public static final Type<ConnectorEjectPayload> TYPE = new Type<>(SpaceCraft.id("connector_eject"));
	private static final StreamCodec<RegistryFriendlyByteBuf, List<Item>> KINDS_CODEC = ByteBufCodecs.registry(Registries.ITEM)
		.apply(ByteBufCodecs.list(MAX_KINDS));
	public static final StreamCodec<RegistryFriendlyByteBuf, ConnectorEjectPayload> CODEC = CustomPacketPayload.codec(ConnectorEjectPayload::write,
		ConnectorEjectPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId + 1);
		buf.writeBlockPos(pos);
		KINDS_CODEC.encode(buf, kinds);
		buf.writeVarInt(pieces);
	}

	private static ConnectorEjectPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt() - 1;
		BlockPos pos = buf.readBlockPos();
		List<Item> kinds = List.copyOf(KINDS_CODEC.decode(buf));
		int pieces = buf.readVarInt();
		if (kinds.isEmpty() || pieces < 1 || pieces > MAX_PIECES) {
			throw new DecoderException("Éjection invalide : " + kinds.size() + " sortes, " + pieces + " objets");
		}
		return new ConnectorEjectPayload(shipId, pos, kinds, pieces);
	}

	@Override
	public Type<ConnectorEjectPayload> type() {
		return TYPE;
	}
}
