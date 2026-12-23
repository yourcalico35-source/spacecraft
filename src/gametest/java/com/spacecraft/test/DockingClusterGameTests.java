package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.GyroController;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.List;
import java.util.Locale;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Physique des groupes amarrés et transit (P8_DESIGN §5.3, §5.4, §5.8, étapes B5 et B7) : un groupe vole comme un seul
 * corps (transformation relative constante à 1e-9 près sous 200 ticks d'entrées pilote), seul le membre de commande a des
 * commandes actives (D4), un pilote dans le membre non-repère commande le groupe, transit orbital d'un groupe (membres,
 * occupants, liens et groupe reformés dans la destination ; retour en arrière si un membre échoue), et, test croisé du lot
 * G, avec des entités embarquées sur les deux membres. Gravité des vaisseaux coupée.
 *
 * <p>Collisions d'un groupe (coque composée, chocs, réveils, critère {@code childHullTouchesGround}) :
 * {@link DockingCollisionGameTests} (B5).
 */
public class DockingClusterGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String ORBIT_NETHER = "spacecraft-test:orbit_nether";

	private static ShipBlockStorage withCockpit(ShipBlockStorage storage, BlockPos cockpit) {
		Cockpits.put(storage, cockpit, Direction.NORTH);
		return storage;
	}

	private static void charge(ShipEntity ship, BlockPos battery) {
		((BatteryBlockEntity) ship.blockEntityHost().get(battery)).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static ServerPlayer seat(GameTestHelper helper, ShipEntity ship, BlockPos cockpit, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), name);
		helper.assertTrue(ship.trySeat(player, cockpit) == InteractionResult.SUCCESS, name + " doit s'asseoir");
		return player;
	}

	private static void lock(GameTestHelper helper, DockingTests.Pair pair) {
		helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B), DockingService.LockResult.LOCKED,
			"verrouillage");
	}

	/**
	 * Angle (rad) de la rotation qui mène de {@code from} à {@code to}, replié dans [0 ; π] : à ne cumuler que sur des pas plus
	 * petits que π (un tick), jamais sur tout un vol (un tour complet y vaut 0).
	 */
	private static double rotationStep(Quaterniondc from, Quaterniondc to) {
		return 2.0 * Math.acos(Math.min(1.0, Math.abs(new Quaterniond(to).dot(from))));
	}

	/**
	 * Angle parcouru par un vaisseau, cumulé tick par tick (pas d'un tick, donc jamais replié) : un tour complet compte 2π au
	 * lieu de 0. Appeler {@link #step} à chaque tick.
	 */
	private static final class TurnMeter {
		private final ShipEntity ship;
		private final Quaterniond last;
		private double total;

		TurnMeter(ShipEntity ship) {
			this.ship = ship;
			this.last = new Quaterniond(ship.getTransform().rotation());
		}

		void step() {
			Quaterniondc now = ship.getTransform().rotation();
			total += rotationStep(last, now);
			last.set(now);
		}

		double total() {
			return total;
		}
	}

	/**
	 * Moment d'inertie (kg·m²) de l'ensemble {@code members} autour de l'axe monde unitaire {@code axis} passant par leur centre de
	 * masse commun, recalculé ici membre par membre (tenseur propre tourné, plus {@code m·(|d|² − (d·axe)²)}, Huygens) sans le code
	 * du groupe ({@code ShipCluster#composite}) ; un seul membre : son inertie propre.
	 */
	private static double inertiaAbout(Vector3dc axis, ShipEntity... members) {
		double mass = 0.0;
		Vector3d center = new Vector3d();
		for (ShipEntity member : members) {
			mass += member.getMass();
			center.fma(member.getMass(), member.getTransform().position());
		}
		center.div(mass);
		double inertia = 0.0;
		for (ShipEntity member : members) {
			Vector3d local = member.getTransform().rotation().transformInverse(new Vector3d(axis));
			inertia += member.getInertia(new Matrix3d()).transform(new Vector3d(local)).dot(local);
			Vector3d offset = new Vector3d(member.getTransform().position()).sub(center);
			double along = offset.dot(axis);
			inertia += member.getMass() * (offset.lengthSquared() - along * along);
		}
		return inertia;
	}

	/** Vitesse de rotation visée à pleine commande autour d'un axe d'inertie {@code inertia} ({@link GyroController#turnRate}). */
	private static double pilotTurnRate(int gyroscopes, double inertia) {
		return GyroController.turnRate(gyroscopes * BlockDefinitions.GYROSCOPE.maxTorqueNm(), inertia, ShipController.PILOT_ANGULAR_SPEED,
			ShipSettings.maxAngularSpeed);
	}

	/**
	 * Paire verrouillée lancée vers le haut à 2 m/s, pilote de A (repère) aux commandes : 200 ticks de lacet et de tangage
	 * (gyroscopes de A) ; à chaque tick, la transformation relative B→A reste celle du lien à 1e-9 près, et le groupe a
	 * réellement tourné : angle cumulé tick par tick (l'angle entre la pose de départ et celle d'arrivée, replié dans [0 ; π],
	 * ne dit rien après plusieurs tours), le même pour B que pour A, et vitesse de rotation établie (ticks 100 à 200) égale, à
	 * 5 % près, à celle que le pilote vise avec l'inertie du groupe axe par axe (tangage 0,6, lacet 1), bornée en norme par
	 * {@link ShipSettings#maxAngularSpeed} comme dans la physique (ce groupe léger l'atteint : l'inertie du groupe est
	 * contrôlée par {@link #pilotInChildFliesCluster}).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 260)
	public void dockedPairFliesRigidly(GameTestHelper helper) {
		ShipBlockStorage storageA = withCockpit(DockingTests.simpleA(), new BlockPos(0, 1, 0));
		storageA.setBlockState(new BlockPos(0, -1, 0), ModBlocks.GYROSCOPE.defaultBlockState());
		storageA.setBlockState(new BlockPos(-1, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		storageA.setBlockState(new BlockPos(-1, -1, 0), ModBlocks.GYROSCOPE.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 3), storageA, DockingTests.simpleB(), new Vector3d(0.2, 0.0, 0.0), 0.0);
		charge(pair.a(), new BlockPos(-1, 0, 0));
		ServerPlayer pilot = seat(helper, pair.a(), new BlockPos(0, 1, 0), "rigid-pilot");
		double[] worst = new double[1];
		int[] checked = new int[1];
		TurnMeter[] turnA = new TurnMeter[1];
		TurnMeter[] turnB = new TurnMeter[1];
		double[] turnedAt100 = new double[1];
		double[] targets = new double[2];
		double[] expectedRate = new double[1];
		LocalTransform[] link = new LocalTransform[1];
		helper.runAfterDelay(3, () -> {
			lock(helper, pair);
			link[0] = pair.b().dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_B).transform();
			turnA[0] = new TurnMeter(pair.a());
			turnB[0] = new TurnMeter(pair.b());
			pair.a().setVelocity(new Vector3d(0.0, 2.0, 0.0));
		});
		helper.onEachTick(() -> {
			if (link[0] == null || checked[0] >= 200) {
				return;
			}
			turnA[0].step();
			turnB[0].step();
			if (checked[0] == 100) {
				turnedAt100[0] = turnA[0].total();
				// Poste face au nord : tangage autour de l'axe x de A, lacet autour de son axe y ; consigne de chaque axe avec
				// l'inertie du groupe autour de cet axe.
				Vector3d pitchAxis = pair.a().getTransform().rotation().transform(new Vector3d(1.0, 0.0, 0.0));
				Vector3d yawAxis = pair.a().getTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0));
				targets[0] = 0.6 * pilotTurnRate(2, inertiaAbout(pitchAxis, pair.a(), pair.b()));
				targets[1] = 1.0 * pilotTurnRate(2, inertiaAbout(yawAxis, pair.a(), pair.b()));
				// La physique borne la norme de la vitesse angulaire (ShipPhysics#integrateVelocity).
				expectedRate[0] = Math.min(Math.hypot(targets[0], targets[1]), ShipSettings.maxAngularSpeed);
			}
			pair.a().applyPilotInput(new PilotInput(0.0F, 0.0F, 0.0F, 0.6F, 1.0F, 0.0F), false);
			if (DockingTests.cluster(pair.b()) != null) {
				worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(pair.b(), pair.a()), link[0]));
				checked[0]++;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(checked[0] >= 200, "ticks vérifiés : " + checked[0]);
			double tolerance = DockingTests.precision(pair.a());
			helper.assertTrue(worst[0] < tolerance, "transformation relative constante : écart maximal " + worst[0] + " (tolérance " + tolerance + ")");
			double turned = turnA[0].total();
			double rate = (turned - turnedAt100[0]) / (100 / 20.0);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Docking] vol en groupe : écart maximal %.3e bloc sur %d ticks, rotation cumulée %.3f rad "
				+ "(B %.3f), %.4f rad/s établis pour %.4f attendus (consignes du groupe : tangage %.4f, lacet %.4f ; borne %.4f)", worst[0],
				checked[0], turned, turnB[0].total(), rate, expectedRate[0], targets[0], targets[1], ShipSettings.maxAngularSpeed));
			helper.assertTrue(Math.abs(turnB[0].total() - turned) < 1.0e-6, "B a tourné avec A : " + turnB[0].total() + " / " + turned + " rad");
			helper.assertTrue(Math.abs(rate - expectedRate[0]) < 0.05 * expectedRate[0],
				"vitesse de rotation du groupe " + rate + " rad/s, attendue " + expectedRate[0] + " rad/s");
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			pair.a().discard();
			pair.b().discard();
		});
	}

	/**
	 * Deux postes, deux pilotes : le membre de commande est celui dont le pilote a donné l'entrée la plus récente ; l'autre
	 * a ses commandes passives (contrôleur inactif, gyroscope au repos) et son HUD affiche « autre vaisseau du groupe ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void passiveMemberControllerInactive(GameTestHelper helper) {
		ShipBlockStorage storageA = withCockpit(DockingTests.simpleA(), new BlockPos(0, 1, 0));
		storageA.setBlockState(new BlockPos(-1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipBlockStorage storageB = withCockpit(DockingTests.simpleB(), new BlockPos(1, 1, 0));
		storageB.setBlockState(new BlockPos(1, -1, 0), ModBlocks.GYROSCOPE.defaultBlockState());
		storageB.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		// Au-dessus du plafond de barrières (y = 8) : l'armure lourde de A, en x = 0, touchait le mur ouest en tournant.
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), storageA, storageB, new Vector3d(0.2, 0.0, 0.0), 0.0);
		charge(pair.b(), new BlockPos(2, 0, 0));
		ServerPlayer pilotA = seat(helper, pair.a(), new BlockPos(0, 1, 0), "passive-a");
		ServerPlayer pilotB = seat(helper, pair.b(), new BlockPos(1, 1, 0), "passive-b");
		GyroscopeBlockEntity gyroB = (GyroscopeBlockEntity) pair.b().blockEntityHost().get(new BlockPos(1, -1, 0));
		boolean[] locked = new boolean[1];
		helper.runAfterDelay(3, () -> {
			lock(helper, pair);
			locked[0] = true;
		});
		int[] tick = new int[1];
		helper.onEachTick(() -> {
			tick[0]++;
			if (locked[0] && tick[0] < 20) {
				pair.a().applyPilotInput(new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F), false);
			} else if (tick[0] >= 20 && tick[0] < 40) {
				pair.b().applyPilotInput(new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, -1.0F, 0.0F), false);
			}
		});
		helper.runAfterDelay(15, () -> {
			ShipCluster cluster = DockingTests.cluster(pair.a());
			helper.assertTrue(cluster != null && cluster.frame() == pair.a(), "repère : A (plus lourd) : " + cluster);
			helper.assertTrue(cluster.controlMember() == pair.a(), "membre de commande : A");
			helper.assertTrue(pair.a().isFlightControlActive() && !pair.b().isFlightControlActive(), "seul A a des commandes actives");
			helper.assertTrue(!pair.b().control().isActive(), "contrôleur de B inactif");
			helper.assertTrue(gyroB.usage() == 0.0, "gyroscope de B au repos : " + gyroB.usage());
			helper.assertTrue((DockingService.hudFlags(pair.b()) & PilotStatusPayload.CONTROLLED_BY_OTHER) != 0, "HUD de B : autre vaisseau");
			helper.assertTrue((DockingService.hudFlags(pair.a()) & PilotStatusPayload.CONTROLLED_BY_OTHER) == 0, "HUD de A : aux commandes");
			helper.assertTrue(Math.abs(pair.b().physicsMass() - cluster.totalMass()) < 1.0e-9, "masse vue par B : celle du groupe");
		});
		helper.runAfterDelay(35, () -> {
			ShipCluster cluster = DockingTests.cluster(pair.a());
			helper.assertTrue(cluster.controlMember() == pair.b(), "entrée la plus récente : B prend les commandes");
			helper.assertTrue(!pair.a().isFlightControlActive() && pair.b().isFlightControlActive(), "A devient passif");
			helper.assertTrue(gyroB.usage() > 0.0, "gyroscope de B sollicité");
			pilotA.stopRiding();
			pilotB.stopRiding();
			ConstructionTests.remove(helper, pilotA);
			ConstructionTests.remove(helper, pilotB);
			pair.a().discard();
			pair.b().discard();
			helper.succeed();
		});
	}

	/**
	 * Pilote dans le membre non-repère (B, plus léger, seul à avoir un poste et des gyroscopes) : il commande tout le groupe
	 * (A, le repère, tourne aussi), avec l'inertie du groupe ; le groupe reste rigide. La vitesse de lacet de A, aux ticks 40 et
	 * 80 de la commande, est celle que {@link GyroController#turnRate} donne avec l'inertie du groupe (recalculée ici membre par
	 * membre), à 5 % près ; avec la seule inertie de B, la consigne serait au moins 30 % plus haute (vérifié dans le test) et
	 * l'assertion échouerait. L'angle est cumulé tick par tick : celui entre la pose de départ et celle d'arrivée, replié dans
	 * [0 ; π], retombe près de 0 à chaque tour. Au-dessus du plafond de la zone, loin des barrières : en y = 3, la colonne
	 * lourde de A frottait le mur ouest en tournant ; vol libre vérifié à chaque mesure (aucun contact du groupe avec le monde depuis
	 * le départ).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void pilotInChildFliesCluster(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		for (int y = -1; y <= 1; y++) {
			storageA.setBlockState(new BlockPos(-1, y, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		ShipBlockStorage storageB = withCockpit(DockingTests.simpleB(), new BlockPos(1, 1, 0));
		storageB.setBlockState(new BlockPos(1, -1, 0), ModBlocks.GYROSCOPE.defaultBlockState());
		storageB.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		storageB.setBlockState(new BlockPos(2, -1, 0), ModBlocks.GYROSCOPE.defaultBlockState());
		// Au-dessus du plafond de barrières (y = 8) : la colonne lourde de A, en x = 0, touchait le mur ouest en tournant.
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), storageA, storageB, new Vector3d(0.2, 0.0, 0.0), 0.0);
		charge(pair.b(), new BlockPos(2, 0, 0));
		ServerPlayer pilot = seat(helper, pair.b(), new BlockPos(1, 1, 0), "child-pilot");
		TurnMeter[] turn = new TurnMeter[1];
		LocalTransform[] link = new LocalTransform[1];
		double[] worst = new double[1];
		// Corps du repère A : une fois verrouillé, celui du groupe (une partie par membre), donc les contacts des deux coques.
		IntSupplier contacts = TopologyTests.worldContacts(helper, pair.a());
		helper.runAfterDelay(3, () -> {
			lock(helper, pair);
			turn[0] = new TurnMeter(pair.a());
			link[0] = pair.b().dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_B).transform();
		});
		helper.onEachTick(() -> {
			if (link[0] != null) {
				turn[0].step();
				pair.b().applyPilotInput(new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F), false);
				worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(pair.b(), pair.a()), link[0]));
			}
		});
		// Lacet du poste de B (face au nord) : autour de l'axe y de B. Vitesse de A autour de cet axe, consigne avec l'inertie
		// du groupe et, pour preuve que la mesure tranche, avec celle de B seul.
		double[] groupRate = new double[1];
		for (int tick : new int[] {20, 40, 80}) {
			helper.runAfterDelay(3 + tick, () -> {
				Vector3d axis = pair.b().getTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0));
				double yawRate = Math.abs(pair.a().getAngularVelocity().dot(axis));
				double groupInertia = inertiaAbout(axis, pair.a(), pair.b());
				groupRate[0] = pilotTurnRate(2, groupInertia);
				double childRate = pilotTurnRate(2, inertiaAbout(axis, pair.b()));
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Docking] pilote de B, tick %d : lacet de A %.4f rad/s, visé %.4f avec l'inertie "
					+ "du groupe (%.4g kg·m²), %.4f avec celle de B seul ; angle cumulé %.3f rad", tick, yawRate, groupRate[0], groupInertia,
					childRate, turn[0].total()));
				if (tick >= 40) {
					helper.assertValueEqual(contacts.getAsInt(), 0, "tick " + tick + " : vol libre, sans contact depuis le départ");
					helper.assertTrue(childRate > 1.3 * groupRate[0], "la consigne de B seul (" + childRate + " rad/s) doit se distinguer de celle "
						+ "du groupe (" + groupRate[0] + " rad/s)");
					helper.assertTrue(Math.abs(yawRate - groupRate[0]) < 0.05 * groupRate[0],
						"tick " + tick + " : lacet de A " + yawRate + " rad/s, visé avec l'inertie du groupe " + groupRate[0] + " rad/s");
				}
			});
		}
		helper.runAfterDelay(3 + 80, () -> {
			ShipCluster cluster = DockingTests.cluster(pair.b());
			helper.assertTrue(cluster != null && cluster.frame() == pair.a() && cluster.controlMember() == pair.b(),
				"repère A, membre de commande B : " + cluster);
			double turned = turn[0].total();
			helper.assertTrue(turned > 0.5 * groupRate[0] * 80 / 20.0, "le repère A tourne sous la commande du pilote de B : " + turned
				+ " rad cumulés");
			double tolerance = DockingTests.precision(pair.a());
			helper.assertTrue(worst[0] < tolerance, "groupe rigide : écart " + worst[0] + " (tolérance " + tolerance + ")");
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			pair.a().discard();
			pair.b().discard();
			helper.succeed();
		});
	}

	/**
	 * Transit orbital d'un groupe (vers le Nether) : retour en arrière simulé (le second membre échoue : le premier revient,
	 * groupe reformé au départ), puis passage réel : deux membres arrivés, liens et groupe reformés dans la destination,
	 * même transformation relative, occupants des deux membres rassis.
	 */
	@GameTest(environment = ORBIT_NETHER, maxTicks = 3000)
	public void dockedClusterOrbitTransit(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 3, 3), withCockpit(DockingTests.simpleA(), new BlockPos(0, 1, 0)),
			withCockpit(DockingTests.simpleB(), new BlockPos(1, 1, 0)), new Vector3d(0.2, 0.0, 0.0), 0.0);
		ServerPlayer pilotA = seat(helper, pair.a(), new BlockPos(0, 1, 0), "transit-a");
		ServerPlayer pilotB = seat(helper, pair.b(), new BlockPos(1, 1, 0), "transit-b");
		LocalTransform[] before = new LocalTransform[1];
		Vec3 destination = new Vec3(pair.a().getX(), 200.0, pair.a().getZ());
		ShipEntity[] arrived = new ShipEntity[2];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				lock(helper, pair);
				before[0] = DockingTests.relative(pair.b(), pair.a());
				// Destination prête d'abord (en jeu, OrbitTransitions ne lance jamais un passage vers des chunks non chargés).
				OrbitGameTests.forceNether(nether, destination, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe formé avant le transit : " + cluster);
				// Échec simulé du second membre : le premier, déjà passé, revient ; son pilote garde la pile de son curseur.
				for (ServerPlayer pilot : List.of(pilotA, pilotB)) {
					for (int slot = 0; slot < 36; slot++) {
						pilot.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
					}
					pilot.containerMenu.setCarried(new ItemStack(Items.IRON_INGOT, 64));
				}
				TestHooks.failTransfer(2);
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), nether, destination, null) == null, "le transit aurait dû échouer");
				helper.assertTrue(nether.getEntity(pair.a().getUUID()) == null && nether.getEntity(pair.b().getUUID()) == null,
					"aucun membre resté dans la destination");
				ShipEntity a = (ShipEntity) helper.getLevel().getEntity(pair.a().getUUID());
				ShipEntity b = (ShipEntity) helper.getLevel().getEntity(pair.b().getUUID());
				helper.assertTrue(a != null && b != null, "les deux membres sont au départ");
				helper.assertTrue(DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR) && DockingTests.linked(b, CONNECTOR_B, DockLink.Kind.CONNECTOR),
					"liens gardés");
				helper.assertTrue(DockingTests.cluster(a) != null && DockingTests.cluster(a).contains(b), "groupe reformé au départ");
				helper.assertTrue(DockingTests.deviation(DockingTests.relative(b, a), before[0]) < 1.0e-6, "même transformation relative au retour");
				helper.assertTrue(pilotA.getVehicle() == a && pilotB.getVehicle() == b, "occupants rassis au départ");
				for (ServerPlayer pilot : List.of(pilotA, pilotB)) {
					ItemStack carried = pilot.containerMenu.getCarried();
					helper.assertTrue(carried.is(Items.IRON_INGOT) && carried.getCount() == 64, "pile au curseur du pilote au départ : " + carried);
					pilot.containerMenu.setCarried(ItemStack.EMPTY);
					pilot.getInventory().clearContent();
				}
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity a = (ShipEntity) helper.getLevel().getEntity(pair.a().getUUID());
				ShipCluster cluster = a == null ? null : DockingTests.cluster(a);
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe au départ avant le vrai passage : " + cluster);
				ShipEntity frame = ShipTransfer.transferCluster(cluster.members(), nether, destination, null);
				helper.assertTrue(frame != null && frame.level() == nether, "transit refusé");
				arrived[0] = (ShipEntity) nether.getEntity(pair.a().getUUID());
				arrived[1] = (ShipEntity) nether.getEntity(pair.b().getUUID());
				helper.assertTrue(arrived[0] != null && arrived[1] != null, "deux membres arrivés");
				helper.assertTrue(helper.getLevel().getEntity(pair.a().getUUID()) == null && helper.getLevel().getEntity(pair.b().getUUID()) == null,
					"plus rien au départ");
				ShipCluster reformed = DockingTests.cluster(arrived[0]);
				helper.assertTrue(reformed != null && reformed.contains(arrived[1]), "groupe reformé dans la destination : " + reformed);
				double deviation = DockingTests.deviation(DockingTests.relative(arrived[1], arrived[0]), before[0]);
				helper.assertTrue(deviation < 1.0e-6, "même transformation relative : écart " + deviation);
				helper.assertTrue(DockingTests.linked(arrived[0], CONNECTOR_A, DockLink.Kind.CONNECTOR)
					&& DockingTests.linked(arrived[1], CONNECTOR_B, DockLink.Kind.CONNECTOR), "liens arrivés avec les vaisseaux");
			})
			.thenExecuteAfter(2, () -> {
				ServerPlayer seatedA = nether.getServer().getPlayerList().getPlayer(pilotA.getUUID());
				ServerPlayer seatedB = nether.getServer().getPlayerList().getPlayer(pilotB.getUUID());
				helper.assertTrue(seatedA != null && seatedA.getVehicle() == arrived[0], "pilote de A rassis");
				helper.assertTrue(seatedB != null && seatedB.getVehicle() == arrived[1], "pilote de B rassis");
				helper.assertTrue(DockingTests.cluster(arrived[0]) != null, "groupe toujours formé après un tick dans la destination");
				seatedA.stopRiding();
				seatedB.stopRiding();
				ConstructionTests.remove(helper, seatedA);
				ConstructionTests.remove(helper, seatedB);
				arrived[0].discard();
				arrived[1].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Lot G (test croisé) : transit orbital d'un groupe amarré qui porte des entités, un objet posé sur le pont de A (repère) et
	 * un mouton sur celui de B. Retour en arrière simulé (le second membre échoue : A, déjà passé, revient), puis passage réel ;
	 * à chaque étape, chaque entité est embarquée sur son membre, aux mêmes pieds, placée à {@code T(pieds)}, et il n'en existe
	 * qu'un exemplaire dans les deux niveaux (aucun doublon, aucune perte).
	 */
	@GameTest(environment = ORBIT_NETHER, maxTicks = 3000)
	public void dockedClusterTransitCarriesEntities(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipBlockStorage deckA = DockingTests.blocks(CONNECTOR_A, DockingTests.connector(Direction.EAST));
		ShipBlockStorage deckB = DockingTests.blocks(CONNECTOR_B, DockingTests.connector(Direction.WEST));
		for (int z = -1; z <= 1; z++) {
			for (int x = -1; x <= 0; x++) {
				deckA.setBlockState(new BlockPos(x, 0, z), DockingTests.armor());
			}
			for (int x = 1; x <= 2; x++) {
				deckB.setBlockState(new BlockPos(x, 0, z), DockingTests.armor());
			}
		}
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 3), deckA, deckB, new Vector3d(0.2, 0.0, 0.0), 0.0);
		ItemEntity item = helper.spawnItem(Items.DIAMOND, new Vec3(1.5, 4.5, 3.5));
		Sheep sheep = helper.spawnWithNoFreeWill(EntityTypes.SHEEP, new Vec3(5.5, 4.3, 3.5));
		// Marque propre à ce test : seuls ses objet et mouton sont comptés (les tests voisins du lot en posent aussi).
		String mark = "spacecraft_test_" + java.util.UUID.randomUUID();
		item.addTag(mark);
		sheep.addTag(mark);
		Vec3 destination = new Vec3(pair.a().getX(), 200.0, pair.a().getZ());
		Vec3[] feet = new Vec3[2];
		ShipEntity[] arrived = new ShipEntity[2];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				lock(helper, pair);
				OrbitGameTests.forceNether(nether, destination, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && CarriedEntities.isCarried(sheep)
				&& ShipAttachable.of(item).onGround && ShipAttachable.of(sheep).onGround, "objet et mouton pas encore posés"))
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				helper.assertTrue(ShipAttachable.of(item).shipId == pair.a().getId() && ShipAttachable.of(sheep).shipId == pair.b().getId(),
					"objet sur A, mouton sur B");
				feet[0] = ShipAttachable.of(item).feet;
				feet[1] = ShipAttachable.of(sheep).feet;
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe formé avant le transit : " + cluster);
				TestHooks.failTransfer(2);
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), nether, destination, null) == null, "le transit aurait dû échouer");
				ShipEntity a = (ShipEntity) helper.getLevel().getEntity(pair.a().getUUID());
				ShipEntity b = (ShipEntity) helper.getLevel().getEntity(pair.b().getUUID());
				helper.assertTrue(a != null && b != null, "les deux membres sont au départ");
				checkCarried(helper, a, b, feet, "retour en arrière");
				checkUnique(helper, helper.getLevel(), nether, destination, mark, "retour en arrière");
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity a = (ShipEntity) helper.getLevel().getEntity(pair.a().getUUID());
				ShipCluster cluster = a == null ? null : DockingTests.cluster(a);
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe au départ avant le vrai passage : " + cluster);
				ShipEntity frame = ShipTransfer.transferCluster(cluster.members(), nether, destination, null);
				helper.assertTrue(frame != null && frame.level() == nether, "transit refusé");
				arrived[0] = (ShipEntity) nether.getEntity(pair.a().getUUID());
				arrived[1] = (ShipEntity) nether.getEntity(pair.b().getUUID());
				helper.assertTrue(arrived[0] != null && arrived[1] != null, "deux membres arrivés");
				checkCarried(helper, arrived[0], arrived[1], feet, "arrivée");
				checkUnique(helper, helper.getLevel(), nether, destination, mark, "arrivée");
			})
			.thenExecuteAfter(3, () -> {
				// Un peu plus tard, toujours embarqués et en place (le groupe reformé les porte).
				checkCarried(helper, arrived[0], arrived[1], feet, "trois ticks après l'arrivée");
				for (ShipEntity ship : arrived) {
					for (Entity entity : CarriedEntities.carriedBy(ship)) {
						entity.discard();
					}
					ship.discard();
				}
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/** Un objet (diamant) embarqué sur {@code a} et un mouton sur {@code b}, aux pieds notés au départ, placés à {@code T(pieds)}. */
	private static void checkCarried(GameTestHelper helper, ShipEntity a, ShipEntity b, Vec3[] feet, String moment) {
		List<Entity> onA = CarriedEntities.carriedBy(a);
		List<Entity> onB = CarriedEntities.carriedBy(b);
		helper.assertTrue(onA.size() == 1 && onA.getFirst() instanceof ItemEntity item && item.getItem().is(Items.DIAMOND),
			moment + " : embarqués sur A " + onA);
		helper.assertTrue(onB.size() == 1 && onB.getFirst() instanceof Sheep, moment + " : embarqués sur B " + onB);
		check(helper, a, onA.getFirst(), feet[0], moment + ", objet");
		check(helper, b, onB.getFirst(), feet[1], moment + ", mouton");
	}

	private static void check(GameTestHelper helper, ShipEntity ship, Entity entity, Vec3 feet, String what) {
		ShipAttachment attachment = ShipAttachable.of(entity);
		helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), what + " : attaché à " + (attachment == null ? null : attachment.shipId));
		helper.assertTrue(attachment.feet.distanceTo(feet) < 1.0e-9, what + " : pieds " + attachment.feet + " au lieu de " + feet);
		Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, AttachFrames.anchorHeight(entity));
		helper.assertTrue(entity.position().distanceTo(expected) < 1.0e-6, what + " : à " + entity.position().distanceTo(expected) + " bloc de T(pieds)");
		helper.assertTrue(entity.level() == ship.level(), what + " : niveau");
	}

	/** Exactement un diamant et un mouton dans les deux niveaux réunis (zone du test et destination). */
	private static void checkUnique(GameTestHelper helper, ServerLevel departure, ServerLevel nether, Vec3 destination, String mark, String moment) {
		AABB here = new AABB(helper.absolutePos(BlockPos.ZERO)).inflate(48.0);
		AABB there = new AABB(destination, destination).inflate(48.0);
		// Seules les entités marquées par ce test (une copie dupliquée porterait la même marque) : les voisins n'interfèrent plus.
		int diamonds = departure.getEntitiesOfClass(ItemEntity.class, here, entity -> entity.getItem().is(Items.DIAMOND) && entity.entityTags().contains(mark)).size()
			+ nether.getEntitiesOfClass(ItemEntity.class, there, entity -> entity.getItem().is(Items.DIAMOND) && entity.entityTags().contains(mark)).size();
		int sheep = departure.getEntitiesOfClass(Sheep.class, here, entity -> entity.entityTags().contains(mark)).size()
			+ nether.getEntitiesOfClass(Sheep.class, there, entity -> entity.entityTags().contains(mark)).size();
		helper.assertTrue(diamonds == 1 && sheep == 1, moment + " : " + diamonds + " diamant(s), " + sheep + " mouton(s) au total");
	}
}
