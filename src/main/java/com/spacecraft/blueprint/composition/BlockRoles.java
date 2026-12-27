package com.spacecraft.blueprint.composition;

import com.spacecraft.SpaceCraft;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;

/**
 * Classement des blocs par rôle ({@link BlockRole}), par identifiant de registre : pur (aucun registre lu), testé en JUnit
 * ({@code BlockRolesTest}), utilisable côté client comme côté serveur. Table explicite des blocs de SpaceCraft ; les formes
 * d'armure et de vitre ({@code light_armor_*}, {@code heavy_armor_*}, {@code window_*}) par préfixe ; tout autre identifiant, blocs
 * Minecraft compris, en {@link BlockRole#OTHER}. Un GameTest vérifie que chaque bloc du mod a un rôle, sauf les minerais, les blocs de
 * minerai brut (en {@link BlockRole#OTHER} comme ceux de Minecraft) et le bloc d'essai.
 *
 * <p>Les blocs sans objet ont le rôle de leur bloc d'origine : pièces de rendu (têtes de tourelle, pièces de roue, tube de
 * piston), jamais posées ; rideau de porte de hangar, case rattachée que la capture retire ; têtes d'articulation, posées dans
 * un vaisseau à part : un plan de ce vaisseau les compte en {@link BlockRole#MECHANICAL}, avec une icône « ? » faute d'objet. Le
 * réservoir d'hydrogène est le carburant des propulseurs (et du moteur à hydrogène) : {@link BlockRole#PROPULSION}.
 */
public final class BlockRoles {
	private static final Map<String, BlockRole> TABLE = new HashMap<>();
	/**
	 * Suffixe de taille du successeur d'un ancien bloc d'une case ({@code oxygen_tank_1x2x1}) : il a le rôle de l'ancien. Trois nombres :
	 * les suspensions à roue ({@code wheel_suspension_3x3}) ne sont pas concernées.
	 */
	private static final Pattern SIZE_SUFFIX = Pattern.compile("_\\d+x\\d+x\\d+$");

	static {
		put(BlockRole.WEAPONS, "gatling_gun", "missile_launcher", "gatling_turret", "missile_turret", "turret_head_part", "missile_part",
			"missile_turret_head_part", "gatling_turret_yaw_part", "gatling_turret_pitch_part", "missile_turret_yaw_part",
			"missile_turret_pitch_part");
		put(BlockRole.PROPULSION, "atmospheric_thruster", "large_atmospheric_thruster", "hydrogen_thruster", "large_hydrogen_thruster",
			"ion_thruster", "large_ion_thruster", "hydrogen_tank");
		put(BlockRole.POWER, "battery", "advanced_battery", "solar_panel", "advanced_solar_panel", "small_reactor", "large_reactor",
			"hydrogen_engine");
		put(BlockRole.CONTROL, "cockpit", "pilot_seat", "passenger_seat", "passenger_cabin", "remote_control", "gyroscope");
		put(BlockRole.TOOLS, "ship_drill", "ship_welder", "ship_grinder", "projector");
		put(BlockRole.CARGO, "small_cargo_container", "large_cargo_container", "conveyor_tube", "conveyor_junction",
			"conveyor_sorter");
		put(BlockRole.DOCKING, "connector", "merge_block", "magnetic_plate", "landing_gear");
		put(BlockRole.ARMOR, "light_armor_block", "heavy_armor_block", "light_armor_slope", "window_block", "shield_generator");
		put(BlockRole.LIFE_SUPPORT, "medical_room", "oxygen_hydrogen_generator", "oxygen_tank", "air_vent", "gravity_generator");
		put(BlockRole.MECHANICAL, "rotor", "hinge", "piston", "rotor_head", "hinge_head", "piston_head", "piston_tube_part",
			"wheel_suspension_1x1", "wheel_suspension_2x2", "wheel_suspension_3x3", "wheel_part_1x1", "wheel_part_2x2", "wheel_part_3x3",
			"wheel_strut_part", "wheel_rod_part");
		put(BlockRole.LOGIC, "timer_block", "sensor", "camera", "event_controller", "button_panel", "interior_light", "programmable_block",
			"screen_1x1", "screen_2x1", "screen_3x2");
		put(BlockRole.INDUSTRY, "refinery", "assembler", "survival_kit");
		put(BlockRole.DOORS, "sliding_door", "hangar_door", "hangar_shutter", "hangar_shutter_curtain", "force_field_frame", "force_field");
		put(BlockRole.COMMUNICATION, "beacon", "antenna");
	}

	private BlockRoles() {
	}

	private static void put(BlockRole role, String... paths) {
		for (String path : paths) {
			if (TABLE.put(path, role) != null) {
				throw new IllegalStateException("Bloc classé deux fois : " + path);
			}
		}
	}

	/** Rôle du bloc d'identifiant {@code id}. */
	public static BlockRole of(Identifier id) {
		return of(id.getNamespace(), id.getPath());
	}

	/** Rôle du bloc {@code namespace:path} ; {@link BlockRole#OTHER} hors de SpaceCraft ou pour un bloc inconnu. */
	public static BlockRole of(String namespace, String path) {
		if (!SpaceCraft.MOD_ID.equals(namespace)) {
			return BlockRole.OTHER;
		}
		BlockRole role = TABLE.get(SIZE_SUFFIX.matcher(path).replaceFirst(""));
		if (role != null) {
			return role;
		}
		if (path.startsWith("light_armor_") || path.startsWith("heavy_armor_") || path.startsWith("window_")) {
			return BlockRole.ARMOR;
		}
		return BlockRole.OTHER;
	}
}
