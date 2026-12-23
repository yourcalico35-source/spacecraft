package com.spacecraft.test;

import com.spacecraft.combat.WeaponService;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.PassengerSeatBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.seat.SeatRights;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.test.OwnershipGameTests.Cast;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Sièges passagers (demande du joueur du 2026-12-22), sans aucune commande : le siège passager ({@code PassengerSeatBlock}, le siège
 * de pilotage ouvert) et la cabine passager ({@code PassengerCabinBlock}, la cabine du poste).
 * <ul>
 *   <li>À bord : pilote et passagers assis ensemble, dans tous les ordres ; un passager ne pilote jamais, même premier assis, même
 *       seul, même en envoyant à la main les paquets de pilotage, de barre d'outils ou de gâchette ; il ne prend pas les commandes
 *       quand le pilote part ; ouvert à tous les joueurs, y compris hors de l'équipage ;</li>
 *   <li>vaisseau à sièges passagers seuls : occupé, pas pilotable ; commande à distance permise avec un passager à bord ;</li>
 *   <li>siège retiré sous son occupant ; sorties, air et recharge de la combinaison comme au siège de pilotage pour l'un, comme au
 *       poste pour l'autre ;</li>
 *   <li>changement de dimension et de tranche de l'espace, scission, fusion, déconnexion, sauvegarde : chacun garde son siège ;</li>
 *   <li>grille du monde : on s'y assoit, sans barre d'outils ni gâchette.</li>
 * </ul>
 * Vaisseau : pont d'armure 5 × 5 (y = 0), un poste, un siège passager (à gauche) et une cabine passager (à droite) côte à côte vers le
 * nord, une case vide entre deux : chaque test à bord couvre les deux blocs.
 */
