package com.spacecraft.core.definition;

import com.spacecraft.core.definition.BlockDefinitions.GasTankDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions.Category;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import net.minecraft.world.item.Item;

/**
 * Valeurs et listes des blocs agrandis (BLOCS_GRANDE_TAILLE_DESIGN §5) : ce qui change par rapport à l'ancien bloc d'une case, dont la
 * constante est citée à chaque ligne. Tout ce qui n'est pas ici est lu dans {@link BlockDefinitions}, comme pour l'ancien.
 *
 * <p><b>Électricité : aucune valeur nouvelle.</b> Les panneaux, le moteur à hydrogène et le générateur O2/H2 agrandis produisent et
 * consomment ce que faisait l'ancien, pour la même liste, le même temps et la même masse totale.
 */
public final class LargeBlockDefinitions {
	// Réservoirs : deux cases, deux fois l'ancien (contenance, masse, liste, temps).
	/** 40 000 L et 4 t : 2 × {@link BlockDefinitions#OXYGEN_TANK}. */
	public static final GasTankDefinition OXYGEN_TANK = doubled(BlockDefinitions.OXYGEN_TANK);
	/** 100 000 L et 5 t : 2 × {@link BlockDefinitions#HYDROGEN_TANK}. */
	public static final GasTankDefinition HYDROGEN_TANK = doubled(BlockDefinitions.HYDROGEN_TANK);

	/** Grand conteneur : 81 rangées de neuf, 729 emplacements (ancien : 6 rangées, 54). Ne pas aller au-delà. */
	public static final int LARGE_CARGO_ROWS = 81;

	// Masses totales (kg), réparties sur les cases par BlockMass. Celles des autres blocs sont celles de l'ancien.
	/** 3 t : 2 × {@link BlockDefinitions#MEDICAL_ROOM}. */
	public static final double MEDICAL_ROOM_MASS_KG = 2 * BlockDefinitions.MEDICAL_ROOM.massKg();
	/** 1,6 t : 2 × {@link BlockDefinitions#BEACON}. */
	public static final double BEACON_MASS_KG = 2 * BlockDefinitions.BEACON.massKg();
	/** 3 t : 2 × {@link BlockDefinitions#ANTENNA}. */
	public static final double ANTENNA_MASS_KG = 2 * BlockDefinitions.ANTENNA.massKg();
	/** 5 t : 2 × {@link BlockDefinitions#SHIP_DRILL}. */
	public static final double SHIP_DRILL_MASS_KG = 2 * BlockDefinitions.SHIP_DRILL.massKg();
	/** 2 t (ancien : 700 kg). */
	public static final double LANDING_GEAR_MASS_KG = 2000.0;

	private LargeBlockDefinitions() {
	}

	private static GasTankDefinition doubled(GasTankDefinition old) {
		return new GasTankDefinition(2 * old.capacityLitres(), 2 * old.massKg());
	}

	/** Listes de construction des 18 blocs, après celles des anciens ({@link ConstructionDefinitions}). */
	static void declare() {
		Item steel = ModItems.STEEL_PLATE;
		Item interior = ModItems.INTERIOR_PLATE;
		Item construction = ModItems.CONSTRUCTION_COMPONENT;
		Item grid = ModItems.METAL_GRID;
		Item smallTube = ModItems.SMALL_STEEL_TUBE;
		Item largeTube = ModItems.LARGE_STEEL_TUBE;
		Item motor = ModItems.MOTOR;
		Item computer = ModItems.COMPUTER;

		// Même liste et même temps que l'ancien.
		ConstructionDefinitions.defineLike(ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.SOLAR_PANEL, 1);
		ConstructionDefinitions.defineLike(ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL, 1);
		ConstructionDefinitions.defineLike(ModBlocks.HYDROGEN_ENGINE_1X1X2, ModBlocks.HYDROGEN_ENGINE, 1);
		ConstructionDefinitions.defineLike(ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, 1);
		ConstructionDefinitions.defineLike(ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_WELDER, 1);
		ConstructionDefinitions.defineLike(ModBlocks.SHIP_GRINDER_1X1X2, ModBlocks.SHIP_GRINDER, 1);
		ConstructionDefinitions.defineLike(ModBlocks.PISTON_1X1X2, ModBlocks.PISTON, 1);
		// Réservoirs : liste et temps doublés, comme la contenance.
		ConstructionDefinitions.defineLike(ModBlocks.OXYGEN_TANK_1X2X1, ModBlocks.OXYGEN_TANK, 2);
		ConstructionDefinitions.defineLike(ModBlocks.HYDROGEN_TANK_1X2X1, ModBlocks.HYDROGEN_TANK, 2);
		// Listes propres.
		ConstructionDefinitions.define(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, Category.LOGISTICS, 24)
			.with(interior, 30).with(construction, 8).with(grid, 4).with(smallTube, 5).with(motor, 2).critical(computer, 2).with(interior, 6);
		ConstructionDefinitions.define(ModBlocks.MEDICAL_ROOM_2X1X2, Category.LIFE_SUPPORT, 20)
			.with(interior, 18).with(construction, 7).with(grid, 5).with(smallTube, 2).with(ModItems.DISPLAY, 1).with(computer, 1)
			.critical(ModItems.MEDICAL_COMPONENT, 2).with(interior, 2);
		ConstructionDefinitions.define(ModBlocks.BEACON_1X2X1, Category.UTILITY, 10)
			.with(steel, 5).with(construction, 3).with(largeTube, 2).with(computer, 1).critical(ModItems.RADIO_COMPONENT, 3).with(steel, 2);
		ConstructionDefinitions.define(ModBlocks.ANTENNA_1X6X2, Category.UTILITY, 15)
			.with(steel, 5).with(largeTube, 3).with(smallTube, 5).with(construction, 3).with(computer, 1)
			.critical(ModItems.RADIO_COMPONENT, 4).with(steel, 2);
		ConstructionDefinitions.define(ModBlocks.SHIP_DRILL_1X1X3, Category.SHIP, 20)
			.with(steel, 12).with(construction, 4).with(largeTube, 3).critical(motor, 4).with(steel, 4);
		ConstructionDefinitions.define(ModBlocks.MISSILE_LAUNCHER_1X1X2, Category.WEAPONS, 10)
			.with(steel, 3).with(construction, 2).with(grid, 2).with(largeTube, 2).with(motor, 1).critical(computer, 1).with(steel, 1);
		ConstructionDefinitions.define(ModBlocks.GATLING_TURRET_3X3X3, Category.WEAPONS, 15)
			.with(steel, 4).with(construction, 3).with(grid, 1).with(smallTube, 2).with(motor, 2).with(ModItems.DETECTOR_COMPONENT, 1)
			.critical(computer, 1).with(steel, 2);
		ConstructionDefinitions.define(ModBlocks.MISSILE_TURRET_3X3X3, Category.WEAPONS, 20)
			.with(steel, 4).with(construction, 4).with(grid, 2).with(largeTube, 2).with(motor, 4).critical(computer, 2).with(steel, 2);
		// Sans block entity : aucune unité critique avant la dernière (seuil = intégrité complète), comme l'ancien.
		ConstructionDefinitions.define(ModBlocks.LANDING_GEAR_1X3X2, Category.SHIP, 12)
			.with(steel, 8).with(construction, 2).with(largeTube, 1).with(motor, 1).with(steel, 4);
	}
}
