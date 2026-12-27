package com.spacecraft.client.datagen;

import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.item.DrillRules;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.pressure.PressureTags;
import com.spacecraft.registry.ModBlocks;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.tags.TagAppender;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

public class ModBlockTagProvider extends FabricTagsProvider.BlockTagsProvider {
	public ModBlockTagProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	/** Clé de registre d'un bloc : depuis 26.2, un {@link TagAppender} ne prend plus que des clés (ni objets, ni conversion). */
	static ResourceKey<Block> key(Block block) {
		return block.builtInRegistryHolder().key();
	}

	/** Ajoute des blocs au tag, par leur clé de registre, dans l'ordre. */
	private static TagAppender<Block> add(TagAppender<Block> appender, Block... blocks) {
		for (Block block : blocks) {
			appender.add(key(block));
		}
		return appender;
	}

	/** Tag conventionnel {@code c:ores/<matériau>}. */
	static TagKey<Block> oreTag(OreType ore) {
		return TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "ores/" + ore.material()));
	}

	/** Tag conventionnel {@code c:storage_blocks/raw_<matériau>} (comme {@code raw_iron} chez Fabric). */
	static TagKey<Block> rawBlockTag(OreType ore) {
		return TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "storage_blocks/" + ore.rawId()));
	}

	@Override
	protected void addTags(HolderLookup.Provider registries) {
		TagAppender<Block> pickaxe = builder(BlockTags.MINEABLE_WITH_PICKAXE);
		TagAppender<Block> stoneTool = builder(BlockTags.NEEDS_STONE_TOOL);
		TagAppender<Block> ironTool = builder(BlockTags.NEEDS_IRON_TOOL);

		for (OreType ore : OreType.values()) {
			Block stoneOre = ModBlocks.ore(ore);
			Block deepslateOre = ModBlocks.deepslateOre(ore);
			add(pickaxe, stoneOre, deepslateOre);
			// Comme vanilla : courant → pioche en pierre (fer, cuivre) ; plus rare → pioche en fer (or, diamant).
			add(ore.rarity() == OreType.Rarity.COMMON ? stoneTool : ironTool, stoneOre, deepslateOre);

			add(builder(oreTag(ore)), stoneOre, deepslateOre);
			builder(ConventionalBlockTags.ORES).addTag(oreTag(ore));
			add(builder(ConventionalBlockTags.ORES_IN_GROUND_STONE), stoneOre);
			add(builder(ConventionalBlockTags.ORES_IN_GROUND_DEEPSLATE), deepslateOre);

			// Bloc de minerai brut : pioche du minerai (vanilla : fer et cuivre bruts → pierre, or brut → fer) ; pas un minerai (c:ores).
			Block rawBlock = ModBlocks.rawBlock(ore);
			add(pickaxe, rawBlock);
			add(ore.rarity() == OreType.Rarity.COMMON ? stoneTool : ironTool, rawBlock);
			add(builder(rawBlockTag(ore)), rawBlock);
			builder(ConventionalBlockTags.STORAGE_BLOCKS).addTag(rawBlockTag(ore));
		}

		add(pickaxe, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.LIGHT_ARMOR_SLOPE, ModBlocks.HEAVY_ARMOR_BLOCK, ModBlocks.WINDOW_BLOCK);
		add(stoneTool, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.LIGHT_ARMOR_SLOPE);
		add(ironTool, ModBlocks.HEAVY_ARMOR_BLOCK);
		// Formes : comme leur cube (pioche ; pierre pour l'armure légère, fer pour la lourde, sans niveau pour la vitre).
		for (ArmorShape shape : ArmorShape.values()) {
			Block light = ModBlocks.armorShape(ArmorMaterial.LIGHT, shape);
			Block heavy = ModBlocks.armorShape(ArmorMaterial.HEAVY, shape);
			add(pickaxe, light, heavy, ModBlocks.armorShape(ArmorMaterial.WINDOW, shape));
			add(stoneTool, light);
			add(ironTool, heavy);
		}
		ModBlocks.FUNCTIONAL.forEach(block -> add(pickaxe, block));
		ModBlocks.SHIP_PARTS.forEach(block -> add(pickaxe, block));
		ModBlocks.LIFE_SUPPORT.forEach(block -> add(pickaxe, block));
		ModBlocks.UTILITY.forEach(block -> add(pickaxe, block));
		ModBlocks.DOOR_BLOCKS.forEach(block -> add(pickaxe, block));
		ModBlocks.DOCKING.forEach(block -> add(pickaxe, block));
		ModBlocks.LOGIC.forEach(block -> add(pickaxe, block));
		ModBlocks.SHIP_TOOLS.forEach(block -> add(pickaxe, block));
		ModBlocks.BLUEPRINTS.forEach(block -> add(pickaxe, block));
		ModBlocks.MECHANICAL.forEach(block -> add(pickaxe, block));
		ModBlocks.WHEELS.forEach(block -> add(pickaxe, block));
		ModBlocks.JOINT_HEADS.forEach(block -> add(pickaxe, block));
		ModBlocks.WEAPONS.forEach(block -> add(pickaxe, block));
		ModBlocks.SHIELDS.forEach(block -> add(pickaxe, block));
		ModBlocks.LEGACY_ONE_CELL.forEach(block -> add(pickaxe, outOfTab(block)));
		add(pickaxe, ModBlocks.TEST_FOOTPRINT);

		addGridMembers();
		addPressureTags();

		// Foreuses (P4, P9, 2026-12-16) : elles minent tout (DrillRules), sauf fluides, blocs de grille du mod et de station,
		// blocs d'opérateur et de dureté négative, et ce tag : les blocs que le Wither ne casse pas (bedrock, barrière, cadre et
		// portails de l'End, ardoise renforcée, lumière…) plus le vide de structure (dureté 0). Les glaces sont rendues entières
		// (futur générateur O2/H2).
		// Voile d'un champ de force : seul son cadre le retire.
		add(builder(BlockTags.WITHER_IMMUNE), ModBlocks.FORCE_FIELD);
		add(builder(BlockTags.DRAGON_IMMUNE), ModBlocks.FORCE_FIELD);
		add(builder(DrillRules.DRILL_IMMUNE).addOptionalTag(BlockTags.WITHER_IMMUNE), Blocks.STRUCTURE_VOID);
		add(builder(HandDrill.DRILL_WHOLE_BLOCK), Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE);
		// Clic droit à la foreuse sur un minerai : forage, pas l'usage du bloc (le minerai de redstone s'allumait, 2026-10-28).
		builder(HandDrill.DRILL_OVERRIDES_USE).addOptionalTag(ConventionalBlockTags.ORES);
	}

	/** Bloc du couple de {@code legacy} que les listes d'onglet ne contiennent pas : l'ancien une fois remplacé, le successeur avant. */
	private static Block outOfTab(Block legacy) {
		return BlockSuccessors.current(legacy) == legacy ? BlockSuccessors.successor(legacy) : legacy;
	}

	/**
	 * Étanchéité (P7) : les tags l'emportent sur la forme de collision. Une vitre est une cloison au milieu de la case, que le
	 * modèle à la case ne peut pas représenter : la case vitrée devient une paroi. Feuilles, tapis, échelle et échafaudage ont
	 * une face pleine par leur forme mais ne ferment pas une pièce. Surchargeables par datapack.
	 */
	private void addPressureTags() {
		builder(PressureTags.AIRTIGHT).addOptionalTag(ConventionalBlockTags.GLASS_PANES);
		add(builder(PressureTags.NOT_AIRTIGHT)
			.addOptionalTag(BlockTags.LEAVES)
			.addOptionalTag(BlockTags.WOOL_CARPETS),
			Blocks.MOSS_CARPET, Blocks.PALE_MOSS_CARPET, Blocks.LADDER, Blocks.SCAFFOLDING);
	}

	/**
	 * {@code spacecraft:grid_member} : nos blocs de construction et fonctionnels, plus des blocs vanilla
	 * « de construction » (métal, verre, béton, briques, bois ouvré, laine, éclairage, trappes, tonneaux).
	 * Ni terrain naturel, ni minerais, ni blocs à rendu spécial (coffres) ou en deux parties (portes, lits),
	 * car ces blocs ne peuvent pas être embarqués proprement sur un vaisseau. Ni blocs de minerai brut : ceux de
	 * vanilla n'y sont pas, les nôtres suivent la même règle.
	 *
	 * <p>Pistons : nos blocs sont immobiles ({@code PushReaction.BLOCK}). Les blocs vanilla de la liste
	 * restent poussables, mais on les garde (ils servent aussi à construire les vaisseaux) : un piston
	 * qui en déplace en boucle ne coûte pas plus qu'un joueur, car l'ajout contre une grille est
	 * incrémental et la reconstruction d'une grille limitée à une par {@code StaticGridManager.REBUILD_COOLDOWN}.
	 *
	 * <p>Cuivre : en 26.2, chaque bloc de cuivre est une collection par état d'oxydation ; on garde, comme en 26.1, le seul bloc
	 * neuf non ciré ({@code weathering().unaffected()}).
	 */
	private void addGridMembers() {
		TagAppender<Block> grid = builder(GridMembership.GRID_MEMBER);
		add(grid, ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.LIGHT_ARMOR_SLOPE, ModBlocks.HEAVY_ARMOR_BLOCK, ModBlocks.WINDOW_BLOCK);
		ModBlocks.ARMOR_SHAPES.forEach(block -> add(grid, block));
		ModBlocks.FUNCTIONAL.forEach(block -> add(grid, block));
		ModBlocks.SHIP_PARTS.forEach(block -> add(grid, block));
		ModBlocks.LIFE_SUPPORT.forEach(block -> add(grid, block));
		ModBlocks.UTILITY.forEach(block -> add(grid, block));
		ModBlocks.DOOR_BLOCKS.forEach(block -> add(grid, block));
		ModBlocks.DOCKING.forEach(block -> add(grid, block));
		ModBlocks.LOGIC.forEach(block -> add(grid, block));
		ModBlocks.SHIP_TOOLS.forEach(block -> add(grid, block));
		ModBlocks.BLUEPRINTS.forEach(block -> add(grid, block));
		ModBlocks.MECHANICAL.forEach(block -> add(grid, block));
		ModBlocks.WHEELS.forEach(block -> add(grid, block));
		ModBlocks.JOINT_HEADS.forEach(block -> add(grid, block));
		ModBlocks.WEAPONS.forEach(block -> add(grid, block));
		ModBlocks.SHIELDS.forEach(block -> add(grid, block));
		ModBlocks.LEGACY_ONE_CELL.forEach(block -> add(grid, outOfTab(block)));
		// Bloc de test des blocs de plusieurs cases (MULTICELL_DESIGN, étape 5) : membre de grille comme un bloc fonctionnel.
		add(grid, ModBlocks.TEST_FOOTPRINT);
		add(grid,
			Blocks.IRON_BLOCK, Blocks.IRON_BARS, Blocks.IRON_TRAPDOOR, Blocks.IRON_CHAIN,
			Blocks.COPPER_BLOCK.weathering().unaffected(), Blocks.CUT_COPPER.weathering().unaffected(),
			Blocks.CUT_COPPER_SLAB.weathering().unaffected(), Blocks.CUT_COPPER_STAIRS.weathering().unaffected(),
			Blocks.COPPER_GRATE.weathering().unaffected(),
			Blocks.GLASS, Blocks.GLASS_PANE, Blocks.TINTED_GLASS,
			Blocks.BRICKS, Blocks.STONE_BRICKS, Blocks.DEEPSLATE_BRICKS, Blocks.DEEPSLATE_TILES, Blocks.POLISHED_DEEPSLATE,
			Blocks.SMOOTH_STONE, Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ, Blocks.QUARTZ_PILLAR,
			Blocks.REDSTONE_LAMP, Blocks.SEA_LANTERN, Blocks.LANTERN, Blocks.SOUL_LANTERN, Blocks.COPPER_BULB.weathering().unaffected(),
			Blocks.BARREL,
			Blocks.CRAFTING_TABLE, Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.SMOKER);
		grid.addOptionalTag(BlockTags.PLANKS)
			.addOptionalTag(BlockTags.SLABS)
			.addOptionalTag(BlockTags.STAIRS)
			.addOptionalTag(BlockTags.WOOL)
			.addOptionalTag(BlockTags.WOOL_CARPETS)
			.addOptionalTag(BlockTags.TRAPDOORS);
		grid.addOptionalTag(ConventionalBlockTags.GLASS_BLOCKS)
			.addOptionalTag(ConventionalBlockTags.GLASS_PANES)
			.addOptionalTag(ConventionalBlockTags.CONCRETES)
			.addOptionalTag(ConventionalBlockTags.GLAZED_TERRACOTTAS);
	}
}
