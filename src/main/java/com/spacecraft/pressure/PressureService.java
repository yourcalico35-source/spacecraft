package com.spacecraft.pressure;

import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.ChunkOxygenStore;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.SeatFrame;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Façade serveur de la pressurisation (P7) : un {@link WorldRoomManager} par niveau, les pièces de chaque vaisseau
 * ({@code ShipEntity#rooms}), les événements Fabric, et l'air respiré par les joueurs.
 *
 * <ul>
 *   <li>Recalcul des pièces du monde au {@code START_LEVEL_TICK}, après les grilles statiques (enregistrées avant) : les
 *       bouches voient des pièces fraîches. Les vaisseaux recalculent les leurs en tête de leur tick.</li>
 *   <li>Changements de blocs : mixin M11 ({@link #onWorldBlockChanged}), {@code ShipEntity#setBlockState} à bord.</li>
 *   <li>Persistance : chunks qui deviennent accessibles ou inaccessibles, valeurs exactes à {@code BEFORE_SAVE} (sauvegarde
 *       automatique et arrêt).</li>
 *   <li>Respiration : {@link #airAt} (contrat {@link RoomOxygenProvider} avec P5), état de pièce des joueurs pour le HUD
 *       ({@code ROOM_AIR}) à {@code END_LEVEL_TICK}.</li>
 * </ul>
 */
public final class PressureService {
	/** Fournisseur de respiration, interrogé par {@code Breathability.at} (P5). */
	public static final RoomOxygenProvider PROVIDER = PressureService::airAt;

	/** Gestionnaires du monde, par niveau (identité ; serveurs intégré et dédié de test peuvent partager la JVM). */
	private static final Map<ServerLevel, WorldRoomManager> WORLDS = new ConcurrentHashMap<>();
	/** Tick serveur de la dernière arrivée de chaque joueur (connexion, réapparition, changement de dimension). */
	private static final Map<UUID, Integer> ARRIVALS = new ConcurrentHashMap<>();

	private PressureService() {
	}

	public static void init() {
		ServerTickEvents.START_LEVEL_TICK.register(level -> {
			WorldRoomManager manager = WORLDS.get(level);
			if (manager != null) {
				manager.tick(level.getGameTime());
			}
		});
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			if (level.getGameTime() % PressureSettings.hudSyncTicks == 0) {
				syncRoomAir(level);
			}
			PressureDebug.tick(level);
		});
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> onChunkAccessible(level, chunk));
		ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> onChunkInaccessible(level, chunk));
		// Un chunk peut devenir inaccessible sans être déchargé, puis le redevenir sans nouveau CHUNK_LOAD.
		ServerChunkEvents.FULL_CHUNK_STATUS_CHANGE.register((level, chunk, oldStatus, newStatus) -> {
			if (chunk == null) {
				return;
			}
			boolean wasAccessible = oldStatus.isOrAfter(FullChunkStatus.FULL);
			boolean accessible = newStatus.isOrAfter(FullChunkStatus.FULL);
			if (accessible && !wasAccessible) {
				onChunkAccessible(level, chunk);
			} else if (wasAccessible && !accessible) {
				onChunkInaccessible(level, chunk);
			}
		});
		ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> {
			for (ServerLevel level : server.getAllLevels()) {
				WorldRoomManager manager = WORLDS.get(level);
				if (manager != null) {
					manager.writeExactRecords();
				}
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> {
			WorldRoomManager manager = WORLDS.remove(level);
			if (manager != null) {
				manager.forgetAll();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			WORLDS.keySet().removeIf(level -> level.getServer() == server);
			PressureDebug.clear(server);
		});
		// Tags rechargés (/reload) : l'étanchéité a pu changer, toutes les pièces sont refaites.
		CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
			Airtightness.invalidate();
			if (!client) {
				markEverythingDirty();
			}
		});
		ServerPlayerEvents.JOIN.register(PressureService::arrived);
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> arrived(newPlayer));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> arrived(player));
		ServerPlayerEvents.LEAVE.register(player -> {
			ARRIVALS.remove(player.getUUID());
			PressureDebug.unsubscribe(player);
		});
	}

	/** Gestionnaire des pièces du monde de ce niveau (créé à la demande). */
	public static WorldRoomManager world(ServerLevel level) {
		return WORLDS.computeIfAbsent(level, WorldRoomManager::new);
	}

	public static @Nullable WorldRoomManager existingWorld(ServerLevel level) {
		return WORLDS.get(level);
	}

	/**
	 * La case est-elle dans une pièce du monde respirable ({@link Room#breathable()} : étanche, O2 à
	 * {@link PressureSettings#breathableRoomLevel} ou plus) ? Cultures de l'espace ({@code SpaceGrowth}). À appeler sur le fil
	 * du niveau. Règle prudente : sans gestionnaire pour ce niveau, une case sans pièce connue (jamais calculée, chunk en
	 * attente) ou une pièce en attente, qui fuit ou trop vide vaut {@code false}. Ne crée jamais de gestionnaire ni de pièce.
	 */
	public static boolean breathableRoomAt(ServerLevel level, BlockPos pos) {
		WorldRoomManager manager = WORLDS.get(level);
		if (manager == null) {
			return false;
		}
		Room room = manager.roomAt(pos);
		return room != null && room.breathable();
	}

	/**
	 * Mixin M11 : un bloc du monde vient de changer. Garde : gestionnaire existant pour ce niveau (une recherche dans une
	 * table), puis celles du gestionnaire (pièces, profils d'étanchéité, cases voisines).
	 */
	public static void onWorldBlockChanged(ServerLevel level, BlockPos pos, BlockState previous, BlockState state) {
		WorldRoomManager manager = WORLDS.get(level);
		if (manager != null) {
			manager.onBlockChanged(pos, previous, state, level.getGameTime());
		}
	}

	private static void onChunkAccessible(ServerLevel level, LevelChunk chunk) {
		WorldRoomManager manager = WORLDS.get(level);
		if (manager == null) {
			// Un chunk qui porte de l'O2 sauvegardé crée le gestionnaire : sans cela, ces dépôts ne seraient jamais relus.
			if (ChunkOxygenStore.records(chunk) == null) {
				return;
			}
			manager = world(level);
		}
		manager.onChunkAccessible(chunk);
	}

	private static void onChunkInaccessible(ServerLevel level, LevelChunk chunk) {
		WorldRoomManager manager = WORLDS.get(level);
		if (manager != null) {
			manager.onChunkInaccessible(chunk);
		}
	}

	private static void markEverythingDirty() {
		for (WorldRoomManager manager : WORLDS.values()) {
			manager.markAllDirty(manager.level().getGameTime());
			for (ShipEntity ship : ShipManager.get(manager.level()).ships()) {
				ShipRoomManager rooms = ship.existingRooms();
				if (rooms != null) {
					rooms.markAllDirty(manager.level().getGameTime());
				}
			}
		}
	}

	// --- Respiration ----------------------------------------------------------------------------

	/** Pièce trouvée pour un joueur, avec son gestionnaire (et le vaisseau, à bord). */
	public record Located(RoomManager manager, Room room, @Nullable ShipEntity ship) {
		public RoomAir air() {
			RoomAir.Kind kind = switch (room.status()) {
				case SEALED -> RoomAir.Kind.SEALED;
				case LEAKING -> RoomAir.Kind.LEAKING;
				case PENDING -> RoomAir.Kind.PENDING;
			};
			return new RoomAir(kind, room.level(), ship != null);
		}
	}

	/**
	 * Air de la pièce où respire le joueur (P7_DESIGN §7.2) : pièce de son vaisseau s'il y est attaché (case de l'œil local,
	 * puis des pieds) ou assis (au-dessus et devant le poste) quand elle est étanche, sinon pièce du monde à son œil (un
	 * vaisseau ouvert garé dans un hangar pressurisé respire l'air du hangar). Juste après une arrivée, une pièce encore en
	 * calcul à proximité donne {@link RoomAir.Kind#PENDING}.
	 */
	public static RoomAir airAt(ServerPlayer player) {
		Located located = locate(player);
		RoomAir air = located == null ? RoomAir.NONE : located.air();
		if (air.kind() != RoomAir.Kind.SEALED && air.kind() != RoomAir.Kind.PENDING && inArrivalGrace(player) && pendingNear(player)) {
			return new RoomAir(RoomAir.Kind.PENDING, 0.0F, air.ship());
		}
		return air;
	}

	/**
	 * Le joueur respire l'air de sa pièce (casque ouvert dans un environnement irrespirable, P5 {@code SuitTicker}) : retire
	 * {@code litres} de la pièce étanche où il se trouve ; renvoie ce qui a été retiré.
	 */
	public static double consumeBreath(ServerPlayer player, double litres) {
		Located located = locate(player);
		return located != null && located.room().isSealed() ? located.manager().removeOxygen(located.room(), litres) : 0.0;
	}

	/** Pièce où respire le joueur (voir {@link #airAt}), ou null. */
	public static @Nullable Located locate(ServerPlayer player) {
		Located fallback = null;
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null) {
			ShipEntity ship = ServerShipAttachments.shipOf(player);
			ShipRoomManager rooms = ship == null ? null : ship.existingRooms();
			if (rooms != null) {
				Vec3 feet = attachment.actualFeet();
				BlockPos eye = BlockPos.containing(feet.add(0.0, player.getEyeHeight(), 0.0));
				Located found = firstRoom(rooms, ship, null, throughVeil(ship.getBlockState(eye), eye, BlockPos.containing(feet)));
				if (found != null && found.room().isSealed()) {
					return found;
				}
				fallback = found;
			}
		}
		if (player.getVehicle() instanceof ShipEntity ship && ship.existingRooms() != null) {
			BlockPos seat = ship.seats().seatOf(player.getId());
			if (seat != null) {
				BlockState seatState = ship.getBlockState(seat);
				Vector3d eye = SeatFrame.eyeLocal(seat, seatState, new Vector3d());
				List<BlockPos> probes = ControlSeat.orDefault(seatState).roomProbes(seat, seatState);
				Located found = firstRoom(ship.existingRooms(), ship, null, seatCells(BlockPos.containing(eye.x, eye.y, eye.z), probes));
				if (found != null && found.room().isSealed()) {
					return found;
				}
				if (fallback == null) {
					fallback = found;
				}
			}
		}
		if (player.level() instanceof ServerLevel level) {
			WorldRoomManager world = WORLDS.get(level);
			if (world != null) {
				Located found = firstRoom(world, null, level, worldCells(player, level));
				if (found != null) {
					return found;
				}
			}
		}
		return fallback;
	}

	/**
	 * Cases du monde où chercher la pièce du joueur : celle de son œil ; assis à un siège de la grille du monde, aussi les cases
	 * du poste ({@link ControlSeat#roomProbes} : au-dessus du siège et devant lui pour un siège d'une case), comme à bord (l'œil
	 * du poste est dans son bloc, une paroi pleine sans pièce).
	 */
	private static BlockPos[] worldCells(ServerPlayer player, ServerLevel level) {
		BlockPos eye = BlockPos.containing(player.getEyePosition());
		if (player.getVehicle() instanceof WorldSeatEntity mount) {
			BlockPos seat = mount.seatPos();
			BlockState state = level.getBlockState(seat);
			ControlSeat control = ControlSeat.of(state);
			if (control != null) {
				return seatCells(eye, control.roomProbes(seat, state));
			}
		}
		return throughVeil(level.getBlockState(eye), eye);
	}

	/**
	 * Case de l'œil, puis {@code others}. Dans le voile d'un champ de force, qui n'appartient à aucune pièce : les deux cases qu'il sépare
	 * d'abord, on y respire l'air du côté étanche.
	 */
	private static BlockPos[] throughVeil(BlockState atEye, BlockPos eye, BlockPos... others) {
		List<BlockPos> cells = new ArrayList<>(others.length + 2);
		if (ForceFieldBlock.is(atEye)) {
			Direction.Axis axis = atEye.getValue(ForceFieldBlock.AXIS);
			cells.add(eye.relative(axis, 1));
			cells.add(eye.relative(axis, -1));
		} else {
			cells.add(eye);
		}
		cells.addAll(List.of(others));
		return cells.toArray(BlockPos[]::new);
	}

	/** Case de l'œil {@code eye}, puis les sondes du poste dans l'ordre. */
	private static BlockPos[] seatCells(BlockPos eye, List<BlockPos> probes) {
		BlockPos[] cells = new BlockPos[probes.size() + 1];
		cells[0] = eye;
		for (int i = 0; i < probes.size(); i++) {
			cells[i + 1] = probes.get(i);
		}
		return cells;
	}

	/**
	 * Première pièce étanche parmi les cases données, sinon la première trouvée ; {@code level} (pièces du monde) : les cases hors
	 * de la hauteur de construction sont ignorées (la clé de la case y replierait : P6c §D.3).
	 */
	private static @Nullable Located firstRoom(RoomManager manager, @Nullable ShipEntity ship, @Nullable ServerLevel level, BlockPos... cells) {
		Located first = null;
		for (BlockPos cell : cells) {
			if (level != null && level.isOutsideBuildHeight(cell)) {
				continue;
			}
			Room room = manager.roomAt(cell);
			if (room != null) {
				Located located = new Located(manager, room, ship);
				if (room.isSealed()) {
					return located;
				}
				if (first == null) {
					first = located;
				}
			}
		}
		return first;
	}

	private static void arrived(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (server != null) {
			ARRIVALS.put(player.getUUID(), server.getTickCount());
		}
	}

	private static boolean inArrivalGrace(ServerPlayer player) {
		Integer arrival = ARRIVALS.get(player.getUUID());
		MinecraftServer server = player.level().getServer();
		return arrival != null && server != null && server.getTickCount() - arrival < PressureSettings.loginGraceTicks;
	}

	/** Une pièce en attente ou un dépôt pas encore absorbé près du joueur (monde, ou vaisseau auquel il est attaché). */
	private static boolean pendingNear(ServerPlayer player) {
		double radius = PressureSettings.loginGraceRadius;
		if (player.level() instanceof ServerLevel level) {
			WorldRoomManager world = WORLDS.get(level);
			Vec3 eye = player.getEyePosition();
			if (world != null && world.hasPendingNear(eye.x, eye.y, eye.z, radius)) {
				return true;
			}
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipEntity ship = attachment == null ? null : ServerShipAttachments.shipOf(player);
		ShipRoomManager rooms = ship == null ? null : ship.existingRooms();
		if (rooms == null) {
			return false;
		}
		Vec3 feet = attachment.actualFeet();
		return rooms.hasPendingNear(feet.x, feet.y + player.getEyeHeight(), feet.z, radius);
	}

	/** État de pièce de chaque joueur du niveau ({@code ROOM_AIR}, diffusé par Fabric seulement s'il change). */
	private static void syncRoomAir(ServerLevel level) {
		for (ServerPlayer player : level.players()) {
			RoomAir air = airAt(player);
			RoomAirStatus current = player.getAttached(ModAttachments.ROOM_AIR);
			if (air.kind() == RoomAir.Kind.NONE) {
				if (current != null) {
					player.removeAttached(ModAttachments.ROOM_AIR);
				}
				continue;
			}
			Vec3 eye = player.getEyePosition();
			RoomAirStatus status = RoomAirStatus.of(air, PressureHooks.environment().breathable(level, eye.x, eye.y, eye.z));
			if (!status.equals(current)) {
				player.setAttached(ModAttachments.ROOM_AIR, status);
			}
		}
	}
}
