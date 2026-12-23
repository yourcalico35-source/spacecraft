package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupRules;
import com.spacecraft.group.GroupService;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.seat.SeatRights;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.OwnershipGameTests.Cast;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Postes réservés à l'équipage (décision du joueur du 2026-12-05, docs/OWNERSHIP.md §2.6), à côté des tests de propriété
 * ({@link OwnershipGameTests}, même distribution : A propriétaire, B non allié, C allié de même équipe, O opérateur, joueurs de
 * test qui gardent leurs messages). Protection active (lot {@code ship_protection} ; {@code ship_protection_off} pour la
 * protection coupée) :
 * <ul>
 *   <li>B ne s'assoit ni au poste de pilotage ni au siège de pilotage du vaisseau de A (refus « ce vaisseau appartient à A », par
 *       le vrai chemin du clic droit à bord), ne monte pas par une autre voie, ne pilote pas, n'a pas la barre d'outils ; C et O
 *       s'assoient, C pilote et se sert de la barre, et ils le restent ; de même pour l'allié d'un propriétaire hors ligne et pour
 *       un membre du groupe du mod de A ;</li>
 *   <li>C assis qui quitte l'équipe : sa barre, son entrée de pilotage et sa gâchette refusées tout de suite (gâchette relâchée
 *       même par le repli de l'auteur des actions) ; levé au tick suivant (message, sortie du poste comme Maj, debout dans le
 *       vaisseau, ni dégât ni objet perdu) ; O reste ; vaisseau donné à B : A, assis, se lève ; sans place à bord pour se lever, il
 *       reste assis sans aucune commande ;</li>
 *   <li>vaisseau sans propriétaire et protection coupée : tout le monde s'assoit et pilote ;</li>
 *   <li>grille du monde : un poste posé par A est réservé à son équipe (« ce bloc appartient à A », pas même par une montée
 *       directe), un poste public reste ouvert ; C, assis au poste de A, perd sa gâchette et se lève s'il quitte l'équipe.</li>
 * </ul>
 * Chaque étape referme le scénario si elle échoue ({@link Cast#guard}).
 */
public class CrewSeatGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String PROTECTION_OFF = "spacecraft-test:ship_protection_off";
	private static final String SHIP_DENIED = "message.spacecraft.ship.owned_by";
	private static final String BLOCK_DENIED = "message.spacecraft.access.owned_by";

	/** Vaisseau : pont d'armure 5 × 5 (y = 0), poste de pilotage vers le nord, siège de pilotage vers le nord, lampe. */
	private static final BlockPos COCKPIT = new BlockPos(1, 1, 2);
	private static final BlockPos PILOT_SEAT = new BlockPos(3, 1, 2);
	private static final BlockPos LIGHT = new BlockPos(0, 1, 4);
	/** Première sortie du poste de pilotage (à sa droite), celle que prend Maj : libre. */
	private static final BlockPos COCKPIT_EXIT = COCKPIT.east();
	private static final BlockPos ORIGIN = new BlockPos(1, 2, 1);

	private static final PilotInput FORWARD = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);

	/** Vaisseau du test, au propriétaire {@code owner} (null : sans propriétaire), barre du poste : lampe en emplacement 1. */
	private static ShipEntity ship(GameTestHelper helper, Cast cast, @Nullable ServerPlayer owner) {
		return ship(helper, cast, owner, storage -> { });
	}

	/** Comme {@link #ship(GameTestHelper, Cast, ServerPlayer)}, avec des blocs en plus ({@code extra}, posés avant l'apparition). */
	private static ShipEntity ship(GameTestHelper helper, Cast cast, @Nullable ServerPlayer owner, Consumer<ShipBlockStorage> extra) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 4), TopologyTests.armor());
		Cockpits.put(storage, COCKPIT, Direction.NORTH);
		storage.setBlockState(PILOT_SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(LIGHT, ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		extra.accept(storage);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		cast.later(ship, ship::discard);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, COCKPIT, CockpitBlockEntity.class);
		InteriorLightBlockEntity light = light(helper, ship);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff"))));
		return ship;
	}

	private static InteriorLightBlockEntity light(GameTestHelper helper, ShipEntity ship) {
		return TopologyTests.hosted(helper, ship, LIGHT, InteriorLightBlockEntity.class);
	}

	/** Attache le joueur debout sur le pont, au point local {@code feet}, pour cliquer à bord par le vrai chemin. */
	private static void standOn(GameTestHelper helper, ShipEntity ship, ServerPlayer player, BlockPos feet) {
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(feet), 90.0F, 20.0F);
	}

	/** Clic droit à main vide sur un poste du vaisseau, par le serveur ({@link ShipInteractionService}, comme le client). */
	private static void useSeat(ServerPlayer player, ShipEntity ship, BlockPos seat) {
		ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, seat, Direction.EAST, ShipInteractPayload.Action.USE));
	}

	/** Entrée de pilotage non numérotée (appliquée tout de suite), comme un client d'avant la prédiction. */
	private static void pilot(ServerPlayer player, ShipEntity ship, PilotInput input) {
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), input, 0));
	}

	private static PilotInput input(GameTestHelper helper, ShipEntity ship) {
		return ship.control().inputAt(helper.getLevel().getGameTime());
	}

	private static ToolbarService.Trigger toolbar(ServerPlayer player, ShipEntity ship, BlockPos seat) {
		return ToolbarService.onTrigger(player, new ToolbarTriggerPayload(ship.getId(), seat, 0));
	}

	/** Refus de clé {@code key} nommant {@code owner} annoncé dans la barre d'action ; messages oubliés ensuite. */
	private static void assertDenied(GameTestHelper helper, Probe player, String key, String owner, String what) {
		helper.assertTrue(player.denied(key, owner), what + " : refus « " + key + " » nommant " + owner + " absent (" + player.overlays + ")");
		player.overlays.clear();
	}

	/** Nombre de messages de clé {@code key} reçus dans la barre d'action. */
	private static long overlays(Probe player, String key) {
		return player.overlays.stream().filter(message -> TestPlayers.hasKey(message, key)).count();
	}

	/**
	 * L'équipier {@code crew} s'assoit au poste de pilotage par le clic droit à bord, prend les commandes (premier assis), pilote et
	 * bascule la lampe par la barre.
	 */
	private static void takeTheControls(GameTestHelper helper, ShipEntity ship, Probe crew, String who) {
		InteriorLightBlockEntity light = light(helper, ship);
		RateLimits.forget(crew);
		standOn(helper, ship, crew, new BlockPos(2, 1, 3));
		useSeat(crew, ship, COCKPIT);
		helper.assertTrue(crew.getVehicle() == ship && COCKPIT.equals(ship.seats().seatOf(crew.getId())), who + " non assis au poste : " + crew.overlays);
		helper.assertTrue(ship.controllingPilot() == crew, who + " n'est pas aux commandes");
		pilot(crew, ship, FORWARD);
		helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de pilotage de " + who);
		helper.assertTrue(toolbar(crew, ship, COCKPIT).accepted(), "barre de " + who + " refusée");
		helper.assertTrue(!light.isEnabled(), "lampe non basculée par la barre de " + who);
	}

	/**
	 * Quelques ticks après {@link #takeTheControls} (le contrôle des occupants tourne à chaque tick du vaisseau) : {@code crew} est
	 * toujours assis au poste et aux commandes, sans message de lever, et son entrée est toujours prise ; il se lève ensuite.
	 */
	private static void stillAtTheControls(GameTestHelper helper, ShipEntity ship, Probe crew, String who) {
		helper.assertTrue(crew.getVehicle() == ship && COCKPIT.equals(ship.seats().seatOf(crew.getId())), who + " levé du poste : " + crew.overlays);
		helper.assertTrue(ship.controllingPilot() == crew, who + " n'est plus aux commandes");
		helper.assertTrue(!crew.shown(SeatRights.STAND_UP_MESSAGE) && !crew.shown(SeatRights.STAY_MESSAGE), who + " : message de lever reçu");
		pilot(crew, ship, FORWARD);
		helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de pilotage de " + who + " quelques ticks plus tard");
		crew.stopRiding();
	}

	// --- Vaisseau ------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau de A : B, non allié, ne s'assoit ni au poste de pilotage ni au siège de pilotage (clic droit à bord, refus nommant A),
	 * ni par {@code trySeat}, ni par une montée non forcée ; il ne pilote pas et n'a pas de barre d'outils (lampe intacte). C (même
	 * équipe) s'assoit au poste et pilote (entrée prise, barre servie), O (opérateur) au siège de pilotage ; trois ticks plus tard,
	 * tous deux sont toujours assis et C toujours aux commandes.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void strangerCannotTakeTheControls(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, cast.a);
		InteriorLightBlockEntity light = light(helper, ship);
		String owner = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				standOn(helper, ship, cast.b, new BlockPos(2, 1, 3));
				standOn(helper, ship, cast.c, new BlockPos(2, 1, 1));
				standOn(helper, ship, cast.op, new BlockPos(4, 1, 3));
				RateLimits.forget(cast.b);
				RateLimits.forget(cast.c);
				// Non-allié : refusé aux deux postes, par le clic droit à bord, avec le refus de protection habituel.
				useSeat(cast.b, ship, COCKPIT);
				helper.assertTrue(cast.b.getVehicle() == null && ship.seats().isEmpty(), "B assis au poste de pilotage de A");
				assertDenied(helper, cast.b, SHIP_DENIED, owner, "poste de pilotage");
				useSeat(cast.b, ship, PILOT_SEAT);
				helper.assertTrue(cast.b.getVehicle() == null && ship.seats().isEmpty(), "B assis au siège de pilotage de A");
				assertDenied(helper, cast.b, SHIP_DENIED, owner, "siège de pilotage");
				helper.assertValueEqual(ship.trySeat(cast.b, COCKPIT), InteractionResult.FAIL, "trySeat de B");
				helper.assertTrue(!cast.b.startRiding(ship), "montée non forcée de B acceptée");
				helper.assertTrue(cast.b.getVehicle() == null && ship.seats().isEmpty(), "B monté à bord");
				// Ni pilotage ni barre d'outils.
				pilot(cast.b, ship, FORWARD);
				helper.assertTrue(input(helper, ship).isZero(), "entrée de pilotage de B prise : " + input(helper, ship));
				helper.assertValueEqual(toolbar(cast.b, ship, COCKPIT).outcome(), ToolbarService.Outcome.NOT_SEATED, "barre de B");
				helper.assertTrue(light.isEnabled(), "lampe de A éteinte par B");
				// Allié et opérateur : acceptés ; l'allié, premier assis, pilote.
				useSeat(cast.c, ship, COCKPIT);
				helper.assertTrue(cast.c.getVehicle() == ship && COCKPIT.equals(ship.seats().seatOf(cast.c.getId())), "C non assis au poste");
				helper.assertTrue(ship.controllingPilot() == cast.c, "C n'est pas aux commandes");
				useSeat(cast.op, ship, PILOT_SEAT);
				helper.assertTrue(cast.op.getVehicle() == ship && PILOT_SEAT.equals(ship.seats().seatOf(cast.op.getId())), "O non assis au siège");
				pilot(cast.c, ship, FORWARD);
				helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de pilotage de C");
				helper.assertTrue(toolbar(cast.c, ship, COCKPIT).accepted(), "barre de C refusée");
				helper.assertTrue(!light.isEnabled(), "lampe non basculée par la barre de C");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				helper.assertTrue(cast.op.getVehicle() == ship && PILOT_SEAT.equals(ship.seats().seatOf(cast.op.getId())), "O levé du siège");
				helper.assertTrue(!cast.op.shown(SeatRights.STAND_UP_MESSAGE), "O : message de lever reçu");
				stillAtTheControls(helper, ship, cast.c, "C");
				cast.op.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Propriétaire hors ligne : C, de son équipe vanilla (lue par le nom enregistré de A), s'assoit au poste, pilote et le reste ;
	 * B est toujours refusé, au nom de A.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void allyOfAnOfflineOwnerKeepsTheControls(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, cast.a);
		String owner = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				TestPlayers.disconnect(helper, cast.a);
				helper.assertTrue(helper.getLevel().getServer().getPlayerList().getPlayer(cast.a.getUUID()) == null, "A encore connecté");
				takeTheControls(helper, ship, cast.c, "C (équipe de A, hors ligne)");
				RateLimits.forget(cast.b);
				standOn(helper, ship, cast.b, new BlockPos(4, 1, 3));
				useSeat(cast.b, ship, PILOT_SEAT);
				helper.assertTrue(cast.b.getVehicle() == null, "B assis au siège de A hors ligne");
				assertDenied(helper, cast.b, SHIP_DENIED, owner, "siège de A hors ligne");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> stillAtTheControls(helper, ship, cast.c, "C (équipe de A, hors ligne)")))
			.thenSucceed();
	}

	/**
	 * Alliance par un groupe du mod : B, étranger, entre dans le groupe que fonde A (invitation puis acceptation, vrai chemin) ; il
	 * s'assoit alors au poste, pilote et le reste.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void groupMemberTakesTheControls(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, cast.a);
		// Groupe de A dissous à la fermeture du scénario (avant le départ des joueurs).
		cast.later(cast.a, () -> {
			GroupBook book = GroupRegistry.get(server).book();
			Group group = book.groupOf(cast.a.getUUID());
			if (group != null) {
				GroupService.operator(server, GroupRules.dissolveGroup(book, group));
			}
		});
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				helper.assertTrue(!ShipOwnership.mayPilot(cast.b, ship), "B, étranger, peut piloter le vaisseau de A");
				// On ne fonde pas de groupe depuis une équipe d'opérateur : A quitte celle de la distribution.
				level.getScoreboard().removePlayerFromTeam(cast.a.getScoreboardName(), cast.team);
				GroupGameTests.group(helper, cast.a, "Pilotes " + UUID.randomUUID().toString().substring(0, 4), cast.b);
				helper.assertTrue(ShipOwnership.mayPilot(cast.b, ship), "B, du groupe de A, ne peut pas piloter");
				takeTheControls(helper, ship, cast.b, "B (groupe de A)");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> stillAtTheControls(helper, ship, cast.b, "B (groupe de A)")))
			.thenSucceed();
	}

	/**
	 * C, assis au poste de A et aux commandes (toujours trois ticks plus tard), quitte l'équipe : dans le même tick, sa barre est
	 * refusée (refus nommant A, lampe intacte), son entrée de pilotage et sa gâchette ignorées ; au tick suivant il est levé
	 * (message nommant A), à la première sortie du poste (celle de Maj), vivant, sans dégât, ses objets en poche, puis attaché
	 * debout au vaisseau ; il ne se rassoit pas. O, opérateur, reste assis et prend les commandes. A s'assoit (toujours assis trois
	 * ticks plus tard), puis le vaisseau passe à B : A se lève à son tour.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void seatedPlayerWhoLeavesTheCrewStandsUp(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, cast.a);
		InteriorLightBlockEntity light = light(helper, ship);
		String owner = cast.a.getScoreboardName();
		float[] health = new float[1];
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				RateLimits.forget(cast.c);
				cast.c.getInventory().add(new ItemStack(Items.DIAMOND, 5));
				health[0] = cast.c.getHealth();
				helper.assertValueEqual(ship.trySeat(cast.c, COCKPIT), InteractionResult.SUCCESS, "C assis");
				helper.assertValueEqual(ship.trySeat(cast.op, PILOT_SEAT), InteractionResult.SUCCESS, "O assis");
			}))
			// Équipage installé : toujours assis quelques ticks plus tard, C aux commandes.
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				helper.assertTrue(cast.c.getVehicle() == ship && COCKPIT.equals(ship.seats().seatOf(cast.c.getId())), "C levé dans l'équipe");
				helper.assertTrue(cast.op.getVehicle() == ship, "O levé");
				helper.assertTrue(ship.controllingPilot() == cast.c, "C aux commandes");
				helper.assertTrue(!cast.c.shown(SeatRights.STAND_UP_MESSAGE), "C : message de lever dans l'équipe");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				helper.assertTrue(!ShipOwnership.mayPilot(cast.c, ship), "C, hors de l'équipe, peut encore piloter");
				// Encore assis (levé au tick suivant) : plus aucune commande.
				ToolbarService.Trigger trigger = toolbar(cast.c, ship, COCKPIT);
				helper.assertValueEqual(trigger.outcome(), ToolbarService.Outcome.DENIED, "barre de C hors de l'équipe");
				helper.assertTrue(light.isEnabled(), "lampe basculée par C hors de l'équipe");
				assertDenied(helper, cast.c, SHIP_DENIED, owner, "barre");
				pilot(cast.c, ship, FORWARD);
				ShipServerHandlers.onPilotInput(cast.c, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_FIRE));
				helper.assertTrue(input(helper, ship).isZero(), "entrée de pilotage de C hors de l'équipe prise : " + input(helper, ship));
				helper.assertTrue(!ship.control().fireHeldAt(level.getGameTime()), "gâchette de C hors de l'équipe tenue");
			}))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				helper.assertTrue(cast.c.getVehicle() == null && ship.seats().seatOf(cast.c.getId()) == null, "C toujours assis");
				helper.assertTrue(cast.c.denied(SeatRights.STAND_UP_MESSAGE, owner), "C levé sans message : " + cast.c.overlays);
				cast.c.overlays.clear();
				helper.assertTrue(cast.c.isAlive() && cast.c.getHealth() == health[0], "C blessé en se levant : " + cast.c.getHealth());
				helper.assertValueEqual(cast.c.getInventory().countItem(Items.DIAMOND), 5, "objets de C");
				Vec3 local = ship.getTransform().toLocal(cast.c.position());
				Vec3 exit = Vec3.atBottomCenterOf(COCKPIT_EXIT);
				helper.assertTrue(local.distanceTo(exit) < 0.3, "C levé ailleurs qu'à la sortie du poste : " + local + " au lieu de " + exit);
				helper.assertTrue(ServerShipAttachments.shipOf(cast.c) == ship, "C pas debout dans le vaisseau");
				helper.assertTrue(cast.op.getVehicle() == ship && ship.controllingPilot() == cast.op, "O levé ou pas aux commandes");
				pilot(cast.c, ship, FORWARD);
				helper.assertTrue(input(helper, ship).isZero(), "entrée de C levé prise");
				helper.assertValueEqual(ship.trySeat(cast.c, COCKPIT), InteractionResult.FAIL, "C se rassoit");
				assertDenied(helper, cast.c, SHIP_DENIED, owner, "C se rassoit");
				// Le propriétaire s'assoit, puis le vaisseau change de propriétaire.
				helper.assertValueEqual(ship.trySeat(cast.a, COCKPIT), InteractionResult.SUCCESS, "A assis");
			}))
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				helper.assertTrue(cast.a.getVehicle() == ship && COCKPIT.equals(ship.seats().seatOf(cast.a.getId())), "A levé de son vaisseau");
				helper.assertTrue(!cast.a.shown(SeatRights.STAND_UP_MESSAGE), "A : message de lever sur son vaisseau");
				ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertTrue(cast.a.getVehicle() == null, "A toujours assis au vaisseau de B");
				helper.assertTrue(cast.a.denied(SeatRights.STAND_UP_MESSAGE, cast.b.getScoreboardName()), "A levé sans message : " + cast.a.overlays);
				helper.assertTrue(cast.a.isAlive(), "A mort en se levant");
				helper.assertTrue(cast.op.getVehicle() == ship, "O levé du vaisseau de B");
				cast.op.stopRiding();
			}))
			.thenSucceed();
	}

	/** Foreuse du vaisseau de {@link #pilotTriggerFallsWhenHeLeavesTheCrew}, vers l'est, au coin du pont. */
	private static final BlockPos SHIP_DRILL = new BlockPos(4, 1, 0);

	/**
	 * Garde-fou de la gâchette à bord ({@code EquipService#tick}), dans le tick où le pilote quitte l'équipe, avant qu'il soit levé :
	 * C, aux commandes, équipe la foreuse par la barre et tient la gâchette (transmise à la foreuse) ; hors de l'équipe, le repli de
	 * l'auteur des actions ({@code ToolbarService#agentFor} : le poste, droits de son propriétaire) commanderait encore la foreuse,
	 * mais la gâchette retombe.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void pilotTriggerFallsWhenHeLeavesTheCrew(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, cast.a, storage -> storage.setBlockState(SHIP_DRILL,
			ShipToolGameTests.facing(ModBlocks.SHIP_DRILL, Direction.EAST)));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, COCKPIT, CockpitBlockEntity.class);
		ShipToolBlockEntity drill = TopologyTests.hosted(helper, ship, SHIP_DRILL, ShipToolBlockEntity.class);
		ActionSlot equip = new ActionSlot(new ActionTarget.BlockRef(drill.blockId()), EquipService.EQUIP);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(equip)));
		helper.startSequence()
			.thenExecuteAfter(1, cast.last(helper, () -> {
				long now = level.getGameTime();
				RateLimits.forget(cast.c);
				helper.assertValueEqual(ship.trySeat(cast.c, COCKPIT), InteractionResult.SUCCESS, "C assis");
				helper.assertTrue(toolbar(cast.c, ship, COCKPIT).accepted(), "foreuse non équipée par C");
				helper.assertValueEqual(cockpit.seatControl().equipped(), 0, "équipement du poste");
				ShipServerHandlers.onPilotInput(cast.c, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_FIRE));
				EquipService.tick(ship, now);
				helper.assertTrue(drill.triggerHeld(), "gâchette de C non transmise à la foreuse");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				SeatSession session = SeatSession.of(cast.c);
				helper.assertTrue(session != null, "C plus assis avant le tick du vaisseau");
				Agent fallback = ToolbarService.agentFor(cast.c, session);
				helper.assertTrue(fallback instanceof Agent.BlockAgent block && block.source() == cockpit, "repli : auteur " + fallback);
				helper.assertValueEqual(EquipService.targets(ConstructResolver.resolve(ship.gridContext()), equip.target(),
					new TargetRights(fallback, level)).size(), 1, "repli : foreuse du propriétaire commandée");
				helper.assertTrue(ship.control().fireHeldAt(now), "gâchette du vaisseau déjà relâchée");
				EquipService.tick(ship, now);
				helper.assertTrue(!drill.triggerHeld(), "gâchette tenue par C hors de l'équipe");
				cast.c.stopRiding();
			}))
			.thenSucceed();
	}

	/** Vaisseau étroit : pont d'une case de large sous un poste de pilotage ; toutes ses sorties sont hors des bornes. */
	private static final BlockPos NARROW_SEAT = new BlockPos(0, 1, 2);

	/**
	 * Pas de place à bord pour se lever (la descente le mettrait à côté de la coque, dans le vide en vol) : C, qui quitte l'équipe,
	 * reste assis, sans aucune commande (entrée remise à zéro, barre et gâchette refusées), avec un seul rappel en trois ticks,
	 * vivant et sans dégât ; de retour dans l'équipe, il pilote de nouveau ; il se lève de lui-même par Maj.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void occupantWithNoRoomAboardStaysSeatedWithoutTheControls(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 1), new BlockPos(0, 0, 3), TopologyTests.armor());
		Cockpits.put(storage, NARROW_SEAT, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		cast.later(ship, ship::discard);
		ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		String owner = cast.a.getScoreboardName();
		float[] health = new float[1];
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				RateLimits.forget(cast.c);
				health[0] = cast.c.getHealth();
				helper.assertValueEqual(ship.trySeat(cast.c, NARROW_SEAT), InteractionResult.SUCCESS, "C assis");
				helper.assertTrue(!ship.hasExitAboard(cast.c), "sortie à bord trouvée : vaisseau de test pas assez étroit");
				pilot(cast.c, ship, FORWARD);
				helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de pilotage de C");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				helper.assertTrue(cast.c.getVehicle() == ship && NARROW_SEAT.equals(ship.seats().seatOf(cast.c.getId())), "C levé hors du vaisseau");
				helper.assertTrue(cast.c.denied(SeatRights.STAY_MESSAGE, owner), "C gardé assis sans rappel : " + cast.c.overlays);
				helper.assertValueEqual(overlays(cast.c, SeatRights.STAY_MESSAGE), 1L, "rappels en trois ticks");
				helper.assertTrue(!cast.c.shown(SeatRights.STAND_UP_MESSAGE), "C : message de lever");
				helper.assertTrue(cast.c.isAlive() && cast.c.getHealth() == health[0], "C blessé : " + cast.c.getHealth());
				helper.assertTrue(input(helper, ship).isZero(), "entrée d'avant la sortie de l'équipe encore appliquée : " + input(helper, ship));
				pilot(cast.c, ship, FORWARD);
				ShipServerHandlers.onPilotInput(cast.c, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_FIRE));
				helper.assertTrue(input(helper, ship).isZero(), "entrée de C hors de l'équipe prise : " + input(helper, ship));
				helper.assertTrue(!ship.control().fireHeldAt(level.getGameTime()), "gâchette de C hors de l'équipe tenue");
				helper.assertValueEqual(toolbar(cast.c, ship, NARROW_SEAT).outcome(), ToolbarService.Outcome.DENIED, "barre de C hors de l'équipe");
				// De retour dans l'équipe : il n'a pas quitté son poste, il pilote de nouveau.
				level.getScoreboard().addPlayerToTeam(cast.c.getScoreboardName(), cast.team);
				pilot(cast.c, ship, FORWARD);
				helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de C revenu dans l'équipe");
				cast.c.stopRiding();
				helper.assertTrue(cast.c.getVehicle() == null, "C ne se lève pas par Maj");
			}))
			.thenSucceed();
	}

	/** Vaisseau sans propriétaire : B s'assoit au poste, pilote et se sert de la barre ; il reste assis. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void ownerlessShipIsOpenToAll(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		ShipEntity ship = ship(helper, cast, null);
		anyoneMaySit(helper, cast, ship);
	}

	/** Protection coupée (comme en solo) : B s'assoit au poste du vaisseau de A, pilote et se sert de la barre ; il reste assis. */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 40)
	public void inactiveProtectionLeavesSeatsOpen(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6), false);
		ShipEntity ship = ship(helper, cast, cast.a);
		anyoneMaySit(helper, cast, ship);
	}

	private static void anyoneMaySit(GameTestHelper helper, Cast cast, ShipEntity ship) {
		InteriorLightBlockEntity light = light(helper, ship);
		helper.startSequence()
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				RateLimits.forget(cast.b);
				standOn(helper, ship, cast.b, new BlockPos(2, 1, 3));
				useSeat(cast.b, ship, COCKPIT);
				helper.assertTrue(cast.b.getVehicle() == ship && ship.controllingPilot() == cast.b, "B non assis aux commandes : " + cast.b.overlays);
				pilot(cast.b, ship, FORWARD);
				helper.assertValueEqual(input(helper, ship).forward(), 1.0F, "entrée de pilotage de B");
				helper.assertTrue(toolbar(cast.b, ship, COCKPIT).accepted(), "barre de B refusée");
				helper.assertTrue(!light.isEnabled(), "lampe non basculée par B");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				helper.assertTrue(cast.b.getVehicle() == ship, "B levé du poste");
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	// --- Grille du monde -----------------------------------------------------------------------------------------------

	/** Grille du monde : dalle d'armure, poste de pilotage posé par A (siège en (2, 2, 3)), siège de pilotage public, foreuse publique. */
	private static final BlockPos WORLD_COCKPIT = new BlockPos(2, 2, 3);
	private static final BlockPos WORLD_PILOT_SEAT = new BlockPos(5, 2, 3);
	private static final BlockPos WORLD_DRILL = new BlockPos(6, 2, 1);

	/** Clic droit à main vide sur un poste du monde ({@code useInGrid} avec le contexte statique, comme le clic vanilla). */
	private static InteractionResult useWorld(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		BlockState state = helper.getLevel().getBlockState(pos);
		GridContext context = ConstructionTests.context(helper, relative);
		return ((SEBlock) state.getBlock()).useInGrid(context, state, pos, player, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
	}

	/**
	 * Grille du monde : le poste posé par A est refusé à B (« ce bloc appartient à A », pas de monture), même par une montée directe
	 * sur une monture posée à ce poste (que l'opérateur prend), accepté pour C ; le siège public reste ouvert à B. C équipe la
	 * foreuse publique par la barre du poste et tient la gâchette, puis quitte l'équipe : sa barre et sa gâchette refusées, la
	 * gâchette retombe au tick de la monture ({@code EquipService#tickWorldSeat}, alors que la foreuse publique resterait permise
	 * avec ses droits), il se lève au tick suivant (message nommant A), vivant et sans dégât ; B, au siège public, reste assis.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void worldSeatsFollowTheirPlacer(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (int x = 1; x <= 6; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Cockpits.place(helper, WORLD_COCKPIT, Direction.NORTH);
		helper.setBlock(WORLD_PILOT_SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.setBlock(WORLD_DRILL, ShipToolGameTests.facing(ModBlocks.SHIP_DRILL, Direction.EAST));
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(4, 2, 5));
		CockpitBlockEntity cockpit = helper.getBlockEntity(WORLD_COCKPIT, CockpitBlockEntity.class);
		cockpit.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		ShipToolBlockEntity drill = helper.getBlockEntity(WORLD_DRILL, ShipToolBlockEntity.class);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(drill.blockId()), EquipService.EQUIP))));
		String owner = cast.a.getScoreboardName();
		float[] health = new float[1];
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				RateLimits.forget(cast.b);
				RateLimits.forget(cast.c);
				useWorld(helper, cast.b, WORLD_COCKPIT);
				helper.assertTrue(cast.b.getVehicle() == null, "B assis au poste de A");
				assertDenied(helper, cast.b, BLOCK_DENIED, owner, "poste du monde de A");
				// Montée directe sur une monture posée au poste de A (WorldSeatEntity#canAddPassenger) : refusée à B, permise à O.
				WorldSeatEntity bare = ModEntities.WORLD_SEAT.create(level, EntitySpawnReason.TRIGGERED);
				helper.assertTrue(bare != null, "monture non créée");
				BlockPos seat = helper.absolutePos(WORLD_COCKPIT);
				bare.setPos(seat.getX() + 0.5, seat.getY(), seat.getZ() + 0.5);
				helper.assertTrue(level.addFreshEntity(bare) && bare.seatPos().equals(seat), "monture non posée au poste de A");
				helper.assertTrue(!cast.b.startRiding(bare) && bare.getPassengers().isEmpty(), "B monté directement au poste de A");
				helper.assertTrue(cast.op.startRiding(bare), "O refusé à la monture du poste de A");
				cast.op.stopRiding();
				helper.assertValueEqual(useWorld(helper, cast.b, WORLD_PILOT_SEAT), InteractionResult.SUCCESS, "siège public refusé à B");
				helper.assertTrue(cast.b.getVehicle() instanceof WorldSeatEntity, "B non assis au siège public");
				health[0] = cast.c.getHealth();
				helper.assertValueEqual(useWorld(helper, cast.c, WORLD_COCKPIT), InteractionResult.SUCCESS, "poste de A refusé à C");
				helper.assertTrue(cast.c.getVehicle() instanceof WorldSeatEntity, "C non assis au poste de A");
				WorldSeatEntity mount = (WorldSeatEntity) cast.c.getVehicle();
				ToolbarTriggerPayload slot = new ToolbarTriggerPayload(mount.getId(), seat, 0);
				// C équipe la foreuse publique et tient la gâchette.
				helper.assertTrue(ToolbarService.onTrigger(cast.c, slot).accepted(), "foreuse non équipée par C");
				helper.assertTrue(EquipService.onSeatFire(cast.c, new SeatFirePayload(mount.getId(), true)), "gâchette de C refusée");
				long now = level.getGameTime();
				EquipService.tickWorldSeat(mount, now);
				helper.assertTrue(drill.triggerHeld(), "gâchette de C non transmise à la foreuse");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				helper.assertValueEqual(ToolbarService.onTrigger(cast.c, slot).outcome(), ToolbarService.Outcome.DENIED,
					"barre du poste de A pour C hors de l'équipe");
				helper.assertTrue(!EquipService.onSeatFire(cast.c, new SeatFirePayload(mount.getId(), true)), "gâchette de C hors de l'équipe");
				helper.assertTrue(mount.fireHeldAt(now), "gâchette de la monture déjà relâchée");
				EquipService.tickWorldSeat(mount, now);
				helper.assertTrue(!drill.triggerHeld(), "gâchette tenue par C hors de l'équipe");
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertTrue(cast.c.getVehicle() == null, "C toujours assis au poste de A");
				helper.assertTrue(cast.c.denied(SeatRights.STAND_UP_MESSAGE, owner), "C levé sans message : " + cast.c.overlays);
				helper.assertTrue(cast.c.isAlive() && cast.c.getHealth() == health[0], "C blessé en se levant");
				helper.assertTrue(cast.b.getVehicle() instanceof WorldSeatEntity, "B levé du siège public");
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}
}
