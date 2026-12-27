package com.spacecraft.network;

import com.spacecraft.access.AccessRules;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ShipBlockDeltaPayload;
import com.spacecraft.network.payload.ShipFlightModelPayload;
import com.spacecraft.network.payload.ShipGravityFieldsPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipSeatsPayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.network.payload.ShipWheelWarmStartPayload;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.control.ShipControlState;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.transit.TransitPlan;
import com.spacecraft.tools.ShipTools;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/** Envoi (serveur → clients) de l'état des vaisseaux aux joueurs qui les suivent. */
public final class ShipSync {
	private ShipSync() {
	}

	/**
	 * État de suivi d'un vaisseau, à un joueur qui commence à le suivre, après son contenu complet (ou à sa place, si l'envoi du
	 * contenu attend : {@link ShipContentsSync}, audit du 2026-12-05, 5.C1) : pose courante, postes, gravité, roues, propulseurs
	 * muets et bridés.
	 */
	public static void sendTrackingState(ShipEntity ship, ServerPlayer player) {
		// Pose envoyée pendant le tick (début du suivi) : sans accusé, la prédiction attend la pose du post-tick.
		ServerPlayNetworking.send(player, posePayload(ship, ship.level().getGameTime(), ShipPosePayload.NO_ACK));
		if (!ship.seats().isEmpty()) {
			ServerPlayNetworking.send(player, seatsPayload(ship));
		}
		if (!ship.gravityFields().isEmpty() && ServerPlayNetworking.canSend(player, ShipGravityFieldsPayload.TYPE)) {
			ServerPlayNetworking.send(player, new ShipGravityFieldsPayload(ship.getId(), ship.gravityFields().synced()));
		}
		// Roues (WHEELS_DESIGN, lot R3) : rendu et prédiction du pilote.
		ShipWheelsPayload wheels = WheelService.trackingPayload(ship);
		if (wheels != null && ServerPlayNetworking.canSend(player, ShipWheelsPayload.TYPE)) {
			ServerPlayNetworking.send(player, wheels);
		}
		// Effets de poussée (THRUSTER_EFFECTS_DESIGN §3.2) : propulseurs muets et bridés connus du serveur.
		ShipThrusterMutesPayload mutes = mutesPayload(ship);
		if (mutes != null && ServerPlayNetworking.canSend(player, ShipThrusterMutesPayload.TYPE)) {
			ServerPlayNetworking.send(player, mutes);
		}
	}

	/** Propulseurs muets et bridés du vaisseau à envoyer au début du suivi, ou null s'il n'y en a aucun (rien n'est envoyé). */
	public static @Nullable ShipThrusterMutesPayload mutesPayload(ShipEntity ship) {
		long[] mutes = ship.control().thrusterMutes();
		Long2ByteMap limits = ship.control().thrusterLimits();
		return mutes.length == 0 && limits.isEmpty() ? null : new ShipThrusterMutesPayload(ship.getId(), mutes, limits);
	}

	/**
	 * Propulseurs muets et bridés (THRUSTER_EFFECTS_DESIGN §3.2), en post-tick : recalculés au plus tous les
	 * {@value ShipController#MUTES_INTERVAL_TICKS} ticks et au changement des block entities ({@link ShipController#refreshThrusterMutes}),
	 * envoyés aux joueurs qui suivent le vaisseau quand l'un des deux ensembles change.
	 */
	public static void syncThrusterMutes(ShipEntity ship, long gameTime) {
		if (!ShipController.refreshThrusterMutes(ship, gameTime)) {
			return;
		}
		Collection<ServerPlayer> players = PlayerLookup.tracking(ship);
		if (!players.isEmpty()) {
			ShipThrusterMutesPayload payload = new ShipThrusterMutesPayload(ship.getId(), ship.control().thrusterMutes(),
				ship.control().thrusterLimits());
			for (ServerPlayer player : players) {
				if (ServerPlayNetworking.canSend(player, ShipThrusterMutesPayload.TYPE)) {
					ServerPlayNetworking.send(player, payload);
				}
			}
		}
	}

