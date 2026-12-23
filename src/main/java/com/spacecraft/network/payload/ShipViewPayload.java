package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur, à chaque tick où le joueur n'est pas attaché (et au tick d'un détachement), juste avant le paquet de position
 * vanilla : la pose que le client voit de chaque vaisseau proche (au plus {@link #MAX_ENTRIES}, les plus proches), décrite de quoi la
 * reconstruire exactement ({@code PoseTimeline}, septième passage) : son tick effectif (tick serveur fractionnaire, comme
 * {@link ShipLocalMovePayload#poseTick}), sa durée d'extrapolation depuis l'instantané du tick {@code poseTick − extrapolation} (0 :
 * interpolée ou tenue) et le compte des recalages d'horloge en arrière du vaisseau. Le serveur rejoue à cette pose la physique du
 * client face aux coques en mouvement (poussée, pas sans nouveau contact : {@code HullGuard}, audit du 2026-12-05, 1.H2) ; sans
 * elle, l'erreur d'estimation de l'horloge du client décalerait les coques rapides de plusieurs blocs. Tout est borné côté
 * serveur ; un nombre non fini déconnecte, comme vanilla ; plus de {@link #MAX_ENTRIES} entrées rendent le paquet illisible
 * (déconnexion).
 */
public record ShipViewPayload(List<Entry> entries) implements CustomPacketPayload {
	public static final Type<ShipViewPayload> TYPE = new Type<>(SpaceCraft.id("ship_view"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipViewPayload> CODEC = CustomPacketPayload.codec(ShipViewPayload::write,
		ShipViewPayload::read);
	/** Entrées au plus sur le réseau (au-delà, le paquet est illisible). */
	public static final int MAX_ENTRIES = 8;

	/**
	 * Vaisseau (identifiant d'entité) et pose que le client en voit : tick effectif, durée d'extrapolation (ticks, 0 : interpolée ou
	 * tenue), recalages d'horloge en arrière (modulo 256).
	 */
	public record Entry(int shipId, double poseTick, double extrapolation, int resyncs) {
		/** Pose interpolée (ou tenue) au tick {@code poseTick}, aucun recalage. */
		public Entry(int shipId, double poseTick) {
			this(shipId, poseTick, 0.0, 0);
		}
	}

	public ShipViewPayload {
		entries = List.copyOf(entries);
	}

	/** Tous les ticks et durées sont finis (sinon le serveur déconnecte). */
	public boolean isFinite() {
		for (Entry entry : entries) {
			if (!Double.isFinite(entry.poseTick()) || !Double.isFinite(entry.extrapolation())) {
				return false;
			}
		}
		return true;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeVarInt(entry.shipId());
			buf.writeDouble(entry.poseTick());
			buf.writeDouble(entry.extrapolation());
			buf.writeByte(entry.resyncs());
		}
	}

	private static ShipViewPayload read(RegistryFriendlyByteBuf buf) {
		int size = buf.readVarInt();
		if (size < 0 || size > MAX_ENTRIES) {
			throw new DecoderException("Vue de vaisseaux : " + size + " entrées (au plus " + MAX_ENTRIES + ")");
		}
		List<Entry> entries = new ArrayList<>(size);
		for (int i = 0; i < size; i++) {
			entries.add(new Entry(buf.readVarInt(), buf.readDouble(), buf.readDouble(), buf.readUnsignedByte()));
		}
		return new ShipViewPayload(entries);
	}

	@Override
	public Type<ShipViewPayload> type() {
		return TYPE;
	}
}
