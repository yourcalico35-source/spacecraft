package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.ShutterShapes;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (docs/BLOCK_SOUNDS_DESIGN.md §7) : le rideau du caisson {@code pos} part vers l'avancement {@code target} (en
 * quarts de case), à un pas toutes les {@code stepTicks} ticks. Il remplace le paquet de son d'avant, un par groupe et par mouvement :
 * le client enchaîne départ, course et arrivée en suivant le rideau lui-même. {@code shipId} : identifiant d'entité du vaisseau, ou
 * {@link #WORLD} (position monde).
 */
public record ShutterMovePayload(int shipId, BlockPos pos, int target, int stepTicks) implements CustomPacketPayload {
	public static final int WORLD = -1;
	/** Avancement d'un rideau entièrement déroulé à sa longueur maximale. */
	public static final int MAX_TARGET = HangarShutterBlock.MAX_LENGTH * ShutterShapes.QUARTERS;
	/** Pas au-delà duquel l'enchaînement n'a plus de sens (réglage du serveur). */
	public static final int MAX_STEP_TICKS = 1200;
	public static final Type<ShutterMovePayload> TYPE = new Type<>(SpaceCraft.id("shutter_move"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShutterMovePayload> CODEC = CustomPacketPayload.codec(ShutterMovePayload::write,
		ShutterMovePayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId + 1);
		buf.writeBlockPos(pos);
		buf.writeVarInt(target);
		buf.writeVarInt(Math.clamp(stepTicks, 1, MAX_STEP_TICKS));
	}

	private static ShutterMovePayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt() - 1;
		BlockPos pos = buf.readBlockPos();
		int target = buf.readVarInt();
		int stepTicks = buf.readVarInt();
		if (target < 0 || target > MAX_TARGET || stepTicks < 1 || stepTicks > MAX_STEP_TICKS) {
			throw new DecoderException("Course de rideau invalide : " + target + " quarts, pas de " + stepTicks + " ticks");
		}
		return new ShutterMovePayload(shipId, pos, target, stepTicks);
	}

	@Override
	public Type<ShutterMovePayload> type() {
		return TYPE;
	}
}
