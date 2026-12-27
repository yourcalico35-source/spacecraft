package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Verrouillage automatique de paires dont le recalage est obstrué (audit de sécurité de la 0.3.0) : chaque essai examine toute la coque du
 * vaisseau recalé, leur nombre par phase est donc borné, et une paire valable a quand même son tour. Le partage des tours est couvert par
 * {@code AutoLockQueueTest}.
 */
public class AutoLockLoadGameTests {
	/**
	 * Lot des tests qui enchaînent eux-mêmes des phases d'amarrage, donc pour tout le niveau : les demandes d'un autre test y seraient
	 * traitées trop tôt. Leurs grands vaisseaux dépassent de leur zone : chacun sa hauteur.
	 */
	static final String AUTO_LOCK_LOAD = "spacecraft-test:auto_lock_load";
	/** Essais par phase entre deux mêmes vaisseaux ({@code AutoLockQueue#PER_SHIPS}). */
	private static final int TRIES_PER_PHASE = 8;

	/** Côté des deux vaisseaux de la mesure : 1 024 paires. */
	private static final int SIDE = 32;
	/** Borne très large de la durée moyenne d'une phase : quelques millisecondes ici ; sans borne d'essais, la première en prenait 1 050. */
	private static final double MAX_MILLIS = 25.0;

	/** Demi-côté des vaisseaux de {@link #crossedPair}, et leur bloc central. */
	private static final int HALF = 5;
	private static final BlockPos CENTER = new BlockPos(HALF, 0, HALF);

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = DockingTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/** Déplace un vaisseau de {@code offset} et le tourne de {@code yaw} degrés autour de son centre de masse. */
	private static void shift(ShipEntity ship, Vector3d offset, double yaw) {
		Quaterniond rotation = new Quaterniond(ship.getTransform().rotation()).rotateY(Math.toRadians(yaw));
		ship.setPose(new Vector3d(ship.getTransform().position()).add(offset), rotation);
	}

	private static void autoLock(GameTestHelper helper, ShipEntity ship, List<BlockPos> connectors) {
		for (BlockPos pos : connectors) {
			var connector = DockingTests.connectorEntity(ship, pos);
			helper.assertTrue(connector != null, "connecteur en " + pos.toShortString());
			connector.setAutoLock(true);
		}
	}

	/**
	 * Deux plateaux face à face, celui du haut (le plus léger, donc recalé) tourné de 5,5° autour du bloc central : chaque paire de
	 * connecteurs le décalerait dans une direction différente, de 0,1 bloc par bloc d'éloignement. Son mât, au milieu d'un anneau tenu par un
	 * troisième vaisseau, ne laisse passer que la paire du centre.
	 */
	private static ShipEntity[] crossedPair(GameTestHelper helper, List<BlockPos> connectors) {
		ShipBlockStorage low = new ShipBlockStorage();
		TopologyTests.box(low, new BlockPos(0, -2, 0), new BlockPos(2 * HALF, 0, 2 * HALF), DockingTests.armor());
		ShipBlockStorage high = new ShipBlockStorage();
		TopologyTests.box(high, BlockPos.ZERO, new BlockPos(2 * HALF, 0, 2 * HALF), DockingTests.armor());
		high.setBlockState(CENTER.above(), DockingTests.armor());
		for (BlockPos pos : connectors) {
			low.setBlockState(pos, DockingTests.connector(Direction.UP));
			high.setBlockState(pos, DockingTests.connector(Direction.DOWN));
		}
		ShipBlockStorage ring = new ShipBlockStorage();
		TopologyTests.box(ring, BlockPos.ZERO, new BlockPos(2, 0, 2), DockingTests.armor());
		ring.setBlockState(new BlockPos(1, 0, 1), Blocks.AIR.defaultBlockState());

		BlockPos origin = new BlockPos(1, 40, 1);
		ShipEntity a = spawn(helper, low, origin);
		ShipEntity b = spawn(helper, high, origin.above());
		shift(b, new Vector3d(0.0, 0.05, 0.0), 5.5);
		ShipEntity obstacle = spawn(helper, ring, origin.offset(HALF - 1, 2, HALF - 1));
		shift(obstacle, new Vector3d(0.0, 0.5, 0.0), 0.0);
		autoLock(helper, a, connectors);
		autoLock(helper, b, connectors);
		return new ShipEntity[] {a, b};
	}

