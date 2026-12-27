package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers client (P9_DESIGN §9.9, §12) : aperçu 3D du plan posé dans une case du conteneur ouvert du joueur, affiché dans un
 * panneau à droite de sa fenêtre tant que ce conteneur ({@code containerId}) reste ouvert. Envoyé seulement par
 * {@code BlueprintMarketApi#showPreview}, depuis un code serveur de confiance (hôtel des ventes, commande d'opérateur) ; le client
 * ne demande jamais rien : aucun paquet ne va dans l'autre sens.
 *
 * <p>Format : entier variable {@code containerId}, UUID du plan, nom ({@link BlueprintData#NAME_MAX} caractères au plus), entier
 * variable {@code blocks}, octet {@code status}, booléen « contenu présent », puis les octets réseau du plan
 * ({@link BlueprintData#networkBytes}, lus par {@link BlueprintData#read}). Le contenu est présent pour {@link Status#OK} et
 * absent pour les autres statuts ; un paquet qui ne le respecte pas est refusé au décodage. Grand paquet ({@code registerLarge},
 * {@value #MAX_SIZE} octets au plus, comme {@link BlueprintContentsPayload#MAX_SIZE}) ; un plan qui n'y tiendrait pas n'est pas
 * envoyé ({@link Status#UNUSABLE}, {@code BlueprintPreviewService}).
 */
public record BlueprintPreviewShowPayload(int containerId, UUID planId, String name, int blocks, Status status,
	@Nullable BlueprintData contents) implements CustomPacketPayload {
	/** Ce que le panneau affiche. */
	public enum Status {
		/** Contenu joint : maquette 3D. */
		OK,
		/** Plan introuvable sur le serveur. */
		NOT_FOUND,
		/** Plan trop grand pour les réglages du serveur. */
		UNUSABLE,
		/** Débit de l'aperçu épuisé pour ce joueur : réessayer dans un instant. */
		BUSY
	}

	public static final int MAX_SIZE = 8 << 20;
	/** Canal renommé avec celui de {@link BlueprintContentsPayload} : les octets du plan sont les mêmes. */
	public static final Type<BlueprintPreviewShowPayload> TYPE = new Type<>(SpaceCraft.id("blueprint_preview_show_v2"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintPreviewShowPayload> CODEC = CustomPacketPayload.codec(
		BlueprintPreviewShowPayload::write, BlueprintPreviewShowPayload::read);

	private static final Status[] STATUSES = Status.values();

	public BlueprintPreviewShowPayload {
		if ((status == Status.OK) != (contents != null)) {
			throw new IllegalArgumentException("Contenu " + (contents == null ? "absent" : "présent") + " pour le statut " + status);
		}
		name = name.length() > BlueprintData.NAME_MAX ? name.substring(0, BlueprintData.NAME_MAX) : name;
		blocks = Math.max(0, blocks);
	}

	/** Le contenu de ce plan tient-il dans le paquet ({@link #MAX_SIZE}, moins une marge pour l'en-tête et le nom) ? */
	public static boolean fits(BlueprintData data) {
		return data.networkBytes().length + 1024L <= MAX_SIZE;
	}

	/** Aperçu du plan {@code data} : statut {@link Status#OK}, contenu joint. */
	public static BlueprintPreviewShowPayload ok(int containerId, BlueprintData data) {
		return new BlueprintPreviewShowPayload(containerId, data.id(), data.name(), data.totalBlockCount(), Status.OK, data);
	}

	/** Aperçu indisponible (statut autre que {@link Status#OK}), sans contenu. */
	public static BlueprintPreviewShowPayload unavailable(int containerId, UUID planId, String name, int blocks, Status status) {
		return new BlueprintPreviewShowPayload(containerId, planId, name, blocks, status, null);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(containerId);
		buf.writeUUID(planId);
		buf.writeUtf(name, BlueprintData.NAME_MAX * 4);
		buf.writeVarInt(blocks);
		buf.writeByte(status.ordinal());
		buf.writeBoolean(contents != null);
		if (contents != null) {
			buf.writeBytes(contents.networkBytes());
		}
	}

	private static BlueprintPreviewShowPayload read(RegistryFriendlyByteBuf buf) {
		int containerId = buf.readVarInt();
		UUID planId = buf.readUUID();
		String name = buf.readUtf(BlueprintData.NAME_MAX * 4);
		int blocks = buf.readVarInt();
		int ordinal = buf.readByte();
		if (ordinal < 0 || ordinal >= STATUSES.length) {
			throw new DecoderException("Statut d'aperçu inconnu : " + ordinal);
		}
		Status status = STATUSES[ordinal];
		boolean hasContents = buf.readBoolean();
		if (hasContents != (status == Status.OK)) {
			throw new DecoderException("Contenu " + (hasContents ? "présent" : "absent") + " pour le statut " + status);
		}
		BlueprintData contents = hasContents ? BlueprintData.read(buf) : null;
		if (contents != null && !contents.id().equals(planId)) {
			throw new DecoderException("Contenu d'un autre plan : " + contents.id() + " au lieu de " + planId);
		}
		return new BlueprintPreviewShowPayload(containerId, planId, name, blocks, status, contents);
	}

	@Override
	public Type<BlueprintPreviewShowPayload> type() {
		return TYPE;
	}
}
