package com.spacecraft.seat;

import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.attach.HullGuard;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.DismountHelper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sièges de commande des grilles du monde (non assemblées), côté serveur : s'asseoir ({@link #trySeat}, monture
 * {@link WorldSeatEntity}), validité du siège à chaque tick de la monture, position de sortie, débarquement des occupants
 * d'une grille qu'on assemble en vaisseau ({@link #dismountAssembled}). Pas de pilotage : la barre d'outils du siège et le
 * terminal servent ({@code SeatSession}). Postes réservés à l'équipe de leur poseur ({@link SeatRights}). Thread du serveur.
 *
 * <p>Sortie ({@link #dismountLocation}) : une place autour du poste, libre dans le monde et que la coque d'aucun vaisseau n'occupe
 * ni ne sépare du siège.
 * Aucune place (poste noyé dans le blindage) : par la touche Maj le joueur reste assis, avec un message ({@link SeatExits},
 * {@link #hasFreeExit}) ; une descente forcée (siège cassé, grille assemblée, droits perdus) garde le repli de vanilla, au-dessus
 * de la monture.
 */
public final class WorldSeats {
	/** Délai de remontée de vanilla après une descente ({@code Entity#removePassenger} : {@code boardingCooldown = 60}). */
	public static final int BOARDING_COOLDOWN_TICKS = 60;
	/** Montures du monde créées par seconde et par joueur, au plus. */
	public static final int SEATS_PER_SECOND = 4;
	/**
	 * Tick serveur de la dernière descente connue de chaque joueur (siège du monde ou poste d'un vaisseau), par entité joueur : le tick
	 * est lu sur l'horloge de son serveur, qui repart de zéro avec un autre monde. Par UUID, la descente d'un monde quitté jouait encore
	 * dans le monde ouvert ensuite dans le même jeu (serveur intégré) : refus « on ne peut pas s'asseoir » pendant jusqu'à 3 s quand les
	 * deux horloges tombaient à moins de {@value #BOARDING_COOLDOWN_TICKS} ticks l'une de l'autre. Une entité partie (déconnexion,
	 * monde fermé) s'en va avec elle.
	 */
	private static final Map<ServerPlayer, Long> DISMOUNTS = new WeakHashMap<>();

	private WorldSeats() {
	}

	/**
	 * Assoit le joueur au siège du monde {@code seat} (contexte de sa grille statique) : une monture neuve, un seul occupant par
	 * siège ; un joueur déjà assis à un autre siège du monde en change. L'appelant a vérifié que le siège est fonctionnel et
	 * qu'il a la place de s'y asseoir. Avant de créer la monture : pas de faux joueur, débit par joueur
	 * ({@value #SEATS_PER_SECOND} par seconde) et délai de remontée de vanilla après une descente (sinon {@code startRiding}
	 * refuserait la monture fraîchement créée) ; un refus est annoncé. Un poste qui a un propriétaire (son poseur) est réservé à
	 * son équipe et aux opérateurs ({@link SeatRights}, 2026-12-05) ; un poste public et un siège passager restent ouverts à tous.
	 */
	public static InteractionResult trySeat(ServerPlayer player, GridContext context, BlockPos seat) {
		if (!(context.level() instanceof ServerLevel level) || player.level() != level || context.isShip() || player instanceof FakePlayer) {
			return InteractionResult.FAIL;
		}
		if (!SeatRights.checkOccupy(player, context, seat)) {
			return InteractionResult.FAIL;
		}
		if (player.getVehicle() instanceof WorldSeatEntity current && current.seatPos().equals(seat)) {
			return InteractionResult.SUCCESS;
		}
		WorldSeatEntity occupied = mountAt(level, seat);
		if (occupied != null && !occupied.getPassengers().isEmpty()) {
			player.sendOverlayMessage(Component.translatable(ControlSeat.orDefault(level.getBlockState(seat)).occupiedMessage()));
			return InteractionResult.FAIL;
		}
		if (sinceDismount(player) < BOARDING_COOLDOWN_TICKS) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.seat.cannot_sit"));
			return InteractionResult.FAIL;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.SEAT, SEATS_PER_SECOND)) {
			return InteractionResult.FAIL;
		}
		if (occupied != null) {
			// Monture sans passager (descente au tick précédent) : remplacée.
			occupied.discard();
		}
		WorldSeatEntity mount = ModEntities.WORLD_SEAT.create(level, EntitySpawnReason.TRIGGERED);
		if (mount == null) {
			return InteractionResult.FAIL;
		}
		mount.placeAt(seat);
		if (!level.addFreshEntity(mount)) {
			return InteractionResult.FAIL;
		}
		if (!player.startRiding(mount)) {
			// Refus de vanilla que le délai noté n'a pas vu (descente d'une autre monture) : la monture ne reste pas.
			mount.discard();
			player.sendOverlayMessage(Component.translatable("message.spacecraft.seat.cannot_sit"));
			return InteractionResult.FAIL;
		}
		return InteractionResult.SUCCESS;
	}

	/** Le joueur vient de descendre d'un siège (monde ou vaisseau) : départ du délai de remontée (serveur). */
	public static void noteDismount(Entity passenger) {
		if (passenger instanceof ServerPlayer player) {
			long now = RateLimits.now(player);
			if (DISMOUNTS.size() > 256) {
				DISMOUNTS.values().removeIf(tick -> now - tick >= BOARDING_COOLDOWN_TICKS || tick > now);
			}
			DISMOUNTS.put(player, now);
		}
	}

	/** Ticks serveur depuis la dernière descente connue du joueur ({@link Long#MAX_VALUE} si aucune récente). */
	private static long sinceDismount(ServerPlayer player) {
		Long tick = DISMOUNTS.get(player);
		if (tick == null) {
			return Long.MAX_VALUE;
		}
		long elapsed = RateLimits.now(player) - tick;
		if (elapsed >= BOARDING_COOLDOWN_TICKS || elapsed < 0) {
			DISMOUNTS.remove(player);
			return Long.MAX_VALUE;
		}
		return elapsed;
	}

	/** Monture déjà posée au siège {@code seat}, ou null. */
	public static @Nullable WorldSeatEntity mountAt(ServerLevel level, BlockPos seat) {
		List<WorldSeatEntity> mounts = level.getEntitiesOfClass(WorldSeatEntity.class, new AABB(seat), mount -> !mount.isRemoved()
			&& mount.seatPos().equals(seat));
		return mounts.isEmpty() ? null : mounts.getFirst();
	}

	/** Le siège du monde est-il toujours là et fonctionnel (sinon la monture débarque son occupant) ? */
	public static boolean isSeatValid(ServerLevel level, BlockPos seat) {
		return level.isLoaded(seat) && ControlSeat.isOperationalSeat(level.getBlockState(seat));
	}

	/**
	 * Assemblage d'une grille du monde en vaisseau (blocs {@code positions}, bornes {@code bounds}), juste avant que ses blocs
	 * quittent le monde : les occupants de ses sièges descendent tant que les blocs sont encore là (position de sortie calculée
	 * contre eux ; ils se retrouvent debout dans le vaisseau qui naît).
	 */
	public static void dismountAssembled(ServerLevel level, LongSet positions, BoundingBox bounds) {
		AABB box = new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1);
		for (WorldSeatEntity mount : level.getEntitiesOfClass(WorldSeatEntity.class, box, mount -> positions.contains(mount.seatPos().asLong()))) {
			mount.ejectPassengers();
		}
	}

	/** Place de sortie trouvée : pieds du passager, et pose de descente dans laquelle il y tient. */
	private record Exit(Vec3 spot, Pose pose) {
	}

	/**
	 * Position de sortie du passager qui descend ({@link #findExit}), dont la pose devient celle dans laquelle il y tient ; null si
	 * aucune place ne convient. Par la touche Maj, le joueur n'arrive pas jusque-là sans place : il reste assis
	 * ({@link SeatExits}, {@link #hasFreeExit}). Pour une descente forcée (siège cassé ou meulé, grille assemblée, droits perdus),
	 * null garde le repli de vanilla : au-dessus de la monture.
	 */
	static @Nullable Vec3 dismountLocation(WorldSeatEntity mount, LivingEntity passenger) {
		Exit exit = findExit(mount, passenger);
		if (exit == null) {
			return null;
		}
		passenger.setPose(exit.pose());
		return exit.spot();
	}

	/**
	 * Le joueur assis {@code player} a-t-il une place de sortie ({@link #findExit}) ? C'est la question que pose la touche Maj avant
	 * de le lever ({@link SeatExits#mayStandUp}) ; sa pose n'est pas touchée. Faux (poste noyé dans le blindage), il reste assis au
	 * lieu d'être posé par vanilla au-dessus de la monture, dans les cases pleines du poste.
	 */
	static boolean hasFreeExit(WorldSeatEntity mount, ServerPlayer player) {
		return findExit(mount, player) != null;
	}

	/**
	 * Place de sortie : d'abord les places propres au poste ({@link ControlSeat#worldExitCandidates}, aucune pour un siège d'une
	 * case) ; puis devant le siège (son avant s'il est horizontal, le regard du joueur sinon), sur ses côtés, derrière, enfin en
	 * diagonale (avant, puis arrière) au niveau du siège, puis une case plus haut ou plus bas ; « sur le poste » en dernier
	 * ({@link ControlSeat#worldTopExits} : debout sur un siège d'une case, sur le toit du poste de pilotage) ; null si aucune ne
	 * convient. Une diagonale n'est prise que si l'une des deux cases orthogonales qu'elle longe laisse passer le joueur : jamais à
	 * travers le coin de deux parois (cockpit d'une case de large). Pas de recherche plus large dans le monde : elle ferait
	 * traverser les murs d'une base. Sans effet sur le passager.
	 */
	private static @Nullable Exit findExit(WorldSeatEntity mount, LivingEntity passenger) {
		ServerLevel level = mount.level() instanceof ServerLevel serverLevel ? serverLevel : null;
		if (level == null) {
			return null;
		}
		BlockPos seat = mount.seatPos();
		BlockState state = level.getBlockState(seat);
		ControlSeat control = ControlSeat.of(state);
		if (control != null) {
			for (BlockPos cell : control.worldExitCandidates(seat, state)) {
				Exit exit = standingSpot(level, mount, passenger, cell);
				if (exit != null) {
					return exit;
				}
			}
		}
		Direction front = control == null ? null : control.seatOrientation(state).north();
		Direction forward = front != null && front.getAxis().isHorizontal() ? front : passenger.getDirection();
		Direction right = forward.getClockWise();
		Direction left = right.getOpposite();
		Direction back = forward.getOpposite();
		Direction[][] offsets = {{forward}, {right}, {left}, {back}, {forward, right}, {forward, left}, {back, right}, {back, left}};
		for (int dy : new int[] {0, 1, -1}) {
			BlockPos level0 = seat.above(dy);
			for (Direction[] offset : offsets) {
				BlockPos cell = level0;
				for (Direction step : offset) {
					cell = cell.relative(step);
				}
				Exit exit = standingSpot(level, mount, passenger, cell);
				if (exit != null && (offset.length == 1 || passable(level, passenger, level0.relative(offset[0]), exit)
					|| passable(level, passenger, level0.relative(offset[1]), exit))) {
					return exit;
				}
			}
		}
		for (BlockPos cell : control != null ? control.worldTopExits(seat, state) : List.of(seat.above(), seat)) {
			Exit exit = standingSpot(level, mount, passenger, cell);
			if (exit != null) {
				return exit;
			}
		}
		return null;
	}

	/**
	 * Le joueur tient-il au centre de la case {@code cell}, pieds à la hauteur de la place {@code exit} et dans sa pose (passage
	 * d'une diagonale) ?
	 */
	private static boolean passable(ServerLevel level, LivingEntity passenger, BlockPos cell, Exit exit) {
		return DismountHelper.canDismountTo(level, new Vec3(cell.getX() + 0.5, exit.spot().y, cell.getZ() + 0.5), passenger, exit.pose());
	}

	/**
	 * Place au plancher de la case {@code cell} (ou de celle du dessous), dans la première pose de descente où le passager y tient ;
	 * sinon null. Pour un joueur, une place dans la coque d'un vaisseau, ou derrière elle, ne convient pas : vanilla ne voit pas les
	 * vaisseaux, et le garde des coques ({@link HullGuard#dismountTarget}) ramènerait le joueur à la place de sa monture, dans le
	 * bloc du siège. Même jugement que lui ({@link HullGuard#dismountFree}) : une place retenue ici est gardée à la descente.
	 */
	private static @Nullable Exit standingSpot(ServerLevel level, WorldSeatEntity mount, LivingEntity passenger, BlockPos cell) {
		double floor = level.getBlockFloorHeight(DismountHelper.nonClimbableShape(level, cell),
			() -> DismountHelper.nonClimbableShape(level, cell.below()));
		if (!DismountHelper.isBlockFloorValid(floor)) {
			return null;
		}
		Vec3 spot = Vec3.upFromBottomCenterOf(cell, floor);
		for (Pose pose : passenger.getDismountPoses()) {
			if (DismountHelper.canDismountTo(level, spot, passenger, pose)
				&& (!(passenger instanceof ServerPlayer player) || HullGuard.dismountFree(player, mount, spot, pose))) {
				return new Exit(spot, pose);
			}
		}
		return null;
	}
}
