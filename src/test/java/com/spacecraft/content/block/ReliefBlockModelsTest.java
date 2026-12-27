package com.spacecraft.content.block;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FacingRotation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Blocs d'une case en relief qui gardent leurs propriétés d'orientation ({@code MultiCellModels}, bloc sans empreinte), lus dans les
 * ressources générées : chaque état montre le gabarit de son palier et de son état visible, par le levier L2 (squelette : le treillis
 * commun, ou le gabarit {@code _frame} de la plaque magnétique) ; chaque texture existe ; l'objet a son icône (les têtes d'articulation
 * n'ont pas d'objet). La rotation des blocs à face et roulis est vérifiée par {@code FacingRotationTest} ; ici, celle des suspensions
 * (face de montage) et des blocs sans orientation.
 */
class ReliefBlockModelsTest {
	private static final String LAZY_TYPE = "spacecraft:multicell_part";
	private static final String FRAME_CUBE = "spacecraft:block/construction_frame";
	/** Collision plus petite que la case : squelette au gabarit {@code _frame}. */
	private static final Set<String> OWN_FRAME = Set.of("magnetic_plate", "pilot_seat", "passenger_seat");
	private static final Set<String> HEADS = Set.of("rotor_head", "hinge_head", "piston_head");
	private static final Function<Map<String, String>, String> NONE = properties -> "";
	/** Suffixe de gabarit de l'état visible, d'après les propriétés de l'état ("" : au repos). */
	private static final Map<String, Function<Map<String, String>, String>> BLOCKS = blocks();

	private final Path assets = Path.of(System.getProperty("spacecraft.buildDir", "build")).toAbsolutePath().getParent().resolve("src/main");

	private static Map<String, Function<Map<String, String>, String>> blocks() {
		Map<String, Function<Map<String, String>, String>> blocks = new TreeMap<>();
		for (String name : List.of("small_cargo_container", "conveyor_junction", "air_vent", "gyroscope", "gravity_generator", "gatling_gun",
			"magnetic_plate", "rotor", "rotor_head", "hinge", "hinge_head", "piston_head", "wheel_suspension_1x1", "wheel_suspension_2x2",
			"wheel_suspension_3x3", "pilot_seat", "passenger_seat")) {
			blocks.put(name, NONE);
		}
		blocks.put("connector", state("link", "unlinked"));
		blocks.put("merge_block", state("merge", "idle"));
		blocks.put("interior_light", state("lit", "false"));
		blocks.put("programmable_block", state("running", "false"));
		blocks.put("timer_block", state("running", "false"));
		blocks.put("sensor", state("active", "false"));
		blocks.put("event_controller", state("active", "false"));
		blocks.put("projector", state("active", "false"));
		blocks.put("button_panel", properties -> "true".equals(properties.get("pressed")) ? "_lit_" + properties.get("button") : "");
		return blocks;
	}

	private static Function<Map<String, String>, String> state(String property, String rest) {
		return properties -> rest.equals(properties.get(property)) ? "" : "_" + property + "_" + properties.get(property);
	}

	@Test
	void everyStateShowsItsTemplate() throws IOException {
		assertEquals(26, BLOCKS.size());
		for (Map.Entry<String, Function<Map<String, String>, String>> block : BLOCKS.entrySet()) {
			String name = block.getKey();
			String cell = "spacecraft:block/" + name + "_000";
			boolean ownFrame = Files.exists(template(name + "_000_frame"));
			assertEquals(OWN_FRAME.contains(name), ownFrame, name + " : squelette propre");
			Set<String> stages = new TreeSet<>();
			for (Map.Entry<String, JsonElement> entry : variants(name).entrySet()) {
				String key = name + " " + entry.getKey();
				Map<String, String> properties = properties(entry.getKey());
				JsonObject variant = entry.getValue().getAsJsonObject();
				String stage = properties.get("build_stage");
				stages.add(stage);
				String suffix = block.getValue().apply(properties);
				String expected = switch (stage) {
					case "complete" -> cell + suffix;
					case "damaged" -> cell + suffix + "_damaged";
					case "partial" -> cell + "_partial";
					case "frame" -> ownFrame ? cell + "_frame" : FRAME_CUBE;
					default -> throw new AssertionError("palier inconnu : " + key);
				};
				assertEquals(expected, variant.get("model").getAsString(), key);
				assertEquals(!FRAME_CUBE.equals(expected), variant.has("fabric:type") && LAZY_TYPE.equals(variant.get("fabric:type").getAsString()),
					"levier L2 : " + key);
				if (!FRAME_CUBE.equals(expected)) {
					checkModel(expected);
				}
			}
			assertEquals(4, stages.size(), name + " : paliers " + stages);
		}
	}

