package com.spacecraft.content.block.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Blockstates générés des panneaux solaires (FACING_ROLL_DESIGN, annexe « Panneaux solaires ») : 96 variantes (4 paliers × 24
 * orientations) ; {@code north_up}, l'état des panneaux posés avant l'orientation, n'a aucune rotation et désigne exactement les
 * modèles d'avant (codés en dur, d'après le JSON de main {@code 4845d71f}) ; chaque variante tourne le modèle comme son orientation,
 * calculée comme la cuisson ({@code Quadrant.fromXYZAngles}), sans {@code uvlock} ; le dessus du modèle, tourné par les angles lus
 * dans le JSON, est la face active (cellules).
 * Sans amorçage de Minecraft : seuls les JSON et {@link ShapeOrientation} sont lus.
 */
class SolarPanelBlockstateTest {
	private static final List<String> PANELS = List.of("solar_panel", "advanced_solar_panel");

	/** Modèle d'avant l'orientation, par palier ({@code build_stage}), pour le panneau {@code name}. */
	private static String modelBefore(String name, String stage) {
		return switch (stage) {
			case "complete" -> "spacecraft:block/" + name;
			case "partial" -> "spacecraft:block/" + name + "_partial";
			case "damaged" -> "spacecraft:block/" + name + "_damaged";
			case "frame" -> "spacecraft:block/construction_frame";
			default -> throw new IllegalArgumentException("palier " + stage);
		};
	}

	@Test
	void northUpIsTheModelOfBeforeWithoutRotation() throws IOException {
		for (String name : PANELS) {
			JsonObject variants = variants(blockstates().resolve(name + ".json"));
			int checked = 0;
			for (String stage : List.of("complete", "partial", "damaged", "frame")) {
				JsonObject variant = variants.getAsJsonObject("build_stage=" + stage + ",orientation=north_up");
				assertNotNull(variant, name + " " + stage + " : variante north_up");
				// Modèles propres au panneau : cuits à la demande (levier L2) ; le squelette, commun à tous les blocs, reste vanilla.
				boolean lazy = !stage.equals("frame");
				assertEquals(lazy ? Set.of("fabric:type", "model") : Set.of("model"), variant.keySet(), name + " " + stage + " : ni rotation ni uvlock");
				if (lazy) {
					assertEquals("spacecraft:multicell_part", variant.get("fabric:type").getAsString(), name + " " + stage + " : type du modèle");
				}
				assertEquals(modelBefore(name, stage), variant.get("model").getAsString(), name + " " + stage + " : modèle d'avant");
				checked++;
			}
			assertEquals(4, checked, name);
		}
	}

	@Test
	void everyVariantTurnsTheModelByItsOrientation() throws IOException {
		for (String name : PANELS) {
			JsonObject variants = variants(blockstates().resolve(name + ".json"));
			assertEquals(96, variants.size(), name + " : 4 paliers × 24 orientations");
			Set<String> seen = new HashSet<>();
			for (String key : variants.keySet()) {
				Map<String, String> properties = properties(key);
				assertEquals(Set.of("build_stage", "orientation"), properties.keySet(), name + " " + key);
				ShapeOrientation orientation = ShapeOrientation.CODEC.byName(properties.get("orientation"));
				assertNotNull(orientation, name + " " + key);
				String stage = properties.get("build_stage");
				JsonObject variant = variants.getAsJsonObject(key);
				assertEquals(modelBefore(name, stage), variant.get("model").getAsString(), "mêmes modèles, tournés : " + name + " " + key);
				assertFalse(variant.has("uvlock"), "sans uvlock : " + name + " " + key);
				int x = angle(variant, "x");
				int y = angle(variant, "y");
				int z = angle(variant, "z");
				OctahedralGroup group = Quadrant.fromXYZAngles(quadrant(x), quadrant(y), quadrant(z));
				assertTrue(ShapeOrientation.sameAs(group, orientation.rotation()), "rotation de la variante " + name + " " + key + " : " + x + ", " + y
					+ ", " + z);
				// Dessus du modèle (0, 1, 0) tourné par la matrice de cuisson des angles lus dans le JSON : la face active de l'orientation.
				Vector3f top = group.transformation().transform(new Vector3f(0.0F, 1.0F, 0.0F));
				Direction active = orientation.up();
				assertEquals(List.of(active.getStepX(), active.getStepY(), active.getStepZ()), List.of(Math.round(top.x), Math.round(top.y), Math.round(top.z)),
					"face active = dessus du modèle tourné : " + name + " " + key + " (" + x + ", " + y + ", " + z + ")");
				assertTrue(seen.add(stage + "/" + orientation), "variante en double : " + name + " " + key);
			}
			assertEquals(96, seen.size(), name);
		}
	}

	private static int angle(JsonObject variant, String axis) {
		return variant.has(axis) ? variant.get(axis).getAsInt() : 0;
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

	private static JsonObject variants(Path file) throws IOException {
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("variants");
	}

	/** Propriétés d'une clé de variante ({@code build_stage=complete,orientation=north_up}). */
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
