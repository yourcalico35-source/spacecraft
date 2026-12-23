package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : superposition de débogage des pièces (P7_DESIGN §11.2), aux seuls opérateurs abonnés
 * ({@code /spacecraft pressure debug on}). Différentiel : pièces nouvelles ou changées et identifiants retirés, pour un hôte
 * (le monde, ou un vaisseau en coordonnées locales). Au plus {@link #MAX_CELLS} cases par pièce et {@link #MAX_ROOMS}
 * pièces par payload.
 *
 * @param hostId   {@link #WORLD}, ou identifiant d'entité du vaisseau
 * @param clearAll effacer toute la superposition avant d'appliquer ce payload
 * @param removed  identifiants de pièces retirées de cet hôte
 */
public record RoomDebugPayload(int hostId, boolean clearAll, int[] removed, List<RoomView> rooms) implements CustomPacketPayload {
	public static final int WORLD = -1;
	public static final int MAX_CELLS = 4096;
	public static final int MAX_ROOMS = 16;
	public static final int MAX_BREACHES = 16;

	public static final Type<RoomDebugPayload> TYPE = new Type<>(SpaceCraft.id("room_debug"));
	public static final StreamCodec<RegistryFriendlyByteBuf, RoomDebugPayload> CODEC = CustomPacketPayload.codec(RoomDebugPayload::write,
		RoomDebugPayload::read);

	/**
	 * Une pièce vue par la superposition.
	 *
	 * @param status   ordinal de {@code RoomStatus}
	 * @param reason   ordinal de {@code LeakReason}, ou −1
	 * @param level    niveau d'O2 de 0 à 1
	 * @param litres   O2 en litres
	 * @param cells    cases ({@code BlockPos#asLong}), tronquées à {@link #MAX_CELLS}
	 * @param breaches couples (intérieure, extérieure)
	 */
	public record RoomView(int id, int version, byte status, byte reason, float level, double litres, int volume, long[] cells, long[] breaches) {
	}

	/** Effacement complet (abonnement coupé). */
	public static RoomDebugPayload clear() {
		return new RoomDebugPayload(WORLD, true, new int[0], List.of());
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(hostId);
		buf.writeBoolean(clearAll);
		buf.writeVarIntArray(removed);
		buf.writeVarInt(rooms.size());
		for (RoomView room : rooms) {
			buf.writeVarInt(room.id());
			buf.writeVarInt(room.version());
			buf.writeByte(room.status());
			buf.writeByte(room.reason());
			buf.writeFloat(room.level());
			buf.writeDouble(room.litres());
			buf.writeVarInt(room.volume());
			buf.writeLongArray(room.cells());
			buf.writeLongArray(room.breaches());
		}
	}

	private static RoomDebugPayload read(RegistryFriendlyByteBuf buf) {
		int hostId = buf.readVarInt();
		boolean clearAll = buf.readBoolean();
		int[] removed = buf.readVarIntArray(1 << 16);
		int count = Math.min(buf.readVarInt(), MAX_ROOMS);
		List<RoomView> rooms = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			rooms.add(new RoomView(buf.readVarInt(), buf.readVarInt(), buf.readByte(), buf.readByte(), buf.readFloat(), buf.readDouble(), buf.readVarInt(),
				truncate(buf.readLongArray(), MAX_CELLS), truncate(buf.readLongArray(), MAX_BREACHES * 2)));
		}
		return new RoomDebugPayload(hostId, clearAll, removed, List.copyOf(rooms));
	}

	private static long[] truncate(long[] values, int max) {
		return values.length <= max ? values : java.util.Arrays.copyOf(values, max);
	}

	@Override
	public Type<RoomDebugPayload> type() {
		return TYPE;
	}
}