	@Test
	void mountedAndUnorientedBlocks() throws IOException {
		for (String name : BLOCKS.keySet()) {
			for (Map.Entry<String, JsonElement> entry : variants(name).entrySet()) {
				Map<String, String> properties = properties(entry.getKey());
				if (properties.containsKey("roll")) {
					continue;
				}
				JsonObject variant = entry.getValue().getAsJsonObject();
				boolean seat = name.endsWith("_seat");
				assertFalse(!seat && variant.has("x") || variant.has("z"), name + " " + entry.getKey() + " : debout");
				Direction front = Direction.NORTH;
				if (seat || name.startsWith("wheel_suspension")) {
					front = Direction.byName(properties.get("facing"));
				}
				int x = variant.has("x") ? variant.get("x").getAsInt() : 0;
				int y = variant.has("y") ? variant.get("y").getAsInt() : 0;
				assertTrue(ShapeOrientation.sameAs(Quadrant.fromXYZAngles(Quadrant.values()[x / 90], Quadrant.values()[y / 90], Quadrant.R0),
					FacingRotation.of(front)),
					name + " " + entry.getKey() + " : avant du modèle vers " + front);
			}
		}
	}

	@Test
	void itemsShowTheReliefModel() throws IOException {
		for (String name : BLOCKS.keySet()) {
			Path item = assets.resolve("generated/assets/spacecraft/items/" + name + ".json");
			assertEquals(!HEADS.contains(name), Files.exists(item), "objet de " + name);
			if (Files.exists(item)) {
				String model = "spacecraft:block/" + name + "_item";
				assertEquals(model, read(item).getAsJsonObject("model").get("model").getAsString(), "modèle d'objet de " + name);
				checkModel(model);
				String parent = read(generated(model)).get("parent").getAsString();
				assertTrue(read(template(parent.substring("spacecraft:block/template_".length()))).has("display"), "affichage de l'objet " + name);
			}
		}
	}

	/** Modèle généré : gabarit du bloc avec des éléments, textures toutes présentes. */
	private void checkModel(String id) throws IOException {
		JsonObject model = read(generated(id));
		String parent = model.get("parent").getAsString();
		assertTrue(parent.startsWith("spacecraft:block/template_"), id + " : parent " + parent);
		JsonObject template = read(template(parent.substring("spacecraft:block/template_".length())));
		if (template.has("parent")) {
			template = read(template(template.get("parent").getAsString().substring("spacecraft:block/template_".length())));
		}
		assertFalse(template.getAsJsonArray("elements").isEmpty(), id + " : gabarit vide");
		for (Map.Entry<String, JsonElement> texture : model.getAsJsonObject("textures").entrySet()) {
			String path = texture.getValue().getAsString().substring("spacecraft:".length());
			assertTrue(Files.exists(assets.resolve("resources/assets/spacecraft/textures/" + path + ".png")), id + " : texture " + path + " absente");
		}
	}

	private Path generated(String id) {
		return assets.resolve("generated/assets/spacecraft/models/" + id.substring("spacecraft:".length()) + ".json");
	}

	private Path template(String name) {
		return assets.resolve("resources/assets/spacecraft/models/block/template_" + name + ".json");
	}

	private JsonObject variants(String block) throws IOException {
		return read(assets.resolve("generated/assets/spacecraft/blockstates/" + block + ".json")).getAsJsonObject("variants");
	}

	private static JsonObject read(Path file) throws IOException {
		assertTrue(Files.exists(file), "fichier absent : " + file);
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
	}

	private static Map<String, String> properties(String key) {
		Map<String, String> properties = new HashMap<>();
		for (String part : key.split(",")) {
			int equals = part.indexOf('=');
			properties.put(part.substring(0, equals), part.substring(equals + 1));
		}
		return properties;
	}
}
