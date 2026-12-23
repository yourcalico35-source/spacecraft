package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintFiles;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;

/**
 * Client vers serveur (bibliothèque côté client, 2026-12-05) : un plan du PC du joueur, au format du fichier (NBT compressé), et sa
 * cible : le plan vierge tenu dans une main ({@link Target.Hand}) ou le projecteur dont l'écran est ouvert ({@link Target.Projector}).
 * Grand paquet ({@code registerLarge}, découpé par Fabric au-delà de 32 Kio), octets bornés à {@link BlueprintFiles#TRANSFER_MAX_BYTES}.
 * Le serveur ({@code BlueprintTransfer#onUpload}) vérifie la cible, le débit et la charge avant de décoder, décode hors de son fil
 * avec les bornes du disque, ignore l'identifiant du plan reçu (il en dérive un, {@code BlueprintIds}) et revérifie tout au retour.
 */
public record BlueprintUploadPayload(Target target, byte[] bytes) implements CustomPacketPayload {
	/** Où va le plan envoyé. */
	public sealed interface Target {
		/** Le plan vierge tenu dans cette main devient le plan écrit (un seul de la pile). */
		record Hand(InteractionHand hand) implements Target {
		}

		/** Le projecteur de l'écran ouvert sous ce numéro de menu charge le plan. */
		record Projector(int containerId) implements Target {
		}
	}

	/** Taille maximale du paquet : les octets du plan, leur longueur et la cible. */
	public static final int MAX_SIZE = BlueprintFiles.TRANSFER_MAX_BYTES + 16;
	public static final Type<BlueprintUploadPayload> TYPE = new Type<>(SpaceCraft.id("blueprint_upload"));
	private static final StreamCodec<ByteBuf, byte[]> BYTES = ByteBufCodecs.byteArray(BlueprintFiles.TRANSFER_MAX_BYTES);
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintUploadPayload> CODEC = CustomPacketPayload.codec(BlueprintUploadPayload::write,
		BlueprintUploadPayload::read);
	private static final byte HAND = 0;
	private static final byte PROJECTOR = 1;

	private void write(RegistryFriendlyByteBuf buf) {
		switch (target) {
			case Target.Hand hand -> {
				buf.writeByte(HAND);
				buf.writeByte(hand.hand().ordinal());
			}
			case Target.Projector projector -> {
				buf.writeByte(PROJECTOR);
				buf.writeVarInt(projector.containerId());
			}
		}
		BYTES.encode(buf, bytes);
	}

	private static BlueprintUploadPayload read(RegistryFriendlyByteBuf buf) {
		byte kind = buf.readByte();
		Target target = switch (kind) {
			case HAND -> {
				int hand = buf.readByte();
				if (hand < 0 || hand >= InteractionHand.values().length) {
					throw new DecoderException("Main inconnue : " + hand);
				}
				yield new Target.Hand(InteractionHand.values()[hand]);
			}
			case PROJECTOR -> new Target.Projector(buf.readVarInt());
			default -> throw new DecoderException("Cible d'envoi de plan inconnue : " + kind);
		};
		return new BlueprintUploadPayload(target, BYTES.decode(buf));
	}

	@Override
	public Type<BlueprintUploadPayload> type() {
		return TYPE;
	}
}
