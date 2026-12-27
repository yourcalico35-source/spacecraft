package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Disposition des boutons du panneau (retour de jeu du 2026-10-22) : le repère de la texture suit les rotations du blockstate
 * généré, telles que vanilla les applique au modèle ({@code Quadrant.fromXYZAngles}, matrice du modèle), pour les 24 orientations
 * (face et roulis, FACING_ROLL_DESIGN) ; les carrés des boutons sont ceux que le modèle allume (le gabarit {@code _lit_N} ne diffère
 * du repos que par la touche N) ; chaque bouton se retrouve sur chaque face et à chaque roulis,
 * rien hors des boutons ni sur les autres faces.
 */
class ButtonPanelLayoutTest {
	private static final Path ROOT = projectRoot();

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Path projectRoot() {
		Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
		while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
			dir = dir.getParent();
		}
		if (dir == null) {
			throw new IllegalStateException("racine du projet introuvable depuis " + System.getProperty("user.dir"));
		}
		return dir;
	}

	/** Rotations (x, y, z) du palier complet de chaque orientation (face et roulis), lues dans le blockstate généré. */
	private static Map<ShapeOrientation, int[]> rotations() throws IOException {
		Path path = ROOT.resolve("src/main/generated/assets/spacecraft/blockstates/button_panel.json");
		JsonObject variants = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("variants");
		Map<ShapeOrientation, int[]> rotations = new EnumMap<>(ShapeOrientation.class);
		for (Map.Entry<String, JsonElement> entry : variants.entrySet()) {
			Map<String, String> properties = new HashMap<>();
			for (String part : entry.getKey().split(",")) {
				String[] pair = part.split("=");
				properties.put(pair[0], pair[1]);
			}
			if (!"complete".equals(properties.get("build_stage"))) {
				continue;
			}
			ShapeOrientation orientation = FacingRoll.orientation(Direction.byName(properties.get("facing")), Integer.parseInt(properties.get("roll")));
			JsonObject variant = entry.getValue().getAsJsonObject();
			int[] rotation = {variant.has("x") ? variant.get("x").getAsInt() : 0, variant.has("y") ? variant.get("y").getAsInt() : 0,
				variant.has("z") ? variant.get("z").getAsInt() : 0};
			int[] known = rotations.putIfAbsent(orientation, rotation);
			assertTrue(known == null || java.util.Arrays.equals(known, rotation), "rotation unique par orientation : " + orientation);
		}
		assertEquals(24, rotations.size(), "24 orientations (face et roulis) dans le blockstate");
		return rotations;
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

	private static Direction rotate(Matrix3f matrix, float x, float y, float z) {
		Vector3f v = matrix.transform(new Vector3f(x, y, z));
		return Direction.getApproximateNearest(v.x, v.y, v.z);
	}

	@Test
	void textureFrameFollowsTheGeneratedModel() throws IOException {
		for (Map.Entry<ShapeOrientation, int[]> entry : rotations().entrySet()) {
			ShapeOrientation orientation = entry.getKey();
			int[] rotation = entry.getValue();
			Matrix3f matrix = new Matrix3f(Quadrant.fromXYZAngles(quadrant(rotation[0]), quadrant(rotation[1]), quadrant(rotation[2])).transformation());
			// Face avant du modèle orientable : au nord ; sa texture a la droite à l'ouest (u = 16 − 16x) et le haut en haut.
			assertEquals(orientation.north(), rotate(matrix, 0, 0, -1), "face avant du modèle pour " + orientation);
			assertEquals(ButtonPanelLayout.textureRight(orientation), rotate(matrix, -1, 0, 0), "droite de la texture pour " + orientation);
			assertEquals(ButtonPanelLayout.textureUp(orientation), rotate(matrix, 0, 1, 0), "haut de la texture pour " + orientation);
			if (FacingRoll.roll(orientation) == 0) {
				// Roulis 0 : le repère d'avant le roulis (surcharges par face).
				Direction facing = orientation.north();
				assertEquals(ButtonPanelLayout.textureRight(facing), ButtonPanelLayout.textureRight(orientation), "droite au roulis 0, " + facing);
				assertEquals(ButtonPanelLayout.textureUp(facing), ButtonPanelLayout.textureUp(orientation), "haut au roulis 0, " + facing);
			}
		}
		assertEquals(Direction.SOUTH, ButtonPanelLayout.textureUp(Direction.UP), "face vers le haut : haut de la texture au sud (x = 270)");
		// Repère d'avant le roulis, codé en dur : les surcharges par face (roulis 0) le gardent.
		Map<Direction, Direction[]> legacy = Map.of(Direction.NORTH, new Direction[] {Direction.WEST, Direction.UP},
			Direction.SOUTH, new Direction[] {Direction.EAST, Direction.UP}, Direction.EAST, new Direction[] {Direction.NORTH, Direction.UP},
			Direction.WEST, new Direction[] {Direction.SOUTH, Direction.UP}, Direction.UP, new Direction[] {Direction.WEST, Direction.SOUTH},
			Direction.DOWN, new Direction[] {Direction.WEST, Direction.NORTH});
		for (Map.Entry<Direction, Direction[]> entry : legacy.entrySet()) {
			assertEquals(entry.getValue()[0], ButtonPanelLayout.textureRight(entry.getKey()), "droite d'avant le roulis, " + entry.getKey());
			assertEquals(entry.getValue()[1], ButtonPanelLayout.textureUp(entry.getKey()), "haut d'avant le roulis, " + entry.getKey());
		}
	}

	/**
	 * Gabarits du panneau en relief : appuyé sur le bouton N, le modèle ne diffère du repos que d'un élément, la touche N ; vues de face
	 * (u = 16 − x, v = 16 − y), la touche au repos et la touche enfoncée tiennent dans la zone du bouton N et en couvrent le carré ; la
	 * touche enfoncée est lumineuse ({@code light_emission}), la touche au repos ne l'est pas.
	 */
	@Test
	void buttonsAreWhereTheModelLightsThem() throws IOException {
		JsonArray rest = elements("template_button_panel_000");
		for (int button = 0; button < ButtonPanelLayout.BUTTONS; button++) {
			JsonArray lit = elements("template_button_panel_000_lit_" + button);
			assertEquals(rest.size(), lit.size(), "mêmes éléments, bouton " + (button + 1));
			int changed = 0;
			for (int i = 0; i < rest.size(); i++) {
				if (rest.get(i).equals(lit.get(i))) {
					continue;
				}
				changed++;
				assertEquals(0, emission(rest.get(i)), "touche " + (button + 1) + " éteinte au repos");
				assertTrue(emission(lit.get(i)) > 0, "touche " + (button + 1) + " lumineuse une fois enfoncée");
				for (JsonElement key : List.of(rest.get(i), lit.get(i))) {
					JsonArray from = key.getAsJsonObject().getAsJsonArray("from");
					JsonArray to = key.getAsJsonObject().getAsJsonArray("to");
					double left = 16.0 - to.get(0).getAsDouble();
					double right = 16.0 - from.get(0).getAsDouble();
					double top = 16.0 - to.get(1).getAsDouble();
					double bottom = 16.0 - from.get(1).getAsDouble();
					for (double[] corner : new double[][] {{left, top}, {right, top}, {left, bottom}, {right, bottom}}) {
						assertEquals(button, ButtonPanelLayout.buttonAtPixel(corner[0], corner[1]), "coin de la touche " + (button + 1));
					}
					double[] center = ButtonPanelLayout.centerPixel(button);
					double half = ButtonPanelLayout.BUTTON_PX / 2.0;
					assertTrue(left <= center[0] - half && right >= center[0] + half && top <= center[1] - half && bottom >= center[1] + half,
						"la touche " + (button + 1) + " couvre son bouton");
				}
			}
			assertEquals(1, changed, "seule la touche " + (button + 1) + " change");
		}
	}

	private static int emission(JsonElement element) {
		return element.getAsJsonObject().has("light_emission") ? element.getAsJsonObject().get("light_emission").getAsInt() : 0;
	}

	private static JsonArray elements(String template) throws IOException {
		Path path = ROOT.resolve("src/main/resources/assets/spacecraft/models/block/" + template + ".json");
		return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("elements");
	}

	@Test
	void eachButtonOnEachFaceAndNothingElsewhere() {
		double[][] offButton = {{1, 1}, {15, 8}, {8, 4.5}, {4.5, 8}, {8, 8}, {14.5, 14.5}, {0.2, 15.8}};
		for (Direction facing : Direction.values()) {
			for (int button = 0; button < ButtonPanelLayout.BUTTONS; button++) {
				double[] center = ButtonPanelLayout.centerPixel(button);
				Vec3 point = ButtonPanelLayout.pointAt(facing, center[0], center[1]);
				assertEquals(button, ButtonPanelLayout.buttonAt(facing, point.x, point.y, point.z), "bouton " + (button + 1) + ", face " + facing);
				// Coin du bouton, juste dedans : encore lui.
				Vec3 corner = ButtonPanelLayout.pointAt(facing, center[0] - 2.2, center[1] + 2.2);
				assertEquals(button, ButtonPanelLayout.buttonAt(facing, corner.x, corner.y, corner.z), "marge du bouton " + (button + 1));
			}
			for (double[] pixel : offButton) {
				Vec3 point = ButtonPanelLayout.pointAt(facing, pixel[0], pixel[1]);
				assertEquals(-1, ButtonPanelLayout.buttonAt(facing, point.x, point.y, point.z), "hors bouton " + pixel[0] + ", " + pixel[1]);
			}
			Vec3 back = new Vec3(0.5, 0.5, 0.5).subtract(facing.getUnitVec3().scale(0.5));
			assertEquals(-1, ButtonPanelLayout.buttonAt(facing, back.x, back.y, back.z), "face arrière, " + facing);
			for (Direction side : Direction.values()) {
				if (side.getAxis() != facing.getAxis()) {
					Vec3 point = new Vec3(0.5, 0.5, 0.5).add(side.getUnitVec3().scale(0.5)).add(facing.getUnitVec3().scale(0.3));
					assertEquals(-1, ButtonPanelLayout.buttonAt(facing, point.x, point.y, point.z), "flanc " + side + ", " + facing);
				}
			}
		}
	}

	@Test
	void eachButtonAtEachOfTheTwentyFourOrientations() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Direction facing = orientation.north();
			for (int button = 0; button < ButtonPanelLayout.BUTTONS; button++) {
				double[] center = ButtonPanelLayout.centerPixel(button);
				Vec3 point = ButtonPanelLayout.pointAt(orientation, center[0], center[1]);
				assertEquals(button, ButtonPanelLayout.buttonAt(orientation, point.x, point.y, point.z), "bouton " + (button + 1) + ", " + orientation);
				Vec3 corner = ButtonPanelLayout.pointAt(orientation, center[0] - 2.2, center[1] + 2.2);
				assertEquals(button, ButtonPanelLayout.buttonAt(orientation, corner.x, corner.y, corner.z), "marge du bouton " + (button + 1) + ", " + orientation);
			}
			Vec3 back = new Vec3(0.5, 0.5, 0.5).subtract(facing.getUnitVec3().scale(0.5));
			assertEquals(-1, ButtonPanelLayout.buttonAt(orientation, back.x, back.y, back.z), "face arrière, " + orientation);
			Vec3 middle = ButtonPanelLayout.pointAt(orientation, 8, 8);
			assertEquals(-1, ButtonPanelLayout.buttonAt(orientation, middle.x, middle.y, middle.z), "centre, " + orientation);
		}
		// Face vers le haut au roulis 2 (UP_NORTH : haut de la texture au nord, droite à l'est) : en haut à gauche = nord-ouest.
		ShapeOrientation upNorth = FacingRoll.orientation(Direction.UP, 2);
		assertEquals(ShapeOrientation.UP_NORTH, upNorth);
		assertEquals(0, ButtonPanelLayout.buttonAt(upNorth, 0.3, 1.0, 0.3));
		assertEquals(3, ButtonPanelLayout.buttonAt(upNorth, 0.7, 1.0, 0.7));
		// Face nord au roulis 1 (haut du modèle à l'est, vu du nord à gauche) : le bouton 0 (haut-gauche du dessin) est en bas à gauche.
		ShapeOrientation northRolled = FacingRoll.orientation(Direction.NORTH, 1);
		assertEquals(0, ButtonPanelLayout.buttonAt(northRolled, 0.7, 0.3, 0.0));
	}

	@Test
	void knownPoints() {
		// Face nord (z = 0), vue du nord : la droite du joueur est à l'ouest (x petit).
		assertEquals(0, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.7, 0.7, 0.0), "en haut à gauche");
		assertEquals(1, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.3, 0.7, 0.0), "en haut à droite");
		assertEquals(2, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.7, 0.3, 0.0), "en bas à gauche");
		assertEquals(3, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.3, 0.3, 0.0), "en bas à droite");
		assertEquals(-1, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.95, 0.95, 0.0), "liseré");
		assertEquals(-1, ButtonPanelLayout.buttonAt(Direction.NORTH, 0.5, 0.7, 0.0), "séparation");
		// Face est (x = 1), vue de l'est : la droite du joueur est au nord (z petit).
		assertEquals(1, ButtonPanelLayout.buttonAt(Direction.EAST, 1.0, 0.7, 0.3));
		assertEquals(2, ButtonPanelLayout.buttonAt(Direction.EAST, 1.0, 0.3, 0.7));
		// Face vers le haut (rotation x = 270 du modèle) : haut de la texture au sud, droite à l'ouest.
		assertEquals(0, ButtonPanelLayout.buttonAt(Direction.UP, 0.7, 1.0, 0.7));
		assertEquals(3, ButtonPanelLayout.buttonAt(Direction.UP, 0.3, 1.0, 0.3));
		// Face vers le bas (x = 90) : haut de la texture au nord, droite à l'ouest.
		assertEquals(0, ButtonPanelLayout.buttonAt(Direction.DOWN, 0.7, 0.0, 0.3));
	}
}
