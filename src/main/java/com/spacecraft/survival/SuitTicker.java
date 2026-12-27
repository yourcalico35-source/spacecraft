package com.spacecraft.survival;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipSuitSupport;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.SpaceGravity;
import com.spacecraft.survival.drift.DriftGuard;
import java.util.List;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Tick serveur de la combinaison (P5_DESIGN §5.5), en fin de tick de niveau : après les block entities des grilles
 * statiques et les vaisseaux (donc après les recharges des stations) et avant le tick de la connexion des joueurs
 * ({@code tickPlayer}), si bien que les remises à zéro de l'anticheat vanilla y sont efficaces.
 *
 * <p>Pour chaque joueur : casque automatique, respiration et asphyxie, recycleur sous l'eau, jetpack (consommation
 * avec plancher physique, remises à zéro anticheat), oubli du vol en apesanteur par l'anticheat, recharge depuis les
 * bouteilles, recharge au poste de pilotage, puis instantané synchronisé si nécessaire.
 *
 * <p>Pièces pressurisées (P7) : casque ouvert dans une pièce qui seule rend l'air respirable, le joueur respire l'O2 de
 * la pièce ({@link PressureService#consumeBreath}) ; quand elle fuit ou passe sous 50 %, l'air redevient irrespirable et
 * le casque se ferme seul (transition respirable → irrespirable).
 */
public final class SuitTicker {
	/**
	 * Épaisseur (blocs) de la tranche sous les pieds où un appui compte : le seuil de « flottement » de l'anticheat vanilla
	 * ({@code oyDist ≥ −0,03125}).
	 */
	static final double SUPPORT_GAP = 0.03125;
	/** Gravité (blocs/tick²) sous laquelle le contrôle de vol vanilla n'a pas de limite. */
	private static final double VANILLA_WEIGHTLESS = 1.0E-5F;

	private SuitTicker() {
	}

	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(SuitTicker::tick);
	}

	static void tick(ServerLevel level) {
		if (level.players().isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		// Copie : des dégâts peuvent tuer un joueur, la liste du niveau ne doit pas changer pendant le parcours.
		for (ServerPlayer player : List.copyOf(level.players())) {
			tickPlayer(level, player, now);
		}
	}

	/** Un tick de la combinaison d'un joueur ; public pour les tests (le joueur fictif des GameTests y passe aussi). */
	public static void tickPlayer(ServerLevel level, ServerPlayer player, long now) {
		SuitRuntime runtime = SuitService.runtime(player);
		if (player.isSpectator() || !player.isAlive()) {
			runtime.status = 0;
			runtime.asphyxiaTicks = 0;
			sync(player, runtime, now);
			return;
		}
		boolean creative = player.getAbilities().invulnerable;
		Breathability.Breath breath = Breathability.at(player, runtime.lastBreathable);
		boolean breathable = breath.breathable();
		Cockpit cockpit = Cockpit.of(player);
		byte status = breathable ? SuitState.BREATHABLE : 0;

		// 1. Casque : fermeture automatique en passant dans un air irrespirable, ouverture quand l'oxygène est épuisé
		// dans un air respirable.
		if (runtime.lastBreathable && !breathable && !runtime.has(SuitState.HELMET_CLOSED)) {
			runtime.set(SuitState.HELMET_CLOSED, true);
			SuitService.toggleSounds(player, SuitState.HELMET_CLOSED, runtime, true);
		} else if (runtime.has(SuitState.HELMET_CLOSED) && runtime.oxygen <= 0.0 && breathable && SuitSettings.autoOpenHelmetWhenEmpty) {
			runtime.set(SuitState.HELMET_CLOSED, false);
			SuitService.toggleSounds(player, SuitState.HELMET_CLOSED, runtime, true);
		}
		runtime.lastBreathable = breathable;

		// 2. Respiration : casque fermé ou air irrespirable ; un poste de pilotage fournit l'oxygène du vaisseau.
		boolean helmet = runtime.has(SuitState.HELMET_CLOSED);
		boolean needsOxygen = helmet || !breathable;
		boolean shipAir = false;
		if (cockpit != null) {
			status |= SuitState.IN_COCKPIT;
			if (needsOxygen && !creative && cockpit.pool.available(GasType.OXYGEN) >= SuitSettings.breathPerTick) {
				cockpit.pool.extract(GasType.OXYGEN, SuitSettings.breathPerTick);
				shipAir = true;
			}
		}
		if (needsOxygen && !creative && !shipAir) {
			runtime.drawOxygen(SuitSettings.breathPerTick);
		} else if (!helmet && breath.fromRoom() && !creative) {
			// Casque ouvert grâce à la pièce : on en respire l'O2 (une pièce de 75 cases dure environ 12 h).
			PressureService.consumeBreath(player, SuitSettings.breathPerTick);
		}
		boolean asphyxia = !creative && !breathable && (!helmet || runtime.oxygen <= 0.0) && !shipAir;
		if (asphyxia) {
			status |= SuitState.ASPHYXIA;
			if (++runtime.asphyxiaTicks % SuitSettings.asphyxiaInterval == 0) {
				player.hurtServer(level, player.damageSources().source(ModDamageTypes.ASPHYXIATION), SuitSettings.asphyxiaDamage);
			}
		} else {
			runtime.asphyxiaTicks = 0;
		}

		// 3. Recycleur : casque fermé avec de l'oxygène, la réserve d'air vanilla reste pleine sous l'eau.
		if (SuitService.recycles(player, runtime)) {
			player.setAirSupply(player.getMaxAirSupply());
		}

		// 4. Jetpack, puis chutes dans l'espace selon la gravité effective (champs artificiels compris).
		tickJetpack(player, runtime, now, creative);
		forgetWeightlessFlight(player);
		DriftGuard.tick(player);
		SpaceGravity.tick(level, player);
		if (runtime.jetpackStarved()) {
			status |= SuitState.JET_STARVED;
		}

		// 5. Bouteilles : sous 25 %, la combinaison puise dans la première bouteille non vide de l'inventaire.
		refillFromBottles(player, runtime);

		// 6. Poste de pilotage : recharge depuis l'énergie et les réservoirs du vaisseau.
		if (cockpit != null) {
			cockpit.recharge(runtime, now);
		}
		if (now - runtime.treatedTick <= 1) {
			status |= SuitState.TREATED;
		}
		runtime.status = status;
		sync(player, runtime, now);
	}

	/**
	 * Consommation du jetpack et anticheat. La poussée annoncée par le client est bornée et reçoit un plancher : en l'air,
	 * le maintien contre la gravité (planer gratuitement est impossible). Tant que le jetpack porte le joueur, le compteur
	 * de vol et la distance de chute vanilla sont remis à zéro ; dès qu'il est à court, vanilla reprend la main.
	 *
	 * <p>« En l'air » est établi par le serveur ({@link #supported}), jamais par le drapeau « au sol » du client (paquet de
	 * position vanilla ou {@code ShipLocalMovePayload}) : un client qui s'annonce au sol en plein vol paie le plancher.
	 *
	 * <p>En apesanteur, le plancher est nul : la poussée que montrent les déplacements acceptés est payée quand elle dépasse nettement
	 * l'annonce ({@link SuitRuntime#settleThrust}, {@link DriftGuard}).
	 */
	private static void tickJetpack(ServerPlayer player, SuitRuntime runtime, long now, boolean creative) {
		if (!SuitService.jetpackUsable(player, runtime)) {
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipEntity ship = attachment != null ? ServerShipAttachments.shipOf(player) : null;
		boolean airborne = !supported(player, attachment, ship);
		if (airborne) {
			runtime.lastAirborneTick = now;
		}
		double gravity = gravity(player, attachment);
		double floor = airborne ? Math.min(1.0, gravity / SuitSettings.jetpackAcceleration) : 0.0;
		double throttle = Mth.clamp(Math.max(runtime.announcedThrottle(now), floor), 0.0, 3.0);
		if (!creative) {
			runtime.burnJetpack(throttle);
			if (attachment == null && gravity <= SuitSettings.freeOrientationEnterGravity) {
				runtime.settleThrust(throttle);
			}
		}
		if (throttle > 0.0 || airborne) {
			runtime.lastJetEngagedTick = now;
			player.connection.resetFlyingTicks();
			player.resetFallDistance();
			runtime.flyingResets++;
		}
	}

	/**
	 * Contrôle de vol vanilla ({@code ServerGamePacketListenerImpl#getMaximumFlyingTicks}) : en apesanteur, il n'a pas de limite, mais
	 * compte quand même les ticks en l'air. Au retour de la gravité (champ d'un vaisseau ou d'une station, générateur rallumé), toute la
	 * dérive serait jugée d'un coup : joueur expulsé au premier tick. Compteurs remis à zéro tant que le joueur peut dériver sans tomber
	 * ({@link SuitSettings#freeOrientationExitGravity}, le seuil de {@code ZeroGravityDrift} et du vol à bord), ou que la monture qu'il
	 * pilote est sous le seuil de vanilla (elle tombe dès que la gravité agit) ; au-delà, vanilla compte normalement. À bord, le vol est
	 * jugé par {@code ServerShipAttachments}.
	 */
	private static void forgetWeightlessFlight(ServerPlayer player) {
		if (ShipAttachable.isAttached(player)) {
			return;
		}
		Entity vehicle = player.getRootVehicle();
		boolean weightless = vehicle.getControllingPassenger() == player ? vehicle.getGravity() < VANILLA_WEIGHTLESS
			: player.getGravity() <= SuitSettings.freeOrientationExitGravity;
		if (weightless) {
			player.connection.resetFlyingTicks();
		}
	}

	/**
	 * Le joueur repose-t-il sur quelque chose, d'après le serveur seul ? Attaché : un bloc du vaisseau à moins de
	 * {@link #SUPPORT_GAP} sous ses pieds locaux (bas local, celui de la physique à bord). Dans le monde : une forme de
	 * collision (bloc, entité solide, bordure, ou bloc d'un vaisseau) dans la tranche de {@link #SUPPORT_GAP} sous sa
	 * boîte, à sa position acceptée par le serveur.
	 */
	public static boolean supported(ServerPlayer player, @Nullable ShipAttachment attachment, @Nullable ShipEntity ship) {
		if (attachment != null) {
			if (ship == null || ship.isUnreadable()) {
				// Vaisseau introuvable (attache en cours de rétablissement) : prudence, le joueur n'est pas porté.
				return false;
			}
			AABB local = AttachFrames.localBox(player, attachment.actualFeet());
			return ShipLocalCollider.supportDistance(ship.getStorage(), local, SUPPORT_GAP) < SUPPORT_GAP;
		}
		AABB box = player.getBoundingBox();
		AABB below = new AABB(box.minX, box.minY - SUPPORT_GAP, box.minZ, box.maxX, box.minY, box.maxZ);
		if (!player.level().noCollision(player, below)) {
			return true;
		}
		ShipManager ships = ShipManager.get(player.level());
		if (!ships.anyIntersecting(below)) {
			return false;
		}
		for (ShipEntity near : ships.intersecting(below)) {
			if (!near.isUnreadable() && !ShipLocalCollider.isFree(near.getStorage(), near.getTransform().toLocalAabb(below))) {
				return true;
			}
		}
		return false;
	}

	/** Intensité de la gravité ressentie (blocs/tick²) : locale au vaisseau pour un joueur attaché, sinon {@link EntityGravity#felt}. */
	private static double gravity(ServerPlayer player, @Nullable ShipAttachment attachment) {
		if (attachment != null) {
			ShipEntity ship = ServerShipAttachments.shipOf(player);
			if (ship != null) {
				return ShipLocalGravity.at(ship, ship.getTransform(), player, attachment.actualFeet()).length();
			}
		}
		return EntityGravity.feltStrength(player);
	}

	private static void refillFromBottles(ServerPlayer player, SuitRuntime runtime) {
		if (runtime.oxygenFraction() < SuitSettings.lowFraction) {
			drawFromBottle(player, runtime, GasType.OXYGEN);
		}
		if (runtime.hydrogenFraction() < SuitSettings.lowFraction) {
			drawFromBottle(player, runtime, GasType.HYDROGEN);
		}
	}

	private static void drawFromBottle(ServerPlayer player, SuitRuntime runtime, GasType gas) {
		Inventory inventory = player.getInventory();
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.getItem() instanceof GasBottleItem bottle && bottle.gas() == gas && GasBottleItem.litres(stack) > 0.0) {
				double litres = GasBottleItem.litres(stack);
				double moved = gas == GasType.OXYGEN ? runtime.chargeOxygen(litres) : runtime.chargeHydrogen(litres);
				GasBottleItem.setLitres(stack, litres - moved);
				return;
			}
		}
	}

	private static void sync(ServerPlayer player, SuitRuntime runtime, long now) {
		SuitState next = runtime.snapshot();
		if (runtime.syncDue(next, now)) {
			player.setAttached(ModAttachments.SUIT, next);
			runtime.synced(next, now);
		}
	}

	/**
	 * Poste de pilotage occupé : réserve de gaz du réseau du siège et nœud de recharge du vaisseau. Seulement pour qui a accès au
	 * contenu du vaisseau (équipage, alliés, opérateurs ; docs/OWNERSHIP.md) : un non-allié assis au poste d'un autre ne respire
	 * ni ne recharge sa combinaison sur ses réservoirs et ses batteries. Du réseau, le vaisseau ne prend que le gaz public ou d'alliés
	 * de son propriétaire ({@code ConveyorNetwork#gasFor}), même amarré. Seul un siège fermé le fait
	 * ({@link ControlSeat#suppliesLifeSupport} : le poste, pas le siège de pilotage ouvert), et seulement à bord (le nœud de
	 * recharge est celui du vaisseau).
	 */
	private record Cockpit(GasPool pool, ShipSuitSupport support) {
		static @Nullable Cockpit of(ServerPlayer player) {
			if (!(player.getVehicle() instanceof ShipEntity ship) || ship.isRemoved()
				|| !AccessRules.mayAccess(player, ship.owner(), ship.ownerName())) {
				return null;
			}
			BlockPos seat = ship.seats().seatOf(player.getId());
			ShipBlockEntityHost host = ship.blockEntityHost();
			if (seat == null || host == null || !(ControlSeat.of(ship.getBlockState(seat)) instanceof ControlSeat block)
				|| !block.suppliesLifeSupport()) {
				return null;
			}
			ConveyorNetwork network = host.grid().conveyorNetwork(seat);
			GasPool pool = network != null ? network.gasFor(ship.level(), ship.owner(), ship.ownerName()) : GasPool.empty();
			return new Cockpit(pool, ship.suitSupport());
		}

		/**
		 * Recharge du tick (énergie et gaz du vaisseau), à la satisfaction électrique reçue ; la demande du tick suivant
		 * est posée tant que la combinaison n'est pas pleine.
		 */
		void recharge(SuitRuntime runtime, long now) {
			BlockDefinitions.HealingStationDefinition definition = BlockDefinitions.COCKPIT_SUIT_SUPPORT;
			boolean wantsEnergy = runtime.energySpace() > 1.0E-9;
			boolean wantsOxygen = runtime.oxygenSpace() > 1.0E-6 && pool.available(GasType.OXYGEN) > 1.0E-6;
			boolean wantsHydrogen = runtime.hydrogenSpace() > 1.0E-6 && pool.available(GasType.HYDROGEN) > 1.0E-6;
			if (wantsEnergy || wantsOxygen || wantsHydrogen) {
				support.request(now);
			}
			double satisfaction = support.satisfaction();
			if (satisfaction <= 0.0) {
				return;
			}
			double energy = runtime.chargeEnergy(definition.energyPerSecond() / 20.0 * satisfaction);
			double flow = definition.gasPerTick() * satisfaction;
			double oxygen = runtime.chargeOxygen(pool.extract(GasType.OXYGEN, Math.min(flow, runtime.oxygenSpace())));
			double hydrogen = runtime.chargeHydrogen(pool.extract(GasType.HYDROGEN, Math.min(flow, runtime.hydrogenSpace())));
			if (energy > 0.0 || oxygen > 0.0 || hydrogen > 0.0) {
				runtime.treatedTick = now;
			}
		}
	}
}
