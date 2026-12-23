package com.spacecraft.content.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Sens des outils tenus en main (models/item/handheld_gun et handheld_device), avec le calcul du jeu ({@code ItemTransform#apply}, la main
 * gauche inversant y et z). Repères : en première personne, x à droite, y en haut, −z vers l'avant ; en troisième personne, celui de la
 * main du bras pendant, y vers l'avant et z vers le haut ({@code ItemInHandLayer}). Un pistolet, dessiné bouche à droite, pointe devant ;
 * un appareil, dessiné de face, montre son écran à celui qui le tient. Les modèles générés des outils prennent bien ces poses.
 */
class HeldToolPoseTest {
	private static final Path ROOT = projectRoot();
	private static final Path MODELS = ROOT.resolve("src/main/resources/assets/spacecraft/models/item");
	private static final Path GENERATED = ROOT.resolve("src/main/generated/assets/spacecraft/models/item");

	/** Racine du projet : les tests tournent dans {@code build/junit}. */
	private static Path projectRoot() {
		Path dir = Path.of("").toAbsolutePath();
		while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
			dir = dir.getParent();
		}
		if (dir == null) {
			throw new IllegalStateException("racine du projet introuvable");
		}
		return dir;
	}

	private static JsonObject json(Path file) throws IOException {
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
	}

	/** Direction, dans la main {@code context}, de la direction {@code (x, y, z)} de l'image. */
	private static Vector3f held(String model, String context, float x, float y, float z) throws IOException {
		JsonArray rotation = json(MODELS.resolve(model + ".json")).getAsJsonObject("display").getAsJsonObject(context).getAsJsonArray("rotation");
		float side = context.endsWith("lefthand") ? -1.0F : 1.0F;
		float degrees = (float) (Math.PI / 180.0);
		return new Quaternionf().rotationXYZ(rotation.get(0).getAsFloat() * degrees, side * rotation.get(1).getAsFloat() * degrees,
			side * rotation.get(2).getAsFloat() * degrees).transform(new Vector3f(x, y, z));
	}

	@Test
	void gunsPointForward() throws IOException {
		for (String hand : List.of("righthand", "lefthand")) {
			assertTrue(held("handheld_gun", "firstperson_" + hand, 1, 0, 0).z < -0.95F, "première personne, bouche devant : " + hand);
			assertTrue(held("handheld_gun", "firstperson_" + hand, 0, 1, 0).y > 0.95F, "première personne, poignée en bas : " + hand);
			assertTrue(held("handheld_gun", "thirdperson_" + hand, 1, 0, 0).y > 0.9F, "troisième personne, bouche devant : " + hand);
			assertTrue(held("handheld_gun", "thirdperson_" + hand, 0, 1, 0).z > 0.9F, "troisième personne, poignée en bas : " + hand);
		}
	}

	@Test
	void devicesShowTheirScreenToTheHolder() throws IOException {
		for (String hand : List.of("righthand", "lefthand")) {
			assertTrue(held("handheld_device", "firstperson_" + hand, 0, 0, 1).z > 0.9F, "première personne, écran vers les yeux : " + hand);
			assertTrue(held("handheld_device", "firstperson_" + hand, 0, 1, 0).y > 0.9F, "première personne, droit : " + hand);
			assertTrue(held("handheld_device", "thirdperson_" + hand, 0, 0, 1).y < -0.9F, "troisième personne, écran vers le porteur : " + hand);
			assertTrue(held("handheld_device", "thirdperson_" + hand, 0, 1, 0).z > 0.9F, "troisième personne, droit : " + hand);
		}
	}

	@Test
	void everyToolUsesItsPose() throws IOException {
		for (String tool : List.of("welder", "grinder", "hand_drill")) {
			assertEquals("spacecraft:item/handheld_gun", json(GENERATED.resolve(tool + ".json")).get("parent").getAsString(), tool);
		}
		for (String tool : List.of("construction_tool", "grid_converter")) {
			assertEquals("spacecraft:item/handheld_device", json(GENERATED.resolve(tool + ".json")).get("parent").getAsString(), tool);
		}
	}
}
