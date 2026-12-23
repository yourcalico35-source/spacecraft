package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.content.BlockExperience;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.CollisionCraters;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Expérience des minerais du mod (demande du joueur du 2026-10-28 : « les minerais Space Engineers donnent de l'XP quand on les
 * mine ») : pioche (paliers de rareté, variantes pierre et deepslate, Toucher de soie et créatif sans expérience), foreuse à main
 * (orbes au bloc foré, ramassées par le foreur ; rien en créatif), foreuse de vaisseau (au pilote aux commandes ; rien pour un
 * pilote en créatif ; sans pilote, orbes regroupées à la tête au plus une fois par seconde ; un bloc retenu par un cargo plein ne
 * donne son expérience qu'une fois, à sa casse ; coût de 4 foreuses dans le minerai), explosions et armes sans expérience,
 * Raccommodage pour l'expérience remise directement.
 */
public class OreExperienceGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Casses par bloc de minerai à la pioche (tirages de l'expérience). */
	private static final int SAMPLES = 16;
	/** Mesure du coût des foreuses dans le minerai : ticks de chauffe, puis ticks mesurés. */
	private static final int WARMUP_TICKS = 30;
	private static final int MEASURED_TICKS = 80;

	// --- Aides --------------------------------------------------------------------------------------------------------------

	/** Nombre d'unités d'une orbe (orbes fusionnées par vanilla), lu dans sa sauvegarde. */
	private static int count(ExperienceOrb orb) {
		TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		orb.saveWithoutId(output);
		return output.buildResult().getIntOr("Count", 1);
	}

	/** Expérience portée par les orbes de la zone (valeur × unités). */
	static int orbExperience(ServerLevel level, AABB area) {
		int total = 0;
		for (ExperienceOrb orb : level.getEntitiesOfClass(ExperienceOrb.class, area)) {
			total += orb.getValue() * count(orb);
		}
		return total;
	}

	private static int orbEntities(ServerLevel level, AABB area) {
		return level.getEntitiesOfClass(ExperienceOrb.class, area).size();
	}

	/** Expérience des orbes de la zone, retirées ensuite (aucune fusion avec les suivantes). */
	private static int takeOrbs(ServerLevel level, AABB area) {
		int total = orbExperience(level, area);
		level.getEntitiesOfClass(ExperienceOrb.class, area).forEach(ExperienceOrb::discard);
		return total;
	}

	private static void clearItems(GameTestHelper helper) {
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0)).forEach(ItemEntity::discard);
	}

	private static void clearOrbs(GameTestHelper helper) {
		helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, helper.getBounds().inflate(1.0)).forEach(ExperienceOrb::discard);
	}

	private static ItemStack silkTouchPickaxe(ServerLevel level) {
		ItemStack pickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
		pickaxe.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH), 1);
		return pickaxe;
	}

	/** Les 14 blocs de minerai du mod (pierre puis deepslate). */
	private static List<Block> oreBlocks() {
		List<Block> blocks = new ArrayList<>();
		for (OreType ore : OreType.values()) {
			blocks.add(ModBlocks.ore(ore));
			blocks.add(ModBlocks.deepslateOre(ore));
		}
		return blocks;
	}

	private static OreType oreOf(Block block) {
		for (OreType ore : OreType.values()) {
			if (block == ModBlocks.ore(ore) || block == ModBlocks.deepslateOre(ore)) {
				return ore;
			}
		}
		throw new AssertionError("pas un minerai du mod : " + block);
	}

	/** Responsable des cratères et des armes : un vaisseau (non ajouté au monde) avec propriétaire. */
	private static Shooter owner(ServerLevel level) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, BlockPos.ZERO);
		ship.setOwner(UUID.randomUUID(), "ore-xp-owner");
		return Shooter.ofShip(ship, null);
	}

	/** Les six voisins de {@code center}, garnis de minerai d'uranium. */
	private static List<BlockPos> oreAround(GameTestHelper helper, BlockPos center) {
		List<BlockPos> ores = new ArrayList<>();
		for (Direction direction : Direction.values()) {
			BlockPos pos = center.relative(direction);
			helper.setBlock(pos, ModBlocks.ore(OreType.URANIUM));
			ores.add(pos);
		}
		return ores;
	}

	private static long remaining(GameTestHelper helper, List<BlockPos> ores) {
		return ores.stream().filter(pos -> !helper.getBlockState(pos).isAir()).count();
	}

	// --- Pioche ---------------------------------------------------------------------------------------------------------------

	/**
	 * Pioche en diamant, {@value #SAMPLES} casses de chacun des 14 blocs (vraie casse vanilla, {@code ServerPlayerGameMode}) :
	 * minerai brut lâché, expérience de chaque casse dans [min ; max] du palier, jamais nulle sur l'ensemble des tirages ; même
	 * palier pour la variante deepslate. Tableau au journal.
	 */
	@GameTest(maxTicks = 20)
	public void pickaxeExperienceFollowsRarity(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos target = new BlockPos(4, 2, 4);
		BlockPos pos = helper.absolutePos(target);
		AABB around = new AABB(pos).inflate(1.5);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		StringBuilder table = new StringBuilder();
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
			for (Block block : oreBlocks()) {
				OreType ore = oreOf(block);
				int low = Integer.MAX_VALUE;
				int high = 0;
				int sum = 0;
				for (int i = 0; i < SAMPLES; i++) {
					helper.setBlock(target, block);
					helper.assertTrue(player.gameMode.destroyBlock(pos), "casse refusée : " + block);
					helper.assertTrue(level.getBlockState(pos).isAir(), "bloc resté en place : " + block);
					helper.assertValueEqual(TopologyTests.droppedItems(helper, around, ModItems.raw(ore)), 1, "minerai brut de " + block);
					int experience = takeOrbs(level, around);
					helper.assertTrue(experience >= ore.minExperience() && experience <= ore.maxExperience(),
						"expérience de " + block + " : " + experience + " hors de [" + ore.minExperience() + " ; " + ore.maxExperience() + "]");
					low = Math.min(low, experience);
					high = Math.max(high, experience);
					sum += experience;
					clearItems(helper);
				}
				helper.assertTrue(sum > 0, "aucune expérience en " + SAMPLES + " casses : " + block);
				table.append(String.format(Locale.ROOT, "%n  %-26s palier %d à %d : vu %d à %d, moyenne %.2f", BuiltInRegistries.BLOCK.getKey(block).getPath(),
					ore.minExperience(), ore.maxExperience(), low, high, sum / (double) SAMPLES));
			}
			SpaceCraft.LOGGER.info("[OreExperience] pioche, {} casses par bloc :{}", SAMPLES, table);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Toucher de soie : chaque bloc de minerai est rendu entier, sans aucune expérience (comme les minerais vanilla). */
	@GameTest(maxTicks = 20)
	public void silkTouchGivesNoExperience(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos target = new BlockPos(4, 2, 4);
		BlockPos pos = helper.absolutePos(target);
		AABB around = new AABB(pos).inflate(1.5);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, silkTouchPickaxe(level));
			for (Block block : oreBlocks()) {
				for (int i = 0; i < 4; i++) {
					helper.setBlock(target, block);
					helper.assertTrue(player.gameMode.destroyBlock(pos), "casse refusée : " + block);
					helper.assertValueEqual(TopologyTests.droppedItems(helper, around, block.asItem()), 1, "bloc rendu entier : " + block);
					helper.assertValueEqual(takeOrbs(level, around), 0, "expérience avec Toucher de soie : " + block);
					clearItems(helper);
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Créatif : la casse ne lâche ni objet ni expérience (vanilla, {@code preventsBlockDrops}). */
	@GameTest(maxTicks = 20)
	public void creativeBreakingGivesNoExperience(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos target = new BlockPos(4, 2, 4);
		BlockPos pos = helper.absolutePos(target);
		AABB around = new AABB(pos).inflate(1.5);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		try {
			for (Block block : oreBlocks()) {
				helper.setBlock(target, block);
				helper.assertTrue(player.gameMode.destroyBlock(pos), "casse refusée : " + block);
				helper.assertTrue(level.getBlockState(pos).isAir(), "bloc resté en place : " + block);
				helper.assertValueEqual(takeOrbs(level, around), 0, "expérience en créatif : " + block);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, around, ModItems.raw(oreOf(block))), 0, "butin en créatif : " + block);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Foreuse à main ------------------------------------------------------------------------------------------------------

	/** Sphère de la foreuse à main de {@code HandToolGameTests#aimDrill} : 6 blocs autour de la face (3, 3, 1). */
	private static List<BlockPos> handDrillSphere() {
		return List.of(new BlockPos(3, 3, 1), new BlockPos(3, 2, 1), new BlockPos(3, 4, 1), new BlockPos(2, 3, 1), new BlockPos(4, 3, 1),
			new BlockPos(3, 3, 2));
	}

	/**
	 * Foreuse à main dans 6 blocs d'uranium (3 en pierre, 3 en deepslate) : minerai brut dans l'inventaire, orbes au bloc foré
	 * (18 à 42 points), toutes à moins de 8 blocs de l'œil du foreur (elles le rejoignent) ; ramassées (contact vanilla), elles
	 * donnent exactement leur expérience au joueur.
	 */
	@GameTest(maxTicks = 40)
	public void handDrillExperienceReachesTheDriller(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<BlockPos> sphere = handDrillSphere();
		for (int i = 0; i < sphere.size(); i++) {
			helper.setBlock(sphere.get(i), i % 2 == 0 ? ModBlocks.ore(OreType.URANIUM) : ModBlocks.deepslateOre(OreType.URANIUM));
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = HandToolGameTests.aimDrill(helper, player);
			HandToolGameTests.drill(helper, player, hit, sphere.stream().map(helper::absolutePos).toList());
			for (BlockPos pos : sphere) {
				helper.assertTrue(helper.getBlockState(pos).isAir(), "minerai non foré : " + pos);
			}
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.raw(OreType.URANIUM)), sphere.size(), "uranium brut dans l'inventaire");
			AABB area = helper.getBounds().inflate(1.0);
			List<ExperienceOrb> orbs = level.getEntitiesOfClass(ExperienceOrb.class, area);
			int experience = orbExperience(level, area);
			int min = sphere.size() * OreType.URANIUM.minExperience();
			int max = sphere.size() * OreType.URANIUM.maxExperience();
			helper.assertTrue(experience >= min && experience <= max, "expérience des orbes : " + experience + " hors de [" + min + " ; " + max + "]");
			for (ExperienceOrb orb : orbs) {
				helper.assertTrue(orb.distanceTo(player) < 8.0, "orbe hors de portée du foreur : " + orb.distanceTo(player));
			}
			int before = player.totalExperience;
			for (ExperienceOrb orb : orbs) {
				for (int guard = 0; guard < 64 && !orb.isRemoved(); guard++) {
					player.takeXpDelay = 0;
					orb.playerTouch(player);
				}
			}
			helper.assertValueEqual(player.totalExperience - before, experience, "expérience reçue par le foreur");
			SpaceCraft.LOGGER.info("[OreExperience] foreuse à main : 6 uranium, {} orbes, {} points reçus", orbs.size(), experience);
		} finally {
			clearOrbs(helper);
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Foreuse à main en créatif : le minerai est foré, aucune orbe. */
	@GameTest(maxTicks = 40)
	public void creativeHandDrillGivesNoExperience(GameTestHelper helper) {
		List<BlockPos> sphere = handDrillSphere();
		sphere.forEach(pos -> helper.setBlock(pos, ModBlocks.ore(OreType.PLATINUM)));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = HandToolGameTests.aimDrill(helper, player);
			HandToolGameTests.drill(helper, player, hit, sphere.stream().map(helper::absolutePos).toList());
			for (BlockPos pos : sphere) {
				helper.assertTrue(helper.getBlockState(pos).isAir(), "minerai non foré : " + pos);
			}
			helper.assertValueEqual(orbEntities(helper.getLevel(), helper.getBounds().inflate(1.0)), 0, "orbes en créatif");
		} finally {
			clearItems(helper);
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Foreuse de vaisseau --------------------------------------------------------------------------------------------------

	/** Poste du vaisseau « ligne d'outil » de {@code ShipToolGameTests} : au-dessus du cargo (local). */
	private static final BlockPos SEAT = new BlockPos(1, 1, 0);
	/** Minerai devant la foreuse du vaisseau posé en (0, 3, 3) : zone de 3 × 3 en x = 3 et 4 autour de (y, z) = (3, 3). */
	private static final List<BlockPos> SHIP_ORES = List.of(new BlockPos(3, 3, 3), new BlockPos(4, 3, 3), new BlockPos(3, 4, 3));

	/**
	 * Vaisseau batterie, cargo, foreuse vers l'est (marche continue) et poste, au propriétaire « outilleur » (hors ligne) ; le joueur
	 * donné y est assis aux commandes.
	 */
	private static ShipToolGameTests.Rig pilotedDrill(GameTestHelper helper, ServerPlayer pilot) {
		ShipBlockStorage storage = ShipToolGameTests.toolLine(ModBlocks.SHIP_DRILL);
		Cockpits.put(storage, SEAT, Direction.NORTH);
		ShipToolGameTests.Rig rig = ShipToolGameTests.rig(helper, storage, new BlockPos(0, 3, 3));
		helper.assertValueEqual(rig.ship().trySeat(pilot, SEAT), InteractionResult.SUCCESS, "pilote assis");
		return rig;
	}

	/**
	 * Pilote distinct du propriétaire du vaisseau (l'expérience va au pilote, pas au propriétaire) : un opérateur, seul admis au
	 * poste d'autrui depuis le 2026-12-05 (postes réservés à l'équipage, docs/OWNERSHIP.md §2.6).
	 */
	private static ServerPlayer foreignPilot(GameTestHelper helper, GameType mode, String prefix) {
		return TestPlayers.probe(helper, mode, new BlockPos(5, 6, 5), prefix + UUID.randomUUID().toString().substring(0, 6), true);
	}

	/**
	 * Foreuse d'un vaisseau piloté, 3 blocs d'uranium : l'expérience va au pilote assis aux commandes (9 à 21 points), sans
	 * aucune orbe dans la zone ; rien ne reste retenu dans la foreuse ; le minerai brut est au cargo.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void shipDrillGivesExperienceToItsPilot(GameTestHelper helper) {
		SHIP_ORES.forEach(pos -> helper.setBlock(pos, ModBlocks.ore(OreType.URANIUM)));
		ServerPlayer pilot = foreignPilot(helper, GameType.SURVIVAL, "ore-pilot-");
		ShipToolGameTests.Rig rig = pilotedDrill(helper, pilot);
		int before = pilot.totalExperience;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(remaining(helper, SHIP_ORES), 0L, "minerai restant"))
			.thenExecuteAfter(2, () -> {
				try {
					int received = pilot.totalExperience - before;
					int min = SHIP_ORES.size() * OreType.URANIUM.minExperience();
					int max = SHIP_ORES.size() * OreType.URANIUM.maxExperience();
					helper.assertTrue(received >= min && received <= max, "expérience du pilote : " + received + " hors de [" + min + " ; " + max + "]");
					helper.assertValueEqual(orbEntities(helper.getLevel(), helper.getBounds().inflate(2.0)), 0, "orbes dans la zone");
					helper.assertValueEqual(rig.tool().pendingExperience(), 0, "expérience retenue");
					helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.raw(OreType.URANIUM)), SHIP_ORES.size(), "uranium au cargo");
					SpaceCraft.LOGGER.info("[OreExperience] foreuse de vaisseau pilotée : {} points au pilote", received);
				} finally {
					pilot.stopRiding();
					ConstructionTests.remove(helper, pilot);
					rig.ship().discard();
				}
			})
			.thenSucceed();
	}

	/** Pilote en créatif : la foreuse mine (minerai au cargo), aucune expérience ni orbe. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void creativePilotGetsNoExperience(GameTestHelper helper) {
		SHIP_ORES.forEach(pos -> helper.setBlock(pos, ModBlocks.ore(OreType.PLATINUM)));
		ServerPlayer pilot = foreignPilot(helper, GameType.CREATIVE, "ore-creative-");
		ShipToolGameTests.Rig rig = pilotedDrill(helper, pilot);
		int before = pilot.totalExperience;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(remaining(helper, SHIP_ORES), 0L, "minerai restant"))
			.thenExecuteAfter(2, () -> {
				try {
					helper.assertValueEqual(pilot.totalExperience - before, 0, "expérience du pilote en créatif");
					helper.assertValueEqual(orbEntities(helper.getLevel(), helper.getBounds().inflate(2.0)), 0, "orbes dans la zone");
					helper.assertValueEqual(rig.tool().pendingExperience(), 0, "expérience retenue");
					helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.raw(OreType.PLATINUM)), SHIP_ORES.size(), "platine au cargo");
				} finally {
					pilot.stopRiding();
					ConstructionTests.remove(helper, pilot);
					rig.ship().discard();
				}
			})
			.thenSucceed();
	}

	/** Foreuse du monde de {@code ShipToolGameTests#worldRig} en (2, 2, 3) vers l'est : sa zone au repos (2 couches de 3 × 3). */
	private static final BlockPos WORLD_DRILL = new BlockPos(2, 2, 3);

	private static List<BlockPos> worldDrillZone() {
		List<BlockPos> cells = new ArrayList<>();
		for (int x = 3; x <= 4; x++) {
			for (int y = 1; y <= 3; y++) {
				for (int z = 2; z <= 4; z++) {
					cells.add(new BlockPos(x, y, z));
				}
			}
		}
		return cells;
	}

	/**
	 * Foreuse du monde sans pilote, 18 blocs d'uranium des abîmes, coins de la zone compris (≈ 68 ticks de forage) : l'expérience
	 * part en orbes à la tête, regroupées (au moins deux lâchers, à {@link ShipToolSettings#drillExperienceInterval} ticks d'écart
	 * au moins) ; total 54 à 126 points (celui de 18 minerais, ni plus ni moins), rien de retenu à la fin ; quelques orbes par
	 * lâcher (découpage vanilla), pas une par bloc.
	 */
	@GameTest(maxTicks = 240)
	public void unpilotedDrillDropsGroupedOrbs(GameTestHelper helper) {
		List<BlockPos> ores = worldDrillZone();
		ores.forEach(pos -> helper.setBlock(pos, ModBlocks.deepslateOre(OreType.URANIUM)));
		ShipToolGameTests.WorldRig rig = ShipToolGameTests.worldRig(helper, ModBlocks.SHIP_DRILL, WORLD_DRILL, true);
		ServerLevel level = helper.getLevel();
		AABB area = helper.getBounds().inflate(1.0);
		List<Long> releases = new ArrayList<>();
		int[] last = {0};
		helper.onEachTick(() -> {
			int experience = orbExperience(level, area);
			if (experience > last[0]) {
				releases.add(helper.getTick());
			}
			last[0] = experience;
		});
		long[] minedAt = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(remaining(helper, ores), 0L, "minerai restant"))
			.thenExecute(() -> minedAt[0] = helper.getTick())
			// Le reste part au plus tard au lâcher suivant (la foreuse, en marche, n'a plus rien devant elle).
			.thenExecuteAfter(ShipToolSettings.drillExperienceInterval + 2, () -> {
				helper.assertValueEqual(rig.tool().pendingExperience(), 0, "expérience retenue après le dernier lâcher");
				rig.tool().setContinuous(false);
			})
			.thenExecuteAfter(2, () -> {
				try {
					int experience = orbExperience(level, area);
					int min = ores.size() * OreType.URANIUM.minExperience();
					int max = ores.size() * OreType.URANIUM.maxExperience();
					helper.assertTrue(experience >= min && experience <= max, "expérience des orbes : " + experience + " hors de [" + min + " ; " + max + "]");
					helper.assertTrue(releases.size() >= 2, "lâchers : " + releases);
					for (int i = 1; i < releases.size(); i++) {
						helper.assertTrue(releases.get(i) - releases.get(i - 1) >= ShipToolSettings.drillExperienceInterval,
							"lâchers trop rapprochés : " + releases);
					}
					int entities = orbEntities(level, area);
					// Un lâcher vanilla découpe son total en orbes de 1, 3, 7, 17, 37… points : quelques orbes, pas une par bloc.
					helper.assertTrue(entities <= releases.size() * 8, "orbes : " + entities + " pour " + releases.size() + " lâchers");
					helper.assertValueEqual(TopologyTests.count(rig.cargo(), ModItems.raw(OreType.URANIUM)), ores.size(), "uranium au cargo");
					SpaceCraft.LOGGER.info("[OreExperience] foreuse sans pilote : {} uranium minés au tick {}, {} points en {} orbes, lâchers aux ticks {}",
						ores.size(), minedAt[0], experience, entities, releases);
				} finally {
					clearOrbs(helper);
				}
			})
			.thenSucceed();
	}

	/**
	 * Un bloc retenu par un cargo plein ne donne rien tant qu'il reste en place, puis son expérience une seule fois quand la place
	 * revient (3 à 7 points pour un uranium).
	 */
	@GameTest(maxTicks = 160)
	public void blockedOreGivesExperienceOnce(GameTestHelper helper) {
		ShipToolGameTests.WorldRig rig = ShipToolGameTests.worldRig(helper, ModBlocks.SHIP_DRILL, WORLD_DRILL, true);
		for (int slot = 0; slot < rig.cargo().getContainerSize(); slot++) {
			rig.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		BlockPos ore = new BlockPos(3, 2, 3);
		helper.setBlock(ore, ModBlocks.ore(OreType.URANIUM));
		ServerLevel level = helper.getLevel();
		AABB area = helper.getBounds().inflate(1.0);
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertBlockPresent(ModBlocks.ore(OreType.URANIUM), ore);
				helper.assertValueEqual(rig.tool().pendingExperience(), 0, "expérience retenue, bloc en place");
				helper.assertValueEqual(orbEntities(level, area), 0, "orbes, bloc en place");
				rig.cargo().setItem(0, ItemStack.EMPTY);
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(ore).isAir(), "uranium toujours là"))
			.thenExecute(() -> rig.tool().setContinuous(false))
			.thenExecuteAfter(2, () -> {
				try {
					int experience = orbExperience(level, area);
					helper.assertTrue(experience >= OreType.URANIUM.minExperience() && experience <= OreType.URANIUM.maxExperience(),
						"expérience : " + experience);
					helper.assertValueEqual(rig.tool().pendingExperience(), 0, "expérience retenue à l'arrêt");
				} finally {
					clearOrbs(helper);
				}
			})
			.thenSucceed();
	}

	/**
	 * Coût : 4 foreuses du monde sans pilote dans l'uranium des abîmes regarni à chaque tick (hors mesure ; zones de 3 × 3
	 * partagées deux à deux sur une colonne), mesurées comme
	 * {@code ShipToolGameTests#fourDrillsFitTheBudget} dans la pierre ({@code serverTick} appelé en plus du tick normal : chaque
	 * foreuse travaille deux fois par tick, donc jusqu'à deux lâchers au tick de lâcher), {@value #MEASURED_TICKS} ticks mesurés
	 * après {@value #WARMUP_TICKS} de chauffe (contextes de grille lus hors mesure, {@code ShipToolGameTests#contexts}), lot isolé
	 * {@code ship_perf} : médiane ≤ 0,6 ms pour les quatre ; orbes créées
	 * moins nombreuses que les blocs minés (une casse qui lâcherait les siennes en ferait une à trois par bloc) et au plus 8 par
	 * lâcher. Médiane, orbes, blocs et lâchers au journal.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, maxTicks = 160)
	public void fourOreDrillsFitTheBudget(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<ShipToolBlockEntity> drills = new ArrayList<>();
		for (int z = 0; z <= 6; z++) {
			helper.setBlock(new BlockPos(0, 1, z), ModBlocks.SMALL_CARGO_CONTAINER);
		}
		ShipToolGameTests.placeBattery(helper, new BlockPos(0, 2, 0));
		for (int z = 0; z <= 6; z += 2) {
			helper.setBlock(new BlockPos(1, 1, z), ShipToolGameTests.facing(ModBlocks.SHIP_DRILL, Direction.EAST));
			ShipToolBlockEntity drill = helper.getBlockEntity(new BlockPos(1, 1, z), ShipToolBlockEntity.class);
			drill.setPlacer(ShipToolGameTests.TOOL_OWNER);
			drill.setContinuous(true);
			drills.add(drill);
		}
		Block oreBlock = ModBlocks.deepslateOre(OreType.URANIUM);
		List<BlockPos> rock = new ArrayList<>();
		for (int x = 2; x <= 3; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 0; z <= 7; z++) {
					rock.add(new BlockPos(x, y, z));
				}
			}
		}
		rock.forEach(pos -> helper.setBlock(pos, oreBlock));
		AABB area = helper.getBounds().inflate(2.0);
		List<Long> samples = new ArrayList<>();
		int[] spawned = {0};
		int[] mined = {0};
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			for (BlockPos pos : rock) {
				if (helper.getBlockState(pos).isAir()) {
					helper.setBlock(pos, oreBlock);
				}
			}
			// Cargos vidés hors mesure : le minerai brut ne remplit jamais le réseau.
			for (int z = 0; z <= 6; z++) {
				CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(0, 1, z), CargoContainerBlockEntity.class);
				if (tick >= WARMUP_TICKS && tick < WARMUP_TICKS + MEASURED_TICKS) {
					mined[0] += TopologyTests.count(cargo, ModItems.raw(OreType.URANIUM));
				}
				cargo.clearContent();
			}
			if (tick < WARMUP_TICKS || tick >= WARMUP_TICKS + MEASURED_TICKS) {
				return;
			}
			List<GridContext> contexts = ShipToolGameTests.contexts(drills);
			long start = System.nanoTime();
			for (int i = 0; i < drills.size(); i++) {
				if (contexts.get(i) != null) {
					drills.get(i).serverTick(contexts.get(i));
				}
			}
			samples.add(System.nanoTime() - start);
			for (ExperienceOrb orb : level.getEntitiesOfClass(ExperienceOrb.class, area)) {
				if (orb.tickCount == 0) {
					spawned[0]++;
				}
			}
		});
		helper.runAfterDelay(WARMUP_TICKS + MEASURED_TICKS + 2, () -> {
			try {
				double mean = samples.stream().mapToLong(Long::longValue).average().orElse(0.0) / 1.0e6;
				List<Long> sorted = samples.stream().sorted().toList();
				double median = sorted.isEmpty() ? 0.0 : sorted.get(sorted.size() / 2) / 1.0e6;
				double worst = sorted.isEmpty() ? 0.0 : sorted.getLast() / 1.0e6;
				// Deux passages par tick (mesure + tick normal) : deux lâchers au plus par foreuse et par tick de lâcher.
				int releases = drills.size() * 2 * (MEASURED_TICKS / ShipToolSettings.drillExperienceInterval + 1);
				SpaceCraft.LOGGER.info("[OreExperience] 4 foreuses dans l'uranium : médiane {} ms/tick, moyenne {} ms, pire {} ms sur {} ticks (cible 0,2 ms) ; "
					+ "{} blocs minés, {} orbes créées (au plus {} lâchers), {} points en orbes dans la zone", String.format(Locale.ROOT, "%.3f", median),
					String.format(Locale.ROOT, "%.3f", mean), String.format(Locale.ROOT, "%.3f", worst), samples.size(), mined[0], spawned[0], releases,
					orbExperience(level, area));
				helper.assertTrue(samples.size() >= MEASURED_TICKS - 2, "mesures : " + samples.size());
				helper.assertTrue(mined[0] >= 100, "les foreuses ont travaillé : " + mined[0]);
				helper.assertTrue(orbExperience(level, area) > 0, "aucune expérience lâchée");
				helper.assertTrue(spawned[0] < mined[0], "orbes créées : " + spawned[0] + " pour " + mined[0] + " blocs (pas de regroupement)");
				helper.assertTrue(spawned[0] <= releases * 8, "orbes créées : " + spawned[0] + " pour au plus " + releases + " lâchers");
				helper.assertTrue(median <= 0.6, "coût médian " + median + " ms > 0,6 ms");
			} finally {
				clearOrbs(helper);
			}
			helper.succeed();
		});
	}

	// --- Explosions et armes ------------------------------------------------------------------------------------------------

	/**
	 * Explosion vanilla sans joueur (TNT sans allumeur) puis cratère d'un choc de vaisseau, chacun au milieu de six blocs
	 * d'uranium : des minerais sont détruits, aucune orbe (vanilla ne donne l'expérience d'une explosion qu'à un joueur qui en
	 * est la source indirecte ; les cratères n'en ont pas).
	 */
	@GameTest(maxTicks = 40)
	public void explosionsGiveNoExperience(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos center = new BlockPos(4, 3, 4);
		Vec3 at = Vec3.atCenterOf(helper.absolutePos(center));
		AABB area = helper.getBounds().inflate(2.0);
		List<BlockPos> ores = oreAround(helper, center);
		helper.startSequence()
			.thenExecuteAfter(1, () -> {
				level.explode(null, at.x, at.y, at.z, 2.0F, Level.ExplosionInteraction.TNT);
				helper.assertTrue(remaining(helper, ores) < ores.size(), "explosion vanilla : aucun minerai détruit");
				helper.assertValueEqual(orbEntities(level, area), 0, "orbes de l'explosion vanilla sans joueur");
				clearItems(helper);
				oreAround(helper, center);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(CollisionCraters.explode(level, at, 2.0F, owner(level)), "cratère refusé");
				helper.assertTrue(remaining(helper, ores) < ores.size(), "cratère : aucun minerai détruit");
				helper.assertValueEqual(orbEntities(level, area), 0, "orbes du cratère");
				clearItems(helper);
			})
			.thenSucceed();
	}

	/**
	 * Armes : quatre blocs d'uranium détruits par les balles (points de dureté, {@link VanillaBlockDamage}) lâchent leur minerai
	 * brut, sans orbe ; deux missiles au milieu de six autres non plus.
	 */
	@GameTest(environment = "spacecraft-test:weapon_blocks", maxTicks = 40)
	public void weaponsGiveNoExperience(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Shooter shooter = owner(level);
		AABB area = helper.getBounds().inflate(2.0);
		List<BlockPos> shot = List.of(new BlockPos(2, 1, 2), new BlockPos(2, 1, 5), new BlockPos(5, 1, 2), new BlockPos(5, 1, 5));
		shot.forEach(pos -> helper.setBlock(pos, ModBlocks.ore(OreType.URANIUM)));
		BlockPos center = new BlockPos(4, 4, 4);
		List<BlockPos> blasted = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(1, () -> {
				for (BlockPos pos : shot) {
					BlockPos world = helper.absolutePos(pos);
					VanillaBlockDamage.damageWorld(level, world, level.getBlockState(world), 1.0e6F, shooter);
				}
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(remaining(helper, shot), 0L, "uranium resté sous les balles");
				helper.assertTrue(TopologyTests.droppedItems(helper, area, ModItems.raw(OreType.URANIUM)) >= shot.size(), "minerai brut lâché");
				helper.assertValueEqual(orbEntities(level, area), 0, "orbes des balles");
				clearItems(helper);
				blasted.addAll(oreAround(helper, center));
				// Deux missiles : 375 points chacun à un bloc du centre, pour 510 de résistance (dureté 3, comme l'ardoise des abîmes).
				for (int i = 0; i < 2; i++) {
					WeaponExplosions.explode(level, null, Vec3.atCenterOf(helper.absolutePos(center)), BlockDefinitions.MISSILE, shooter);
				}
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(remaining(helper, blasted) < blasted.size(), "missile : aucun minerai détruit");
				helper.assertValueEqual(orbEntities(level, area), 0, "orbes du missile");
				clearItems(helper);
			})
			.thenSucceed();
	}

	// --- Expérience remise directement ---------------------------------------------------------------------------------------

	/**
	 * Expérience remise au pilote ({@link BlockExperience#give}) comme des orbes ramassées : une pioche abîmée avec
	 * Raccommodage est réparée d'abord (2 points de durabilité par point d'expérience), le reste va à la jauge.
	 */
	@GameTest(maxTicks = 20)
	public void directExperienceRepairsMendingFirst(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			ItemStack pickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
			pickaxe.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.MENDING), 1);
			pickaxe.setDamageValue(100);
			player.setItemSlot(EquipmentSlot.MAINHAND, pickaxe);
			int before = player.totalExperience;
			BlockExperience.give(player, 10);
			helper.assertValueEqual(player.getMainHandItem().getDamageValue(), 80, "pioche réparée de 20");
			helper.assertValueEqual(player.totalExperience - before, 0, "expérience absorbée par Raccommodage");
			player.getMainHandItem().setDamageValue(4);
			BlockExperience.give(player, 10);
			helper.assertValueEqual(player.getMainHandItem().getDamageValue(), 0, "pioche réparée");
			helper.assertValueEqual(player.totalExperience - before, 8, "reste à la jauge (10 − 4 / 2)");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}
}
