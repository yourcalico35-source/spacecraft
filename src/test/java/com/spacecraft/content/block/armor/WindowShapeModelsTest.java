package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Ressources générées des formes en vitre : chaque palier vitré (complet, partiel, endommagé) reprend la texture de la fenêtre en
 * <b>translucide forcé</b>, comme son cube (sans quoi la partie vitrée serait découpée ou opaque), le squelette le treillis commun ;
 * l'état de bloc a ses 96 variantes (24 orientations × 4 paliers).
 */
class WindowShapeModelsTest {
	private final Path assets = Path.of(System.getProperty("spacecraft.buildDir", "build")).toAbsolutePath().getParent()
		.resolve("src/main/generated/assets/spacecraft");

	/** {@link ArmorMaterial} lit les sons et les couleurs du jeu : sans registres prêts, son chargement échoue pour tous les tests qui suivent. */
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private JsonObject json(String path) throws IOException {
		Path file = assets.resolve(path + ".json");
		assertTrue(Files.exists(file), "ressource absente : " + file);
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
	}

	@Test
	void everyGlazedStageIsForcedTranslucent() throws IOException {
		for (ArmorShape shape : ArmorShape.values()) {
			String name = ArmorMaterial.WINDOW.blockId(shape);
			assertEquals("window_" + shape.id(), name);
			for (String suffix : new String[] {"", "_partial", "_damaged"}) {
				JsonObject model = json("models/block/" + name + suffix);
				assertEquals("spacecraft:block/template_armor_" + shape.id(), model.get("parent").getAsString(), name + suffix);
				JsonElement texture = model.getAsJsonObject("textures").get("all");
				assertTrue(texture.isJsonObject() && texture.getAsJsonObject().get("force_translucent").getAsBoolean(), name + suffix + " : " + texture);
				assertEquals("spacecraft:block/window_block" + suffix, texture.getAsJsonObject().get("sprite").getAsString(), name + suffix);
			}
			JsonObject variants = json("blockstates/" + name).getAsJsonObject("variants");
			assertEquals(96, variants.size(), name);
			for (Map.Entry<String, JsonElement> variant : variants.entrySet()) {
				String stage = variant.getKey().replaceAll(".*build_stage=([a-z]+).*", "$1");
				String expected = switch (stage) {
					case "complete" -> "spacecraft:block/" + name;
					case "frame" -> "spacecraft:block/armor_" + shape.id() + "_frame";
					default -> "spacecraft:block/" + name + "_" + stage;
				};
				assertEquals(expected, variant.getValue().getAsJsonObject().get("model").getAsString(), name + " " + variant.getKey());
			}
			assertEquals("spacecraft:block/" + name, json("items/" + name).getAsJsonObject("model").get("model").getAsString());
		}
	}
}
