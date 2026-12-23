package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LandingGears;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3d;
import org.joml.Vector3d;

/**
 * Collisions vaisseau↔vaisseau en jeu (P8 lot A, P8_DESIGN §4 et §15 A4, A6, A7) : choc réel en orbite (quantité de
 * mouvement, aucun recouvrement), vaisseau posé sur un autre puis sommeil des deux, atterrissage sur une station ancrée,
 * vaisseau garé immobile, réveil d'un vaisseau posé sur un autre qui part, dégâts des deux côtés, patins des parties d'un corps
 * composé, et mesures de coût (journal {@code [ShipPerf]}).
 *
 * <p>Structure de test : 8×8×8 d'air (16 × 8 × 16 pour {@link #shipLeavingWakesShipOnTop}), sol de barrières en y = −1 ; les tests
 * au sol posent leur propre sol de pierre en y = 0 ({@link #ground}, surface en y = 1) : aucun vaisseau ne touche les barrières.
 * {@code skyAccess} retire le plafond.
 * Les vaisseaux restent au-dessus de l'emprise de la structure : leurs chunks sont ceux du test, donc tickés.
 */
public class ShipShipCollisionGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String SHIP_PERF = "spacecraft-test:ship_perf";

	/** Poussée de test (émule un pilote) : force monde par vaisseau ; tient le vaisseau éveillé tant qu'elle existe. */
	private static final Map<ShipEntity, Vector3d> THRUST = new WeakHashMap<>();
	/** Vaisseaux tenus éveillés sans force (mesures au contact). */
	private static final Set<ShipEntity> KEEP_AWAKE = Collections.newSetFromMap(new WeakHashMap<>());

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
				return THRUST.containsKey(ship) || KEEP_AWAKE.contains(ship);
			}
		});
	}

	// --- Chocs ----------------------------------------------------------------------------------

	/**
	 * Choc réel en orbite (gravité coupée) : A (3 × 3 × 3, 6 m/s) heurte B immobile et endormi (réveillé d'avance par
	 * l'approche de A). Quantité de mouvement conservée à 2 % près, B part plus vite que A, aucun recouvrement des coques
	 * pendant 40 ticks.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void headOnCollisionInOrbit(GameTestHelper helper) {
		ShipEntity a = spawn(helper, new BlockPos(0, 12, 2), 3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity b = spawn(helper, new BlockPos(5, 12, 2), 3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		a.setVelocity(new Vector3d(6.0, 0.0, 0.0));
		Vector3d before = momentum(a, b);
		double[] deepest = {0.0};
		boolean[] touched = {false};
		helper.onEachTick(() -> {
			deepest[0] = Math.max(deepest[0], Math.max(overlapDepth(a, b), overlapDepth(b, a)));
			touched[0] |= a.getCollisionBody().hasShipContact();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(touched[0] && b.getVelocity().x() >= a.getVelocity().x() - 1.0e-3 && b.getVelocity().x() > 1.0,
				"choc attendu : A " + a.getVelocity() + ", B " + b.getVelocity()))
			.thenExecute(() -> {
				Vector3d after = momentum(a, b);
				helper.assertTrue(after.distance(before) < 0.02 * before.length(), "quantité de mouvement : " + before + " → " + after);
				helper.assertTrue(!b.isAsleep(), "B heurté doit être éveillé");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipShipTest] choc en orbite : A %.3f m/s, B %.3f m/s, écart de quantité de "
					+ "mouvement %.4f %%", a.getVelocity().x(), b.getVelocity().x(), 100.0 * after.distance(before) / before.length()));
			})
			.thenIdle(30)
			.thenExecute(() -> {
				helper.assertTrue(deepest[0] < 0.05, "recouvrement des coques : " + deepest[0]);
				a.discard();
				b.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau posé sur un autre (gravité pleine) : le petit tombe de deux blocs sur le grand, posé sur le sol. Les deux
	 * s'endorment, sans s'interpénétrer, et leurs poses ne bougent plus.
	 */
	@GameTest(maxTicks = 300)
	public void shipRestsOnShipAndBothSleep(GameTestHelper helper) {
		ground(helper);
		ShipEntity bottom = spawn(helper, new BlockPos(1, 1, 1), 6, 1, 6, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity top = spawn(helper, new BlockPos(2, 4, 2), 3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		double[] deepest = {0.0};
		helper.onEachTick(() -> deepest[0] = Math.max(deepest[0], Math.max(overlapDepth(top, bottom), overlapDepth(bottom, top))));
		Vector3d[] rest = new Vector3d[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(bottom.isAsleep() && top.isAsleep() && hullMinY(helper, top) < 2.5,
				"le petit doit se poser sur le grand et les deux s'endormir : " + describe(bottom) + " / " + describe(top) + ", y = " + hullMinY(helper, top)))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(hullMinY(helper, top) - 2.0) < 0.05, "le petit repose sur le grand (y = 2) : " + hullMinY(helper, top));
				helper.assertTrue(Math.abs(hullMinY(helper, bottom) - 1.0) < 0.05, "le grand repose sur le sol de pierre (y = 1) : "
					+ hullMinY(helper, bottom));
				helper.assertTrue(deepest[0] < 0.05, "interpénétration : " + deepest[0]);
				rest[0] = new Vector3d(bottom.getTransform().position());
				rest[1] = new Vector3d(top.getTransform().position());
			})
			.thenIdle(20)
			.thenExecute(() -> {
				helper.assertTrue(bottom.isAsleep() && top.isAsleep(), "toujours endormis");
				helper.assertTrue(bottom.getTransform().position().distance(rest[0]) < 1.0e-4 && top.getTransform().position().distance(rest[1]) < 1.0e-4,
					"poses immobiles");
				bottom.discard();
				top.discard();
			})
			.thenSucceed();
	}

	/**
	 * Atterrissage sur une station ancrée en l'air : le vaisseau se pose dessus et s'endort en moins de 100 ticks ; variance de
	 * pose < 1e-4 ensuite ; la station n'a pas bougé.
	 */
	@GameTest(skyAccess = true, maxTicks = 200)
	public void landingOnAnchoredStationSleeps(GameTestHelper helper) {
		ShipEntity station = spawn(helper, new BlockPos(1, 4, 1), 6, 1, 6, ModBlocks.HEAVY_ARMOR_BLOCK);
		station.setAnchored(true);
		Vector3d stationStart = new Vector3d(station.getTransform().position());
		ShipEntity ship = spawn(helper, new BlockPos(2, 7, 2), 3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		long start = helper.getLevel().getGameTime();
		List<Vector3d> poses = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep() && ship.isSupported(), "le vaisseau doit s'endormir posé sur la station : "
				+ ship.getMotionState()))
			.thenExecute(() -> {
				long ticks = helper.getLevel().getGameTime() - start;
				helper.assertTrue(ticks < 100, "sommeil en " + ticks + " ticks");
				helper.assertTrue(Math.abs(hullMinY(helper, ship) - 5.0) < 0.05, "posé sur la station (y = 5) : " + hullMinY(helper, ship));
			})
			.thenExecuteFor(20, () -> poses.add(new Vector3d(ship.getTransform().position())))
			.thenExecute(() -> {
				double spread = 0.0;
				for (Vector3d pose : poses) {
					spread = Math.max(spread, pose.distance(poses.getFirst()));
				}
				helper.assertTrue(spread * spread < 1.0e-4, "variance de pose : " + spread);
				helper.assertTrue(station.getTransform().position().distance(stationStart) == 0.0, "la station ancrée a bougé");
				helper.assertTrue(station.getMotionState() == ShipEntity.MotionState.ANCHORED, "station : " + station.getMotionState());
				station.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Un vaisseau garé sur ses trains est un obstacle immobile : heurté par un autre, il ne bouge pas et reste garé. */
	@GameTest(maxTicks = 300)
	public void parkedShipIsStatic(GameTestHelper helper) {
		ground(helper);
		fill(helper, 4, 2, 2, 6, 2, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int[] corner : new int[][] {{4, 2}, {6, 2}, {4, 4}, {6, 4}}) {
			helper.setBlock(new BlockPos(corner[0], 1, corner[1]), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		}
		ShipEntity parked = assemble(helper, new BlockPos(5, 2, 3));
		Vector3d[] start = new Vector3d[1];
		ShipEntity[] mover = new ShipEntity[1];
		boolean[] touched = {false};
		helper.onEachTick(() -> touched[0] |= mover[0] != null && mover[0].getCollisionBody().hasShipContact());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(parked.isParked(), "le vaisseau sur ses trains doit se garer : " + parked.getMotionState()))
			.thenExecute(() -> {
				start[0] = new Vector3d(parked.getTransform().position());
				// En x = 1, pas contre le mur de barrières x = −1.
				mover[0] = spawn(helper, new BlockPos(1, 1, 2), 2, 2, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
				mover[0].setVelocity(new Vector3d(10.0, 0.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(touched[0] && mover[0].getVelocity().x() <= 0.0,
				"le vaisseau lancé doit heurter le vaisseau garé : " + mover[0].getVelocity()))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertTrue(parked.isParked(), "toujours garé : " + parked.getMotionState());
				helper.assertTrue(parked.getTransform().position().distance(start[0]) == 0.0, "le vaisseau garé a bougé : "
					+ parked.getTransform().position() + " au lieu de " + start[0]);
				helper.assertTrue(Math.max(overlapDepth(mover[0], parked), overlapDepth(parked, mover[0])) < 0.05, "interpénétration");
				parked.discard();
				mover[0].discard();
			})
			.thenSucceed();
	}

	/**
	 * Réveil par un vaisseau qui part (critère A4) : un petit vaisseau endormi sur un grand, endormi lui aussi (posés à des
	 * positions entières : échantillons exactement sur les arêtes de l'autre coque) ; une poussée latérale fait glisser le grand
	 * hors de dessous : le petit se réveille et tombe sur le sol.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 300)
	public void shipLeavingWakesShipOnTop(GameTestHelper helper) {
		// Zone large : le grand glisse de plus de 3 blocs vers l'est, il lui faut de la place avant le mur de barrières.
		ground(helper);
		ShipEntity bottom = spawn(helper, new BlockPos(1, 1, 2), 4, 1, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity top = spawn(helper, new BlockPos(2, 2, 3), 2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.startSequence()
			.thenIdle(5)
			.thenWaitUntil(() -> helper.assertTrue(bottom.isAsleep() && top.isAsleep() && Math.abs(hullMinY(helper, top) - 2.0) < 0.05,
				"les deux doivent s'endormir l'un sur l'autre : " + describe(bottom) + " / " + describe(top) + ", y = " + hullMinY(helper, top)))
			.thenExecute(() -> THRUST.put(bottom, new Vector3d(bottom.getMass() * 40.0, 0.0, 0.0)))
			.thenExecuteAfter(2, () -> helper.assertTrue(!top.isAsleep(), "le vaisseau du dessus doit se réveiller quand le dessous part"))
			.thenWaitUntil(() -> helper.assertTrue(hullMinX(helper, bottom) > 4.5, "le vaisseau du dessous doit être parti : " + hullMinX(helper, bottom)))
			.thenExecute(() -> {
				// Arrêté net une fois sorti : lancé à ≈ 17 m/s, il glissait jusqu'au mur de barrières de la zone (x = 8, puis 16).
				THRUST.remove(bottom);
				bottom.stopMotion();
			})
			.thenWaitUntil(() -> helper.assertTrue(top.isAsleep() && Math.abs(hullMinY(helper, top) - 1.0) < 0.05,
				"le vaisseau du dessus doit retomber sur le sol : y = " + hullMinY(helper, top) + ", " + describe(top) + " ; x haut "
					+ hullMinX(helper, top) + ", x bas " + hullMinX(helper, bottom) + ", y bas " + hullMinY(helper, bottom) + " ; " + describe(bottom)))
			.thenExecute(() -> {
				bottom.discard();
				top.discard();
			})
			.thenSucceed();
	}

	// --- Dégâts ---------------------------------------------------------------------------------

	/**
	 * Dégâts des deux côtés (critère A6) : deux vaisseaux d'armure légère se heurtent à 20 m/s en orbite ; des armures des deux
	 * faces en contact sont endommagées ou détruites, et rien n'est abîmé dans le monde (pas de part « monde »). Le vaisseau
	 * lancé a un propriétaire : B, à l'arrêt, est éperonné et ses dégâts suivent les règles des armes (dégâts de collision v2,
	 * COLLISION_DAMAGE.md §2.10 : un éperonneur sans propriétaire ni pilote n'abîme rien chez les tiers sur un serveur
	 * multijoueur, et le serveur de GameTest en est un).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void shipShipImpactDamagesBoth(GameTestHelper helper) {
		ShipEntity a = spawn(helper, new BlockPos(0, 12, 2), 3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity b = spawn(helper, new BlockPos(5, 12, 2), 3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		// Armure de station juste sous le point de choc : elle ne doit rien recevoir.
		fill(helper, 3, 10, 2, 4, 10, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		a.setOwner(java.util.UUID.randomUUID(), "shipship-rammer");
		a.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(damagedFace(a, 2) > 0 && damagedFace(b, 0) > 0,
				"armures endommagées attendues des deux côtés : A " + damagedFace(a, 2) + ", B " + damagedFace(b, 0)))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(3, 10, 2, 4, 10, 4)) {
					BlockState state = helper.getBlockState(pos);
					helper.assertTrue(state.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.of(state) == BuildStage.COMPLETE,
						"bloc du monde abîmé par un choc entre vaisseaux en " + pos);
				}
				SpaceCraft.LOGGER.info("[ShipShipTest] choc à 20 m/s : {} armure(s) touchée(s) sur A, {} sur B", damagedFace(a, 2), damagedFace(b, 0));
				a.discard();
				b.discard();
			})
			.thenSucceed();
	}

	// --- Corps à parties (critère A1) -----------------------------------------------------------

	/**
	 * Patins de toutes les parties d'un corps composé (API de B5) : un corps formé d'un vaisseau sans train (partie 0) et d'un
	 * vaisseau à train posé sur le sol (partie 1, {@link CollisionBody.Part#of}) touche le sol par la partie 1.
	 */
	@GameTest(maxTicks = 40)
	public void gearsOfEveryPartAreProbed(GameTestHelper helper) {
		ShipEntity frame = spawn(helper, new BlockPos(1, 4, 1), 3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		frame.setAnchored(true);
		ShipBlockStorage gearBlocks = new ShipBlockStorage();
		gearBlocks.setBlockState(0, 1, 0, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		gearBlocks.setBlockState(0, 0, 0, ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		ShipEntity member = ShipEntity.create(helper.getLevel(), gearBlocks, helper.absolutePos(new BlockPos(5, 0, 5)));
		helper.assertTrue(helper.getLevel().addFreshEntity(member), "ajout du membre");
		member.setAnchored(true);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertValueEqual(member.getCollisionBody().hull().gearCount(), 1, "train du membre");
				// Repères identiques à l'orientation près : p_repère = p_membre + (origine du membre − origine du repère).
				BlockPos offset = member.getSeedOrigin().subtract(frame.getSeedOrigin());
				CollisionBody body = new CollisionBody();
				body.setParts(List.of(new CollisionBody.Part(frame.getCollisionBody().shipHull(), frame, new Matrix3d(), new Vector3d()),
					CollisionBody.Part.of(member, new Matrix3d(), new Vector3d(offset.getX(), offset.getY(), offset.getZ()))));
				RigidBodyState pose = new RigidBodyState();
				pose.position.set(frame.getTransform().position());
				pose.rotation.set(frame.getTransform().rotation());
				body.setPose(pose, frame.getCenterOfMass());
				LevelCollisionWorld world = new LevelCollisionWorld(helper.getLevel());
				helper.assertTrue(LandingGears.contact(body, world) == LandingGears.GearContact.TOUCHING,
					"le patin de la partie 1 doit toucher le sol");
				body.setParts(List.of(new CollisionBody.Part(frame.getCollisionBody().shipHull(), frame, new Matrix3d(), new Vector3d())));
				helper.assertTrue(LandingGears.contact(body, world) == LandingGears.GearContact.FREE, "sans la partie 1 : aucun patin au sol");
				frame.discard();
				member.discard();
			})
			.thenSucceed();
	}

	// --- Mesures (P8_DESIGN §16, journal [ShipPerf]) --------------------------------------------

	/**
	 * Coût de la physique d'un vaisseau de 5 000 blocs (20 × 10 × 25) posé sur une dalle de barrières et tenu éveillé, après
	 * une chauffe longue (la mesure du lot 0, 5 ticks de chauffe, compte la compilation du code chaud), et coût d'une
	 * modification de sa coque. Cibles : 1 ms/tick, 0,2 ms par modification ; seule une régression grossière fait échouer.
	 */
	@GameTest(environment = SHIP_PERF, maxTicks = 600)
	public void landedLargeShipCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		// Dalle et vaisseau centrés sur l'emprise de la structure (chunks du test : tickés), à une hauteur propre à chaque mesure
		// du lot ship_perf (les tests d'un lot sont placés côte à côte : leurs dalles ne doivent pas se recouper).
		BlockPos floor = helper.absolutePos(new BlockPos(-8, 250, -10));
		for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(23, 0, 28))) {
			level.setBlockAndUpdate(pos, Blocks.BARRIER.defaultBlockState());
		}
		ShipBlockStorage blocks = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
			blocks.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(level, blocks, floor.offset(2, 1, 2));
		KEEP_AWAKE.add(ship);
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isSupported() && ship.getVelocity().length() < 0.01,
				"vaisseau posé sur la dalle : " + ship.getVelocity() + ", " + ship.getMotionState()))
			.thenExecute(() -> {
				double restingMs = measurePhysics(ship, 400, 300);
				int contacts = ship.getCollisionBody().lastContactCount();
				// Modification de la coque : un bloc du dessus retiré puis remis, coque relue après chaque changement.
				BlockPos local = new BlockPos(10, 9, 12);
				BlockState armor = ship.getBlockState(local);
				for (int i = 0; i < 200; i++) {
					ship.setBlockState(local, i % 2 == 0 ? Blocks.AIR.defaultBlockState() : armor);
					ship.getCollisionBody().hull();
				}
				int edits = 400;
				long hullNanos = 0;
				for (int i = 0; i < edits; i++) {
					ship.setBlockState(local, i % 2 == 0 ? Blocks.AIR.defaultBlockState() : armor);
					long start = System.nanoTime();
					ship.getCollisionBody().hull();
					hullNanos += System.nanoTime() - start;
				}
				double hullMs = hullNanos / 1.0e6 / edits;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] lot A, 5 000 blocs posés (chauffe 400 ticks) : %.3f ms/tick (cible 1, %d "
					+ "contacts au dernier sous-pas) ; une modification de la coque %.4f ms (cible 0,2)", restingMs, contacts, hullMs));
				helper.assertTrue(restingMs < 3.0, "physique au contact du sol : " + restingMs + " ms/tick (cible 1, marge × 3)");
				helper.assertTrue(hullMs < 0.6, "modification de la coque : " + hullMs + " ms (cible 0,2, marge × 3)");
				KEEP_AWAKE.remove(ship);
				ship.discard();
				for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(23, 0, 28))) {
					level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
				}
			})
			.thenSucceed();
	}

	/**
	 * Coût d'un îlot de 2 × 2 048 blocs en appui (16 × 8 × 16 l'un sur l'autre, le dessous sur une dalle de barrières), tenus
	 * éveillés : étape du monde physique (îlot, post-tick) en moyenne sur 100 ticks après chauffe. Cible 1,5 ms/tick.
	 */
	@GameTest(environment = SHIP_PERF, maxTicks = 600)
	public void twoLargeShipsContactCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos floor = helper.absolutePos(new BlockPos(-6, 280, -6));
		for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(19, 0, 19))) {
			level.setBlockAndUpdate(pos, Blocks.BARRIER.defaultBlockState());
		}
		ShipEntity bottom = largeSlab(level, floor.offset(2, 1, 2));
		ShipEntity top = largeSlab(level, floor.offset(2, 9, 2));
		KEEP_AWAKE.add(bottom);
		KEEP_AWAKE.add(top);
		helper.assertTrue(level.addFreshEntity(bottom) && level.addFreshEntity(top), "ajout des vaisseaux");
		ShipPhysicsWorld world = ShipPhysicsWorld.get(level);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(bottom.isSupported() && top.isSupported() && bottom.getVelocity().length() < 0.01
				&& top.getVelocity().length() < 0.01, "vaisseaux posés : " + bottom.getVelocity() + " / " + top.getVelocity()))
			.thenExecute(() -> {
				for (int i = 0; i < 300; i++) {
					bottom.tick();
					top.tick();
					world.stepForTests(bottom, top);
				}
				int runs = 100;
				long nanos = 0;
				int pairContacts = 0;
				for (int i = 0; i < runs; i++) {
					bottom.tick();
					top.tick();
					long start = System.nanoTime();
					world.stepForTests(bottom, top);
					nanos += System.nanoTime() - start;
					pairContacts = world.lastPairContacts();
				}
				double perTick = nanos / 1.0e6 / runs;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] lot A, îlot 2 × 2 048 blocs en appui : %.3f ms/tick (cible 1,5) ; %d contacts "
					+ "entre vaisseaux, %d au sol, au dernier sous-pas", perTick, pairContacts, bottom.getCollisionBody().lastContactCount()));
				helper.assertTrue(world.lastMultiBodyIslands() == 1, "un îlot de deux corps attendu : " + world.lastMultiBodyIslands());
				helper.assertTrue(pairContacts > 0, "contacts entre les deux vaisseaux attendus");
				helper.assertTrue(Math.abs(hullMinY(helper, top) - hullMaxY(helper, bottom)) < 0.05, "le dessus repose sur le dessous : "
					+ hullMinY(helper, top) + " / " + hullMaxY(helper, bottom));
				helper.assertTrue(perTick < 4.5, "îlot de deux grands vaisseaux : " + perTick + " ms/tick (cible 1,5, marge × 3)");
				KEEP_AWAKE.remove(bottom);
				KEEP_AWAKE.remove(top);
				bottom.discard();
				top.discard();
				for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(19, 0, 19))) {
					level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
				}
			})
			.thenSucceed();
	}

	private static ShipEntity largeSlab(ServerLevel level, BlockPos origin) {
		ShipBlockStorage blocks = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 15, 7, 15)) {
			blocks.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return ShipEntity.create(level, blocks, origin);
	}

	/** Durée moyenne (ms) de la physique seule ({@code simulateRegistered}) sur {@code runs} ticks, après {@code warmup} ticks de chauffe. */
	private static double measurePhysics(ShipEntity ship, int warmup, int runs) {
		for (int i = 0; i < warmup; i++) {
			ship.simulateRegistered();
		}
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			ship.simulateRegistered();
		}
		return (System.nanoTime() - start) / 1.0e6 / runs;
	}

	// --- Outils ---------------------------------------------------------------------------------

	private static ShipEntity spawn(GameTestHelper helper, BlockPos origin, int sizeX, int sizeY, int sizeZ, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sizeX - 1, sizeY - 1, sizeZ - 1)) {
			storage.setBlockState(pos, block.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(origin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Sol de pierre en y = 0 sur toute l'emprise de la zone (surface en y = 1), au-dessus du sol de barrières. */
	private static void ground(GameTestHelper helper) {
		var zone = helper.getRelativeBounds();
		fill(helper, 0, 0, 0, (int) Math.round(zone.getXsize()) - 1, 0, (int) Math.round(zone.getZsize()) - 1, Blocks.STONE);
	}

	private static void fill(GameTestHelper helper, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			helper.setBlock(pos, block);
		}
	}

	private static boolean atRest(ShipEntity ship) {
		return ship.getVelocity().length() < 0.01 && ship.getAngularVelocity().length() < 0.01;
	}

	private static String describe(ShipEntity ship) {
		return String.format(Locale.ROOT, "%s v %.5f ω %.5f appui %s contacts %d contact vaisseau %s", ship.getMotionState(), ship.getVelocity().length(),
			ship.getAngularVelocity().length(), ship.isSupported(), ship.getCollisionBody().lastContactCount(), ship.getCollisionBody().hasShipContact());
	}

	private static Vector3d momentum(ShipEntity... ships) {
		Vector3d p = new Vector3d();
		for (ShipEntity ship : ships) {
			p.fma(ship.getMass(), ship.getVelocity());
		}
		return p;
	}

	/** Armures endommagées (entrée de construction) ou détruites sur la tranche locale {@code x = column} d'un pavé 3 × 3 × 3. */
	private static int damagedFace(ShipEntity ship, int column) {
		int count = 0;
		for (BlockPos local : BlockPos.betweenClosed(column, 0, 0, column, 2, 2)) {
			BlockState state = ship.getBlockState(local);
			if (state.isAir() || ship.getConstructionState(local) != null || BuildStage.of(state) != BuildStage.COMPLETE) {
				count++;
			}
		}
		return count;
	}

	/** Profondeur maximale des échantillons de coque de {@code a} dans les blocs pleins de {@code b} (sous leur face libre la plus proche). */
	public static double overlapDepth(ShipEntity a, ShipEntity b) {
		HullSamples hull = a.getCollisionBody().hull();
		ShipTransform from = a.getTransform();
		ShipTransform to = b.getTransform();
		Vector3d world = new Vector3d();
		Vector3d local = new Vector3d();
		double deepest = 0.0;
		for (int i = 0; i < hull.size(); i++) {
			from.localToWorld(hull.x(i), hull.y(i), hull.z(i), world);
			to.worldToLocal(world, local);
			int x = (int) Math.floor(local.x);
			int y = (int) Math.floor(local.y);
			int z = (int) Math.floor(local.z);
			if (!full(b, x, y, z)) {
				continue;
			}
			double depth = 1.0;
			double[] offsets = {local.x - x, local.y - y, local.z - z};
			for (Direction direction : Direction.values()) {
				if (full(b, x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ())) {
					continue;
				}
				int axis = direction.getAxis().ordinal();
				double inside = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0 - offsets[axis] : offsets[axis];
				depth = Math.min(depth, inside);
			}
			deepest = Math.max(deepest, depth);
		}
		return deepest;
	}

	private static boolean full(ShipEntity ship, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		return BlockBoxes.of(ship.getBlockState(pos), pos).isFull();
	}

	/** Extrême monde de la coque sur un axe (0 : x, 1 : y), relatif au test : minimum si {@code min}, sinon maximum. */
	private static double hullExtreme(GameTestHelper helper, ShipEntity ship, int axis, boolean min) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		Vector3d p = new Vector3d();
		double best = min ? Double.MAX_VALUE : -Double.MAX_VALUE;
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			double value = axis == 0 ? p.x - origin.getX() : p.y - origin.getY();
			best = min ? Math.min(best, value) : Math.max(best, value);
		}
		return best;
	}

	private static double hullMinY(GameTestHelper helper, ShipEntity ship) {
		return hullExtreme(helper, ship, 1, true);
	}

	private static double hullMaxY(GameTestHelper helper, ShipEntity ship) {
		return hullExtreme(helper, ship, 1, false);
	}

	private static double hullMinX(GameTestHelper helper, ShipEntity ship) {
		return hullExtreme(helper, ship, 0, true);
	}
}
