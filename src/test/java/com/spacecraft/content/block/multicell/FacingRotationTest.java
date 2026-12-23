package com.spacecraft.content.block.multicell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * {@link FacingRotation} colle exactement au dispatch {@code FACING} du datagen (MULTICELL_DESIGN, risque « FacingRotation ≠
 * dispatch FACING ») : l'avant du modèle (nord) va sur la face avant, et les variantes générées d'un bloc orienté
 * ({@code small_cargo_container} ; le kit de survie, refait en relief, a 24 orientations) portent les quadrants de
 * {@link FacingRotation#quadrants} ; {@link FacingPorts} en suit les images.
 *
 * <p>Roulis (FACING_ROLL_DESIGN) : les blockstates générés des 34 blocs à face et roulis ont 24 variantes (face × roulis) par
 * combinaison des autres propriétés ; au roulis 0, exactement les quadrants d'avant (x, y, sans z) ; chaque variante tourne le
 * modèle comme {@link FacingRoll#orientation}, calculée comme la cuisson ({@code Quadrant.fromXYZAngles}).
 */
class FacingRotationTest {
	/** Les 34 blocs à face et roulis (ceux qui n'avaient que {@code facing}). */
	private static final Set<String> ROLLED = new TreeSet<>(List.of("small_cargo_container", "large_cargo_container", "air_vent",
		"oxygen_hydrogen_generator", "oxygen_tank", "hydrogen_tank", "hydrogen_engine", "gravity_generator", "beacon", "antenna", "timer_block",
		"sensor", "event_controller", "programmable_block", "button_panel", "projector", "landing_gear", "magnetic_plate", "connector",
		"merge_block", "rotor", "hinge", "piston", "rotor_head", "hinge_head", "piston_head", "ship_drill", "ship_welder", "ship_grinder",
		"gatling_gun", "missile_launcher", "gatling_turret", "missile_turret", "medical_room"));

	@Test
	void frontOfTheModelGoesToTheFacing() {
		for (Direction facing : Direction.values()) {
			assertEquals(facing, FacingRotation.of(facing).apply(Direction.NORTH), facing.toString());
		}
		// Bas : x90 (le dessus du modèle vient vers le nord) ; haut : x270.
		assertEquals(Direction.NORTH, FacingRotation.of(Direction.DOWN).apply(Direction.UP));
		assertEquals(Direction.SOUTH, FacingRotation.of(Direction.UP).apply(Direction.UP));
	}

	@Test
	void generatedBlockstatesUseTheSameQuadrants() throws IOException {
		JsonObject variants = variants(blockstates().resolve("small_cargo_container.json"));
		int checked = 0;
		for (String key : variants.keySet()) {
			Map<String, String> properties = properties(key);
			// Roulis 0 : l'état d'avant le roulis (propriété absente des sauvegardes), son rendu d'avant.
			if (!"complete".equals(properties.get("build_stage")) || !"0".equals(properties.get("roll"))) {
				continue;
			}
			Direction facing = Direction.byName(properties.get("facing"));
			JsonObject variant = variants.get(key).getAsJsonObject();
			Quadrant[] expected = FacingRotation.quadrants(facing);
			assertEquals(degrees(expected[0]), variant.has("x") ? variant.get("x").getAsInt() : 0, key);
			assertEquals(degrees(expected[1]), variant.has("y") ? variant.get("y").getAsInt() : 0, key);
			assertFalse(variant.has("z"), key);
			checked++;
		}
		assertEquals(6, checked);
	}

	@Test
	void rolledBlockstatesFollowFacingRoll() throws IOException {
		Set<String> found = new TreeSet<>();
		int checked = 0;
		try (Stream<Path> files = Files.list(blockstates())) {
			for (Path file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
				JsonObject variants = variants(file);
				if (variants == null || variants.keySet().stream().noneMatch(key -> properties(key).containsKey("roll"))) {
					continue;
				}
				String name = file.getFileName().toString().replace(".json", "");
				found.add(name);
				// Par combinaison des autres propriétés : les 24 (face, roulis), une fois chacune.
				Map<String, Set<String>> orientations = new HashMap<>();
				for (String key : variants.keySet()) {
					Map<String, String> properties = properties(key);
					Direction facing = Direction.byName(properties.remove("facing"));
					int roll = Integer.parseInt(properties.remove("roll"));
					JsonObject variant = variants.get(key).getAsJsonObject();
					int x = variant.has("x") ? variant.get("x").getAsInt() : 0;
					int y = variant.has("y") ? variant.get("y").getAsInt() : 0;
					int z = variant.has("z") ? variant.get("z").getAsInt() : 0;
					if (roll == 0) {
						Quadrant[] legacy = FacingRotation.quadrants(facing);
						assertEquals(degrees(legacy[0]), x, name + " " + key);
						assertEquals(degrees(legacy[1]), y, name + " " + key);
						assertFalse(variant.has("z"), "roulis 0 sans z : " + name + " " + key);
					}
					assertTrue(ShapeOrientation.sameAs(Quadrant.fromXYZAngles(quadrant(x), quadrant(y), quadrant(z)), FacingRoll.orientation(facing, roll).rotation()),
						"rotation de la variante " + name + " " + key + " : " + x + ", " + y + ", " + z);
					assertTrue(orientations.computeIfAbsent(new TreeMap<>(properties).toString(), k -> new HashSet<>()).add(facing + "/" + roll), name + " " + key);
					checked++;
				}
				for (Map.Entry<String, Set<String>> entry : orientations.entrySet()) {
					assertEquals(24, entry.getValue().size(), name + " " + entry.getKey() + " : 24 orientations");
				}
			}
		}
		assertEquals(ROLLED, found, "blocs dont le blockstate porte le roulis");
		assertTrue(checked >= 24 * ROLLED.size(), "variantes vérifiées : " + checked);
	}

	@Test
	void portsFollowTheFacing() {
		FacingPorts ports = FacingPorts.of(Direction.SOUTH, Direction.DOWN);
		assertTrue(ports.connects(Direction.NORTH, Direction.SOUTH));
		assertTrue(ports.connects(Direction.NORTH, Direction.DOWN));
		assertFalse(ports.connects(Direction.NORTH, Direction.NORTH));
		assertTrue(ports.connects(Direction.EAST, Direction.WEST));
		assertTrue(ports.connects(Direction.UP, Direction.DOWN), "avant vers le haut : le dos regarde le bas");
		assertTrue(ports.connects(Direction.UP, Direction.NORTH), "avant vers le haut : le dessous du modèle regarde le nord");
		for (Direction facing : Direction.values()) {
			assertEquals(2, Integer.bitCount(ports.mask(facing)));
			assertFalse(ports.connects(facing, facing), "jamais par l'avant");
		}
	}

	/**
	 * Ports d'un bloc à face et roulis (FACING_ROLL_DESIGN) : au roulis 0, ceux d'avant le roulis, calculés indépendamment par la
	 * rotation du dispatch d'avant ({@link FacingRotation#of}) ; au roulis 1 face au nord, le dessous du modèle tourne d'un quart de
	 * tour autour du nord (vers l'ouest, codé en dur) ; le dos reste au sud ; jamais par l'avant.
	 */
	@Test
	void portsFollowTheRoll() {
		FacingPorts ports = FacingPorts.of(Direction.SOUTH, Direction.DOWN);
		for (Direction facing : Direction.values()) {
			int before = 1 << FacingRotation.of(facing).apply(Direction.SOUTH).ordinal() | 1 << FacingRotation.of(facing).apply(Direction.DOWN).ordinal();
			assertEquals(before, ports.mask(FacingRoll.orientation(facing, 0)), "roulis 0 = ports d'avant le roulis, " + facing);
			assertEquals(before, ports.mask(facing), "face seule = ports d'avant le roulis, " + facing);
			for (int roll = 0; roll < 4; roll++) {
				ShapeOrientation orientation = FacingRoll.orientation(facing, roll);
				assertEquals(2, Integer.bitCount(ports.mask(orientation)));
				assertFalse(ports.connects(orientation, facing), "jamais par l'avant, " + orientation);
				assertTrue(ports.connects(orientation, facing.getOpposite()), "dos, " + orientation);
				assertTrue(ports.connects(orientation, orientation.rotation().apply(Direction.DOWN)), "dessous du modèle, " + orientation);
			}
		}
		assertTrue(ports.connects(ShapeOrientation.NORTH_EAST, Direction.WEST), "nord au roulis 1 : le dessous du modèle à l'ouest");
		assertFalse(ports.connects(ShapeOrientation.NORTH_EAST, Direction.DOWN), "nord au roulis 1 : plus par le bas");
		assertEquals(ShapeOrientation.NORTH_EAST, FacingRoll.orientation(Direction.NORTH, 1));
	}

	private static int degrees(Quadrant quadrant) {
		return quadrant.shift * 90;
	}

	private static Quadrant quadrant(int degrees) {
		return switch (Math.floorMod(degrees, 360)) {
			case 0 -> Quadrant.R0;
			case 90 -> Quadrant.R90;
			case 180 -> Quadrant.R180;
			case 270 -> Quadrant.R270;
			default -> throw new IllegalArgumentException("rotation " + degrees);
		};
	}

	/** Dossier des blockstates générés ; absolu : sans la propriété (test lancé hors de Gradle), Path.of("build").getParent() serait null. */
	private static Path blockstates() {
		Path root = Path.of(System.getProperty("spacecraft.buildDir", "build")).toAbsolutePath().getParent();
		return root.resolve("src/main/generated/assets/spacecraft/blockstates");
	}

	/** Variantes d'un blockstate, null pour un multipart. */
	private static JsonObject variants(Path file) throws IOException {
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("variants");
	}

	/** Propriétés d'une clé de variante ({@code build_stage=complete,facing=north,roll=0}). */
	private static Map<String, String> properties(String key) {
		Map<String, String> properties = new HashMap<>();
		for (String part : key.split(",")) {
			int equals = part.indexOf('=');
			if (equals > 0) {
				properties.put(part.substring(0, equals), part.substring(equals + 1));
			}
		}
		return properties;
	}
}
