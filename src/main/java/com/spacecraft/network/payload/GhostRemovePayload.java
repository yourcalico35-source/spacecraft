package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Disparition d'un fantôme (P6c, étape 12) : vaisseau ({@link #SHIP}) ou joueur ({@link #PLAYER}) d'UUID donné.
 * <ul>
 *   <li>{@link #GONE} : sorti de la bande, de portée, retiré, déconnecté, devenu invisible : le client l'efface tout de suite ;</li>
 *   <li>{@link #ENTERED} : il est désormais dans le niveau de l'observateur (passage de tranche de l'un ou de l'autre) : le
 *       client le garde dessiné jusqu'à l'arrivée de la vraie entité (au plus {@code GhostSettings#CLIENT_AWAIT_REAL_TICKS}),
 *       qui reprend son maillage et sa file de poses.</li>
 * </ul>
 */
public record GhostRemovePayload(UUID id, byte kind, byte reason) implements CustomPacketPayload {
	public static final Type<GhostRemovePayload> TYPE = new Type<>(SpaceCraft.id("ghost_remove"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostRemovePayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> {
			buf.writeUUID(payload.id);
			buf.writeByte(payload.kind);
			buf.writeByte(payload.reason);
		},
		buf -> new GhostRemovePayload(buf.readUUID(), buf.readByte(), buf.readByte()));

	public static final byte SHIP = 0;
	public static final byte PLAYER = 1;
	public static final byte GONE = 0;
	public static final byte ENTERED = 1;
	public static final int ENCODED_SIZE = 18;

	@Override
	public Type<GhostRemovePayload> type() {
		return TYPE;
	}
}
