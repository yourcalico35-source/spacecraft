package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TerrainClaims;
import com.spacecraft.content.VanillaBlastResistance;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.CollisionCraters;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Cratères des crashs dans le terrain (COLLISION_DAMAGE.md §7). Chaque test est seul dans son lot (environnements
 * {@code crater_*}) : ses arènes, des cubes de matériau posés en l'air autour de la position du test, chunks forcés, dépassent la
 * zone de test et ne doivent toucher aucun autre test.
 * <ul>
 *   <li>{@code crater_measure} : explosions de cratère appelées directement, énergies des paliers du petit et du grand vaisseau,
 *       dans la pierre, la terre, le sable, l'obsidienne et la bedrock, le netherrack du Nether et la pierre de l'End ; blocs
 *       du mod épargnés ; objets bornés.</li>
 *   <li>{@code crater_crash} : vrais crashs (gravité coupée) : paliers de vitesse, dégâts des vaisseaux identiques au tableau
 *       des paliers, eau, vaisseau sans responsable, responsable en mode aventure, coût.</li>
 *   <li>{@code crater_off} : règle de jeu désactivée.</li>
 *   <li>{@code crater_claims} (D1, audit du 2026-12-05) : crash dans une zone protégée, sans puis avec la règle
 *       {@code spacecraft:claims_protect_terrain}.</li>
 *   <li>{@code crater_rest} (gravité active) : aucun cratère sans vrai choc (vaisseau posé, poussée, trains, chevauchement).</li>
 * </ul>
 */
public class CollisionCraterGameTests {
	private static final String MEASURE = "spacecraft-test:crater_measure";
	private static final String CRASH = "spacecraft-test:crater_crash";
	private static final String OFF = "spacecraft-test:crater_off";
	private static final String REST = "spacecraft-test:crater_rest";
	private static final String CLAIMS = "spacecraft-test:crater_claims";
	/** Énergies des paliers (J), mesurées par {@code CollisionDamageGameTests} : petit vaisseau puis grand, 20, 40, 70, 100 m/s. */
	private static final double[] SMALL = {2.79e6, 1.06e7, 3.34e7, 7.0e7};
	private static final double[] LARGE = {2.97e7, 1.14e8, 3.55e8, 7.29e8};
	private static final int[] SPEEDS = {20, 40, 70, 100};

