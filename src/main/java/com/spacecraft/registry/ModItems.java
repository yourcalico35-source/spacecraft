package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.content.item.ConstructionShortcutItem;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.content.item.GridConverterItem;
import com.spacecraft.content.item.GrinderItem;
import com.spacecraft.content.item.HandDrillItem;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.core.OreType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.UseEffects;

/** Items simples : minerais bruts, produits raffinés et composants. */
public final class ModItems {
	private static final Map<OreType, Item> RAW_ORES = registerPerOre(OreType::rawId);
	private static final Map<OreType, Item> REFINED = registerPerOre(OreType::refinedId);

	public static final Item REFINED_GRAVEL = register("refined_gravel");

	public static final Item STEEL_PLATE = register("steel_plate");
	public static final Item INTERIOR_PLATE = register("interior_plate");
	public static final Item CONSTRUCTION_COMPONENT = register("construction_component");
	public static final Item METAL_GRID = register("metal_grid");
	public static final Item GIRDER = register("girder");
	public static final Item SMALL_STEEL_TUBE = register("small_steel_tube");
	public static final Item LARGE_STEEL_TUBE = register("large_steel_tube");
	public static final Item MOTOR = register("motor");
	public static final Item COMPUTER = register("computer");
	public static final Item DISPLAY = register("display");
	public static final Item BULLETPROOF_GLASS = register("bulletproof_glass");
	public static final Item POWER_CELL = register("power_cell");
	public static final Item SOLAR_CELL = register("solar_cell");
	public static final Item REACTOR_COMPONENT = register("reactor_component");
	public static final Item THRUSTER_COMPONENT = register("thruster_component");
	public static final Item GRAVITY_COMPONENT = register("gravity_component");
	public static final Item MEDICAL_COMPONENT = register("medical_component");
	public static final Item RADIO_COMPONENT = register("radio_component");
	public static final Item DETECTOR_COMPONENT = register("detector_component");
	public static final Item SUPERCONDUCTOR = register("superconductor");

	/** Outil d'assemblage/désassemblage des vaisseaux. */
	public static final Item GRID_CONVERTER = register("grid_converter", GridConverterItem::new, new Item.Properties().stacksTo(1));

	// Outils de construction (P4) : utilisation continue sans ralentir le joueur (sprint permis, pas de vibration).
	public static final Item WELDER = register("welder", WelderItem::new, handToolProperties());
	public static final Item GRINDER = register("grinder", GrinderItem::new, handToolProperties());
	public static final Item HAND_DRILL = register("hand_drill", HandDrillItem::new, handToolProperties());
	public static final Item CONSTRUCTION_TOOL = register("construction_tool", ConstructionToolItem::new, new Item.Properties().stacksTo(1));

	/** Pistolet à peinture (docs/PAINT_DESIGN.md) : peint les armures et les vitres, au sol et à bord. */
	public static final Item PAINT_GUN = register("paint_gun", PaintGunItem::new, handToolProperties());

	/** Les 4 outils de construction, dans l'ordre de l'onglet créatif. */
	public static final List<Item> CONSTRUCTION_TOOLS = List.of(CONSTRUCTION_TOOL, WELDER, GRINDER, HAND_DRILL);

	/**
	 * Raccourci de construction (barre d'action, palette G) : outil de construction marqué, jamais un vrai objet. Il n'existe que
	 * dans la barre d'action du joueur ({@code ConstructionShortcuts}) ; ni recette, ni onglet créatif.
	 */
	public static final Item CONSTRUCTION_SHORTCUT = register("construction_shortcut", ConstructionShortcutItem::new,
		new Item.Properties().stacksTo(1));

	/** Bouteilles de gaz de la combinaison (P5) : vides à la fabrication. */
	public static final Item OXYGEN_BOTTLE = register("oxygen_bottle", properties -> new GasBottleItem(properties, GasType.OXYGEN),
		new Item.Properties().stacksTo(1).component(ModDataComponents.GAS_LITRES, 0.0F));
	public static final Item HYDROGEN_BOTTLE = register("hydrogen_bottle", properties -> new GasBottleItem(properties, GasType.HYDROGEN),
		new Item.Properties().stacksTo(1).component(ModDataComponents.GAS_LITRES, 0.0F));

	/** Les 20 composants, dans l'ordre de CONTENT.md. */
	public static final List<Item> COMPONENTS = List.of(
		STEEL_PLATE, INTERIOR_PLATE, CONSTRUCTION_COMPONENT, METAL_GRID, GIRDER,
		SMALL_STEEL_TUBE, LARGE_STEEL_TUBE, MOTOR, COMPUTER, DISPLAY, BULLETPROOF_GLASS,
		POWER_CELL, SOLAR_CELL, REACTOR_COMPONENT, THRUSTER_COMPONENT, GRAVITY_COMPONENT,
		MEDICAL_COMPONENT, RADIO_COMPONENT, DETECTOR_COMPONENT, SUPERCONDUCTOR
	);

	/** Plan (P9, lot 5) : vierge, capture un vaisseau ; écrit (référence à la bibliothèque du serveur), se charge dans un projecteur. */
	public static final Item BLUEPRINT = register("blueprint", BlueprintItem::new, new Item.Properties().stacksTo(16));

	/** Munitions (P9, lot 4) : caisse de 100 coups de gatling (pile de 16), missile (pile de 8). */
	public static final Item GATLING_AMMO = register("gatling_ammo", Item::new, new Item.Properties().stacksTo(16));
	public static final Item MISSILE = register("missile", Item::new, new Item.Properties().stacksTo(8));
	/** Munitions, dans l'ordre de l'onglet créatif. */
	public static final List<Item> AMMO = List.of(GATLING_AMMO, MISSILE);

	private ModItems() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}

	public static Item raw(OreType ore) {
		return RAW_ORES.get(ore);
	}

	public static Item refined(OreType ore) {
		return REFINED.get(ore);
	}

	/** Point d'enregistrement commun à tous les items du mod (y compris les BlockItem de {@link ModBlocks}). */
	static Item register(String name, Function<Item.Properties, Item> factory, Item.Properties properties) {
		ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, SpaceCraft.id(name));
		return Registry.register(BuiltInRegistries.ITEM, key, factory.apply(properties.setId(key)));
	}

	private static Item register(String name) {
		return register(name, Item::new, new Item.Properties());
	}

	private static Item.Properties handToolProperties() {
		return new Item.Properties().stacksTo(1).component(DataComponents.USE_EFFECTS, new UseEffects(true, false, 1.0F));
	}

	private static Map<OreType, Item> registerPerOre(Function<OreType, String> name) {
		Map<OreType, Item> items = new EnumMap<>(OreType.class);
		for (OreType ore : OreType.values()) {
			items.put(ore, register(name.apply(ore)));
		}
		return items;
	}
}
