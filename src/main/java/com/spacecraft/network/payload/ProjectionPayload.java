package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.math.AxisRotation;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Serveur vers client (P9_DESIGN §9.4, §12) : projection d'un projecteur à moins de {@code BlueprintSettings#hologramRange}
 * blocs du joueur, ou son retrait ({@code remove}). Clé : vaisseau porteur ({@code shipId}, identifiant d'entité ;
 * {@link #WORLD} pour une grille du monde) et position de grille du projecteur ; dimension (le client ne dessine que celles
 * de son niveau). Placement : plan {@code planId} (contenu reçu par {@code BlueprintContentsPayload}), origine de grille,
 * rotation (rang dans les 24) et ancre du plan. Envoyé quand la projection apparaît ou change, jamais à chaque tick.
 *
 * <p>{@code tick} : tick du serveur de l'envoi, temps du délai de grâce de la table des plans du client ({@code PlanCache#retain}),
 * pour qu'elle reste identique à sa copie côté serveur (audit de sécurité du 2026-12-05, 5.M1).
 */
public record ProjectionPayload(int shipId, BlockPos projector, Identifier dimension, boolean remove, UUID planId, BlockPos origin, int rotation,
	BlockPos anchor, long tick) implements CustomPacketPayload {
	public static final int WORLD = -1;
	/**
	 * Canal renommé quand le format change (ancre en entiers variables, puis tick du serveur, 2026-12-05) : le serveur n'envoie qu'aux
	 * clients qui ont déclaré ce canal ({@code ServerPlayNetworking#canSend}, {@code ProjectionSync}), si bien qu'un client d'une autre
	 * version ne reçoit pas de projection au lieu d'être déconnecté par un paquet qu'il décoderait mal.
	 */
	public static final Type<ProjectionPayload> TYPE = new Type<>(SpaceCraft.id("projection_v3"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ProjectionPayload> CODEC = CustomPacketPayload.codec(ProjectionPayload::write,
		ProjectionPayload::read);
	private static final UUID NONE = new UUID(0L, 0L);

	/** Retrait de la projection du projecteur. */
	public static ProjectionPayload removal(int shipId, BlockPos projector, Identifier dimension, long tick) {
		return new ProjectionPayload(shipId, projector, dimension, true, NONE, BlockPos.ZERO, 0, BlockPos.ZERO, tick);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeBlockPos(projector);
		buf.writeIdentifier(dimension);
		buf.writeVarLong(tick);
		buf.writeBoolean(remove);
		if (!remove) {
			buf.writeUUID(planId);
			buf.writeBlockPos(origin);
			buf.writeByte(rotation);
			// Ancre en entiers variables : writeBlockPos tronquerait une ancre haute (12 bits en y).
			buf.writeVarInt(anchor.getX());
			buf.writeVarInt(anchor.getY());
			buf.writeVarInt(anchor.getZ());
		}
	}

	private static ProjectionPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		BlockPos projector = buf.readBlockPos();
		Identifier dimension = buf.readIdentifier();
		long tick = buf.readVarLong();
		if (buf.readBoolean()) {
			return removal(shipId, projector, dimension, tick);
		}
		UUID planId = buf.readUUID();
		BlockPos origin = buf.readBlockPos();
		int rotation = buf.readByte();
		BlockPos anchor = new BlockPos(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
		return new ProjectionPayload(shipId, projector, dimension, false, planId, origin,
			rotation >= 0 && rotation < AxisRotation.ALL.size() ? rotation : 0, anchor, tick);
	}

	@Override
	public Type<ProjectionPayload> type() {
		return TYPE;
	}
}
