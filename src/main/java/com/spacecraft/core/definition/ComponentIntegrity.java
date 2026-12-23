package com.spacecraft.core.definition;

import com.spacecraft.SpaceCraft;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;

/**
 * Intégrité apportée par une unité de composant montée sur un bloc (points). Valeurs de Space Engineers quand elles
 * existent (wiki : plaque d'acier 100, plaque intérieure 15, composant de construction 30…), proposées sinon
 * (P4_DESIGN §2.4). Les objets vanilla des trois blocs de départ ont leurs propres valeurs ; tout autre objet vaut
 * {@link #DEFAULT}.
 *
 * <p>La table est indexée par identifiant d'objet : la consulter ne charge pas les registres du mod (tests JUnit).
 */
public final class ComponentIntegrity {
	/** Intégrité d'un objet absent de la table. */
	public static final float DEFAULT = 10.0F;

	private static final Map<Identifier, Float> VALUES = Map.ofEntries(
		// Composants du mod (SE, sauf mention).
		mod("steel_plate", 100), mod("interior_plate", 15), mod("construction_component", 30), mod("girder", 15),
		mod("metal_grid", 30), mod("large_steel_tube", 60), mod("motor", 40), mod("computer", 1), mod("display", 5),
		mod("bulletproof_glass", 60), mod("power_cell", 50),
		// Proposées, non vérifiées contre SE.
		mod("small_steel_tube", 15), mod("solar_cell", 6), mod("reactor_component", 40), mod("thruster_component", 70),
		mod("gravity_component", 600), mod("medical_component", 60), mod("radio_component", 30), mod("detector_component", 30),
		mod("superconductor", 60),
		// Objets vanilla des blocs de départ (kit de survie, panneau solaire, batterie).
		vanilla("iron_ingot", 20), vanilla("copper_ingot", 15), vanilla("redstone", 5), vanilla("glass", 10),
		vanilla("daylight_detector", 20), vanilla("furnace", 30), vanilla("crafting_table", 15));

	private ComponentIntegrity() {
	}

	/** Intégrité d'une unité de cet objet. */
	public static float of(Item item) {
		return VALUES.getOrDefault(BuiltInRegistries.ITEM.getKey(item), DEFAULT);
	}

	private static Map.Entry<Identifier, Float> mod(String path, float value) {
		return Map.entry(SpaceCraft.id(path), value);
	}

	private static Map.Entry<Identifier, Float> vanilla(String path, float value) {
		return Map.entry(Identifier.withDefaultNamespace(path), value);
	}
}
