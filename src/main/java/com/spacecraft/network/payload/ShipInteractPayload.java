package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;

/**
 * Client vers serveur : action sur un bloc de vaisseau visé (plus proche que la cible vanilla) — utiliser, poser un bloc
 * contre lui, commencer, finir ou abandonner sa casse. Positions dans le repère local du vaisseau ; {@code poseTick}
 * date la pose que voyait le client (portée d'un joueur non attaché). Tout est revalidé par le serveur (vaisseau,
 * portée, bloc, droits, durée de casse).
 *
 * <p>Version 2 (P3) : ajoute l'action et la date de pose à la version du pilotage (clic droit seul).
 */
public record ShipInteractPayload(int shipId, double poseTick, BlockPos localPos, Direction face, Vec3 localHit, InteractionHand hand, Action action)
		implements CustomPacketPayload {
	public static final Type<ShipInteractPayload> TYPE = new Type<>(SpaceCraft.id("ship_interact"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipInteractPayload> CODEC = CustomPacketPayload.codec(
		ShipInteractPayload::write, ShipInteractPayload::read);

	public enum Action {
		/** Clic droit sur un bloc interactif (machine, poste, porte). */
		USE,
		/** Pose du bloc tenu contre la face visée. */
		PLACE,
		START_BREAK,
		STOP_BREAK,
		ABORT_BREAK
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeDouble(poseTick);
		buf.writeBlockPos(localPos);
		buf.writeEnum(face);
		buf.writeFloat((float) localHit.x);
		buf.writeFloat((float) localHit.y);
		buf.writeFloat((float) localHit.z);
		buf.writeEnum(hand);
		buf.writeEnum(action);
	}

	private static ShipInteractPayload read(RegistryFriendlyByteBuf buf) {
		return new ShipInteractPayload(buf.readVarInt(), buf.readDouble(), buf.readBlockPos(), buf.readEnum(Direction.class),
			new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat()), buf.readEnum(InteractionHand.class), buf.readEnum(Action.class));
	}

	@Override
	public Type<ShipInteractPayload> type() {
		return TYPE;
	}
}
