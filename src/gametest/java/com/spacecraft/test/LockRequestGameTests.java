package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ClusterBody;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Demandes de verrouillage répétées ou coûteuses (audit de sécurité de la 0.3.0) : une seule en attente par connecteur et par auteur, les
 * examens de coque étalés sur plusieurs phases sans perdre de paire, et un refus répété qui ne refait pas l'examen, sans jamais survivre à sa
 * cause.
 */
public class LockRequestGameTests {
	/** Hauteur des grands vaisseaux, au-dessus de ceux des autres tests du lot. */
	private static final int HEIGHT = 160;
	/** Emprise des plus grands montages (32 blocs de côté, butées comprises), plus large que la structure du test. */
	private static final BlockPos LARGE_FROM = new BlockPos(-6, 0, -6);
	private static final BlockPos LARGE_TO = new BlockPos(40, 0, 40);
	private static final String OBSTRUCTED = "message.spacecraft.dock.obstructed_at";
	private static final String LOCKED = "message.spacecraft.dock.locked";
	private static final String PENDING = "message.spacecraft.dock.lock_pending";
	private static final String CANCELLED = "message.spacecraft.dock.lock_cancelled";

	private static ServerPlayer player(GameTestHelper helper, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), name);
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		return player;
	}

	private static Vector3d corner(GameTestHelper helper, BlockPos pos) {
		BlockPos absolute = helper.absolutePos(pos);
		return new Vector3d(absolute.getX(), absolute.getY(), absolute.getZ());
	}

	/** Joueur dont les messages sont relevés. */
	private static TestPlayers.Probe probe(GameTestHelper helper, String name) {
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), name, false);
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		return player;
	}

	/** Messages de clé {@code key} reçus par le joueur dans la barre d'action. */
	private static int count(TestPlayers.Probe player, String key) {
		return (int) player.overlays.stream().filter(message -> TestPlayers.hasKey(message, key)).count();
	}

	/** Action d'un automate du vaisseau sur ce connecteur. */
	private static ActionService.Result act(ShipEntity ship, BlockPos connector, String action) {
		ConnectorBlockEntity block = DockingTests.connectorEntity(ship, connector);
		return ActionService.perform(ship.gridContext(), new Agent.BlockAgent(block),
			new ActionSlot(new ActionTarget.BlockRef(block.blockId()), action, ActionArg.NONE));
	}

	/** Quatre clics d'un joueur sur un connecteur dans la même phase : une seule demande, donc un verrouillage ; un autre joueur a la sienne. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, maxTicks = 40)
	public void oneRequestPerConnectorAndAuthor(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 2), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.05, 0.0, 0.0), 0.0);
		TestCleanups.always(helper, () -> {
			pair.a().discard();
			pair.b().discard();
		});
		DockingService docking = DockingTests.docking(helper);
		ServerPlayer first = player(helper, "click-a");
		ServerPlayer second = player(helper, "click-b");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				int before = docking.pendingRequests();
				for (int click = 0; click < 4; click++) {
					docking.requestToggle(pair.a().gridContext(), DockingTests.CONNECTOR_A, first);
				}
				helper.assertValueEqual(docking.pendingRequests() - before, 1, "demandes après quatre clics");
				docking.tick();
				helper.assertTrue(DockingTests.linked(pair.a(), DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR), "verrouillé");
				docking.requestToggle(pair.a().gridContext(), DockingTests.CONNECTOR_A, first);
				docking.requestToggle(pair.a().gridContext(), DockingTests.CONNECTOR_A, second);
				docking.requestToggle(pair.b().gridContext(), DockingTests.CONNECTOR_B, first);
				helper.assertValueEqual(docking.pendingRequests(), 3, "autre joueur, autre connecteur : chacun sa demande");
				docking.tick();
				helper.assertValueEqual(docking.pendingRequests(), 0, "demandes traitées");
			})
			.thenSucceed();
	}

	/** Traite les demandes en attente jusqu'à la dernière ; examens de coque de chaque phase. */
	private static List<Integer> phases(GameTestHelper helper, DockingService docking) {
		List<Integer> exams = new ArrayList<>();
		do {
			int before = docking.lockExams;
			docking.tick();
			exams.add(docking.lockExams - before);
			helper.assertTrue(exams.size() < 200, "demandes toujours en attente après 200 phases");
		} while (docking.pendingRequests() > 0);
		return exams;
	}

	/**
	 * Grande coque face à 48 petits vaisseaux ancrés, toutes les paires obstruées par des butées différentes : un appui de la touche les
	 * essaie toutes, sur autant de phases qu'il en faut. Refait aussitôt, il commence par les blocs qui ont gêné et ne coûte presque rien.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 1000)
	public void repeatedRefusalCostsAlmostNothing(GameTestHelper helper) {
		TopologyTests.whenTicking(helper, LARGE_FROM, LARGE_TO, () -> {
			DockingService docking = DockingTests.docking(helper);
			ServerPlayer player = player(helper, "key");
			List<BlockPos> connectors = new ArrayList<>();
			ShipEntity hull = AutoLockLoadGameTests.obstructedHull(helper, HEIGHT, true, connectors);
			// Réserve pleine, quoi qu'aient demandé les autres tests du lot.
			phases(helper, docking);
			phases(helper, docking);
			phases(helper, docking);
			// Première construction des échantillons de la coque, faite d'ordinaire par la physique : mesurée à part.
			long built = System.nanoTime();
			int samples = ClusterBody.ownHull(hull).size();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[LockRequest] coque de %d blocs, %d échantillons construits en %.1f ms",
				hull.getStorage().blockCount(), samples, (System.nanoTime() - built) / 1.0e6));
			long[] points = new long[3];
			for (int press = 0; press < 3; press++) {
				long before = docking.lockPoints;
				long start = System.nanoTime();
				docking.requestGridLockToggle(hull, player);
				List<Integer> exams = phases(helper, docking);
				points[press] = docking.lockPoints - before;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[LockRequest] appui %d, %d paires : %d points, examens par phase %s, %.1f ms", press + 1,
					connectors.size(), points[press], exams, (System.nanoTime() - start) / 1.0e6));
				helper.assertValueEqual(exams.stream().mapToInt(Integer::intValue).sum(), connectors.size(), "une fois chaque paire, appui " + (press + 1));
				helper.assertTrue(exams.getFirst() > 0, "un appui est toujours servi dès la première phase");
				if (press > 0) {
					helper.assertValueEqual(exams.size(), 1, "phases de l'appui " + (press + 1));
					helper.assertTrue(points[press] < points[0] / 3, "points des appuis : " + points[0] + ", puis " + points[press]);
				}
			}
			helper.assertTrue(!hull.dock().hasLinks(), "recalage obstrué : aucun lien");
		});
	}

	/**
	 * Réserve de points épuisée dès le premier examen : la touche reprend ses autres paires une par une, sans en perdre. La demande d'un
	 * autre joueur, arrivée ensuite, passe avant la suite ; celles du premier ne le retiennent pas.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void costlyRequestsAreSpreadOverPhases(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		TestPlayers.Probe first = probe(helper, "spread-a");
		TestPlayers.Probe second = probe(helper, "spread-b");
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, connectors);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			docking.requestGridLockToggle(high, first);
			connectors.forEach(pos -> docking.requestToggle(high.gridContext(), pos, first));
			int before = docking.lockExams;
			for (int phase = 1; phase <= 2 * connectors.size() + 1; phase++) {
				if (phase == 3) {
					docking.requestToggle(high.gridContext(), connectors.getFirst(), second);
				}
				docking.tick();
				helper.assertValueEqual(docking.lockExams - before, phase, "examens après la phase " + phase);
				helper.assertValueEqual(second.shown(OBSTRUCTED), phase >= 3, "réponse à l'autre joueur, phase " + phase);
			}
			helper.assertValueEqual(docking.pendingRequests(), 0, "demandes en attente");
			helper.assertValueEqual(count(first, OBSTRUCTED), 2 * connectors.size(), "une réponse par paire et par clic : " + first.overlays);
			helper.assertValueEqual(count(first, PENDING), 1 + connectors.size(), "« en attente » une fois par appui : " + first.overlays);
			helper.assertValueEqual(first.overlays.size(), 3 * connectors.size() + 1, "aucun autre message : " + first.overlays);
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.assertTrue(!high.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.succeed();
	}

	/** Un verrouillage remis à plus tard ne déverrouille jamais : ni la touche une fois tout verrouillé, ni le clic si un autre l'a précédé. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void resumedRequestNeverUnlocks(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		TestPlayers.Probe first = probe(helper, "resume-a");
		TestPlayers.Probe second = probe(helper, "resume-b");
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, connectors);
		helper.getLevel().getEntitiesOfClass(ShipEntity.class, high.getWorldBounds().inflate(2.0), ship -> ship.getStorage().blockCount() == 1)
			.forEach(ShipEntity::discard);
		BlockPos center = connectors.get(2);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			// Le premier clic épuise la réserve : ceux des deux joueurs au centre attendent, et l'un trouve la paire verrouillée par l'autre.
			docking.requestToggle(high.gridContext(), connectors.getFirst(), first);
			docking.requestToggle(high.gridContext(), center, first);
			docking.requestToggle(high.gridContext(), center, second);
			docking.requestGridLockToggle(high, second);
			phases(helper, docking);
			for (BlockPos pos : connectors) {
				helper.assertTrue(DockingTests.linked(high, pos, DockLink.Kind.CONNECTOR), "verrouillé en " + pos.toShortString());
			}
			for (TestPlayers.Probe player : List.of(first, second)) {
				helper.assertTrue(player.shown(PENDING) && TestPlayers.hasKey(player.overlays.getLast(), LOCKED),
					"« en attente », puis « verrouillé » : " + player.overlays);
			}
			docking.requestGridLockToggle(high, second);
			docking.tick();
			helper.assertTrue(!high.dock().hasLinks() && docking.pendingRequests() == 0, "un nouvel appui déverrouille tout, dans la phase");
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.succeed();
	}

	/** Un nouvel appui annule le verrouillage en attente, clic ou touche, et le suivant recommence ; l'automate en boucle garde sa demande. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void pressWhileWaitingCancels(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		TestPlayers.Probe player = probe(helper, "cancel");
		ServerPlayer automaton = GridAgent.fakePlayer(helper.getLevel(), UUID.randomUUID(), "essai");
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, connectors);
		Runnable clicks = () -> connectors.forEach(pos -> docking.requestToggle(high.gridContext(), pos, player));
		Map<String, Runnable> presses = Map.of("touche P", () -> docking.requestLockKey(high, player),
			"action de grille", () -> docking.requestGridLockToggle(high, player), "clics", clicks);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			presses.forEach((what, press) -> {
				int waiting = what.equals("clics") ? connectors.size() - 1 : 1;
				for (int round = 0; round < 2; round++) {
					player.clearMessages();
					int before = docking.lockExams;
					press.run();
					press.run();
					docking.tick();
					helper.assertValueEqual(docking.lockExams - before, 1, what + " : une paire essayée");
					helper.assertValueEqual(docking.pendingRequests(), waiting, what + " : le reste attend");
					helper.assertValueEqual(count(player, PENDING), waiting, what + " : « en attente » une fois par demande");
					helper.assertValueEqual(count(player, CANCELLED), 0, what + " : l'appui répété dans la phase est ignoré");
					if (what.equals("clics")) {
						connectors.subList(1, connectors.size()).forEach(pos -> docking.requestToggle(high.gridContext(), pos, player));
					} else {
						press.run();
					}
					helper.assertValueEqual(docking.pendingRequests(), 0, what + " : plus rien en attente");
					helper.assertValueEqual(count(player, CANCELLED), waiting, what + " : « annulé »");
					docking.tick();
					helper.assertValueEqual(docking.lockExams - before, 1, what + " : plus aucune paire essayée");
				}
			});
			int before = docking.lockExams;
			for (int phase = 1; phase <= connectors.size(); phase++) {
				docking.requestGridLockToggle(high, automaton);
				docking.tick();
				helper.assertValueEqual(docking.lockExams - before, phase, "automate en boucle, phase " + phase);
			}
			helper.assertValueEqual(docking.pendingRequests(), 0, "automate : toutes ses paires essayées");
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.assertTrue(!high.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.succeed();
	}

	/** Touche P annulée après une première paire verrouillée : la paire le reste, et le frein à main que l'appui a basculé est desserré. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void cancellingKeepsWhatIsLocked(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		TestPlayers.Probe player = probe(helper, "keep");
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, new ArrayList<>());
		helper.getLevel().getEntitiesOfClass(ShipEntity.class, high.getWorldBounds().inflate(2.0), ship -> ship.getStorage().blockCount() == 1)
			.forEach(ShipEntity::discard);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			docking.requestLockKey(high, player);
			docking.tick();
			helper.assertValueEqual(high.dock().links().size(), 1, "une paire verrouillée");
			helper.assertValueEqual(docking.pendingRequests(), 1, "les autres attendent");
			high.control().setHandbrake(true);
			docking.requestLockKey(high, player, true);
			helper.assertTrue(player.shown(CANCELLED) && !high.control().handbrake(), "annulé, frein desserré : " + player.overlays);
			docking.tick();
			helper.assertValueEqual(high.dock().links().size(), 1, "la paire reste verrouillée, seule");
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.succeed();
	}

	/**
	 * L'action {@code unlock} d'un automate retire son verrouillage en attente sur ce connecteur, demandé seul ou avec toute la grille, avant
	 * comme après la première phase ; celui d'un joueur reste, et {@code lock} répétée ne retire rien.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void unlockWithdrawsTheWaitingLock(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		TestPlayers.Probe player = probe(helper, "unlock");
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, connectors);
		BlockPos first = connectors.get(0);
		BlockPos second = connectors.get(1);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			int before = docking.lockExams;
			helper.assertValueEqual(act(high, second, "unlock"), ActionService.Result.NO_EFFECT, "rien à retirer");
			helper.assertValueEqual(act(high, first, "lock"), ActionService.Result.OK, "lock");
			helper.assertValueEqual(act(high, first, "unlock"), ActionService.Result.OK, "unlock dans la même phase");
			docking.tick();
			helper.assertValueEqual(docking.lockExams - before, 0, "demande retirée avant la phase");

			act(high, first, "lock");
			act(high, second, "lock");
			docking.requestToggle(high.gridContext(), second, player);
			docking.tick();
			helper.assertValueEqual(docking.lockExams - before, 1, "première demande essayée");
			helper.assertValueEqual(docking.pendingRequests(), 2, "celles de l'automate et du joueur attendent");
			act(high, second, "lock");
			helper.assertValueEqual(docking.pendingRequests(), 2, "lock répétée ne retire rien");
			helper.assertValueEqual(act(high, second, "unlock"), ActionService.Result.OK, "unlock pendant l'attente");
			helper.assertValueEqual(docking.pendingRequests(), 1, "celle du joueur reste");
			phases(helper, docking);
			helper.assertValueEqual(docking.lockExams - before, 2, "seule celle du joueur est essayée");
			helper.assertTrue(player.shown(OBSTRUCTED) && !player.shown(CANCELLED), "réponse au joueur : " + player.overlays);

			before = docking.lockExams;
			ConnectorBlockEntity block = DockingTests.connectorEntity(high, first);
			docking.requestGridLockToggle(high, GridAgent.of(high.gridContext(), block));
			docking.tick();
			List<BlockPos> withdrawn = connectors.stream().filter(pos -> act(high, pos, "unlock") == ActionService.Result.OK).toList();
			helper.assertValueEqual(withdrawn.size(), connectors.size() - 1, "paires de la grille retirées une à une");
			phases(helper, docking);
			helper.assertValueEqual(docking.lockExams - before, 1, "aucune autre paire essayée");
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.succeed();
	}

	/** Joueur parti dans une autre dimension : ses demandes, en attente ou pas encore traitées, sont abandonnées. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void leavingTheDimensionDropsRequests(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = AutoLockLoadGameTests.obstructedPlates(helper, HEIGHT, 5, 1, false, connectors);
		long reserve = DockingService.requestPoints;
		DockingService.requestPoints = 1L;
		try {
			for (boolean waiting : new boolean[] {true, false}) {
				TestPlayers.Probe player = probe(helper, "leave-" + waiting);
				int before = docking.lockExams;
				docking.requestGridLockToggle(high, player);
				docking.requestToggle(high.gridContext(), connectors.getFirst(), player);
				if (waiting) {
					docking.tick();
					helper.assertValueEqual(docking.lockExams - before, 1, "une paire essayée avant le départ");
					helper.assertValueEqual(docking.pendingRequests(), 2, "touche et clic en attente");
				}
				player.teleport(new TeleportTransition(nether, new Vec3(player.getX(), 200.0, player.getZ()), Vec3.ZERO, 0.0F, 0.0F,
					TeleportTransition.DO_NOTHING));
				helper.assertTrue(player.level() == nether && !player.isRemoved(), "joueur dans le Nether");
				player.clearMessages();
				before = docking.lockExams;
				docking.tick();
				helper.assertValueEqual(docking.pendingRequests(), 0, "demandes abandonnées, en attente : " + waiting);
				helper.assertValueEqual(docking.lockExams - before, 0, "plus aucun essai, en attente : " + waiting);
				helper.assertTrue(player.overlays.isEmpty(), "aucun message : " + player.overlays);
			}
		} finally {
			DockingService.requestPoints = reserve;
		}
		helper.succeed();
	}

	/**
	 * Un refus ne survit pas à sa cause : la même coque, refusée par la touche (1 024 paires avec le monde), est acceptée dès que le bloc est
	 * retiré, à un autre quai, ou présentée d'un quart de tour ; gênée par un autre bloc, elle nomme celui-là.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 1000)
	public void refusalEndsWithItsCause(GameTestHelper helper) {
		TopologyTests.whenTicking(helper, LARGE_FROM, LARGE_TO, () -> {
			DockingService docking = DockingTests.docking(helper);
			TestPlayers.Probe player = probe(helper, "cause");
			int side = 32;
			BlockPos quay = new BlockPos(0, HEIGHT, 0);
			BlockPos otherQuay = quay.above(12);
			List<BlockPos> placed = new ArrayList<>();
			TestCleanups.always(helper, () -> placed.forEach(pos -> helper.setBlock(pos, Blocks.AIR)));
			ShipBlockStorage plate = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(side - 1, 0, side - 1))) {
				plate.setBlockState(pos.immutable(), DockingTests.connector(Direction.DOWN));
				placed.add(quay.offset(pos));
				placed.add(otherQuay.offset(pos));
			}
			placed.forEach(pos -> helper.getLevel().setBlock(helper.absolutePos(pos), DockingTests.connector(Direction.UP), Block.UPDATE_CLIENTS));
			// Deux blocs qui dépassent de la plaque, et la case où le recalage amène chacun.
			BlockPos left = new BlockPos(side, 0, 0);
			BlockPos right = new BlockPos(side, 0, side - 1);
			plate.setBlockState(left, DockingTests.armor());
			plate.setBlockState(right, DockingTests.armor());
			BlockPos leftCell = quay.above().offset(left);
			BlockPos rightCell = quay.above().offset(right);
			placed.add(leftCell);
			placed.add(rightCell);
			ShipEntity ship = DockingTests.spawn(helper, plate, quay.above());
			TestCleanups.always(helper, ship::discard);
			Vector3d center = corner(helper, quay.above()).add(side / 2.0, 0.0, side / 2.0);
			Vector3d near = new Vector3d(ship.getTransform().position()).add(0.0, 0.05, 0.0);
			BlockPos connector = new BlockPos(side / 2, 0, side / 2);

			for (String cause : List.of("bloc retiré", "autre quai", "quart de tour", "autre bloc")) {
				helper.setBlock(leftCell, Blocks.STONE);
				helper.setBlock(rightCell, Blocks.AIR);
				ship.setPose(new Vector3d(near), new Quaterniond());
				docking.requestGridLockToggle(ship, player);
				docking.tick();
				helper.assertTrue(!ship.dock().hasLinks() && player.overlays.toString().contains(helper.absolutePos(leftCell).toShortString()),
					cause + " : refusé d'abord, " + player.overlays.size() + " messages");
				player.clearMessages();
				Quaterniond turn = new Quaterniond();
				switch (cause) {
					case "bloc retiré" -> helper.setBlock(leftCell, Blocks.AIR);
					case "autre quai" -> ship.setPose(new Vector3d(near).add(0.0, 12.0, 0.0), turn);
					case "quart de tour" -> {
						turn.rotateY(Math.PI / 2.0);
						ship.setPose(turn.transform(new Vector3d(near).sub(center)).add(center), turn);
					}
					default -> {
						helper.setBlock(leftCell, Blocks.AIR);
						helper.setBlock(rightCell, Blocks.STONE);
					}
				}
				docking.requestToggle(ship.gridContext(), connector, player);
				docking.tick();
				if (cause.equals("autre bloc")) {
					helper.assertTrue(!ship.dock().hasLinks() && player.overlays.toString().contains(helper.absolutePos(rightCell).toShortString()),
						cause + " : " + player.overlays);
					continue;
				}
				helper.assertTrue(DockingTests.linked(ship, connector, DockLink.Kind.CONNECTOR), cause + " : verrouillé aussitôt, " + player.overlays);
				docking.requestToggle(ship.gridContext(), connector, player);
				docking.tick();
				helper.assertTrue(!ship.dock().hasLinks(), cause + " : déverrouillé");
				player.clearMessages();
			}
		});
	}
}