	/** Poussée de test (émule des propulseurs) : force monde par vaisseau, borne d'accélération déclarée, tient éveillé. */
	private static final Map<ShipEntity, Vector3d> THRUST = new WeakHashMap<>();
	/** « Mod de protection » de test : positions monde dont la casse est refusée à tous ({@code PlayerBlockBreakEvents.BEFORE}). */
	private static final Set<BlockPos> DENIED = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED.contains(pos));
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

			@Override
			public double maxLinearAcceleration(ShipEntity ship) {
				Vector3d thrust = THRUST.get(ship);
				return thrust == null || !(ship.getMass() > 0.0) ? 0.0 : thrust.length() / ship.getMass();
			}
		});
	}

	// --- Arènes ---------------------------------------------------------------------------------

	/**
	 * Arène : cube de {@code material} de côté {@code 2·half + 1} et de hauteur {@code depth}, dessus en {@code y = top}, centré
	 * en ({@code cx}, {@code cz}) ; posé sans mise à jour des voisins (le sable ne tombe pas avant l'explosion).
	 */
	record Arena(ServerLevel level, int cx, int cz, int top, int half, int depth, BlockState material) {
		void build() {
			fillCube(Blocks.AIR.defaultBlockState(), 4);
			for (BlockPos pos : BlockPos.betweenClosed(cx - half, top - depth + 1, cz - half, cx + half, top, cz + half)) {
				level.setBlock(pos, material, Block.UPDATE_CLIENTS);
			}
		}

		/** Vide l'arène et ses abords (air), retire objets et vaisseaux. */
		void clear() {
			for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box().inflate(8.0))) {
				item.discard();
			}
			for (ShipEntity ship : List.copyOf(ShipManager.get(level).intersecting(box().inflate(4.0, 24.0, 4.0)))) {
				ship.discard();
			}
			fillCube(Blocks.AIR.defaultBlockState(), 4);
		}

		private void fillCube(BlockState state, int margin) {
			for (BlockPos pos : BlockPos.betweenClosed(cx - half - margin, top - depth - margin, cz - half - margin, cx + half + margin, top + margin,
				cz + half + margin)) {
				if (!level.getBlockState(pos).isAir() || !state.isAir()) {
					level.setBlock(pos, state, Block.UPDATE_CLIENTS);
				}
			}
		}

		AABB box() {
			return new AABB(cx - half, top - depth + 1, cz - half, cx + half + 1, top + 1, cz + half + 1);
		}

		/** Point du dessus, au centre. */
		Vec3 surface() {
			return new Vec3(cx + 0.5, top + 1.0, cz + 0.5);
		}

		/** Cases de l'arène qui ne sont plus du matériau d'origine. */
		Crater measure() {
			int removed = 0;
			double radius = 0.0;
			int depthReached = 0;
			for (BlockPos pos : BlockPos.betweenClosed(cx - half, top - depth + 1, cz - half, cx + half, top, cz + half)) {
				if (level.getBlockState(pos) != material) {
					removed++;
					radius = Math.max(radius, Math.hypot(pos.getX() - cx, pos.getZ() - cz));
					depthReached = Math.max(depthReached, top - pos.getY() + 1);
				}
			}
			return new Crater(removed, radius, depthReached);
		}

		/** Chunks de l'arène forcés et prêts (blocs, entités, simulation). */
		boolean ready() {
			boolean ready = true;
			for (int dx = -1; dx <= 1; dx += 2) {
				for (int dz = -1; dz <= 1; dz += 2) {
					ready &= OrbitGameTests.netherReady(level, new Vec3(cx + dx * (half + 4), top, cz + dz * (half + 4)));
				}
			}
			return ready;
		}

		void release() {
			for (int x = (cx - half - 20) >> 4; x <= (cx + half + 20) >> 4; x++) {
				for (int z = (cz - half - 20) >> 4; z <= (cz + half + 20) >> 4; z++) {
					level.setChunkForced(x, z, false);
				}
			}
		}
	}

	/** Cratère mesuré : cases retirées, rayon horizontal et profondeur atteints (blocs). */
	record Crater(int removed, double radius, int depth) {
		@Override
		public String toString() {
			return String.format(Locale.ROOT, "%d blocs, rayon %.1f, profondeur %d", removed, radius, depth);
		}
	}

	/** Arène n° {@code slot} du test : rangées de 40 blocs autour de la position du test, dessus 30 blocs au-dessus. */
	static Arena arena(GameTestHelper helper, ServerLevel level, int slot, int half, int depth, Block material) {
		BlockPos base = helper.absolutePos(new BlockPos(4, 0, 4));
		int x = base.getX() + (slot % 4) * 40 - 60;
		int z = base.getZ() + (slot / 4) * 40 - 40;
		return new Arena(level, x, z, base.getY() + 30, half, depth, material.defaultBlockState());
	}

	/**
	 * Arène centrée sous {@code surface} (monde : milieu du dessus, {@code y = top}), loin de la grille des tests (couloir d'un test,
	 * revue du build de la 0.3.0 : une arène posée autour de la position du test peut tomber sur la zone d'un test voisin du lot).
	 */
	static Arena arenaAt(ServerLevel level, BlockPos surface, int half, int depth, Block material) {
		return new Arena(level, surface.getX(), surface.getZ(), surface.getY(), half, depth, material.defaultBlockState());
	}

	/** Responsable d'un cratère appelé directement : un vaisseau (non ajouté au monde) avec propriétaire. */
	private static Shooter owner(ServerLevel level) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, BlockPos.ZERO);
		ship.setOwner(UUID.randomUUID(), "crater-owner");
		return Shooter.ofShip(ship, null);
	}

	/** Cratère d'un choc d'énergie {@code energy} sur l'arène, centre à la profondeur réglée sous le milieu du dessus. */
	private static Crater blast(Arena arena, double energy, Shooter shooter) {
		arena.build();
		Vec3 center = arena.surface().subtract(0.0, ConstructionSettings.craterDepth, 0.0);
		CollisionCraters.explode(arena.level(), center, CollisionCraters.power(energy), shooter);
		Crater crater = arena.measure();
		for (ItemEntity item : arena.level().getEntitiesOfClass(ItemEntity.class, arena.box().inflate(16.0))) {
			item.discard();
		}
		return crater;
	}

	private static ShipBlockStorage box(int sx, int sy, int sz, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sx - 1, sy - 1, sz - 1)) {
			storage.setBlockState(pos.immutable(), block.defaultBlockState());
		}
		return storage;
	}

	/** Vaisseau {@code storage} (de côté {@code sx}) posé au-dessus du milieu de l'arène, son dessous à {@code gap} blocs. */
	private static ShipEntity above(Arena arena, ShipBlockStorage storage, int sx, double gap, boolean owned) {
		BlockPos origin = new BlockPos(arena.cx() - sx / 2, arena.top() + 1, arena.cz() - sx / 2);
		ShipEntity ship = ShipEntity.create(arena.level(), storage, origin);
		if (!arena.level().addFreshEntity(ship)) {
			throw new IllegalStateException("vaisseau refusé");
		}
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, gap, 0.0), new Quaterniond());
		if (owned) {
			ship.setOwner(UUID.randomUUID(), "crater-pilot");
		}
		return ship;
	}

	private static int shipBlocks(Arena arena) {
		int count = 0;
		for (ShipEntity ship : ShipManager.get(arena.level()).intersecting(arena.box().inflate(6.0, 24.0, 6.0))) {
			count += ship.getStorage().blockCount();
		}
		return count;
	}

	static boolean allReady(List<Arena> arenas) {
		boolean ready = true;
		for (Arena arena : arenas) {
			ready &= arena.ready();
		}
		return ready;
	}

	static void releaseAll(List<Arena> arenas) {
		for (Arena arena : arenas) {
			arena.clear();
			arena.release();
		}
	}

	// --- Résistance vanilla ramenée à celle de la pierre de l'End ----------------------------------------

	/**
	 * Obsidienne, obsidienne pleureuse et coffre de l'Ender ont la résistance aux explosions de la pierre de l'End
	 * ({@link VanillaBlastResistance}, demande du joueur du 2026-10-21) : partout, une TNT vanilla les casse (vanilla : 1 200 et
	 * 600, intacts).
	 */
	@GameTest(environment = MEASURE, maxTicks = 40)
	public void obsidianAndEnderChestBreakLikeEndStone(GameTestHelper helper) {
		float endStone = Blocks.END_STONE.getExplosionResistance();
		for (Block block : VanillaBlastResistance.SOFTENED) {
			helper.assertValueEqual(block.getExplosionResistance(), endStone, block.getName().getString() + " : résistance aux explosions");
		}
		BlockPos[] spots = {new BlockPos(3, 2, 4), new BlockPos(5, 2, 4), new BlockPos(4, 2, 3)};
		for (int i = 0; i < spots.length; i++) {
			helper.setBlock(spots[i], VanillaBlastResistance.SOFTENED.get(i));
		}
		Vec3 center = helper.absoluteVec(new Vec3(4.5, 2.5, 4.5));
		helper.getLevel().explode(null, center.x, center.y, center.z, 4.0F, Level.ExplosionInteraction.TNT);
		helper.runAfterDelay(2, () -> {
			for (int i = 0; i < spots.length; i++) {
				helper.assertBlockNotPresent(VanillaBlastResistance.SOFTENED.get(i), spots[i]);
			}
			helper.succeed();
		});
	}

	// --- Mesures (explosions appelées directement) --------------------------------------------------

	/**
	 * Tableau des cratères : énergies des paliers du petit et du grand vaisseau dans la pierre, la terre et le sable (journal
	 * {@code [Cratère]}) ; bedrock intacte à la puissance maximale, obsidienne creusée (résistance de la pierre de l'End) ;
	 * netherrack et pierre de l'End creusés ; blocs du mod épargnés au cœur d'un cratère ; objets lâchés regroupés et bornés.
	 */
	@GameTest(environment = MEASURE, skyAccess = true, maxTicks = 400)
	public void craterSizesByMaterial(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel nether = OrbitGameTests.nether(helper);
		ServerLevel end = OrbitGameTests.end(helper);
		Arena stone = arena(helper, level, 0, 10, 12, Blocks.STONE);
		Arena dirt = arena(helper, level, 1, 10, 12, Blocks.DIRT);
		Arena sand = arena(helper, level, 2, 10, 12, Blocks.SAND);
		Arena hard = arena(helper, level, 3, 6, 6, Blocks.OBSIDIAN);
		Arena netherrack = new Arena(nether, stone.cx(), stone.cz(), 100, 10, 12, Blocks.NETHERRACK.defaultBlockState());
		Arena endStone = new Arena(end, stone.cx(), stone.cz(), 100, 6, 6, Blocks.END_STONE.defaultBlockState());
		List<Arena> arenas = List.of(stone, dirt, sand, hard, netherrack, endStone);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				try {
					Shooter shooter = owner(level);
					for (Arena arena : List.of(stone, dirt, sand)) {
						String name = arena.material().getBlock().getName().getString();
						int previous = -1;
						for (int i = 0; i < 4; i++) {
							Crater small = blast(arena, SMALL[i], shooter);
							Crater large = blast(arena, LARGE[i], shooter);
							SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Cratère] %s à %d m/s : petit (P = %.1f) %s ; grand (P = %.1f) %s", name,
								SPEEDS[i], CollisionCraters.power(SMALL[i]), small, CollisionCraters.power(LARGE[i]), large));
							helper.assertTrue(large.removed() >= small.removed(), name + " : grand cratère plus petit que le petit à " + SPEEDS[i]);
							previous = Math.max(previous, large.removed());
						}
						helper.assertTrue(previous > 0, name + " : aucun cratère");
					}
					Crater stone100 = blast(stone, SMALL[3], shooter);
					helper.assertTrue(stone100.removed() >= 1, "petit vaisseau à 100 m/s dans la pierre : " + stone100);
					Crater dirt100 = blast(dirt, SMALL[3], shooter);
					helper.assertTrue(dirt100.removed() >= 20 && dirt100.removed() <= 250, "petit vaisseau à 100 m/s dans la terre (une TNT) : " + dirt100);
					Crater dirt20 = blast(dirt, SMALL[0], shooter);
					helper.assertTrue(dirt20.removed() <= 12, "petit vaisseau à 20 m/s dans la terre : presque rien : " + dirt20);
					// Puissance maximale : bedrock intacte ; l'obsidienne, ramenée à la résistance de la pierre de l'End
					// (VanillaBlastResistance, 2026-10-21), est creusée.
					Arena bedrock = new Arena(level, hard.cx(), hard.cz(), hard.top(), hard.half(), hard.depth(), Blocks.BEDROCK.defaultBlockState());
					Crater none = blast(bedrock, 1.0e12, shooter);
					helper.assertValueEqual(none.removed(), 0, "bedrock creusée");
					bedrock.clear();
					Crater obsidian = blast(hard, LARGE[3], shooter);
					SpaceCraft.LOGGER.info("[Cratère] grand vaisseau à 100 m/s : obsidienne {}", obsidian);
					helper.assertTrue(obsidian.removed() > 0, "obsidienne intacte : " + obsidian);
					hard.clear();
					// Autres dimensions (et les astéroïdes de l'espace : même code, aucune condition de dimension).
					Crater rack = blast(netherrack, LARGE[3], shooter);
					Crater endCrater = blast(endStone, LARGE[3], shooter);
					SpaceCraft.LOGGER.info("[Cratère] grand vaisseau à 100 m/s : netherrack (Nether) {} ; pierre de l'End {}", rack, endCrater);
					helper.assertTrue(rack.removed() > 0 && endCrater.removed() > 0, "cratères du Nether et de l'End : " + rack + " ; " + endCrater);
					// Blocs du mod épargnés : anneau d'armures légères à 2 blocs du centre, au cœur du cratère.
					dirt.build();
					List<BlockPos> armors = new ArrayList<>();
					for (int[] offset : new int[][] {{2, 0}, {-2, 0}, {0, 2}, {0, -2}}) {
						BlockPos pos = new BlockPos(dirt.cx() + offset[0], dirt.top() - 1, dirt.cz() + offset[1]);
						level.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
						armors.add(pos);
					}
					CollisionCraters.explode(level, dirt.surface().subtract(0.0, ConstructionSettings.craterDepth, 0.0), CollisionCraters.power(LARGE[3]), shooter);
					int spawned = CollisionCraters.lastItemsSpawned();
					int kept = CollisionCraters.lastItemsKept();
					Crater withArmor = dirt.measure();
					SpaceCraft.LOGGER.info("[Cratère] grand vaisseau à 100 m/s dans la terre : {} ; objets : {} entité(s) lâchée(s), {} gardée(s) (borne {}), "
						+ "{} ms", withArmor, spawned, kept, ConstructionSettings.craterMaxItems, String.format(Locale.ROOT, "%.2f",
						CollisionCraters.lastNanos() / 1.0e6));
					for (BlockPos pos : armors) {
						BlockState state = level.getBlockState(pos);
						helper.assertTrue(state.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.of(state) == BuildStage.COMPLETE,
							"bloc du mod abîmé par un cratère en " + pos.toShortString());
					}
					helper.assertTrue(withArmor.removed() > 100, "cratère du grand vaisseau dans la terre : " + withArmor);
					helper.assertTrue(kept <= ConstructionSettings.craterMaxItems, "objets non bornés : " + kept);
				} finally {
					releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	// --- Vrais crashs -------------------------------------------------------------------------------

	/** Crash d'un vaisseau sur une arène : arène, vaisseau, blocs du vaisseau au départ. */
	private record Shot(String label, Arena arena, ShipEntity ship, int blocks) {
	}

	private static Shot shot(String label, Arena arena, boolean large, double speed, boolean owned) {
		int side = large ? 6 : 3;
		ShipBlockStorage storage = large ? box(6, 8, 6, ModBlocks.LIGHT_ARMOR_BLOCK) : box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = above(arena, storage, side, 2.0, owned);
		ship.setVelocity(new Vector3d(0.0, -speed, 0.0));
		return new Shot(label, arena, ship, large ? 288 : 27);
	}

	/**
	 * Vrais crashs (gravité coupée), tous lancés ensemble sur leurs arènes : petit vaisseau à 10, 20, 40, 70 et 100 m/s dans la
	 * terre et à 100 m/s dans la pierre, grand vaisseau à 40 et 100 m/s dans la terre et à 100 m/s dans la pierre ; les dégâts
	 * des vaisseaux restent ceux du tableau des paliers (cratère calculé à part) ; choc au fond de l'eau, vaisseau sans
	 * propriétaire ni pilote (serveur multijoueur), responsable en mode aventure : terrain intact. Coût du plus gros cratère.
	 */
	@GameTest(environment = CRASH, skyAccess = true, maxTicks = 400)
	public void crashesDigCratersAndShipsKeepTheirDamage(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<Arena> arenas = new ArrayList<>();
		for (int slot = 0; slot < 13; slot++) {
			Block material = slot == 5 || slot == 8 || slot == 9 ? Blocks.STONE : Blocks.DIRT;
			arenas.add(arena(helper, level, slot, 9, 10, material));
		}
		ServerPlayer adventurer = ConstructionTests.player(helper, GameType.ADVENTURE, new BlockPos(1, 1, 1), "crater-adv-" + UUID.randomUUID()
			.toString().substring(0, 6));
		List<Shot> shots = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				CollisionCraters.resetMaxNanos();
				for (Arena arena : arenas) {
					arena.build();
				}
				// Eau : deux couches au-dessus de la pierre de l'arène 9.
				Arena water = arenas.get(9);
				for (BlockPos pos : BlockPos.betweenClosed(water.cx() - water.half(), water.top() + 1, water.cz() - water.half(), water.cx() + water.half(),
					water.top() + 2, water.cz() + water.half())) {
					level.setBlock(pos, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				shots.add(shot("petit 10 m/s terre", arenas.get(0), false, 10.0, true));
				shots.add(shot("petit 20 m/s terre", arenas.get(1), false, 20.0, true));
				shots.add(shot("petit 40 m/s terre", arenas.get(2), false, 40.0, true));
				shots.add(shot("petit 70 m/s terre", arenas.get(3), false, 70.0, true));
				shots.add(shot("petit 100 m/s terre", arenas.get(4), false, 100.0, true));
				shots.add(shot("petit 100 m/s pierre", arenas.get(5), false, 100.0, true));
				shots.add(shot("grand 40 m/s terre", arenas.get(6), true, 40.0, true));
				shots.add(shot("grand 100 m/s terre", arenas.get(7), true, 100.0, true));
				shots.add(shot("grand 100 m/s pierre", arenas.get(8), true, 100.0, true));
				shots.add(shot("petit 100 m/s au fond de l'eau", water, false, 100.0, true));
				shots.add(shot("petit 100 m/s sans responsable", arenas.get(10), false, 100.0, false));
				Shot adventure = shot("petit 100 m/s, responsable en aventure", arenas.get(11), false, 100.0, false);
				adventure.ship().setOwner(adventurer.getUUID(), adventurer.getScoreboardName());
				shots.add(adventure);
			})
			.thenExecuteAfter(40, () -> {
				try {
					Crater[] craters = new Crater[shots.size()];
					for (int i = 0; i < shots.size(); i++) {
						Shot s = shots.get(i);
						craters[i] = s.arena().measure();
						SpaceCraft.LOGGER.info("[Cratère] crash {} : cratère {} ; vaisseau {}/{} blocs détruits", s.label(), craters[i],
							s.blocks() - shipBlocks(s.arena()), s.blocks());
					}
					helper.assertValueEqual(craters[0].removed(), 0, "petit à 10 m/s (sous le seuil) : terre creusée");
					helper.assertTrue(craters[1].removed() <= 12, "petit à 20 m/s : presque rien : " + craters[1]);
					helper.assertTrue(craters[2].removed() >= 1 && craters[2].removed() <= 40, "petit à 40 m/s : petite entaille : " + craters[2]);
					helper.assertTrue(craters[4].removed() >= 20, "petit à 100 m/s dans la terre : " + craters[4]);
					helper.assertTrue(craters[5].removed() >= 1, "petit à 100 m/s dans la pierre : " + craters[5]);
					helper.assertTrue(craters[7].removed() > craters[4].removed(), "grand cratère plus petit que le petit à 100 m/s");
					helper.assertValueEqual(craters[9].removed(), 0, "fond de l'eau creusé");
					helper.assertValueEqual(craters[10].removed(), 0, "terrain creusé sans responsable (serveur multijoueur)");
					helper.assertValueEqual(craters[11].removed(), 0, "terrain creusé au nom d'un joueur en aventure");
					// Dégâts des vaisseaux : ceux du tableau des paliers (COLLISION_DAMAGE.md §5.1), cratère ou non.
					int small100 = shots.get(4).blocks() - shipBlocks(shots.get(4).arena());
					int large100 = shots.get(7).blocks() - shipBlocks(shots.get(7).arena());
					int small70 = shots.get(3).blocks() - shipBlocks(shots.get(3).arena());
					helper.assertTrue(small100 >= 24, "petit vaisseau à 100 m/s : " + small100 + " blocs détruits (tableau : 27)");
					helper.assertTrue(small70 >= 14, "petit vaisseau à 70 m/s : " + small70 + " (tableau : 18)");
					helper.assertTrue(large100 >= 150 && large100 <= 280, "grand vaisseau à 100 m/s : " + large100 + " (tableau : 214)");
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Cratère] coût : cratère le plus lent %.2f ms", CollisionCraters.maxNanos() / 1.0e6));
					helper.assertTrue(CollisionCraters.maxNanos() < 200_000_000L, "cratère en " + CollisionCraters.maxNanos() / 1.0e6 + " ms");
				} finally {
					ConstructionTests.remove(helper, adventurer);
					releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	/** Lot {@code crater_off} (règle de jeu désactivée) : un crash à 100 m/s ne creuse rien. */
	@GameTest(environment = OFF, skyAccess = true, maxTicks = 300)
	public void gameRuleOffKeepsTheTerrain(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Arena dirt = arena(helper, level, 0, 9, 10, Blocks.DIRT);
		long before = CollisionCraters.created();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(dirt.ready(), "chunks de l'arène pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				shot("petit 100 m/s, règle désactivée", dirt, false, 100.0, true);
			})
			.thenExecuteAfter(30, () -> {
				try {
					helper.assertValueEqual(dirt.measure().removed(), 0, "terre creusée malgré la règle désactivée");
					helper.assertValueEqual(CollisionCraters.created() - before, 0L, "cratère creusé malgré la règle désactivée");
				} finally {
					dirt.clear();
					dirt.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * D1 (audit du 2026-12-05), lot {@code crater_claims} : deux arènes de terre entièrement protégées (refus de casse à tous), un petit
	 * vaisseau possédé (propriétaire hors ligne : son faux joueur pour agent, refusé) s'écrase à 100 m/s sur chacune. Règle
	 * {@code spacecraft:claims_protect_terrain} fausse (défaut) : le cratère est creusé malgré la protection ; vraie : terrain intact.
	 */
	@GameTest(environment = CLAIMS, skyAccess = true, maxTicks = 300)
	public void claimedTerrainIsDugUnlessTheRuleProtectsIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Arena open = arena(helper, level, 0, 9, 10, Blocks.DIRT);
		Arena guarded = arena(helper, level, 1, 9, 10, Blocks.DIRT);
		List<Arena> arenas = List.of(open, guarded);
		List<BlockPos> denied = new ArrayList<>();
		for (Arena arena : arenas) {
			AABB box = arena.box();
			for (BlockPos pos : BlockPos.betweenClosed((int) box.minX, (int) box.minY, (int) box.minZ, (int) box.maxX - 1, (int) box.maxY - 1,
				(int) box.maxZ - 1)) {
				denied.add(pos.immutable());
			}
		}
		long before = CollisionCraters.created();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				DENIED.addAll(denied);
				open.build();
				guarded.build();
				shot("petit 100 m/s, zone protégée, règle fausse", open, false, 100.0, true);
			})
			.thenExecuteAfter(30, () -> {
				Crater crater = open.measure();
				SpaceCraft.LOGGER.info("[Cratère] zone protégée, spacecraft:claims_protect_terrain fausse : {}", crater);
				helper.assertTrue(crater.removed() >= 20, "D1 : terre protégée non creusée par le crash : " + crater);
				level.getGameRules().set(TerrainClaims.RULE, true, level.getServer());
				shot("petit 100 m/s, zone protégée, règle vraie", guarded, false, 100.0, true);
			})
			.thenExecuteAfter(30, () -> {
				try {
					Crater crater = guarded.measure();
					SpaceCraft.LOGGER.info("[Cratère] zone protégée, spacecraft:claims_protect_terrain vraie : {}", crater);
					helper.assertValueEqual(crater.removed(), 0, "terre protégée creusée malgré spacecraft:claims_protect_terrain");
					helper.assertTrue(CollisionCraters.created() - before >= 2, "cratères lancés : " + (CollisionCraters.created() - before));
				} finally {
					level.getGameRules().set(TerrainClaims.RULE, false, level.getServer());
					DENIED.removeAll(denied);
					releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	// --- Faux positifs (gravité active) ---------------------------------------------------------------

	/**
	 * Aucun cratère sans vrai choc (lot {@code crater_rest}, gravité active, vaisseaux avec propriétaire) : grand vaisseau posé
	 * 100 ticks sur de la terre ; vaisseau poussé à 200 m/s² contre la terre ; trains d'atterrissage posés à 4,4 m/s ; vaisseau
	 * né enfoncé d'un demi-bloc dans la terre et lancé vers elle à 10 m/s.
	 */
	@GameTest(environment = REST, skyAccess = true, maxTicks = 400)
	public void noCraterWithoutARealImpact(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<Arena> arenas = new ArrayList<>();
		for (int slot = 0; slot < 4; slot++) {
			arenas.add(arena(helper, level, slot, 7, 4, Blocks.DIRT));
		}
		long before = CollisionCraters.created();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				for (Arena arena : arenas) {
					arena.build();
				}
				above(arenas.get(0), box(6, 3, 6, ModBlocks.LIGHT_ARMOR_BLOCK), 6, 0.05, true);
				ShipEntity pushed = above(arenas.get(1), box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), 3, 0.0, true);
				THRUST.put(pushed, new Vector3d(0.0, -200.0 * pushed.getMass(), 0.0));
				ShipBlockStorage gears = box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
				for (int[] corner : new int[][] {{0, 0}, {2, 0}, {0, 2}, {2, 2}}) {
					gears.setBlockState(new BlockPos(corner[0], 0, corner[1]),
						ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
				}
				above(arenas.get(2), gears, 3, 1.0, true);
				ShipEntity sunk = above(arenas.get(3), box(3, 2, 3, ModBlocks.LIGHT_ARMOR_BLOCK), 3, -0.5, true);
				sunk.setVelocity(new Vector3d(0.0, -10.0, 0.0));
			})
			.thenExecuteAfter(100, () -> {
				try {
					String[] labels = {"vaisseau posé", "poussée contre le sol", "trains d'atterrissage", "chevauchement à la naissance"};
					for (int i = 0; i < arenas.size(); i++) {
						Crater crater = arenas.get(i).measure();
						SpaceCraft.LOGGER.info("[Cratère] {} : {}", labels[i], crater);
						helper.assertValueEqual(crater.removed(), 0, labels[i] + " : terre creusée");
					}
					helper.assertValueEqual(CollisionCraters.created() - before, 0L, "cratères sans vrai choc");
				} finally {
					THRUST.clear();
					releaseAll(arenas);
				}
			})
			.thenSucceed();
	}
}
