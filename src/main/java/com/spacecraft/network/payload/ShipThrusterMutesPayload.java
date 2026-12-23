package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.ship.control.ShipController;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMaps;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers les joueurs qui suivent un vaisseau (THRUSTER_EFFECTS_DESIGN §3.2) : ses propulseurs muets, qui ne poussent pas malgré
 * la commande de leur groupe (arrêtés, non fonctionnels, réglés à 0 %, à hydrogène sans carburant), et ses propulseurs bridés, qui
 * n'en suivent qu'une part (limite de puissance de 1 à 99 %), repérés par la position locale de leur case principale
 * ({@code BlockPos#asLong}). Envoyé au début du suivi et à chaque changement de l'un des deux ensembles ; les listes remplacent les
 * précédentes. Fil : {@code varint shipId}, {@code varint n} (au plus {@link ShipController#MAX_MUTES}), {@code n} longs, puis
 * {@code varint m} (même borne), {@code m} fois un long et un octet (limite en %). Un paquet hors bornes est lu vide
 * ({@link #valid()} faux).
 */
public record ShipThrusterMutesPayload(int shipId, long[] positions, Long2ByteMap limits, boolean valid) implements CustomPacketPayload {
	public static final Type<ShipThrusterMutesPayload> TYPE = new Type<>(SpaceCraft.id("ship_thruster_mutes"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipThrusterMutesPayload> CODEC = CustomPacketPayload.codec(
		ShipThrusterMutesPayload::write, ShipThrusterMutesPayload::read);

	public ShipThrusterMutesPayload(int shipId, long[] positions, Long2ByteMap limits) {
		this(shipId, positions, limits, positions.length <= ShipController.MAX_MUTES && limits.size() <= ShipController.MAX_MUTES);
	}

	/** Des muets, aucun propulseur bridé. */
	public ShipThrusterMutesPayload(int shipId, long[] positions) {
		this(shipId, positions, Long2ByteMaps.EMPTY_MAP);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		int n = valid ? positions.length : 0;
		buf.writeVarInt(n);
		for (int i = 0; i < n; i++) {
			buf.writeLong(positions[i]);
		}
		buf.writeVarInt(valid ? limits.size() : 0);
		if (valid) {
			for (Long2ByteMap.Entry entry : limits.long2ByteEntrySet()) {
				buf.writeLong(entry.getLongKey());
				buf.writeByte(entry.getByteValue());
			}
		}
	}

	private static ShipThrusterMutesPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		int n = buf.readVarInt();
		if (n < 0 || n > ShipController.MAX_MUTES) {
			return invalid(buf, shipId);
		}
		long[] positions = new long[n];
		for (int i = 0; i < n; i++) {
			positions[i] = buf.readLong();
		}
		int m = buf.readVarInt();
		if (m < 0 || m > ShipController.MAX_MUTES) {
			return invalid(buf, shipId);
		}
		if (m == 0) {
			return new ShipThrusterMutesPayload(shipId, positions);
		}
		Long2ByteMap limits = new Long2ByteOpenHashMap(m);
		for (int i = 0; i < m; i++) {
			long pos = buf.readLong();
			byte percent = buf.readByte();
			if (percent <= 0 || percent >= ThrusterBlockEntity.FULL_POWER_PCT) {
				return invalid(buf, shipId);
			}
			limits.put(pos, percent);
		}
		return new ShipThrusterMutesPayload(shipId, positions, limits);
	}

	/** Paquet hors bornes : le reste du tampon est sauté, rien n'est retenu. */
	private static ShipThrusterMutesPayload invalid(RegistryFriendlyByteBuf buf, int shipId) {
		buf.skipBytes(buf.readableBytes());
		return new ShipThrusterMutesPayload(shipId, new long[0], Long2ByteMaps.EMPTY_MAP, false);
	}

	@Override
	public Type<ShipThrusterMutesPayload> type() {
		return TYPE;
	}
}
