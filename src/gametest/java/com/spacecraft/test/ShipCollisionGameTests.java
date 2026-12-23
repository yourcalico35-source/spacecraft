package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.joml.Vector3d;

/**
 * Collisions vaisseau↔monde en jeu (P2b) : chute et sommeil, mur, train d'atterrissage, station ancrée, gel aux
 * chunks non chargés, réveil quand le sol disparaît. La gravité des vaisseaux est active par défaut.
 *
 * <p>Structure de test : 8×8×8 d'air, sol de barrières en y = −1 (surface en y = 0) ; {@code skyAccess} retire
 * le plafond pour les chutes depuis plus haut.
 */
public class ShipCollisionGameTests {
	/** Poussée de test (émule un pilote) : force monde par vaisseau ; tient le vaisseau éveillé tant qu'elle existe. */
	private static final Map<ShipEntity, Vector3d> THRUST = new WeakHashMap<>();

	static {
		ShipForces.register(new ShipForceProvider() {
			@Override
			public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
				Vector3d thrust = THRUST.get(ship);
				if (thrust != null) {
					force.add(thrust);
				}
			}

			@Override
			public boolean keepsAwake(ShipEntity ship) {
				return THRUST.containsKey(ship);
			}
		});
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	private static void fill(GameTestHelper helper, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			helper.setBlock(pos, block);
		}
	}

	/** Extrêmes monde de la coque : {minX, minY, minZ, maxX, maxY, maxZ}, en coordonnées relatives au test. */
	private static double[] hullExtremes(GameTestHelper helper, ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		double[] e = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
		Vector3d p = new Vector3d();
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			p.sub(origin.getX(), origin.getY(), origin.getZ());
			e[0] = Math.min(e[0], p.x);
			e[1] = Math.min(e[1], p.y);
			e[2] = Math.min(e[2], p.z);
			e[3] = Math.max(e[3], p.x);
			e[4] = Math.max(e[4], p.y);
			e[5] = Math.max(e[5], p.z);
		}
		return e;
	}

	/** Lâché de 10 blocs sur une dalle de pierre : se pose sans rien traverser, puis s'endort. */
	@GameTest(skyAccess = true, maxTicks = 300)
	public void droppedShipLandsAndSleeps(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 7, 0, 7, Blocks.STONE);
		fill(helper, 2, 11, 2, 4, 11, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(3, 12, 3), ModBlocks.HEAVY_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(2, 11, 2));
		double[] lowest = {Double.MAX_VALUE};
		helper.onEachTick(() -> lowest[0] = Math.min(lowest[0], hullExtremes(helper, ship)[1]));
		helper.succeedWhen(() -> {
			helper.assertTrue(ship.isAsleep(), "le vaisseau posé doit s'endormir (état " + ship.getMotionState() + ")");
			double bottom = hullExtremes(helper, ship)[1];
			helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "dessous du vaisseau attendu sur la dalle (y = 1) : " + bottom);
			helper.assertTrue(lowest[0] > 1.0 - 0.1, "la coque est descendue dans la dalle : " + lowest[0]);
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 0, 3));
			helper.assertTrue(ship.isSupported(), "le vaisseau endormi doit être en appui");
			ship.discard();
		});
	}

	/**
	 * Lancé latéralement contre un mur de pierre : s'arrête contre lui sans le traverser, puis s'endort. Sol de pierre en y = 0 et
	 * vaisseau un bloc au-dessus (il tombe d'un bloc, comme avant sur le sol de barrières, qu'il ne touche plus).
	 */
	@GameTest(maxTicks = 200)
	public void shipStopsAgainstWall(GameTestHelper helper) {
		fill(helper, 6, 0, 0, 6, 6, 7, Blocks.STONE);
		fill(helper, 0, 0, 0, 5, 0, 7, Blocks.STONE);
		fill(helper, 1, 2, 3, 2, 3, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(1, 2, 3));
		ship.setVelocity(new Vector3d(15.0, 0.0, 0.0));
		double[] front = {-Double.MAX_VALUE};
		helper.onEachTick(() -> front[0] = Math.max(front[0], hullExtremes(helper, ship)[3]));
		helper.succeedWhen(() -> {
			helper.assertTrue(front[0] < 6.0 + 0.05, "la coque est entrée dans le mur : x max " + front[0]);
			helper.assertTrue(front[0] > 6.0 - 0.05, "le vaisseau aurait dû atteindre le mur : x max " + front[0]);
			helper.assertTrue(ship.isAsleep(), "le vaisseau arrêté contre le mur doit s'endormir (vitesse " + ship.getVelocity() + ")");
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(6, 1, 3));
			ship.discard();
		});
	}

	/**
	 * Trains d'atterrissage sous les coins : posé, le vaisseau se gare. Une poussée (pilote) le fait repartir ; sans
	 * elle il se repose et se regare. {@code park off} le libère sans qu'il se regare aussitôt.
	 */
	@GameTest(skyAccess = true, maxTicks = 400)
	public void landingGearParksShip(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 7, 0, 7, Blocks.STONE);
		fill(helper, 2, 4, 2, 4, 4, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int[] corner : new int[][] {{2, 2}, {4, 2}, {2, 4}, {4, 4}}) {
			helper.setBlock(new BlockPos(corner[0], 3, corner[1]), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		}
		ShipEntity ship = assemble(helper, new BlockPos(2, 4, 2));
		helper.assertTrue(ship.getCollisionBody().hull().gearCount() == 4, "4 trains d'atterrissage attendus à bord");
		double[] parkedY = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.isParked(), "le vaisseau posé sur ses trains doit se garer (état " + ship.getMotionState() + ")");
				double bottom = hullExtremes(helper, ship)[1];
				helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "patins attendus sur la dalle (y = 1) : " + bottom);
				parkedY[0] = ship.getTransform().position().y();
			})
			.thenExecute(() -> THRUST.put(ship, new Vector3d(0.0, ship.getMass() * 9.81 * 2.0, 0.0)))
			.thenWaitUntil(() -> {
				helper.assertTrue(!ship.isParked(), "la poussée doit libérer le vaisseau garé");
				helper.assertTrue(ship.getTransform().position().y() > parkedY[0] + 0.5, "le vaisseau doit décoller");
			})
			.thenExecute(() -> THRUST.remove(ship))
			.thenWaitUntil(() -> helper.assertTrue(ship.isParked(), "reposé, le vaisseau doit se regarer (état " + ship.getMotionState() + ")"))
			.thenExecute(() -> ship.setParked(false))
			.thenExecuteAfter(15, () -> helper.assertTrue(!ship.isParked(), "après « park off », pas de regarage automatique au sol"))
			.thenExecute(() -> {
				ship.setParked(true);
				helper.assertTrue(ship.isParked() && ship.getVelocity().length() == 0.0, "« park on » gare le vaisseau à l'arrêt");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Station ancrée : immobile malgré la gravité, état sauvegardé ; libérée, elle tombe. */
	@GameTest(skyAccess = true, maxTicks = 100)
	public void anchoredStationStaysPut(GameTestHelper helper) {
		fill(helper, 2, 5, 2, 3, 5, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(2, 5, 2));
		ship.setAnchored(true);
		Vector3d start = new Vector3d(ship.getTransform().position());
		helper.assertTrue(ship.getInverseMass() == 0.0, "station ancrée : masse infinie");
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(ship.getTransform().position().distance(start) < 1.0e-9, "la station ancrée a bougé : " + ship.getTransform());
				helper.assertTrue(ship.getMotionState() == ShipEntity.MotionState.ANCHORED, "état ANCHORED attendu : " + ship.getMotionState());
				ShipEntity reloaded = reload(helper, ship);
				helper.assertTrue(reloaded.isAnchored(), "l'ancrage doit être sauvegardé");
				ship.setAnchored(false);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(ship.getTransform().position().y() < start.y - 0.1, "libérée, la station doit tomber");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Un vaisseau dont la zone balayée touche un chunk non chargé est gelé (vitesse conservée, pose inchangée) sans
	 * que ce chunk soit chargé (règle R5) ; il repart quand la zone redevient entièrement disponible.
	 */
	@GameTest(maxTicks = 100)
	public void unavailableChunkFreezesShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		// Bloc de 3×3×3 armures lourdes, plus une fenêtre très loin : la boîte du vaisseau atteint un chunk non chargé,
		// mais son centre de masse (donc l'entité) reste près du test.
		int far = 640;
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 2, 2, 2)) {
			storage.setBlockState(pos, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		BlockPos farBlock = new BlockPos(0, 0, far);
		storage.setBlockState(farBlock, ModBlocks.WINDOW_BLOCK.defaultBlockState());
		BlockPos origin = helper.absolutePos(new BlockPos(2, 3, 2));
		int farChunkX = origin.getX() >> 4;
		int farChunkZ = (origin.getZ() + far) >> 4;
		if (level.getChunkSource().getChunkNow(farChunkX, farChunkZ) != null) {
			helper.fail("précondition : le chunk lointain " + farChunkX + ", " + farChunkZ + " est déjà chargé");
		}
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		Vector3d velocity = new Vector3d(1.0, 0.0, 0.0);
		ship.setVelocity(velocity);
		Vector3d start = new Vector3d(ship.getTransform().position());
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(ship.isFrozen(), "le vaisseau aurait dû être gelé (état " + ship.getMotionState() + ")");
				helper.assertTrue(ship.getTransform().position().distance(start) < 1.0e-12, "gelé : la pose ne doit pas changer");
				helper.assertTrue(ship.getVelocity().distance(velocity) < 1.0e-12, "gelé : vitesse conservée, " + ship.getVelocity());
				helper.assertTrue(level.getChunkSource().getChunkNow(farChunkX, farChunkZ) == null, "la physique a chargé le chunk lointain (R5)");
				ship.setBlockState(farBlock, Blocks.AIR.defaultBlockState());
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(!ship.isFrozen(), "dégel attendu une fois la zone disponible");
				helper.assertTrue(ship.getTransform().position().x() > start.x + 0.1, "le vaisseau doit repartir");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Endormi sur une dalle (y = 1), le vaisseau se réveille quand on la retire (hook M11) et retombe sur le sol de pierre posé
	 * dessous (y = 0) : il ne touche jamais le sol de barrières de la zone (y = −1).
	 */
	@GameTest(maxTicks = 300)
	public void restingShipWakesWhenGroundRemoved(GameTestHelper helper) {
		fill(helper, 1, 0, 1, 5, 0, 5, Blocks.STONE);
		fill(helper, 1, 1, 1, 5, 1, 5, Blocks.STONE);
		fill(helper, 2, 2, 2, 4, 2, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(2, 2, 2));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep(), "le vaisseau posé doit s'endormir"))
			.thenExecute(() -> fill(helper, 1, 1, 1, 5, 1, 5, Blocks.AIR))
			.thenExecuteAfter(1, () -> helper.assertTrue(!ship.isAsleep(), "le retrait du sol doit réveiller le vaisseau"))
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.isAsleep(), "reposé sur le sol de pierre, il doit se rendormir");
				double bottom = hullExtremes(helper, ship)[1];
				helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "dessous du vaisseau attendu sur le sol de pierre (y = 1) : " + bottom);
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Mesure : un vaisseau de 5000 blocs endormi ne coûte presque rien par tick (journalisé), et l'échantillonnage
	 * de sa coque reste raisonnable. Placé en orbite (gravité nulle) pour ne gêner aucun autre test.
	 */
	@GameTest(maxTicks = 100)
	public void sleepingLargeShipCostsNothing(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		BlockPos origin = helper.absolutePos(BlockPos.ZERO).atY(1400);
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		long sampleStart = System.nanoTime();
		int samples = ship.getCollisionBody().hull().size();
		double samplingMs = (System.nanoTime() - sampleStart) / 1.0e6;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep(), "le grand vaisseau immobile doit s'endormir"))
			.thenExecute(() -> {
				int runs = 2000;
				ShipPhysicsWorld world = ShipPhysicsWorld.get(level);
				long start = System.nanoTime();
				for (int i = 0; i < runs; i++) {
					// Tick complet (P8) : pré-tick puis physique et post-tick, comme en fin de tick du niveau.
					ship.tick();
					world.stepForTests(ship);
				}
				double perTick = (System.nanoTime() - start) / 1.0e3 / runs;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipCollisionTest] %d blocs, %d échantillons (échantillonnage %.2f ms) ; "
					+ "endormi : %.2f µs/tick", storage.blockCount(), samples, samplingMs, perTick));
				helper.assertTrue(perTick < 50.0, "un vaisseau endormi doit être quasi gratuit : " + perTick + " µs/tick");
				ship.discard();
			})
			.thenSucceed();
	}

	private static ShipEntity reload(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			CompoundTag saved = output.buildResult();
			ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
			return loaded;
		}
	}
}