	/**
	 * Roues du vaisseau à tous les joueurs qui le suivent, si leur version a changé (au plus deux fois par seconde, WHEELS_DESIGN
	 * lot R3) ; en post-tick, avant le modèle de vol du pilote qui en porte la version.
	 */
	public static void syncWheels(ShipEntity ship, long gameTime) {
		ShipWheelsPayload payload = WheelService.syncPayload(ship, gameTime);
		if (payload == null) {
			return;
		}
		for (ServerPlayer player : PlayerLookup.tracking(ship)) {
			if (ServerPlayNetworking.canSend(player, ShipWheelsPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/** Champs de gravité artificielle à bord (P6b), à tous les joueurs qui suivent le vaisseau. */
	public static void broadcastGravityFields(ShipEntity ship) {
		Collection<ServerPlayer> players = PlayerLookup.tracking(ship);
		if (!players.isEmpty()) {
			ShipGravityFieldsPayload payload = new ShipGravityFieldsPayload(ship.getId(), ship.gravityFields().synced());
			players.forEach(player -> {
				if (ServerPlayNetworking.canSend(player, ShipGravityFieldsPayload.TYPE)) {
					ServerPlayNetworking.send(player, payload);
				}
			});
		}
	}

	/** Table d'occupation des postes, à tous les joueurs qui suivent le vaisseau (pilote compris). */
	public static void broadcastSeats(ShipEntity ship) {
		if (ship.isRemoved() || !(ship.level() instanceof ServerLevel)) {
			return;
		}
		Collection<ServerPlayer> players = PlayerLookup.tracking(ship);
		if (!players.isEmpty()) {
			ShipSeatsPayload payload = seatsPayload(ship);
			players.forEach(player -> ServerPlayNetworking.send(player, payload));
		}
	}

	private static ShipSeatsPayload seatsPayload(ShipEntity ship) {
		return new ShipSeatsPayload(ship.getId(), ship.seats().occupantIds(), ship.seats().occupiedSeats());
	}

	/** Données du HUD, à chaque joueur assis à bord du vaisseau (pilote et passagers), et au pilote distant (REMOTE_CONTROL_DESIGN, lot 2). */
	public static void sendPilotStatus(ShipEntity ship) {
		List<ServerPlayer> receivers = new ArrayList<>();
		for (int id : ship.seats().occupantIds()) {
			addReceiver(receivers, ship, id);
		}
		addReceiver(receivers, ship, ship.seats().remoteId());
		List<PilotStatusPayload> statuses = pilotStatuses(ship, receivers);
		for (int i = 0; i < receivers.size(); i++) {
			ServerPlayNetworking.send(receivers.get(i), statuses.get(i));
		}
	}

	private static void addReceiver(List<ServerPlayer> receivers, ShipEntity ship, int id) {
		if (id != -1 && ship.level().getEntity(id) instanceof ServerPlayer player && ServerPlayNetworking.canSend(player, PilotStatusPayload.TYPE)) {
			receivers.add(player);
		}
	}

	/** Données du HUD de chacun de ces occupants ; outils, cargos et armes du vaisseau ne sont lus qu'une fois pour tous. */
	public static List<PilotStatusPayload> pilotStatuses(ShipEntity ship, List<ServerPlayer> occupants) {
		Equipment equipment = new Equipment(ship);
		return occupants.stream().map(player -> pilotStatus(ship, player.getId(), equipment)).toList();
	}

	/**
	 * Données du HUD pour l'occupant {@code occupantId}. La poussée n'est celle du dernier sous-pas que si le vaisseau a
	 * été simulé au dernier tick : garé, endormi, gelé ou ancré, il ne pousse pas (la valeur mémorisée date d'avant
	 * l'arrêt). L'alimentation est celle du bilan électrique courant, tenu à jour dans tous les états. Un occupant qui n'a pas
	 * accès au contenu du vaisseau (étranger au siège passager) ne reçoit ni le remplissage des réservoirs et des cargos, ni le bilan
	 * électrique, ni les outils, ni les armes.
	 */
	public static PilotStatusPayload pilotStatus(ShipEntity ship, int occupantId) {
		return pilotStatus(ship, occupantId, new Equipment(ship));
	}

	private static PilotStatusPayload pilotStatus(ShipEntity ship, int occupantId, Equipment equipment) {
		// Contenu du vaisseau (réservoirs, cargos, énergie, outils, armes) : seulement pour qui y a accès (docs/OWNERSHIP.md §2.2).
		boolean insider = !(ship.level().getEntity(occupantId) instanceof Player occupant)
			|| AccessRules.mayAccess(occupant, ship.owner(), ship.ownerName());
		ShipControlState control = ship.control();
		ShipBlockEntityHost host = ship.blockEntityHost();
		PowerReport report = host != null ? host.grid().power().lastReport() : PowerReport.EMPTY;
		// Naturelle, plus celle des générateurs pour un véhicule à roues.
		float gravity = ShipSettings.gravityEnabled
			? (float) GravityField.at(ship.level(), ship.getX(), ship.getY(), ship.getZ(), new Vector3d()).add(ship.vehicleGravity().field()).length() : 0.0F;
		float thrust = ship.wasSimulatedLastTick() ? (float) control.lastThrottle() : 0.0F;
		ShipTools.Summary tools = insider ? equipment.tools() : ShipTools.Summary.NONE;
		WeaponService.Summary weapons = insider ? equipment.weapons() : WeaponService.Summary.EMPTY;
		// Roues (WHEELS_DESIGN, lot R2) : jeu du corps simulé (celui du repère pour un membre de groupe) ; puissance du dernier tick simulé.
		WheelSet wheels = ship.dock().frame(ship).getCollisionBody().wheels();
		int wheelCount = wheels == null ? 0 : wheels.size();
		int wheelsTouching = wheels == null ? 0 : wheels.touchingCount();
		float wheelPower = wheels != null && ship.dock().frame(ship).wasSimulatedLastTick() ? (float) (wheels.totalPower() / 1000.0) : 0.0F;
		return new PilotStatusPayload(ship.getId(), occupantId == ship.seats().commanderId(), control.dampeners(), thrust,
			insider ? (float) ShipController.powerFactor(report) : PilotStatusPayload.HIDDEN,
			insider ? report.storedMWh() : PilotStatusPayload.HIDDEN, insider ? report.capacityMWh() : PilotStatusPayload.HIDDEN,
			ship.getMass(), gravity,
			insider ? tankFraction(host, GasType.OXYGEN) : -1.0F, insider ? tankFraction(host, GasType.HYDROGEN) : -1.0F,
			(byte) OrbitTransitions.state(ship).ordinal(), TransitPlan.Kind.networkId(OrbitTransitions.transitKind(ship)), dockState(ship),
			tools.flags(), tools.cargoFill(), weapons.state(), weapons.rounds(), control.handbrake(),
			(byte) wheelsTouching, (byte) wheelCount, wheelPower);
	}

	/**
	 * Outils (avec le remplissage des cargos) et armes d'un vaisseau, lus au premier occupant qui y a accès puis gardés pour les autres du
	 * même envoi : le parcours des cargos ne dépend pas du nombre de personnes à bord.
	 */
	private static final class Equipment {
		private final ShipEntity ship;
		private ShipTools.@Nullable Summary tools;
		private WeaponService.@Nullable Summary weapons;

		Equipment(ShipEntity ship) {
			this.ship = ship;
		}

		ShipTools.Summary tools() {
			if (tools == null) {
				ShipBlockEntityHost host = ship.blockEntityHost();
				tools = host != null ? ShipTools.summarize(host.blockEntities()) : ShipTools.Summary.NONE;
			}
			return tools;
		}

		WeaponService.Summary weapons() {
			if (weapons == null) {
				ShipBlockEntityHost host = ship.blockEntityHost();
				MinecraftServer server = ship.level().getServer();
				weapons = host != null && server != null ? WeaponService.summarize(host.blockEntities(), WeaponSettings.active(server))
					: WeaponService.Summary.EMPTY;
			}
			return weapons;
		}
	}

	/** Drapeaux d'amarrage du HUD ({@code PilotStatusPayload#dockState}) : connecteurs et patins (lot B), fusion (lot C). */
	private static byte dockState(ShipEntity ship) {
		int flags = DockingService.hudFlags(ship);
		if (MergeService.isAligning(ship)) {
			flags |= PilotStatusPayload.MERGE_ALIGNING;
		}
		return (byte) flags;
	}

	/** Remplissage des réservoirs de ce gaz à bord (tous réseaux confondus), −1 s'il n'y en a aucun. */
	private static float tankFraction(@Nullable ShipBlockEntityHost host, GasType gas) {
		if (host == null) {
			return -1.0F;
		}
		double stored = 0.0;
		double capacity = 0.0;
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			if (blockEntity instanceof GasTankBlockEntity tank && tank.gas() == gas) {
				stored += tank.litres();
				capacity += tank.capacity();
			}
		}
		return capacity > 0.0 ? (float) (stored / capacity) : -1.0F;
	}

	public static void broadcastPose(ShipEntity ship, long tick) {
		Collection<ServerPlayer> players = PlayerLookup.tracking(ship);
		if (players.isEmpty()) {
			// Poussée notée même sans observateur (diffusion forcée quand elle change, THRUSTER_EFFECTS_DESIGN §3.3), sans bâtir la pose.
			ship.control().poseBroadcast(ship.control().thrustAt(tick), tick);
			return;
		}
		ShipPosePayload payload = posePayload(ship, tick);
		ship.control().poseBroadcast(payload.thrust(), tick);
		players.forEach(player -> ServerPlayNetworking.send(player, payload));
	}

	/** Changements de blocs, découpés en payloads d'au plus {@link ShipBlockDeltaPayload#MAX_ENTRIES} entrées (ordre conservé). */
	public static void broadcastBlockChanges(ShipEntity ship, long[] positions, BlockState[] states, int[] paints) {
		Collection<ServerPlayer> players = PlayerLookup.tracking(ship);
		if (players.isEmpty()) {
			return;
		}
		for (int start = 0; start < positions.length; start += ShipBlockDeltaPayload.MAX_ENTRIES) {
			int end = Math.min(positions.length, start + ShipBlockDeltaPayload.MAX_ENTRIES);
			ShipBlockDeltaPayload payload = start == 0 && end == positions.length
				? new ShipBlockDeltaPayload(ship.getId(), positions, states, paints)
				: new ShipBlockDeltaPayload(ship.getId(), Arrays.copyOfRange(positions, start, end), Arrays.copyOfRange(states, start, end),
					Arrays.copyOfRange(paints, start, end));
			players.forEach(player -> ServerPlayNetworking.send(player, payload));
		}
	}

	/**
	 * Pose du vaisseau datée du tick {@code tick}, avec l'accusé de l'entrée numérotée du pilote en vigueur à ce tick (P8, lot E :
	 * {@code ShipControlState#ackAt}). Publique pour les tests.
	 */
	public static ShipPosePayload posePayload(ShipEntity ship, long tick) {
		return posePayload(ship, tick, ship.control().ackAt(tick));
	}

	private static ShipPosePayload posePayload(ShipEntity ship, long tick, int ackSeq) {
		ShipControlState control = ship.control();
		// v4 : poussée du tick (THRUSTER_EFFECTS_DESIGN §3.2), absente si le contrôleur n'a pas travaillé à ce tick.
		return new ShipPosePayload(ship.getId(), tick, ship.getTransform(), toVec3(ship.getVelocity()), toVec3(ship.getAngularVelocity()),
			ackSeq, poseFlags(ship), wheelFlags(ship), control.steer(), control.thrustAt(tick));
	}

	/**
	 * Drapeaux des roues de la pose (v3, WHEELS_DESIGN lot R3) : frein à main serré ; braquage global joint si le vaisseau a des
	 * roues (ou un braquage qui revient au centre après leur retrait). Un vaisseau sans roue n'envoie qu'un octet nul de plus. Pilote
	 * automatique engagé (v5, REMOTE_CONTROL_DESIGN lot 5) : bit {@link ShipPosePayload#AUTOPILOT}, même octet.
	 */
	static int wheelFlags(ShipEntity ship) {
		ShipControlState control = ship.control();
		int flags = control.handbrake() ? ShipPosePayload.HANDBRAKE : 0;
		if (control.steer() != 0.0 || ship.wheels().count() > 0) {
			flags |= ShipPosePayload.HAS_STEER;
		}
		if (control.autopilotEngaged()) {
			flags |= ShipPosePayload.AUTOPILOT;
		}
		return flags;
	}

	/**
	 * Prédiction du pilote (P8_DESIGN §8.1, lot E), en post-tick, au seul commandant (assis aux commandes, ou pilote distant :
	 * REMOTE_CONTROL_DESIGN, lot 2) qui numérote ses entrées : la pose
	 * de ce tick si elle n'a pas été diffusée (un vaisseau au repos n'est diffusé qu'une fois par seconde ; le pilote a besoin
	 * de chaque accusé), puis le modèle de vol ({@link ShipController#flightModel}) à chaque changement notable et au moins
	 * tous les {@link ShipControlState#FLIGHT_MODEL_INTERVAL_TICKS} ticks.
	 */
	public static void sendPilotPrediction(ShipEntity ship, long gameTime, boolean poseBroadcast) {
		ShipControlState control = ship.control();
		int pilotId = control.numberedPilot(gameTime);
		if (pilotId == -1 || pilotId != ship.seats().commanderId() || !(ship.level().getEntity(pilotId) instanceof ServerPlayer player)
			|| !ServerPlayNetworking.canSend(player, ShipFlightModelPayload.TYPE)) {
			return;
		}
		if (!poseBroadcast) {
			ServerPlayNetworking.send(player, posePayload(ship, gameTime));
		}
		// Roues (WHEELS_DESIGN, lot R3) : démarrage à chaud de ce tick, que le client rétablit en rebasant sur cette pose.
		WheelSet wheels = ship.dock().frame(ship) == ship ? ship.getCollisionBody().wheels() : null;
		if (wheels != null && ServerPlayNetworking.canSend(player, ShipWheelWarmStartPayload.TYPE)) {
			ServerPlayNetworking.send(player, new ShipWheelWarmStartPayload(ship.getId(), gameTime, ship.wheels().revision(),
				ship.getCollisionBody().previousStep(), wheels.warmStart()));
		}
		FlightModel model = ShipController.flightModel(ship);
		if (control.shouldSendFlightModel(model, gameTime)) {
			ServerPlayNetworking.send(player, new ShipFlightModelPayload(ship.getId(), gameTime, model));
			control.flightModelSent(model, gameTime);
		}
	}

	/**
	 * Drapeaux d'état de la pose (v2, P8) : appui, gel, garage, sommeil, sous le monde, contact avec un autre vaisseau
	 * (lot A), amarrage (lot B), amortisseurs (lot E) ; la prédiction du pilote se coupe sur certains d'entre eux.
	 */
	static int poseFlags(ShipEntity ship) {
		int flags = 0;
		if (ship.control().dampeners()) {
			flags |= ShipPosePayload.DAMPENERS;
		}
		// Membre dérivé d'un groupe amarré : l'appui est celui du corps du groupe, porté par le repère (P8 B5).
		ShipEntity body = ship.dock().physicsMode(ship) == ShipDockState.PhysicsMode.FOLLOW ? ship.dock().frame(ship) : ship;
		if (body.isSupported()) {
			flags |= ShipPosePayload.SUPPORTED;
		}
		if (ship.isFrozen()) {
			flags |= ShipPosePayload.FROZEN;
		}
		if (ship.isParked()) {
			flags |= ShipPosePayload.PARKED;
		}
		if (ship.isAsleep()) {
			flags |= ShipPosePayload.ASLEEP;
		}
		if (ship.isBelowWorld()) {
			flags |= ShipPosePayload.BELOW_WORLD;
		}
		if (ship.dock().isDocked()) {
			flags |= ShipPosePayload.DOCKED;
		}
		if (ship.getCollisionBody().hasShipContact()) {
			flags |= ShipPosePayload.SHIP_CONTACT;
		}
		return flags;
	}

	private static Vec3 toVec3(Vector3dc v) {
		return new Vec3(v.x(), v.y(), v.z());
	}
}
