package com.spacecraft.blueprint.composition;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

/**
 * Classement des blocs par rôle ({@link BlockRoles}, P9_DESIGN §9.9, composition) : table du mod, formes d'armure par préfixe,
 * blocs inconnus et blocs d'autres mods en « Autres ». Le GameTest {@code BlueprintCompositionGameTests} vérifie que chaque
 * bloc enregistré du mod a un rôle.
 */
class BlockRolesTest {
	private static BlockRole role(String path) {
		return BlockRoles.of("spacecraft", path);
	}

	@Test
	void tableOfTheMod() {
		assertEquals(BlockRole.WEAPONS, role("gatling_turret"));
		assertEquals(BlockRole.WEAPONS, role("missile_launcher"));
		assertEquals(BlockRole.PROPULSION, role("large_hydrogen_thruster"));
		assertEquals(BlockRole.PROPULSION, role("ion_thruster"));
		assertEquals(BlockRole.PROPULSION, role("hydrogen_tank"), "carburant des propulseurs");
		assertEquals(BlockRole.LIFE_SUPPORT, role("oxygen_tank"));
		assertEquals(BlockRole.POWER, role("large_reactor"));
		assertEquals(BlockRole.POWER, role("solar_panel"));
		assertEquals(BlockRole.CONTROL, role("cockpit"));
		assertEquals(BlockRole.CONTROL, role("gyroscope"));
		assertEquals(BlockRole.CONTROL, role("remote_control"), "pilotage à distance");
		assertEquals(BlockRole.TOOLS, role("ship_drill"));
		assertEquals(BlockRole.TOOLS, role("projector"));
		assertEquals(BlockRole.CARGO, role("large_cargo_container"));
		assertEquals(BlockRole.CARGO, role("conveyor_tube"));
		assertEquals(BlockRole.DOCKING, role("connector"));
		assertEquals(BlockRole.DOCKING, role("landing_gear"));
		assertEquals(BlockRole.ARMOR, role("heavy_armor_block"));
		assertEquals(BlockRole.ARMOR, role("window_block"));
		assertEquals(BlockRole.LIFE_SUPPORT, role("oxygen_hydrogen_generator"));
		assertEquals(BlockRole.LIFE_SUPPORT, role("medical_room"));
		assertEquals(BlockRole.MECHANICAL, role("rotor"));
		assertEquals(BlockRole.MECHANICAL, role("wheel_suspension_3x3"));
		assertEquals(BlockRole.LOGIC, role("programmable_block"));
		assertEquals(BlockRole.LOGIC, role("interior_light"));
		assertEquals(BlockRole.LOGIC, role("camera"));
		assertEquals(BlockRole.INDUSTRY, role("refinery"));
		assertEquals(BlockRole.INDUSTRY, role("survival_kit"));
		assertEquals(BlockRole.DOORS, role("sliding_door"));
		assertEquals(BlockRole.DOORS, role("hangar_shutter_curtain"));
		assertEquals(BlockRole.COMMUNICATION, role("antenna"));
		assertEquals(BlockRole.COMMUNICATION, role("beacon"));
	}

	@Test
	void armorShapesByPrefix() {
		assertEquals(BlockRole.ARMOR, role("light_armor_corner"));
		assertEquals(BlockRole.ARMOR, role("heavy_armor_slope_2x1_tip"));
		assertEquals(BlockRole.ARMOR, role("window_slope_1x1"));
		assertEquals(BlockRole.OTHER, role("armor_light"), "préfixe exact seulement");
	}

	@Test
	void othersAndForeignBlocks() {
		assertEquals(BlockRole.OTHER, role("iron_ore"), "minerai");
		assertEquals(BlockRole.OTHER, role("deepslate_iron_ore"), "minerai");
		assertEquals(BlockRole.OTHER, role("test_footprint"), "bloc d'essai");
		assertEquals(BlockRole.OTHER, role("bloc_inconnu"), "bloc inconnu du mod");
		assertEquals(BlockRole.OTHER, BlockRoles.of(Identifier.withDefaultNamespace("chest")), "Minecraft");
		assertEquals(BlockRole.OTHER, BlockRoles.of(Identifier.withDefaultNamespace("beacon")), "balise de Minecraft, pas celle du mod");
		assertEquals(BlockRole.OTHER, BlockRoles.of("autre_mod", "cockpit"), "même chemin, autre mod");
		assertEquals(BlockRole.PROPULSION, BlockRoles.of(Identifier.fromNamespaceAndPath("spacecraft", "hydrogen_thruster")));
	}

	@Test
	void translationKeysAreDistinct() {
		Set<String> keys = new HashSet<>();
		for (BlockRole role : BlockRole.values()) {
			keys.add(role.translationKey());
		}
		assertEquals(BlockRole.values().length, keys.size());
		assertEquals("gui.spacecraft.blueprint_preview.role.life_support", BlockRole.LIFE_SUPPORT.translationKey());
	}
}