public class PassengerSeatGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;

	private static final BlockPos COCKPIT = new BlockPos(0, 1, 2);
	/** Siège passager ouvert. */
	private static final BlockPos LEFT = new BlockPos(2, 1, 2);
	/** Cabine passager. */
	private static final BlockPos RIGHT = new BlockPos(4, 1, 2);
	private static final BlockPos ORIGIN = new BlockPos(1, 2, 1);

	private static final PilotInput FORWARD = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
	private static final PilotInput LEFTWARD = new PilotInput(-1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
	/** Toutes les bascules et la gâchette d'un paquet de pilotage. */
	private static final int ALL_FLAGS = 0xFF;

	// --- Aides ---------------------------------------------------------------------------------------------------------

	/** Siège ouvert {@code block} en {@code seat}, regardant vers le nord. */
	private static void putSeat(ShipBlockStorage storage, Block block, BlockPos seat) {
		storage.setBlockState(seat, block.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
	}

	private static void putSeat(ShipBlockStorage storage, BlockPos seat) {
		putSeat(storage, ModBlocks.PASSENGER_SEAT, seat);
	}

	/** Écrit les 6 cases d'une cabine passager de siège {@code seat} regardant vers le nord. */
	private static void putCabin(ShipBlockStorage storage, BlockPos seat) {
		Footprints.put(storage, ModBlocks.PASSENGER_CABIN, seat, Cockpits.orientation(Direction.NORTH));
	}

	private static ShipBlockStorage deck(boolean cockpit) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		if (cockpit) {
			Cockpits.put(storage, COCKPIT, Direction.NORTH);
		}
		putSeat(storage, LEFT);
		putCabin(storage, RIGHT);
		return storage;
	}

	private static ShipEntity ship(GameTestHelper helper, Cast cast) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(true), ORIGIN);
		cast.later(ship, ship::discard);
		ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		return ship;
	}

	/** Clic droit à main vide sur un siège du vaisseau, debout sur le pont, par le serveur (vrai chemin du client). */
	private static void clickSeat(GameTestHelper helper, ServerPlayer player, ShipEntity ship, BlockPos seat) {
		RateLimits.forget(player);
		// Derrière le siège, du côté du pont.
		Direction side = seat.getX() == 0 ? Direction.EAST : Direction.WEST;
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(seat.relative(side).south(2)), 90.0F, 20.0F);
		ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, seat, side, ShipInteractPayload.Action.USE));
	}

	/** Paquets de pilotage forgés par {@code player} : direct (sans numéro) puis numéroté, bascules et gâchette comprises. */
	private static void forgePilotInput(ServerPlayer player, ShipEntity ship, PilotInput input) {
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), input, ALL_FLAGS));
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), input, ALL_FLAGS, 1));
	}

	private static PilotInput input(GameTestHelper helper, ShipEntity ship) {
		return ship.control().inputAt(helper.getLevel().getGameTime());
	}

	private static void assertSeated(GameTestHelper helper, ShipEntity ship, ServerPlayer player, BlockPos seat, String who) {
		helper.assertTrue(player.getVehicle() == ship && seat.equals(ship.seats().seatOf(player.getId())),
			who + " : attendu en " + seat.toShortString() + ", siège " + ship.seats().seatOf(player.getId()) + ", monture " + player.getVehicle());
	}

	/**
	 * {@code player}, assis en {@code seat} (siège passager), n'a aucune commande : pas de poste occupé, paquets de pilotage, de barre
	 * d'outils et de gâchette sans effet (entrée, amortisseurs, frein à main inchangés).
	 */
	private static void assertNoControls(GameTestHelper helper, ShipEntity ship, ServerPlayer player, BlockPos seat, String who) {
		long now = helper.getLevel().getGameTime();
		PilotInput before = input(helper, ship);
		boolean dampeners = ship.control().dampeners();
		boolean handbrake = ship.control().handbrake();
		boolean fire = ship.control().fireHeldAt(now);
		int queued = ship.control().pendingInputs();
		RateLimits.forget(player);
		forgePilotInput(player, ship, LEFTWARD);
		helper.assertValueEqual(input(helper, ship), before, who + " : entrée de pilotage forgée prise");
		helper.assertValueEqual(ship.control().pendingInputs(), queued, who + " : entrée numérotée mise en file");
		helper.assertTrue(ship.control().dampeners() == dampeners && ship.control().handbrake() == handbrake, who + " : bascule forgée prise");
		helper.assertTrue(ship.control().fireHeldAt(now) == fire, who + " : gâchette forgée prise");
		helper.assertTrue(SeatSession.of(player) == null, who + " : session de poste ouverte");
		helper.assertValueEqual(ToolbarService.onTrigger(player, new ToolbarTriggerPayload(ship.getId(), seat, 0)).outcome(),
			ToolbarService.Outcome.NO_COCKPIT, who + " : barre d'outils de son siège");
		helper.assertValueEqual(ToolbarService.onTrigger(player, new ToolbarTriggerPayload(ship.getId(), COCKPIT, 0)).outcome(),
			ToolbarService.Outcome.NOT_SEATED, who + " : barre d'outils du poste d'un autre");
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			if (player.getVehicle() != null) {
				player.stopRiding();
			}
			ConstructionTests.remove(helper, player);
		}
	}

	private static Probe player(GameTestHelper helper, String prefix) {
		return TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), TestPlayers.uniqueName(prefix), false);
	}

	// --- Pilote et passagers ---------------------------------------------------------------------------------------------

	/**
	 * Vaisseau de A. C (équipage) s'assoit le premier, à un siège passager : personne n'est aux commandes. A prend le poste : il
	 * pilote, C reste assis. B, hors de l'équipage, s'assoit au second siège passager : A garde ses commandes et son entrée. Les
	 * paquets forgés des deux passagers n'ont aucun effet. Trois ticks plus tard, les trois sont toujours assis. A se lève : les
	 * passagers restent assis et aucun ne prend les commandes.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void pilotAndPassengersSitTogether(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast);
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				clickSeat(helper, cast.c, ship, LEFT);
				assertSeated(helper, ship, cast.c, LEFT, "C, premier assis");
				helper.assertTrue(ship.controllingPilot() == null && ship.commander() == null, "C, passager, aux commandes");
				assertNoControls(helper, ship, cast.c, LEFT, "C seul à bord");
				clickSeat(helper, cast.a, ship, COCKPIT);
				assertSeated(helper, ship, cast.a, COCKPIT, "A");
				assertSeated(helper, ship, cast.c, LEFT, "C après l'arrivée du pilote");
				helper.assertTrue(ship.controllingPilot() == cast.a, "A, assis après C, n'est pas aux commandes");
				ShipServerHandlers.onPilotInput(cast.a, new PilotInputPayload(ship.getId(), FORWARD, 0));
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée de A");
				clickSeat(helper, cast.b, ship, RIGHT);
				assertSeated(helper, ship, cast.b, RIGHT, "B, hors de l'équipage");
				helper.assertTrue(cast.b.overlays.isEmpty(), "B : refus affiché " + cast.b.overlays);
				assertSeated(helper, ship, cast.a, COCKPIT, "A après l'arrivée de B");
				helper.assertTrue(ship.controllingPilot() == cast.a, "A n'est plus aux commandes après l'arrivée de B");
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée de A après l'arrivée de B");
				assertNoControls(helper, ship, cast.c, LEFT, "C avec un pilote");
				assertNoControls(helper, ship, cast.b, RIGHT, "B avec un pilote");
			}))
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				assertSeated(helper, ship, cast.a, COCKPIT, "A trois ticks plus tard");
				assertSeated(helper, ship, cast.b, RIGHT, "B trois ticks plus tard");
				assertSeated(helper, ship, cast.c, LEFT, "C trois ticks plus tard");
				helper.assertTrue(!cast.b.shown(SeatRights.STAND_UP_MESSAGE) && !cast.b.shown(SeatRights.STAY_MESSAGE), "B : message de lever");
				helper.assertValueEqual(ship.seats().occupantIds().length, 3, "occupants");
				ShipServerHandlers.onPilotInput(cast.a, new PilotInputPayload(ship.getId(), FORWARD, 0));
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée de A trois ticks plus tard");
				cast.a.stopRiding();
				helper.assertTrue(ship.controllingPilot() == null, "un passager a pris les commandes au départ de A");
				helper.assertTrue(input(helper, ship).isZero(), "entrée de A gardée après son départ");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				assertSeated(helper, ship, cast.c, LEFT, "C après le départ du pilote");
				assertSeated(helper, ship, cast.b, RIGHT, "B après le départ du pilote");
				helper.assertTrue(ship.controllingPilot() == null, "un passager aux commandes sans pilote");
				assertNoControls(helper, ship, cast.c, LEFT, "C sans pilote");
			}))
			.thenSucceed();
	}

	/**
	 * Vol (vitesses imposées au vaisseau, qui avance et tourne) : le pilote et les deux passagers le suivent, chaque passager à l'œil de
	 * son siège, et la commande forgée à chaque tick par l'un d'eux n'est jamais prise.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void passengersFollowTheFlight(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(true), new BlockPos(1, 14, 1));
		Probe pilot = player(helper, "pilot");
		Probe left = player(helper, "left");
		Probe right = player(helper, "right");
		helper.assertValueEqual(ship.trySeat(left, LEFT), InteractionResult.SUCCESS, "passager de gauche");
		helper.assertValueEqual(ship.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
		helper.assertValueEqual(ship.trySeat(right, RIGHT), InteractionResult.SUCCESS, "passager de droite");
		ship.setVelocity(new Vector3d(3.0, 1.0, 0.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.8, 0.0));
		Vec3 start = left.position();
		for (int tick = 1; tick <= 18; tick++) {
			helper.runAfterDelay(tick, () -> forgePilotInput(left, ship, LEFTWARD));
		}
		helper.runAfterDelay(20, () -> {
			try {
				assertSeated(helper, ship, pilot, COCKPIT, "pilote en vol");
				assertSeated(helper, ship, left, LEFT, "passager de gauche en vol");
				assertSeated(helper, ship, right, RIGHT, "passager de droite en vol");
				helper.assertTrue(left.position().distanceTo(start) > 1.0, "le vaisseau n'a pas bougé : " + left.position().distanceTo(start));
				for (ServerPlayer passenger : List.of(left, right)) {
					BlockPos seat = ship.seats().seatOf(passenger.getId());
					ControlSeat block = ControlSeat.of(ship.getBlockState(seat));
					// Sièges tournés vers le nord : l'arrière est le sud.
					Vec3 eye = Vec3.atCenterOf(seat).add(0.0, block.eyeUp(), block.eyeBack());
					Vec3 local = ship.getTransform().toLocal(passenger.getEyePosition());
					helper.assertTrue(local.distanceTo(eye) < 0.1, "œil hors du siège " + seat.toShortString() + " : " + local + " au lieu de " + eye);
				}
				helper.assertTrue(input(helper, ship).isZero(), "entrée forgée prise en vol : " + input(helper, ship));
			} finally {
				remove(helper, pilot, left, right);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Changer de siège à bord (délai entre deux changements respecté) : le passager qui passe au poste libre prend les commandes ;
	 * revenu au siège passager, il les perd et son entrée tombe. Un siège occupé est refusé, avec le message du siège passager.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void changingSeatChangesTheRole(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(true), ORIGIN);
		Probe one = player(helper, "one");
		Probe two = player(helper, "two");
		Runnable cleanup = () -> {
			remove(helper, one, two);
			ship.discard();
		};
		helper.startSequence()
			.thenExecute(guarded(cleanup, () -> {
				helper.assertValueEqual(ship.trySeat(one, LEFT), InteractionResult.SUCCESS, "un au siège passager");
				helper.assertTrue(ship.trySeat(two, LEFT) != InteractionResult.SUCCESS && two.getVehicle() == null, "deux sur le même siège");
				helper.assertTrue(two.shown("message.spacecraft.passenger_seat.occupied"), "message du siège occupé : " + two.overlays);
			}))
			.thenExecuteAfter(ShipEntity.SEAT_CHANGE_COOLDOWN_TICKS, guarded(cleanup, () -> {
				helper.assertValueEqual(ship.trySeat(one, COCKPIT), InteractionResult.SUCCESS, "du siège passager au poste");
				assertSeated(helper, ship, one, COCKPIT, "un");
				helper.assertTrue(ship.controllingPilot() == one && ship.seats().isFree(LEFT), "un pas aux commandes, ou son siège encore pris");
			}))
			.thenExecuteAfter(ShipEntity.SEAT_CHANGE_COOLDOWN_TICKS, guarded(cleanup, () -> {
				ship.applyPilotInput(FORWARD, false);
				helper.assertValueEqual(ship.trySeat(one, RIGHT), InteractionResult.SUCCESS, "du poste au siège passager");
				helper.assertTrue(ship.controllingPilot() == null, "encore aux commandes depuis le siège passager");
				helper.assertTrue(input(helper, ship).isZero(), "entrée gardée après avoir quitté le poste");
				helper.assertTrue(ship.trySeat(two, RIGHT) != InteractionResult.SUCCESS && two.getVehicle() == null, "deux dans la même cabine");
				helper.assertTrue(two.shown("message.spacecraft.passenger_cabin.occupied"), "message de la cabine occupée : " + two.overlays);
				helper.assertValueEqual(ship.trySeat(two, COCKPIT), InteractionResult.SUCCESS, "deux au poste");
				helper.assertTrue(ship.controllingPilot() == two, "deux pas aux commandes");
				assertSeated(helper, ship, one, RIGHT, "un, passager de deux");
			}))
			.thenExecute(cleanup)
			.thenSucceed();
	}

	/** Étape d'une séquence qui range le test si elle échoue (l'erreur est relancée). */
	private static Runnable guarded(Runnable cleanup, Runnable body) {
		return () -> {
			try {
				body.run();
			} catch (RuntimeException | Error failure) {
				cleanup.run();
				throw failure;
			}
		};
	}

	/**
	 * Montée sans siège désigné ({@code /ride}) sur le vaisseau de A : A va au poste, B, hors de l'équipage, à un siège passager ; un
	 * troisième prend le dernier siège passager plutôt que rien ; vaisseau plein : refus.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 20)
	public void boardingWithoutAChosenSeat(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast);
		helper.startSequence()
			.thenExecuteAfter(1, cast.last(helper, () -> {
				helper.assertTrue(cast.b.startRiding(ship), "B refusé alors qu'un siège passager est libre");
				assertSeated(helper, ship, cast.b, LEFT, "B");
				helper.assertTrue(cast.a.startRiding(ship), "A refusé");
				assertSeated(helper, ship, cast.a, COCKPIT, "A");
				helper.assertTrue(ship.controllingPilot() == cast.a, "A pas aux commandes");
				helper.assertTrue(cast.c.startRiding(ship), "C refusé alors qu'un siège passager est libre");
				assertSeated(helper, ship, cast.c, RIGHT, "C");
				helper.assertTrue(!cast.op.startRiding(ship) && cast.op.getVehicle() == null, "O monté dans un vaisseau plein");
			}))
			.thenSucceed();
	}

	// --- Vaisseau sans poste, commande à distance --------------------------------------------------------------------------

	/**
	 * Vaisseau à sièges passagers seuls : on s'y assoit, il compte comme occupé, mais il n'a ni poste, ni commandes de vol, ni
	 * commandant. Son siège retiré, l'occupant se lève et l'autre passager reste assis.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void passengerSeatsAloneDoNotPilot(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(false), ORIGIN);
		Probe one = player(helper, "one");
		Probe two = player(helper, "two");
		try {
			helper.assertValueEqual(ship.trySeat(one, LEFT), InteractionResult.SUCCESS, "un");
			helper.assertValueEqual(ship.trySeat(two, RIGHT), InteractionResult.SUCCESS, "deux");
			helper.assertValueEqual(ship.seats().cockpitCount(), 0, "postes");
			helper.assertTrue(!ship.seats().hasControls() && !ship.isFlightControlActive(), "vaisseau pilotable sans poste");
			helper.assertTrue(ship.controllingPilot() == null && ship.commander() == null && !ship.seats().hasCommander(), "un passager commande");
			helper.assertTrue(ship.seats().isOccupied(), "vaisseau compté comme vide");
			assertNoControls(helper, ship, one, LEFT, "un");
			ship.setBlockState(LEFT, Blocks.AIR.defaultBlockState());
			helper.assertTrue(one.getVehicle() == null && ship.seats().seatOf(one.getId()) == null, "un encore assis à un siège retiré");
			helper.assertTrue(!ship.seats().isSeat(LEFT), "siège retiré encore suivi");
			assertSeated(helper, ship, two, RIGHT, "deux");
			helper.assertTrue(ship.controllingPilot() == null, "deux aux commandes");
		} finally {
			remove(helper, one, two);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Drone : un passager à bord n'empêche pas la prise en main à distance et ne met pas fin à la session ; il ne la gêne pas non plus
	 * en s'asseyant pendant qu'elle dure. S'il passe au siège de pilotage, il l'emporte comme tout pilote assis.
	 */
	@GameTest(environment = RemoteControlGameTests.REMOTE, maxTicks = 100)
	public void remotePilotCarriesPassengers(GameTestHelper helper) {
		Probe remote = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "remote", false);
		Probe first = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "first", true);
		Probe second = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "second", true);
		// Sièges derrière la dalle du drone de test, sur leur propre pont.
		BlockPos firstSeat = new BlockPos(1, 1, 6);
		BlockPos secondSeat = new BlockPos(3, 1, 6);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, remote, storage -> {
			TopologyTests.box(storage, new BlockPos(0, 0, 5), new BlockPos(4, 0, 7), TopologyTests.armor());
			putSeat(storage, firstSeat);
			putCabin(storage, secondSeat);
		});
		ShipEntity ship = drone.ship();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertValueEqual(ship.trySeat(first, firstSeat), InteractionResult.SUCCESS, "premier passager");
				helper.assertTrue(RemoteControlGameTests.take(remote, drone), "prise en main refusée avec un passager : " + remote.messages);
				helper.assertTrue(ship.commander() == remote, "pilote distant pas aux commandes");
				remote.clearMessages();
				helper.assertValueEqual(ship.trySeat(second, secondSeat), InteractionResult.SUCCESS, "second passager");
				helper.assertTrue(RemoteSessions.hasSession(remote) && ship.commander() == remote, "session finie à l'arrivée d'un passager");
				forgePilotInput(second, ship, LEFTWARD);
				helper.assertTrue(input(helper, ship).isZero(), "entrée forgée d'un passager prise");
				ShipServerHandlers.onPilotInput(remote, new PilotInputPayload(ship.getId(), FORWARD, 0));
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée du pilote distant");
			})
			.thenExecuteAfter(ShipEntity.SEAT_CHANGE_COOLDOWN_TICKS, () -> {
				helper.assertTrue(RemoteSessions.hasSession(remote), "session finie, passagers assis : " + remote.messages);
				helper.assertValueEqual(ship.trySeat(second, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS, "du siège passager au siège de pilotage");
				RemoteControlGameTests.assertTold(helper, remote, RemoteControlGameTests.ended(RemoteEnd.SEATED_PILOT), "pilote assis");
				RemoteControlGameTests.assertReleased(helper, remote, ship);
				helper.assertTrue(ship.controllingPilot() == second, "second pas aux commandes");
				assertSeated(helper, ship, first, firstSeat, "premier passager");
				RemoteControlGameTests.cleanup(helper, List.of(remote, first, second), ship);
			})
			.thenSucceed();
	}

	// --- Descente, combinaison -----------------------------------------------------------------------------------------------

	/**
	 * Siège passager : mêmes sorties que le siège de pilotage, dans le même ordre, quand on les bouche une à une : devant, deux cases
	 * devant, à droite, à gauche, derrière.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void seatExitsLikeThePilotSeat(GameTestHelper helper) {
		BlockPos seat = new BlockPos(2, 1, 3);
		List<BlockPos> exits = List.of(seat.north(), seat.north(2), seat.east(), seat.west(), seat.south());
		for (int blocked = 0; blocked < exits.size(); blocked++) {
			List<Vec3> feet = new ArrayList<>();
			for (Block block : List.of(ModBlocks.PILOT_SEAT, ModBlocks.PASSENGER_SEAT)) {
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 5), TopologyTests.armor());
				putSeat(storage, block, seat);
				for (BlockPos blocker : exits.subList(0, blocked)) {
					TopologyTests.box(storage, blocker, blocker.above(), TopologyTests.armor());
				}
				ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
				Probe passenger = player(helper, "exit");
				try {
					helper.assertValueEqual(ship.trySeat(passenger, seat), InteractionResult.SUCCESS, block + " : assis, " + blocked + " sortie(s) bouchée(s)");
					float health = passenger.getHealth();
					passenger.stopRiding();
					helper.assertTrue(passenger.isAlive() && passenger.getHealth() == health, block + " : blessé en descendant");
					helper.assertTrue(ship.seats().isEmpty(), block + " : siège encore pris");
					feet.add(ship.getTransform().toLocal(passenger.position()));
				} finally {
					remove(helper, passenger);
					ship.discard();
				}
			}
			helper.assertTrue(feet.get(0).distanceTo(feet.get(1)) < 0.01, blocked + " sortie(s) bouchée(s) : siège passager vers " + feet.get(1)
				+ ", siège de pilotage vers " + feet.get(0));
			Vec3 expected = Vec3.atBottomCenterOf(exits.get(blocked));
			helper.assertTrue(feet.get(1).distanceTo(expected) < 0.2, blocked + " sortie(s) bouchée(s) : " + feet.get(1) + " au lieu de " + expected);
		}
		helper.succeed();
	}

	/**
	 * Forme du siège passager : assise, dossier, appui-tête et accoudoirs du siège de pilotage, sans les deux consoles ni les deux
	 * manches ; la même, tournée, dans chaque orientation.
	 */
	@GameTest(maxTicks = 5)
	public void seatShapeHasNoControls(GameTestHelper helper) {
		VoxelShape northPilot = shape(helper, ModBlocks.PILOT_SEAT, Direction.NORTH);
		VoxelShape northPassenger = shape(helper, ModBlocks.PASSENGER_SEAT, Direction.NORTH);
		// Points en pixels de modèle, siège tourné vers le nord : assise, dossier, appui-tête, accoudoirs, puis consoles et manches.
		for (Vec3 kept : List.of(new Vec3(8, 6, 7), new Vec3(8, 9, 13), new Vec3(8, 14, 13), new Vec3(2, 9, 6), new Vec3(14, 9, 6))) {
			helper.assertTrue(solid(northPilot, kept) && solid(northPassenger, kept), "pièce du siège absente en " + kept);
		}
		for (Vec3 control : List.of(new Vec3(3, 11, 5), new Vec3(13, 11, 5), new Vec3(2.5, 13, 9), new Vec3(13.5, 13, 9))) {
			helper.assertTrue(solid(northPilot, control), "commande du siège de pilotage absente en " + control);
			helper.assertTrue(!solid(northPassenger, control), "commande encore dans la forme du siège passager en " + control);
		}
		for (Direction facing : Direction.values()) {
			VoxelShape pilot = shape(helper, ModBlocks.PILOT_SEAT, facing);
			VoxelShape passenger = shape(helper, ModBlocks.PASSENGER_SEAT, facing);
			helper.assertTrue(!Shapes.joinIsNotEmpty(passenger, pilot, BooleanOp.ONLY_FIRST), facing + " : le siège passager dépasse du siège de pilotage");
			helper.assertTrue(Math.abs(volume(pilot) - volume(northPilot)) < 1.0E-6 && Math.abs(volume(passenger) - volume(northPassenger)) < 1.0E-6,
				facing + " : volumes " + volume(pilot) + " et " + volume(passenger) + " au lieu de " + volume(northPilot) + " et " + volume(northPassenger));
		}
		helper.succeed();
	}

	private static boolean solid(VoxelShape shape, Vec3 pixels) {
		return shape.toAabbs().stream().anyMatch(box -> box.contains(pixels.scale(1.0 / 16.0)));
	}

	private static double volume(VoxelShape shape) {
		return shape.toAabbs().stream().mapToDouble(box -> box.getXsize() * box.getYsize() * box.getZsize()).sum();
	}

	private static VoxelShape shape(GameTestHelper helper, Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing).getCollisionShape(helper.getLevel(), BlockPos.ZERO);
	}

	/** Cabine passager : sorties du poste, dans le même ordre : à droite, puis à gauche si la droite est bouchée, puis derrière. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void cabinExitsLikeTheCockpit(GameTestHelper helper) {
		BlockPos seat = new BlockPos(1, 1, 2);
		List<BlockPos> exits = List.of(seat.east(), seat.west(), seat.south(2));
		for (int blocked = 0; blocked < exits.size(); blocked++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 4), TopologyTests.armor());
			putCabin(storage, seat);
			for (BlockPos blocker : exits.subList(0, blocked)) {
				storage.setBlockState(blocker, TopologyTests.armor());
			}
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
			Probe passenger = player(helper, "exit");
			try {
				helper.assertValueEqual(ship.trySeat(passenger, seat), InteractionResult.SUCCESS, "assis, " + blocked + " sortie(s) bouchée(s)");
				float health = passenger.getHealth();
				passenger.stopRiding();
				Vec3 feet = ship.getTransform().toWorld(Vec3.atBottomCenterOf(exits.get(blocked)));
				helper.assertTrue(passenger.position().distanceTo(feet) < 0.2, blocked + " sortie(s) bouchée(s) : " + passenger.position() + " au lieu de " + feet);
				helper.assertTrue(passenger.isAlive() && passenger.getHealth() == health, "blessé en descendant");
				helper.assertTrue(ship.seats().isEmpty(), "siège encore pris");
			} finally {
				remove(helper, passenger);
				ship.discard();
			}
		}
		helper.succeed();
	}

	/** Cabine passager : comme au poste, le passager respire l'oxygène du vaisseau et l'énergie de sa combinaison remonte. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void cabinSuppliesTheSuit(GameTestHelper helper) {
		suitSupport(helper, true);
	}

	/** Siège passager ouvert : comme au siège de pilotage, ni oxygène du vaisseau ni recharge ; la combinaison vit sur ses réserves. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void openSeatDoesNotSupplyTheSuit(GameTestHelper helper) {
		suitSupport(helper, false);
	}

	/**
	 * Un étranger à l'équipage, assis dans la cabine de A : ni oxygène du vaisseau ni recharge. Le vaisseau devient le sien : la même
	 * cabine le recharge et lui donne l'oxygène.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void cabinDoesNotSupplyAStranger(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		BlockPos seat = new BlockPos(1, 1, 2);
		ShipEntity ship = suitShip(helper, seat, true);
		cast.later(ship, ship::discard);
		ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		GasTankBlockEntity oxygen = TopologyTests.hosted(helper, ship, seat.below(), GasTankBlockEntity.class);
		SuitRuntime suit = halfCharged(cast.b);
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> helper.assertValueEqual(ship.trySeat(cast.b, seat), InteractionResult.SUCCESS, "B assis")))
			.thenExecuteAfter(25, cast.guard(helper, () -> {
				assertSeated(helper, ship, cast.b, seat, "B");
				helper.assertTrue((suit.status() & SuitState.IN_COCKPIT) == 0, "B soutenu par la cabine de A");
				helper.assertTrue(suit.energy() <= 0.5, "combinaison de B rechargée par la cabine de A : " + suit.energy());
				helper.assertTrue(oxygen.litres() >= 1_000, "B respire l'oxygène de A : " + oxygen.litres());
				ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			}))
			.thenExecuteAfter(25, cast.last(helper, () -> {
				helper.assertTrue((suit.status() & SuitState.IN_COCKPIT) != 0, "B à bord de son vaisseau : cabine non reconnue");
				helper.assertTrue(suit.energy() > 0.5, "énergie de B, à bord de son vaisseau : " + suit.energy());
				helper.assertTrue(oxygen.litres() < 1_000, "oxygène du vaisseau de B : " + oxygen.litres());
			}))
			.thenSucceed();
	}

	/** Pont à batterie pleine et réservoir de 1 000 L d'oxygène sous le siège {@code seat} : cabine, ou siège ouvert. */
	private static ShipEntity suitShip(GameTestHelper helper, BlockPos seat, boolean cabin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 4), TopologyTests.armor());
		BlockPos battery = seat.east();
		BlockPos tank = seat.below();
		if (cabin) {
			putCabin(storage, seat);
		} else {
			putSeat(storage, seat);
		}
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(tank, ModBlocks.OXYGEN_TANK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		TopologyTests.hosted(helper, ship, tank, GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 1_000);
		return ship;
	}

	/** Combinaison de {@code player} : casque fermé, oxygène plein, moitié de l'énergie. */
	private static SuitRuntime halfCharged(ServerPlayer player) {
		SuitRuntime suit = SuitService.runtime(player);
		suit.setEnergy(0.5);
		suit.setOxygen(SuitSettings.oxygenCapacity);
		suit.set(SuitState.HELMET_CLOSED, true);
		return suit;
	}

	private static void suitSupport(GameTestHelper helper, boolean cabin) {
		BlockPos seat = new BlockPos(1, 1, 2);
		ShipEntity ship = suitShip(helper, seat, cabin);
		GasTankBlockEntity oxygen = TopologyTests.hosted(helper, ship, seat.below(), GasTankBlockEntity.class);
		Probe passenger = player(helper, "suit");
		SuitRuntime suit = halfCharged(passenger);
		helper.assertValueEqual(ship.trySeat(passenger, seat), InteractionResult.SUCCESS, "assis");
		helper.runAfterDelay(101, () -> {
			try {
				helper.assertValueEqual((suit.status() & SuitState.IN_COCKPIT) != 0, cabin, "cabine fermée reconnue");
				if (!cabin) {
					helper.assertTrue(suit.energy() <= 0.5, "combinaison rechargée par un siège ouvert : " + suit.energy());
					helper.assertTrue(oxygen.litres() >= 1_000, "oxygène du vaisseau respiré depuis un siège ouvert : " + oxygen.litres());
				} else {
					helper.assertTrue(suit.energy() > 0.5 + 0.24, "énergie en 5 s : " + suit.energy());
					helper.assertValueEqual(suit.oxygen(), SuitSettings.oxygenCapacity, "réserve de la combinaison");
					helper.assertTrue(oxygen.litres() < 1_000 - 90 * SuitSettings.breathPerTick, "oxygène du vaisseau : " + oxygen.litres());
				}
			} finally {
				remove(helper, passenger);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Changement de vaisseau ou de niveau ----------------------------------------------------------------------------------

	/** Passagers et pilote rassis chacun à son siège dans {@code ship}, le pilote seul aux commandes. */
	private static void assertCrew(GameTestHelper helper, ShipEntity ship, ServerPlayer pilot, ServerPlayer left, ServerPlayer right, String when) {
		assertSeated(helper, ship, left, LEFT, when + " : passager de gauche");
		assertSeated(helper, ship, pilot, COCKPIT, when + " : pilote");
		assertSeated(helper, ship, right, RIGHT, when + " : passager de droite");
		helper.assertTrue(ship.controllingPilot() == pilot, when + " : pilote pas aux commandes");
		helper.assertValueEqual(ship.seats().occupantIds().length, 3, when + " : occupants");
	}

	/** Changement de dimension : les trois occupants arrivent assis, chacun à son siège, le pilote (assis le deuxième) aux commandes. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void dimensionChangeKeepsEveryone(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = TopologyTests.spawn(helper, deck(true), ORIGIN);
		Probe left = player(helper, "left");
		Probe pilot = player(helper, "pilot");
		Probe right = player(helper, "right");
		Vec3 destination = new Vec3(ship.getX(), 170.0, ship.getZ());
		ShipEntity[] arrived = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore prêts"))
			.thenExecute(() -> {
				helper.assertValueEqual(ship.trySeat(left, LEFT), InteractionResult.SUCCESS, "gauche");
				helper.assertValueEqual(ship.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
				helper.assertValueEqual(ship.trySeat(right, RIGHT), InteractionResult.SUCCESS, "droite");
				arrived[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(arrived[0] != null && arrived[0].level() == nether, "transfert refusé");
				assertCrew(helper, arrived[0], pilot, left, right, "à l'arrivée");
			})
			.thenExecuteAfter(5, () -> {
				try {
					assertCrew(helper, arrived[0], pilot, left, right, "cinq ticks plus tard");
					assertNoControls(helper, arrived[0], left, LEFT, "passager de gauche dans le Nether");
				} finally {
					remove(helper, pilot, left, right);
					arrived[0].discard();
					OrbitGameTests.forceNether(nether, destination, false);
				}
			})
			.thenSucceed();
	}

	/** Tranches de l'espace : le vaisseau piloté monte de la tranche 0 (End) à la 1 (Nether) avec ses passagers, chacun à son siège. */
	@GameTest(environment = "spacecraft-test:space_slices", maxTicks = 3000)
	public void spaceLayerChangeKeepsEveryone(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		BlockPos base = helper.absolutePos(new BlockPos(2, 0, 2));
		Vec3 start = new Vec3(base.getX() + 0.5, 2040.0, base.getZ() + 0.5 + 64.0);
		Vec3 arrival = new Vec3(start.x, -2020.0, start.z);
		ShipEntity original = TopologyTests.spawn(helper, deck(true), ORIGIN);
		Probe left = player(helper, "left");
		Probe pilot = player(helper, "pilot");
		Probe right = player(helper, "right");
		ShipEntity[] ship = new ShipEntity[1];
		UUID uuid = original.getUUID();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, start) && OrbitGameTests.netherReady(nether, arrival),
				"chunks pas encore prêts"))
			.thenExecute(() -> {
				helper.assertValueEqual(original.trySeat(left, LEFT), InteractionResult.SUCCESS, "gauche");
				helper.assertValueEqual(original.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
				helper.assertValueEqual(original.trySeat(right, RIGHT), InteractionResult.SUCCESS, "droite");
				ship[0] = ShipTransfer.transfer(original, end, start, null);
				helper.assertTrue(ship[0] != null, "mise en place dans l'End refusée");
				assertCrew(helper, ship[0], pilot, left, right, "dans l'End");
				ship[0].setVelocity(new Vector3d(0.0, 20.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, uuid) != null, "pas encore passé, y " + ship[0].getY()))
			.thenExecuteAfter(3, () -> {
				ShipEntity arrived = EarthTransitGameTests.shipIn(nether, uuid);
				try {
					helper.assertTrue(arrived != null, "vaisseau absent de la tranche 1");
					assertCrew(helper, arrived, pilot, left, right, "dans la tranche 1");
				} finally {
					remove(helper, pilot, left, right);
					if (arrived != null) {
						arrived.discard();
					}
					OrbitGameTests.forceNether(nether, arrival, false);
					OrbitGameTests.forceNether(end, start, false);
				}
			})
			.thenSucceed();
	}

	/**
	 * Scission : le morceau détaché emporte un siège passager et son occupant ; celui-ci y reste assis, sans commandes (le morceau
	 * n'est pas pilotable) ; le pilote et l'autre passager restent dans le reste, le pilote aux commandes avec son entrée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void splitKeepsEveryoneSeated(GameTestHelper helper) {
		ShipBlockStorage storage = deck(true);
		storage.setBlockState(new BlockPos(5, 0, 2), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(6, 0, 1), new BlockPos(7, 0, 3), TopologyTests.armor());
		BlockPos far = new BlockPos(7, 1, 2);
		putCabin(storage, far);
		// Au-dessus du plafond de barrières : le pont dépasse la zone du test.
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 10, 0));
		Probe apart = player(helper, "apart");
		Probe pilot = player(helper, "pilot");
		Probe left = player(helper, "left");
		helper.assertValueEqual(ship.trySeat(apart, far), InteractionResult.SUCCESS, "passager du morceau");
		helper.assertValueEqual(ship.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
		helper.assertValueEqual(ship.trySeat(left, LEFT), InteractionResult.SUCCESS, "passager du reste");
		ship.applyPilotInput(FORWARD, false);
		TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
		ShipEntity child = TopologyTests.onlyChild(helper, ship);
		helper.runAfterDelay(3, () -> {
			try {
				assertSeated(helper, child, apart, far, "passager du morceau");
				helper.assertTrue(child.controllingPilot() == null && !child.seats().hasControls(), "morceau sans poste pilotable");
				forgePilotInput(apart, child, LEFTWARD);
				helper.assertTrue(child.control().inputAt(helper.getLevel().getGameTime()).isZero(), "le passager pilote le morceau");
				assertSeated(helper, ship, pilot, COCKPIT, "pilote du reste");
				assertSeated(helper, ship, left, LEFT, "passager du reste");
				helper.assertTrue(ship.controllingPilot() == pilot, "pilote pas aux commandes du reste");
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée du pilote");
			} finally {
				remove(helper, apart, pilot, left);
				child.discard();
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Fusion : le vaisseau absorbé porte un passager, assis avant tout le monde ; il passe dans le survivant à son siège, le pilote du
	 * survivant reste aux commandes.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void mergeKeepsEveryoneSeated(GameTestHelper helper) {
		BlockPos survivorBlock = new BlockPos(5, 0, 2);
		ShipBlockStorage large = deck(true);
		large.setBlockState(survivorBlock, merge(Direction.EAST));
		ShipEntity survivor = TopologyTests.spawn(helper, large, new BlockPos(0, 10, 0));
		ShipBlockStorage small = new ShipBlockStorage();
		small.setBlockState(BlockPos.ZERO, merge(Direction.WEST));
		TopologyTests.box(small, new BlockPos(1, 0, -1), new BlockPos(3, 0, 1), TopologyTests.armor());
		BlockPos seat = new BlockPos(2, 1, 0);
		putSeat(small, seat);
		ShipEntity absorbed = TopologyTests.spawn(helper, small, new BlockPos(1, 26, 1));
		Probe guest = player(helper, "guest");
		Probe pilot = player(helper, "pilot");
		Probe left = player(helper, "left");
		helper.assertValueEqual(absorbed.trySeat(guest, seat), InteractionResult.SUCCESS, "passager de l'absorbé");
		helper.assertValueEqual(survivor.trySeat(left, LEFT), InteractionResult.SUCCESS, "passager du survivant");
		helper.assertValueEqual(survivor.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
		ShipMergeGameTests.align(survivor, survivorBlock, Direction.EAST, absorbed, BlockPos.ZERO, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		BlockPos moved = LocalMapping.merge(AxisRotation.IDENTITY, BlockPos.ZERO, survivorBlock, Direction.EAST).apply(seat);
		helper.assertValueEqual(MergeService.merge(survivor, survivorBlock, absorbed, BlockPos.ZERO), MergeService.Result.MERGED, "fusion");
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertTrue(survivor.seats().isPassengerSeat(moved), "siège passager repris en " + moved.toShortString());
				assertSeated(helper, survivor, guest, moved, "passager de l'absorbé");
				assertSeated(helper, survivor, left, LEFT, "passager du survivant");
				assertSeated(helper, survivor, pilot, COCKPIT, "pilote");
				helper.assertTrue(survivor.controllingPilot() == pilot, "pilote pas aux commandes");
			} finally {
				remove(helper, guest, pilot, left);
				survivor.discard();
				if (!absorbed.isRemoved()) {
					absorbed.discard();
				}
			}
			helper.succeed();
		});
	}

	private static BlockState merge(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(MergeBlock.MERGE, MergeBlock.MergeState.IDLE);
	}

	// --- Déconnexion, sauvegarde ------------------------------------------------------------------------------------------------

	/**
	 * Un passager se déconnecte puis revient : les autres restent assis et le pilote garde ses commandes ; il se rassoit à sa
	 * place. Le pilote se déconnecte : les passagers restent assis et aucun ne prend les commandes.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void reconnectionLeavesTheOthersSeated(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast);
		Probe[] back = new Probe[1];
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				helper.assertValueEqual(ship.trySeat(cast.b, LEFT), InteractionResult.SUCCESS, "B");
				helper.assertValueEqual(ship.trySeat(cast.a, COCKPIT), InteractionResult.SUCCESS, "A");
				helper.assertValueEqual(ship.trySeat(cast.c, RIGHT), InteractionResult.SUCCESS, "C");
				ship.applyPilotInput(FORWARD, false);
				back[0] = TestPlayers.reconnect(helper, cast.b, new BlockPos(6, 1, 6));
				cast.later(back[0], () -> TestPlayers.disconnect(helper, back[0]));
				helper.assertTrue(ship.seats().isFree(LEFT), "siège de B encore pris après son départ");
				helper.assertValueEqual(input(helper, ship), FORWARD, "entrée de A perdue au départ de B");
			}))
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				assertSeated(helper, ship, cast.a, COCKPIT, "A après la reconnexion de B");
				assertSeated(helper, ship, cast.c, RIGHT, "C après la reconnexion de B");
				helper.assertTrue(ship.controllingPilot() == cast.a, "A n'est plus aux commandes");
				helper.assertValueEqual(ship.trySeat(back[0], LEFT), InteractionResult.SUCCESS, "B revenu");
				assertCrew(helper, ship, cast.a, back[0], cast.c, "B revenu");
				TestPlayers.disconnect(helper, cast.a);
				helper.assertTrue(ship.controllingPilot() == null, "un passager a pris les commandes du pilote déconnecté");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				assertSeated(helper, ship, back[0], LEFT, "B sans pilote");
				assertSeated(helper, ship, cast.c, RIGHT, "C sans pilote");
				assertNoControls(helper, ship, cast.c, RIGHT, "C sans pilote");
			}))
			.thenSucceed();
	}

	/**
	 * Sauvegarde : le vaisseau relu garde ses sièges, chacun de son espèce, et les six cases de la cabine ; un passager puis un pilote
	 * s'y rassoient.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void seatsSurviveAReload(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(true), ORIGIN);
		Probe passenger = player(helper, "passenger");
		Probe pilot = player(helper, "pilot");
		helper.assertValueEqual(ship.trySeat(passenger, LEFT), InteractionResult.SUCCESS, "passager avant");
		CompoundTag saved = DockingGameTests.save(helper, ship);
		passenger.stopRiding();
		ship.setRemoved(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		ShipEntity[] reloaded = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> reloaded[0] = DockingGameTests.reload(helper, saved))
			.thenExecuteAfter(2, () -> {
				ShipEntity loaded = reloaded[0];
				try {
					helper.assertTrue(loaded.seats().isPassengerSeat(LEFT) && loaded.seats().isPassengerSeat(RIGHT), "sièges passagers relus");
					helper.assertTrue(loaded.seats().cockpitCount() == 1 && loaded.seats().isCockpit(COCKPIT), "poste relu");
					helper.assertTrue(loaded.seats().isEmpty(), "siège pris au rechargement");
					for (BlockPos cell : Footprints.cells(ModBlocks.PASSENGER_CABIN, RIGHT, Cockpits.orientation(Direction.NORTH))) {
						helper.assertTrue(loaded.getBlockState(cell).is(ModBlocks.PASSENGER_CABIN), "case perdue en " + cell.toShortString());
					}
					helper.assertTrue(loaded.getBlockState(LEFT).is(ModBlocks.PASSENGER_SEAT), "siège passager perdu");
					TopologyTests.hosted(helper, loaded, LEFT, PassengerSeatBlockEntity.class);
					TopologyTests.hosted(helper, loaded, RIGHT, PassengerSeatBlockEntity.class);
					helper.assertValueEqual(loaded.trySeat(passenger, LEFT), InteractionResult.SUCCESS, "passager rassis");
					helper.assertTrue(loaded.controllingPilot() == null, "passager aux commandes du vaisseau relu");
					helper.assertValueEqual(loaded.trySeat(pilot, COCKPIT), InteractionResult.SUCCESS, "pilote");
					helper.assertTrue(loaded.controllingPilot() == pilot, "pilote pas aux commandes du vaisseau relu");
				} finally {
					remove(helper, passenger, pilot);
					loaded.discard();
				}
			})
			.thenSucceed();
	}

	// --- Grille du monde ------------------------------------------------------------------------------------------------------------

	/**
	 * Base au sol : un joueur s'assoit au siège passager posé par un autre (ouvert à tous), sans barre d'outils ni gâchette ; son
	 * siège n'ouvre pas de terminal ; il y reste, puis Maj le fait descendre devant et la monture disparaît.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void worldSeatIsJustASeat(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		worldSeat(helper, seat, seat.north(), () -> helper.setBlock(seat, ModBlocks.PASSENGER_SEAT.defaultBlockState()
			.setValue(SEBlock.FACING, Direction.NORTH)));
	}

	/** Base au sol : même chose à la cabine passager ; on en descend à droite, comme du poste. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void worldCabinIsJustASeat(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		worldSeat(helper, seat, seat.east(), () -> Footprints.place(helper, ModBlocks.PASSENGER_CABIN, seat,
			AutoOrientation.of(Direction.NORTH, Direction.UP)));
	}

	private static void worldSeat(GameTestHelper helper, BlockPos seat, BlockPos exitCell, Runnable place) {
		for (int x = 1; x <= 6; x++) {
			for (int z = 1; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		place.run();
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 2, 6));
		helper.getBlockEntity(seat, PassengerSeatBlockEntity.class).setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		BlockPos pos = helper.absolutePos(seat);
		WorldSeatEntity[] mount = new WorldSeatEntity[1];
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				BlockState state = helper.getLevel().getBlockState(pos);
				helper.assertTrue(ControlSeat.isPassengerSeat(state), "siège passager non reconnu : " + state);
				GridContext context = ConstructionTests.context(helper, seat);
				RateLimits.forget(cast.b);
				InteractionResult used = ((SEBlock) state.getBlock()).useInGrid(context, state, pos, cast.b,
					new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
				helper.assertValueEqual(used, InteractionResult.SUCCESS, "B refusé : " + cast.b.overlays);
				helper.assertTrue(cast.b.getVehicle() instanceof WorldSeatEntity, "B non assis : " + cast.b.getVehicle());
				mount[0] = (WorldSeatEntity) cast.b.getVehicle();
				helper.assertValueEqual(mount[0].seatPos(), pos, "monture au siège");
				helper.assertTrue(SeatSession.of(cast.b) == null, "session de poste ouverte");
				helper.assertValueEqual(ToolbarService.onTrigger(cast.b, new ToolbarTriggerPayload(mount[0].getId(), pos, 0)).outcome(),
					ToolbarService.Outcome.NO_COCKPIT, "barre d'outils");
				helper.assertTrue(!EquipService.onSeatFire(cast.b, new SeatFirePayload(mount[0].getId(), true))
					&& !mount[0].fireHeldAt(helper.getLevel().getGameTime()), "gâchette tenue depuis le siège passager");
				helper.assertTrue(!TerminalService.open(cast.b, ToolTarget.NONE) && cast.b.containerMenu == cast.b.inventoryMenu,
					"terminal ouvert depuis le siège passager");
			}))
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertTrue(cast.b.getVehicle() == mount[0], "B levé du siège passager de A : " + cast.b.overlays);
				helper.assertTrue((SuitService.runtime(cast.b).status() & SuitState.IN_COCKPIT) == 0, "combinaison soutenue par un siège au sol");
				cast.b.setShiftKeyDown(true);
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				helper.assertTrue(cast.b.getVehicle() == null && mount[0].isRemoved(), "Maj : pas descendu");
				Vec3 exit = Vec3.atBottomCenterOf(helper.absolutePos(exitCell));
				helper.assertTrue(cast.b.position().distanceTo(exit) < 0.3, "sortie : " + cast.b.position() + " au lieu de " + exit);
			}))
			.thenSucceed();
	}

	/**
	 * À bord du vaisseau de A, le poste reste réservé à l'équipage ; B, étranger, n'a que le siège passager, et son tableau de bord ne
	 * dit pas ce que contient le vaisseau.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 20)
	public void onlyThePassengerSeatIsOpenToAll(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast);
		helper.startSequence()
			.thenExecuteAfter(1, cast.last(helper, () -> {
				helper.assertValueEqual(ship.trySeat(cast.b, COCKPIT), InteractionResult.FAIL, "B au poste de A");
				helper.assertTrue(cast.b.getVehicle() == null, "B assis au poste de A");
				helper.assertValueEqual(ship.trySeat(cast.b, LEFT), InteractionResult.SUCCESS, "B au siège passager de A");
				// Depuis son siège passager, le poste lui reste fermé.
				helper.assertValueEqual(ship.trySeat(cast.b, COCKPIT), InteractionResult.FAIL, "B passe du siège passager au poste de A");
				assertSeated(helper, ship, cast.b, LEFT, "B");
				helper.assertTrue(ship.controllingPilot() == null, "B aux commandes");
				// Tableau de bord : l'énergie, les outils et les armes ne sont dits qu'à l'équipage.
				PilotStatusPayload stranger = ShipSync.pilotStatus(ship, cast.b.getId());
				PilotStatusPayload owner = ShipSync.pilotStatus(ship, cast.a.getId());
				helper.assertTrue(stranger.powerHidden() && stranger.powerFactor() < 0.0F && stranger.tools() == 0
					&& stranger.weapons() == WeaponService.Summary.NONE, "contenu du vaisseau dit à B : " + stranger);
				helper.assertTrue(!owner.powerHidden() && owner.powerFactor() >= 0.0F, "énergie cachée à A : " + owner);
			}))
			.thenSucceed();
	}
}
