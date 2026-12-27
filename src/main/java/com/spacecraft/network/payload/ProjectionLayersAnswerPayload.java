package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.ByIdMap;

/**
 * Serveur vers client (P9_DESIGN §9.11) : réponse à la demande {@code sequence} ({@link ProjectionLayersRequestPayload}), une par
 * demande, après l'éventuel {@link ProjectionPayload} qui porte le nouveau réglage à tous.
 */
public record ProjectionLayersAnswerPayload(int sequence, Verdict verdict) implements CustomPacketPayload {
	public enum Verdict {
		/** Le client revient aux couches du serveur, qu'il connaît déjà ; le motif est dans la barre d'action. */
		REFUSED,
		ACCEPTED,
		/** Débit épuisé, rien d'autre de vérifié et rien d'annoncé : le client garde son choix et le redemande plus tard. */
		LATER
	}

	public static final Type<ProjectionLayersAnswerPayload> TYPE = new Type<>(SpaceCraft.id("projection_layers_answer"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ProjectionLayersAnswerPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ProjectionLayersAnswerPayload::sequence,
		ByteBufCodecs.idMapper(ByIdMap.continuous(Verdict::ordinal, Verdict.values(), ByIdMap.OutOfBoundsStrategy.ZERO), Verdict::ordinal),
		ProjectionLayersAnswerPayload::verdict,
		ProjectionLayersAnswerPayload::new);

	@Override
	public Type<ProjectionLayersAnswerPayload> type() {
		return TYPE;
	}
}
