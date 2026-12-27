package com.spacecraft.client.datagen;

import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.ModTags;
import com.spacecraft.ship.interact.ShipInteractionRules;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.tags.TagAppender;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Tags conventionnels {@code c:} (minerais, matériaux bruts et leurs blocs, lingots) pour la compatibilité inter-mods, et tag
 * {@code spacecraft:ship_placeable} des blocs vanilla posables à bord.
 */
public class ModItemTagProvider extends FabricTagsProvider.ItemTagsProvider {
	public ModItemTagProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries, ModBlockTagProvider blockTags) {
		super(output, registries, blockTags);
	}

	@Override
	protected void addTags(HolderLookup.Provider registries) {
		copy(ConventionalBlockTags.ORES, ConventionalItemTags.ORES);
		copy(ConventionalBlockTags.ORES_IN_GROUND_STONE, ConventionalItemTags.ORES_IN_GROUND_STONE);
		copy(ConventionalBlockTags.ORES_IN_GROUND_DEEPSLATE, ConventionalItemTags.ORES_IN_GROUND_DEEPSLATE);
		copy(ConventionalBlockTags.STORAGE_BLOCKS, ConventionalItemTags.STORAGE_BLOCKS);

		for (OreType ore : OreType.values()) {
			copy(ModBlockTagProvider.oreTag(ore), conventional("ores/" + ore.material()));
			copy(ModBlockTagProvider.rawBlockTag(ore), conventional("storage_blocks/" + ore.rawId()));

			TagKey<Item> raw = conventional("raw_materials/" + ore.material());
			builder(raw).add(key(ModItems.raw(ore)));
			builder(ConventionalItemTags.RAW_MATERIALS).addTag(raw);

			if (ore.refinesToIngot()) {
				TagKey<Item> ingot = conventional("ingots/" + ore.material());
				builder(ingot).add(key(ModItems.refined(ore)));
				builder(ConventionalItemTags.INGOTS).addTag(ingot);
			}
		}

		// Glace électrolysable (générateur O2/H2, kit de survie).
		add(builder(ModTags.ICE_SOURCES), Items.ICE, Items.PACKED_ICE, Items.BLUE_ICE);

		// Blocs vanilla posables à bord d'un vaisseau (nos blocs le sont tous) : blocs pleins dont l'état de pose ne lit
		// que le contexte local (face cliquée, regard), jamais les voisins du monde (ARCHITECTURE, risque 8).
		// Bétons : en 26.2, une collection par couleur (Items.CONCRETE) au lieu d'un champ par couleur.
		add(builder(ShipInteractionRules.SHIP_PLACEABLE),
			Items.STONE, Items.COBBLESTONE, Items.STONE_BRICKS, Items.SMOOTH_STONE, Items.DEEPSLATE_BRICKS, Items.GLASS, Items.IRON_BLOCK,
				Items.CONCRETE.pick(DyeColor.WHITE), Items.CONCRETE.pick(DyeColor.LIGHT_GRAY), Items.CONCRETE.pick(DyeColor.GRAY),
				Items.CONCRETE.pick(DyeColor.BLACK), Items.GLOWSTONE, Items.SEA_LANTERN,
				Items.CRAFTING_TABLE, Items.FURNACE, Items.BLAST_FURNACE, Items.SMOKER)
			.addOptionalTag(ItemTags.PLANKS)
			.addOptionalTag(ItemTags.LOGS)
			.addOptionalTag(ItemTags.WOOL);

		// Raccourci de construction : jamais un vrai objet, caché des visionneuses de recettes (convention commune).
		builder(ConventionalItemTags.HIDDEN_FROM_RECIPE_VIEWERS).add(key(ModItems.CONSTRUCTION_SHORTCUT));
	}

	/** Clé de registre d'un objet : depuis 26.2, un {@link TagAppender} ne prend plus que des clés (ni objets, ni conversion). */
	private static ResourceKey<Item> key(Item item) {
		return item.builtInRegistryHolder().key();
	}

	/** Ajoute des objets au tag, par leur clé de registre, dans l'ordre. */
	private static TagAppender<Item> add(TagAppender<Item> appender, Item... items) {
		for (Item item : items) {
			appender.add(key(item));
		}
		return appender;
	}

	private static TagKey<Item> conventional(String path) {
		return TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", path));
	}
}
