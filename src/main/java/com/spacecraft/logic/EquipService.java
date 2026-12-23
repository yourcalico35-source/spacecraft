package com.spacecraft.logic;

import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.seat.SeatRights;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Équiper et tirer depuis la barre d'outils d'un poste (P9_DESIGN §6.9, D9). Un emplacement {@value #EQUIP} vise un bloc
 * équipable ({@link Equippable} : outils de vaisseau du lot 3, armes du lot 4) ou un groupe ; le déclencher bascule
 * l'équipement du poste ({@link SeatControl}, transitoire). À chaque tick du vaisseau, après la consommation de l'entrée du
 * pilote (P8, lot E), {@link #tick} donne la gâchette ({@code PilotInputPayload#FLAG_FIRE}, tenue) aux blocs équipés du
 * poste du pilote aux commandes et la retire aux autres ({@link Equippable#setTriggerHeld}) : pressée puis réaffirmée à
 * chaque tick tant qu'elle est tenue, relâchée une seule fois.
 *
 * <p>Siège d'une grille du monde (sans pilotage) : la gâchette arrive par {@link SeatFirePayload} et la monture
 * ({@link WorldSeatEntity}) appelle {@link #tickWorldSeat} à chaque tick, avec les seuls droits du joueur assis.
 *
 * <p>Un bloc d'un autre mod (ou d'un test) peut devenir équipable sans implémenter l'interface : {@link #registerAdapter}.
 * Thread du serveur.
 */
public final class EquipService {
	/** Identifiant de l'action « équiper », propre aux barres d'outils des postes. */
	public static final String EQUIP = "equip";
	public static final String EQUIP_LABEL = "action.spacecraft.equip";

	private static final Map<BlockEntityType<?>, Function<SEBlockEntity, @Nullable Equippable>> ADAPTERS = new ConcurrentHashMap<>();
	/**
	 * Siège dont des gâchettes sont tenues, par monture (vaisseau, ou monture d'un siège du monde) : relâchées quand le pilote
	 * change de poste ou part.
	 */
	private static final Map<Entity, CockpitBlockEntity> FIRING = new WeakHashMap<>();

	private EquipService() {
	}

	/** Réception de la gâchette des sièges du monde. */
	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(SeatFirePayload.TYPE, (payload, context) -> onSeatFire(context.player(), payload));
	}

	/**
	 * Gâchette d'un siège du monde reçue d'un client (public pour les GameTests) : vraie si elle est prise en compte (occupant qui a
	 * le droit d'occuper le poste, {@link SeatRights}). Un siège passager n'a pas de gâchette.
	 */
	public static boolean onSeatFire(ServerPlayer player, SeatFirePayload payload) {
		if (!player.isAlive() || !(player.getVehicle() instanceof WorldSeatEntity mount) || mount.isRemoved()
			|| mount.getId() != payload.vehicleId() || !SeatRights.mayOccupyWorld(player, mount.level(), mount.seatPos())
			|| ControlSeat.isPassengerSeat(mount.level().getBlockState(mount.seatPos()))) {
			return false;
		}
		mount.setFire(payload.held(), player.level().getGameTime());
		return true;
	}

	/** Rend équipables les blocs d'un type qui n'implémente pas {@link Equippable}. */
	public static void registerAdapter(BlockEntityType<?> type, Function<SEBlockEntity, @Nullable Equippable> adapter) {
		ADAPTERS.put(type, adapter);
	}

	/** Le bloc vu comme équipable, ou null. */
	public static @Nullable Equippable equippable(SEBlockEntity blockEntity) {
		if (blockEntity instanceof Equippable equippable) {
			return equippable;
		}
		Function<SEBlockEntity, @Nullable Equippable> adapter = ADAPTERS.get(blockEntity.getType());
		return adapter == null ? null : adapter.apply(blockEntity);
	}

	public static boolean isEquippable(SEBlockEntity blockEntity) {
		return blockEntity instanceof Equippable || ADAPTERS.containsKey(blockEntity.getType()) && equippable(blockEntity) != null;
	}

	/**
	 * Blocs équipables visés par {@code target} dans la construction (la grille n'en désigne aucun), réduits à ceux que
	 * l'auteur des droits {@code rights} peut commander (revue finale, B1 : jamais l'arme ou l'outil d'un vaisseau amarré d'un
	 * autre propriétaire) ; {@code rights} null : sans filtre (affichage de la barre, existence de la cible).
	 */
	public static List<SEBlockEntity> targets(Construct construct, ActionTarget target, @Nullable TargetRights rights) {
		List<SEBlockEntity> result = new ArrayList<>(2);
		switch (target) {
			case ActionTarget.BlockRef block -> {
				Construct.Located located = construct.find(block.blockId());
				if (located != null && isEquippable(located.blockEntity()) && (rights == null || rights.allows(located.context(), located.blockEntity()))) {
					result.add(located.blockEntity());
				}
			}
			case ActionTarget.GroupRef group -> {
				for (Construct.Located located : construct.group(group.name())) {
					if (isEquippable(located.blockEntity()) && (rights == null || rights.allows(located.context(), located.blockEntity()))) {
						result.add(located.blockEntity());
					}
				}
			}
			case ActionTarget.GridRef grid -> {
			}
		}
		return result;
	}

	/**
	 * Emplacement {@code equip} {@code slot} de la barre déclenché : équipe (ou range) si sa cible désigne au moins un bloc
	 * équipable de la construction que l'auteur peut commander ; sinon {@link ActionService.Result#MISSING}.
	 */
	public static ActionService.Result toggle(GridContext context, CockpitBlockEntity cockpit, int slot, ActionSlot action, TargetRights rights) {
		boolean equipped = cockpit.seatControl().equipped() == slot;
		if (!equipped && targets(ConstructResolver.resolve(context), action.target(), rights).isEmpty()) {
			return ActionService.Result.MISSING;
		}
		cockpit.seatControl().toggle(slot);
		cockpit.equipmentChanged();
		return ActionService.Result.OK;
	}

	/**
	 * Tick serveur du vaisseau, après la consommation de l'entrée du pilote : gâchette du commandant vers les blocs équipés de son
	 * poste (pilote assis aux commandes, sinon pilote distant et sa commande à distance, REMOTE_CONTROL_DESIGN, lot 2) ; relâchée
	 * partout ailleurs (autre poste, pilote parti, mort ou hors de l'équipage, plus d'équipement).
	 */
	public static void tick(ShipEntity ship, long gameTime) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			release(ship);
			return;
		}
		int controller = ship.seats().controllerId();
		BlockPos seat = controller >= 0 ? ship.seats().seatOf(controller) : ship.seats().remotePos();
		CockpitBlockEntity cockpit = seat != null && host.get(seat) instanceof CockpitBlockEntity found ? found : null;
		// Pilote hors de l'équipage (levé au pré-tick, 2026-12-05) : jamais de gâchette, même s'il était encore assis.
		boolean alive = ship.commander() instanceof LivingEntity pilot && pilot.isAlive()
			&& (!(pilot instanceof Player player) || ShipOwnership.mayPilot(player, ship));
		GridContext context = host.context();
		drive(ship, cockpit, context, alive && ship.control().fireHeldAt(gameTime), () -> pilotAgent(ship, context, cockpit));
	}

	/**
	 * Tick serveur de la monture d'un siège du monde : gâchette reçue par {@link SeatFirePayload} vers les blocs équipés du
	 * siège, avec les seuls droits du joueur assis (comme sa barre d'outils) ; relâchée quand il n'y a plus d'occupant, ou qu'il
	 * n'a plus le droit d'occuper le poste ({@link SeatRights}).
	 */
	public static void tickWorldSeat(WorldSeatEntity mount, long gameTime) {
		ServerPlayer player = mount.getFirstPassenger() instanceof ServerPlayer occupant && occupant.isAlive() ? occupant : null;
		SeatSession session = player == null ? null : SeatSession.of(player);
		// Occupant qui commande un drone à distance (REMOTE_CONTROL_DESIGN, lot 2) : sa barre et sa gâchette sont celles du drone.
		if (session == null || session.vehicle() != mount || !SeatRights.mayOccupy(player, session)) {
			release(mount);
			return;
		}
		drive(mount, session.cockpit(), session.context(), mount.fireHeldAt(gameTime), () -> ToolbarService.agentFor(player, session));
	}

	/** Relâche les gâchettes tenues par cette monture (occupant parti, monture retirée). */
	public static void release(Entity vehicle) {
		CockpitBlockEntity previous = FIRING.get(vehicle);
		if (previous != null) {
			release(vehicle, previous);
		}
	}

	/**
	 * Gâchette {@code fire} vers les blocs équipés du siège {@code cockpit} (null : plus de siège occupé) de la monture
	 * {@code vehicle}, auteur des droits donné par {@code agent} (lu seulement si la gâchette est tenue).
	 */
	private static void drive(Entity vehicle, @Nullable CockpitBlockEntity cockpit, GridContext context, boolean held, Supplier<Agent> agent) {
		CockpitBlockEntity previous = FIRING.get(vehicle);
		if (previous != null && previous != cockpit) {
			release(vehicle, previous);
		}
		if (cockpit == null) {
			return;
		}
		int equipped = cockpit.seatControl().equipped();
		boolean fire = held && equipped >= 0;
		if (!fire && cockpit.seatControl().held().isEmpty()) {
			return;
		}
		List<SEBlockEntity> targets = List.of();
		if (fire) {
			ActionSlot slot = cockpit.toolbar().get(equipped).orElse(null);
			targets = slot == null || !(context.level() instanceof ServerLevel level) ? List.of()
				: targets(ConstructResolver.resolve(context), slot.target(), new TargetRights(agent.get(), level));
		}
		// Tenues au tick précédent : celles qui le restent sont réaffirmées après coup (les nouvelles viennent d'être pressées).
		List<SEBlockEntity> before = fire ? List.copyOf(cockpit.seatControl().held()) : List.of();
		cockpit.seatControl().apply(fire, targets, EquipService::setHeld);
		for (SEBlockEntity blockEntity : before) {
			if (containsSame(cockpit.seatControl().held(), blockEntity)) {
				setHeld(blockEntity, true);
			}
		}
		if (cockpit.seatControl().held().isEmpty()) {
			FIRING.remove(vehicle);
		} else {
			FIRING.put(vehicle, cockpit);
		}
	}

	/** Auteur de la gâchette : le commandant ({@link LogicPermissions#agentFor}), sinon le poste lui-même. */
	private static Agent pilotAgent(ShipEntity ship, GridContext context, CockpitBlockEntity cockpit) {
		return ship.commander() instanceof ServerPlayer pilot ? LogicPermissions.agentFor(pilot, context, cockpit) : new Agent.BlockAgent(cockpit);
	}

	private static void release(Entity vehicle, CockpitBlockEntity cockpit) {
		cockpit.seatControl().release(EquipService::setHeld);
		FIRING.remove(vehicle);
	}

	/** Présence par identité (listes de quelques blocs). */
	private static boolean containsSame(List<SEBlockEntity> list, SEBlockEntity blockEntity) {
		for (SEBlockEntity element : list) {
			if (element == blockEntity) {
				return true;
			}
		}
		return false;
	}

	private static void setHeld(SEBlockEntity blockEntity, boolean held) {
		Equippable equippable = equippable(blockEntity);
		if (equippable != null) {
			equippable.setTriggerHeld(held);
		}
	}
}
