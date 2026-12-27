package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.ProjectionLayers;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur (P9_DESIGN §9.11) : couches à montrer, pour tous, sur la projection du projecteur {@code projector} du vaisseau
 * {@code shipId} ({@link ProjectionPayload#WORLD} : monde), dont le client connaît le plan {@code planId}. {@code sequence} : numéro
 * rendu par la réponse ({@link ProjectionLayersAnswerPayload}). Rien n'est cru sur parole ({@code ProjectionLayersService}).
 */
public record ProjectionLayersRequestPayload(int shipId, BlockPos projector, UUID planId, ProjectionLayers layers, int sequence)
	implements CustomPacketPayload {
	public static final Type<ProjectionLayersRequestPayload> TYPE = new Type<>(SpaceCraft.id("projection_layers_request"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ProjectionLayersRequestPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ProjectionLayersRequestPayload::shipId,
		BlockPos.STREAM_CODEC, ProjectionLayersRequestPayload::projector,
		UUIDUtil.STREAM_CODEC, ProjectionLayersRequestPayload::planId,
		ProjectionLayers.STREAM_CODEC, ProjectionLayersRequestPayload::layers,
		ByteBufCodecs.VAR_INT, ProjectionLayersRequestPayload::sequence,
		ProjectionLayersRequestPayload::new);

	@Override
	public Type<ProjectionLayersRequestPayload> type() {
		return TYPE;
	}
}
