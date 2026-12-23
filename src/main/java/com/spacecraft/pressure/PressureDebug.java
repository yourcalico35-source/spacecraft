package com.spacecraft.pressure;

import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Superposition de débogage des pièces, côté serveur (P7_DESIGN §11.2) : opérateurs abonnés, toutes les
 * {@link PressureSettings#debugSyncTicks} ticks, pièces du monde à moins de {@link PressureSettings#debugRadius} blocs et
 * pièces des vaisseaux proches ; seulement ce qui a changé (version, statut ou pourcentage) et les retraits. Aucun calcul
 * de pièce côté client. Un abonné qui était opérateur à l'abonnement et perd ce statut (vérifié à chaque envoi) est
 * désabonné et sa superposition effacée ; un joueur abonné par un opérateur ({@code execute as … run spacecraft pressure
 * debug on}) garde la superposition qu'on lui a donnée.
 */
public final class PressureDebug {
	/** Ce qui a été envoyé à un abonné : (hôte, pièce) → (version, pourcentage) ; statut d'opérateur à l'abonnement. */
	private static final class Subscriber {
		final Long2ObjectOpenHashMap<int[]> sent = new Long2ObjectOpenHashMap<>();
		final boolean operator;

		Subscriber(boolean operator) {
			this.operator = operator;
		}
	}

	private static final Map<UUID, Subscriber> SUBSCRIBERS = new ConcurrentHashMap<>();

	private PressureDebug() {
	}

	public static void subscribe(ServerPlayer player) {
		SUBSCRIBERS.putIfAbsent(player.getUUID(), new Subscriber(mayDebug(player)));
	}

	/** Désabonne et efface la superposition du client. */
	public static void unsubscribe(ServerPlayer player) {
		if (SUBSCRIBERS.remove(player.getUUID()) != null && ServerPlayNetworking.canSend(player, RoomDebugPayload.TYPE)) {
			ServerPlayNetworking.send(player, RoomDebugPayload.clear());
		}
	}

	static void clear(MinecraftServer server) {
		SUBSCRIBERS.clear();
	}

	/** Fin du tick du niveau : envoi différentiel aux abonnés présents dans ce niveau. */
	static void tick(ServerLevel level) {
		if (SUBSCRIBERS.isEmpty() || level.getGameTime() % PressureSettings.debugSyncTicks != 0) {
			return;
		}
		for (ServerPlayer player : level.players()) {
			Subscriber subscriber = SUBSCRIBERS.get(player.getUUID());
			if (subscriber == null) {
				continue;
			}
			if (subscriber.operator && !mayDebug(player)) {
				// Statut d'opérateur retiré depuis l'abonnement (deop) : la superposition s'arrête.
				unsubscribe(player);
			} else if (ServerPlayNetworking.canSend(player, RoomDebugPayload.TYPE)) {
				sync(level, player, subscriber);
			}
		}
	}

	/** Droit à la superposition : celui de la commande {@code /spacecraft pressure debug} (maître du jeu). */
	public static boolean mayDebug(ServerPlayer player) {
		return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	/** Le joueur est-il abonné (tests) ? */
	public static boolean isSubscribed(ServerPlayer player) {
		return SUBSCRIBERS.containsKey(player.getUUID());
	}

	private static void sync(ServerLevel level, ServerPlayer player, Subscriber subscriber) {
		double radius = PressureSettings.debugRadius;
		Vec3 eye = player.getEyePosition();
		Int2ObjectOpenHashMap<List<Room>> visible = new Int2ObjectOpenHashMap<>();
		WorldRoomManager world = PressureService.existingWorld(level);
		if (world != null) {
			for (Room room : world.rooms()) {
				if (room.distanceToSqr(eye.x, eye.y, eye.z) <= radius * radius) {
					visible.computeIfAbsent(RoomDebugPayload.WORLD, key -> new ArrayList<>()).add(room);
				}
			}
		}
		AABB around = new AABB(eye, eye).inflate(radius);
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			ShipRoomManager rooms = ship.existingRooms();
			if (rooms != null && !ship.isRemoved() && ship.getWorldBounds().intersects(around)) {
				for (Room room : rooms.rooms()) {
					visible.computeIfAbsent(ship.getId(), key -> new ArrayList<>()).add(room);
				}
			}
		}
		LongOpenHashSet seen = new LongOpenHashSet();
		Int2ObjectOpenHashMap<List<RoomDebugPayload.RoomView>> changed = new Int2ObjectOpenHashMap<>();
		for (Int2ObjectOpenHashMap.Entry<List<Room>> entry : visible.int2ObjectEntrySet()) {
			int host = entry.getIntKey();
			for (Room room : entry.getValue()) {
				long key = key(host, room.id());
				seen.add(key);
				int percent = Math.round(room.level() * 100.0F);
				int[] previous = subscriber.sent.get(key);
				if (previous == null || previous[0] != room.version() || previous[1] != percent) {
					subscriber.sent.put(key, new int[]{room.version(), percent});
					changed.computeIfAbsent(host, h -> new ArrayList<>()).add(view(room));
				}
			}
		}
		Int2ObjectOpenHashMap<IntArrayList> removed = new Int2ObjectOpenHashMap<>();
		LongIterator sent = subscriber.sent.keySet().iterator();
		while (sent.hasNext()) {
			long key = sent.nextLong();
			if (!seen.contains(key)) {
				removed.computeIfAbsent((int) (key >> 32), h -> new IntArrayList()).add((int) key);
				sent.remove();
			}
		}
		for (Int2ObjectOpenHashMap.Entry<IntArrayList> entry : removed.int2ObjectEntrySet()) {
			List<RoomDebugPayload.RoomView> views = changed.remove(entry.getIntKey());
			send(player, entry.getIntKey(), entry.getValue().toIntArray(), views == null ? List.of() : views);
		}
		for (Int2ObjectOpenHashMap.Entry<List<RoomDebugPayload.RoomView>> entry : changed.int2ObjectEntrySet()) {
			send(player, entry.getIntKey(), new int[0], entry.getValue());
		}
	}

	/** Envoi découpé en payloads d'au plus {@link RoomDebugPayload#MAX_ROOMS} pièces. */
	private static void send(ServerPlayer player, int host, int[] removed, List<RoomDebugPayload.RoomView> views) {
		int index = 0;
		do {
			List<RoomDebugPayload.RoomView> part = views.subList(index, Math.min(views.size(), index + RoomDebugPayload.MAX_ROOMS));
			ServerPlayNetworking.send(player, new RoomDebugPayload(host, false, index == 0 ? removed : new int[0], List.copyOf(part)));
			index += RoomDebugPayload.MAX_ROOMS;
		} while (index < views.size());
	}

	private static RoomDebugPayload.RoomView view(Room room) {
		long[] cells = new long[Math.min(room.volume(), RoomDebugPayload.MAX_CELLS)];
		LongIterator iterator = room.cells().iterator();
		for (int i = 0; i < cells.length && iterator.hasNext(); i++) {
			cells[i] = iterator.nextLong();
		}
		long[] breaches = room.breaches().toLongArray();
		if (breaches.length > RoomDebugPayload.MAX_BREACHES * 2) {
			breaches = java.util.Arrays.copyOf(breaches, RoomDebugPayload.MAX_BREACHES * 2);
		}
		return new RoomDebugPayload.RoomView(room.id(), room.version(), (byte) room.status().ordinal(),
			(byte) (room.reason() == null ? -1 : room.reason().ordinal()), room.level(), room.oxygen(), room.volume(), cells, breaches);
	}

	private static long key(int host, int roomId) {
		return ((long) host << 32) | (roomId & 0xFFFFFFFFL);
	}
}
