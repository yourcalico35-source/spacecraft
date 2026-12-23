package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.ReactorExplosionGameTests.Lane;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Drones-missiles sans ogive (docs/REMOTE_CONTROL_DESIGN.md, lot 0) : un missile est un drone qui porte un volatil (réservoir
 * d'hydrogène plein, petit réacteur allumé chargé d'uranium) et qui s'écrase. Ces tests vérifient que le volatil placé au nez explose
 * au point d'impact quand le drone éperonne à 100 m/s un vaisseau immobile d'armure lourde ({@value #TARGET_W} × {@value #TARGET_W} ×
 * {@value #TARGET_D}) ou un mur d'armure lourde de station, et que la cible est abîmée, le drone arrivant à pleine vitesse. Un
 * réservoir enterré derrière une armure lourde n'est que constaté (conseil de placement, sans assertion) ; un drone lent (10 m/s) qui
 * touche bien la cible n'explose pas (garde contre les faux positifs).
 *
 * <p>Lot {@code reactor_blasts_drones} : règles des volatils vraies, gravité des vaisseaux coupée, tir ami coupé. Chaque test a son
 * couloir ({@link Lane}), loin de tout autre test du lot. Drone et cible ont deux propriétaires différents : le serveur de test exige
 * un responsable tenu de répondre de ses actes. Chaque cas journalise ses mesures ({@code [Drone]}).
 */
public class DroneMissileGameTests {
	static final String DRONES = "spacecraft-test:reactor_blasts_drones";
	/** Cible vaisseau : largeur et hauteur (blocs). */
	static final int TARGET_W = 5;
	/** Cible : épaisseur, le long de la course du drone (blocs). */
	static final int TARGET_D = 2;
	/** Recul de l'origine du drone devant la cible (blocs) : nez à 9 blocs de la face de la cible. */
	static final int RUN_UP = 12;
	/** Vitesse d'un missile et vitesse d'un drone lent (m/s). */
	static final double FAST = 100.0;
	static final double SLOW = 10.0;
	/** Écart toléré entre le volatil, au tick de sa destruction, et le centre de l'explosion (m). */
	static final double NOSE_TOLERANCE = 2.5;
	/** Ticks laissés au vol et au choc après le lancement (le drone lent met 18 ticks à arriver). */
	static final int FLIGHT_TICKS = 40;
	/** Rayon de recherche d'une explosion autour du volatil, pour le journal (m). */
	static final double LOOKUP = 24.0;
	/** Part de {@link #FAST} que le drone doit encore avoir au dernier tick de son volatil : il arrive à pleine vitesse. */
	static final double IMPACT_SPEED_RATIO = 0.95;
	/** Jeu toléré entre le nez du drone et la face de la cible pour compter un contact (m). */
	static final double CONTACT_SLACK = 0.5;

	/** Volatil du drone : réservoir d'hydrogène plein, ou petit réacteur allumé de 10 lingots. */
	enum Payload {
		HYDROGEN, REACTOR
	}

	/** Cible : vaisseau immobile d'armure lourde, ou mur d'armure lourde de station (blocs du monde). */
	enum Target {
		SHIP, STATION
	}

	/**
	 * Drone construit : blocs, case principale du volatil et centre de sa boîte (repère du drone), décalage de l'origine du drone par
	 * rapport à la ligne de visée du couloir (centre de la section du drone sur l'axe du couloir), volatil au nez ou enterré.
	 */
	record Drone(ShipBlockStorage storage, BlockPos volatilePos, Block volatileBlock, Vec3 volatileCenter, BlockPos originOffset, boolean nose) {
		/** Centre de la face avant du drone (+x), repère du drone ; à lire avant le vol (le choc retire des blocs). */
		Vec3 noseCenter() {
			BoundingBox box = storage.bounds();
			return new Vec3(box.maxX() + 1.0, (box.minY() + box.maxY() + 1.0) / 2.0, (box.minZ() + box.maxZ() + 1.0) / 2.0);
		}
	}

	/**
	 * Mesures d'un essai : vitesse du drone au dernier tick où le volatil existait (avant le choc s'il a sauté, vitesse finale
	 * sinon), tick (depuis le lancement) où le volatil a disparu (−1 : jamais), écart du centre de
	 * l'explosion la plus récente au volatil (NaN : aucune à {@value #LOOKUP} m), genre et rayon de cette explosion, explosions
	 * survenues près de la cible depuis le lancement, avancée maximale du nez par rapport à la face de la cible relevée au lancement
	 * (m, positive au-delà de la face), vitesse finale du drone le long de sa course (m/s, au dernier tick où il existait), blocs de
	 * la cible perdus et abîmés, blocs du drone restants.
	 */
	record Measure(double impactSpeed, int goneTick, double blastOffset, CrashBlasts.@Nullable Kind blastKind, float blastRadius,
		int blastsSinceLaunch, double noseReach, double finalVx, int targetLost, int targetDamaged, int droneLeft) {
		boolean detonatedAtNose(CrashBlasts.Kind expected) {
			return blastKind == expected && blastOffset <= NOSE_TOLERANCE;
		}

		/** Le drone a-t-il touché la cible : nez arrivé à sa face (au jeu près), ou drone freiné de moitié au moins ? */
		boolean touched(double speed) {
			return noseReach >= -CONTACT_SLACK || finalVx <= speed / 2.0;
		}
	}

	// --- Cas ------------------------------------------------------------------------------------

	/** Réservoir d'hydrogène plein au nez, 100 m/s contre un vaisseau immobile d'armure lourde : explosion au nez, cible abîmée. */
	@GameTest(environment = DRONES, maxTicks = 400)
	public void noseHydrogenTankDetonatesAgainstShip(GameTestHelper helper) {
		ram(helper, 0, hydrogenDrone(true), Payload.HYDROGEN, Target.SHIP, FAST, (measure, label) -> {
			assertFullSpeed(helper, measure, label);
			helper.assertTrue(measure.detonatedAtNose(CrashBlasts.Kind.HYDROGEN), label + " : pas d'explosion d'hydrogène au nez");
			helper.assertTrue(measure.targetLost() + measure.targetDamaged() > 0, label + " : cible intacte");
		});
	}

	/** Petit réacteur allumé (10 lingots) au nez, 100 m/s contre un vaisseau immobile d'armure lourde : explosion au nez, cible abîmée. */
	@GameTest(environment = DRONES, maxTicks = 400)
	public void noseReactorDetonatesAgainstShip(GameTestHelper helper) {
		ram(helper, 1, reactorDrone(), Payload.REACTOR, Target.SHIP, FAST, (measure, label) -> {
			assertFullSpeed(helper, measure, label);
			helper.assertTrue(measure.detonatedAtNose(CrashBlasts.Kind.REACTOR), label + " : pas d'explosion de réacteur au nez");
			helper.assertTrue(measure.targetLost() + measure.targetDamaged() > 0, label + " : cible intacte");
		});
	}

	/** Réservoir d'hydrogène plein au nez, 100 m/s contre un mur d'armure lourde de station : explosion au nez, mur abîmé. */
	@GameTest(environment = DRONES, maxTicks = 400)
	public void noseHydrogenTankDetonatesAgainstStation(GameTestHelper helper) {
		ram(helper, 2, hydrogenDrone(true), Payload.HYDROGEN, Target.STATION, FAST, (measure, label) -> {
			assertFullSpeed(helper, measure, label);
			helper.assertTrue(measure.detonatedAtNose(CrashBlasts.Kind.HYDROGEN), label + " : pas d'explosion d'hydrogène au nez");
			helper.assertTrue(measure.targetLost() + measure.targetDamaged() > 0, label + " : mur intact");
		});
	}

	/**
	 * Réservoir derrière une armure lourde, 100 m/s contre un vaisseau : constat seulement (journal), pour le conseil de placement.
	 * Mesuré au lot 0 : le réservoir n'explose pas ; la cible perd 1 bloc et 5 sont abîmés ; il reste 2 blocs du drone. Enterré
	 * derrière une armure lourde, le volatil est gâché : il faut le mettre au nez.
	 */
	@GameTest(environment = DRONES, maxTicks = 400)
	public void buriedTankBehindArmorAgainstShip(GameTestHelper helper) {
		ram(helper, 3, hydrogenDrone(false), Payload.HYDROGEN, Target.SHIP, FAST, (measure, label) -> {
		});
	}

	/**
	 * Drone lent (10 m/s) au réservoir plein au nez contre un vaisseau : il touche bien la cible (nez arrivé à sa face, ou drone freiné
	 * de moitié : la norme de la vitesse seule ne prouve rien, le drone peut rebondir), et le réservoir tient : aucune explosion près de
	 * la cible depuis le lancement (compte avant et après, et non la plus récente de la file commune à tous les tests).
	 */
	@GameTest(environment = DRONES, maxTicks = 400)
	public void slowDroneDoesNotDetonate(GameTestHelper helper) {
		ram(helper, 4, hydrogenDrone(true), Payload.HYDROGEN, Target.SHIP, SLOW, (measure, label) -> {
			helper.assertTrue(measure.touched(SLOW), String.format(Locale.ROOT, "%s : aucun contact (nez à %.2f m de la face, vx finale %.2f m/s)",
				label, measure.noseReach(), measure.finalVx()));
			helper.assertValueEqual(measure.goneTick(), -1, label + " : tick de destruction du réservoir");
			helper.assertValueEqual(measure.blastsSinceLaunch(), 0, label + " : explosions près de la cible depuis le lancement");
		});
	}

	/** Le drone arrive à pleine vitesse : au moins {@value #IMPACT_SPEED_RATIO} × {@value #FAST} m/s au dernier tick de son volatil. */
	private static void assertFullSpeed(GameTestHelper helper, Measure measure, String label) {
		helper.assertTrue(measure.impactSpeed() >= IMPACT_SPEED_RATIO * FAST, String.format(Locale.ROOT, "%s : vitesse au choc %.1f m/s",
			label, measure.impactSpeed()));
	}

	// --- Essai ----------------------------------------------------------------------------------

	/** Vérification d'un essai : mesures et libellé (pour les messages). */
	interface Check {
		void accept(Measure measure, String label);
	}

	/**
	 * Drone {@code drone} lancé à {@code speed} m/s le long de +x contre la cible {@code target}, dans le couloir {@code laneIndex} :
	 * volatil armé deux ticks après l'apparition (block entities hébergées), position du volatil suivie à chaque tick jusqu'à sa
	 * disparition, bilan après {@value #FLIGHT_TICKS} ticks de vol et la file des explosions vide, journalisé puis passé à {@code check}.
	 */
	private static void ram(GameTestHelper helper, int laneIndex, Drone drone, Payload payload, Target target, double speed, Check check) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, laneIndex);
		String label = String.format(Locale.ROOT, "%s %s contre %s à %.0f m/s", payload, drone.nose() ? "au nez" : "enterré",
			target, speed);
		ShipEntity[] ship = {null};
		ShipEntity[] victim = {null};
		List<BlockPos> wall = new ArrayList<>();
		long[] launched = {-1L};
		Vec3[] last = {null};
		Vec3[] gone = {null};
		double[] lastSpeed = {0.0};
		int[] goneTick = {-1};
		// Face avant de la cible (x monde, relevée au lancement), avancée maximale du nez, vitesse le long de la course, explosions
		// près de la cible avant le lancement.
		double[] targetFace = {Double.NaN};
		double[] noseMax = {Double.NEGATIVE_INFINITY};
		double[] lastVx = {Double.NaN};
		int[] blastsBefore = {0};
		Vec3 aim = Vec3.atCenterOf(helper.absolutePos(lane.at(0, 0, 0)));
		Vec3 nose = drone.noseCenter();
		helper.onEachTick(() -> {
			ShipEntity carrier = ship[0];
			if (carrier == null || launched[0] < 0L || carrier.isRemoved()) {
				return;
			}
			noseMax[0] = Math.max(noseMax[0], carrier.getTransform().toWorld(nose).x);
			lastVx[0] = carrier.getVelocity().x();
			if (gone[0] != null) {
				return;
			}
			Vec3 center = carrier.getTransform().toWorld(drone.volatileCenter());
			if (carrier.isRemoved() || !carrier.getBlockState(drone.volatilePos()).is(drone.volatileBlock())) {
				gone[0] = center;
				goneTick[0] = (int) (level.getGameTime() - launched[0]);
			} else {
				last[0] = center;
				lastSpeed[0] = carrier.getVelocity().length();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				if (target == Target.SHIP) {
					ShipBlockStorage storage = new ShipBlockStorage();
					TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(TARGET_D - 1, TARGET_W - 1, TARGET_W - 1),
						ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					victim[0] = TopologyTests.spawn(helper, storage, lane.at(0, -TARGET_W / 2, -TARGET_W / 2));
					victim[0].setOwner(UUID.randomUUID(), "drone-target");
				} else {
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(0, -TARGET_W / 2, -TARGET_W / 2),
						lane.at(TARGET_D - 1, TARGET_W / 2, TARGET_W / 2))) {
						helper.setBlock(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK);
						wall.add(helper.absolutePos(pos.immutable()));
					}
				}
				BlockPos origin = lane.at(-RUN_UP, 0, 0).offset(drone.originOffset());
				ship[0] = TopologyTests.spawn(helper, drone.storage(), origin);
				ship[0].setOwner(UUID.randomUUID(), "drone-pilot");
			})
			.thenExecuteAfter(2, () -> {
				arm(helper, ship[0], drone, payload);
				ship[0].setVelocity(new Vector3d(speed, 0.0, 0.0));
				launched[0] = level.getGameTime();
				targetFace[0] = target == Target.SHIP ? victim[0].getTransform().toWorld(new Vec3(0.0, TARGET_W / 2.0, TARGET_W / 2.0)).x
					: helper.absolutePos(lane.at(0, 0, 0)).getX();
				blastsBefore[0] = CrashBlasts.recentCountNear(aim, LOOKUP);
			})
			.thenIdle(FLIGHT_TICKS)
			.thenWaitUntil(() -> helper.assertTrue(ReactorExplosionGameTests.settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					Vec3 reference = gone[0] != null ? gone[0] : last[0];
					CrashBlasts.Blast blast = reference == null ? null : CrashBlasts.recentNear(reference, LOOKUP);
					int[] damage = target == Target.SHIP ? shipDamage(victim[0]) : stationDamage(level, wall);
					int droneLeft = ship[0].isRemoved() ? 0 : ship[0].getStorage().blockCount();
					Measure measure = new Measure(lastSpeed[0], goneTick[0], blast == null ? Double.NaN : blast.center().distanceTo(reference),
						blast == null ? null : blast.kind(), blast == null ? 0.0F : blast.radius(), CrashBlasts.recentCountNear(aim, LOOKUP) - blastsBefore[0],
						noseMax[0] - targetFace[0], lastVx[0], damage[0], damage[1], droneLeft);
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Drone] %s : vitesse au dernier tick du volatil %.1f m/s, volatil disparu au tick %d, "
							+ "explosion %s (rayon %.2f) à %.2f m du volatil, %d explosion(s) depuis le lancement, nez à %.2f m au-delà de la face, "
							+ "vx finale %.2f m/s, cible : %d blocs perdus, %d abîmés, drone : %d blocs restants", label,
						measure.impactSpeed(), measure.goneTick(), measure.blastKind(), measure.blastRadius(), measure.blastOffset(),
						measure.blastsSinceLaunch(), measure.noseReach(), measure.finalVx(), measure.targetLost(), measure.targetDamaged(),
						measure.droneLeft()));
					check.accept(measure, label);
				} finally {
					wall.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS));
					lane.release();
				}
			})
			.thenSucceed();
	}

	/** Remplit le réservoir, ou charge et allume le réacteur (10 lingots). */
	private static void arm(GameTestHelper helper, ShipEntity ship, Drone drone, Payload payload) {
		if (payload == Payload.HYDROGEN) {
			GasTankBlockEntity tank = TopologyTests.hosted(helper, ship, drone.volatilePos(), GasTankBlockEntity.class);
			tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
		} else {
			ReactorExplosionGameTests.load(TopologyTests.hosted(helper, ship, drone.volatilePos(), ReactorBlockEntity.class), 10);
		}
	}

	/**
	 * Drone de 1 × 1 × 3 le long de +x : réservoir d'hydrogène au nez derrière deux armures légères ({@code nose}), ou enterré entre
	 * une armure légère et une armure lourde au nez.
	 */
	static Drone hydrogenDrone(boolean nose) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos tank = nose ? new BlockPos(2, 0, 0) : new BlockPos(1, 0, 0);
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 0, 0), (nose ? ModBlocks.LIGHT_ARMOR_BLOCK : ModBlocks.HEAVY_ARMOR_BLOCK).defaultBlockState());
		storage.setBlockState(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		return new Drone(storage, tank, ModBlocks.HYDROGEN_TANK, Vec3.atCenterOf(tank), BlockPos.ZERO, nose);
	}

	/** Drone de 3 × 2 × 2 le long de +x : petit réacteur (2 × 2 × 2) au nez, une plaque de 2 × 2 armures légères derrière. */
	static Drone reactorDrone() {
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, new BlockPos(1, 0, 0), turn);
		Footprints.put(storage, ModBlocks.SMALL_REACTOR, main, turn);
		return new Drone(storage, main, ModBlocks.SMALL_REACTOR, ReactorExplosionGameTests.localBoxCenter(ModBlocks.SMALL_REACTOR, main, turn),
			new BlockPos(0, -1, -1), true);
	}

	/** Blocs perdus et abîmés de la cible vaisseau (perdus : tous si elle a disparu). */
	private static int[] shipDamage(@Nullable ShipEntity target) {
		int total = TARGET_W * TARGET_W * TARGET_D;
		if (target == null || target.isRemoved()) {
			return new int[]{total, 0};
		}
		int[] damaged = {0};
		target.getStorage().forEachBlock((x, y, z, state) -> {
			if (target.getConstructionState(new BlockPos(x, y, z)) != null) {
				damaged[0]++;
			}
		});
		return new int[]{total - target.getStorage().blockCount(), damaged[0]};
	}

	/** Blocs perdus et abîmés du mur de station (positions monde). */
	private static int[] stationDamage(ServerLevel level, List<BlockPos> wall) {
		int lost = 0;
		int damaged = 0;
		for (BlockPos pos : wall) {
			BlockState state = level.getBlockState(pos);
			if (!state.is(ModBlocks.HEAVY_ARMOR_BLOCK)) {
				lost++;
				continue;
			}
			GridContext context = StaticGridManager.get(level).contextAt(pos);
			ConstructionState entry = ConstructionService.read(context, pos);
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			if (entry != null && def != null && entry.integrity() < def.maxIntegrity() - 1.0e-3F) {
				damaged++;
			}
		}
		return new int[]{lost, damaged};
	}
}