	/** Enchaîne les phases jusqu'au premier verrouillage ; nombre de phases. */
	private static int phasesUntilLocked(GameTestHelper helper, ShipEntity[] pair, List<BlockPos> connectors, int limit) {
		DockingService docking = DockingTests.docking(helper);
		for (int phase = 1; phase <= limit; phase++) {
			docking.tick();
			if (phase == 1) {
				for (BlockPos pos : connectors) {
					boolean linked = DockingTests.linked(pair[0], pos, DockLink.Kind.CONNECTOR);
					helper.assertTrue(linked || docking.isReady(pair[0], pos), "prêt en " + pos.toShortString());
				}
			}
			if (pair[0].dock().hasLinks()) {
				helper.assertValueEqual(pair[0].dock().links().size(), 1, "un verrouillage par phase");
				helper.assertTrue(DockingTests.linked(pair[0], CENTER, DockLink.Kind.CONNECTOR), "la paire du centre, seule valable");
				return phase;
			}
		}
		throw helper.assertionException("toujours pas verrouillé après " + limit + " phases");
	}

	/** Une paire valable parmi 72 obstruées entre les deux mêmes vaisseaux : verrouillée en 10 phases au plus. */
	@GameTest(environment = AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void validPairGetsItsTurnAmongObstructedOnes(GameTestHelper helper) {
		List<BlockPos> connectors = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2 * HALF, 0, 2 * HALF))) {
			double distance = pos.distSqr(CENTER);
			if (distance == 0.0 || distance >= 4.0 && distance <= HALF * HALF) {
				connectors.add(pos.immutable());
			}
		}
		helper.assertValueEqual(connectors.size(), 73, "paires");
		ShipEntity[] pair = crossedPair(helper, connectors);
		phasesUntilLocked(helper, pair, connectors, Math.ceilDiv(connectors.size(), TRIES_PER_PHASE));
		helper.succeed();
	}

	/** Deux vaisseaux ordinaires, 5 paires dont 4 obstruées : toutes essayées dans la même phase, la valable est verrouillée aussitôt. */
	@GameTest(environment = AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void ordinaryShipsLockAtOnce(GameTestHelper helper) {
		List<BlockPos> connectors = List.of(CENTER, CENTER.north(3), CENTER.south(3), CENTER.east(4), CENTER.west(4));
		phasesUntilLocked(helper, crossedPair(helper, connectors), connectors, 1);
		helper.succeed();
	}

	/**
	 * Deux plateaux face à face, un connecteur par bloc, tous en verrouillage automatique si {@code auto} ; un troisième vaisseau, au coin
	 * opposé, obstrue le recalage. {@code height} : hauteur dans la zone. Renvoie celui du haut et ses connecteurs.
	 */
	static ShipEntity obstructedPlates(GameTestHelper helper, int height, int width, int depth, boolean auto, List<BlockPos> connectors) {
		BlockPos last = new BlockPos(width - 1, 0, depth - 1);
		ShipBlockStorage heavy = new ShipBlockStorage();
		TopologyTests.box(heavy, BlockPos.ZERO, last, DockingTests.armor());
		TopologyTests.box(heavy, new BlockPos(0, 1, 0), last.above(), DockingTests.connector(Direction.UP));
		ShipBlockStorage light = new ShipBlockStorage();
		TopologyTests.box(light, BlockPos.ZERO, last, DockingTests.connector(Direction.DOWN));
		BlockPos origin = new BlockPos(0, height, 0);
		ShipEntity low = spawn(helper, heavy, origin);
		ShipEntity high = spawn(helper, light, origin.above(2));
		shift(high, new Vector3d(0.0, 0.05, 0.0), 0.0);
		ShipEntity obstacle = spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), origin.above(3).offset(last));
		shift(obstacle, new Vector3d(0.5, -0.3, 0.5), 0.0);
		BlockPos.betweenClosed(BlockPos.ZERO, last).forEach(pos -> connectors.add(pos.immutable()));
		if (auto) {
			autoLock(helper, high, connectors);
			autoLock(helper, low, connectors.stream().map(BlockPos::above).toList());
		}
		return high;
	}

	/**
	 * 5 paires obstruées : toutes essayées à la première phase, puis aucune pendant leur délai. 1 024 : 8 par phase, une seule fois chacune
	 * en 128 phases, sans lien ni phase longue.
	 */
	@GameTest(environment = AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 100)
	public void obstructedPairsAreSpreadOverPhases(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		List<BlockPos> few = new ArrayList<>();
		ShipEntity ordinary = obstructedPlates(helper, 50, 5, 1, true, few);
		int before = docking.autoLockTries;
		docking.tick();
		helper.assertValueEqual(docking.autoLockTries - before, 5, "essais de la première phase");
		docking.tick();
		helper.assertValueEqual(docking.autoLockTries - before, 5, "aucun essai pendant le délai");
		helper.assertTrue(!ordinary.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.getLevel().getEntitiesOfClass(ShipEntity.class, ordinary.getWorldBounds().inflate(2.0)).forEach(ShipEntity::discard);

		List<BlockPos> many = new ArrayList<>();
		ShipEntity high = obstructedPlates(helper, 50, SIDE, SIDE, true, many);
		int phases = many.size() / TRIES_PER_PHASE;
		before = docking.autoLockTries;
		long worst = 0L;
		long start = System.nanoTime();
		for (int phase = 1; phase <= phases; phase++) {
			long phaseStart = System.nanoTime();
			docking.tick();
			worst = Math.max(worst, System.nanoTime() - phaseStart);
			helper.assertValueEqual(docking.autoLockTries - before, phase * TRIES_PER_PHASE, "essais après la phase " + phase);
		}
		double millis = (System.nanoTime() - start) / 1.0e6 / phases;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[AutoLockLoad] %d paires obstruées : %.2f ms par phase en moyenne, %.2f au pire",
			many.size(), millis, worst / 1.0e6));
		docking.tick();
		helper.assertValueEqual(docking.autoLockTries - before, many.size(), "un essai par paire, puis le délai");
		many.forEach(pos -> helper.assertTrue(docking.isReady(high, pos), "prêt en " + pos.toShortString()));
		helper.assertTrue(!high.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.assertTrue(millis < MAX_MILLIS, millis + " ms par phase");
		helper.succeed();
	}

	/**
	 * Grande coque ajourée (12 500 blocs) posée sur un grand vaisseau ou, si {@code quays}, sur un petit vaisseau ancré par connecteur, et
	 * tournée de 5,5° : ses 48 paires la décalent chacune dans une direction, contre l'une des butées qui l'entourent, d'un autre vaisseau.
	 * Des blocs du monde dans ses creux, qu'elle ne touche pas, sont à examiner d'abord. {@code height} : hauteur dans la zone. Renvoie la
	 * coque et ses connecteurs.
	 */
	static ShipEntity obstructedHull(GameTestHelper helper, int height, boolean quays, List<BlockPos> connectors) {
		BlockPos last = new BlockPos(SIDE - 1, SIDE - 1, SIDE - 1);
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(SIDE - 1, 0, SIDE - 1))) {
			double fromCenter = Math.hypot(pos.getX() + 0.5 - SIDE / 2.0, pos.getZ() + 0.5 - SIDE / 2.0);
			if (fromCenter >= 3.0 && fromCenter <= 5.0) {
				connectors.add(pos.immutable());
			}
		}
		ShipBlockStorage light = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, last)) {
			// Un creux de 5 × 5 × 5 tous les huit blocs.
			boolean hollow = Math.abs(pos.getX() % 8 - 4) <= 2 && Math.abs(pos.getY() % 8 - 4) <= 2 && Math.abs(pos.getZ() % 8 - 4) <= 2;
			if ((pos.getX() + pos.getY() + pos.getZ()) % 2 == 0 && !hollow) {
				light.setBlockState(pos.immutable(), DockingTests.armor());
			}
		}
		connectors.forEach(pos -> light.setBlockState(pos, DockingTests.connector(Direction.DOWN)));
		BlockPos origin = new BlockPos(0, height, 0);
		if (quays) {
			for (BlockPos pos : connectors) {
				spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), BlockPos.ZERO.above(), DockingTests.connector(Direction.UP)),
					origin.offset(pos).above(SIDE / 2 - 2)).setAnchored(true);
			}
		} else {
			ShipBlockStorage heavy = new ShipBlockStorage();
			TopologyTests.box(heavy, BlockPos.ZERO, last.below(SIDE / 2), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			connectors.forEach(pos -> heavy.setBlockState(pos.above(SIDE / 2 - 1), DockingTests.connector(Direction.UP)));
			spawn(helper, heavy, origin);
		}
		ShipEntity high = spawn(helper, light, origin.above(SIDE / 2));
		shift(high, new Vector3d(0.0, 0.05, 0.0), 5.5);

		ShipBlockStorage stops = new ShipBlockStorage();
		int top = SIDE / 2 + SIDE - 1;
		for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-4, top, -4), origin.offset(SIDE + 3, top, SIDE + 3))) {
			double gap = gap(high, helper.absolutePos(pos));
			if (gap >= 0.02 && gap <= 0.12) {
				stops.setBlockState(pos.immutable(), DockingTests.armor());
			}
		}
		spawn(helper, stops, BlockPos.ZERO);
		List<BlockPos> stones = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(SIDE / 8 - 1, SIDE / 8 - 1, SIDE / 8 - 1))) {
			Vector3d middle = high.getTransform().localToWorld(8 * pos.getX() + 4.5, 8 * pos.getY() + 4.5, 8 * pos.getZ() + 4.5, new Vector3d());
			stones.add(BlockPos.containing(middle.x, middle.y, middle.z).subtract(helper.absolutePos(BlockPos.ZERO)));
		}
		stones.forEach(pos -> helper.setBlock(pos, Blocks.STONE));
		TestCleanups.always(helper, () -> stones.forEach(pos -> helper.setBlock(pos, Blocks.AIR)));
		return high;
	}

	/**
	 * Deux grands vaisseaux ({@link #obstructedHull}). Que des phases s'arrêtent ou non aux points examinés, chacune fait un essai au moins,
	 * et chaque paire a le sien.
	 */
	@GameTest(environment = AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 100)
	public void largeHullsGetEveryPairTried(GameTestHelper helper) {
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = obstructedHull(helper, 60, false, connectors);
		ShipEntity low = ShipManager.get(helper.getLevel()).intersecting(high.getWorldBounds().inflate(1.0)).stream()
			.filter(ship -> ship.getStorage().blockCount() == SIDE * SIDE * SIDE / 2).findFirst().orElseThrow();
		autoLock(helper, low, connectors.stream().map(pos -> pos.above(SIDE / 2 - 1)).toList());
		autoLock(helper, high, connectors);

		DockingService docking = DockingTests.docking(helper);
		int before = docking.autoLockTries;
		int phases = 0;
		StringBuilder seen = new StringBuilder();
		while (docking.autoLockTries - before < connectors.size()) {
			int tries = docking.autoLockTries;
			long start = System.nanoTime();
			docking.tick();
			double millis = (System.nanoTime() - start) / 1.0e6;
			tries = docking.autoLockTries - tries;
			seen.append(String.format(Locale.ROOT, " %d (%.1f ms)", tries, millis));
			phases++;
			helper.assertTrue(tries > 0 && tries <= TRIES_PER_PHASE, "essais de la phase " + phases + " : " + tries);
		}
		SpaceCraft.LOGGER.info("[AutoLockLoad] coques de {} et {} blocs, {} paires, essais par phase :{}", low.getStorage().blockCount(),
			high.getStorage().blockCount(), connectors.size(), seen);
		int tries = docking.autoLockTries;
		docking.tick();
		helper.assertValueEqual(docking.autoLockTries, tries, "un essai par paire, puis le délai");
		helper.assertTrue(!high.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.succeed();
	}

	/** Points examinés au-delà du plafond dès le premier essai : la phase s'arrête là, et les paires passent une par une. */
	@GameTest(environment = AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void examinedPointsCutThePhaseShort(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		List<BlockPos> connectors = new ArrayList<>();
		ShipEntity high = obstructedPlates(helper, 50, 5, 1, true, connectors);
		long points = DockingService.autoLockPoints;
		DockingService.autoLockPoints = 1L;
		try {
			int before = docking.autoLockTries;
			for (int phase = 1; phase <= connectors.size() + 1; phase++) {
				docking.tick();
				helper.assertValueEqual(docking.autoLockTries - before, Math.min(phase, connectors.size()), "essais après la phase " + phase);
			}
		} finally {
			DockingService.autoLockPoints = points;
		}
		helper.assertTrue(!high.dock().hasLinks(), "recalage obstrué : aucun lien");
		helper.succeed();
	}

	/** Écart entre le bloc du monde {@code pos} et les côtés du vaisseau, vus de dessus ; négatif s'ils se recouvrent. */
	private static double gap(ShipEntity ship, BlockPos pos) {
		Vector3d min = new Vector3d(Double.POSITIVE_INFINITY);
		Vector3d max = new Vector3d(Double.NEGATIVE_INFINITY);
		for (int corner = 0; corner < 4; corner++) {
			Vector3d local = ship.getTransform().worldToLocal(new Vector3d(pos.getX() + (corner & 1), pos.getY(), pos.getZ() + (corner >> 1)), new Vector3d());
			min.min(local);
			max.max(local);
		}
		return Math.max(Math.max(min.x - SIDE, -max.x), Math.max(min.z - SIDE, -max.z));
	}
}
