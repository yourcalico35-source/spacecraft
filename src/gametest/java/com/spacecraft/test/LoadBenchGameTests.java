package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.network.ShipContentsSync;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.earth.EarthClearance;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Banc ponctuel de l'audit de sécurité du 2026-12-05, lot D (charge serveur) : mesures avant et après les corrections de 5.C1
 * (bascules de suivi d'un vaisseau) et de 5.H1 (200 vaisseaux immobiles et 20 en mouvement). Aucune assertion de durée : les
 * chiffres vont au journal ({@code [LoadBench]}). Lot isolé {@code load_bench} ; banc désactivé après les mesures (retiré de la
 * liste des points d'entrée du mod de test). Pour remesurer : l'ajouter à {@code fabric-gametest} dans
 * {@code src/gametest/resources/fabric.mod.json}, puis {@code ./gradlew runGameTest -PgameTests=spacecraft-test:load_bench_game_tests_*},
 * sans autre processus Java ; résultats du 2026-12-06 dans {@code P8_DESIGN.md} §4.9 (budget de zones : {@code BACKLOG.md},
 * contre-revue du lot D).
 */
public class LoadBenchGameTests {
	static final String LOAD_BENCH = "spacecraft-test:load_bench";

	/**
	 * 5.C1 : un vaisseau suivi puis oublié en boucle par le même joueur (client modifié à la limite du suivi) : la coque de 5 000 blocs
	 * du banc de rendu, puis un pavé de 32 × 16 × 32 blocs de 64 sortes (palette large).
	 */
	@GameTest(environment = LOAD_BENCH, maxTicks = 100)
	public void benchTrackingFlips(GameTestHelper helper) {
		ShipEntity hull = TopologyTests.spawn(helper, PerfShips.hull5000(), new BlockPos(2, 60, 2));
		ShipEntity mixed = TopologyTests.spawn(helper, mixed(), new BlockPos(2, 90, 2));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "bench-flips");
		helper.startSequence()
			.thenIdle(1)
			.thenExecute(() -> {
				for (ShipEntity ship : List.of(hull, mixed)) {
					// Compteurs sur les 450 bascules (chauffe comprise) : la première bascule encode et envoie toujours.
					long encodingsBefore = ShipContentsSync.encodings();
					long sendsBefore = ShipContentsSync.contentSends();
					flips(ship, probe.player, 50);
					probe.reset();
					int n = 400;
					long start = System.nanoTime();
					flips(ship, probe.player, n);
					long nanos = System.nanoTime() - start;
					String totals = String.format(Locale.ROOT, " ; sur les %d bascules, chauffe comprise : %d encodage(s), %d contenu(s) envoyé(s)", n + 50,
						ShipContentsSync.encodings() - encodingsBefore, ShipContentsSync.contentSends() - sendsBefore);
					List<ShipContentsPayload> sent = probe.payloads(ShipContentsPayload.class);
					long bytes = 0;
					for (ShipContentsPayload payload : sent) {
						bytes += payload.encodedSize();
					}
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[LoadBench] 5.C1 %d bascules de suivi (vaisseau de %d blocs) : %.1f µs par bascule, "
							+ "%d contenus complets envoyés (%.1f Kio chacun), %.2f Mio au total, %.2f Kio par bascule%s", n, ship.getStorage().blockCount(),
						nanos / 1.0e3 / n, sent.size(), sent.isEmpty() ? 0.0 : bytes / 1024.0 / sent.size(), bytes / 1024.0 / 1024.0, bytes / 1024.0 / n,
						totals));
				}
				hull.discard();
				mixed.discard();
				probe.remove(helper);
			})
			.thenSucceed();
	}

	/** Pavé de 32 × 16 × 32 blocs de 64 sortes (états de blocs vanilla et du mod) : palette large, comme une base décorée. */
	private static ShipBlockStorage mixed() {
		List<net.minecraft.world.level.block.state.BlockState> states = new ArrayList<>();
		for (net.minecraft.world.level.block.Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
			net.minecraft.world.level.block.state.BlockState state = block.defaultBlockState();
			if (states.size() < 64 && state.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
				&& !state.hasBlockEntity()) {
				states.add(state);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		int i = 0;
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 31, 15, 31)) {
			storage.setBlockState(pos, states.get((i++ * 7919) % states.size()));
		}
		return storage;
	}

	private static void flips(ShipEntity ship, ServerPlayer player, int n) {
		for (int i = 0; i < n; i++) {
			EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
			EntityTrackingEvents.STOP_TRACKING.invoker().onStopTracking(ship, player);
		}
	}

	/**
	 * 5.H1 : 200 vaisseaux de 27 blocs endormis (grille de 15 × 14, pas de 9 blocs) et 20 vaisseaux qui volent 20 blocs au-dessus,
	 * chacun dans son couloir.
	 * Étape du monde physique (tous inscrits, comme en jeu), collisions d'entités loin et près d'un vaisseau, lancers de rayons,
	 * plus proche vaisseau, et un pas de 1 000 balles qui passent entre les deux couches.
	 */
	@GameTest(environment = LOAD_BENCH, maxTicks = 200)
	public void benchManyShips(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = helper.absolutePos(new BlockPos(0, 120, 0));
		LongSet forced = TopologyTests.forceChunks(level, base.offset(-16, 0, -16), base.offset(150, 0, 150));
		List<ShipEntity> resting = new ArrayList<>();
		List<ShipEntity> movers = new ArrayList<>();
		for (int i = 0; i < 200; i++) {
			resting.add(TopologyTests.spawn(helper, cube(3), new BlockPos((i % 15) * 9, 120, (i / 15) * 9)));
		}
		// Un couloir de 6 blocs par vaisseau en mouvement (aucun ne croise un autre en faisant demi-tour).
		for (int i = 0; i < 20; i++) {
			movers.add(TopologyTests.spawn(helper, cube(3), new BlockPos((i % 4) * 30, 140, i * 6)));
		}
		List<ShipEntity> all = new ArrayList<>(resting);
		all.addAll(movers);
		ShipEntity[] array = all.toArray(new ShipEntity[0]);
		ShipPhysicsWorld world = ShipPhysicsWorld.get(level);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(all.stream().allMatch(ship -> ShipManager.get(level).byId(ship.getId()) == ship),
				"vaisseaux du banc pas encore tous chargés"))
			.thenExecute(() -> {
				for (int t = 0; t < 400 && !allAsleep(resting); t++) {
					steer(movers, base.getX() + 2.0, base.getX() + 128.0);
					step(world, array);
				}
				int asleep = 0;
				for (ShipEntity ship : resting) {
					asleep += ship.isAsleep() ? 1 : 0;
				}
				for (int t = 0; t < 200; t++) {
					steer(movers, base.getX() + 2.0, base.getX() + 128.0);
					step(world, array);
				}
				int runs = 200;
				long physics = 0;
				for (int t = 0; t < runs; t++) {
					steer(movers, base.getX() + 2.0, base.getX() + 128.0);
					for (ShipEntity ship : array) {
						ship.tick();
					}
					long start = System.nanoTime();
					world.stepForTests(array);
					physics += System.nanoTime() - start;
				}
				// Collisions d'entités (mixin M1) : loin de tout vaisseau, puis posée sur un vaisseau endormi.
				ArmorStand far = new ArmorStand(level, base.getX() + 60.5, base.getY() + 10.0, base.getZ() + 60.5);
				ShipEntity under = resting.get(100);
				ArmorStand near = new ArmorStand(level, under.getWorldBounds().getCenter().x, under.getWorldBounds().maxY + 0.05,
					under.getWorldBounds().getCenter().z);
				Vec3 fall = new Vec3(0.0, -0.1, 0.0);
				long farNanos = collide(far, fall, 2_000);
				long nearNanos = collide(near, fall, 2_000);
				int calls = 20_000;
				farNanos = collide(far, fall, calls);
				nearNanos = collide(near, fall, calls);
				// Rayons de 50 blocs entre les couches, et plus proche vaisseau à 16 blocs.
				ShipManager manager = ShipManager.get(level);
				long rayNanos = 0;
				long nearestNanos = 0;
				int rays = 20_000;
				for (int pass = 0; pass < 2; pass++) {
					long start = System.nanoTime();
					for (int i = 0; i < rays; i++) {
						Vec3 from = new Vec3(base.getX() + (i % 120), base.getY() + 10.0, base.getZ() + (i % 97));
						manager.raycast(from, from.add(50.0, 0.0, 3.0));
					}
					rayNanos = System.nanoTime() - start;
					start = System.nanoTime();
					for (int i = 0; i < rays; i++) {
						manager.nearest(new Vec3(base.getX() + (i % 120), base.getY() + 10.0, base.getZ() + (i % 97)), 16.0);
					}
					nearestNanos = System.nanoTime() - start;
				}
				// Balles : 1 000 balles de gatling vers +x à y + 10 (aucun impact), 10 pas après 10 pas de chauffe.
				BulletSystem bullets = WeaponService.bullets(level);
				bullets.clear();
				Shooter shooter = Shooter.natural(level);
				long bulletNanos = 0;
				for (int pass = 0; pass < 2; pass++) {
					bullets.clear();
					for (int i = 0; i < 1_000; i++) {
						bullets.add(new Vec3(base.getX() - 10.0, base.getY() + 10.0 + (i % 5) * 0.1, base.getZ() + (i % 130)), new Vec3(400.0, 0.0, 0.0),
							BlockDefinitions.GATLING_TURRET, shooter, 100.0);
					}
					long start = System.nanoTime();
					for (int t = 0; t < 10; t++) {
						bullets.step(level, level.getGameTime());
					}
					bulletNanos = System.nanoTime() - start;
				}
				bullets.clear();
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[LoadBench] 5.H1 %d vaisseaux chargés (%d immobiles dont %d endormis, %d en mouvement, %d retirés) : "
						+ "étape physique %.3f ms/tick, %d îlot(s) multiples ; collision d'entité loin %.2f µs, près %.2f µs ; rayon de 50 blocs %.2f µs ; "
						+ "plus proche vaisseau %.2f µs ; pas de 1 000 balles %.3f ms", manager.size(), resting.size(), asleep, movers.size(), all.stream().filter(ShipEntity::isRemoved).count(),
					physics / 1.0e6 / runs, world.lastMultiBodyIslands(), farNanos / 1.0e3 / calls, nearNanos / 1.0e3 / calls, rayNanos / 1.0e3 / rays,
					nearestNanos / 1.0e3 / rays, bulletNanos / 1.0e6 / 10));
				for (ShipEntity ship : all) {
					ship.discard();
				}
				TopologyTests.releaseChunks(level, forced);
			})
			.thenSucceed();
	}

	private static ShipBlockStorage cube(int size) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1), TopologyTests.armor());
		return storage;
	}

	/**
	 * Contre-revue du lot D, 5.B3 : coût du budget de tickets de zone d'{@link EarthClearance} par demande (réservations seules, aucun
	 * ticket posé) : groupes dans le budget du tick (cas d'un joueur honnête), puis 64 groupes trop gros pour un tick qui attendent le
	 * crédit chacun à son tour (budget de 100 carrés par tick), sur 20 ticks. Carrés d'une grande boîte de vaisseau pour comparaison.
	 */
	@GameTest(environment = LOAD_BENCH, maxTicks = 60)
	public void benchAreaCredit(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Object[] groups = new Object[64];
		for (int i = 0; i < groups.length; i++) {
			groups[i] = new Object();
		}
		int perTick = 20_000;
		long[] fitsNanos = new long[1];
		long[] waitingNanos = new long[1];
		int[] passed = new int[1];
		helper.startSequence()
			.thenExecute(() -> {
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = Integer.MAX_VALUE;
					reserveRounds(level, groups, 10, 20L, perTick);
					long start = System.nanoTime();
					reserveRounds(level, groups, 10, 20L, 10 * perTick);
					fitsNanos[0] = System.nanoTime() - start;
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenIdle(1)
			.thenExecuteFor(20, () -> {
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = 100;
					long start = System.nanoTime();
					// Un groupe servi seul repasse sans frais dans le même tick : on compte les ticks où l'un d'eux est passé.
					passed[0] += reserveRounds(level, groups, groups.length, 1_000L, perTick) > 0 ? 1 : 0;
					waitingNanos[0] += System.nanoTime() - start;
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenExecute(() -> {
				BlockPos p = helper.absolutePos(BlockPos.ZERO);
				AABB large = new AABB(p.getX(), p.getY(), p.getZ(), p.getX() + 200.0, p.getY() + 80.0, p.getZ() + 120.0);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[LoadBench] 5.B3 budget de zones : %.0f ns par demande dans le budget du tick ; "
					+ "%.0f ns par demande d'un groupe trop gros (64 en file, un groupe servi seul dans %d tick(s) sur 20) ; boîte de 200 × 80 × 120 blocs : "
					+ "%d carré(s)", fitsNanos[0] / (10.0 * perTick), waitingNanos[0] / (20.0 * perTick), passed[0], EarthClearance.areaTiles(large)));
			})
			.thenSucceed();
	}

	private static int reserveRounds(ServerLevel level, Object[] groups, int count, long tiles, int calls) {
		int passed = 0;
		for (int i = 0; i < calls; i++) {
			if (EarthClearance.reserveGroup(level, groups[i % count], tiles)) {
				passed++;
			}
		}
		return passed;
	}

	private static boolean allAsleep(List<ShipEntity> ships) {
		for (ShipEntity ship : ships) {
			if (!ship.isAsleep()) {
				return false;
			}
		}
		return true;
	}

	/** Vaisseaux en mouvement : ±2 m/s en x, demi-tour aux bords de la grille (ils restent au-dessus d'elle, dans les chunks forcés). */
	private static void steer(List<ShipEntity> movers, double minX, double maxX) {
		for (ShipEntity ship : movers) {
			double vx = ship.getVelocity().x();
			double target = Math.abs(vx) < 0.5 ? 2.0 : Math.signum(vx) * 2.0;
			if (ship.getX() > maxX) {
				target = -2.0;
			} else if (ship.getX() < minX) {
				target = 2.0;
			}
			ship.setVelocity(new Vector3d(target, 0.0, 0.0));
		}
	}

	private static void step(ShipPhysicsWorld world, ShipEntity[] ships) {
		for (ShipEntity ship : ships) {
			ship.tick();
		}
		world.stepForTests(ships);
	}

	private static long collide(ArmorStand entity, Vec3 move, int calls) {
		long start = System.nanoTime();
		for (int i = 0; i < calls; i++) {
			ShipEntityCollisions.collide(entity, move);
		}
		return System.nanoTime() - start;
	}
}
