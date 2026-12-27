package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.OreType;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/** Onglet créatif unique regroupant tout le contenu du mod. */
public final class ModCreativeTabs {
	public static final ResourceKey<CreativeModeTab> MAIN_KEY = ResourceKey.create(Registries.CREATIVE_MODE_TAB, SpaceCraft.id("main"));

	public static final CreativeModeTab MAIN = Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, MAIN_KEY,
		FabricCreativeModeTab.builder()
			.title(Component.translatable("itemGroup." + SpaceCraft.MOD_ID))
			.icon(() -> new ItemStack(ModItems.STEEL_PLATE))
			.displayItems(ModCreativeTabs::addContent)
			.build());

	private ModCreativeTabs() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}

	private static void addContent(CreativeModeTab.ItemDisplayParameters parameters, CreativeModeTab.Output output) {
		ModBlocks.FUNCTIONAL.forEach(output::accept);
		ModBlocks.LIFE_SUPPORT.forEach(output::accept);
		ModBlocks.UTILITY.forEach(output::accept);
		ModBlocks.SHIP_PARTS.forEach(output::accept);
		ModBlocks.ARMOR.forEach(output::accept);
		ModBlocks.DOORS.forEach(output::accept);
		ModBlocks.SHIELDS.forEach(output::accept);
		ModBlocks.DOCKING.forEach(output::accept);
		ModBlocks.LOGIC.forEach(output::accept);
		ModBlocks.SHIP_TOOLS.forEach(output::accept);
		ModBlocks.BLUEPRINTS.forEach(output::accept);
		output.accept(ModItems.BLUEPRINT);
		ModBlocks.MECHANICAL.forEach(output::accept);
		ModBlocks.WHEELS.forEach(output::accept);
		ModBlocks.WEAPONS.forEach(output::accept);
		ModItems.AMMO.forEach(output::accept);
		output.accept(ModItems.GRID_CONVERTER);
		ModItems.CONSTRUCTION_TOOLS.forEach(output::accept);
		output.accept(ModItems.PAINT_GUN);
		output.accept(ModItems.OXYGEN_BOTTLE);
		output.accept(ModItems.HYDROGEN_BOTTLE);
		ModItems.COMPONENTS.forEach(output::accept);
		for (OreType ore : OreType.values()) {
			output.accept(ModBlocks.ore(ore));
			output.accept(ModBlocks.deepslateOre(ore));
		}
		for (OreType ore : OreType.values()) {
			output.accept(ModItems.raw(ore));
		}
		for (OreType ore : OreType.values()) {
			output.accept(ModBlocks.rawBlock(ore));
		}
		for (OreType ore : OreType.values()) {
			output.accept(ModItems.refined(ore));
		}
		output.accept(ModItems.REFINED_GRAVEL);
	}
}
