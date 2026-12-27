package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.joml.Vector3d;

/**
 * Coût de la phase d'amarrage quand deux vaisseaux portent beaucoup de connecteurs (audit de sécurité de la 0.3.0) : il suit leur nombre,
 * pas leur produit. Le choix des partenaires est comparé à une recherche exhaustive par {@code ConnectorPairsTest} ; l'amarrage lui-même
 * par {@code DockingGameTests}.
 */
public class ConnectorLoadGameTests {
	private static final String CONNECTOR_LOAD = "spacecraft-test:connector_load";
	/** Connecteurs de chacun des deux vaisseaux : 10 × 20 × 10. */
	private static final int CONNECTORS = 2_000;
	private static final int HEIGHT = 20;
	/** Borne très large : quelques millisecondes ici, 230 ms côte à côte et 53 ms à l'écart avec une comparaison de toutes les paires. */
	private static final double MAX_MILLIS = 25.0;
	/** Borne très large pour 4 096 paires verrouillées. */
	private static final double MAX_LOCKED_MILLIS = 60.0;

	private static ShipEntity solid(GameTestHelper helper, Direction facing, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(9, HEIGHT - 1, 9), DockingTests.connector(facing));
		helper.assertValueEqual(storage.blockCount(), CONNECTORS, "connecteurs");
		ShipEntity ship = DockingTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/** Meilleur temps (ms) d'une phase d'amarrage entière sur 15 passages. */
	private static double phaseMillis(GameTestHelper helper, String situation) {
		DockingService docking = DockingTests.docking(helper);
		long best = Long.MAX_VALUE;
		for (int pass = 0; pass < 15; pass++) {
			long start = System.nanoTime();
			docking.tick();
			best = Math.min(best, System.nanoTime() - start);
		}
		double millis = best / 1.0e6;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ConnectorLoad] %s : %.2f ms par phase au mieux", situation, millis));
		return millis;
	}

	/**
	 * Deux vaisseaux de 2 000 connecteurs, l'un au-dessus de l'autre : à l'écart, puis à 0,1 bloc, où les 100 connecteurs du dessus de l'un et
	 * les 100 du dessous de l'autre sont prêts, et eux seuls.
	 */
	@GameTest(environment = CONNECTOR_LOAD, structure = TopologyTests.WIDE, maxTicks = 100)
	public void dockingFollowsTheNumberOfConnectors(GameTestHelper helper) {
		ShipEntity low = solid(helper, Direction.UP, new BlockPos(0, 60, 0));
		ShipEntity high = solid(helper, Direction.DOWN, new BlockPos(0, 140, 0));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				double apart = phaseMillis(helper, "2 × " + CONNECTORS + " connecteurs, à l'écart");
				helper.assertTrue(apart < MAX_MILLIS, "à l'écart : " + apart + " ms");
				high.setPose(new Vector3d(low.getTransform().position()).add(0.0, HEIGHT + 0.1, 0.0), high.getTransform().rotation());
				double close = phaseMillis(helper, "2 × " + CONNECTORS + " connecteurs, côte à côte");
				helper.assertTrue(close < MAX_MILLIS, "côte à côte : " + close + " ms");
				DockingService docking = DockingTests.docking(helper);
				for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(9, HEIGHT - 1, 9))) {
					helper.assertValueEqual(docking.isReady(low, pos.immutable()), pos.getY() == HEIGHT - 1, "vaisseau du bas, prêt en " + pos.toShortString());
					helper.assertValueEqual(docking.isReady(high, pos.immutable()), pos.getY() == 0, "vaisseau du haut, prêt en " + pos.toShortString());
				}
			})
			.thenSucceed();
	}

	/** Deux vaisseaux emboîtés, un étage de connecteurs sur deux chacun : chaque connecteur du premier face à un du second. */
	private static ShipEntity[] interleaved(GameTestHelper helper, int side, int floors) {
		ShipBlockStorage low = new ShipBlockStorage();
		ShipBlockStorage high = new ShipBlockStorage();
		for (int floor = 0; floor < floors; floor++) {
			BlockPos first = new BlockPos(0, 2 * floor, 0);
			TopologyTests.box(low, first, first.offset(side - 1, 0, side - 1), DockingTests.connector(Direction.UP));
			TopologyTests.box(high, first, first.offset(side - 1, 0, side - 1), DockingTests.connector(Direction.DOWN));
		}
		BlockPos origin = new BlockPos(0, 60, 0);
		ShipEntity[] ships = {DockingTests.spawn(helper, low, origin), DockingTests.spawn(helper, high, origin.above())};
		for (ShipEntity ship : ships) {
			TestCleanups.always(helper, ship::discard);
		}
		return ships;
	}

	/**
	 * Vaisseaux amarrés par 256, 1 024 puis 4 096 connecteurs, tous verrouillés : le coût, qui dure tant qu'ils le restent, suit leur nombre.
	 * Les liens tiennent, et une demande les libère tous.
	 */
	@GameTest(environment = CONNECTOR_LOAD, structure = TopologyTests.WIDE, maxTicks = 100)
	public void lockedConnectorsStayCheap(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 1, 2), "lock-load");
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		for (int[] size : new int[][] {{16, 1}, {32, 1}, {32, 4}}) {
			int pairs = size[0] * size[0] * size[1];
			ShipEntity[] ships = interleaved(helper, size[0], size[1]);
			docking.requestGridLockToggle(ships[0], player);
			long start = System.nanoTime();
			docking.tick();
			double locking = (System.nanoTime() - start) / 1.0e6;
			helper.assertValueEqual(ships[0].dock().links().size(), pairs, "liens du premier vaisseau");
			helper.assertValueEqual(ships[1].dock().links().size(), pairs, "liens du second");
			double millis = phaseMillis(helper, pairs + " paires verrouillées");
			helper.assertTrue(millis < MAX_LOCKED_MILLIS, pairs + " paires verrouillées : " + millis + " ms");
			helper.assertValueEqual(ships[0].dock().links().size(), pairs, "liens tenus");
			docking.requestGridLockToggle(ships[0], player);
			start = System.nanoTime();
			docking.tick();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ConnectorLoad] %d paires : verrouillées en %.2f ms, libérées en %.2f ms", pairs, locking,
				(System.nanoTime() - start) / 1.0e6));
			helper.assertTrue(!ships[0].dock().hasLinks() && !ships[1].dock().hasLinks(), "tout est libéré");
			ships[0].discard();
			ships[1].discard();
		}
		helper.succeed();
	}
}
