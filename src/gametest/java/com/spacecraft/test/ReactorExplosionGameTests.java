package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlasts;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Explosions des réservoirs d'hydrogène et des réacteurs (docs/REACTOR_EXPLOSION_DESIGN.md). Lots {@code reactor_*}, seuls : leurs
 * explosions (jusqu'à un rayon de 16, portée de 14) et leurs arènes de terre, posées au-dessus de la position du test
 * ({@link CollisionCraterGameTests.Arena}), dépassent la zone de test.
 * <ul>
 *   <li>{@code reactor_blasts} : règles {@code spacecraft:reactor_explosions}, {@code spacecraft:volatile_terrain_damage} et
 *       {@code spacecraft:thruster_damage} vraies, gravité des vaisseaux coupée.</li>
 *   <li>{@code reactor_blasts_off} : explosions des réacteurs fausse ; {@code reactor_terrain_off} : terrain faux ;
 *       {@code reactor_blasts_coop} : serveur coopératif ; {@code reactor_blasts_cap} : plafond de
 *       {@value SettingEnvironment#REACTOR_CAP} réacteurs par chaîne ; {@code reactor_blasts_slow} : tranches lentes et gel des
 *       scissions court ; {@code reactor_terrain_items} : plafond d'objets de terrain abaissé, butin sans décroissance ;
 *       {@code reactor_blasts_perf}, {@code _perf_chain}, {@code _perf_ship} : tests de coût, un par lot pour que leurs mesures ne
 *       se mêlent pas ; {@code reactor_terrain_claims} (D1, 2026-12-05) : règle {@code spacecraft:claims_protect_terrain} vraie ;
 *       {@code reactor_blasts_pvp_off} (audit 4.C1, 2026-12-05) : règle {@code pvp} fausse ; {@code reactor_blasts_no_ships} (audit
 *       4.B7) : réglage des armes {@code damage_ships} faux.</li>
 * </ul>
 * Les explosions partent en fin de tick et leurs dégâts en tranches ({@link BlastJobs}) : les bilans attendent que plus rien ne soit
 * en attente ({@link #settled}). Les réacteurs explosent chacun dans un couloir du test ({@link Lane}), loin de tout autre test.
 */
public class ReactorExplosionGameTests {
	static final String BLASTS = "spacecraft-test:reactor_blasts";
	static final String BLASTS_OFF = "spacecraft-test:reactor_blasts_off";
	static final String TERRAIN_OFF = "spacecraft-test:reactor_terrain_off";
	static final String COOP = "spacecraft-test:reactor_blasts_coop";
	static final String CAP = "spacecraft-test:reactor_blasts_cap";
	static final String SLOW = "spacecraft-test:reactor_blasts_slow";
	static final String ITEMS = "spacecraft-test:reactor_terrain_items";
	static final String PERF = "spacecraft-test:reactor_blasts_perf";
	static final String PERF_CHAIN = "spacecraft-test:reactor_blasts_perf_chain";
	static final String PERF_SHIP = "spacecraft-test:reactor_blasts_perf_ship";
	/** Audit 4.B7 (2026-12-05) : réglage des armes {@code damage_ships} faux. */
	static final String NO_SHIPS = "spacecraft-test:reactor_blasts_no_ships";
	/** Audit 4.C1 (2026-12-05) : règle de jeu {@code pvp} fausse. */
	static final String BLASTS_PVP_OFF = "spacecraft-test:reactor_blasts_pvp_off";
	/** D1 (audit du 2026-12-05) : règle {@code spacecraft:claims_protect_terrain} vraie, les protections gardent le terrain. */
	static final String TERRAIN_CLAIMS = "spacecraft-test:reactor_terrain_claims";
	/**
	 * Seuils de coût du document (critères d'acceptation, point 5), en millisecondes. Stricts (détonation, 95e centile, tick le plus
	 * long) : vérifiés seulement avec {@code -Dspacecraft.test.strictCosts=true} ({@link #STRICT_COSTS}). La suite ordinaire ne garde
	 * que les assertions fonctionnelles et le plafond large {@link #TICK_MAX_MS} sur le deuxième tick le plus long
	 * ({@link #secondMaxMs}) : un tick isolé peut porter une pause de la machine (ramasse-miettes, safepoint, système), comme les
	 * bornes larges des autres tests de coût du projet.
	 */
	static final double DETONATION_MAX_MS = 15.0;
	static final double TICK_P95_MS = 25.0;
	static final double TICK_MAX_MS = 50.0;
	/**
	 * Lancement à part des tests de coût, seuls et seuils stricts (docs/REACTOR_EXPLOSION_DESIGN.md, lot 6) :
	 * {@code ./gradlew.bat runGameTest "-PgameTests=spacecraft-test:reactor_explosion_game_tests_large_full*"
	 * -PgameTestJvmArgs=-Dspacecraft.test.strictCosts=true --console=plain}, puis {@code _chain_of*} et {@code _ship_of_hundred*}.
	 */
	static final boolean STRICT_COSTS = Boolean.getBoolean("spacecraft.test.strictCosts");
	/** Clé de l'avertissement de la meuleuse sur un réacteur armé. */
	static final String ARMED_GRIND = "message.spacecraft.reactor.armed_grind";

	/** « Mod de protection » de test : positions monde dont la casse est refusée ({@code PlayerBlockBreakEvents.BEFORE}). */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();
	/**
	 * « Mod de protection » de test, comme une revendication de terrain : position monde → seul joueur (UUID) qui peut y casser ;
	 * tout autre, faux joueur par défaut de Fabric compris, est refusé.
	 */
	private static final Map<BlockPos, UUID> CLAIMS = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			UUID claim = CLAIMS.get(pos);
			return !DENIED_BREAK.contains(pos) && (claim == null || claim.equals(player.getUUID()));
		});
	}

	/**
	 * Échec du test depuis un outil sans {@link GameTestHelper} : le harnais rapporte une {@link GameTestAssertException}, alors qu'une
	 * {@code AssertionError} lancée dans une séquence fait tomber le serveur de test.
	 */
	static GameTestAssertException failure(String message) {
		return new GameTestAssertException(Component.literal(message), 0);
	}

	/**
	 * Couloir n° {@code index} d'un test : loin au sud de sa position (couloirs à {@value #SPACING} blocs les uns des autres : les
	 * explosions d'un couloir, rayons vanilla compris, n'atteignent jamais un autre couloir, même celui d'un test voisin du lot), à
	 * 40 blocs au-dessus du sol (aucun rayon vanilla n'y arrive, même à r = 16) ; chunks forcés jusqu'à la fin du test.
	 * {@code origin} : position relative au test.
	 */
	record Lane(GameTestHelper helper, BlockPos origin) {
		static final int SPACING = 160;
		/** Demi-côté de la zone forcée autour de l'origine (plus les chunks voisins de chaque coin). */
		static final int HALF = 24;

		static Lane of(GameTestHelper helper, int index) {
			return new Lane(helper, new BlockPos(0, 40, 200 + SPACING * index));
		}

		/** Position relative au test, décalée de l'origine du couloir. */
		BlockPos at(int x, int y, int z) {
			return origin.offset(x, y, z);
		}

		boolean ready() {
			Vec3 center = Vec3.atCenterOf(helper.absolutePos(origin));
			boolean ready = true;
			for (int dx = -1; dx <= 1; dx += 2) {
				for (int dz = -1; dz <= 1; dz += 2) {
					ready &= OrbitGameTests.netherReady(helper.getLevel(), center.add(dx * HALF, 0.0, dz * HALF));
				}
			}
			return ready;
		}

		/** Retire objets et vaisseaux du couloir, puis lève le forçage de ses chunks. */
		void release() {
			ServerLevel level = helper.getLevel();
			BlockPos center = helper.absolutePos(origin);
			AABB box = new AABB(center).inflate(HALF + 16);
			for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
				item.discard();
			}
			for (ShipEntity ship : List.copyOf(ShipManager.get(level).intersecting(box))) {
				ship.discard();
			}
			int range = HALF + 32;
			for (int x = (center.getX() - range) >> 4; x <= (center.getX() + range) >> 4; x++) {
				for (int z = (center.getZ() - range) >> 4; z <= (center.getZ() + range) >> 4; z++) {
					level.setChunkForced(x, z, false);
				}
			}
		}
	}

	static ItemStack uranium(int count) {
		return new ItemStack(ModItems.refined(OreType.URANIUM), count);
	}

	/** Lingots d'uranium au sol à moins de {@code range} de {@code center}. */
	static int uraniumNear(ServerLevel level, Vec3 center, double range) {
		return itemsNear(level, center, range, ModItems.refined(OreType.URANIUM));
	}

	/**
	 * Dalle de pierre sous un bloc de case principale {@code main} (relative), à {@code margin} blocs autour : les objets qu'il lâche
	 * y restent, quel que soit le temps que met la file des explosions, partagée par les tests du lot, à se vider. Renvoie la dalle
	 * (positions monde), à retirer au démontage ({@link #clear}).
	 */
	static List<BlockPos> stoneFloor(GameTestHelper helper, BlockPos main, int margin) {
		List<BlockPos> floor = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(main.offset(-margin, -1, -margin), main.offset(margin + 1, -1, margin + 1))) {
			BlockPos world = helper.absolutePos(pos.immutable());
			helper.getLevel().setBlock(world, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
			floor.add(world);
		}
		return floor;
	}

	/** Remet de l'air aux positions monde {@code blocks}. */
	static void clear(ServerLevel level, List<BlockPos> blocks) {
		blocks.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS));
	}

	/** Objets {@code item} au sol à moins de {@code range} de {@code center} (dans la boîte). */
	static int itemsNear(ServerLevel level, Vec3 center, double range, Item item) {
		int count = 0;
		for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, new AABB(center, center).inflate(range))) {
			if (entity.getItem().is(item)) {
				count += entity.getItem().getCount();
			}
		}
		return count;
	}

	/** Explosion de réacteur récente à moins de {@code tolerance} du centre attendu : une seule, de rayon {@code radius} (±0,01). */
	static void assertReactorBlastNear(GameTestHelper helper, Vec3 center, double tolerance, double radius, String what) {
		CrashBlasts.Blast blast = CrashBlasts.recentNear(center, tolerance);
		helper.assertTrue(blast != null, what + " : pas d'explosion à moins de " + tolerance + " de " + center + " (la plus proche à 32 blocs : "
			+ CrashBlasts.recentNear(center, 32.0) + ")");
		helper.assertTrue(blast.kind() == CrashBlasts.Kind.REACTOR, what + " : genre " + blast.kind());
		helper.assertTrue(Math.abs(blast.radius() - radius) < 0.01, what + " : rayon " + blast.radius() + " au lieu de " + radius);
		helper.assertValueEqual(CrashBlasts.recentCountNear(center, tolerance + 1.0), 1, what + " : explosions");
	}

	/** Centile {@code q} (0 à 1) de durées en nanosecondes, en millisecondes (0 sans mesure). */
	static double percentileMs(long[] nanos, double q) {
		if (nanos.length == 0) {
			return 0.0;
		}
		long[] sorted = nanos.clone();
		Arrays.sort(sorted);
		int index = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(q * sorted.length) - 1));
		return sorted[index] / 1.0e6;
	}

	/** Plus longue durée, en millisecondes (0 sans mesure). */
	static double maxMs(long[] nanos) {
		long max = 0L;
		for (long value : nanos) {
			max = Math.max(max, value);
		}
		return max / 1.0e6;
	}

	/** Deuxième plus longue durée, en millisecondes (la plus longue s'il n'y a qu'une mesure, 0 sans mesure). */
	static double secondMaxMs(long[] nanos) {
		if (nanos.length < 2) {
			return maxMs(nanos);
		}
		long[] sorted = nanos.clone();
		Arrays.sort(sorted);
		return sorted[sorted.length - 2] / 1.0e6;
	}

	/**
	 * Plafond des ticks de travail : le plus long au plus {@value #TICK_MAX_MS} ms en lancement strict, le deuxième plus long dans la
	 * suite ordinaire (une pause isolée de la machine n'y fait pas échouer le test).
	 */
	static void assertTickCap(GameTestHelper helper, long[] ticks) {
		if (STRICT_COSTS) {
			helper.assertTrue(maxMs(ticks) <= TICK_MAX_MS, "tick le plus long : " + maxMs(ticks) + " ms");
		} else {
			helper.assertTrue(secondMaxMs(ticks) <= TICK_MAX_MS, "deuxième tick le plus long : " + secondMaxMs(ticks) + " ms (le plus long : "
				+ maxMs(ticks) + " ms)");
		}
	}

	/**
	 * Tireur d'une mesure de coût ({@link #owner}), son agent des protections créé tout de suite : sinon le faux joueur naîtrait à la
	 * première tranche qui consulte les protections, dans le tick mesuré.
	 */
	static Shooter costShooter(ServerLevel level, String name) {
		Shooter shooter = owner(level, name);
		shooter.agent(level);
		return shooter;
	}

	/** Libellé des détonations de chauffe ({@link #warmUp}), pour le journal. */
	static final String WARM_UP = "16 × r = 8, 4 × r = 16";

	/**
	 * Chauffe de la JVM avant une mesure (critère 5 : mesures à chaud), sur l'arène {@code arena} (demi-côté 9 au moins, à 60 blocs
	 * au moins de ce qui est mesuré) : 16 petits réacteurs d'un lingot (r = 8) posés en 4 × 4 sur la terre, écartés de 2 blocs, tous
	 * détruits par une arme dans le même tick, et 4 gros réacteurs pleins (r = 16) au-dessus, abîmés à 5 % comme ceux de la chaîne,
	 * que les tranches des petits détruisent (chaîne). Explosions vanilla, captures, cibles, tranches de terrain et de grille passent
	 * assez de fois par le compilateur à la volée pour que la mesure qui suit ne paie plus la compilation. Les gros réacteurs sont
	 * nécessaires : leurs rayons vanilla, plus longs, traversent plus de chunks (une explosion vanilla r = 16 répétée au même endroit
	 * après la seule chauffe r = 8 a pris 25,8, puis 6,5, puis 2,0 ms) ; intacts au début, ils mettent aussi des blocs
	 * constructibles sur le chemin des rayons, comme dans la chaîne (sans eux, ses premières détonations prenaient 17 à 22 ms).
	 */
	static void warmUp(ServerLevel level, CollisionCraterGameTests.Arena arena) {
		List<BlockPos> mains = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			for (int k = 0; k < 4; k++) {
				BlockPos min = new BlockPos(arena.cx() - 6 + 4 * i, arena.top() + 1, arena.cz() - 6 + 4 * k);
				BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, min, ShapeOrientation.NORTH_UP);
				worldReactor(level, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 1);
				mains.add(main);
			}
		}
		float worn = 0.05F * ThrusterDamageGameTests.maxIntegrity(ModBlocks.LARGE_REACTOR);
		for (int i = 0; i < 2; i++) {
			for (int k = 0; k < 2; k++) {
				BlockPos min = new BlockPos(arena.cx() - 6 + 9 * i, arena.top() + 4, arena.cz() - 6 + 9 * k);
				BlockPos main = Footprints.mainAt(ModBlocks.LARGE_REACTOR, min, ShapeOrientation.NORTH_UP);
				worldReactor(level, ModBlocks.LARGE_REACTOR, main, ShapeOrientation.NORTH_UP, 576);
				wear(StaticGridManager.get(level).contextAt(main), main, worn);
			}
		}
		Shooter shooter = owner(level, "warm-up");
		for (BlockPos main : mains) {
			shoot(level, StaticGridManager.get(level).contextAt(main), main, shooter);
		}
	}

	/** Journal des durées de travail des explosions depuis la dernière remise à zéro ({@link BlastJobs#resetMeasures}). */
	static void logCosts(String what, long[] ticks) {
		SpaceCraft.LOGGER.info("[ReactorBlastCost] {} : {} tick(s) de travail, p50 {} ms, p95 {} ms, max {} ms, détonation la plus longue {} ms", what,
			ticks.length, String.format(Locale.ROOT, "%.2f", percentileMs(ticks, 0.5)),
			String.format(Locale.ROOT, "%.2f", percentileMs(ticks, 0.95)), String.format(Locale.ROOT, "%.2f", maxMs(ticks)),
			String.format(Locale.ROOT, "%.2f", BlastJobs.maxDetonationNanos() / 1.0e6));
	}

	/** Intégrités des armures lourdes de {@code pieces} (vaisseau et fragments). */
	static List<Float> heavyArmorIntegrities(List<ShipEntity> pieces) {
		List<Float> integrities = new ArrayList<>();
		for (ShipEntity piece : pieces) {
			GridContext context = piece.gridContext();
			BoundingBox bounds = piece.getStorage().bounds();
			if (piece.isRemoved() || context == null || bounds == null) {
				continue;
			}
			for (BlockPos pos : BlockPos.betweenClosed(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
				if (piece.getStorage().getBlockState(pos).is(ModBlocks.HEAVY_ARMOR_BLOCK)) {
					ConstructionState state = ConstructionService.read(context, pos);
					integrities.add(state == null ? -1.0F : state.integrity());
				}
			}
		}
		return integrities;
	}

	/** Uranium du réacteur remplacé par {@code ingots} lingots (piles pleines d'abord), sans lingot entamé ; allumé. */
	static void load(ReactorBlockEntity reactor, int ingots) {
		reactor.clearContent();
		reactor.setFuelMWh(0.0);
		for (int slot = 0; slot < reactor.getContainerSize() && ingots > 0; slot++) {
			int count = Math.min(CrashBlasts.INGOTS_PER_SLOT, ingots);
			reactor.setItem(slot, uranium(count));
			ingots -= count;
		}
		reactor.setEnabled(true);
	}

	/** Réacteur de station posé (relatif), chargé de {@code ingots} lingots et allumé. */
	static ReactorBlockEntity stationReactor(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, int ingots) {
		Footprints.place(helper, block, main, orientation);
		ReactorBlockEntity reactor = helper.getBlockEntity(main, ReactorBlockEntity.class);
		load(reactor, ingots);
		return reactor;
	}

	/**
	 * Réacteur de station posé en coordonnées monde (case principale {@code main} ; ses autres cases suivent, comme une pose par
	 * l'objet), chargé de {@code ingots} lingots et allumé. Pour les positions calculées dans le monde (arènes) : vanilla
	 * {@code GameTestHelper#relativePos} n'est pas l'inverse de {@code absolutePos} (demi-tour sans rotation).
	 */
	static ReactorBlockEntity worldReactor(ServerLevel level, Block block, BlockPos main, ShapeOrientation orientation, int ingots) {
		level.setBlock(main, Footprints.mainState(block, orientation, BuildStage.COMPLETE), Block.UPDATE_ALL);
		for (BlockPos cell : Footprints.cells(block, main, orientation)) {
			if (!level.getBlockState(cell).is(block)) {
				throw failure(block + " incomplet en " + cell.toShortString() + " : " + level.getBlockState(cell));
			}
		}
		if (!(level.getBlockEntity(main) instanceof ReactorBlockEntity reactor)) {
			throw failure("réacteur attendu en " + main.toShortString());
		}
		load(reactor, ingots);
		return reactor;
	}

	/**
	 * Centre de la boîte des cases du bloc de case principale {@code main}, dans le repère de {@code main} (grille, monde) : milieu
	 * entre la plus petite et la plus grande case, calculé sans {@link CrashBlasts#footprintCenter}.
	 */
	static Vec3 localBoxCenter(Block block, BlockPos main, ShapeOrientation orientation) {
		BlockPos min = null;
		BlockPos max = null;
		for (BlockPos cell : Footprints.cells(block, main, orientation)) {
			min = min == null ? cell : BlockPos.min(min, cell);
			max = max == null ? cell : BlockPos.max(max, cell);
		}
		return new Vec3((min.getX() + max.getX() + 1) / 2.0, (min.getY() + max.getY() + 1) / 2.0, (min.getZ() + max.getZ() + 1) / 2.0);
	}

	/** {@link #localBoxCenter} d'un bloc du monde de case principale {@code main} relative au test, en coordonnées monde. */
	static Vec3 boxCenter(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation) {
		return localBoxCenter(block, helper.absolutePos(main), orientation);
	}

	/** Toutes les cases du bloc (relatives) sont de l'air. */
	static boolean gone(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation) {
		for (BlockPos cell : Footprints.cells(block, main, orientation)) {
			if (!helper.getBlockState(cell).isAir()) {
				return false;
			}
		}
		return true;
	}

	/** Une arme détruit le bloc constructible {@code pos} (case quelconque) de la grille {@code context} : intégrité + 1 point. */
	static void shoot(ServerLevel level, GridContext context, BlockPos pos, Shooter shooter) {
		ConstructionState state = ConstructionService.read(context, pos);
		if (state == null) {
			throw failure("bloc constructible attendu en " + pos.toShortString());
		}
		WeaponBlasts.damage(level, context, pos, state.integrity() + 1.0F, ConstructionSettings.explosionSalvageRatio, shooter, null);
	}

	/** Bloc de station (relatif) détruit par une arme. */
	static void shootStation(GameTestHelper helper, BlockPos relative, Shooter shooter) {
		BlockPos world = helper.absolutePos(relative);
		shoot(helper.getLevel(), StaticGridManager.get(helper.getLevel()).contextAt(world), world, shooter);
	}

	/** Intégrité de {@code pos} ramenée à {@code left} points (sans arme : aucune explosion armée). */
	static void wear(GridContext context, BlockPos pos, float left) {
		ConstructionState state = ConstructionService.read(context, pos);
		if (state == null || state.integrity() <= left) {
			throw failure("bloc constructible plus intègre que " + left + " attendu en " + pos.toShortString() + " : " + state);
		}
		ConstructionService.damage(context, pos, state.integrity() - left, RandomSource.create(3L));
	}

	/** Explosion récente au centre attendu : une seule, de rayon {@code radius} (±0,01), du genre réacteur. */
	static void assertSingleReactorBlast(GameTestHelper helper, Vec3 center, double radius, String what) {
		CrashBlasts.Blast blast = CrashBlasts.recentNear(center, 0.05);
		helper.assertTrue(blast != null, what + " : pas d'explosion en " + center);
		helper.assertTrue(blast.kind() == CrashBlasts.Kind.REACTOR, what + " : genre " + blast.kind());
		helper.assertTrue(Math.abs(blast.radius() - radius) < 0.01, what + " : rayon " + blast.radius() + " au lieu de " + radius);
		helper.assertValueEqual(CrashBlasts.recentCountNear(center, 1.0), 1, what + " : explosions");
	}

	/** Vaisseau d'une armure lourde, du propriétaire {@code owner}, posé en {@code relative}. */
	static ShipEntity heavyBlockShip(GameTestHelper helper, BlockPos relative, UUID owner, String name) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, relative);
		ship.setOwner(owner, name);
		return ship;
	}

	/**
	 * Meule à la main (meuleuse, joueur {@code player}) le bloc de station de case principale {@code main} (relative) par sa case
	 * {@code target} (relative), face sud, jusqu'à son retrait ; au plus {@code maxTicks} ticks de meuleuse, tous dans ce tick.
	 */
	static void grindAway(GameTestHelper helper, ServerPlayer player, BlockPos target, BlockPos main, int maxTicks) {
		BlockPos world = helper.absolutePos(target);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
		for (int tick = 0; tick < maxTicks && !helper.getBlockState(main).isAir(); tick++) {
			// Cible rafraîchie à chaque tick avec un point d'impact qui bouge (main du joueur), même bloc, même face.
			Vec3 hit = Vec3.atCenterOf(world).add(0.1 * (tick % 3) - 0.1, 0.05 * (tick % 5) - 0.1, 0.5);
			ToolTargets.set(player, new ToolTarget.World(world, Direction.SOUTH, hit));
			HandToolGameTests.useTick(player, tick);
		}
		helper.assertTrue(helper.getBlockState(main).isAir(), helper.getBlockState(main) + " pas démonté en " + maxTicks + " ticks de meuleuse");
	}

	/** Case la plus au sud d'un bloc de plusieurs cases (relative) : celle que vise le meuleur, face sud. */
	static BlockPos southCell(Block block, BlockPos main, ShapeOrientation orientation) {
		return Footprints.cells(block, main, orientation).stream().max(Comparator.comparingInt(BlockPos::getZ)).orElseThrow();
	}

	/** Vaisseau d'une armure légère, sans propriétaire, posé en {@code relative}. */
	static ShipEntity lightBlockShip(GameTestHelper helper, BlockPos relative) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		return TopologyTests.spawn(helper, storage, relative);
	}

	/** Blocs du vaisseau dont le centre est à moins de {@code range} de {@code center} (monde). */
	static int armorWithin(ShipEntity ship, Vec3 center, double range) {
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (ship.isRemoved() || bounds == null) {
			return 0;
		}
		int count = 0;
		for (BlockPos pos : BlockPos.betweenClosed(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
			if (!storage.getBlockState(pos).isAir() && ship.getTransform().toWorld(Vec3.atCenterOf(pos)).distanceTo(center) < range) {
				count++;
			}
		}
		return count;
	}

	static float shipIntegrity(ShipEntity ship) {
		GridContext context = ship.gridContext();
		ConstructionState state = ship.isRemoved() || context == null ? null : ConstructionService.read(context, BlockPos.ZERO);
		return state == null ? -1.0F : state.integrity();
	}

	/**
	 * Responsable avec propriétaire (le serveur de test exige un responsable tenu de répondre de ses actes) : un vaisseau, non ajouté au
	 * monde, d'un propriétaire inventé.
	 */
	static Shooter owner(ServerLevel level, String name) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, BlockPos.ZERO);
		ship.setOwner(UUID.randomUUID(), name);
		return Shooter.ofShip(ship, null);
	}

	/**
	 * Plus aucune explosion en attente ni en cours dans le niveau : ni dans la file des armes ({@link WeaponBlasts}, partie en fin de
	 * tick), ni dans celle des explosions différées ({@link BlastJobs}).
	 */
	static boolean settled(ServerLevel level) {
		return WeaponBlasts.pending(level) == 0 && BlastJobs.idle(level);
	}

	/** Entités objets vanilla (terrain : terre, minerais…) dans {@code box}. */
	static int vanillaItemEntities(ServerLevel level, AABB box) {
		int count = 0;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
			if (BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).getNamespace().equals("minecraft")) {
				count++;
			}
		}
		return count;
	}

	/**
	 * Gel des scissions (lot 2) : réservoir d'hydrogène plein au centre d'une plaque 11 × 3 × 11 d'armure légère (362 blocs autour du
	 * réservoir, tous à portée : 724 unités de travail, plus d'un tick de tranches), en l'air ; l'explosion n'en laisse que les quatre colonnes des coins.
	 * Au tick de la détonation, la tâche n'est pas finie et le vaisseau est gelé ; un vaisseau voisin hors de portée (à 11,3 blocs du
	 * centre, dans la boîte de l'explosion) ne l'est pas. Dès ses premiers retraits (au tick de la détonation, ou plus tard si les
	 * tranches d'autres tests du lot passent avant dans le budget du niveau), le vaisseau ne se scinde pas, tranches en cours ; la
	 * tâche finie, les coins se détachent. Armure légère : 200 points, détruite à moins de 6,6 blocs du centre (portée 9) ; coins à
	 * 7,07 au moins. Dans son couloir (revue du build de la 0.3.0 : au-dessus de la zone du test, l'arène de
	 * {@link #hydrogenTankDigsTerrain}, posée autour d'un test voisin du lot, en avait détruit les coins).
	 */
	@GameTest(environment = BLASTS, skyAccess = true, maxTicks = 400)
	public void blastHoldsShipSplitsUntilItsSlicesEnd(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 38);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(10, 2, 10), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos tankPos = new BlockPos(5, 1, 5);
		storage.setBlockState(tankPos, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		ShipEntity[] ships = new ShipEntity[2];
		Vec3[] center = new Vec3[1];
		TestCleanups.always(helper, lane::release);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				// En l'air, réservoir à l'origine du couloir : l'explosion (portée 9, rayons vanilla jusqu'à 10,4) ne touche que de l'air hors
				// des deux vaisseaux.
				ships[0] = TopologyTests.spawn(helper, storage, lane.at(-5, 0, -5));
				ships[1] = lightBlockShip(helper, lane.at(8, 1, 8));
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity ship = ships[0];
				GasTankBlockEntity tank = TopologyTests.hosted(helper, ship, tankPos, GasTankBlockEntity.class);
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				GridContext context = ship.gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				ConstructionState state = ConstructionService.read(context, tankPos);
				helper.assertTrue(state != null, "réservoir constructible");
				center[0] = ship.getTransform().toWorld(Vec3.atCenterOf(tankPos));
				WeaponBlasts.damage(level, context, tankPos, state.integrity() + 1.0F, ConstructionSettings.explosionSalvageRatio,
					owner(level, "split-hold"), null);
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentCenterNear(center[0], 0.05) != null, "réservoir pas encore détoné"))
			.thenExecute(() -> {
				helper.assertTrue(!BlastJobs.idle(level), "tranches pas encore finies au tick de la détonation");
				helper.assertTrue(ShipTopologyHooks.splitHeld(ships[0]), "scissions du vaisseau visé gelées");
				helper.assertTrue(!ShipTopologyHooks.splitHeld(ships[1]), "voisin hors de portée, non visé : pas gelé");
			})
			.thenWaitUntil(() -> helper.assertTrue(ShipSplitter.hasPending(ships[0]), "retraits pas encore notés"))
			.thenExecute(() -> {
				helper.assertTrue(!BlastJobs.idle(level), "retraits notés, tranches en cours");
				helper.assertTrue(ShipTopologyHooks.splitHeld(ships[0]), "scissions toujours gelées");
				helper.assertTrue(TopologyTests.children(helper, ships[0]).isEmpty(), "pas de scission au milieu des tranches");
			})
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenWaitUntil(() -> helper.assertTrue(TopologyTests.children(helper, ships[0]).size() >= 3, "coins détachés : "
				+ TopologyTests.children(helper, ships[0]).size()))
			.thenExecute(() -> {
				helper.assertValueEqual(TopologyTests.children(helper, ships[0]).size(), 3, "quatre colonnes de coin : trois morceaux détachés");
				helper.assertTrue(!ShipTopologyHooks.splitHeld(ships[0]), "gel levé");
			})
			.thenSucceed();
	}

	/**
	 * Gel des scissions plafonné (lot {@code reactor_blasts_slow} : une cible de grille par tick, gel de
	 * {@value SettingEnvironment#SLOW_SPLIT_HOLD} ticks) : barre de 17 cases d'armure légère, réservoir d'hydrogène plein au milieu, en
	 * l'air ; l'explosion (rayon 6) vise ses 16 armures, de la plus proche à la plus loin, une par tick. Au tick de la détonation, la
	 * barre est gelée ; le gel est levé {@value SettingEnvironment#SLOW_SPLIT_HOLD} ticks plus tard, tranches en cours : la barre se
	 * scinde avant leur fin, et les tranches qui visent les cases parties sur le fragment sont sautées. Gelée jusqu'au bout, elle ne
	 * garderait que ses quatre armures des bouts (à 7 et 8 blocs du centre, moins de 200 points) ; le fragment garde ici des armures à
	 * moins de 6,6 blocs du centre.
	 */
	@GameTest(environment = SLOW, skyAccess = true, maxTicks = 160)
	public void blastSplitHoldEndsAfterMaxTicks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(16, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos tankPos = new BlockPos(8, 0, 0);
		storage.setBlockState(tankPos, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 24, 1));
		Vec3[] center = new Vec3[1];
		long[] detonatedAt = {-1L};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				GasTankBlockEntity tank = TopologyTests.hosted(helper, ship, tankPos, GasTankBlockEntity.class);
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				GridContext context = ship.gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				center[0] = ship.getTransform().toWorld(Vec3.atCenterOf(tankPos));
				shoot(level, context, tankPos, owner(level, "split-hold-cap"));
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentCenterNear(center[0], 0.05) != null, "réservoir pas encore détoné"))
			.thenExecute(() -> {
				detonatedAt[0] = level.getGameTime();
				helper.assertTrue(ShipTopologyHooks.splitHeld(ship), "barre visée gelée au tick de la détonation");
				helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "pas encore scindée");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ShipTopologyHooks.splitHeld(ship), "gel pas encore levé"))
			.thenExecute(() -> {
				long held = level.getGameTime() - detonatedAt[0];
				helper.assertTrue(held <= SettingEnvironment.SLOW_SPLIT_HOLD, "gel levé " + held + " ticks après la détonation");
				helper.assertTrue(!BlastJobs.idle(level), "gel levé tranches en cours");
			})
			.thenWaitUntil(() -> helper.assertTrue(!TopologyTests.children(helper, ship).isEmpty(), "barre pas encore scindée"))
			.thenExecute(() -> helper.assertTrue(!BlastJobs.idle(level), "barre scindée avant la fin des tranches"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				List<ShipEntity> pieces = new ArrayList<>(TopologyTests.children(helper, ship));
				try {
					pieces.add(ship);
					int cells = 0;
					int near = 0;
					for (ShipEntity piece : pieces) {
						cells += piece.getStorage().blockCount();
						near += armorWithin(piece, center[0], 6.5);
					}
					SpaceCraft.LOGGER.info("[ReactorBlast] gel levé à {} ticks : {} morceau(x), {} armure(s) restante(s), dont {} à moins de 6,5 blocs",
						SettingEnvironment.SLOW_SPLIT_HOLD, pieces.size(), cells, near);
					helper.assertTrue(cells > 4, "les tranches des cases parties sur le fragment sont sautées : " + cells + " armures restent");
					helper.assertTrue(near > 0, "le fragment garde des armures à portée de destruction");
				} finally {
					pieces.forEach(ShipEntity::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Réservoir d'hydrogène plein de station posé en {@code tank} (monde) puis détruit par une arme (responsable {@code owner}) : il
	 * explose en fin de tick, rayon 6.
	 */
	static void shootFullStationTank(GameTestHelper helper, BlockPos tank, String owner) {
		ServerLevel level = helper.getLevel();
		level.setBlock(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState(), Block.UPDATE_ALL);
		GasTankBlockEntity gas = (GasTankBlockEntity) level.getBlockEntity(tank);
		helper.assertTrue(gas != null, "réservoir posé");
		gas.setGasAmount(GasType.HYDROGEN, gas.capacity());
		helper.assertValueEqual(CrashBlasts.blastRadius(gas), 6.0F, "réservoir plein : rayon 6");
		shoot(level, StaticGridManager.get(level).contextAt(tank), tank, owner(level, owner));
		helper.assertTrue(level.getBlockState(tank).isAir(), "réservoir détruit");
	}

	/**
	 * Lot 3 (terrain) : un réservoir d'hydrogène plein de station, posé sur une arène de terre et détruit par une arme, explose (rayon
	 * 6) et creuse un cratère. Un grand réacteur vide enfoui contre le réservoir (case la plus proche à 2,24 blocs du centre), dans le
	 * cratère vanilla, reste en place, abîmé : bloc du mod constructible, de résistance vanilla 6 (les rayons vanilla l'atteignent et
	 * le captureraient comme du terrain) et d'intégrité supérieure aux points qu'il reçoit (650 pour 563) : seule la passe de grille le
	 * touche, la passe de terrain ne retire aucun bloc du mod. Réacteur au palier squelette avant comme après l'explosion : la passe de
	 * grille ne change pas ses états de bloc, si bien que seul le filtre des blocs du mod à la capture le protège (sans lui, ses cases
	 * capturées, relues inchangées, partiraient). Au plus {@code blastTerrainMaxItems} entités d'objets de terrain. Arène dans son
	 * couloir (revue du build de la 0.3.0) : posée autour de la position du test, elle tombait sur la zone d'un test voisin du lot
	 * ({@link #blastHoldsShipSplitsUntilItsSlicesEnd} : vaisseau détruit, et son explosion en plus dans le cratère mesuré).
	 */
	@GameTest(environment = BLASTS, skyAccess = true, maxTicks = 400)
	public void hydrogenTankDigsTerrain(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena dirt = CollisionCraterGameTests.arenaAt(level, helper.absolutePos(Lane.of(helper, 37).origin()), 9, 10,
			Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(dirt);
		BlockPos tank = new BlockPos(dirt.cx(), dirt.top() + 1, dirt.cz());
		Block reactorBlock = ModBlocks.LARGE_REACTOR;
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		// Boîte 3 × 3 × 3 de x = cx + 2 à cx + 4, sous le dessus de l'arène (dessus compris), centrée en z.
		BlockPos main = Footprints.mainAt(reactorBlock, new BlockPos(dirt.cx() + 2, dirt.top() - 2, dirt.cz() - 1), turn);
		List<BlockPos> cells = Footprints.cells(reactorBlock, main, turn);
		long terrainBefore = BlastJobs.terrainBlocks();
		Vec3 center = Vec3.atCenterOf(tank);
		float worn = 650.0F;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas), "chunks de l'arène pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				for (BlockPos cell : cells) {
					level.setBlock(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
				level.setBlock(main, Footprints.mainState(reactorBlock, turn, BuildStage.COMPLETE), Block.UPDATE_ALL);
				for (BlockPos cell : cells) {
					helper.assertTrue(level.getBlockState(cell).is(reactorBlock), "réacteur incomplet en " + cell.toShortString());
				}
				GridContext context = StaticGridManager.get(level).contextAt(main);
				wear(context, main, worn);
				helper.assertTrue(BuildStage.of(level.getBlockState(main)) == BuildStage.FRAME, "réacteur au palier squelette : "
					+ level.getBlockState(main));
				helper.assertTrue(Constructible.is(level.getBlockState(main)), "bloc du mod enfoui constructible");
				float resistance = reactorBlock.getExplosionResistance();
				helper.assertTrue(resistance <= 6.0F, "bloc du mod enfoui de faible résistance vanilla : " + resistance);
				double nearest = cells.stream().mapToDouble(cell -> center.distanceTo(Vec3.atCenterOf(cell))).min().orElseThrow();
				float points = ExplosionDamage.points(nearest, 6.0);
				helper.assertTrue(worn > points, "réacteur plus intègre que les points reçus : " + worn + " pour " + points);
				shootFullStationTank(helper, tank, "tank-owner");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					CollisionCraterGameTests.Crater crater = dirt.measure();
					long dug = BlastJobs.terrainBlocks() - terrainBefore;
					int items = vanillaItemEntities(level, dirt.box().inflate(8.0));
					SpaceCraft.LOGGER.info("[ReactorBlast] réservoir plein sur la terre : cratère {}, {} bloc(s) de terrain retiré(s), {} entité(s) d'objets"
						+ " de terrain", crater, dug, items);
					helper.assertTrue(CrashBlasts.recentCenterNear(center, 0.05) != null, "le réservoir explose en son centre");
					helper.assertTrue(crater.removed() >= 50, "le réservoir creuse le terrain : " + crater);
					// Les cases du réacteur enfoui comptent parmi les cases qui ne sont plus de la terre, sans avoir été retirées.
					helper.assertTrue(dug + cells.size() >= crater.removed(), "blocs de terrain comptés : " + dug);
					for (BlockPos cell : cells) {
						helper.assertTrue(level.getBlockState(cell).is(reactorBlock), "le réacteur enfoui reste en place (la passe de terrain ne retire"
							+ " aucun bloc du mod) : " + level.getBlockState(cell) + " en " + cell.toShortString());
					}
					ConstructionState after = ConstructionService.read(StaticGridManager.get(level).contextAt(main), main);
					helper.assertTrue(after != null && after.integrity() < worn, "le réacteur enfoui est abîmé par la passe de grille : " + after);
					helper.assertTrue(BuildStage.of(level.getBlockState(main)) == BuildStage.FRAME, "toujours au palier squelette");
					helper.assertTrue(items <= ConstructionSettings.blastTerrainMaxItems, "objets de terrain bornés : " + items);
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	/**
	 * Lot 3, plafond des objets de terrain (lot {@code reactor_terrain_items} : au plus {@value SettingEnvironment#TERRAIN_ITEMS}
	 * entités, {@code block_explosion_drop_decay} fausse : chaque bloc de terre lâche son objet, de quoi faire plus de deux piles) :
	 * le même réservoir sur la terre ne pose que deux piles de terre ; une boîte de Shulker pleine enfouie dans le cratère, objet
	 * unique, est posée hors plafond avec tout son contenu.
	 */
	@GameTest(environment = ITEMS, skyAccess = true, maxTicks = 300)
	public void terrainItemCapSparesUniqueItems(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena dirt = CollisionCraterGameTests.arena(helper, level, 0, 9, 10, Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(dirt);
		BlockPos tank = new BlockPos(dirt.cx(), dirt.top() + 1, dirt.cz());
		BlockPos shulker = new BlockPos(dirt.cx() + 2, dirt.top(), dirt.cz());
		Vec3 center = Vec3.atCenterOf(tank);
		int slots = 27;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas), "chunks de l'arène pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				level.setBlock(shulker, Blocks.SHULKER_BOX.defaultBlockState(), Block.UPDATE_ALL);
				helper.assertTrue(level.getBlockEntity(shulker) instanceof ShulkerBoxBlockEntity, "boîte de Shulker posée");
				ShulkerBoxBlockEntity box = (ShulkerBoxBlockEntity) level.getBlockEntity(shulker);
				helper.assertValueEqual(box.getContainerSize(), slots, "emplacements de la boîte");
				for (int slot = 0; slot < slots; slot++) {
					box.setItem(slot, new ItemStack(Items.DIAMOND, 64));
				}
				shootFullStationTank(helper, tank, "items-owner");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					AABB area = dirt.box().inflate(8.0);
					List<ItemEntity> boxes = level.getEntitiesOfClass(ItemEntity.class, area, item -> item.getItem().is(Items.SHULKER_BOX));
					int dirtPiles = level.getEntitiesOfClass(ItemEntity.class, area, item -> item.getItem().is(Items.DIRT)).size();
					SpaceCraft.LOGGER.info("[ReactorBlast] plafond de {} objets de terrain : {} pile(s) de terre, {} boîte(s) de Shulker",
						SettingEnvironment.TERRAIN_ITEMS, dirtPiles, boxes.size());
					helper.assertTrue(CrashBlasts.recentCenterNear(center, 0.05) != null, "le réservoir explose en son centre");
					helper.assertTrue(level.getBlockState(shulker).isAir(), "la boîte de Shulker est dans le cratère : " + level.getBlockState(shulker));
					helper.assertValueEqual(BlastJobs.lastTerrainItems(), SettingEnvironment.TERRAIN_ITEMS, "piles ordinaires posées");
					helper.assertValueEqual(dirtPiles, SettingEnvironment.TERRAIN_ITEMS, "piles de terre au sol");
					helper.assertValueEqual(boxes.size(), 1, "boîte de Shulker au sol, hors plafond");
					ItemContainerContents contents = boxes.get(0).getItem().get(DataComponents.CONTAINER);
					int diamonds = contents == null ? 0
						: contents.nonEmptyItemCopyStream().filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum();
					helper.assertValueEqual(diamonds, slots * 64, "contenu de la boîte de Shulker");
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	// --- Lot 4 : réacteur volatil --------------------------------------------------------------------------------------------

	/**
	 * Rayon selon la charge (D2, tables du document) et armement (D1) : petit réacteur à 1, 10, 64 et 192 lingots (8 ; 9,44 ; 10,76 ;
	 * 12), lingot entamé seul (8), éteint (0), hors service sous son seuil critique (armé : 9,44) ; grand réacteur à 1 et 576 lingots
	 * (13 et 16). Sans explosion : le rayon se lit avant la destruction.
	 */
	@GameTest(environment = BLASTS)
	public void radiusFollowsUranium(GameTestHelper helper) {
		BlockPos smallPos = new BlockPos(1, 1, 1);
		BlockPos largePos = new BlockPos(5, 1, 1);
		ReactorBlockEntity small = stationReactor(helper, ModBlocks.SMALL_REACTOR, smallPos, ShapeOrientation.NORTH_UP, 1);
		ReactorBlockEntity large = stationReactor(helper, ModBlocks.LARGE_REACTOR, largePos, ShapeOrientation.NORTH_UP, 1);
		double[][] smallTable = {{1, 8.0}, {10, 9.44}, {64, 10.76}, {192, 12.0}};
		for (double[] row : smallTable) {
			load(small, (int) row[0]);
			float radius = CrashBlasts.blastRadius(small);
			helper.assertTrue(Math.abs(radius - row[1]) < 0.01, "petit, " + (int) row[0] + " lingots : rayon " + radius);
		}
		double[][] largeTable = {{1, 13.0}, {576, 16.0}};
		for (double[] row : largeTable) {
			load(large, (int) row[0]);
			float radius = CrashBlasts.blastRadius(large);
			helper.assertTrue(Math.abs(radius - row[1]) < 0.01, "grand, " + (int) row[0] + " lingots : rayon " + radius);
		}
		helper.assertValueEqual(large.ingots(), 576, "grand plein : lingots");
		load(small, 0);
		small.setFuelMWh(0.25);
		helper.assertTrue(Math.abs(CrashBlasts.blastRadius(small) - 8.0F) < 0.01, "lingot entamé seul : rayon 8");
		load(small, 0);
		helper.assertValueEqual(CrashBlasts.blastRadius(small), 0.0F, "allumé sans uranium : pas armé");
		load(small, 10);
		small.setEnabled(false);
		helper.assertValueEqual(CrashBlasts.blastRadius(small), 0.0F, "éteint : pas armé");
		small.setEnabled(true);
		BlockPos world = helper.absolutePos(smallPos);
		wear(StaticGridManager.get(helper.getLevel()).contextAt(world), world, 300.0F);
		small = helper.getBlockEntity(smallPos, ReactorBlockEntity.class);
		helper.assertTrue(!small.isFunctional(), "sous le seuil critique : hors service");
		helper.assertTrue(Math.abs(CrashBlasts.blastRadius(small) - 9.44F) < 0.01, "hors service mais allumé et chargé : armé (D1)");
		helper.assertValueEqual(CrashBlasts.kindOf(small), CrashBlasts.Kind.REACTOR, "genre");
		helper.succeed();
	}

	/**
	 * Petit réacteur de station allumé, 10 lingots, détruit par une arme : une explosion et une seule, au centre de ses 8 cases, de
	 * rayon 9,44 ; tout le réacteur part ; aucun lingot au sol (uranium consommé).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void armedReactorShotExplodesOnce(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 0);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				shootStation(helper, main, owner(level, "reactor-shooter"));
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), "réacteur détruit");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur de 10 lingots");
					helper.assertValueEqual(uraniumNear(level, center, 24.0), 0, "lingots au sol");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Réacteur éteint chargé de 10 lingots et réacteur allumé sans uranium, détruits par une arme : aucune explosion ; l'uranium du
	 * premier tombe, comme celui de tout réacteur cassé (sur une dalle : il ne doit pas tomber hors de portée du décompte pendant que
	 * la file des explosions du lot se vide).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void stoppedOrEmptyReactorNeverExplodes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 1);
		BlockPos stopped = lane.at(-6, 0, 0);
		BlockPos empty = lane.at(6, 0, 0);
		Vec3 stoppedCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, stopped, ShapeOrientation.NORTH_UP);
		Vec3 emptyCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, empty, ShapeOrientation.NORTH_UP);
		List<BlockPos> floor = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				floor.addAll(stoneFloor(helper, stopped, 3));
				stationReactor(helper, ModBlocks.SMALL_REACTOR, stopped, ShapeOrientation.NORTH_UP, 10).setEnabled(false);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, empty, ShapeOrientation.NORTH_UP, 0);
				Shooter shooter = owner(level, "stopped-shooter");
				shootStation(helper, stopped, shooter);
				shootStation(helper, empty, shooter);
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, stopped, ShapeOrientation.NORTH_UP), "réacteur éteint détruit");
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, empty, ShapeOrientation.NORTH_UP), "réacteur vide détruit");
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.recentNear(stoppedCenter, 2.0) == null, "un réacteur éteint n'explose pas");
					helper.assertTrue(CrashBlasts.recentNear(emptyCenter, 2.0) == null, "un réacteur sans uranium n'explose pas");
					helper.assertValueEqual(uraniumNear(level, stoppedCenter, 8.0), 10, "uranium du réacteur éteint lâché");
				} finally {
					clear(level, floor);
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Centre d'empreinte : un grand réacteur tourné ({@code east_down}, 32 lingots) et un petit tourné ({@code south_west}, 10
	 * lingots), chacun détruit par une arme qui vise un coin (case secondaire) : une explosion chacun, au centre de la boîte de ses
	 * cases (±1e-6), de rayon 14,13 et 9,44.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void footprintCenterFromSecondaryCell(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane largeLane = Lane.of(helper, 2);
		Lane smallLane = Lane.of(helper, 3);
		ShapeOrientation largeTurn = ShapeOrientation.EAST_DOWN;
		ShapeOrientation smallTurn = ShapeOrientation.SOUTH_WEST;
		BlockPos large = largeLane.at(0, 0, 0);
		BlockPos small = smallLane.at(0, 0, 0);
		Vec3 largeCenter = boxCenter(helper, ModBlocks.LARGE_REACTOR, large, largeTurn);
		Vec3 smallCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, small, smallTurn);
		BlockPos largeCorner = Footprints.cell(ModBlocks.LARGE_REACTOR, large, largeTurn, 0, 0, 0);
		BlockPos smallCorner = Footprints.cell(ModBlocks.SMALL_REACTOR, small, smallTurn, 1, 1, 1);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(largeLane.ready() && smallLane.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.LARGE_REACTOR, large, largeTurn, 32);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, small, smallTurn, 10);
				helper.assertTrue(!largeCorner.equals(large) && !smallCorner.equals(small), "coins visés : cases secondaires");
				Shooter shooter = owner(level, "footprint-shooter");
				shootStation(helper, largeCorner, shooter);
				shootStation(helper, smallCorner, shooter);
				helper.assertTrue(gone(helper, ModBlocks.LARGE_REACTOR, large, largeTurn), "grand réacteur détruit");
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, small, smallTurn), "petit réacteur détruit");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, largeCenter, 14.13, "grand réacteur tourné");
					assertSingleReactorBlast(helper, smallCenter, 9.44, "petit réacteur tourné");
					helper.assertTrue(CrashBlasts.recentNear(largeCenter, 1.0).center().distanceTo(largeCenter) < 1.0e-6, "grand : centre exact");
					helper.assertTrue(CrashBlasts.recentNear(smallCenter, 1.0).center().distanceTo(smallCenter) < 1.0e-6, "petit : centre exact");
				} finally {
					largeLane.release();
					smallLane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Chaîne entre réacteurs, dans le monde puis à bord : réacteur de 10 lingots détruit par une arme, voisin d'un lingot à 6 blocs
	 * (abîmé sous son seuil critique : hors service, toujours armé) ; deux explosions, chacune au centre de son réacteur (rayons 9,44
	 * et 8). À bord, les deux réacteurs sont reliés par une poutre d'armure : le niveau des block entities hébergées sert à la règle.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void reactorChainsToReactor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane worldLane = Lane.of(helper, 4);
		Lane shipLane = Lane.of(helper, 5);
		BlockPos first = worldLane.at(0, 0, 0);
		BlockPos second = worldLane.at(6, 0, 0);
		Vec3 firstCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, first, ShapeOrientation.NORTH_UP);
		Vec3 secondCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, second, ShapeOrientation.NORTH_UP);
		BlockPos localFirst = Footprints.mainAt(ModBlocks.SMALL_REACTOR, BlockPos.ZERO, ShapeOrientation.NORTH_UP);
		BlockPos localSecond = Footprints.mainAt(ModBlocks.SMALL_REACTOR, new BlockPos(6, 0, 0), ShapeOrientation.NORTH_UP);
		ShipEntity[] ship = new ShipEntity[1];
		Vec3[] shipCenters = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(worldLane.ready() && shipLane.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, first, ShapeOrientation.NORTH_UP, 10);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, second, ShapeOrientation.NORTH_UP, 1);
				BlockPos secondWorld = helper.absolutePos(second);
				wear(StaticGridManager.get(level).contextAt(secondWorld), secondWorld, 300.0F);
				ShipBlockStorage storage = new ShipBlockStorage();
				Footprints.put(storage, ModBlocks.SMALL_REACTOR, localFirst, ShapeOrientation.NORTH_UP);
				Footprints.put(storage, ModBlocks.SMALL_REACTOR, localSecond, ShapeOrientation.NORTH_UP);
				TopologyTests.box(storage, new BlockPos(2, 0, 0), new BlockPos(5, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				ship[0] = TopologyTests.spawn(helper, storage, shipLane.at(0, 0, 0));
				shootStation(helper, first, owner(level, "chain-shooter"));
			})
			.thenExecuteAfter(2, () -> {
				ReactorBlockEntity a = TopologyTests.hosted(helper, ship[0], localFirst, ReactorBlockEntity.class);
				ReactorBlockEntity b = TopologyTests.hosted(helper, ship[0], localSecond, ReactorBlockEntity.class);
				helper.assertTrue(a.getLevel() == level && b.getLevel() == level, "block entities hébergées : niveau du vaisseau");
				load(a, 10);
				load(b, 1);
				GridContext context = ship[0].gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				wear(context, localSecond, 300.0F);
				helper.assertTrue(Math.abs(CrashBlasts.blastRadius(b) - 8.0F) < 0.01, "à bord, hors service : armé");
				shipCenters[0] = ship[0].getTransform().toWorld(localBoxCenter(ModBlocks.SMALL_REACTOR, localFirst, ShapeOrientation.NORTH_UP));
				shipCenters[1] = ship[0].getTransform().toWorld(localBoxCenter(ModBlocks.SMALL_REACTOR, localSecond, ShapeOrientation.NORTH_UP));
				shoot(level, context, localFirst, owner(level, "chain-ship-shooter"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, firstCenter, 9.44, "station, premier réacteur");
					assertSingleReactorBlast(helper, secondCenter, 8.0, "station, réacteur voisin");
					helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, second, ShapeOrientation.NORTH_UP), "station : voisin détruit");
					assertSingleReactorBlast(helper, shipCenters[0], 9.44, "à bord, premier réacteur");
					assertSingleReactorBlast(helper, shipCenters[1], 8.0, "à bord, réacteur voisin");
					helper.assertValueEqual(uraniumNear(level, firstCenter, 24.0) + uraniumNear(level, shipCenters[0], 24.0), 0, "lingots au sol");
				} finally {
					worldLane.release();
					shipLane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * D3 : l'explosion d'un réacteur abîme les vaisseaux du responsable et de ses alliés, que les règles des armes épargneraient
	 * (construction du tireur ; même propriétaire sans tir ami). Réacteur de station détruit par une arme dont le tireur est un
	 * vaisseau de son propriétaire ; ce vaisseau et un autre du même propriétaire, à 7 et 8 blocs, perdent de l'intégrité.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void ownAlliedShipIsDamaged(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 6);
		BlockPos main = lane.at(0, 0, 0);
		UUID owner = UUID.randomUUID();
		ShipEntity[] ships = new ShipEntity[2];
		float[] before = new float[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				ships[0] = heavyBlockShip(helper, lane.at(9, 0, 0), owner, "allied");
				ships[1] = heavyBlockShip(helper, lane.at(-7, 0, 0), owner, "allied");
			})
			.thenExecuteAfter(2, () -> {
				Shooter shooter = Shooter.ofShip(ships[0], null);
				helper.assertTrue(shooter.excludes(ships[0]), "le premier vaisseau est la construction du tireur");
				helper.assertTrue(!WeaponRules.mayDamageShip(level, shooter, ships[0]) && !WeaponRules.mayDamageShip(level, shooter, ships[1]),
					"règles des armes : les deux vaisseaux seraient épargnés");
				before[0] = shipIntegrity(ships[0]);
				before[1] = shipIntegrity(ships[1]);
				shootStation(helper, main, shooter);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), 9.44, "réacteur");
					helper.assertTrue(shipIntegrity(ships[0]) > 0.0F && shipIntegrity(ships[0]) < before[0] - 1.0F, "vaisseau du tireur abîmé : "
						+ shipIntegrity(ships[0]) + " / " + before[0]);
					helper.assertTrue(shipIntegrity(ships[1]) > 0.0F && shipIntegrity(ships[1]) < before[1] - 1.0F, "vaisseau allié abîmé : "
						+ shipIntegrity(ships[1]) + " / " + before[1]);
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Plafond de réacteurs par chaîne (D8), abaissé à {@value SettingEnvironment#REACTOR_CAP} : réacteur de 10 lingots détruit par une
	 * arme, entre deux voisins d'un lingot à 6 blocs (abîmés) ; deux explosions (le premier et un voisin), l'autre voisin ne fait qu'un
	 * pschitt : détruit, son uranium consommé (aucun lingot au sol).
	 */
	@GameTest(environment = CAP, maxTicks = 400)
	public void reactorChainCapFizzles(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 0);
		BlockPos[] reactors = {lane.at(0, 0, 0), lane.at(6, 0, 0), lane.at(-6, 0, 0)};
		long fizzledBefore = BlastJobs.fizzled();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				helper.assertValueEqual(ConstructionSettings.maxReactorBlastsPerChain, SettingEnvironment.REACTOR_CAP, "plafond du lot");
				for (int i = 0; i < reactors.length; i++) {
					stationReactor(helper, ModBlocks.SMALL_REACTOR, reactors[i], ShapeOrientation.NORTH_UP, i == 0 ? 10 : 1);
					if (i > 0) {
						BlockPos world = helper.absolutePos(reactors[i]);
						wear(StaticGridManager.get(level).contextAt(world), world, 300.0F);
					}
				}
				shootStation(helper, reactors[0], owner(level, "cap-shooter"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					int blasts = 0;
					for (BlockPos reactor : reactors) {
						Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
						blasts += CrashBlasts.recentCountNear(center, 1.0);
						helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP), "réacteur détruit en "
							+ reactor.toShortString());
					}
					helper.assertValueEqual(blasts, SettingEnvironment.REACTOR_CAP, "explosions de la chaîne");
					helper.assertValueEqual(BlastJobs.fizzled() - fizzledBefore, 1L, "pschitt");
					helper.assertValueEqual(uraniumNear(level, Vec3.atCenterOf(helper.absolutePos(reactors[0])), 24.0), 0, "lingots au sol");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	// --- Lot 5 : nouveaux déclencheurs (réacteurs seulement) --------------------------------------------------------------------

	/**
	 * Meulage à la main d'un réacteur de station allumé, 10 lingots : un avertissement au meuleur, une fois par meulage continu
	 * ({@code message.spacecraft.reactor.armed_grind}, barre d'action), composants rendus au meuleur, aucun lingot (ni rendu ni au
	 * sol), une explosion au centre de ses cases, de rayon 9,44. Le meuleur est retiré avant la détonation (fin du tick).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void handGrindingArmedReactorExplodes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 7);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				BlockPos face = southCell(ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
				PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, face.south(2), "armed-grinder");
				ServerPlayer player = probe.player;
				try {
					grindAway(helper, player, face, main, 2000);
					helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), "réacteur démonté");
					helper.assertValueEqual(probe.overlayMessages(ARMED_GRIND).size(), 1, "avertissements au meuleur");
					helper.assertTrue(ConstructionTests.count(player, ModItems.REACTOR_COMPONENT) > 0, "composants rendus au meuleur");
					helper.assertValueEqual(ConstructionTests.count(player, ModItems.refined(OreType.URANIUM)), 0, "uranium rendu au meuleur");
					helper.assertTrue(CrashBlasts.recentNear(center, 1.0) == null, "détonation en fin de tick, pas pendant le meulage");
				} finally {
					probe.remove(helper);
				}
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur meulé");
					helper.assertValueEqual(uraniumNear(level, center, 24.0), 0, "lingots au sol");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Meulage à la main d'un réacteur éteint, 10 lingots : ni avertissement, ni explosion, l'uranium rendu une fois au meuleur, rien
	 * au sol.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void grindingStoppedReactorIsSafe(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 8);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10).setEnabled(false);
				BlockPos face = southCell(ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
				PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, face.south(2), "stopped-grinder");
				ServerPlayer player = probe.player;
				try {
					grindAway(helper, player, face, main, 2000);
					helper.assertValueEqual(probe.overlayMessages(ARMED_GRIND).size(), 0, "avertissements au meuleur");
					helper.assertValueEqual(ConstructionTests.count(player, ModItems.refined(OreType.URANIUM)), 10, "uranium rendu au meuleur");
				} finally {
					probe.remove(helper);
				}
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.recentNear(center, 2.0) == null, "un réacteur éteint meulé n'explose pas");
					helper.assertValueEqual(uraniumNear(level, center, 8.0), 0, "uranium au sol");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * D5 : trois réacteurs allumés de 10 lingots retirés sans explosion : meulés en créatif, démontés par la commande {@code grind}
	 * (source créative) et remplacés par de l'air ({@code /setblock}).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void creativeGrindAndSetblockDoNotExplode(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 9);
		BlockPos creative = lane.at(-8, 0, 0);
		BlockPos command = lane.at(0, 0, 0);
		BlockPos setblock = lane.at(8, 0, 0);
		BlockPos[] reactors = {creative, command, setblock};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos reactor : reactors) {
					ReactorBlockEntity entity = stationReactor(helper, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP, 10);
					helper.assertTrue(CrashBlasts.blastRadius(entity) > 0.0F, "réacteur armé en " + reactor.toShortString());
				}
				BlockPos face = southCell(ModBlocks.SMALL_REACTOR, creative, ShapeOrientation.NORTH_UP);
				ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, face.south(2));
				try {
					grindAway(helper, player, face, creative, 400);
				} finally {
					ConstructionTests.remove(helper, player);
				}
				BlockPos commandWorld = helper.absolutePos(command);
				GridContext context = StaticGridManager.get(level).contextAt(commandWorld);
				for (int i = 0; i < 64 && !level.getBlockState(commandWorld).isAir(); i++) {
					ConstructionService.grind(context, commandWorld, ComponentSource.CREATIVE, 1.0e6F, ItemSink.dropOrGive(context, commandWorld, null));
				}
				helper.assertTrue(level.getBlockState(commandWorld).isAir(), "réacteur démonté par la source créative");
				level.setBlock(helper.absolutePos(setblock), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				helper.assertTrue(helper.getBlockState(setblock).isAir(), "réacteur remplacé par de l'air");
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					for (BlockPos reactor : reactors) {
						Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
						helper.assertTrue(CrashBlasts.recentNear(center, 2.0) == null, "explosion en " + reactor.toShortString());
					}
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * TNT vanilla contre un réacteur allumé de 10 lingots (abîmé à 100 points), au centre de sa case principale : à bord d'un vaisseau
	 * (crochet C5) comme dans le monde (station, {@code onExplosionHit}), il explose à son tour, au centre de ses cases.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void tntDetonatesShipAndWorldReactors(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane shipLane = Lane.of(helper, 10);
		Lane worldLane = Lane.of(helper, 11);
		BlockPos world = worldLane.at(0, 0, 0);
		Vec3 worldCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, world, ShapeOrientation.NORTH_UP);
		BlockPos local = Footprints.mainAt(ModBlocks.SMALL_REACTOR, BlockPos.ZERO, ShapeOrientation.NORTH_UP);
		ShipEntity[] ship = new ShipEntity[1];
		Vec3[] shipCenter = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(shipLane.ready() && worldLane.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				Footprints.put(storage, ModBlocks.SMALL_REACTOR, local, ShapeOrientation.NORTH_UP);
				ship[0] = TopologyTests.spawn(helper, storage, shipLane.at(0, 0, 0));
				ship[0].setOwner(UUID.randomUUID(), "tnt-ship");
				stationReactor(helper, ModBlocks.SMALL_REACTOR, world, ShapeOrientation.NORTH_UP, 10);
				BlockPos worldMain = helper.absolutePos(world);
				wear(StaticGridManager.get(level).contextAt(worldMain), worldMain, 100.0F);
				Vec3 at = Vec3.atCenterOf(worldMain);
				level.explode(null, at.x, at.y, at.z, 4.0F, Level.ExplosionInteraction.TNT);
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, world, ShapeOrientation.NORTH_UP), "réacteur de station détruit par la TNT");
			})
			.thenExecuteAfter(2, () -> {
				ReactorBlockEntity reactor = TopologyTests.hosted(helper, ship[0], local, ReactorBlockEntity.class);
				load(reactor, 10);
				GridContext context = ship[0].gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				wear(context, local, 100.0F);
				shipCenter[0] = ship[0].getTransform().toWorld(localBoxCenter(ModBlocks.SMALL_REACTOR, local, ShapeOrientation.NORTH_UP));
				Vec3 at = ship[0].getTransform().toWorld(Vec3.atCenterOf(local));
				level.explode(null, at.x, at.y, at.z, 4.0F, Level.ExplosionInteraction.TNT);
				helper.assertTrue(ship[0].isRemoved() || !(ship[0].getBlockState(local).getBlock() == ModBlocks.SMALL_REACTOR),
					"réacteur de vaisseau détruit par la TNT");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, worldCenter, 9.44, "réacteur de station sous la TNT");
					assertSingleReactorBlast(helper, shipCenter[0], 9.44, "réacteur de vaisseau sous la TNT");
				} finally {
					shipLane.release();
					worldLane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau d'armure lourde lancé à 40 m/s contre un réacteur de station allumé (10 lingots, abîmé à 30 points) : le choc le
	 * détruit ({@code applyWorldShare}), il explose au centre de ses cases.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void shipCrashIntoStationReactor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 12);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				BlockPos world = helper.absolutePos(main);
				wear(StaticGridManager.get(level).contextAt(world), world, 30.0F);
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 1, 1), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				ShipEntity ram = TopologyTests.spawn(helper, storage, lane.at(-8, 0, 0));
				ram.setOwner(UUID.randomUUID(), "rammer");
				ram.setVelocity(new Vector3d(40.0, 0.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentNear(center, 0.05) != null, "réacteur heurté pas encore détoné"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur heurté");
					helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), "réacteur détruit");
					helper.assertValueEqual(uraniumNear(level, center, 24.0), 0, "lingots au sol");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Protections du monde ({@code PlayerBlockBreakEvents.BEFORE}) : réacteur de 10 lingots posé sur une dalle de terre, détruit par
	 * une arme. Une armure de station refusée à 4 blocs reste intacte, une autre à 4 blocs de l'autre côté est détruite ; D1 (audit du
	 * 2026-12-05) : la colonne de terre refusée sous le réacteur est creusée comme la terre autour (les protections ne gardent plus le
	 * terrain des explosions des volatils).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void claimsSpareStationsButNotTerrain(GameTestHelper helper) {
		claimsSpareStations(helper, 13, false);
	}

	/**
	 * D1 (audit du 2026-12-05), règle {@code spacecraft:claims_protect_terrain} vraie : comme {@link #claimsSpareStationsButNotTerrain},
	 * mais la colonne de terre refusée sous le réacteur reste en place.
	 */
	@GameTest(environment = TERRAIN_CLAIMS, maxTicks = 400)
	public void terrainClaimsRuleSparesDeniedTerrain(GameTestHelper helper) {
		claimsSpareStations(helper, 23, true);
	}

	private static void claimsSpareStations(GameTestHelper helper, int laneIndex, boolean terrainClaims) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, laneIndex);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		BlockPos denied = lane.at(4, 0, 0);
		BlockPos open = lane.at(-4, 0, 0);
		List<BlockPos> column = new java.util.ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(lane.at(0, -6, 0), lane.at(1, -1, 1))) {
			column.add(helper.absolutePos(pos.immutable()));
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-7, -6, -7), lane.at(7, -1, 7))) {
					level.setBlock(helper.absolutePos(pos.immutable()), Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				helper.setBlock(denied, ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(open, ModBlocks.LIGHT_ARMOR_BLOCK);
				DENIED_BREAK.add(helper.absolutePos(denied));
				DENIED_BREAK.addAll(column);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				shootStation(helper, main, owner(level, "claims-shooter"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), 9.44, "réacteur");
					helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, denied);
					BlockPos deniedWorld = helper.absolutePos(denied);
					helper.assertValueEqual(ConstructionService.read(StaticGridManager.get(level).contextAt(deniedWorld), deniedWorld).integrity(), 200.0F,
						"armure refusée intacte");
					helper.assertTrue(helper.getBlockState(open).isAir(), "armure permise détruite");
					int columnDug = 0;
					for (BlockPos pos : column) {
						if (!level.getBlockState(pos).is(Blocks.DIRT)) {
							columnDug++;
						}
					}
					SpaceCraft.LOGGER.info("[ReactorBlast] terre refusée sous le réacteur (règle des protections du terrain {}) : {} bloc(s) creusé(s) sur {}",
						terrainClaims, columnDug, column.size());
					if (terrainClaims) {
						helper.assertValueEqual(columnDug, 0, "terre refusée creusée malgré spacecraft:claims_protect_terrain");
					} else {
						helper.assertTrue(columnDug >= 4, "D1 : terre refusée sous le réacteur creusée : " + columnDug + " bloc(s)");
					}
					int dug = 0;
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-7, -6, -7), lane.at(7, -1, 7))) {
						if (!level.getBlockState(helper.absolutePos(pos.immutable())).is(Blocks.DIRT)) {
							dug++;
						}
					}
					helper.assertTrue(dug >= 20, "terre permise creusée : " + dug + " blocs");
				} finally {
					DENIED_BREAK.remove(helper.absolutePos(denied));
					column.forEach(DENIED_BREAK::remove);
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-8, -7, -8), lane.at(8, 2, 8))) {
						level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/** D4 : réservoir d'hydrogène de station plein, meulé à la main jusqu'au retrait : pas d'explosion. */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void grindingFullHydrogenTankDoesNotExplode(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 14);
		BlockPos tank = lane.at(0, 0, 0);
		Vec3 center = Vec3.atCenterOf(helper.absolutePos(tank));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				helper.setBlock(tank, ModBlocks.HYDROGEN_TANK);
				GasTankBlockEntity gas = helper.getBlockEntity(tank, GasTankBlockEntity.class);
				gas.setGasAmount(GasType.HYDROGEN, gas.capacity());
				helper.assertValueEqual(CrashBlasts.blastRadius(gas), 6.0F, "réservoir plein : volatil");
				ServerPlayer player = ConstructionTests.survivalPlayer(helper, tank.south(2));
				try {
					grindAway(helper, player, tank, tank, 2000);
				} finally {
					ConstructionTests.remove(helper, player);
				}
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.recentNear(center, 2.0) == null, "un réservoir meulé n'explose pas");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	// --- Déclencheurs : flamme, choc, armes à bord, meuleuse de vaisseau ------------------------------------------------------

	/**
	 * Flamme d'un propulseur à hydrogène (règle {@code spacecraft:thruster_damage} vraie) sur un petit réacteur de son propre vaisseau,
	 * posé contre la tuyère, allumé, 1 lingot, abîmé à 20 points (hors service sous son seuil critique : toujours armé, D1) : la
	 * flamme le détruit, il explose au centre de ses cases sur le vaisseau en mouvement (position du vaisseau au tick de la
	 * détonation, que les budgets de détonation peuvent retarder quand d'autres tests du lot explosent), de rayon 8 ; aucun lingot au
	 * sol.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void thrusterFlameDetonatesReactor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 15);
		ThrusterDamageGameTests.Layout layout = new ThrusterDamageGameTests.Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		BlockPos reactor = Footprints.mainAt(ModBlocks.SMALL_REACTOR, layout.ahead(0), ShapeOrientation.NORTH_UP);
		Footprints.put(layout.storage, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
		Vec3 local = localBoxCenter(ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
		ThrusterDamageGameTests.Rig[] rig = {null};
		boolean[] destroyed = {false};
		Vec3[] center = {null};
		helper.onEachTick(() -> {
			ThrusterDamageGameTests.Rig bench = rig[0];
			if (bench == null) {
				return;
			}
			destroyed[0] |= bench.ship.isRemoved() || !bench.ship.getBlockState(reactor).is(ModBlocks.SMALL_REACTOR);
			if (destroyed[0] && center[0] == null) {
				// Détonation en fin de tick du niveau, avant ce rappel : centre des cases sur le vaisseau à ce tick.
				Vec3 now = bench.ship.getTransform().toWorld(local);
				if (CrashBlasts.recentNear(now, 0.05) != null) {
					center[0] = now;
				}
			}
			bench.tick();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				ThrusterDamageGameTests.Rig bench = ThrusterDamageGameTests.rigAt(helper, layout, lane.at(0, 0, 0));
				GridContext context = bench.ship.gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				wear(context, reactor, 20.0F);
				ReactorBlockEntity loaded = TopologyTests.hosted(helper, bench.ship, reactor, ReactorBlockEntity.class);
				load(loaded, 1);
				helper.assertTrue(!loaded.isFunctional(), "réacteur hors service sous son seuil critique");
				helper.assertTrue(Math.abs(CrashBlasts.blastRadius(loaded) - 8.0F) < 0.01, "toujours armé (D1) : rayon 8");
				rig[0] = bench;
			})
			.thenWaitUntil(() -> helper.assertTrue(destroyed[0], "réacteur pas encore détruit par la flamme"))
			.thenWaitUntil(() -> helper.assertTrue(center[0] != null, "réacteur brûlé pas encore détoné au centre de ses cases"))
			.thenExecute(() -> assertSingleReactorBlast(helper, center[0], 8.0, "réacteur brûlé"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(uraniumNear(level, center[0], 24.0), 0, "lingots au sol");
				} finally {
					rig[0].discard();
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Réacteur embarqué écrasé : vaisseau d'un petit réacteur allumé (10 lingots, abîmé à 30 points) lancé à 40 m/s contre un mur
	 * d'armure lourde de station ; le choc le détruit (et le vaisseau, qui n'avait que lui) : il explose au centre de ses cases au
	 * moment du choc, de rayon 9,44 ; aucun lingot au sol.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void crashDetonatesShipReactor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 16);
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		BlockPos reactor = Footprints.mainAt(ModBlocks.SMALL_REACTOR, BlockPos.ZERO, turn);
		Vec3 local = localBoxCenter(ModBlocks.SMALL_REACTOR, reactor, turn);
		ShipEntity[] ship = {null};
		Vec3[] center = {null};
		helper.onEachTick(() -> {
			ShipEntity crashed = ship[0];
			if (crashed != null && center[0] == null && (crashed.isRemoved() || !crashed.getBlockState(reactor).is(ModBlocks.SMALL_REACTOR))) {
				center[0] = crashed.getTransform().toWorld(local);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(0, -1, -1), lane.at(0, 2, 2))) {
					helper.setBlock(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK);
				}
				ShipBlockStorage storage = new ShipBlockStorage();
				Footprints.put(storage, ModBlocks.SMALL_REACTOR, reactor, turn);
				ShipEntity carrier = TopologyTests.spawn(helper, storage, lane.at(-8, 0, 0));
				carrier.setOwner(UUID.randomUUID(), "reactor-pilot");
				GridContext context = carrier.gridContext();
				helper.assertTrue(context != null, "grille du vaisseau");
				wear(context, reactor, 30.0F);
				load(TopologyTests.hosted(helper, carrier, reactor, ReactorBlockEntity.class), 10);
				carrier.setVelocity(new Vector3d(40.0, 0.0, 0.0));
				ship[0] = carrier;
			})
			.thenWaitUntil(() -> helper.assertTrue(center[0] != null, "réacteur embarqué pas encore écrasé"))
			// Détonation en fin de tick, parfois un tick plus tard si d'autres tests du lot explosent : centre pris à l'armement.
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentNear(center[0], 0.5) != null, "réacteur écrasé pas encore détoné"))
			.thenExecute(() -> assertReactorBlastNear(helper, center[0], 0.5, 9.44, "réacteur embarqué écrasé"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(uraniumNear(level, center[0], 24.0), 0, "lingots au sol");
				} finally {
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-1, -2, -2), lane.at(1, 3, 3))) {
						helper.setBlock(pos.immutable(), Blocks.AIR);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Réacteur à bord d'un vaisseau posé sur une dalle de terre : petit réacteur allumé (10 lingots) au bout d'une barre de huit
	 * armures lourdes, détruit par une arme. Une explosion au centre de ses cases, de rayon 9,44 ; elle creuse la terre et abîme le
	 * vaisseau porteur, toujours visé : armures lourdes proches détruites (au plus 4,7 blocs du centre), les autres abîmées.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void reactorOnGroundDigsTerrainAndDamagesCarrier(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 17);
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		BlockPos reactor = Footprints.mainAt(ModBlocks.SMALL_REACTOR, BlockPos.ZERO, turn);
		int bar = 8;
		BlockPos slabMin = lane.at(-8, -6, -8);
		BlockPos slabMax = lane.at(13, -1, 9);
		ShipEntity[] ship = {null};
		Vec3[] center = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(slabMin, slabMax)) {
					level.setBlock(helper.absolutePos(pos.immutable()), Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				ShipBlockStorage storage = new ShipBlockStorage();
				Footprints.put(storage, ModBlocks.SMALL_REACTOR, reactor, turn);
				for (int x = 2; x < 2 + bar; x++) {
					storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
				ShipEntity carrier = TopologyTests.spawn(helper, storage, lane.at(0, 0, 0));
				carrier.setOwner(UUID.randomUUID(), "grounded-owner");
				load(TopologyTests.hosted(helper, carrier, reactor, ReactorBlockEntity.class), 10);
				center[0] = carrier.getTransform().toWorld(localBoxCenter(ModBlocks.SMALL_REACTOR, reactor, turn));
				shoot(level, carrier.gridContext(), reactor, owner(level, "grounded-shooter"));
				helper.assertTrue(!carrier.getBlockState(reactor).is(ModBlocks.SMALL_REACTOR), "réacteur détruit");
				ship[0] = carrier;
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center[0], 9.44, "réacteur posé");
					int dug = 0;
					for (BlockPos pos : BlockPos.betweenClosed(slabMin, slabMax)) {
						if (!level.getBlockState(helper.absolutePos(pos.immutable())).is(Blocks.DIRT)) {
							dug++;
						}
					}
					List<ShipEntity> pieces = new ArrayList<>(TopologyTests.children(helper, ship[0]));
					pieces.add(ship[0]);
					List<Float> armor = heavyArmorIntegrities(pieces);
					SpaceCraft.LOGGER.info("[ReactorBlast] réacteur posé sur la terre : {} bloc(s) de terre creusé(s), armures lourdes restantes {}", dug,
						armor);
					helper.assertTrue(dug >= 20, "la terre sous le vaisseau est creusée : " + dug + " blocs");
					helper.assertTrue(armor.size() < bar, "armures lourdes proches détruites : " + armor.size() + " restent sur " + bar);
					helper.assertTrue(!armor.isEmpty(), "armures lourdes lointaines restantes");
					for (float integrity : armor) {
						helper.assertTrue(integrity > 0.0F && integrity < 660.0F, "armure lourde restante abîmée : " + integrity);
					}
					helper.assertValueEqual(uraniumNear(level, center[0], 24.0), 0, "lingots au sol");
				} finally {
					for (BlockPos pos : BlockPos.betweenClosed(slabMin.offset(-1, -1, -1), slabMax.offset(1, 3, 1))) {
						level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Meuleuse de vaisseau (son propriétaire pour responsable) devant un petit réacteur de station allumé, 10 lingots, cargo plein de
	 * pierre, tampon de l'outil avec juste la place de ses composants : le contenu d'un réacteur armé n'a pas à y tenir
	 * ({@code ShipGrinder#contentsFit} : il sera consommé ; sans cette exception, la meuleuse n'y toucherait pas), elle le démonte
	 * quand même ; au retrait, une explosion au centre de ses cases, de rayon 9,44. L'uranium n'est rangé nulle part (ni dans l'outil,
	 * ni au sol : consommé) ; les composants du réacteur sont rendus (dans le tampon de l'outil, ou au sol si l'explosion l'a
	 * détruit), dont ses quatre composants de réacteur.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void shipGrinderDetonatesArmedReactor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 18);
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		// Outil en (2, 0, 0) du vaisseau, vers l'est : sa sphère (rayon 1,5, centre 1 bloc devant sa face) prend la case (3, 0, 0).
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(3, 0, 0), turn);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, turn);
		ShipToolGameTests.Rig[] rig = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, turn, 10);
				rig[0] = ShipToolGameTests.rig(helper, ShipToolGameTests.toolLine(ModBlocks.SHIP_GRINDER), lane.at(0, 0, 0));
				// Cargo plein ; tampon de l'outil plein sauf un emplacement par sorte de composant du petit réacteur (acier,
				// construction, gros tube, grille, ordinateur, composant de réacteur) : ses composants y tiennent, son uranium non.
				CargoContainerBlockEntity cargo = rig[0].cargo();
				for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
					cargo.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
				}
				ShipToolBlockEntity tool = rig[0].tool();
				for (int slot = 0; slot < tool.getContainerSize() - SMALL_REACTOR_COMPONENT_KINDS; slot++) {
					tool.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, main, turn), "réacteur pas encore démonté"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur meulé par la meuleuse de vaisseau");
					ShipEntity tools = rig[0].ship();
					boolean alive = !tools.isRemoved() && tools.blockEntityHost() != null;
					CargoContainerBlockEntity cargo = alive
						&& tools.blockEntityHost().get(ShipToolGameTests.CARGO) instanceof CargoContainerBlockEntity kept ? kept : null;
					ShipToolBlockEntity tool = alive
						&& tools.blockEntityHost().get(ShipToolGameTests.TOOL) instanceof ShipToolBlockEntity kept ? kept : null;
					Item uraniumItem = ModItems.refined(OreType.URANIUM);
					int uranium = uraniumNear(level, center, 24.0) + (cargo == null ? 0 : TopologyTests.count(cargo, uraniumItem))
						+ (tool == null ? 0 : TopologyTests.count(tool, uraniumItem));
					int components = itemsNear(level, center, 24.0, ModItems.REACTOR_COMPONENT)
						+ (cargo == null ? 0 : TopologyTests.count(cargo, ModItems.REACTOR_COMPONENT))
						+ (tool == null ? 0 : TopologyTests.count(tool, ModItems.REACTOR_COMPONENT));
					SpaceCraft.LOGGER.info("[ReactorBlast] meuleuse de vaisseau : outil {}, {} composant(s) de réacteur rendus, {} lingot(s)",
						tool == null ? "détruit" : "intact", components, uranium);
					helper.assertValueEqual(uranium, 0, "uranium rangé ou au sol");
					helper.assertValueEqual(components, 4, "composants de réacteur rendus");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/** {@link #changedStateTerrainIsDug} : cœur du cratère (blocs du centre, à l'horizontale) et rangée de clôtures (couloir). */
	static final double DENSE_RAYS = 5.5;
	static final int FENCE_Z = -3;
	static final int FENCE_MIN_X = -2;
	static final int FENCE_MAX_X = 4;
	/** Sortes de composants du petit réacteur (acier, construction, gros tube, grille, ordinateur, composant de réacteur). */
	static final int SMALL_REACTOR_COMPONENT_KINDS = 6;

	/**
	 * Revue finale (B1) : terrain dont l'état change quand un voisin part avant lui. Dalle de terre couverte d'herbe enneigée et de
	 * neige d'un côté, d'une rangée de clôtures en chêne de l'autre (est-ouest, de biais par rapport aux rayons : aucune clôture n'en
	 * cache une autre) ; petit réacteur de 10 lingots posé au milieu, détruit par une arme. La neige partie, l'herbe passe à
	 * {@code snowy=false} ; une clôture voisine partie, la suivante change de connexions : la tranche compare le bloc (et non l'état
	 * exact) à celui de la capture, et les casse quand même. Au cœur du cratère (au plus {@value #DENSE_RAYS} blocs du centre à
	 * l'horizontale, deux blocs de terre creusés sous l'herbe), aucune herbe, neige ni clôture ne reste flottante. Plus loin, les
	 * rayons vanilla s'écartent : la terre d'une colonne peut partir par des rayons obliques qui n'ont pas traversé son herbe, comme
	 * avec une TNT vanilla.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void changedStateTerrainIsDug(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 21);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		BlockState snowyGrass = Blocks.GRASS_BLOCK.defaultBlockState().setValue(BlockStateProperties.SNOWY, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-9, -5, -9), lane.at(10, -2, 10))) {
					level.setBlock(helper.absolutePos(pos.immutable()), Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				for (int x = -9; x <= 10; x++) {
					for (int z = -9; z <= 10; z++) {
						BlockPos top = helper.absolutePos(lane.at(x, -1, z));
						if (z <= -1) {
							level.setBlock(top, Blocks.GRASS_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
						} else {
							level.setBlock(top, snowyGrass, Block.UPDATE_CLIENTS);
							level.setBlock(top.above(), Blocks.SNOW.defaultBlockState(), Block.UPDATE_CLIENTS);
						}
					}
				}
				// Rangée de clôtures est-ouest (connexions posées par les voisins, UPDATE_ALL), côté nord du réacteur.
				for (int x = FENCE_MIN_X; x <= FENCE_MAX_X; x++) {
					level.setBlock(helper.absolutePos(lane.at(x, 0, FENCE_Z)), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
				}
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				shootStation(helper, main, owner(level, "changed-state"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur sur l'herbe enneigée");
					int dug = 0;
					int snowyColumns = 0;
					int fenceColumns = 0;
					List<String> floating = new ArrayList<>();
					for (int x = -9; x <= 10; x++) {
						for (int z = -9; z <= 10; z++) {
							// Colonne au cœur du cratère : rayons serrés, les deux blocs de terre sous l'herbe creusés.
							BlockPos below = helper.absolutePos(lane.at(x, -2, z));
							if (Math.hypot(below.getX() + 0.5 - center.x, below.getZ() + 0.5 - center.z) > DENSE_RAYS
								|| !level.getBlockState(below).isAir() || !level.getBlockState(below.below()).isAir()) {
								continue;
							}
							dug++;
							BlockState grass = level.getBlockState(below.above());
							BlockState above = level.getBlockState(below.above(2));
							if (z >= 0) {
								snowyColumns++;
							} else if (z == FENCE_Z && x >= FENCE_MIN_X && x <= FENCE_MAX_X) {
								fenceColumns++;
							}
							if (grass.is(Blocks.GRASS_BLOCK) || above.is(Blocks.OAK_FENCE) || above.is(Blocks.SNOW)) {
								floating.add(lane.at(x, -1, z).toShortString() + " " + grass + " / " + above);
							}
						}
					}
					SpaceCraft.LOGGER.info("[ReactorBlast] terrain à états changeants : {} colonne(s) creusée(s) au cœur, {} enneigée(s), {} sous les"
						+ " clôtures, {} bloc(s) flottant(s)", dug, snowyColumns, fenceColumns, floating.size());
					helper.assertTrue(snowyColumns >= 10, "colonnes enneigées creusées : " + snowyColumns);
					helper.assertTrue(fenceColumns >= 4, "colonnes creusées sous les clôtures : " + fenceColumns);
					helper.assertTrue(floating.isEmpty(), "herbe, neige ou clôture flottante au-dessus du cœur du cratère : " + floating);
				} finally {
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-10, -6, -10), lane.at(11, 3, 11))) {
						level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue finale (I1) : explosion vanilla sans auteur joueur (TNT de distributeur, creeper…) qui fait sauter un réacteur de station
	 * (10 lingots, pré-abîmé) posé par Alice. Responsable naturel, et non Alice : l'explosion a lieu, mais l'agent des protections est
	 * le faux joueur par défaut de Fabric, que le « mod de protection » du test refuse comme tout autre joueur qu'Alice. Le côté est
	 * (x ≥ 2) est revendiqué par Alice ({@code BEFORE} n'y permet qu'elle) : son armure de station reste intacte ; à l'ouest, libre,
	 * l'armure est détruite et la terre creusée. D1 (audit du 2026-12-05) : la terre revendiquée est creusée aussi. Terre comptée à
	 * plus de 7 blocs de la TNT (hors de portée de ses rayons) ; l'armure, à 5 et 7 blocs du réacteur, hors de portée de la TNT (6).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void unattributedTntReactorRespectsClaims(GameTestHelper helper) {
		unattributedTntReactor(helper, 19, false);
	}

	/**
	 * D1, règle {@code spacecraft:claims_protect_terrain} vraie : comme {@link #unattributedTntReactorRespectsClaims}, mais la terre
	 * revendiquée par Alice reste intacte.
	 */
	@GameTest(environment = TERRAIN_CLAIMS, maxTicks = 400)
	public void unattributedTntReactorSparesClaimedTerrainWithRule(GameTestHelper helper) {
		unattributedTntReactor(helper, 24, true);
	}

	private static void unattributedTntReactor(GameTestHelper helper, int laneIndex, boolean terrainClaims) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, laneIndex);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		BlockPos claimedArmor = lane.at(6, 0, 1);
		BlockPos openArmor = lane.at(-5, 0, 1);
		UUID alice = UUID.randomUUID();
		List<BlockPos> claimed = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-12, -3, -12), lane.at(13, -1, 13))) {
					BlockPos world = helper.absolutePos(pos.immutable());
					level.setBlock(world, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
					if (pos.getX() - lane.at(0, 0, 0).getX() >= 2) {
						claimed.add(world);
					}
				}
				helper.setBlock(claimedArmor, ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(openArmor, ModBlocks.LIGHT_ARMOR_BLOCK);
				claimed.add(helper.absolutePos(claimedArmor));
				claimed.forEach(pos -> CLAIMS.put(pos, alice));
				ReactorBlockEntity reactor = stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				reactor.setPlacer(alice, "alice");
				BlockPos mainWorld = helper.absolutePos(main);
				wear(StaticGridManager.get(level).contextAt(mainWorld), mainWorld, 50.0F);
				// TNT sans auteur (source nulle), juste au-dessus du réacteur.
				Vec3 tnt = new Vec3(center.x, center.y + 1.6, center.z);
				level.explode(null, tnt.x, tnt.y, tnt.z, 4.0F, Level.ExplosionInteraction.TNT);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur sauté par une TNT sans auteur");
					BlockPos claimedWorld = helper.absolutePos(claimedArmor);
					ConstructionState kept = ConstructionService.read(StaticGridManager.get(level).contextAt(claimedWorld), claimedWorld);
					helper.assertTrue(kept != null && kept.integrity() == 200.0F, "armure revendiquée par Alice intacte : " + kept);
					helper.assertTrue(helper.getBlockState(openArmor).isAir(), "armure libre détruite (responsable tenu de répondre)");
					int claimedDug = 0;
					int openDug = 0;
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-12, -3, -12), lane.at(13, -1, 13))) {
						BlockPos world = helper.absolutePos(pos.immutable());
						double dx = world.getX() + 0.5 - center.x;
						double dz = world.getZ() + 0.5 - center.z;
						if (Math.sqrt(dx * dx + dz * dz) < 7.5 || level.getBlockState(world).is(Blocks.DIRT)) {
							continue;
						}
						if (CLAIMS.containsKey(world)) {
							claimedDug++;
						} else {
							openDug++;
						}
					}
					SpaceCraft.LOGGER.info("[ReactorBlast] TNT sans auteur (règle des protections du terrain {}) : {} bloc(s) de terre revendiquée "
						+ "creusé(s), {} de terre libre", terrainClaims, claimedDug, openDug);
					assertClaimedTerrain(helper, terrainClaims, claimedDug, "terre revendiquée par Alice");
					helper.assertTrue(openDug >= 10, "terre libre creusée : " + openDug);
				} finally {
					claimed.forEach(CLAIMS::remove);
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-13, -4, -13), lane.at(14, 3, 14))) {
						level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue finale (I1) : meuleuse à main ({@link Shooter#ofPlayer}) sur un réacteur armé de station, 10 lingots, au bord d'une zone
	 * revendiquée par un autre : le joueur pour agent, {@code BEFORE} lui refuse la zone. L'armure de station revendiquée reste
	 * intacte ; la terre libre est creusée, et D1 (audit du 2026-12-05) la terre revendiquée aussi.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void grinderBlastRespectsClaims(GameTestHelper helper) {
		grinderBlast(helper, 20, false);
	}

	/**
	 * D1, règle {@code spacecraft:claims_protect_terrain} vraie : comme {@link #grinderBlastRespectsClaims}, mais la terre revendiquée
	 * reste intacte.
	 */
	@GameTest(environment = TERRAIN_CLAIMS, maxTicks = 400)
	public void grinderBlastSparesClaimedTerrainWithRule(GameTestHelper helper) {
		grinderBlast(helper, 25, true);
	}

	private static void grinderBlast(GameTestHelper helper, int laneIndex, boolean terrainClaims) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, laneIndex);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		BlockPos claimedArmor = lane.at(6, 0, 1);
		UUID stranger = UUID.randomUUID();
		List<BlockPos> claimed = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-12, -3, -12), lane.at(13, -1, 13))) {
					BlockPos world = helper.absolutePos(pos.immutable());
					level.setBlock(world, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
					if (pos.getX() - lane.at(0, 0, 0).getX() >= 3) {
						claimed.add(world);
					}
				}
				helper.setBlock(claimedArmor, ModBlocks.LIGHT_ARMOR_BLOCK);
				claimed.add(helper.absolutePos(claimedArmor));
				claimed.forEach(pos -> CLAIMS.put(pos, stranger));
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				BlockPos face = southCell(ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
				PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, face.south(2), "claims-grinder");
				try {
					grindAway(helper, probe.player, face, main, 2000);
				} finally {
					probe.remove(helper);
				}
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur meulé au bord d'une zone revendiquée");
					BlockPos claimedWorld = helper.absolutePos(claimedArmor);
					ConstructionState kept = ConstructionService.read(StaticGridManager.get(level).contextAt(claimedWorld), claimedWorld);
					helper.assertTrue(kept != null && kept.integrity() == 200.0F, "armure revendiquée intacte : " + kept);
					int claimedDug = 0;
					int openDug = 0;
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-12, -3, -12), lane.at(13, -1, 13))) {
						BlockPos world = helper.absolutePos(pos.immutable());
						if (level.getBlockState(world).is(Blocks.DIRT)) {
							continue;
						}
						if (CLAIMS.containsKey(world)) {
							claimedDug++;
						} else {
							openDug++;
						}
					}
					SpaceCraft.LOGGER.info("[ReactorBlast] meuleuse (règle des protections du terrain {}) : {} bloc(s) de terre revendiquée "
						+ "creusé(s), {} de terre libre", terrainClaims, claimedDug, openDug);
					assertClaimedTerrain(helper, terrainClaims, claimedDug, "terre revendiquée");
					helper.assertTrue(openDug >= 10, "terre libre creusée : " + openDug);
				} finally {
					claimed.forEach(CLAIMS::remove);
					for (BlockPos pos : BlockPos.betweenClosed(lane.at(-13, -4, -13), lane.at(14, 3, 14))) {
						level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Terre revendiquée creusée ({@code dug} blocs) : aucun avec la règle {@code spacecraft:claims_protect_terrain}
	 * ({@code terrainClaims}), au moins 5 sans elle (D1 : le terrain n'est plus gardé par les protections).
	 */
	private static void assertClaimedTerrain(GameTestHelper helper, boolean terrainClaims, int dug, String what) {
		if (terrainClaims) {
			helper.assertValueEqual(dug, 0, what + " creusée malgré spacecraft:claims_protect_terrain");
		} else {
			helper.assertTrue(dug >= 5, "D1 : " + what + " creusée : " + dug + " bloc(s)");
		}
	}

	// --- Audit 4.H2 : explosion vanilla sans joueur et zones revendiquées ---------------------------------------------------------

	/**
	 * Audit 4.H2 : TNT sans auteur (source nulle : distributeur, creeper, cristal, lit) à 2,5 blocs d'un vaisseau 3 × 3 × 3 d'armure
	 * légère d'Alice, garé dans une zone qu'Alice revendique ({@code BEFORE} n'y permet qu'elle) : aucun bloc abîmé (protections
	 * consultées au nom du responsable naturel, le faux joueur par défaut ; avant : bordure et point d'apparition seulement). Le même
	 * vaisseau hors de toute zone, dans un autre couloir : abîmé.
	 */
	@GameTest(environment = BLASTS, maxTicks = 200)
	public void unattributedTntSparesShipsInClaims(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane claimedLane = Lane.of(helper, 34);
		Lane openLane = Lane.of(helper, 35);
		UUID alice = UUID.randomUUID();
		List<BlockPos> claimed = new ArrayList<>();
		ShipEntity[] ships = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(claimedLane.ready() && openLane.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(claimedLane.at(-6, -6, -6), claimedLane.at(8, 8, 8))) {
					claimed.add(helper.absolutePos(pos.immutable()));
				}
				claimed.forEach(pos -> CLAIMS.put(pos, alice));
				Lane[] lanes = {claimedLane, openLane};
				for (int i = 0; i < 2; i++) {
					ShipBlockStorage storage = new ShipBlockStorage();
					TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					ships[i] = TopologyTests.spawn(helper, storage, lanes[i].at(0, 0, 0));
					ships[i].setOwner(alice, "alice");
				}
			})
			.thenIdle(2)
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					Vec3 east = ship.getTransform().toWorld(new Vec3(3.0 + 2.5, 1.5, 1.5));
					level.explode(null, east.x, east.y, east.z, 4.0F, Level.ExplosionInteraction.TNT);
				}
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					int claimedHits = hitBlocks(ships[0]);
					int openHits = hitBlocks(ships[1]);
					SpaceCraft.LOGGER.info("[ReactorBlast] 4.H2 : TNT sans auteur, vaisseau d'Alice dans sa zone {} bloc(s) touché(s), hors zone {}",
						claimedHits, openHits);
					helper.assertValueEqual(claimedHits, 0, "vaisseau d'Alice abîmé dans sa zone par une TNT sans auteur");
					helper.assertTrue(openHits > 0, "vaisseau hors zone intact : la TNT n'a pas porté");
				} finally {
					claimed.forEach(CLAIMS::remove);
					for (ShipEntity ship : ships) {
						if (ship != null) {
							ship.discard();
						}
					}
					claimedLane.release();
					openLane.release();
				}
			})
			.thenSucceed();
	}

	/** Blocs d'armure légère d'un vaisseau 3 × 3 × 3 abîmés ou détruits (intégrité sous 200, ou case vide). */
	private static int hitBlocks(ShipEntity ship) {
		if (ship.isRemoved() || ship.gridContext() == null) {
			return 27;
		}
		int hit = 0;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
			ConstructionState state = ConstructionService.read(ship.gridContext(), pos.immutable());
			if (state == null || state.integrity() < 200.0F) {
				hit++;
			}
		}
		return hit;
	}

	// --- Audit 4.B7 : stations et réglage des armes -----------------------------------------------------------------------------

	/**
	 * Audit 4.B7, réglage des armes {@code damage_ships} faux : réservoir d'hydrogène plein d'un vaisseau d'un seul bloc, détruit par
	 * une arme ; l'armure de station à 3 blocs reste intacte, comme le resterait un vaisseau tiers (avant : détruite). Réacteur de
	 * station dans un autre couloir (règles « physiques » des réacteurs, D3, sans réglage des armes) : l'armure de station à 4 blocs
	 * est détruite.
	 */
	@GameTest(environment = NO_SHIPS, maxTicks = 400)
	public void tankBlastSparesStationsWithoutShipDamage(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane tankLane = Lane.of(helper, 32);
		Lane reactorLane = Lane.of(helper, 33);
		BlockPos tankArmor = tankLane.at(0, 0, 3);
		BlockPos reactorMain = Footprints.mainAt(ModBlocks.SMALL_REACTOR, reactorLane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		BlockPos reactorArmor = reactorLane.at(-4, 0, 0);
		ShipEntity[] ship = {null};
		Vec3[] tankCenter = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(tankLane.ready() && reactorLane.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				helper.setBlock(tankArmor, ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(reactorArmor, ModBlocks.LIGHT_ARMOR_BLOCK);
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, ModBlocks.HYDROGEN_TANK.defaultBlockState());
				ship[0] = TopologyTests.spawn(helper, storage, tankLane.at(0, 0, 0));
				ship[0].setOwner(UUID.randomUUID(), "b7-tank");
				stationReactor(helper, ModBlocks.SMALL_REACTOR, reactorMain, ShapeOrientation.NORTH_UP, 10);
			})
			.thenIdle(2)
			.thenExecute(() -> {
				GasTankBlockEntity tank = TopologyTests.hosted(helper, ship[0], BlockPos.ZERO, GasTankBlockEntity.class);
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				tankCenter[0] = ship[0].getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO));
				shoot(level, ship[0].gridContext(), BlockPos.ZERO, owner(level, "b7-shooter"));
				shootStation(helper, reactorMain, owner(level, "b7-reactor-shooter"));
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentCenterNear(tankCenter[0], 0.05) != null, "réservoir pas encore détoné"))
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					BlockPos tankArmorWorld = helper.absolutePos(tankArmor);
					ConstructionState kept = ConstructionService.read(StaticGridManager.get(level).contextAt(tankArmorWorld), tankArmorWorld);
					SpaceCraft.LOGGER.info("[ReactorBlast] 4.B7 : armure de station à 3 blocs du réservoir {} ; à 4 blocs du réacteur {}", kept,
						helper.getBlockState(reactorArmor));
					helper.assertTrue(kept != null && kept.integrity() == 200.0F, "damage_ships faux : armure de station abîmée par un réservoir : " + kept);
					helper.assertTrue(helper.getBlockState(reactorArmor).isAir(), "réacteur (D3) : armure de station à 4 blocs non détruite");
				} finally {
					if (ship[0] != null) {
						ship[0].discard();
					}
					tankLane.release();
					reactorLane.release();
				}
			})
			.thenSucceed();
	}

	// --- Audit 4.C1 : explosions des volatils sans attaquant -----------------------------------------------------------------------

	/** Distance horizontale de la victime au centre de l'explosion (rayon 9,44, portée vanilla 18,9) : blessée sans être tuée. */
	static final double VICTIM_DISTANCE = 17.0;

	/**
	 * Audit 4.C1, règle {@code pvp} fausse : réacteur de station de 10 lingots détruit par une arme sans pilote de Bob (meuleuse de
	 * vaisseau, tourelle, minuterie : le propriétaire pour tireur, personne à la gâchette), Bob connecté hors de portée. Alice, à
	 * {@value #VICTIM_DISTANCE} blocs, n'est ni blessée ni repoussée ; un husk à côté d'elle l'est (monstre). Même explosion dans un
	 * deuxième couloir, d'une arme d'un propriétaire déconnecté (aucun attaquant à passer à vanilla) : Dave n'est ni blessé ni
	 * repoussé. Explosion naturelle (responsable sans propriétaire ni joueur) dans un troisième couloir : règle vanilla, Carol est
	 * blessée malgré le PvP coupé.
	 */
	@GameTest(environment = BLASTS_PVP_OFF, maxTicks = 400)
	public void ownedBlastSparesOtherPlayersWithoutPvp(GameTestHelper helper) {
		ownedBlastNearAPlayer(helper, 26, false);
	}

	/**
	 * Audit 4.C1, PvP permis (comportement d'avant pour les victimes) : mêmes explosions, Alice et Dave sont blessés, sans attaquant :
	 * l'attaquant est le seul déclencheur (personne à la gâchette), jamais Bob, propriétaire connecté de l'arme sans pilote (revue du
	 * lot A : sans PvP, vanilla rendrait Bob et son équipe insensibles à leurs propres réacteurs, et une mise à mort donnerait butin et
	 * expérience « tué par un joueur » sans auteur réel).
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void ownedBlastHurtsOtherPlayersWithPvp(GameTestHelper helper) {
		ownedBlastNearAPlayer(helper, 29, true);
	}

	private static void ownedBlastNearAPlayer(GameTestHelper helper, int laneIndex, boolean pvp) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, laneIndex);
		Lane offline = Lane.of(helper, laneIndex + 1);
		Lane natural = Lane.of(helper, laneIndex + 2);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		BlockPos offlineMain = Footprints.mainAt(ModBlocks.SMALL_REACTOR, offline.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		BlockPos naturalMain = Footprints.mainAt(ModBlocks.SMALL_REACTOR, natural.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		Vec3 offlineCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, offlineMain, ShapeOrientation.NORTH_UP);
		Vec3 naturalCenter = boxCenter(helper, ModBlocks.SMALL_REACTOR, naturalMain, ShapeOrientation.NORTH_UP);
		String tag = UUID.randomUUID().toString().substring(0, 6);
		ServerPlayer[] players = new ServerPlayer[4];
		LivingEntity[] husk = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready() && offline.ready() && natural.ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, offlineMain, ShapeOrientation.NORTH_UP, 10);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, naturalMain, ShapeOrientation.NORTH_UP, 10);
				// Bob, propriétaire connecté, hors de portée (plus de 2 × 9,44 blocs) ; les victimes à VICTIM_DISTANCE à l'est.
				players[0] = ConstructionTests.player(helper, GameType.SURVIVAL, lane.at(-24, 0, 0), "c1-bob-" + tag);
				players[1] = victim(helper, lane, center, "c1-alice-" + tag);
				players[2] = victim(helper, natural, naturalCenter, "c1-carol-" + tag);
				players[3] = victim(helper, offline, offlineCenter, "c1-dave-" + tag);
				husk[0] = helper.spawnWithNoFreeWill(net.minecraft.world.entity.EntityTypes.HUSK, Vec3.ZERO);
				husk[0].setNoGravity(true);
				husk[0].snapTo(center.x + VICTIM_DISTANCE, center.y - 0.9, center.z + 2.0, 0.0F, 0.0F);
				shootStation(helper, main, weaponOf(level, players[0].getUUID(), players[0].getScoreboardName()));
				shootStation(helper, offlineMain, weaponOf(level, UUID.randomUUID(), "c1-offline"));
				shootStation(helper, naturalMain, Shooter.natural(level));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur de Bob");
					assertSingleReactorBlast(helper, offlineCenter, 9.44, "réacteur d'un propriétaire déconnecté");
					assertSingleReactorBlast(helper, naturalCenter, 9.44, "réacteur sans responsable");
					ServerPlayer bob = players[0];
					ServerPlayer alice = players[1];
					ServerPlayer carol = players[2];
					ServerPlayer dave = players[3];
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReactorBlast] 4.C1 (pvp %s) : Alice %.1f PV, poussée %.3f, attaquant %s ; Dave "
						+ "(propriétaire déconnecté) %.1f PV, poussée %.3f ; husk %.1f PV ; Carol (explosion naturelle) %.1f PV ; Bob %.1f PV", pvp,
						alice.getHealth(), alice.getDeltaMovement().length(), alice.getLastDamageSource() == null ? null
							: alice.getLastDamageSource().getEntity(), dave.getHealth(), dave.getDeltaMovement().length(), husk[0].getHealth(),
						carol.getHealth(), bob.getHealth()));
					helper.assertTrue(husk[0].getHealth() < husk[0].getMaxHealth(), "husk (monstre) indemne : " + husk[0].getHealth());
					helper.assertTrue(carol.getHealth() < carol.getMaxHealth(), "explosion naturelle : Carol indemne (règle vanilla attendue)");
					helper.assertValueEqual(bob.getHealth(), bob.getMaxHealth(), "Bob, hors de portée");
					if (pvp) {
						helper.assertTrue(alice.getHealth() < alice.getMaxHealth() && alice.isAlive(), "PvP permis : Alice indemne ou tuée : " + alice.getHealth());
						helper.assertTrue(alice.getLastDamageSource() != null && alice.getLastDamageSource().getEntity() == null,
							"PvP permis : aucun attaquant attendu (personne à la gâchette), pas Bob, propriétaire connecté : "
								+ (alice.getLastDamageSource() == null ? null : alice.getLastDamageSource().getEntity()));
						helper.assertTrue(dave.getHealth() < dave.getMaxHealth() && dave.isAlive(), "PvP permis : Dave indemne ou tué : " + dave.getHealth());
					} else {
						helper.assertValueEqual(alice.getHealth(), alice.getMaxHealth(), "PvP coupé : Alice blessée par le réacteur de Bob");
						helper.assertTrue(alice.getDeltaMovement().lengthSqr() < 1.0e-6, "PvP coupé : Alice repoussée : " + alice.getDeltaMovement());
						helper.assertValueEqual(dave.getHealth(), dave.getMaxHealth(), "PvP coupé : Dave blessé par le réacteur d'un propriétaire déconnecté");
						helper.assertTrue(dave.getDeltaMovement().lengthSqr() < 1.0e-6, "PvP coupé : Dave repoussé : " + dave.getDeltaMovement());
					}
				} finally {
					for (ServerPlayer player : players) {
						if (player != null) {
							ConstructionTests.remove(helper, player);
						}
					}
					if (husk[0] != null) {
						husk[0].discard();
					}
					lane.release();
					offline.release();
					natural.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Audit 4.C1, déclencheur naturel (revue du lot A), règle {@code pvp} fausse : réacteur de station de 10 lingots posé par Alice,
	 * détruit par un responsable naturel (TNT de distributeur, creeper : personne qui réponde). Les entités sont filtrées avec la
	 * propriétaire du réacteur : Alice, à {@value #VICTIM_DISTANCE} blocs à l'est, est blessée (son équipage l'est toujours, comme en
	 * solo) ; Bob, à la même distance à l'ouest, n'est ni blessé ni repoussé ; un husk l'est (monstre). Avant la revue, l'explosion
	 * suivait la règle vanilla : poser son réacteur au bord d'une zone et le laisser sauter blessait les autres sans PvP.
	 */
	@GameTest(environment = BLASTS_PVP_OFF, maxTicks = 400)
	public void naturalBlastFollowsTheReactorsOwner(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 36);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		String tag = UUID.randomUUID().toString().substring(0, 6);
		ServerPlayer[] players = new ServerPlayer[2];
		LivingEntity[] husk = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				players[0] = victim(helper, lane, center, "c1-owner-" + tag);
				players[1] = ConstructionTests.player(helper, GameType.SURVIVAL, lane.at(0, 0, 0), "c1-other-" + tag);
				players[1].snapTo(center.x - VICTIM_DISTANCE, center.y - 0.9, center.z, 0.0F, 0.0F);
				ReactorBlockEntity reactor = stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				reactor.setPlacer(players[0].getUUID(), players[0].getScoreboardName());
				husk[0] = helper.spawnWithNoFreeWill(net.minecraft.world.entity.EntityTypes.HUSK, Vec3.ZERO);
				husk[0].setNoGravity(true);
				husk[0].snapTo(center.x, center.y - 0.9, center.z + VICTIM_DISTANCE, 0.0F, 0.0F);
				shootStation(helper, main, Shooter.natural(level));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur d'Alice");
					ServerPlayer alice = players[0];
					ServerPlayer bob = players[1];
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReactorBlast] 4.C1, déclencheur naturel, réacteur d'Alice (pvp coupé) : Alice %.1f PV, "
						+ "Bob %.1f PV, poussée %.3f ; husk %.1f PV", alice.getHealth(), bob.getHealth(), bob.getDeltaMovement().length(), husk[0].getHealth()));
					helper.assertTrue(alice.getHealth() < alice.getMaxHealth(), "Alice, propriétaire du réacteur, doit être blessée par son propre réacteur");
					helper.assertValueEqual(bob.getHealth(), bob.getMaxHealth(), "PvP coupé : Bob blessé par le réacteur d'Alice qu'une cause naturelle fait sauter");
					helper.assertTrue(bob.getDeltaMovement().lengthSqr() < 1.0e-6, "PvP coupé : Bob repoussé : " + bob.getDeltaMovement());
					helper.assertTrue(husk[0].getHealth() < husk[0].getMaxHealth(), "husk (monstre) indemne : " + husk[0].getHealth());
				} finally {
					for (ServerPlayer player : players) {
						if (player != null) {
							ConstructionTests.remove(helper, player);
						}
					}
					if (husk[0] != null) {
						husk[0].discard();
					}
					lane.release();
				}
			})
			.thenSucceed();
	}

	/** Joueur fictif en survie à {@value #VICTIM_DISTANCE} blocs à l'est du centre {@code center}, dans le couloir {@code lane}. */
	private static ServerPlayer victim(GameTestHelper helper, Lane lane, Vec3 center, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, lane.at(0, 0, 0), name);
		player.snapTo(center.x + VICTIM_DISTANCE, center.y - 0.9, center.z, 0.0F, 0.0F);
		return player;
	}

	/** Arme sans pilote (meuleuse de vaisseau, tourelle) d'un vaisseau du propriétaire {@code owner} : tireur sans joueur. */
	private static Shooter weaponOf(ServerLevel level, UUID owner, String name) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity weapon = ShipEntity.create(level, storage, BlockPos.ZERO);
		weapon.setOwner(owner, name);
		return Shooter.ofShip(weapon, null);
	}

	/**
	 * Revue finale (M2) : TNT amorcée par une tranche d'un réacteur que fait sauter un joueur. L'explosion de données des tranches a
	 * ce joueur pour source : la TNT l'a pour auteur, comme une TNT qu'une TNT allumée par lui amorce, et sa propre explosion
	 * repartira avec lui pour responsable. Petit réacteur de station, 10 lingots, sur une dalle de terre, bloc de TNT à trois blocs ;
	 * le joueur, connecté, loin de l'explosion. La TNT amorcée est retirée avant d'exploser.
	 */
	@GameTest(environment = BLASTS, maxTicks = 400)
	public void slicePrimedTntKeepsChainAuthor(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 22);
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lane.at(0, 0, 0), ShapeOrientation.NORTH_UP);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		BlockPos tnt = lane.at(4, 0, 0);
		BlockPos stand = lane.at(0, -1, -40);
		PacketProbe[] probe = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-8, -2, -8), lane.at(9, -1, 9))) {
					level.setBlock(helper.absolutePos(pos.immutable()), Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				level.setBlock(helper.absolutePos(tnt), Blocks.TNT.defaultBlockState(), Block.UPDATE_CLIENTS);
				level.setBlock(helper.absolutePos(stand), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				probe[0] = PacketProbe.spawn(helper, GameType.SURVIVAL, stand.above(), "tnt-author");
				shootStation(helper, main, Shooter.ofPlayer(probe[0].player));
			})
			.thenWaitUntil(() -> helper.assertTrue(!primedNear(level, helper.absolutePos(tnt)).isEmpty(), "TNT pas encore amorcée"))
			.thenExecute(() -> {
				List<PrimedTnt> primed = primedNear(level, helper.absolutePos(tnt));
				try {
					helper.assertTrue(CrashBlasts.recentNear(center, 0.05) != null, "réacteur détoné");
					helper.assertValueEqual(primed.size(), 1, "TNT amorcées");
					LivingEntity owner = primed.get(0).getOwner();
					helper.assertTrue(owner != null && owner.getUUID().equals(probe[0].player.getUUID()), "auteur de la TNT amorcée par la tranche : "
						+ owner);
				} finally {
					primed.forEach(Entity::discard);
					probe[0].remove(helper);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(lane.at(-9, -3, -9), lane.at(10, 3, 10))) {
					level.setBlock(helper.absolutePos(pos.immutable()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				level.setBlock(helper.absolutePos(stand), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				lane.release();
			})
			.thenSucceed();
	}

	/** TNT amorcées à moins de trois blocs de {@code world}. */
	static List<PrimedTnt> primedNear(ServerLevel level, BlockPos world) {
		return level.getEntitiesOfClass(PrimedTnt.class, new AABB(world).inflate(3.0));
	}

	/**
	 * Revue finale : gel des scissions compté depuis le premier gel ({@code holdSince}), pas depuis la dernière tâche. Barre de 17
	 * armures légères, deux réservoirs pleins (cases 8 et 11) ; le premier détruit par une arme, le second un tick après sa détonation :
	 * deux tâches successives visent la barre. Le gel est levé au plus {@value SettingEnvironment#SLOW_SPLIT_HOLD} ticks après la
	 * première détonation, donc avant {@value SettingEnvironment#SLOW_SPLIT_HOLD} ticks après la seconde, tranches en cours.
	 */
	@GameTest(environment = SLOW, skyAccess = true, maxTicks = 200)
	public void splitHoldCountsFromFirstFreeze(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 1);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(16, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos first = new BlockPos(8, 0, 0);
		BlockPos second = new BlockPos(11, 0, 0);
		storage.setBlockState(first, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		storage.setBlockState(second, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		ShipEntity[] ship = {null};
		Vec3[] centers = new Vec3[2];
		long[] detonatedAt = {-1L, -1L};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> ship[0] = TopologyTests.spawn(helper, storage, lane.at(-8, 0, 0)))
			.thenExecuteAfter(2, () -> {
				for (BlockPos tankPos : List.of(first, second)) {
					GasTankBlockEntity tank = TopologyTests.hosted(helper, ship[0], tankPos, GasTankBlockEntity.class);
					tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				}
				helper.assertTrue(ship[0].gridContext() != null, "grille du vaisseau");
				centers[0] = ship[0].getTransform().toWorld(Vec3.atCenterOf(first));
				centers[1] = ship[0].getTransform().toWorld(Vec3.atCenterOf(second));
				shoot(level, ship[0].gridContext(), first, owner(level, "split-hold-first"));
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentCenterNear(centers[0], 0.05) != null, "premier réservoir pas encore détoné"))
			.thenExecute(() -> {
				detonatedAt[0] = level.getGameTime();
				helper.assertTrue(ShipTopologyHooks.splitHeld(ship[0]), "barre gelée à la première détonation");
				shoot(level, ship[0].gridContext(), second, owner(level, "split-hold-second"));
			})
			.thenWaitUntil(() -> helper.assertTrue(CrashBlasts.recentCenterNear(centers[1], 0.05) != null, "second réservoir pas encore détoné"))
			.thenExecute(() -> {
				detonatedAt[1] = level.getGameTime();
				helper.assertTrue(detonatedAt[1] > detonatedAt[0], "deux détonations successives : " + detonatedAt[0] + " puis " + detonatedAt[1]);
				helper.assertTrue(detonatedAt[1] - detonatedAt[0] < SettingEnvironment.SLOW_SPLIT_HOLD, "seconde détonation pendant le gel");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ShipTopologyHooks.splitHeld(ship[0]), "gel pas encore levé"))
			.thenExecute(() -> {
				long now = level.getGameTime();
				helper.assertTrue(now - detonatedAt[0] <= SettingEnvironment.SLOW_SPLIT_HOLD, "gel levé " + (now - detonatedAt[0])
					+ " ticks après la première détonation");
				helper.assertTrue(now - detonatedAt[1] < SettingEnvironment.SLOW_SPLIT_HOLD, "gel levé avant " + SettingEnvironment.SLOW_SPLIT_HOLD
					+ " ticks après la seconde détonation (" + (now - detonatedAt[1]) + ") : compté depuis le premier gel");
				helper.assertTrue(!BlastJobs.idle(level), "gel levé tranches en cours");
			})
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours"))
			.thenExecute(() -> {
				TopologyTests.children(helper, ship[0]).forEach(ShipEntity::discard);
				ship[0].discard();
				lane.release();
			})
			.thenSucceed();
	}

	// --- Lot 6 : coûts (critères d'acceptation, point 5) ---------------------------------------------------------------------

	/**
	 * Coût d'un gros réacteur plein (576 lingots, r = 16) posé sur une arène de terre, détruit par une arme, après une explosion de
	 * chauffe ({@link #warmUp}, sur une autre arène, durées notées à froid) : la détonation seule (explosion vanilla et capture du terrain,
	 * cibles, tri) en au plus {@value #DETONATION_MAX_MS} ms en lancement strict ({@link #STRICT_COSTS}), ticks de travail au plus
	 * {@value #TICK_MAX_MS} ms ({@link #assertTickCap}) ; durées des ticks de tranches, blocs creusés et entités d'objets de terrain (au plus
	 * {@code blastTerrainMaxItems}) au journal.
	 */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 600)
	public void largeFullReactorOnDirtCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena dirt = CollisionCraterGameTests.arena(helper, level, 0, 16, 10, Blocks.DIRT);
		CollisionCraterGameTests.Arena warm = CollisionCraterGameTests.arena(helper, level, 2, 9, 10, Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(dirt, warm);
		BlockPos main = Footprints.mainAt(ModBlocks.LARGE_REACTOR, new BlockPos(dirt.cx() - 1, dirt.top() + 1, dirt.cz() - 1), ShapeOrientation.NORTH_UP);
		Vec3 center = localBoxCenter(ModBlocks.LARGE_REACTOR, main, ShapeOrientation.NORTH_UP);
		long[] terrainBefore = {0L};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				warm.build();
				BlastJobs.resetMeasures();
				warmUp(level, warm);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions de chauffe en cours"))
			.thenExecute(() -> {
				logCosts("chauffe, à froid (" + WARM_UP + ")", BlastJobs.tickNanos());
				worldReactor(level, ModBlocks.LARGE_REACTOR, main, ShapeOrientation.NORTH_UP, 576);
				helper.assertTrue(Math.abs(CrashBlasts.blastRadius(level.getBlockEntity(main)) - 16.0F) < 0.01, "gros réacteur plein : rayon 16");
				terrainBefore[0] = BlastJobs.terrainBlocks();
				BlastJobs.resetMeasures();
				shoot(level, StaticGridManager.get(level).contextAt(main), main, costShooter(level, "large-cost"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					long[] ticks = BlastJobs.tickNanos();
					long dug = BlastJobs.terrainBlocks() - terrainBefore[0];
					int items = vanillaItemEntities(level, dirt.box().inflate(24.0));
					logCosts("gros réacteur plein sur la terre (r = 16)", ticks);
					SpaceCraft.LOGGER.info("[ReactorBlastCost] gros réacteur plein : tick de la détonation {} ms, {} bloc(s) de terrain creusé(s), {} entité(s)"
						+ " d'objets de terrain", String.format(Locale.ROOT, "%.2f", ticks.length == 0 ? 0.0 : ticks[0] / 1.0e6), dug, items);
					assertSingleReactorBlast(helper, center, 16.0, "gros réacteur plein");
					double detonation = BlastJobs.maxDetonationNanos() / 1.0e6;
					assertTickCap(helper, ticks);
					if (STRICT_COSTS) {
						helper.assertTrue(detonation <= DETONATION_MAX_MS, "détonation d'un gros réacteur plein : " + detonation + " ms (au plus "
							+ DETONATION_MAX_MS + ")");
					}
					helper.assertTrue(dug > 0L, "le gros réacteur creuse le terrain");
					helper.assertTrue(BlastJobs.lastTerrainItems() <= ConstructionSettings.blastTerrainMaxItems, "entités d'objets de terrain posées : "
						+ BlastJobs.lastTerrainItems());
					helper.assertTrue(items <= ConstructionSettings.blastTerrainMaxItems, "entités d'objets de terrain au sol : " + items);
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	/**
	 * Chaîne de 20 gros réacteurs pleins (576 lingots) posés en 5 × 4 sur une arène de terre, écartés de 5 blocs, abîmés à 5 % de leur
	 * intégrité ; le premier détruit par une arme, après la chauffe ({@link #warmUp}). Vingt détonations en au plus 600 ticks, ticks de
	 * travail au plus {@value #TICK_MAX_MS} ms ({@link #assertTickCap}), et au plus {@value #TICK_P95_MS} ms au 95e centile en
	 * lancement strict ({@link #STRICT_COSTS}).
	 */
	@GameTest(environment = PERF_CHAIN, skyAccess = true, maxTicks = 900)
	public void chainOfTwentyLargeReactorsOnDirt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena dirt = CollisionCraterGameTests.arena(helper, level, 0, 20, 10, Blocks.DIRT);
		CollisionCraterGameTests.Arena warm = CollisionCraterGameTests.arena(helper, level, 2, 9, 10, Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(dirt, warm);
		int pitch = 3 + 5;
		List<BlockPos> mains = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			for (int k = 0; k < 4; k++) {
				BlockPos min = new BlockPos(dirt.cx() - 17 + i * pitch, dirt.top() + 1, dirt.cz() - 13 + k * pitch);
				mains.add(Footprints.mainAt(ModBlocks.LARGE_REACTOR, min, ShapeOrientation.NORTH_UP));
			}
		}
		long[] before = {0L, 0L};
		long[] started = {0L};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas), "chunks des arènes pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				warm.build();
				BlastJobs.resetMeasures();
				warmUp(level, warm);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions de chauffe en cours"))
			.thenExecute(() -> {
				logCosts("chauffe, à froid (" + WARM_UP + ")", BlastJobs.tickNanos());
				for (BlockPos main : mains) {
					worldReactor(level, ModBlocks.LARGE_REACTOR, main, ShapeOrientation.NORTH_UP, 576);
					GridContext context = StaticGridManager.get(level).contextAt(main);
					wear(context, main, 0.05F * ThrusterDamageGameTests.maxIntegrity(ModBlocks.LARGE_REACTOR));
				}
				before[0] = BlastJobs.detonations();
				before[1] = BlastJobs.terrainBlocks();
				started[0] = level.getGameTime();
				BlastJobs.resetMeasures();
				shoot(level, StaticGridManager.get(level).contextAt(mains.get(0)), mains.get(0), costShooter(level, "chain-cost"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "chaîne en cours : " + (BlastJobs.detonations() - before[0]) + " détonation(s)"))
			.thenExecute(() -> {
				try {
					long[] ticks = BlastJobs.tickNanos();
					long detonated = BlastJobs.detonations() - before[0];
					long elapsed = level.getGameTime() - started[0];
					logCosts("chaîne de 20 gros réacteurs sur la terre", ticks);
					SpaceCraft.LOGGER.info("[ReactorBlastCost] chaîne de 20 gros réacteurs : {} détonation(s) en {} ticks, {} bloc(s) de terrain creusé(s)",
						detonated, elapsed, BlastJobs.terrainBlocks() - before[1]);
					helper.assertValueEqual(detonated, 20L, "détonations de la chaîne");
					helper.assertTrue(elapsed <= 600L, "chaîne finie en " + elapsed + " ticks (au plus 600)");
					if (STRICT_COSTS) {
						helper.assertTrue(percentileMs(ticks, 0.95) <= TICK_P95_MS, "95e centile des ticks : " + percentileMs(ticks, 0.95) + " ms");
					}
					assertTickCap(helper, ticks);
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau de {@code nx × ny × nz} petits réacteurs d'un lingot, jointifs (pas de 2), abîmés à 5 %, centré dans le couloir
	 * {@code lane} au propriétaire {@code name} ; cases principales (coordonnées de grille) ajoutées à {@code mains}.
	 */
	static ShipEntity smallReactorShip(GameTestHelper helper, Lane lane, int nx, int ny, int nz, String name, List<BlockPos> mains) {
		ShapeOrientation turn = ShapeOrientation.NORTH_UP;
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> local = new ArrayList<>();
		for (int x = 0; x < nx; x++) {
			for (int y = 0; y < ny; y++) {
				for (int z = 0; z < nz; z++) {
					BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, new BlockPos(2 * x, 2 * y, 2 * z), turn);
					Footprints.put(storage, ModBlocks.SMALL_REACTOR, main, turn);
					local.add(main);
				}
			}
		}
		ShipEntity carrier = TopologyTests.spawn(helper, storage, lane.at(-nx, -ny, -nz));
		carrier.setOwner(UUID.randomUUID(), name);
		GridContext context = carrier.gridContext();
		helper.assertTrue(context != null, "grille du vaisseau " + name);
		float worn = 0.05F * ThrusterDamageGameTests.maxIntegrity(ModBlocks.SMALL_REACTOR);
		for (BlockPos main : local) {
			wear(context, main, worn);
			load(TopologyTests.hosted(helper, carrier, main, ReactorBlockEntity.class), 1);
		}
		mains.addAll(local);
		return carrier;
	}

	/**
	 * Vaisseau de 100 petits réacteurs d'un lingot (5 × 4 × 5, abîmés à 5 %), dans le vide ; le premier détruit par une arme, après
	 * la chauffe ({@link #warmUp}) et un vaisseau de chauffe de 32 petits réacteurs (4 × 2 × 4, autre couloir) détruit de même : les
	 * tranches de grille d'un vaisseau (destruction de ses réacteurs) passent elles aussi par le compilateur avant la mesure (à
	 * froid, le premier tick de tranches détruisait 93 réacteurs en 22 ms). Au plus {@code maxReactorBlastsPerChain} (64)
	 * détonations, les autres réacteurs en « pschitt » ; tout est fini en au plus 400 ticks, mêmes seuils que la chaîne (95e centile
	 * en lancement strict seulement).
	 */
	@GameTest(environment = PERF_SHIP, skyAccess = true, maxTicks = 900)
	public void shipOfHundredReactorsDoesNotFreeze(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena warm = CollisionCraterGameTests.arena(helper, level, 2, 9, 10, Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(warm);
		Lane lane = Lane.of(helper, 0);
		Lane warmLane = Lane.of(helper, 1);
		List<BlockPos> mains = new ArrayList<>();
		long[] before = {0L, 0L};
		long[] started = {0L};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas) && lane.ready() && warmLane.ready(),
				"chunks pas encore prêts"))
			.thenExecute(() -> {
				warm.build();
				BlastJobs.resetMeasures();
				warmUp(level, warm);
				List<BlockPos> warmMains = new ArrayList<>();
				ShipEntity warmShip = smallReactorShip(helper, warmLane, 4, 2, 4, "reactor-ship-warm-up", warmMains);
				shoot(level, warmShip.gridContext(), warmMains.get(0), owner(level, "ship-warm-up"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions de chauffe en cours"))
			.thenExecute(() -> {
				logCosts("chauffe, à froid (" + WARM_UP + ", vaisseau de 32 × r = 8)", BlastJobs.tickNanos());
				ShipEntity carrier = smallReactorShip(helper, lane, 5, 4, 5, "reactor-ship", mains);
				before[0] = BlastJobs.detonations();
				before[1] = BlastJobs.fizzled();
				started[0] = level.getGameTime();
				BlastJobs.resetMeasures();
				shoot(level, carrier.gridContext(), mains.get(0), costShooter(level, "ship-cost"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosions en cours : " + (BlastJobs.detonations() - before[0]) + " détonation(s)"))
			.thenExecute(() -> {
				try {
					long[] ticks = BlastJobs.tickNanos();
					long detonated = BlastJobs.detonations() - before[0];
					long fizzled = BlastJobs.fizzled() - before[1];
					long elapsed = level.getGameTime() - started[0];
					logCosts("vaisseau de 100 petits réacteurs", ticks);
					SpaceCraft.LOGGER.info("[ReactorBlastCost] vaisseau de 100 réacteurs : {} détonation(s), {} pschitt, fini en {} ticks", detonated, fizzled,
						elapsed);
					helper.assertTrue(detonated <= ConstructionSettings.maxReactorBlastsPerChain, "détonations : " + detonated);
					helper.assertValueEqual(detonated + fizzled, (long) mains.size(), "chaque réacteur détruit explose ou fait « pschitt »");
					helper.assertTrue(elapsed <= 400L, "fini en " + elapsed + " ticks (au plus 400)");
					if (STRICT_COSTS) {
						helper.assertTrue(percentileMs(ticks, 0.95) <= TICK_P95_MS, "95e centile des ticks : " + percentileMs(ticks, 0.95) + " ms");
					}
					assertTickCap(helper, ticks);
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
					lane.release();
					warmLane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Règle {@code spacecraft:reactor_explosions} fausse, chemin du meulage : réacteur de station allumé, 10 lingots, meulé à la main
	 * jusqu'au retrait. Ni avertissement ni explosion ; l'uranium est rendu au meuleur, une seule fois (10 lingots, rien au sol).
	 */
	@GameTest(environment = BLASTS_OFF, maxTicks = 400)
	public void ruleOffGrindReturnsUraniumOnce(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 1);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				ReactorBlockEntity reactor = stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				helper.assertTrue(reactor.isEnabled(), "réacteur allumé");
				helper.assertValueEqual(CrashBlasts.blastRadius(reactor), 0.0F, "règle fausse : pas armé");
				BlockPos face = southCell(ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
				PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, face.south(2), "rule-off-grinder");
				ServerPlayer player = probe.player;
				try {
					grindAway(helper, player, face, main, 2000);
					helper.assertValueEqual(probe.overlayMessages(ARMED_GRIND).size(), 0, "avertissements au meuleur");
					helper.assertValueEqual(ConstructionTests.count(player, ModItems.refined(OreType.URANIUM)), 10, "uranium rendu au meuleur");
				} finally {
					probe.remove(helper);
				}
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.recentNear(center, 2.0) == null, "règle fausse : pas d'explosion au meulage");
					helper.assertValueEqual(uraniumNear(level, center, 8.0), 0, "uranium au sol en plus");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Règle {@code spacecraft:reactor_explosions} fausse : réacteur allumé de 10 lingots détruit par une arme, pas d'explosion, uranium au
	 * sol (sur une dalle, comme {@link #stoppedOrEmptyReactorNeverExplodes}).
	 */
	@GameTest(environment = BLASTS_OFF, maxTicks = 400)
	public void ruleOffNeverExplodes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 0);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		List<BlockPos> floor = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				floor.addAll(stoneFloor(helper, main, 3));
				ReactorBlockEntity reactor = stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				helper.assertValueEqual(CrashBlasts.blastRadius(reactor), 0.0F, "règle fausse : pas armé");
				shootStation(helper, main, owner(level, "rule-off-shooter"));
				helper.assertTrue(gone(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), "réacteur détruit");
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.recentNear(center, 2.0) == null, "pas d'explosion");
					helper.assertValueEqual(uraniumNear(level, center, 8.0), 10, "uranium lâché");
				} finally {
					clear(level, floor);
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Règle {@code spacecraft:volatile_terrain_damage} fausse : réacteur de 10 lingots posé sur une arène de terre, détruit par une arme ;
	 * il explose, l'armure de station voisine est détruite (grille abîmée), le terrain reste intact.
	 */
	@GameTest(environment = TERRAIN_OFF, skyAccess = true, maxTicks = 400)
	public void terrainRuleOffKeepsTerrain(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CollisionCraterGameTests.Arena dirt = CollisionCraterGameTests.arena(helper, level, 0, 9, 10, Blocks.DIRT);
		List<CollisionCraterGameTests.Arena> arenas = List.of(dirt);
		// Boîte du réacteur posée sur le dessus, au centre (coordonnées monde).
		BlockPos main = Footprints.mainAt(ModBlocks.SMALL_REACTOR, new BlockPos(dirt.cx(), dirt.top() + 1, dirt.cz()), ShapeOrientation.NORTH_UP);
		BlockPos armor = new BlockPos(dirt.cx() + 4, dirt.top() + 1, dirt.cz());
		long terrainBefore = BlastJobs.terrainBlocks();
		Vec3 center = localBoxCenter(ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CollisionCraterGameTests.allReady(arenas), "chunks de l'arène pas encore prêts"))
			.thenExecute(() -> {
				dirt.build();
				level.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				worldReactor(level, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				shoot(level, StaticGridManager.get(level).contextAt(main), main, owner(level, "terrain-off-shooter"));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					CollisionCraterGameTests.Crater crater = dirt.measure();
					assertSingleReactorBlast(helper, center, 9.44, "réacteur sur la terre");
					helper.assertValueEqual(crater.removed(), 0, "terrain intact : " + crater);
					helper.assertValueEqual(BlastJobs.terrainBlocks() - terrainBefore, 0L, "blocs de terrain retirés");
					helper.assertTrue(level.getBlockState(armor).isAir(), "l'armure de station voisine est détruite : " + level.getBlockState(armor)
						+ ", " + ConstructionService.read(StaticGridManager.get(level).contextAt(armor), armor) + ", centre " + center);
				} finally {
					CollisionCraterGameTests.releaseAll(arenas);
				}
			})
			.thenSucceed();
	}

	/**
	 * Serveur coopératif (protection active, {@code spacecraft:break_others_property} fausse) : réacteur de station détruit par une arme
	 * d'un responsable sans joueur connecté ; le vaisseau protégé d'un autre propriétaire est épargné, celui du propriétaire du
	 * responsable est abîmé (la protection ne vaut pas contre son propriétaire).
	 */
	@GameTest(environment = COOP, maxTicks = 400)
	public void coopProtectedShipIsSpared(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 0);
		BlockPos main = lane.at(0, 0, 0);
		Shooter shooter = owner(level, "coop-shooter");
		ShipEntity[] ships = new ShipEntity[2];
		float[] before = new float[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				ships[0] = heavyBlockShip(helper, lane.at(9, 0, 0), UUID.randomUUID(), "stranger");
				ships[1] = heavyBlockShip(helper, lane.at(-7, 0, 0), shooter.owner(), "coop-shooter");
			})
			.thenExecuteAfter(2, () -> {
				before[0] = shipIntegrity(ships[0]);
				before[1] = shipIntegrity(ships[1]);
				shootStation(helper, main, shooter);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP), 9.44, "réacteur");
					helper.assertValueEqual(shipIntegrity(ships[0]), before[0], "vaisseau protégé d'un autre épargné");
					helper.assertTrue(shipIntegrity(ships[1]) > 0.0F && shipIntegrity(ships[1]) < before[1] - 1.0F, "vaisseau du même propriétaire abîmé : "
						+ shipIntegrity(ships[1]) + " / " + before[1]);
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue finale (I1), serveur coopératif : TNT sans auteur (distributeur) contre le réacteur de station de Bob (10 lingots,
	 * pré-abîmé). Responsable naturel, sans exception « même propriétaire » : le vaisseau protégé de Bob, à portée du réacteur, n'est
	 * pas abîmé (avec Bob pour responsable, il l'était).
	 */
	@GameTest(environment = COOP, maxTicks = 400)
	public void coopUnattributedTntSparesOwnersShips(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 1);
		BlockPos main = lane.at(0, 0, 0);
		Vec3 center = boxCenter(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP);
		UUID bob = UUID.randomUUID();
		ShipEntity[] ship = {null};
		float[] before = {0.0F};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				ReactorBlockEntity reactor = stationReactor(helper, ModBlocks.SMALL_REACTOR, main, ShapeOrientation.NORTH_UP, 10);
				reactor.setPlacer(bob, "bob");
				ship[0] = heavyBlockShip(helper, lane.at(-7, 0, 0), bob, "bob");
			})
			.thenExecuteAfter(2, () -> {
				before[0] = shipIntegrity(ship[0]);
				BlockPos mainWorld = helper.absolutePos(main);
				wear(StaticGridManager.get(level).contextAt(mainWorld), mainWorld, 50.0F);
				level.explode(null, center.x, center.y + 1.6, center.z, 4.0F, Level.ExplosionInteraction.TNT);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(settled(level), "explosion en cours"))
			.thenExecute(() -> {
				try {
					assertSingleReactorBlast(helper, center, 9.44, "réacteur de Bob sauté par une TNT sans auteur");
					helper.assertValueEqual(shipIntegrity(ship[0]), before[0], "vaisseau protégé de Bob épargné");
				} finally {
					lane.release();
				}
			})
			.thenSucceed();
	}
}
