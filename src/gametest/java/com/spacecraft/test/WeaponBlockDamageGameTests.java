package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.AbstractWeaponBlockEntity;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.Spread;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.VanillaBlockSettings;
import com.spacecraft.combat.VanillaResistance;
import com.spacecraft.combat.WeaponBlasts;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WorldVanillaWear;
import com.spacecraft.combat.WorldVanillaWearStore;
import com.spacecraft.content.VanillaBlastResistance;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Dégâts des armes sur tous les blocs (retour du joueur du 2026-10-21 : « les armes à feu ne font des dégâts que sur les blocs
 * d'armure légère et lourde »). Constat de départ (même tir de 4 balles sur chaque bloc) : dans le monde, les blocs du mod à block
 * entity posés par le propriétaire de l'arme (batterie, réacteur, cargo…) restaient intacts (règle d'alliance appliquée au poseur
 * du bloc), les armures, fenêtres et convoyeurs (sans poseur) étaient abîmés ; tous les blocs vanilla, du monde comme de bord,
 * étaient immunisés. Ici :
 * <ul>
 *   <li>temps de destruction mesurés à la gatling (vraies armes, cadence réelle) par type de bloc, vanilla et du mod ;</li>
 *   <li>tous les blocs du mod, du monde (posés par le propriétaire de l'arme) et de bord, perdent leur intégrité ; paliers,
 *       objets récupérés et contenu des conteneurs ;</li>
 *   <li>blocs vanilla du monde : fissures, usure gardée dans le chunk et réparée en une heure, objets lâchés (contenu d'un coffre
 *       compris), verre sans butin ; blocs incassables et fluides immunisés ;</li>
 *   <li>blocs vanilla de bord : plafond de 180 points sous l'armure légère, fissures, usure jamais réparée qui suit le vaisseau
 *       (sauvegarde, scission, fusion, transfert, assemblage), destruction, contenu lâché, scission ; vaisseau allié épargné ;</li>
 *   <li>protections (mod de protection de test, mode aventure, tireur sans responsable), règle de jeu désactivée ;</li>
 *   <li>missiles : blocs vanilla de la sphère selon leur dureté ; volatils détruits par les armes : explosion (réservoir
 *       d'hydrogène plein, lance-missiles chargé), contenu consommé ;</li>
 *   <li>coût : rafale de 25 balles par tick contre du terrain, plafond de l'usure d'un chunk, sauvegarde d'un vaisseau usé.</li>
 * </ul>
 * Lots isolés ({@code spacecraft-test:weapon_blocks*}) : leurs balles et explosions n'atteignent jamais un autre lot.
 */
public class WeaponBlockDamageGameTests {
	static final String BLOCKS = "spacecraft-test:weapon_blocks";
	private static final String BLOCKS_OFF = "spacecraft-test:weapon_blocks_off";
	private static final String BLOCKS_PERF = "spacecraft-test:weapon_blocks_perf";
	static final String BLOCKS_BLASTS = "spacecraft-test:weapon_blocks_blasts";
	/** Audit 4.B10 (2026-12-05) : armes actives, réglage {@code damage_terrain} vrai (explosion vanilla des missiles). */
	private static final String BLOCKS_TERRAIN = "spacecraft-test:weapon_blocks_terrain";
	/**
	 * Revue M2 : lot seul pour {@link #shipBlocksDoomedDespiteFullWorldQueue}, qui met en file plus de destructions que le budget
	 * d'un tick (partagé par les tests d'un même niveau : {@link #missileBreaksVanillaBlocksByHardness} compte les ticks).
	 */
	private static final String BLOCKS_QUEUE = "spacecraft-test:weapon_blocks_queue";
	private static final BlockDefinitions.WeaponDefinition GATLING = BlockDefinitions.GATLING;
	static final float BULLET = (float) GATLING.blockDamage();

	/** « Mod de protection » de test : positions monde dont la casse est refusée à tout joueur. */
	private static final Set<BlockPos> DENIED = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED.contains(pos));
	}

	// --- Aides --------------------------------------------------------------------------------------------------------------

	/**
	 * Arme du tireur de test : une gatling du monde posée par {@link WeaponGameTests#GUN_OWNER} dans le coin (0, 7, 7) (sa propre
	 * grille n'est jamais touchée).
	 */
	private static WeaponBlockEntity gun(GameTestHelper helper) {
		BlockPos gunPos = new BlockPos(0, 7, 7);
		helper.setBlock(gunPos, ModBlocks.GATLING_GUN.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		WeaponBlockEntity gun = helper.getBlockEntity(gunPos, WeaponBlockEntity.class);
		gun.setPlacer(WeaponGameTests.GUN_OWNER);
		return gun;
	}

	/** Tireur de test sans joueur à la gâchette (propriétaire : {@link WeaponGameTests#GUN_OWNER}). */
	static Shooter shooter(GameTestHelper helper) {
		WeaponBlockEntity gun = gun(helper);
		return Shooter.of(gun.gridContext(), gun, null);
	}

	/** {@code count} balles de {@code definition} tirées vers l'est sur le point monde {@code target}, de 2,6 blocs à l'ouest. */
	private static void shoot(GameTestHelper helper, Shooter shooter, Vec3 target, int count, BlockDefinitions.WeaponDefinition definition) {
		BulletSystem bullets = WeaponService.bullets(helper.getLevel());
		Vec3 from = target.add(-2.6, 0.0, 0.0);
		for (int i = 0; i < count; i++) {
			helper.assertTrue(bullets.add(from, new Vec3(definition.muzzleSpeed(), 0.0, 0.0), definition, shooter), "balle ajoutée");
		}
	}

	/** {@code count} balles de gatling sur le centre du bloc relatif {@code relative}. */
	static void shootBlock(GameTestHelper helper, Shooter shooter, BlockPos relative, int count) {
		shoot(helper, shooter, Vec3.atCenterOf(helper.absolutePos(relative)), count, GATLING);
	}

	/** {@code count} balles de gatling sur le centre du bloc local {@code local} du vaisseau. */
	private static void shootShip(GameTestHelper helper, Shooter shooter, ShipEntity ship, BlockPos local, int count) {
		shoot(helper, shooter, ship.getTransform().toWorld(Vec3.atCenterOf(local)), count, GATLING);
	}

	private static float points(GameTestHelper helper, BlockPos relative) {
		return VanillaBlockDamage.worldPoints(helper.getLevel(), helper.absolutePos(relative));
	}

	private static int stage(GameTestHelper helper, BlockPos relative) {
		return VanillaBlockDamage.worldStage(helper.getLevel(), helper.absolutePos(relative));
	}

	static float integrity(GameTestHelper helper, BlockPos relative) {
		ConstructionState state = ConstructionTests.read(helper, relative);
		return state == null ? -1.0F : state.integrity();
	}

	private static float resistance(Block block) {
		return VanillaResistance.points(VanillaBlastResistance.weaponHardness(block.defaultBlockState(), null, BlockPos.ZERO));
	}

	/** Objets {@code item} au sol autour du bloc relatif {@code relative}. */
	private static int dropped(GameTestHelper helper, BlockPos relative, Item item) {
		return TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(relative)).inflate(2.5), item);
	}

	/** Retire les objets au sol de la zone du test (ils fausseraient les comptes d'un autre test du lot). */
	private static void clearItems(GameTestHelper helper) {
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0))) {
			item.discard();
		}
	}

	// --- Temps de destruction à la gatling --------------------------------------------------------------------------------------

	/** Couloir de mesure : gatling du monde en (1, y, z) vers l'est, cargo de munitions à l'ouest, cible en (5, y, z). */
	private record Lane(Block block, BlockPos gun, BlockPos target) {
	}

	/**
	 * Temps de destruction mesurés avec de vraies gatlings (10 coups/s, 30 points, dispersion comprise) : seize couloirs, du
	 * premier dégât vu à la disparition du bloc ; chaque temps est celui de la courbe de dureté à un coup près (±0,1 s, plus un
	 * tick de mesure). Blocs du mod posés par le propriétaire des gatlings (batterie, réacteur) : abîmés comme les armures (la
	 * règle d'alliance sur le poseur, cause du retour du joueur, est levée). Tableau écrit dans le journal ({@code [WeaponBlocks]}).
	 * Le petit réacteur (2×2×2, dernier couloir, case principale visée) déborde en z = 8 : zone large.
	 */
	@GameTest(environment = BLOCKS, structure = TopologyTests.WIDE, maxTicks = 420)
	public void gatlingBreakTimes(GameTestHelper helper) {
		Block[][] rows = {
			{Blocks.DIRT, Blocks.STONE, Blocks.OAK_PLANKS, Blocks.DEEPSLATE, Blocks.OBSIDIAN, Blocks.GLASS, ModBlocks.LIGHT_ARMOR_BLOCK,
				ModBlocks.HEAVY_ARMOR_BLOCK},
			{Blocks.CHEST, Blocks.IRON_BLOCK, Blocks.COBBLESTONE, Blocks.NETHERRACK, Blocks.END_STONE, Blocks.GRASS_BLOCK, ModBlocks.BATTERY,
				ModBlocks.SMALL_REACTOR}};
		int[] ys = {1, 4};
		List<Lane> lanes = new ArrayList<>();
		List<WeaponBlockEntity> guns = new ArrayList<>();
		for (int r = 0; r < rows.length; r++) {
			for (int z = 0; z < 8; z++) {
				Block block = rows[r][z];
				BlockPos gunPos = new BlockPos(1, ys[r], z);
				BlockPos target = new BlockPos(5, ys[r], z);
				helper.setBlock(gunPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
				helper.setBlock(gunPos, ModBlocks.GATLING_GUN.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
				helper.getBlockEntity(gunPos.west(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 3));
				WeaponBlockEntity gun = helper.getBlockEntity(gunPos, WeaponBlockEntity.class);
				gun.setPlacer(WeaponGameTests.GUN_OWNER);
				helper.setBlock(target, block);
				if (helper.getLevel().getBlockEntity(helper.absolutePos(target)) instanceof SEBlockEntity blockEntity) {
					// Posé par le même joueur que les gatlings : le cas du retour du joueur.
					blockEntity.setPlacer(WeaponGameTests.GUN_OWNER);
				}
				lanes.add(new Lane(block, gunPos, target));
				guns.add(gun);
			}
		}
		int n = lanes.size();
		long[] first = new long[n];
		long[] gone = new long[n];
		long[] shotsAtFirst = new long[n];
		long[] shotsAtGone = new long[n];
		Arrays.fill(first, -1L);
		Arrays.fill(gone, -1L);
		helper.runAfterDelay(12, () -> guns.forEach(gun -> gun.setContinuous(true)));
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			for (int i = 0; i < n; i++) {
				Lane lane = lanes.get(i);
				if (gone[i] >= 0) {
					continue;
				}
				BlockState state = helper.getBlockState(lane.target());
				boolean modBlock = ConstructionDefinitions.get(lane.block()) != null;
				if (!state.is(lane.block())) {
					gone[i] = tick;
					shotsAtGone[i] = guns.get(i).shotsFired();
					guns.get(i).setContinuous(false);
					continue;
				}
				boolean hit = modBlock ? integrity(helper, lane.target()) < ConstructionDefinitions.get(lane.block()).maxIntegrity() - 0.01F
					: points(helper, lane.target()) > 0.0F;
				if (first[i] < 0 && hit) {
					first[i] = tick;
					shotsAtFirst[i] = guns.get(i).shotsFired();
				}
			}
		});
		helper.succeedWhen(() -> {
			for (int i = 0; i < n; i++) {
				helper.assertTrue(gone[i] >= 0, "bloc détruit : " + lanes.get(i).block());
			}
			StringBuilder table = new StringBuilder();
			for (int i = 0; i < n; i++) {
				Lane lane = lanes.get(i);
				var def = ConstructionDefinitions.get(lane.block());
				float resistance = def != null ? def.maxIntegrity() : resistance(lane.block());
				int bullets = VanillaResistance.shotsToBreak(resistance, BULLET);
				double expected = (bullets - 1) * GATLING.cooldownTicks() / 20.0;
				double measured = (gone[i] - first[i]) / 20.0;
				table.append(String.format(Locale.ROOT, "%n  %-22s %6.0f points %4d balles  attendu %5.2f s  mesuré %5.2f s (%d coups tirés)",
					name(lane.block()), resistance, bullets, expected, measured, shotsAtGone[i] - shotsAtFirst[i] + 1));
				helper.assertTrue(Math.abs(measured - expected) <= 0.16, name(lane.block()) + " : " + measured + " s, attendu " + expected
					+ " s");
			}
			SpaceCraft.LOGGER.info("[WeaponBlocks] Gatling (30 points, 10 coups/s), du premier dégât à la destruction :{}", table);
			// Tourelle : mêmes balles que la gatling fixe (même tableau).
			helper.assertValueEqual(BlockDefinitions.GATLING_TURRET.blockDamage(), GATLING.blockDamage(), "balles de la tourelle");
			helper.assertValueEqual(BlockDefinitions.GATLING_TURRET.cooldownTicks(), GATLING.cooldownTicks(), "cadence de la tourelle");
			clearItems(helper);
		});
	}

	/** Identifiant d'un bloc (journal). */
	private static String name(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).toString();
	}

	// --- Blocs du mod ---------------------------------------------------------------------------------------------------------

	/**
	 * Tous les blocs du mod prennent les balles selon leur intégrité, comme dans SE (l'assembleur, la raffinerie et les propulseurs
	 * atmosphérique et ionique, de plusieurs cases, sont remplacés ici par le kit de survie, le propulseur à hydrogène et le bloc de
	 * fusion : la rangée serrée n'a pas leur place ; leurs dégâts sont éprouvés par {@link #bulletOnASecondaryCellHitsTheBlockOnce},
	 * {@link #bulletOnARefineryCellHitsTheBlockOnce} et {@code ThrusterChecks#bulletOnTheFrontCell}). Le propulseur à hydrogène, 1×1×2
	 * lui aussi, est posé tuyère en haut : sa case avant, au-dessus de la rangée, est libre (tuyère au nord, elle tombait sur le kit de
	 * survie et l'empreinte restait incomplète) ; la balle touche sa case principale, dans la rangée. Le petit réacteur (2×2×2) est au
	 * bout de la rangée du bas, case principale visée, et déborde en z = 8 (zone large) ; à bord, il est le dernier de la file. Seize
	 * blocs fonctionnels du monde posés par le propriétaire du tireur (la règle d'alliance sur le poseur ne les épargne plus) et
	 * quatre blocs d'un vaisseau sans propriétaire reçoivent 3 balles (90 points) : intégrité − 90 et palier abîmé (le tube de convoyeur, 60 points, est
	 * détruit et lâche ses objets récupérés) ; un cargo plein détruit lâche son contenu.
	 */
	@GameTest(environment = BLOCKS, structure = TopologyTests.WIDE, maxTicks = 40)
	public void allModBlocksTakeBulletDamage(GameTestHelper helper) {
		Block[] world = {ModBlocks.BATTERY, ModBlocks.HYDROGEN_TANK, ModBlocks.COCKPIT, ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.WINDOW_BLOCK,
			ModBlocks.MERGE_BLOCK, ModBlocks.GYROSCOPE, ModBlocks.SMALL_REACTOR, ModBlocks.OXYGEN_TANK, ModBlocks.SURVIVAL_KIT,
			ModBlocks.HYDROGEN_THRUSTER, ModBlocks.ANTENNA, ModBlocks.MISSILE_LAUNCHER, ModBlocks.MEDICAL_ROOM, ModBlocks.SHIP_DRILL, ModBlocks.CONVEYOR_TUBE};
		Shooter shooter = shooter(helper);
		List<BlockPos> targets = new ArrayList<>();
		for (int i = 0; i < world.length; i++) {
			BlockPos pos = new BlockPos(5, 1 + 2 * (i / 8), i % 8);
			if (world[i] == ModBlocks.HYDROGEN_THRUSTER) {
				helper.setBlock(pos, FootprintThrusters.state(world[i], Direction.UP));
				ThrusterChecks.assertWhole(helper, world[i], pos, FootprintThrusters.orientation(Direction.UP), BuildStage.COMPLETE,
					"propulseur à hydrogène entier");
			} else if (world[i] == ModBlocks.SMALL_REACTOR) {
				Footprints.place(helper, world[i], pos, ShapeOrientation.NORTH_UP);
			} else if (world[i] == ModBlocks.COCKPIT) {
				// Poste de 6 cases tourné vers l'est : nez, masse arrière et verrière hors de la rangée, de part et d'autre et au-dessus
				// du siège visé.
				Cockpits.place(helper, pos, Direction.EAST);
			} else {
				helper.setBlock(pos, world[i]);
			}
			if (helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof SEBlockEntity blockEntity) {
				blockEntity.setPlacer(WeaponGameTests.GUN_OWNER);
			}
			targets.add(pos);
		}
		BlockPos cargoPos = new BlockPos(3, 5, 1);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setPlacer(WeaponGameTests.GUN_OWNER);
		cargo.setItem(0, new ItemStack(Items.DIAMOND, 7));
		Block[] aboard = {ModBlocks.BATTERY, ModBlocks.COCKPIT, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.SMALL_REACTOR};
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int k = 0; k < aboard.length; k++) {
			if (aboard[k] == ModBlocks.SMALL_REACTOR) {
				// Réacteur entier (2×2×2, case principale (0, 0, k)), au bout de la file.
				Footprints.put(storage, aboard[k], new BlockPos(0, 0, k), ShapeOrientation.NORTH_UP);
			} else if (aboard[k] == ModBlocks.COCKPIT) {
				// Poste entier tourné vers l'est (siège en (0, 0, k) visé, le reste hors de la file).
				Cockpits.put(storage, new BlockPos(0, 0, k), Direction.EAST);
			} else {
				storage.setBlockState(new BlockPos(0, 0, k), aboard[k].defaultBlockState());
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 6, 2));
		helper.runAfterDelay(2, () -> {
			targets.forEach(pos -> shootBlock(helper, shooter, pos, 3));
			for (int k = 0; k < aboard.length; k++) {
				shootShip(helper, shooter, ship, new BlockPos(0, 0, k), 3);
			}
			shootBlock(helper, shooter, cargoPos, 6);
		});
		helper.runAfterDelay(5, () -> {
			for (int i = 0; i < world.length; i++) {
				BlockPos pos = targets.get(i);
				float max = ConstructionDefinitions.get(world[i]).maxIntegrity();
				if (max <= 3 * BULLET) {
					helper.assertTrue(helper.getBlockState(pos).isAir(), world[i] + " détruit");
					continue;
				}
				helper.assertTrue(Math.abs(integrity(helper, pos) - (max - 3 * BULLET)) < 0.05F, world[i] + " : " + integrity(helper, pos)
					+ " points, attendu " + (max - 3 * BULLET));
				helper.assertTrue(!BuildStage.isComplete(helper.getBlockState(pos)), world[i] + " : palier abîmé");
			}
			helper.assertTrue(dropped(helper, targets.get(15), ModItems.SMALL_STEEL_TUBE) + dropped(helper, targets.get(15), ModItems.INTERIOR_PLATE)
				+ dropped(helper, targets.get(15), ModItems.CONSTRUCTION_COMPONENT) <= 3, "récupération bornée aux unités montées");
			for (int k = 0; k < aboard.length; k++) {
				BlockPos local = new BlockPos(0, 0, k);
				float max = ConstructionDefinitions.get(aboard[k]).maxIntegrity();
				ConstructionState state = ConstructionService.read(ship.gridContext(), local);
				helper.assertTrue(state != null && Math.abs(state.integrity() - (max - 3 * BULLET)) < 0.05F, "à bord, " + aboard[k] + " : "
					+ (state == null ? "-" : state.integrity()));
			}
			helper.assertTrue(helper.getBlockState(cargoPos).isAir(), "cargo détruit (166 points, 6 balles)");
			helper.assertValueEqual(dropped(helper, cargoPos, Items.DIAMOND), 7, "contenu du cargo lâché");
			ship.discard();
			clearItems(helper);
			helper.succeed();
		});
	}

	/**
	 * Bloc de plusieurs cases (MULTICELL_DESIGN, relecture) : trois balles sur la cellule de l'assembleur (case secondaire) ; les dégâts
	 * sont comptés une fois, sur l'entrée de la tête (case principale) ; les deux cases passent abîmées, la cellule n'a pas d'entrée.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void bulletOnASecondaryCellHitsTheBlockOnce(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		BlockPos head = new BlockPos(4, 3, 3);
		BlockPos cell = head.south();
		helper.setBlock(head, ((com.spacecraft.content.block.machine.MultiCellMachineBlock) ModBlocks.ASSEMBLER)
			.mainState(ShapeOrientation.NORTH_UP));
		helper.getBlockEntity(head, SEBlockEntity.class).setPlacer(WeaponGameTests.GUN_OWNER);
		helper.assertTrue(helper.getBlockState(cell).is(ModBlocks.ASSEMBLER), "cellule de l'assembleur absente");
		float max = ConstructionDefinitions.get(ModBlocks.ASSEMBLER).maxIntegrity();
		helper.runAfterDelay(2, () -> shootBlock(helper, shooter, cell, 3));
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(Math.abs(integrity(helper, head) - (max - 3 * BULLET)) < 0.05F, "intégrité de l'assembleur : " + integrity(helper, head)
				+ ", attendu " + (max - 3 * BULLET));
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null, "entrée sur la cellule");
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(head)), BuildStage.of(helper.getBlockState(cell)), "paliers des deux cases");
			helper.assertTrue(!BuildStage.isComplete(helper.getBlockState(head)), "assembleur intact");
			helper.succeed();
		});
	}

	/**
	 * Raffinerie de 2×4×2 cases (fiche 02) : trois balles sur la case de la trémie (0,3,1), au sommet de la tour ; les dégâts sont
	 * comptés une fois, sur l'entrée de la case principale ; les 16 cases passent abîmées et aucune autre n'a d'entrée.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void bulletOnARefineryCellHitsTheBlockOnce(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		var orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = RefineryMultiCellGameTests.mainFor(new BlockPos(4, 1, 3), orientation);
		helper.setBlock(main, RefineryMultiCellGameTests.block().mainState(orientation));
		helper.getBlockEntity(main, SEBlockEntity.class).setPlacer(WeaponGameTests.GUN_OWNER);
		var footprint = RefineryMultiCellGameTests.footprint();
		BlockPos hopper = footprint.cell(main, orientation, footprint.part(0, 3, 1));
		helper.assertTrue(helper.getBlockState(hopper).is(ModBlocks.REFINERY), "case de la trémie absente");
		float max = ConstructionDefinitions.get(ModBlocks.REFINERY).maxIntegrity();
		helper.runAfterDelay(2, () -> shootBlock(helper, shooter, hopper, 3));
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(Math.abs(integrity(helper, main) - (max - 3 * BULLET)) < 0.05F, "intégrité de la raffinerie : " + integrity(helper, main)
				+ ", attendu " + (max - 3 * BULLET));
			for (int part = 0; part < footprint.parts(); part++) {
				BlockPos cell = footprint.cell(main, orientation, part);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), BuildStage.of(helper.getBlockState(main)), "palier de la case " + part);
				helper.assertTrue(cell.equals(main) || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null,
					"entrée sur la case " + part);
			}
			helper.assertTrue(!BuildStage.isComplete(helper.getBlockState(main)), "raffinerie intacte");
			helper.succeed();
		});
	}

	// --- Blocs vanilla du monde ----------------------------------------------------------------------------------------------

	/**
	 * Pierre du monde : 4 balles (120 points sur 255) → fissure à l'étape 4, toujours là 100 ticks plus tard (la réparation, d'une
	 * heure, n'a retiré qu'une fraction de point). Temps écoulé simulé ({@link VanillaBlockDamage#backdateWorldWear}) : à mi-chemin de
	 * sa réparation, la moitié de l'usure (étape 2) ; au bout, plus rien, et l'entrée part au nettoyage du chunk. Terre détruite
	 * (3 balles) : terre au sol ; coffre (15 balles) : coffre et contenu au sol ; verre (2 balles) : rien.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 200)
	public void vanillaWorldBlocksCrackHealSlowlyAndDrop(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		BlockPos stone = new BlockPos(5, 2, 1);
		BlockPos dirt = new BlockPos(5, 2, 3);
		BlockPos chest = new BlockPos(5, 2, 5);
		BlockPos glass = new BlockPos(5, 4, 3);
		helper.setBlock(stone, Blocks.STONE);
		helper.setBlock(dirt, Blocks.DIRT);
		helper.setBlock(chest, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.WEST));
		helper.setBlock(glass, Blocks.GLASS);
		helper.getBlockEntity(chest, ChestBlockEntity.class).setItem(3, new ItemStack(Items.EMERALD, 5));
		BlockPos stoneAt = helper.absolutePos(stone);
		helper.assertValueEqual(points(helper, stone), 0.0F, "pierre neuve");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				shootBlock(helper, shooter, stone, 4);
				shootBlock(helper, shooter, dirt, 2);
				shootBlock(helper, shooter, chest, 14);
				shootBlock(helper, shooter, glass, 2);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(Math.abs(points(helper, stone) - 4 * BULLET) < 0.01F, "pierre : 120 points cumulés : " + points(helper, stone));
				helper.assertValueEqual(stage(helper, stone), 4, "fissure de la pierre (120 / 255)");
				helper.assertValueEqual(stage(helper, dirt), 7, "fissure de la terre (60 / 85)");
				helper.assertBlockPresent(Blocks.DIRT, dirt);
				helper.assertBlockPresent(Blocks.CHEST, chest);
				helper.assertTrue(helper.getBlockState(glass).isAir(), "verre brisé (2 balles)");
				shootBlock(helper, shooter, dirt, 1);
				shootBlock(helper, shooter, chest, 1);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(helper.getBlockState(dirt).isAir(), "terre détruite à la 3e balle");
				helper.assertTrue(helper.getBlockState(chest).isAir(), "coffre détruit à la 15e balle (425 points)");
				helper.assertValueEqual(dropped(helper, dirt, Items.DIRT), 1, "terre lâchée");
				helper.assertValueEqual(dropped(helper, chest, Items.CHEST), 1, "coffre lâché");
				helper.assertValueEqual(dropped(helper, chest, Items.EMERALD), 5, "contenu du coffre lâché");
				helper.assertValueEqual(dropped(helper, glass, Items.GLASS), 0, "verre sans butin (comme un minage sans toucher de soie)");
				helper.assertValueEqual(stage(helper, dirt), -1, "fissure de la terre effacée");
			})
			.thenExecuteAfter(100, () -> {
				helper.assertValueEqual(stage(helper, stone), 4, "fissure gardée 100 ticks plus tard");
				helper.assertTrue(points(helper, stone) > 4 * BULLET - 0.5F, "réparation d'une heure : moins d'un demi-point en 100 ticks : "
					+ points(helper, stone));
				// Temps simulé : la moitié de la durée qu'il faut pour réparer cette usure.
				float worn = WorldVanillaWearStore.effective(level, stoneAt);
				helper.assertTrue(VanillaBlockDamage.backdateWorldWear(level, stoneAt, Math.round(VanillaBlockSettings.worldRecoveryTicks() * worn / 2.0)),
					"usure gardée dans le chunk");
				helper.assertTrue(Math.abs(points(helper, stone) - 2 * BULLET) < 1.0F, "à mi-chemin : moitié de l'usure : " + points(helper, stone));
				helper.assertValueEqual(stage(helper, stone), 2, "fissure à mi-chemin (60 / 255)");
				helper.assertTrue(VanillaBlockDamage.backdateWorldWear(level, stoneAt, VanillaBlockSettings.worldRecoveryTicks()), "usure encore gardée");
				helper.assertValueEqual(points(helper, stone), 0.0F, "pierre réparée");
				helper.assertValueEqual(stage(helper, stone), -1, "plus de fissure");
				WorldVanillaWearStore.prune(level, level.getChunkAt(stoneAt));
				helper.assertTrue(!VanillaBlockDamage.backdateWorldWear(level, stoneAt, 0L), "entrée retirée au nettoyage du chunk");
				helper.assertBlockPresent(Blocks.STONE, stone);
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Usure du monde dans l'attachement de chunk {@code spacecraft:vanilla_wear} : présente après un coup (fraction, tick du coup),
	 * aller-retour du codec (NBT du chunk) identique ; un autre état du même bloc (escalier tourné) la garde ; un autre bloc la retire,
	 * et le bloc reposé est neuf.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void worldWearPersistsInChunkAttachment(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		BlockPos stone = new BlockPos(5, 2, 2);
		BlockPos stairs = new BlockPos(5, 2, 5);
		BlockState northStairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH);
		helper.setBlock(stone, Blocks.STONE);
		helper.setBlock(stairs, northStairs);
		BlockPos stoneAt = helper.absolutePos(stone);
		BlockPos stairsAt = helper.absolutePos(stairs);
		helper.runAfterDelay(2, () -> {
			helper.assertValueEqual(WorldVanillaWearStore.effective(level, stoneAt), 0.0F, "pierre neuve");
			VanillaBlockDamage.damageWorld(level, stoneAt, level.getBlockState(stoneAt), 3 * BULLET, shooter);
			VanillaBlockDamage.damageWorld(level, stairsAt, level.getBlockState(stairsAt), BULLET, shooter);
			LevelChunk chunk = level.getChunkAt(stoneAt);
			helper.assertTrue(chunk.hasAttached(ModAttachments.CHUNK_VANILLA_WEAR), "attachement du chunk présent");
			WorldVanillaWear wear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
			WorldVanillaWear.Entry entry = wear.get(stoneAt.asLong());
			helper.assertTrue(entry != null && Math.abs(entry.fraction() - 3 * BULLET / 255.0F) < 1.0e-4F && entry.lastHit() == level.getGameTime(),
				"entrée de la pierre : " + entry);
			Tag tag = WorldVanillaWear.CODEC.encodeStart(NbtOps.INSTANCE, wear).getOrThrow();
			WorldVanillaWear read = WorldVanillaWear.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
			helper.assertValueEqual(read.get(stoneAt.asLong()), entry, "aller-retour du codec");
			helper.assertValueEqual(read.snapshot(), wear.snapshot(), "aller-retour du codec, chunk entier");
			float stairsWear = WorldVanillaWearStore.effective(level, stairsAt);
			helper.assertTrue(stairsWear > 0.0F, "escalier usé");
			level.setBlock(stairsAt, northStairs.setValue(StairBlock.FACING, Direction.SOUTH), Block.UPDATE_ALL);
			helper.assertValueEqual(WorldVanillaWearStore.effective(level, stairsAt), stairsWear, "escalier tourné (même bloc) : usure gardée");
			helper.setBlock(stone, Blocks.DIRT);
			helper.assertValueEqual(WorldVanillaWearStore.effective(level, stoneAt), 0.0F, "autre bloc : usure retirée");
			helper.assertTrue(!VanillaBlockDamage.backdateWorldWear(level, stoneAt, 0L), "autre bloc : entrée retirée");
			helper.setBlock(stone, Blocks.STONE);
			helper.assertValueEqual(points(helper, stone), 0.0F, "pierre reposée : neuve");
			helper.setBlock(stairs, Blocks.AIR);
			helper.assertValueEqual(WorldVanillaWearStore.effective(level, stairsAt), 0.0F, "escalier retiré : usure retirée");
			helper.succeed();
		});
	}

	/** Chunks déchargés ({@link ChunkPos#pack}), notés par un écouteur posé une seule fois (déchargement réel, après la sauvegarde). */
	private static final Set<Long> UNLOADED = ConcurrentHashMap.newKeySet();
	private static boolean listeningUnloads;

	private static void listenUnloads() {
		if (!listeningUnloads) {
			listeningUnloads = true;
			ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> UNLOADED.add(chunk.getPos().pack()));
		}
	}

	/**
	 * Revue du chantier, M9, M5 et M4 : l'usure suit le chunk sur le disque, avec un vrai déchargement (chunk lointain chargé par un
	 * ticket forcé, puis libéré, jusqu'à l'événement de déchargement) et un vrai rechargement. Au déchargement, avant la sauvegarde,
	 * l'entrée entièrement réparée est élaguée (M5) ; une entrée hors du chunk est retirée et un dernier coup daté du futur est ramené
	 * au présent (M4 : sinon le bloc ne se réparerait jamais). L'usure encore présente est relue telle quelle.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 400)
	public void worldWearSurvivesRealChunkReload(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		ChunkPos far = new ChunkPos(home.x() + 96, home.z() + 32);
		int y = helper.absolutePos(BlockPos.ZERO).getY() + 2;
		BlockPos stone = far.getBlockAt(5, y, 7);
		BlockPos future = stone.east();
		BlockPos healed = stone.south();
		BlockPos foreign = stone.offset(64, 0, 0);
		listenUnloads();
		UNLOADED.remove(far.pack());
		level.setChunkForced(far.x(), far.z(), true);
		LevelChunk chunk = level.getChunk(far.x(), far.z());
		for (BlockPos pos : List.of(stone, future, healed)) {
			level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
		long written = level.getGameTime();
		WorldVanillaWearStore.put(level, stone, 0.4F, written);
		WorldVanillaWearStore.put(level, healed, 0.5F, written);
		helper.assertTrue(WorldVanillaWearStore.backdate(level, healed, 10_000_000L), "entrée à vieillir absente");
		WorldVanillaWear wear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		helper.assertTrue(wear != null && wear.get(healed.asLong()) != null, "entrée réparée absente avant le déchargement");
		long recovery = VanillaBlockSettings.worldRecoveryTicks();
		wear.put(future.asLong(), 0.3F, written + 1_000_000L, written, WeaponSettings.blockRecoveryDelayTicks, recovery, Integer.MAX_VALUE);
		wear.put(foreign.asLong(), 0.2F, written, written, WeaponSettings.blockRecoveryDelayTicks, recovery, Integer.MAX_VALUE);
		chunk.markUnsaved();
		helper.startSequence()
			.thenExecuteAfter(2, () -> level.setChunkForced(far.x(), far.z(), false))
			.thenWaitUntil(() -> helper.assertTrue(UNLOADED.contains(far.pack()), "chunk lointain encore chargé"))
			.thenExecute(() -> {
				WorldVanillaWear unloaded = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
				helper.assertTrue(unloaded != null && unloaded.get(stone.asLong()) != null, "usure de la pierre perdue au déchargement");
				helper.assertTrue(unloaded.get(healed.asLong()) == null, "entrée réparée sauvegardée (non élaguée au déchargement)");
				LevelChunk reloaded = level.getChunk(far.x(), far.z());
				try {
					helper.assertTrue(reloaded != chunk, "chunk rechargé sans déchargement");
					WorldVanillaWear read = reloaded.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
					helper.assertTrue(read != null, "usure perdue au rechargement");
					WorldVanillaWear.Entry entry = read.get(stone.asLong());
					helper.assertTrue(entry != null && Math.abs(entry.fraction() - 0.4F) < 1.0e-6F && entry.lastHit() == written,
						"usure de la pierre relue : " + entry);
					helper.assertTrue(read.get(healed.asLong()) == null, "entrée réparée relue");
					helper.assertTrue(read.get(foreign.asLong()) == null, "entrée hors du chunk gardée");
					WorldVanillaWear.Entry late = read.get(future.asLong());
					helper.assertTrue(late != null && late.lastHit() <= level.getGameTime(), "dernier coup du futur gardé tel quel : " + late);
				} finally {
					for (BlockPos pos : List.of(stone, future, healed)) {
						level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du chantier, M1 : la fissure d'un bloc du monde est renvoyée quand son <b>dernier envoi</b> date de 300 ticks (le client
	 * vanilla l'efface à 400), même si le bloc est touché sans relâche à une étape constante : avant, seul l'écart entre deux coups
	 * comptait, et un tir lent mais continu laissait la fissure disparaître chez le client.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 420)
	public void worldCrackRefreshedFromLastSend(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		BlockPos stone = new BlockPos(3, 2, 3);
		helper.setBlock(stone, Blocks.STONE);
		BlockPos at = helper.absolutePos(stone);
		long[] sent = {Long.MIN_VALUE};
		int[] resent = {0};
		GameTestSequence sequence = helper.startSequence().thenExecuteAfter(2, () -> {
			VanillaBlockDamage.damageWorld(level, at, Blocks.STONE.defaultBlockState(), 0.1F, shooter);
			sent[0] = level.getGameTime();
			helper.assertValueEqual(VanillaBlockDamage.worldCrackSentTick(level, at), sent[0], "premier envoi");
		});
		for (int hit = 1; hit <= 16; hit++) {
			int index = hit;
			sequence.thenExecuteAfter(20, () -> {
				VanillaBlockDamage.damageWorld(level, at, Blocks.STONE.defaultBlockState(), 0.1F, shooter);
				helper.assertValueEqual(VanillaBlockDamage.worldStage(level, at), 0, "étape constante");
				long now = level.getGameTime();
				long elapsed = now - sent[0];
				if (elapsed >= 300L) {
					sent[0] = now;
					resent[0]++;
				}
				helper.assertValueEqual(VanillaBlockDamage.worldCrackSentTick(level, at), sent[0],
					"coup " + index + " (" + elapsed + " ticks après le dernier envoi)");
			});
		}
		sequence.thenExecute(() -> helper.assertValueEqual(resent[0], 1, "un renvoi en 320 ticks de tir continu"));
		sequence.thenExecute(() -> helper.setBlock(stone, Blocks.AIR))
			.thenExecute(() -> helper.assertValueEqual(VanillaBlockDamage.worldCrackSentTick(level, at), Long.MIN_VALUE,
				"bloc retiré : envoi oublié"))
			.thenSucceed();
	}

	/**
	 * Revue du chantier, M2 : un bloc de bord usé à fond est mis en file même quand la file des blocs du monde est pleine (plafonds
	 * séparés), et il cède au premier tick, avant les 20 pierres du monde mises en file avant lui (vaisseaux d'abord ; 16 destructions
	 * par tick).
	 */
	@GameTest(environment = BLOCKS_QUEUE, maxTicks = 20)
	public void shipBlocksDoomedDespiteFullWorldQueue(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		List<BlockPos> stones = new ArrayList<>();
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 4; z++) {
				BlockPos pos = new BlockPos(x, 2, z);
				helper.setBlock(pos, Blocks.STONE);
				stones.add(pos);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 6, 3));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				for (BlockPos stone : stones) {
					VanillaBlockDamage.damageWorld(level, helper.absolutePos(stone), Blocks.STONE.defaultBlockState(), 1.0e6F, shooter);
				}
				int saved = WeaponSettings.maxDamagedBlocks;
				// Synchrone : aucun autre test ne s'exécute avant la remise du plafond.
				WeaponSettings.maxDamagedBlocks = Math.max(1, VanillaBlockDamage.tracked(level));
				try {
					VanillaBlockDamage.damageShip(level, ship, BlockPos.ZERO, ship.getBlockState(BlockPos.ZERO), 1.0e6F, shooter);
				} finally {
					WeaponSettings.maxDamagedBlocks = saved;
				}
				helper.assertValueEqual(VanillaBlockDamage.tracked(level, ship), 1, "bloc de bord mis en file malgré la file du monde pleine");
			})
			.thenExecuteAfter(1, () -> helper.assertTrue(ship.getBlockState(BlockPos.ZERO).isAir(),
				"le bloc de bord n'a pas cédé avant les pierres du monde"))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Blocs incassables et fluides immunisés : 40 balles chacun sur bedrock, barrière, cadre de portail de l'End, bloc de
	 * commande et ardoise renforcée : aucun dégât gardé ; l'eau et la lave sont hors de portée, l'eau laisse passer les balles (la
	 * pierre derrière est touchée).
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void unbreakableBlocksAndFluidsImmune(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		Block[] immune = {Blocks.BEDROCK, Blocks.BARRIER, Blocks.END_PORTAL_FRAME, Blocks.COMMAND_BLOCK, Blocks.REINFORCED_DEEPSLATE};
		List<BlockPos> targets = new ArrayList<>();
		for (int i = 0; i < immune.length; i++) {
			BlockPos pos = new BlockPos(5, 1, i);
			helper.setBlock(pos, immune[i]);
			targets.add(pos);
		}
		BlockPos water = new BlockPos(4, 4, 2);
		BlockPos behind = new BlockPos(5, 4, 2);
		helper.setBlock(water, Blocks.WATER);
		helper.setBlock(behind, Blocks.STONE);
		helper.runAfterDelay(2, () -> {
			targets.forEach(pos -> shootBlock(helper, shooter, pos, 40));
			shoot(helper, shooter, Vec3.atCenterOf(helper.absolutePos(behind)).add(-1.0, 0.0, 0.0), 2, GATLING);
		});
		helper.runAfterDelay(4, () -> {
			for (int i = 0; i < immune.length; i++) {
				helper.assertBlockPresent(immune[i], targets.get(i));
				helper.assertTrue(points(helper, targets.get(i)) == 0.0F && stage(helper, targets.get(i)) < 0, "aucun dégât : " + immune[i]);
				helper.assertTrue(VanillaBlockDamage.immune(immune[i].defaultBlockState(), helper.getLevel(), helper.absolutePos(targets.get(i))),
					"immunisé : " + immune[i]);
			}
			helper.assertTrue(VanillaBlockDamage.immune(Blocks.WATER.defaultBlockState(), helper.getLevel(), helper.absolutePos(water)), "eau");
			helper.assertTrue(VanillaBlockDamage.immune(Blocks.LAVA.defaultBlockState(), helper.getLevel(), helper.absolutePos(water)), "lave");
			helper.assertTrue(Math.abs(points(helper, behind) - 2 * BULLET) < 0.01F, "les balles traversent l'eau : pierre touchée");
			helper.assertBlockPresent(Blocks.WATER, water);
			helper.succeed();
		});
	}

	// --- Blocs vanilla de bord ---------------------------------------------------------------------------------------------

	/** Le vaisseau (lui-même ou l'un de ses morceaux de scission, mêmes positions locales) qui porte un bloc en {@code local}. */
	private static ShipEntity holder(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		if (!ship.getBlockState(local).isAir()) {
			return ship;
		}
		for (ShipEntity child : TopologyTests.children(helper, ship)) {
			if (!child.getBlockState(local).isAir()) {
				return child;
			}
		}
		throw helper.assertionException("aucun morceau ne porte de bloc en " + local.toShortString());
	}

	/**
	 * Blocs vanilla à bord d'un vaisseau sans propriétaire : pierre (4 balles, 120 points sur les 180 du plafond à bord) fissurée à
	 * l'étape 6, identique 200 ticks plus tard (aucune réparation à bord) ; coffre central (15 balles) détruit, coffre et contenu
	 * lâchés, vaisseau scindé en deux ; un vaisseau du même propriétaire que le tireur (pas de tir ami) reste intact ; aucune
	 * destruction en attente pour ces vaisseaux.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 300)
	public void shipVanillaBlocksTakeDamage(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), Blocks.CHEST.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 2), Blocks.STONE.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 2, 2));
		ShipBlockStorage allyStorage = new ShipBlockStorage();
		allyStorage.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
		ShipEntity ally = TopologyTests.spawn(helper, allyStorage, new BlockPos(5, 5, 6));
		ally.setOwner(WeaponGameTests.GUN_OWNER, "proprietaire");
		ServerLevel level = helper.getLevel();
		helper.assertValueEqual(VanillaBlockDamage.shipResistance(Blocks.STONE.defaultBlockState(), new ShipBlockGetter(storage), BlockPos.ZERO), 180.0F,
			"pierre à bord : plafond de 180 points");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				// Contenu du coffre de bord (block entity inerte, NBT dans le stockage du vaisseau).
				var chest = (ChestBlockEntity) ship.blockEntityAt(new BlockPos(0, 0, 1));
				chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 4));
				ship.storeInertBlockEntity(chest);
				shootShip(helper, shooter, ship, new BlockPos(0, 0, 0), 4);
				shootShip(helper, shooter, ship, new BlockPos(0, 0, 1), 15);
				shootShip(helper, shooter, ally, BlockPos.ZERO, 20);
			})
			.thenExecuteAfter(3, () -> {
				ShipEntity worn = holder(helper, ship, BlockPos.ZERO);
				helper.assertTrue(Math.abs(VanillaBlockDamage.shipPoints(level, worn, BlockPos.ZERO) - 4 * BULLET) < 0.01F, "pierre de bord : 120 points");
				helper.assertValueEqual(VanillaBlockDamage.shipStage(level, worn, BlockPos.ZERO), 6, "fissure de bord (120 / 180 : étape 6)");
				helper.assertTrue(ship.getBlockState(new BlockPos(0, 0, 1)).isAir(), "coffre de bord détruit");
				AABB around = ship.getBoundingBox().inflate(3.0);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.CHEST), 1, "coffre lâché");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.GOLD_INGOT), 4, "contenu du coffre de bord lâché");
				helper.assertValueEqual(VanillaBlockDamage.shipPoints(level, ally, BlockPos.ZERO), 0.0F, "vaisseau allié intact (pas de tir ami)");
				helper.assertValueEqual(VanillaBlockDamage.tracked(level, ship), 0, "coffre détruit : plus rien en attente");
			})
			.thenExecuteAfter(2, () -> helper.assertValueEqual(TopologyTests.children(helper, ship).size(), 1, "scission en deux morceaux"))
			.thenExecuteAfter(200, () -> {
				ShipEntity worn = holder(helper, ship, BlockPos.ZERO);
				helper.assertTrue(Math.abs(VanillaBlockDamage.shipPoints(level, worn, BlockPos.ZERO) - 4 * BULLET) < 1.0e-4F,
					"200 ticks plus tard, aucune réparation à bord : " + VanillaBlockDamage.shipPoints(level, worn, BlockPos.ZERO));
				helper.assertValueEqual(VanillaBlockDamage.shipStage(level, worn, BlockPos.ZERO), 6, "fissure de bord gardée");
				List<ShipEntity> all = new ArrayList<>(TopologyTests.children(helper, ship));
				all.add(ship);
				all.add(ally);
				all.forEach(ShipEntity::discard);
				for (ShipEntity removed : all) {
					helper.assertValueEqual(VanillaBlockDamage.tracked(level, removed), 0, "vaisseau retiré : aucune destruction en attente");
				}
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Plafond à bord (180 points) sous l'armure légère (200) : à la gatling, une planche embarquée cède à la 6e balle, l'armure légère
	 * embarquée à la 7e ; la même planche dans le monde à la 12e (340 points, inchangé).
	 */
	@GameTest(environment = BLOCKS, maxTicks = 60)
	public void shipVanillaCapMatchesLightArmorOrder(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		ShipBlockStorage planksStorage = new ShipBlockStorage();
		planksStorage.setBlockState(BlockPos.ZERO, Blocks.OAK_PLANKS.defaultBlockState());
		ShipBlockStorage armorStorage = new ShipBlockStorage();
		armorStorage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		helper.assertValueEqual(VanillaBlockDamage.shipResistance(Blocks.OAK_PLANKS.defaultBlockState(), new ShipBlockGetter(planksStorage),
			BlockPos.ZERO), 180.0F, "planche à bord : 180 points");
		ShipEntity planks = TopologyTests.spawn(helper, planksStorage, new BlockPos(5, 2, 1));
		ShipEntity armor = TopologyTests.spawn(helper, armorStorage, new BlockPos(5, 2, 4));
		BlockPos world = new BlockPos(5, 5, 3);
		helper.setBlock(world, Blocks.OAK_PLANKS);
		float armorMax = ConstructionDefinitions.get(ModBlocks.LIGHT_ARMOR_BLOCK).maxIntegrity();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				shootShip(helper, shooter, planks, BlockPos.ZERO, 5);
				shootShip(helper, shooter, armor, BlockPos.ZERO, 6);
				shootBlock(helper, shooter, world, 11);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(planks.getBlockState(BlockPos.ZERO).is(Blocks.OAK_PLANKS), "planche à bord : tient à 5 balles");
				helper.assertValueEqual(VanillaBlockDamage.shipStage(level, planks, BlockPos.ZERO), 8, "planche à bord : 150 / 180, étape 8");
				ConstructionState state = ConstructionService.read(armor.gridContext(), BlockPos.ZERO);
				helper.assertTrue(state != null && Math.abs(state.integrity() - (armorMax - 6 * BULLET)) < 0.05F, "armure légère : 6 balles encaissées");
				helper.assertBlockPresent(Blocks.OAK_PLANKS, world);
				helper.assertTrue(Math.abs(points(helper, world) - 11 * BULLET) < 0.01F, "planche du monde : 330 / 340");
				shootShip(helper, shooter, planks, BlockPos.ZERO, 1);
				shootShip(helper, shooter, armor, BlockPos.ZERO, 1);
				shootBlock(helper, shooter, world, 1);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(planks.isRemoved() || planks.getBlockState(BlockPos.ZERO).isAir(), "planche à bord détruite à la 6e balle");
				helper.assertTrue(armor.isRemoved() || armor.getBlockState(BlockPos.ZERO).isAir(), "armure légère détruite à la 7e balle");
				helper.assertTrue(helper.getBlockState(world).isAir(), "planche du monde détruite à la 12e balle");
				if (!planks.isRemoved()) {
					planks.discard();
				}
				if (!armor.isRemoved()) {
					armor.discard();
				}
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Pupitre de bord garni d'un livre, détruit par les armes (audit de sécurité du 2026-12-05, 3.B1) : le livre est lâché avec le
	 * pupitre, une seule fois. Avant, il était perdu avec le bloc : vanilla le lâche par {@code preRemoveSideEffects}, rappel qui
	 * n'existe pas à bord, et le pupitre n'est pas un conteneur. (Un pupitre ne s'embarque pas à l'assemblage, rendu de block entity ;
	 * il est posé ici directement dans le stockage, comme le permettrait un tag de pose élargi par un pack de données.)
	 */
	@GameTest(environment = BLOCKS, maxTicks = 100)
	public void shipLecternBookIsDroppedWhenDestroyed(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true));
		storage.setBlockState(new BlockPos(0, 0, 2), Blocks.STONE.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 2, 2));
		BlockPos lecternPos = new BlockPos(0, 0, 1);
		int shots = VanillaResistance.shotsToBreak(VanillaBlockDamage.resistanceOf(Blocks.LECTERN.defaultBlockState().getDestroySpeed(helper.getLevel(),
			BlockPos.ZERO)), BULLET);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				var lectern = (LecternBlockEntity) ship.blockEntityAt(lecternPos);
				lectern.setBook(new ItemStack(Items.WRITABLE_BOOK));
				ship.storeInertBlockEntity(lectern);
				helper.assertTrue(((LecternBlockEntity) ship.blockEntityAt(lecternPos)).hasBook(), "livre posé sur le pupitre de bord");
				shootShip(helper, shooter, ship, lecternPos, shots);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(ship.getBlockState(lecternPos).isAir(), "pupitre de bord détruit");
				AABB around = ship.getBoundingBox().inflate(3.0);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.LECTERN), 1, "pupitre lâché");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.WRITABLE_BOOK), 1, "livre du pupitre lâché (une fois)");
			})
			.thenExecuteAfter(2, () -> {
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
				clearItems(helper);
			})
			.thenSucceed();
	}

	// --- Usure de bord : persistance --------------------------------------------------------------------------------------------

	/** Sauvegarde du vaisseau comme sur disque (NBT de l'entité, sans identifiant). */
	private static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	/** Relecture d'une sauvegarde dans une nouvelle entité, hors du monde. */
	private static ShipEntity load(GameTestHelper helper, CompoundTag saved) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
			return loaded;
		}
	}

	/** Élément de la liste {@code vanilla_wear} d'une sauvegarde de vaisseau. */
	private static CompoundTag wearEntry(BlockPos local, float wear) {
		CompoundTag tag = new CompoundTag();
		tag.putLong("pos", local.asLong());
		tag.putFloat("wear", wear);
		return tag;
	}

	/**
	 * Usure de bord sauvegardée avec le vaisseau (clé {@code vanilla_wear}, à part des blocs, que le réseau envoie seuls) et relue à
	 * l'identique. Jamais d'usure sur un bloc constructible : refusée à l'écriture, ignorée à la lecture, comme une entrée sur de
	 * l'air ou une usure négative ; les entrées valables sont gardées.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void shipWearSurvivesSaveAndReload(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		BlockPos stone = new BlockPos(0, 0, 0);
		BlockPos planks = new BlockPos(0, 0, 1);
		BlockPos armor = new BlockPos(0, 0, 2);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(stone, Blocks.STONE.defaultBlockState());
		storage.setBlockState(planks, Blocks.OAK_PLANKS.defaultBlockState());
		storage.setBlockState(armor, TopologyTests.armor());
		helper.assertTrue(!storage.setVanillaWear(armor, 0.5F), "jamais d'usure sur un bloc constructible");
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 3, 3));
		helper.runAfterDelay(2, () -> {
			try {
				VanillaBlockDamage.damageShip(level, ship, stone, ship.getBlockState(stone), 2 * BULLET, shooter);
				VanillaBlockDamage.damageShip(level, ship, planks, ship.getBlockState(planks), 5 * BULLET, shooter);
				ship.setVanillaWear(armor, 0.5F);
				float stoneWear = ship.getVanillaWear(stone);
				float planksWear = ship.getVanillaWear(planks);
				helper.assertTrue(Math.abs(stoneWear - 2 * BULLET / 180.0F) < 1.0e-4F && Math.abs(planksWear - 5 * BULLET / 180.0F) < 1.0e-4F,
					"usures : " + stoneWear + ", " + planksWear);
				helper.assertValueEqual(ship.getVanillaWear(armor), 0.0F, "armure : pas d'usure vanilla");
				CompoundTag saved = save(helper, ship);
				helper.assertValueEqual(saved.getListOrEmpty("vanilla_wear").size(), 2, "clé vanilla_wear : deux blocs");
				Tag blocks = saved.get("blocks");
				helper.assertTrue(blocks != null && !blocks.toString().contains("wear"), "les blocs ne portent pas l'usure");
				ShipEntity loaded = load(helper, saved);
				helper.assertValueEqual(loaded.getVanillaWear(stone), stoneWear, "pierre relue");
				helper.assertValueEqual(loaded.getVanillaWear(planks), planksWear, "planche relue");
				helper.assertValueEqual(loaded.getStorage().vanillaWearCount(), 2, "deux usures relues");
				ListTag list = saved.getListOrEmpty("vanilla_wear").copy();
				list.add(wearEntry(armor, 0.5F));
				list.add(wearEntry(new BlockPos(4, 4, 4), 0.5F));
				list.add(wearEntry(stone, -0.5F));
				CompoundTag tampered = saved.copy();
				tampered.put("vanilla_wear", list);
				ShipEntity tolerant = load(helper, tampered);
				helper.assertValueEqual(tolerant.getVanillaWear(armor), 0.0F, "usure sur un bloc constructible ignorée");
				helper.assertValueEqual(tolerant.getVanillaWear(stone), stoneWear, "usure négative ignorée, la bonne gardée");
				helper.assertValueEqual(tolerant.getStorage().vanillaWearCount(), 2, "seules les deux usures valables");
				helper.assertTrue(!tolerant.isUnreadable(), "vaisseau lisible malgré les entrées invalides");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Bloc de fusion du test de fusion : sortie tournée vers {@code facing}. */
	private static BlockState mergeBlock(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/**
	 * L'usure suit les blocs : rangée de quatre pierres scindée en deux par le retrait de la deuxième, chaque morceau garde ses usures
	 * aux mêmes positions locales ; fusion d'un vaisseau tourné d'un quart de tour ({@link MergeService}), chaque pierre usée arrive à
	 * sa position tournée avec son usure.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void shipWearFollowsSplitAndMerge(GameTestHelper helper) {
		ShipBlockStorage row = new ShipBlockStorage();
		for (int z = 0; z < 4; z++) {
			row.setBlockState(new BlockPos(0, 0, z), Blocks.STONE.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, row, new BlockPos(5, 2, 1));
		BlockPos first = new BlockPos(0, 0, 0);
		BlockPos last = new BlockPos(0, 0, 3);
		// Fusion : S (plateau d'armure, bloc de fusion vers l'est en (4, 0, 1)) absorbe A (bloc de fusion vers le nord, pierres derrière).
		BlockPos sBlock = new BlockPos(4, 0, 1);
		ShipBlockStorage survivor = new ShipBlockStorage();
		TopologyTests.box(survivor, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		survivor.setBlockState(sBlock, mergeBlock(Direction.EAST));
		ShipBlockStorage absorbed = new ShipBlockStorage();
		absorbed.setBlockState(BlockPos.ZERO, mergeBlock(Direction.NORTH));
		List<BlockPos> stones = List.of(new BlockPos(-1, 0, 1), new BlockPos(0, 0, 1), new BlockPos(1, 0, 1), new BlockPos(1, 0, 2));
		for (BlockPos stone : stones) {
			absorbed.setBlockState(stone, Blocks.STONE.defaultBlockState());
		}
		ShipEntity s = TopologyTests.spawn(helper, survivor, new BlockPos(0, 10, 0));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(1, 20, 1));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ship.setVanillaWear(first, 0.3F);
				ship.setVanillaWear(last, 0.6F);
				ship.setBlockState(new BlockPos(0, 0, 1), Blocks.AIR.defaultBlockState());
				for (int i = 0; i < stones.size(); i++) {
					a.setVanillaWear(stones.get(i), 0.1F + 0.2F * i);
				}
				AxisRotation quarter = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0));
				ShipMergeGameTests.align(s, sBlock, Direction.EAST, a, BlockPos.ZERO, quarter, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s, sBlock, a, BlockPos.ZERO), MergeService.Result.MERGED, "fusion");
				LocalMapping mapping = LocalMapping.merge(quarter, BlockPos.ZERO, sBlock, Direction.EAST);
				for (int i = 0; i < stones.size(); i++) {
					BlockPos mapped = mapping.apply(stones.get(i));
					helper.assertTrue(s.getBlockState(mapped).is(Blocks.STONE), "pierre fusionnée en " + mapped.toShortString());
					helper.assertValueEqual(s.getVanillaWear(mapped), 0.1F + 0.2F * i, "usure de la pierre fusionnée en " + mapped.toShortString());
				}
				helper.assertValueEqual(s.getStorage().vanillaWearCount(), stones.size(), "usures fusionnées, rien de plus");
			})
			.thenExecuteAfter(3, () -> {
				try {
					List<ShipEntity> children = TopologyTests.children(helper, ship);
					helper.assertValueEqual(children.size(), 1, "scission en deux morceaux");
					ShipEntity withFirst = holder(helper, ship, first);
					ShipEntity withLast = holder(helper, ship, last);
					helper.assertTrue(withFirst != withLast, "les deux pierres usées sont dans deux morceaux");
					helper.assertValueEqual(withFirst.getVanillaWear(first), 0.3F, "usure gardée en (0, 0, 0)");
					helper.assertValueEqual(withLast.getVanillaWear(last), 0.6F, "usure gardée en (0, 0, 3)");
					helper.assertValueEqual(withFirst.getStorage().vanillaWearCount() + withLast.getStorage().vanillaWearCount(), 2,
						"aucune usure dupliquée");
				} finally {
					TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
					ship.discard();
					s.discard();
					if (!a.isRemoved()) {
						a.discard();
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Changement de dimension ({@link ShipTransfer#transfer}, vers le Nether) : le vaisseau arrivé garde l'usure de ses blocs (relue de
	 * l'ancienne instance) et ses fissures.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 3000)
	public void shipWearFollowsTransfer(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), Blocks.OAK_PLANKS.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 3, 3));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		ShipEntity[] moved = {null};
		OrbitGameTests.forceNether(nether, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				try {
					ship.setVanillaWear(new BlockPos(0, 0, 0), 0.4F);
					ship.setVanillaWear(new BlockPos(0, 0, 1), 0.75F);
					moved[0] = ShipTransfer.transfer(ship, nether, destination, null);
					helper.assertTrue(moved[0] != null && moved[0].level() == nether, "transfert vers le Nether refusé");
					helper.assertValueEqual(moved[0].getVanillaWear(new BlockPos(0, 0, 0)), 0.4F, "usure de la pierre dans le Nether");
					helper.assertValueEqual(moved[0].getVanillaWear(new BlockPos(0, 0, 1)), 0.75F, "usure de la planche dans le Nether");
					helper.assertValueEqual(VanillaBlockDamage.trackingCracks(moved[0]).size(), 2, "fissures envoyées aux joueurs du Nether");
				} finally {
					if (moved[0] != null) {
						moved[0].discard();
					}
					if (!ship.isRemoved()) {
						ship.discard();
					}
					OrbitGameTests.forceNether(nether, destination, false);
				}
			})
			.thenSucceed();
	}

	/**
	 * Assemblage et désassemblage : l'usure d'une planche du monde (120 points sur 340) monte à bord en fraction (elle ne baissera
	 * plus) et l'entrée du chunk est retirée ; au désassemblage, elle redescend dans le chunk, dernier coup au tick du désassemblage
	 * (la réparation d'une heure part de là).
	 */
	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void wearCrossesAssemblyAndDisassembly(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		BlockPos start = new BlockPos(3, 3, 3);
		BlockPos planks = new BlockPos(4, 3, 3);
		helper.setBlock(start, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(planks, Blocks.OAK_PLANKS);
		helper.setBlock(new BlockPos(5, 3, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos planksAt = helper.absolutePos(planks);
		BlockPos local = planks.subtract(start);
		helper.runAfterDelay(2, () -> {
			VanillaBlockDamage.damageWorld(level, planksAt, level.getBlockState(planksAt), 4 * BULLET, shooter);
			float wear = WorldVanillaWearStore.effective(level, planksAt);
			helper.assertTrue(Math.abs(wear - 4 * BULLET / 340.0F) < 1.0e-4F, "planche du monde : " + wear);
			ShipOperationResult result = ShipAssembler.assemble(level, helper.absolutePos(start));
			helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
			ShipEntity ship = result.ship();
			try {
				helper.assertTrue(ship.getBlockState(local).is(Blocks.OAK_PLANKS), "planche embarquée en " + local.toShortString());
				helper.assertValueEqual(ship.getVanillaWear(local), wear, "usure embarquée (fraction)");
				helper.assertValueEqual(ship.getStorage().vanillaWearCount(), 1, "une seule usure à bord");
				helper.assertValueEqual(WorldVanillaWearStore.effective(level, planksAt), 0.0F, "entrée du chunk retirée à l'assemblage");
				ShipOperationResult back = ShipDisassembler.disassemble(ship);
				helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
				helper.assertBlockPresent(Blocks.OAK_PLANKS, planks);
				LevelChunk chunk = level.getChunkAt(planksAt);
				WorldVanillaWear chunkWear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
				WorldVanillaWear.Entry entry = chunkWear == null ? null : chunkWear.get(planksAt.asLong());
				helper.assertTrue(entry != null && entry.fraction() == wear && entry.lastHit() == level.getGameTime(),
					"usure redescendue dans le chunk, dernier coup au désassemblage : " + entry);
			} finally {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Un joueur qui commence à suivre un vaisseau reçoit les fissures de ses blocs usés ({@link VanillaBlockDamage#trackingCracks}) :
	 * l'étape de chacun ; pour un vaisseau de 1 100 blocs usés, les {@link WeaponSettings#maxCracksSentPerShip} plus usés.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 20)
	public void lateTrackerReceivesShipCracks(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = 0; z < 4; z++) {
			storage.setBlockState(new BlockPos(0, 0, z), Blocks.STONE.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 3, 2));
		try {
			ship.setVanillaWear(new BlockPos(0, 0, 0), 0.15F);
			ship.setVanillaWear(new BlockPos(0, 0, 1), 0.55F);
			ship.setVanillaWear(new BlockPos(0, 0, 3), 0.999F);
			List<VanillaBlockDamage.ShipCrack> cracks = VanillaBlockDamage.trackingCracks(ship);
			helper.assertValueEqual(cracks.size(), 3, "trois fissures (la pierre intacte n'en a pas)");
			for (VanillaBlockDamage.ShipCrack crack : cracks) {
				int expected = switch (crack.local().getZ()) {
					case 0 -> 1;
					case 1 -> 5;
					case 3 -> 9;
					default -> throw helper.assertionException("fissure inattendue en " + crack.local().toShortString());
				};
				helper.assertValueEqual(crack.stage(), expected, "étape en " + crack.local().toShortString());
			}
		} finally {
			ship.discard();
		}
		ShipBlockStorage big = new ShipBlockStorage();
		int count = 1_100;
		for (int i = 0; i < count; i++) {
			BlockPos pos = new BlockPos(i % 16, (i / 16) % 16, i / 256);
			big.setBlockState(pos, Blocks.STONE.defaultBlockState());
			big.setVanillaWear(pos, (i + 1) / (float) count);
		}
		// Hors du monde : seule la liste des fissures compte ici.
		ShipEntity bigShip = ShipEntity.create(helper.getLevel(), big, helper.absolutePos(new BlockPos(2, 2, 2)));
		List<VanillaBlockDamage.ShipCrack> top = VanillaBlockDamage.trackingCracks(bigShip);
		helper.assertValueEqual(top.size(), WeaponSettings.maxCracksSentPerShip, "fissures bornées");
		int weakest = top.stream().mapToInt(VanillaBlockDamage.ShipCrack::stage).min().orElse(-1);
		helper.assertTrue(weakest >= 0 && top.getFirst().stage() == 9, "les plus usées d'abord : " + top.getFirst().stage() + " … " + weakest);
		// Les moins usées (au-delà du plafond) sont laissées de côté.
		int left = count - WeaponSettings.maxCracksSentPerShip;
		helper.assertTrue(top.stream().noneMatch(crack -> bigShip.getVanillaWear(crack.local()) <= left / (float) count),
			"aucune des " + left + " moins usées");
		helper.succeed();
	}

	/**
	 * Revue du chantier, I1 : les fissures envoyées à un joueur qui commence à suivre un vaisseau très usé partent par lots,
	 * {@link WeaponSettings#crackSendsPerTick} par tick, au plus {@link WeaponSettings#maxCracksSentPerShip} (le plafond du client) ;
	 * un joueur qui cesse de suivre le vaisseau n'en reçoit plus.
	 */
	@GameTest(environment = BLOCKS, structure = LoadAuditGameTests.ROOMY, maxTicks = 40)
	public void trackingCracksAreSpreadOverTicks(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		int count = 600;
		for (int i = 0; i < count; i++) {
			// Plaque de 25 × 24 entière dans la zone de 32 × 10 × 32 : un vaisseau qui en débordait arrêtait les balles des tests
			// voisins du lot (pupitre de bord intact, terre sans fissure, selon la disposition du lot).
			BlockPos pos = new BlockPos(i % 25, 0, i / 25);
			storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
			storage.setVanillaWear(pos, (i + 1) / (float) count);
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		int max = WeaponSettings.maxCracksSentPerShip;
		int perTick = WeaponSettings.crackSendsPerTick;
		helper.assertTrue(max <= 256 && perTick > 0 && perTick < max, "plafond " + max + ", lot " + perTick);
		VanillaBlockDamage.queueTrackingCracks(ship, player);
		helper.assertValueEqual(VanillaBlockDamage.pendingTrackingCracks(player), max, "fissures en file, bornées");
		int[] seen = new int[1];
		helper.runAfterDelay(1, () -> {
			seen[0] = VanillaBlockDamage.pendingTrackingCracks(player);
			helper.assertTrue(seen[0] < max && seen[0] >= max - 2 * perTick, "un ou deux lots partis en un tick : reste " + seen[0]);
		});
		helper.runAfterDelay(2 + (max + perTick - 1) / perTick, () -> {
			try {
				helper.assertValueEqual(VanillaBlockDamage.pendingTrackingCracks(player), 0, "toutes parties");
				VanillaBlockDamage.queueTrackingCracks(ship, player);
				helper.assertValueEqual(VanillaBlockDamage.pendingTrackingCracks(player), max, "remises en file");
				VanillaBlockDamage.dropTrackingCracks(ship, player);
				helper.assertValueEqual(VanillaBlockDamage.pendingTrackingCracks(player), 0, "suivi arrêté : file vidée");
			} finally {
				helper.getLevel().getServer().getPlayerList().remove(player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Règles ----------------------------------------------------------------------------------------------------------------

	/**
	 * Protections, comme pour les blocs du mod : pierre du monde dans une zone protégée (mod de protection de test) et pierre de
	 * bord à une position monde protégée : intactes ; pilote en mode aventure : rien ; tireur sans propriétaire ni pilote sur ce
	 * serveur multijoueur : rien ; même tir, tireur responsable : pierre détruite (9 balles) et cobblestone lâchée.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 60)
	public void vanillaDamageRespectsRules(GameTestHelper helper) {
		WeaponBlockEntity gun = gun(helper);
		Shooter owner = Shooter.of(gun.gridContext(), gun, null);
		ServerPlayer adventurer = ConstructionTests.player(helper, GameType.ADVENTURE, new BlockPos(1, 6, 1),
			"aventure-" + UUID.randomUUID().toString().substring(0, 6));
		Shooter adventure = Shooter.of(gun.gridContext(), gun, adventurer);
		Shooter anonymous = Shooter.anonymous();
		BlockPos claimed = new BlockPos(5, 1, 0);
		BlockPos byAdventurer = new BlockPos(5, 1, 2);
		BlockPos byAnonymous = new BlockPos(5, 1, 4);
		BlockPos allowed = new BlockPos(5, 1, 6);
		for (BlockPos pos : List.of(claimed, byAdventurer, byAnonymous, allowed)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		DENIED.add(helper.absolutePos(claimed));
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 3));
		BlockPos shipWorld = helper.absolutePos(new BlockPos(5, 4, 3));
		DENIED.add(shipWorld);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				shootBlock(helper, owner, claimed, 20);
				shootBlock(helper, adventure, byAdventurer, 20);
				shootBlock(helper, anonymous, byAnonymous, 20);
				shootBlock(helper, owner, allowed, 9);
				shootShip(helper, owner, ship, BlockPos.ZERO, 20);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertBlockPresent(Blocks.STONE, claimed);
				helper.assertValueEqual(points(helper, claimed), 0.0F, "zone protégée : aucun dégât");
				helper.assertValueEqual(points(helper, byAdventurer), 0.0F, "pilote en mode aventure : aucun dégât");
				helper.assertValueEqual(points(helper, byAnonymous), 0.0F, "tireur sans responsable (multijoueur) : aucun dégât");
				helper.assertValueEqual(VanillaBlockDamage.shipPoints(helper.getLevel(), ship, BlockPos.ZERO), 0.0F,
					"bloc de bord en zone protégée : aucun dégât");
				helper.assertTrue(helper.getBlockState(allowed).isAir(), "tireur responsable : pierre détruite en 9 balles");
				helper.assertValueEqual(dropped(helper, allowed, Items.COBBLESTONE), 1, "pierre taillée lâchée");
			})
			.thenExecuteAfter(1, () -> {
				DENIED.remove(helper.absolutePos(claimed));
				DENIED.remove(shipWorld);
				ConstructionTests.remove(helper, adventurer);
				ship.discard();
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Règle de jeu {@code spacecraft:weapon_block_damage} fausse : 20 balles sur une pierre du monde et une pierre de bord, une
	 * explosion de missile contre de la terre : rien ; une armure légère du monde (bloc du mod) est toujours abîmée.
	 */
	@GameTest(environment = BLOCKS_OFF, maxTicks = 40)
	public void ruleDisabledSparesVanillaBlocks(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		BlockPos stone = new BlockPos(5, 1, 1);
		BlockPos armor = new BlockPos(5, 1, 3);
		BlockPos dirt = new BlockPos(5, 1, 6);
		helper.setBlock(stone, Blocks.STONE);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(dirt, Blocks.DIRT);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 3));
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(!VanillaBlockDamage.enabled(helper.getLevel()), "règle désactivée");
			shootBlock(helper, shooter, stone, 20);
			shootBlock(helper, shooter, armor, 3);
			shootShip(helper, shooter, ship, BlockPos.ZERO, 20);
			WeaponExplosions.explode(helper.getLevel(), null, Vec3.atCenterOf(helper.absolutePos(dirt)).add(-0.75, 0.0, 0.0), BlockDefinitions.MISSILE,
				shooter);
		});
		helper.runAfterDelay(4, () -> {
			helper.assertValueEqual(points(helper, stone), 0.0F, "pierre du monde intacte");
			helper.assertValueEqual(VanillaBlockDamage.shipPoints(helper.getLevel(), ship, BlockPos.ZERO), 0.0F, "pierre de bord intacte");
			helper.assertBlockPresent(Blocks.DIRT, dirt);
			helper.assertValueEqual(points(helper, dirt), 0.0F, "terre intacte sous l'explosion");
			helper.assertTrue(!helper.getBlockState(armor).is(ModBlocks.LIGHT_ARMOR_BLOCK) || integrity(helper, armor) < 200.0F - 0.01F,
				"armure légère du monde abîmée");
			ship.discard();
			helper.succeed();
		});
	}

	// --- Missiles et blocs volatils ---------------------------------------------------------------------------------------------

	/**
	 * Audit 4.B10, réglage {@code damage_terrain} vrai (explosion vanilla de type TNT des missiles) : missile d'un tireur sans
	 * propriétaire ni joueur (serveur multijoueur : il ne répond pas de ses actes) au cœur d'un cube de terre 3 × 3 × 3 : la terre
	 * reste entière (avant : l'explosion d'effet la creusait). Même missile d'une arme possédée au cœur d'un autre cube : creusé.
	 */
	@GameTest(environment = BLOCKS_TERRAIN, maxTicks = 40)
	public void unaccountableMissileKeepsTerrainWithDamageTerrain(GameTestHelper helper) {
		Shooter owned = shooter(helper);
		BlockPos anonymousCube = new BlockPos(1, 2, 1);
		BlockPos ownedCube = new BlockPos(1, 2, 11);
		for (BlockPos corner : List.of(anonymousCube, ownedCube)) {
			for (BlockPos pos : BlockPos.betweenClosed(corner, corner.offset(2, 2, 2))) {
				helper.setBlock(pos.immutable(), Blocks.DIRT);
			}
		}
		helper.runAfterDelay(2, () -> {
			WeaponExplosions.explode(helper.getLevel(), null, Vec3.atCenterOf(helper.absolutePos(anonymousCube.offset(1, 1, 1))), BlockDefinitions.MISSILE,
				Shooter.anonymous());
			WeaponExplosions.explode(helper.getLevel(), null, Vec3.atCenterOf(helper.absolutePos(ownedCube.offset(1, 1, 1))), BlockDefinitions.MISSILE,
				owned);
		});
		helper.runAfterDelay(4, () -> {
			int anonymousLeft = 0;
			int ownedLeft = 0;
			for (BlockPos pos : BlockPos.betweenClosed(anonymousCube, anonymousCube.offset(2, 2, 2))) {
				anonymousLeft += helper.getBlockState(pos).is(Blocks.DIRT) ? 1 : 0;
			}
			for (BlockPos pos : BlockPos.betweenClosed(ownedCube, ownedCube.offset(2, 2, 2))) {
				ownedLeft += helper.getBlockState(pos).is(Blocks.DIRT) ? 1 : 0;
			}
			SpaceCraft.LOGGER.info("[WeaponBlocks] 4.B10 : terre restante, tireur sans responsable {} / 27, arme possédée {} / 27", anonymousLeft, ownedLeft);
			helper.assertValueEqual(anonymousLeft, 27, "terre creusée au nom d'un tireur qui ne répond pas de ses actes");
			helper.assertTrue(ownedLeft < 27, "arme possédée : terre intacte malgré damage_terrain");
			clearItems(helper);
			helper.succeed();
		});
	}

	/**
	 * Missile contre des blocs vanilla : explosions répétées à 0,25 m de la face d'un bloc (406 points à son centre, comme un
	 * impact de missile) jusqu'à sa destruction ; terre, pierre et planches cèdent au premier, l'ardoise des abîmes au deuxième,
	 * l'obsidienne aussi (comptée comme la pierre de l'End : 510 / 406, demande du joueur du 2026-10-22). Tableau écrit dans le
	 * journal.
	 */
	@GameTest(environment = BLOCKS, maxTicks = 120)
	public void missileBreaksVanillaBlocksByHardness(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		Block[] materials = {Blocks.DIRT, Blocks.STONE, Blocks.OAK_PLANKS, Blocks.DEEPSLATE, Blocks.OBSIDIAN};
		int[] expected = {1, 1, 1, 2, 2};
		BlockPos target = new BlockPos(4, 4, 4);
		Vec3 center = Vec3.atCenterOf(helper.absolutePos(target)).add(-0.75, 0.0, 0.0);
		float atBlock = WeaponExplosions.points(0.75, BlockDefinitions.MISSILE.blastRadius(), BlockDefinitions.MISSILE.blockDamage());
		int[] index = {0};
		int[] count = {0};
		int[] measured = new int[materials.length];
		helper.setBlock(target, materials[0]);
		helper.onEachTick(() -> {
			if (index[0] >= materials.length) {
				return;
			}
			if (!helper.getBlockState(target).is(materials[index[0]])) {
				measured[index[0]] = count[0];
				index[0]++;
				count[0] = 0;
				if (index[0] >= materials.length) {
					return;
				}
				helper.setBlock(target, materials[index[0]]);
			}
			count[0]++;
			WeaponExplosions.explode(helper.getLevel(), null, center, BlockDefinitions.MISSILE, shooter);
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(index[0] >= materials.length, "tous les blocs détruits");
			StringBuilder table = new StringBuilder();
			for (int i = 0; i < materials.length; i++) {
				table.append(String.format(Locale.ROOT, "%n  %-20s %6.0f points : %d missile(s)", name(materials[i]), resistance(materials[i]),
					measured[i]));
				helper.assertValueEqual(measured[i], expected[i], "missiles pour " + materials[i]);
			}
			SpaceCraft.LOGGER.info("[WeaponBlocks] Missile ({} points au centre du bloc touché) :{}", String.format(Locale.ROOT, "%.0f", atBlock), table);
			clearItems(helper);
		});
	}

	/**
	 * Blocs volatils détruits par des balles : un réservoir d'hydrogène plein du monde explose (armures voisines abîmées), un
	 * réservoir vide n'explose pas ; un lance-missiles chargé d'un vaisseau explose sans lâcher ses missiles.
	 */
	@GameTest(environment = BLOCKS_BLASTS, maxTicks = 40)
	public void volatileBlocksExplodeWhenShot(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		BlockPos full = new BlockPos(5, 2, 1);
		BlockPos empty = new BlockPos(5, 2, 6);
		helper.setBlock(full, ModBlocks.HYDROGEN_TANK);
		helper.setBlock(full.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(empty, ModBlocks.HYDROGEN_TANK);
		GasTankBlockEntity tank = helper.getBlockEntity(full, GasTankBlockEntity.class);
		tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.MISSILE_LAUNCHER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 5, 3));
		long before = CrashBlasts.detonated();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				AbstractWeaponBlockEntity launcher = TopologyTests.hosted(helper, ship, new BlockPos(0, 0, 1), AbstractWeaponBlockEntity.class);
				launcher.setItem(0, new ItemStack(ModItems.MISSILE, 2));
				helper.assertValueEqual(launcher.availableRounds(), 2, "missiles chargés");
				shootBlock(helper, shooter, full, 25);
				shootBlock(helper, shooter, empty, 25);
				shootShip(helper, shooter, ship, new BlockPos(0, 0, 1), 25);
			})
			.thenExecuteAfter(3, () -> {
				Vec3 fullCenter = Vec3.atCenterOf(helper.absolutePos(full));
				helper.assertTrue(helper.getBlockState(full).isAir() && helper.getBlockState(empty).isAir(), "réservoirs détruits");
				helper.assertTrue(CrashBlasts.recentCenterNear(fullCenter, 0.5) != null, "le réservoir plein explose");
				helper.assertTrue(CrashBlasts.recentCenterNear(Vec3.atCenterOf(helper.absolutePos(empty)), 0.5) == null, "le réservoir vide n'explose pas");
				helper.assertTrue(!helper.getBlockState(full.above()).is(ModBlocks.LIGHT_ARMOR_BLOCK) || integrity(helper, full.above()) < 200.0F - 0.01F,
					"armure voisine abîmée par l'explosion");
				helper.assertTrue(ship.isRemoved() || ship.getBlockState(new BlockPos(0, 0, 1)).isAir(), "lance-missiles détruit");
				helper.assertTrue(CrashBlasts.detonated() - before >= 2, "deux explosions : " + (CrashBlasts.detonated() - before));
				helper.assertValueEqual(TopologyTests.droppedItems(helper, helper.getBounds().inflate(2.0), ModItems.MISSILE), 0,
					"missiles consommés par l'explosion, pas lâchés");
				helper.assertValueEqual(WeaponBlasts.pending(helper.getLevel()), 0, "aucune explosion en attente");
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Tourelle lance-missiles chargée (2026-10-22, P9_DESIGN §8.13), comme le lance-missiles : celle d'un vaisseau, deux missiles
	 * dans son emplacement, détruite par des balles, explose (rayon 4) sans lâcher ses missiles ; celle d'une station, vide, est
	 * détruite sans exploser.
	 */
	@GameTest(environment = BLOCKS_BLASTS, maxTicks = 40)
	public void loadedMissileTurretExplodesWhenShot(GameTestHelper helper) {
		Shooter shooter = shooter(helper);
		BlockPos emptyPos = new BlockPos(5, 2, 6);
		helper.setBlock(emptyPos, ModBlocks.MISSILE_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.MISSILE_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 4, 2));
		long before = CrashBlasts.detonated();
		Vec3[] turretCenter = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				TurretBlockEntity turret = TopologyTests.hosted(helper, ship, new BlockPos(0, 0, 1), TurretBlockEntity.class);
				turret.setItem(0, new ItemStack(ModItems.MISSILE, 2));
				helper.assertValueEqual(turret.availableRounds(), 2, "missiles chargés");
				helper.assertValueEqual(CrashBlasts.blastRadius(turret), 4.0F, "volatile : rayon 4");
				turretCenter[0] = ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 0, 1)));
				// 762 points d'intégrité : 30 balles de 30 points.
				shootShip(helper, shooter, ship, new BlockPos(0, 0, 1), 30);
				shootBlock(helper, shooter, emptyPos, 30);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(ship.isRemoved() || ship.getBlockState(new BlockPos(0, 0, 1)).isAir(), "tourelle du vaisseau détruite");
				helper.assertTrue(helper.getBlockState(emptyPos).isAir(), "tourelle vide détruite");
				helper.assertTrue(CrashBlasts.recentCenterNear(turretCenter[0], 0.5) != null, "la tourelle chargée explose");
				helper.assertTrue(CrashBlasts.recentCenterNear(Vec3.atCenterOf(helper.absolutePos(emptyPos)), 0.5) == null, "la tourelle vide n'explose pas");
				helper.assertTrue(CrashBlasts.detonated() - before >= 1, "une explosion");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, helper.getBounds().inflate(2.0), ModItems.MISSILE), 0,
					"missiles consommés par l'explosion, pas lâchés");
				helper.assertValueEqual(WeaponBlasts.pending(helper.getLevel()), 0, "aucune explosion en attente");
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
				clearItems(helper);
			})
			.thenSucceed();
	}

	// --- Coût ------------------------------------------------------------------------------------------------------------------

	/**
	 * Rafale contre du terrain : 25 balles par tick (≈ 50 gatlings) pendant 80 ticks sur un mur de pierre et de terre de deux
	 * couches. Pas des balles plus fin de tick des dégâts vanilla (destructions) : médiane et pire mesurés (bornes 1,5 ms et 8 ms) ;
	 * au plus {@link WeaponSettings#maxBlockBreaksPerTick} destructions par tick ; destructions en attente bornées
	 * ({@link WeaponSettings#maxDamagedBlocks}) puis vidées ; usure gardée dans les chunks du mur,
	 * {@link WeaponSettings#maxWornBlocksPerChunk} blocs au plus par chunk. Puis le pire cas des destructions : un missile dans un cube
	 * de terre plein (55 blocs détruits d'un coup), étalé sur plusieurs ticks au budget par tick.
	 */
	@GameTest(environment = BLOCKS_PERF, maxTicks = 300)
	public void manyBulletsAgainstTerrainCostBounded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		for (int x = 5; x <= 6; x++) {
			for (int y = 0; y <= 6; y++) {
				for (int z = 0; z <= 6; z++) {
					helper.setBlock(new BlockPos(x, y, z), (x + y + z) % 2 == 0 ? Blocks.STONE : Blocks.DIRT);
				}
			}
		}
		RandomSource random = RandomSource.create(7L);
		Vec3 origin = helper.absoluteVec(new Vec3(1.5, 3.5, 3.5));
		// Témoin hors du cône de tir (à 47° de l'axe, dispersion de 25°) : usé avant la rafale, il doit le rester après.
		BlockPos witness = new BlockPos(5, 0, 0);
		helper.setBlock(witness, Blocks.STONE);
		Set<ChunkPos> chunks = new HashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(5, 0, 0)), helper.absolutePos(new BlockPos(6, 6, 6)))) {
			chunks.add(ChunkPos.containing(pos));
		}
		int[] maxWorn = {0};
		List<Long> samples = new ArrayList<>();
		long[] worst = {0L};
		int[] maxBroken = {0};
		int[] maxTracked = {0};
		long[] brokenBefore = {VanillaBlockDamage.broken()};
		long[] lastBroken = {VanillaBlockDamage.broken()};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				brokenBefore[0] = lastBroken[0] = VanillaBlockDamage.broken();
				VanillaBlockDamage.damageWorld(level, helper.absolutePos(witness), Blocks.STONE.defaultBlockState(), 4 * BULLET, shooter);
			})
			.thenExecuteFor(80, () -> {
				BulletSystem bullets = WeaponService.bullets(level);
				long cost = bullets.lastStepNanos() + VanillaBlockDamage.lastTickNanos(level);
				if (helper.getTick() > 6) {
					samples.add(cost);
					worst[0] = Math.max(worst[0], cost);
				}
				long broken = VanillaBlockDamage.broken();
				maxBroken[0] = Math.max(maxBroken[0], (int) (broken - lastBroken[0]));
				lastBroken[0] = broken;
				maxTracked[0] = Math.max(maxTracked[0], VanillaBlockDamage.tracked(level));
				int worn = 0;
				for (ChunkPos chunk : chunks) {
					// Le plafond par chunk est vérifié par wornTerrainChunkCapCostBounded (la carte s'y borne elle-même).
					worn += VanillaBlockDamage.worldWearCount(level, chunk);
				}
				maxWorn[0] = Math.max(maxWorn[0], worn);
				for (int i = 0; i < 25; i++) {
					Vec3 dir = Spread.disperse(new Vec3(1, 0, 0), Math.toRadians(25.0), random);
					bullets.add(origin, dir.scale(400.0), GATLING, shooter);
				}
			})
			.thenExecute(() -> {
				List<Long> sorted = samples.stream().sorted().toList();
				long median = sorted.get(sorted.size() / 2);
				long broken = VanillaBlockDamage.broken() - brokenBefore[0];
				SpaceCraft.LOGGER.info("[WeaponBlocks] Rafale de 25 balles/tick contre du terrain : pas médian {} ms, pire {} ms ; {} blocs détruits, "
						+ "au plus {} par tick, au plus {} destructions en attente", String.format(Locale.ROOT, "%.3f", median / 1.0e6),
					String.format(Locale.ROOT, "%.3f", worst[0] / 1.0e6), broken, maxBroken[0], maxTracked[0]);
				helper.assertTrue(broken >= 40, "le mur cède : " + broken + " blocs");
				helper.assertTrue(maxBroken[0] <= WeaponSettings.maxBlockBreaksPerTick, "destructions par tick bornées : " + maxBroken[0]);
				helper.assertTrue(maxTracked[0] <= WeaponSettings.maxDamagedBlocks, "destructions en attente bornées");
				helper.assertTrue(median < 1_500_000L, "pas médian : " + median / 1.0e6 + " ms (borne 1,5 ms)");
				helper.assertTrue(worst[0] < 8_000_000L, "pire pas : " + worst[0] / 1.0e6 + " ms (borne 8 ms)");
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(VanillaBlockDamage.tracked(level), 0, "destructions en attente vidées");
				helper.assertValueEqual(VanillaBlockDamage.pending(level), 0, "aucune destruction en attente");
				int kept = 0;
				for (ChunkPos chunk : chunks) {
					int count = VanillaBlockDamage.worldWearCount(level, chunk);
					helper.assertTrue(count <= WeaponSettings.maxWornBlocksPerChunk, "usure du chunk " + chunk + " bornée : " + count);
					kept += count;
				}
				SpaceCraft.LOGGER.info("[WeaponBlocks] Rafale : au plus {} blocs usés dans les {} chunks du mur pendant la rafale, {} après",
					maxWorn[0], chunks.size(), kept);
				helper.assertTrue(maxWorn[0] > 0, "usure du mur gardée dans les chunks pendant la rafale");
				helper.assertTrue(points(helper, witness) > 4 * BULLET - 0.5F, "témoin : usure gardée après la rafale (aucune retombée) : "
					+ points(helper, witness));
				clearItems(helper);
				// Pire cas des destructions : un missile dans un cube de terre plein (55 blocs à moins de 3,3 m du centre).
				for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(3, 1, 1), new BlockPos(7, 5, 5))) {
					helper.setBlock(pos, Blocks.DIRT);
				}
			})
			.thenExecuteAfter(1, () -> {
				brokenBefore[0] = lastBroken[0] = VanillaBlockDamage.broken();
				maxBroken[0] = 0;
				worst[0] = 0L;
				WeaponExplosions.explode(level, null, helper.absoluteVec(new Vec3(2.75, 3.5, 3.5)), BlockDefinitions.MISSILE, shooter);
			})
			.thenExecuteFor(6, () -> {
				long broken = VanillaBlockDamage.broken();
				maxBroken[0] = Math.max(maxBroken[0], (int) (broken - lastBroken[0]));
				lastBroken[0] = broken;
				worst[0] = Math.max(worst[0], VanillaBlockDamage.lastTickNanos(level));
			})
			.thenExecute(() -> {
				long broken = VanillaBlockDamage.broken() - brokenBefore[0];
				SpaceCraft.LOGGER.info("[WeaponBlocks] Missile dans un cube de terre : {} blocs détruits, au plus {} par tick, pire fin de tick {} ms",
					broken, maxBroken[0], String.format(Locale.ROOT, "%.3f", worst[0] / 1.0e6));
				helper.assertTrue(broken > WeaponSettings.maxBlockBreaksPerTick, "plus de destructions que le budget d'un tick : " + broken);
				helper.assertValueEqual(maxBroken[0], WeaponSettings.maxBlockBreaksPerTick, "destructions étalées : au plus le budget par tick");
				helper.assertValueEqual(VanillaBlockDamage.pending(level), 0, "file des destructions vidée");
				helper.assertTrue(worst[0] < 8_000_000L, "pire fin de tick : " + worst[0] / 1.0e6 + " ms (borne 8 ms)");
				clearItems(helper);
			})
			.thenSucceed();
	}

	/** Passes de {@link #wornTerrainChunkCapCostBounded}. */
	private static final int WORN_CHUNK_PASSES = 5;

	/**
	 * Plafond de l'usure d'un chunk : 2 000 blocs de pierre distincts d'un même chunk touchés une fois chacun (une balle) : au plus
	 * {@link WeaponSettings#maxWornBlocksPerChunk} entrées gardées (les blocs réparés partent d'abord, puis les moins usés, un huitième
	 * du plafond d'un coup), le dernier touché en fait partie ; les 2 000 coups en moins de 20 ms, médiane de
	 * {@value #WORN_CHUNK_PASSES} passes sur des blocs neufs (journalisée avec chacune : la première, sur du code froid, prend 21 à 63 ms,
	 * les suivantes 5 à 13 ms). Chunk éloigné de toute zone de test, chargé de force le temps du test : ses
	 * entrées ne chassent celles d'aucun autre test. Blocs retirés après chaque passe : l'usure part avec eux.
	 */
	@GameTest(environment = BLOCKS_PERF, maxTicks = 40)
	public void wornTerrainChunkCapCostBounded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = shooter(helper);
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		ChunkPos far = new ChunkPos(home.x() - 64, home.z() - 64);
		level.setChunkForced(far.x(), far.z(), true);
		List<BlockPos> targets = new ArrayList<>();
		try {
			level.getChunk(far.x(), far.z());
			for (int i = 0; i < 2_000; i++) {
				targets.add(new BlockPos(far.getMinBlockX() + i % 16, 100 + i / 256, far.getMinBlockZ() + (i / 16) % 16));
			}
			BlockState stone = Blocks.STONE.defaultBlockState();
			BlockState air = Blocks.AIR.defaultBlockState();
			int cap = WeaponSettings.maxWornBlocksPerChunk;
			double[] passes = new double[WORN_CHUNK_PASSES];
			int count = 0;
			for (int i = 0; i < passes.length; i++) {
				for (BlockPos pos : targets) {
					level.setBlock(pos, stone, Block.UPDATE_CLIENTS);
				}
				helper.assertValueEqual(VanillaBlockDamage.worldWearCount(level, far), 0, "chunk sans usure au départ (passe " + i + ")");
				long start = System.nanoTime();
				for (BlockPos pos : targets) {
					VanillaBlockDamage.damageWorld(level, pos, stone, BULLET, shooter);
				}
				passes[i] = (System.nanoTime() - start) / 1.0e6;
				count = VanillaBlockDamage.worldWearCount(level, far);
				helper.assertTrue(count <= cap && count > cap - cap / 8, "entrées du chunk au plafond : " + count);
				helper.assertTrue(WorldVanillaWearStore.effective(level, targets.getLast()) > 0.0F, "le dernier bloc touché est gardé");
				for (BlockPos pos : targets) {
					level.setBlock(pos, air, Block.UPDATE_CLIENTS);
				}
			}
			double[] sorted = passes.clone();
			Arrays.sort(sorted);
			double median = sorted[sorted.length / 2];
			SpaceCraft.LOGGER.info("[WeaponBlocks] Plafond de l'usure d'un chunk : 2 000 blocs touchés en {} ms (médiane ; passes {} ms), {} entrées "
				+ "gardées", String.format(Locale.ROOT, "%.3f", median), Arrays.stream(passes).mapToObj(ms -> String.format(Locale.ROOT, "%.3f", ms))
				.collect(java.util.stream.Collectors.joining(" / ")), count);
			helper.assertTrue(median < 20.0, "2 000 coups en " + median + " ms (borne 20 ms)");
		} finally {
			BlockState air = Blocks.AIR.defaultBlockState();
			for (BlockPos pos : targets) {
				level.setBlock(pos, air, Block.UPDATE_CLIENTS);
			}
			level.setChunkForced(far.x(), far.z(), false);
		}
		helper.assertValueEqual(VanillaBlockDamage.worldWearCount(level, far), 0, "blocs retirés : usure retirée");
		helper.succeed();
	}

	/**
	 * Coût de l'usure de bord : vaisseau de 4 096 planches toutes usées (16 × 16 × 16, hors du monde). Sauvegarde puis relecture du
	 * vaisseau entier en moins de 30 ms (médiane de trois passes, journalisée avec chacune) ; usures relues à l'identique ; fissures
	 * envoyées à un nouveau joueur bornées à {@link WeaponSettings#maxCracksSentPerShip}.
	 */
	@GameTest(environment = BLOCKS_PERF, maxTicks = 40)
	public void shipWearSaveCostBounded(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		RandomSource random = RandomSource.create(11L);
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 15, 15, 15)) {
			storage.setBlockState(pos.immutable(), Blocks.OAK_PLANKS.defaultBlockState());
			storage.setVanillaWear(pos.immutable(), 0.05F + 0.9F * random.nextFloat());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(2, 2, 2)));
		helper.assertValueEqual(ship.getStorage().vanillaWearCount(), 4_096, "4 096 planches usées");
		double[] passes = new double[3];
		ShipEntity loaded = null;
		for (int i = 0; i < passes.length; i++) {
			long start = System.nanoTime();
			CompoundTag saved = save(helper, ship);
			loaded = load(helper, saved);
			passes[i] = (System.nanoTime() - start) / 1.0e6;
		}
		double[] sorted = passes.clone();
		Arrays.sort(sorted);
		double median = sorted[1];
		ShipEntity reloaded = loaded;
		int[] same = {0};
		ship.getStorage().forEachVanillaWear((pos, wear) -> same[0] += reloaded.getVanillaWear(pos) == wear ? 1 : 0);
		List<VanillaBlockDamage.ShipCrack> cracks = VanillaBlockDamage.trackingCracks(reloaded);
		SpaceCraft.LOGGER.info("[WeaponBlocks] Vaisseau de 4 096 planches usées : sauvegarde + relecture {} ms (médiane ; passes {} ms), "
			+ "{} fissures envoyées", String.format(Locale.ROOT, "%.3f", median), String.format(Locale.ROOT, "%.3f / %.3f / %.3f", passes[0], passes[1],
			passes[2]), cracks.size());
		helper.assertValueEqual(same[0], 4_096, "usures relues à l'identique");
		helper.assertValueEqual(cracks.size(), WeaponSettings.maxCracksSentPerShip, "fissures bornées");
		helper.assertTrue(median < 30.0, "sauvegarde + relecture en " + median + " ms (borne 30 ms)");
		helper.succeed();
	}
}
