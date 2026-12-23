package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.item.DrillRules;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.survival.SuitService;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RedStoneOreBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Foreuses et blocs du monde (retour du joueur du 2026-10-28 : « la redstone ne se mine pas avec la foreuse » ; règle unique
 * {@link DrillRules} du 2026-12-16 : « tout sauf la bedrock ») : chaque minerai vanilla (variantes ardoise des abîmes, redstone
 * éteinte et allumée, quartz et or du Nether, débris antiques), chaque minerai du mod, des blocs courants du terrain et des blocs
 * de construction isolés (obsidiennes, briques, fer, bûche, laine, foin, bibliothèque, verre, feuilles, toile, melon, coffre) sont
 * forés par la foreuse à main <em>et</em> par la foreuse de vaisseau, avec le butin d'une pioche (ou d'une pelle) en diamant sans
 * enchantement et l'expérience des minerais ; bedrock, barrière, cadre de l'End, ardoise renforcée, bloc de commande et armure du
 * mod sont épargnés. À la main, le vrai clic droit sur le bloc ({@code ServerPlayerGameMode#useItemOn}) doit démarrer la foreuse
 * sur un minerai même s'il réagit au clic (minerai de redstone) ; un conteneur s'ouvre (et se fore ensuite), un bloc fonctionnel
 * (porte en cuivre…) garde son usage. Balayage du registre : seuls les blocs incassables et les fluides sont épargnés. Aucune
 * duplication du contenu des blocs à inventaire, aux deux foreuses. Tableaux au journal.
 */
public class DrillBlocksGameTests {
	/** Bloc visé par la foreuse à main ({@link HandToolGameTests#aimDrill} : face nord, joueur en (3, 2, 0)). */
	private static final BlockPos HAND_TARGET = new BlockPos(3, 3, 1);
	/** Foreuse du monde vers l'est (comme {@code OreExperienceGameTests}). */
	private static final BlockPos WORLD_DRILL = new BlockPos(2, 2, 3);
	/**
	 * Bloc foré par elle : dans sa zone (première tranche, coin), sans toucher la foreuse, le cargo ni la batterie : un bloc vanilla
	 * de construction collé à eux rejoindrait la station de la foreuse et serait épargné (2026-12-16).
	 */
	private static final BlockPos SHIP_TARGET = new BlockPos(3, 2, 2);
	/** Ticks de forage au plus par bloc (obsidienne, dureté 50 : 84 ticks à la main, 42 au vaisseau). */
	private static final int MAX_TICKS = 120;

	/**
	 * Bloc foré et butin attendu : des objets des sortes données, de {@code min} à {@code max} unités en tout, et de
	 * {@code xpMin} à {@code xpMax} points d'expérience (minerais). {@code spared} : bloc que les foreuses épargnent (un butin
	 * vide, comme celui du verre, n'en fait pas un bloc épargné) ; {@code menu} : à la main, le clic ouvre son menu au lieu de
	 * démarrer la foreuse (coffre), et il se fore ensuite.
	 */
	record Case(String name, BlockState state, List<Item> loot, int min, int max, int xpMin, int xpMax, boolean spared, boolean menu) {
		Case(String name, BlockState state, List<Item> loot, int min, int max) {
			this(name, state, loot, min, max, 0, 0, false, false);
		}

		Case experience(int low, int high) {
			return new Case(name, state, loot, min, max, low, high, spared, menu);
		}

		Case opensMenu() {
			return new Case(name, state, loot, min, max, xpMin, xpMax, spared, true);
		}

		/** Écart de l'expérience reçue, ou null si elle est conforme. */
		@Nullable String experienceError(int experience) {
			return experience >= xpMin && experience <= xpMax ? null : "expérience " + experience + " hors de [" + xpMin + " ; " + xpMax + "]";
		}

		/** Écart du butin reçu, ou null s'il est conforme. */
		@Nullable String lootError(Map<Item, Integer> received) {
			int total = 0;
			for (Map.Entry<Item, Integer> entry : received.entrySet()) {
				if (!loot.contains(entry.getKey())) {
					return "objet inattendu " + entry.getValue() + " " + key(entry.getKey());
				}
				total += entry.getValue();
			}
			return total >= min && total <= max ? null : "butin " + total + " hors de [" + min + " ; " + max + "]";
		}
	}

	private static String key(Item item) {
		return BuiltInRegistries.ITEM.getKey(item).getPath();
	}

	private static String name(BlockState state) {
		String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return state.hasProperty(RedStoneOreBlock.LIT) ? path + "[lit=" + state.getValue(RedStoneOreBlock.LIT) + "]" : path;
	}

	private static Case drop(BlockState state, Item item, int min, int max) {
		return new Case(name(state), state, List.of(item), min, max);
	}

	private static Case drop(Block block, Item item, int min, int max) {
		return drop(block.defaultBlockState(), item, min, max);
	}

	private static Case self(Block block) {
		return drop(block, block.asItem(), 1, 1);
	}

	private static Case spare(Block block) {
		return new Case(name(block.defaultBlockState()) + " (épargné)", block.defaultBlockState(), List.of(), 0, 0, 0, 0, true, false);
	}

	/**
	 * Minerais vanilla et du mod, blocs de minerai brut du mod (rendus entiers), blocs courants du terrain, blocs de construction
	 * isolés : butin d'un outil en diamant sans enchantement (pioche, pelle pour les blocs à pelle seulement), expérience des
	 * minerais (vanilla : charbon 0 à 2, redstone 1 à 5, lapis et quartz 2 à 5, diamant et émeraude 3 à 7, or du Nether 0 à 1 ;
	 * fer, cuivre, or et débris antiques : aucune).
	 */
	static List<Case> cases() {
		List<Case> cases = new ArrayList<>();
		for (Block block : List.of(Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE)) {
			cases.add(drop(block, Items.COAL, 1, 1).experience(0, 2));
		}
		for (Block block : List.of(Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE)) {
			cases.add(drop(block, Items.RAW_COPPER, 2, 5));
		}
		for (Block block : List.of(Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE)) {
			cases.add(drop(block, Items.RAW_IRON, 1, 1));
		}
		for (Block block : List.of(Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE)) {
			cases.add(drop(block, Items.RAW_GOLD, 1, 1));
		}
		for (Block block : List.of(Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE)) {
			cases.add(drop(block.defaultBlockState().setValue(RedStoneOreBlock.LIT, false), Items.REDSTONE, 4, 5).experience(1, 5));
			cases.add(drop(block.defaultBlockState().setValue(RedStoneOreBlock.LIT, true), Items.REDSTONE, 4, 5).experience(1, 5));
		}
		for (Block block : List.of(Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE)) {
			cases.add(drop(block, Items.LAPIS_LAZULI, 4, 9).experience(2, 5));
		}
		for (Block block : List.of(Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE)) {
			cases.add(drop(block, Items.DIAMOND, 1, 1).experience(3, 7));
		}
		for (Block block : List.of(Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE)) {
			cases.add(drop(block, Items.EMERALD, 1, 1).experience(3, 7));
		}
		cases.add(drop(Blocks.NETHER_QUARTZ_ORE, Items.QUARTZ, 1, 1).experience(2, 5));
		cases.add(drop(Blocks.NETHER_GOLD_ORE, Items.GOLD_NUGGET, 2, 6).experience(0, 1));
		// Une fois sur dix, 2 à 5 pépites d'or au lieu du bloc.
		cases.add(new Case("gilded_blackstone", Blocks.GILDED_BLACKSTONE.defaultBlockState(), List.of(Items.GILDED_BLACKSTONE, Items.GOLD_NUGGET), 1, 5));
		cases.add(self(Blocks.ANCIENT_DEBRIS));
		for (OreType ore : OreType.values()) {
			cases.add(drop(ModBlocks.ore(ore), ModItems.raw(ore), 1, 1).experience(ore.minExperience(), ore.maxExperience()));
			cases.add(drop(ModBlocks.deepslateOre(ore), ModItems.raw(ore), 1, 1).experience(ore.minExperience(), ore.maxExperience()));
			cases.add(self(ModBlocks.rawBlock(ore)));
		}
		cases.add(drop(Blocks.STONE, Items.COBBLESTONE, 1, 1));
		cases.add(drop(Blocks.DEEPSLATE, Items.COBBLED_DEEPSLATE, 1, 1));
		for (Block block : List.of(Blocks.COBBLESTONE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.TUFF, Blocks.CALCITE, Blocks.DIRT,
			Blocks.SAND, Blocks.RED_SAND, Blocks.SANDSTONE, Blocks.TERRACOTTA, Blocks.NETHERRACK, Blocks.BASALT, Blocks.BLACKSTONE, Blocks.SOUL_SAND,
			Blocks.SOUL_SOIL, Blocks.MAGMA_BLOCK, Blocks.END_STONE, Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.MUD, Blocks.AMETHYST_BLOCK)) {
			cases.add(self(block));
		}
		cases.add(drop(Blocks.GRASS_BLOCK, Items.DIRT, 1, 1));
		cases.add(new Case("gravel", Blocks.GRAVEL.defaultBlockState(), List.of(Items.GRAVEL, Items.FLINT), 1, 1));
		cases.add(drop(Blocks.CLAY, Items.CLAY_BALL, 4, 4));
		cases.add(drop(Blocks.SNOW_BLOCK, Items.SNOWBALL, 4, 4));
		// Plus de plafond de dureté ni de liste d'inclusion (2026-12-16) : obsidiennes (50), blocs de construction isolés, bois,
		// conteneurs ; blocs à hache, houe ou cisailles avec la pioche (bibliothèque : 3 livres ; verre : rien ; feuilles : presque
		// rien ; toile : une ficelle ; melon : 3 à 7 tranches).
		for (Block block : List.of(Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.STONE_BRICKS, Blocks.IRON_BLOCK, Blocks.OAK_LOG, Blocks.WOOL.white(),
			Blocks.HAY_BLOCK)) {
			cases.add(self(block));
		}
		cases.add(self(Blocks.CHEST).opensMenu());
		cases.add(drop(Blocks.BOOKSHELF, Items.BOOK, 3, 3));
		cases.add(new Case("glass", Blocks.GLASS.defaultBlockState(), List.of(), 0, 0));
		cases.add(new Case("oak_leaves", Blocks.OAK_LEAVES.defaultBlockState(), List.of(Items.OAK_SAPLING, Items.STICK, Items.APPLE), 0, 4));
		cases.add(drop(Blocks.COBWEB, Items.STRING, 1, 1));
		cases.add(drop(Blocks.MELON, Items.MELON_SLICE, 3, 7));
		return cases;
	}

	/**
	 * Blocs que les foreuses épargnent : bedrock, barrière, cadre de l'End, ardoise renforcée, bloc de commande (incassables) et
	 * armure légère (bloc de grille du mod).
	 */
	static List<Case> spared() {
		List<Case> spared = new ArrayList<>();
		for (Block block : List.of(Blocks.BEDROCK, Blocks.BARRIER, Blocks.END_PORTAL_FRAME, Blocks.REINFORCED_DEEPSLATE, Blocks.COMMAND_BLOCK,
			ModBlocks.LIGHT_ARMOR_BLOCK)) {
			spared.add(spare(block));
		}
		return spared;
	}

	/** Contenu d'un inventaire par sorte d'objet, sans la foreuse à main. */
	private static Map<Item, Integer> contents(Container container) {
		Map<Item, Integer> result = new LinkedHashMap<>();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (!stack.isEmpty() && !stack.is(ModItems.HAND_DRILL)) {
				result.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return result;
	}

	private static String describe(Map<Item, Integer> loot) {
		if (loot.isEmpty()) {
			return "rien";
		}
		StringBuilder text = new StringBuilder();
		loot.forEach((item, count) -> text.append(text.isEmpty() ? "" : ", ").append(count).append(' ').append(key(item)));
		return text.toString();
	}

	private static void clearEntities(GameTestHelper helper) {
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0)).forEach(ItemEntity::discard);
		helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, helper.getBounds().inflate(2.0)).forEach(ExperienceOrb::discard);
	}

	// --- Foreuse à main ------------------------------------------------------------------------------------------------------

	/**
	 * Clic droit puis forage d'un bloc à la main : la foreuse a-t-elle démarré, menu ouvert, état après le clic, bloc foré, butin
	 * (inventaire et sol), expérience en orbes au bloc.
	 */
	private record HandOutcome(boolean started, boolean menu, BlockState afterClick, boolean drilled, Map<Item, Integer> loot, int experience) {
	}

	/**
	 * Pose {@code state} au bloc visé, fait le vrai clic droit de la foreuse dessus ({@code ServerPlayerGameMode#useItemOn},
	 * celui du paquet du client, événement Fabric compris), puis fore (cible annoncée et tick d'utilisation, comme
	 * {@link HandToolGameTests#drill}) jusqu'à la casse ou {@value #MAX_TICKS} ticks.
	 */
	private static HandOutcome handDrill(GameTestHelper helper, ServerPlayer player, BlockState state) {
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(HAND_TARGET);
		player.stopUsingItem();
		HandDrill.forget(player.getUUID());
		player.getInventory().clearContent();
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
		SuitService.runtime(player).setEnergy(1.0);
		helper.setBlock(HAND_TARGET, state);
		Vec3 hit = HandToolGameTests.aimDrill(helper, player);
		player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.NORTH, pos, false));
		boolean started = player.isUsingItem();
		boolean menu = player.containerMenu instanceof ChestMenu;
		player.closeContainer();
		BlockState afterClick = level.getBlockState(pos);
		for (int tick = 0; tick < MAX_TICKS && !level.getBlockState(pos).isAir(); tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.NORTH, hit));
			HandToolGameTests.useTick(player, tick);
		}
		boolean drilled = level.getBlockState(pos).isAir();
		Map<Item, Integer> loot = contents(player.getInventory());
		// Butin tombé au sol compté aussi (inventaire vide : rien ne doit y tomber).
		for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(2.0))) {
			loot.merge(entity.getItem().getItem(), entity.getItem().getCount(), Integer::sum);
		}
		// Orbes au bloc foré (comme à la pioche), pas encore ramassées.
		int experience = OreExperienceGameTests.orbExperience(level, new AABB(pos).inflate(1.5));
		player.stopUsingItem();
		HandDrill.forget(player.getUUID());
		helper.setBlock(HAND_TARGET, Blocks.AIR);
		clearEntities(helper);
		return new HandOutcome(started, menu, afterClick, drilled, loot, experience);
	}

	/**
	 * Foreuse à main, bloc par bloc : le clic droit la démarre (sans utiliser le bloc : la redstone n'est pas allumée par le clic),
	 * le bloc est foré, son butin est dans l'inventaire et l'expérience d'un minerai en orbes au bloc ; le coffre s'ouvre au clic
	 * puis se fore ; les blocs épargnés restent, sans butin.
	 */
	@GameTest(maxTicks = 20)
	public void handDrillTakesEveryOreAndBlock(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		List<String> failures = new ArrayList<>();
		StringBuilder table = new StringBuilder();
		try {
			List<Case> all = new ArrayList<>(cases());
			all.addAll(spared());
			for (Case expected : all) {
				HandOutcome outcome = handDrill(helper, player, expected.state());
				List<String> errors = new ArrayList<>();
				if (expected.spared()) {
					if (outcome.drilled()) {
						errors.add("foré");
					}
					if (!outcome.loot().isEmpty()) {
						errors.add("butin " + describe(outcome.loot()));
					}
				} else {
					if (expected.menu()) {
						if (!outcome.menu() || outcome.started()) {
							errors.add("le clic n'ouvre pas le menu");
						}
					} else if (!outcome.started()) {
						errors.add("clic droit sans forage" + (outcome.afterClick() != expected.state() ? " (bloc utilisé : " + name(outcome.afterClick()) + ")" : ""));
					} else if (outcome.afterClick() != expected.state()) {
						errors.add("bloc utilisé au clic : " + name(outcome.afterClick()));
					}
					if (!outcome.drilled()) {
						errors.add("non foré");
					} else {
						String lootError = expected.lootError(outcome.loot());
						if (lootError != null) {
							errors.add(lootError);
						}
						String experienceError = expected.experienceError(outcome.experience());
						if (experienceError != null) {
							errors.add(experienceError);
						}
					}
				}
				line(table, expected.name(), outcome, errors);
				if (!errors.isEmpty()) {
					failures.add(expected.name() + " : " + String.join(", ", errors));
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		SpaceCraft.LOGGER.info("[DrillBlocks] foreuse à main, {} écarts :{}", failures.size(), table);
		helper.assertTrue(failures.isEmpty(), "foreuse à main : " + String.join(" ; ", failures));
		helper.succeed();
	}

	/**
	 * Clic droit de la foreuse sur chacun des blocs forables du jeu et du mod ({@link DrillRules#drillableState}), dans son état par
	 * défaut, sauf les lits (sommeil) et l'œuf de dragon (téléportation hors de la structure) : sur un minerai
	 * ({@code spacecraft:drill_overrides_use}, redstone comprise), il démarre toujours le forage sans utiliser le bloc ; ailleurs,
	 * seuls des blocs fonctionnels gardent leur usage (porte en cuivre ouverte, bouton pressé, conteneur ouvert, enclume…), jamais
	 * un minerai. Depuis le 2026-12-16, la liste couvre tout ce qui se fore (311 blocs auparavant : pioche ∪ pelle, sans block
	 * entity) ; obsidienne, coffre, bûche et laine en sont. Nombre de blocs et blocs gardant le clic au journal.
	 */
	@GameTest(maxTicks = 20)
	public void handDrillClickStartsOnEveryOre(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(HAND_TARGET);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		List<String> kept = new ArrayList<>();
		List<String> failures = new ArrayList<>();
		Set<Block> clicked = new HashSet<>();
		int tried = 0;
		int ores = 0;
		try {
			for (Block block : BuiltInRegistries.BLOCK) {
				BlockState state = block.defaultBlockState();
				if (!DrillRules.drillableState(level, pos, state) || block instanceof BedBlock || block == Blocks.DRAGON_EGG) {
					continue;
				}
				tried++;
				clicked.add(block);
				boolean ore = state.is(HandDrill.DRILL_OVERRIDES_USE);
				if (ore) {
					ores++;
				}
				player.stopUsingItem();
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
				helper.setBlock(HAND_TARGET, state);
				Vec3 hit = HandToolGameTests.aimDrill(helper, player);
				try {
					player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.NORTH, pos, false));
				} catch (RuntimeException e) {
					failures.add(name(state) + " : exception au clic " + e);
				}
				BlockState after = level.getBlockState(pos);
				if (!player.isUsingItem()) {
					String entry = name(state) + (after != state ? " → " + after : "");
					kept.add(entry);
					if (ore || state.is(ConventionalBlockTags.ORES)) {
						failures.add(entry);
					}
				} else if (ore && after != state) {
					failures.add(name(state) + " utilisé au clic → " + after);
				}
				player.closeContainer();
				helper.setBlock(HAND_TARGET, Blocks.AIR);
			}
		} finally {
			player.stopUsingItem();
			ConstructionTests.remove(helper, player);
			clearEntities(helper);
		}
		SpaceCraft.LOGGER.info("[DrillBlocks] clic droit de la foreuse sur {} blocs forables dont {} minerais : {} blocs gardent leur usage{}",
			tried, ores, kept.size(), kept.stream().map(entry -> System.lineSeparator() + "  " + entry).reduce("", String::concat));
		helper.assertTrue(tried > 311 && ores >= 30, "blocs forables essayés : " + tried + " (311 avant le 2026-12-16), minerais : " + ores);
		for (Block witness : List.of(Blocks.OBSIDIAN, Blocks.CHEST, Blocks.OAK_LOG, Blocks.WOOL.white())) {
			helper.assertTrue(clicked.contains(witness), "bloc témoin absent des blocs forables : " + name(witness.defaultBlockState()));
		}
		helper.assertTrue(failures.isEmpty(), "le clic droit ne démarre pas la foreuse sur : " + String.join(", ", failures));
		helper.assertTrue(kept.stream().anyMatch(entry -> entry.startsWith("copper_door")), "porte en cuivre : foreuse en main, elle ne s'ouvre plus");
		helper.succeed();
	}

	/**
	 * Tous les minerais ({@code #c:ores} : vanilla, mod et autres mods), dans tous leurs états (redstone allumée comprise), se
	 * forent ; les blocs les plus durs, écartés jusqu'au 2026-12-16 par le plafond de dureté, aussi : obsidiennes, ancre de
	 * réapparition, bloc de netherite, débris antiques. Blocs écartés par la règle au journal.
	 */
	@GameTest(maxTicks = 20)
	public void everyOreStateIsDrillable(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(HAND_TARGET);
		List<String> refusedOres = new ArrayList<>();
		List<String> refusedOthers = new ArrayList<>();
		int ores = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (block.defaultBlockState().is(ConventionalBlockTags.ORES)) {
				ores++;
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					if (!DrillRules.drillableState(level, pos, state)) {
						refusedOres.add(state + " (dureté " + state.getDestroySpeed(level, pos) + ")");
					}
				}
			} else if (!DrillRules.drillableState(level, pos, block.defaultBlockState())) {
				refusedOthers.add(name(block.defaultBlockState()) + " (" + block.defaultBlockState().getDestroySpeed(level, pos) + ")");
			}
		}
		SpaceCraft.LOGGER.info("[DrillBlocks] {} minerais (#c:ores), {} états refusés ; autres blocs écartés : {}", ores, refusedOres.size(),
			String.join(", ", refusedOthers));
		helper.assertTrue(ores >= 30, "minerais du tag #c:ores : " + ores);
		helper.assertTrue(refusedOres.isEmpty(), "minerais que les foreuses écartent : " + String.join(", ", refusedOres));
		List<String> hard = new ArrayList<>();
		for (Block block : List.of(Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.RESPAWN_ANCHOR, Blocks.NETHERITE_BLOCK, Blocks.ANCIENT_DEBRIS)) {
			if (!DrillRules.drillableState(level, pos, block.defaultBlockState())) {
				hard.add(name(block.defaultBlockState()));
			}
		}
		helper.assertTrue(hard.isEmpty(), "blocs durs écartés : " + hard);
		helper.succeed();
	}

	/**
	 * Balayage du registre (2026-12-16) : chaque bloc vanilla que la règle épargne est de l'air, un fluide (eau, lave, colonne de
	 * bulles), du tag {@code spacecraft:drill_immune} (bedrock, barrière, cadre et portails de l'End, blocs de commande, de
	 * structure et de test, lumière, ardoise renforcée, piston en mouvement…) ou le portail du Nether (dureté négative) ; chaque
	 * bloc de grille du mod est épargné (et, côté mod, rien d'autre que des blocs internes de rendu incassables, jamais posés :
	 * tube de piston). Des blocs témoins (obsidiennes, conteneurs, bois, verre, feuilles, toile, porte, lit,
	 * piston, boîte de Shulker…) se forent. Liste complète des blocs épargnés au journal.
	 */
	@GameTest(maxTicks = 20)
	public void drillRuleSparesOnlyUnbreakableBlocks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(HAND_TARGET);
		List<String> spared = new ArrayList<>();
		List<String> unexpected = new ArrayList<>();
		List<String> modDrillable = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			BlockState state = block.defaultBlockState();
			Identifier id = BuiltInRegistries.BLOCK.getKey(block);
			boolean drillable = DrillRules.drillableState(level, pos, state);
			if (drillable) {
				if (block instanceof Constructible) {
					unexpected.add(id + " (bloc de grille du mod forable)");
				}
				if (id.getNamespace().equals(SpaceCraft.MOD_ID)) {
					modDrillable.add(id.getPath());
				}
				continue;
			}
			spared.add(id.toString());
			// Mod : blocs de grille, et blocs internes de rendu incassables (tube de piston), jamais posés.
			boolean expected = state.isAir() || block instanceof LiquidBlock || block instanceof BubbleColumnBlock || state.is(DrillRules.DRILL_IMMUNE)
				|| block == Blocks.NETHER_PORTAL || block == Blocks.MOVING_PISTON || block instanceof Constructible
				|| id.getNamespace().equals(SpaceCraft.MOD_ID) && state.getDestroySpeed(level, pos) < 0.0F;
			if (!expected) {
				unexpected.add(id + " (dureté " + state.getDestroySpeed(level, pos) + ")");
			}
		}
		List<String> refusedWitnesses = new ArrayList<>();
		for (Block block : List.of(Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.CHEST, Blocks.ENDER_CHEST, Blocks.FURNACE, Blocks.BARREL,
			Blocks.OAK_LOG, Blocks.WOOL.white(), Blocks.GLASS, Blocks.OAK_LEAVES, Blocks.COBWEB, Blocks.MELON, Blocks.BOOKSHELF, Blocks.SPAWNER,
			Blocks.IRON_DOOR, Blocks.BED.red(), Blocks.PISTON, Blocks.PISTON_HEAD, Blocks.SHULKER_BOX, Blocks.LECTERN, Blocks.STONE_BRICKS,
			Blocks.IRON_BLOCK, Blocks.SHORT_GRASS, Blocks.TORCH, Blocks.KELP, Blocks.ANCIENT_DEBRIS, Blocks.RESPAWN_ANCHOR)) {
			if (!DrillRules.drillableState(level, pos, block.defaultBlockState())) {
				refusedWitnesses.add(name(block.defaultBlockState()));
			}
		}
		List<String> drilledSpared = new ArrayList<>();
		for (Block block : List.of(Blocks.BEDROCK, Blocks.BARRIER, Blocks.END_PORTAL_FRAME, Blocks.END_PORTAL, Blocks.END_GATEWAY, Blocks.NETHER_PORTAL,
			Blocks.REINFORCED_DEEPSLATE, Blocks.COMMAND_BLOCK, Blocks.STRUCTURE_BLOCK, Blocks.STRUCTURE_VOID, Blocks.JIGSAW, Blocks.LIGHT,
			Blocks.MOVING_PISTON, Blocks.WATER, Blocks.LAVA, Blocks.BUBBLE_COLUMN, Blocks.TEST_BLOCK, Blocks.AIR, ModBlocks.LIGHT_ARMOR_BLOCK,
			ModBlocks.SHIP_DRILL, ModBlocks.SMALL_CARGO_CONTAINER)) {
			if (DrillRules.drillableState(level, pos, block.defaultBlockState())) {
				drilledSpared.add(name(block.defaultBlockState()));
			}
		}
		SpaceCraft.LOGGER.info("[DrillBlocks] règle des foreuses : {} blocs épargnés : {} ; blocs du mod forables : {}", spared.size(),
			String.join(", ", spared), String.join(", ", modDrillable));
		helper.assertTrue(unexpected.isEmpty(), "blocs épargnés hors des blocs incassables et des fluides : " + unexpected);
		helper.assertTrue(refusedWitnesses.isEmpty(), "blocs témoins non forables : " + refusedWitnesses);
		helper.assertTrue(drilledSpared.isEmpty(), "blocs incassables, fluides ou de grille forables : " + drilledSpared);
		helper.succeed();
	}

	private static void line(StringBuilder table, String name, HandOutcome outcome, List<String> errors) {
		table.append(String.format(Locale.ROOT, "%n  %-34s clic %-5s %-8s %-22s xp %-2d %s", name,
			outcome.started() ? "fore" : outcome.menu() ? "menu" : "rien", outcome.drilled() ? "foré" : "en place", describe(outcome.loot()),
			outcome.experience(), errors.isEmpty() ? "ok" : "ÉCART : " + String.join(", ", errors)));
	}

	// --- Foreuse de vaisseau --------------------------------------------------------------------------------------------------

	/**
	 * Foreuse du monde en marche continue, bloc par bloc devant elle (ticks de la foreuse enchaînés dans le même tick du jeu,
	 * comme {@code ShipToolGameTests#fourDrillsFitTheBudget}) : chaque bloc est foré, son butin rangé au cargo et l'expérience d'un
	 * minerai retenue pour le pilote (ou lâchée à la tête) ; les blocs épargnés restent, cargo vide, rien au sol.
	 */
	@GameTest(maxTicks = 40)
	public void shipDrillTakesEveryOreAndBlock(GameTestHelper helper) {
		ShipToolGameTests.WorldRig rig = ShipToolGameTests.worldRig(helper, ModBlocks.SHIP_DRILL, WORLD_DRILL, true);
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(SHIP_TARGET);
		// Quelques ticks : réseau électrique résolu, foreuse alimentée.
		helper.runAfterDelay(5, () -> {
			ShipToolBlockEntity tool = rig.tool();
			GridContext context = tool.gridContext();
			helper.assertTrue(context != null, "foreuse sans grille");
			List<String> failures = new ArrayList<>();
			StringBuilder table = new StringBuilder();
			List<Case> all = new ArrayList<>(cases());
			all.addAll(spared());
			AABB area = helper.getBounds().inflate(2.0);
			for (Case expected : all) {
				rig.cargo().clearContent();
				clearEntities(helper);
				int pending = tool.pendingExperience();
				helper.setBlock(SHIP_TARGET, expected.state());
				int ticks = 0;
				while (ticks < MAX_TICKS && !level.getBlockState(pos).isAir()) {
					tool.serverTick(context);
					ticks++;
				}
				boolean drilled = level.getBlockState(pos).isAir();
				Map<Item, Integer> loot = contents(rig.cargo());
				int ground = 0;
				for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
					ground += entity.getItem().getCount();
				}
				// Sans pilote : expérience retenue, ou lâchée en orbes à la tête si c'est un tick de lâcher.
				int experience = tool.pendingExperience() - pending + OreExperienceGameTests.orbExperience(level, area);
				List<String> errors = new ArrayList<>();
				if (ground > 0) {
					errors.add(ground + " objets au sol");
				}
				if (expected.spared()) {
					if (drilled) {
						errors.add("foré");
					}
					if (!loot.isEmpty()) {
						errors.add("butin " + describe(loot));
					}
				} else if (!drilled) {
					errors.add("non foré (" + tool.status() + ")");
				} else {
					String lootError = expected.lootError(loot);
					if (lootError != null) {
						errors.add(lootError);
					}
					String experienceError = expected.experienceError(experience);
					if (experienceError != null) {
						errors.add(experienceError);
					}
				}
				table.append(String.format(Locale.ROOT, "%n  %-34s %-8s %3d ticks  %-22s xp %-2d %s", expected.name(), drilled ? "foré" : "en place", ticks,
					describe(loot), experience, errors.isEmpty() ? "ok" : "ÉCART : " + String.join(", ", errors)));
				if (!errors.isEmpty()) {
					failures.add(expected.name() + " : " + String.join(", ", errors));
				}
				helper.setBlock(SHIP_TARGET, Blocks.AIR);
			}
			rig.cargo().clearContent();
			clearEntities(helper);
			SpaceCraft.LOGGER.info("[DrillBlocks] foreuse de vaisseau, {} écarts :{}", failures.size(), table);
			helper.assertTrue(failures.isEmpty(), "foreuse de vaisseau : " + String.join(" ; ", failures));
			helper.succeed();
		});
	}

	// --- Aucune duplication ---------------------------------------------------------------------------------------------------

	/** Ajoute une pile au recensement, contenu porté compris (boîte de Shulker), sans la foreuse à main. */
	private static void count(Map<String, Integer> census, ItemStack stack) {
		if (stack.isEmpty() || stack.is(ModItems.HAND_DRILL)) {
			return;
		}
		census.merge(key(stack.getItem()), stack.getCount(), Integer::sum);
		ItemContainerContents carried = stack.get(DataComponents.CONTAINER);
		if (carried != null) {
			carried.nonEmptyItemCopyStream().forEach(inner -> count(census, inner));
		}
	}

	/**
	 * Recensement des objets du monde autour du test : blocs à contenu encore posés (leur objet et leur contenu, livre d'un
	 * pupitre compris), inventaires donnés et objets au sol de la structure.
	 */
	private static Map<String, Integer> census(GameTestHelper helper, List<BlockPos> blocks, List<Container> inventories) {
		Map<String, Integer> census = new TreeMap<>();
		for (BlockPos relative : blocks) {
			BlockState state = helper.getBlockState(relative);
			if (state.isAir()) {
				continue;
			}
			count(census, new ItemStack(state.getBlock()));
			BlockEntity blockEntity = helper.getLevel().getBlockEntity(helper.absolutePos(relative));
			if (blockEntity instanceof Container container) {
				for (int slot = 0; slot < container.getContainerSize(); slot++) {
					count(census, container.getItem(slot));
				}
			} else if (blockEntity instanceof LecternBlockEntity lectern) {
				count(census, lectern.getBook());
			}
		}
		for (Container inventory : inventories) {
			for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
				count(census, inventory.getItem(slot));
			}
		}
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(3.0))) {
			count(census, entity.getItem());
		}
		return census;
	}

	private static void fill(GameTestHelper helper, BlockPos relative, ItemStack... stacks) {
		Container container = (Container) helper.getBlockEntity(relative, BlockEntity.class);
		for (int slot = 0; slot < stacks.length; slot++) {
			container.setItem(slot * 3, stacks[slot]);
		}
	}

	private static void lectern(GameTestHelper helper, BlockPos relative) {
		helper.setBlock(relative, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true));
		helper.getBlockEntity(relative, LecternBlockEntity.class).setBook(new ItemStack(Items.WRITABLE_BOOK));
	}

	private static BlockState chest(ChestType type) {
		return Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, type);
	}

	/**
	 * Foreuse à main dans une sphère de blocs à contenu : coffre simple, double coffre (chaque moitié son contenu), boîte de
	 * Shulker garnie, pupitre avec un livre. Tout est foré, et le recensement des objets (blocs posés et leur contenu, inventaire,
	 * objets au sol) est le même avant et après : rien de doublé ni de perdu. La boîte garde son contenu.
	 */
	@GameTest(maxTicks = 20)
	public void handDrilledContainersNeverDuplicate(GameTestHelper helper) {
		BlockPos left = new BlockPos(2, 3, 1);
		BlockPos right = HAND_TARGET;
		BlockPos single = new BlockPos(3, 3, 2);
		BlockPos shulker = new BlockPos(4, 3, 1);
		BlockPos lectern = new BlockPos(3, 2, 1);
		List<BlockPos> blocks = List.of(left, right, single, shulker, lectern);
		helper.setBlock(left, chest(ChestType.LEFT));
		helper.setBlock(right, chest(ChestType.RIGHT));
		fill(helper, left, new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.REDSTONE, 20));
		fill(helper, right, new ItemStack(Items.GOLD_INGOT, 33), new ItemStack(Items.REDSTONE, 7));
		helper.setBlock(single, chest(ChestType.SINGLE));
		fill(helper, single, new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.COAL, 64), new ItemStack(Items.APPLE, 3));
		helper.setBlock(shulker, Blocks.SHULKER_BOX);
		fill(helper, shulker, new ItemStack(Items.EMERALD, 9), new ItemStack(Items.COBBLESTONE, 64));
		lectern(helper, lectern);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Map<String, Integer> before = census(helper, blocks, List.of(player.getInventory()));
			Vec3 hit = HandToolGameTests.aimDrill(helper, player);
			int ticks = HandToolGameTests.drill(helper, player, hit, blocks.stream().map(helper::absolutePos).toList());
			for (BlockPos pos : blocks) {
				helper.assertTrue(helper.getBlockState(pos).isAir(), "bloc à contenu non foré en " + ticks + " ticks : " + pos.toShortString());
			}
			Map<String, Integer> after = census(helper, blocks, List.of(player.getInventory()));
			SpaceCraft.LOGGER.info("[DrillBlocks] foreuse à main, blocs à contenu en {} ticks : avant {}, après {}", ticks, before, after);
			helper.assertValueEqual(after, before, "recensement des objets (rien de doublé ni de perdu)");
			helper.assertValueEqual(TopologyTests.count(player.getInventory(), Items.SHULKER_BOX), 1, "boîte de Shulker à l'inventaire");
			helper.assertValueEqual(TopologyTests.count(player.getInventory(), Items.EMERALD), 0, "contenu de la boîte sorti de la boîte");
		} finally {
			ConstructionTests.remove(helper, player);
			clearEntities(helper);
		}
		helper.succeed();
	}

	/**
	 * Foreuse de vaisseau devant des blocs à contenu : coffre simple, une moitié de double coffre (l'autre hors de la zone),
	 * boîte de Shulker garnie, pupitre avec un livre. Tout ce qui est dans la zone est foré et rangé au cargo ; la moitié hors de
	 * la zone redevient un coffre simple et garde son propre contenu ; le recensement des objets (blocs posés et leur contenu,
	 * cargo, tampon de la foreuse, objets au sol) est le même avant et après, rien au sol.
	 */
	@GameTest(maxTicks = 100)
	public void shipDrilledContainersNeverDuplicate(GameTestHelper helper) {
		BlockPos toolPos = new BlockPos(2, 1, 3);
		ShipToolGameTests.WorldRig rig = ShipToolGameTests.worldRig(helper, ModBlocks.SHIP_DRILL, toolPos, true);
		BlockPos single = new BlockPos(3, 0, 2);
		BlockPos left = new BlockPos(4, 1, 4);
		BlockPos right = new BlockPos(5, 1, 4);
		BlockPos shulker = new BlockPos(3, 2, 2);
		BlockPos lectern = new BlockPos(3, 2, 4);
		List<BlockPos> blocks = List.of(single, left, right, shulker, lectern);
		helper.setBlock(single, chest(ChestType.SINGLE));
		fill(helper, single, new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.COAL, 64), new ItemStack(Items.APPLE, 3));
		helper.setBlock(left, chest(ChestType.LEFT));
		helper.setBlock(right, chest(ChestType.RIGHT));
		fill(helper, left, new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.REDSTONE, 20));
		fill(helper, right, new ItemStack(Items.GOLD_INGOT, 33), new ItemStack(Items.REDSTONE, 7));
		helper.setBlock(shulker, Blocks.SHULKER_BOX);
		fill(helper, shulker, new ItemStack(Items.EMERALD, 9), new ItemStack(Items.COBBLESTONE, 64));
		lectern(helper, lectern);
		Map<String, Integer> before = census(helper, blocks, List.of(rig.cargo(), rig.tool()));
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (BlockPos pos : List.of(single, left, shulker, lectern)) {
					helper.assertTrue(helper.getBlockState(pos).isAir(), "bloc à contenu non foré : " + pos.toShortString() + " (" + rig.tool().status() + ")");
				}
			})
			.thenExecuteAfter(2, () -> {
				Map<String, Integer> after = census(helper, blocks, List.of(rig.cargo(), rig.tool()));
				SpaceCraft.LOGGER.info("[DrillBlocks] foreuse de vaisseau, blocs à contenu : avant {}, après {}", before, after);
				helper.assertValueEqual(after, before, "recensement des objets (rien de doublé ni de perdu)");
				BlockState rest = helper.getBlockState(right);
				helper.assertTrue(rest.is(Blocks.CHEST) && rest.getValue(ChestBlock.TYPE) == ChestType.SINGLE, "autre moitié redevenue simple : " + rest);
				Container remaining = (Container) helper.getBlockEntity(right, BlockEntity.class);
				helper.assertValueEqual(TopologyTests.count(remaining, Items.GOLD_INGOT), 33, "or de l'autre moitié");
				helper.assertValueEqual(TopologyTests.count(remaining, null), 40, "rien d'autre dans l'autre moitié");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.SHULKER_BOX), 1, "boîte de Shulker au cargo");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.EMERALD), 0, "contenu de la boîte resté dans la boîte");
				helper.assertValueEqual(TopologyTests.count(rig.cargo(), Items.WRITABLE_BOOK), 1, "livre du pupitre au cargo");
				helper.assertTrue(rig.tool().isEmpty(), "rien au tampon");
				int ground = helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(3.0)).size();
				helper.assertValueEqual(ground, 0, "rien au sol");
			})
			.thenSucceed();
	}
}
