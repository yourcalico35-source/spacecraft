package com.spacecraft.content.block;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.client.render.connected.PaintQuads;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ConnectedTileQuads;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Garde-fou du budget de quads (MULTICELL_DESIGN, décision 6) dans {@code ./gradlew build} : le plafond de 600 000 quads distincts
 * n'était vérifié que par les tests client ({@code MultiCellBudget}, modèles cuits). Ce test le borne sans lancer le jeu, depuis les
 * ressources du mod (états de bloc, modèles générés et gabarits) :
 * <ul>
 *   <li>chaque variante d'état de bloc (variantes et parties de {@code multipart}, listes pondérées comprises) désigne un modèle et une
 *       rotation (x, y, z, {@code uvlock}) ; la cuisson vanilla cuit une fois chaque couple distinct, partagé par tous les états qui le
 *       désignent ;</li>
 *   <li>un couple donne autant de quads que de faces d'éléments de son modèle (les éléments du premier parent qui en a, comme
 *       {@code ResolvedModel}) ; un gabarit de forme d'armure ({@code "fabric:type": "spacecraft:armor_shape"}) autant que
 *       {@link ShapeQuads} en découpe dans les faces de la forme tournée (le découpage même de {@code ArmorShapeGeometry}) ; les
 *       parents vanilla utilisés ont leur nombre de faces relevé dans {@link #VANILLA_FACES} (un parent inconnu fait échouer) ;</li>
 *   <li>une entrée du levier L2 ({@code "fabric:type": "spacecraft:multicell_part"}, docs/MULTICELL_L2_DESIGN.md §6.1) désigne un
 *       modèle de case cuit <b>une seule fois</b>, en identité (ses rotations sont cuites à la demande au rendu) : chaque modèle L2
 *       distinct compte ses faces d'éléments une fois ; un modèle à la fois L2 et vanilla compte deux fois (deux cuissons) ;</li>
 *   <li>une entrée à textures connectées ({@code "fabric:type": "spacecraft:connected"}, ARMOR_SHAPES_DESIGN, « Textures connectées ») compte comme une
 *       variante vanilla (sa part sans voisins) ; les quads de ses tuiles, cuits à la demande au rendu, s'ajoutent en entier, au
 *       <b>pire cas</b> ({@link ConnectedTileQuads}) ;</li>
 *   <li>la peinture (docs/PAINT_DESIGN.md) ajoute ce que son code garde en mémoire, au pire cas aussi ({@link PaintQuads}, qui exécute le
 *       code du client) ;</li>
 *   <li>la somme est une <b>borne haute</b> des quads distincts du mod : la mesure client compte les {@code BakedQuad} par identité,
 *       et l'interning de la cuisson peut fusionner deux quads identiques de deux couples ; elle compte aussi les triplets (x, y, z)
 *       alors que vanilla partage par {@code OctahedralGroup} (sans effet ici : les 24 orientations sont 24 groupes distincts).</li>
 * </ul>
 * Total estimé = quads des états hors du mod (mesurés par le client en vanilla, lus dans {@link #REFERENCE}, fichier que
 * {@code MultiCellBudget} contrôle à chaque mesure) + borne du mod ; échoue au-delà de {@link #TARGET} (levier L2 en place), ou de
 * {@link #TARGET_WITHOUT_L2} si aucune entrée L2 n'est trouvée (bascule {@code MultiCellModels.LAZY_ROTATION} à {@code false}).
 * Plafonds par bloc (B4, REFONTE_BLOCS_PLAN D1) : quads d'identité des modèles L2 distincts de chaque bloc de {@link #BLOCK_CAPS} ; un
 * bloc sans modèle L2 est journalisé « hors L2 » sans échec.
 */
class ModelQuadBudgetTest {
	/** Cible du total avec le levier L2 (docs/MULTICELL_L2_DESIGN.md §6.1, REFONTE_BLOCS_PLAN D1). */
	private static final int TARGET = 300_000;
	/** Cible du total sans entrée L2 (bascule à {@code false} : plafond 600 000 de {@code MultiCellBudget}, marge de 20 000). */
	private static final int TARGET_WITHOUT_L2 = 580_000;
	/** Type d'état du levier L2 ({@code MultiCellPartModel.Unbaked}). */
	private static final String LAZY_TYPE = "spacecraft:multicell_part";
	/** Type d'état des textures connectées ({@code ConnectedModel.Unbaked}). */
	private static final String CONNECTED_TYPE = "spacecraft:connected";
	/**
	 * Plafonds par bloc en quads d'identité (B4) : 1,25 × l'estimation de REFONTE_BLOCS_PLAN.md tant que le bloc n'est pas refait,
	 * puis 1,25 × la mesure à l'installation de son modèle Blockbench validé (arrondi au quad supérieur) : kit de survie 1 257,
	 * batterie 2 400, batterie avancée 4 860, petit réacteur 2 845, gros réacteur 3 701, raffinerie 2 253, poste de pilotage 1 620
	 * (COCKPIT_L_DESIGN §6 : 6 cases, 540 quads cuits par palier détaillé ; plafond estimé d'avant, 2 700), trieur de convoyeurs 429
	 * (fiche 10 : 143 quads par palier détaillé, trois paliers), commande à distance 282 (fiche 11 : 94 quads par palier détaillé) et
	 * caméra 222 (fiche 12 : 74 quads par palier détaillé).
	 */
	private static final Map<String, Integer> BLOCK_CAPS = Map.ofEntries(Map.entry("survival_kit", 1_572), Map.entry("battery", 3_000),
		Map.entry("advanced_battery", 6_075), Map.entry("small_reactor", 3_557), Map.entry("large_reactor", 4_627),
		Map.entry("assembler", 1_688), Map.entry("refinery", 2_817), Map.entry("cockpit", 2_025), Map.entry("conveyor_sorter", 537),
		Map.entry("remote_control", 353), Map.entry("camera", 278));
	/**
	 * Quads distincts des états qui ne sont pas du mod, mesurés par {@code MultiCellBudget} en vanilla (clé
	 * {@code outside_mod.vanilla}) ; le test client échoue si sa mesure s'en écarte, ce fichier se remesure alors.
	 */
	private static final String REFERENCE = "src/gametest/resources/spacecraft_quad_budget.properties";
	/** Faces d'éléments des modèles vanilla que les modèles du mod prennent pour parents (relevées dans le jar client 26.1.2). */
	private static final Map<String, Integer> VANILLA_FACES = Map.of("minecraft:block/block", 0, "minecraft:block/cube", 6,
		"minecraft:block/stairs", 11, "minecraft:block/inner_stairs", 15, "minecraft:block/outer_stairs", 11);
	/** Parents vanilla sans éléments propres : leur géométrie est celle de leur parent. */
	private static final Map<String, String> VANILLA_PARENT = Map.of("minecraft:block/cube_all", "minecraft:block/cube",
		"minecraft:block/cube_bottom_top", "minecraft:block/cube", "minecraft:block/cube_column", "minecraft:block/cube",
		"minecraft:block/orientable", "minecraft:block/orientable_with_bottom", "minecraft:block/orientable_with_bottom", "minecraft:block/cube");

	/** Modèle et rotation d'une variante : la clé de cuisson. */
	private record Baked(String model, int x, int y, int z, boolean uvlock) {
	}

	/** Géométrie résolue d'un modèle : faces d'éléments, ou forme d'armure (découpée selon la rotation). */
	private record Geometry(int faces, ArmorShape shape) {
	}

	/** Racine du projet ; absolue, sans quoi {@code Path.of("build").getParent()} (propriété absente, hors de Gradle) serait null. */
	private final Path root = Path.of(System.getProperty("spacecraft.buildDir", "build")).toAbsolutePath().getParent();
	private final Path assets = root.resolve("src/main");
	private final Map<String, Geometry> geometries = new HashMap<>();
	private final Map<OctahedralGroup, ShapeOrientation> orientations = new HashMap<>();

	@Test
	void distinctQuadsStayUnderTheTarget() throws IOException {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Quadrant[] q = orientation.modelRotation();
			orientations.put(Quadrant.fromXYZAngles(q[0], q[1], q[2]), orientation);
		}
		Set<Baked> baked = new HashSet<>();
		Set<String> lazy = new TreeSet<>();
		Map<String, Set<String>> lazyByBlock = new TreeMap<>();
		int[] entries = new int[1];
		Map<String, JsonObject> connected = new TreeMap<>();
		Path blockstates = assets.resolve("generated/assets/spacecraft/blockstates");
		try (Stream<Path> files = Files.list(blockstates)) {
			for (Path file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
				String name = file.getFileName().toString();
				Variants variants = new Variants(name.substring(0, name.length() - ".json".length()), baked, lazy, lazyByBlock, connected, entries);
				JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
				if (root.has("variants")) {
					for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("variants").entrySet()) {
						variants.collect(entry.getValue());
					}
				}
				if (root.has("multipart")) {
					for (JsonElement part : root.getAsJsonArray("multipart")) {
						variants.collect(part.getAsJsonObject().get("apply"));
					}
				}
			}
		}
		assertTrue(entries[0] > 1000, "états de bloc introuvables sous " + blockstates + " : " + entries[0] + " entrées de variantes lues");
		long vanillaQuads = 0;
		long armorQuads = 0;
		for (Baked key : baked) {
			Geometry geometry = geometry(key.model());
			if (geometry.shape() != null) {
				int quads = armorQuads(geometry.shape(), key);
				armorQuads += quads;
				vanillaQuads += quads;
			} else {
				vanillaQuads += geometry.faces();
			}
		}
		long identityQuads = 0;
		for (String model : lazy) {
			identityQuads += lazyFaces(model);
		}
		assertTrue(connected.size() == ConnectedTileQuads.SETS, "jeux de tuiles connectées à compter : " + connected.keySet());
		long tileQuads = ConnectedTileQuads.worstCase();
		int target = lazy.isEmpty() ? TARGET_WITHOUT_L2 : TARGET;
		long paintQuads = PaintQuads.worstCase(connected.values(), target);
		long modQuads = vanillaQuads + identityQuads + tileQuads + paintQuads;
		int outsideMod = outsideMod();
		long total = outsideMod + modQuads;
		// Plafonds par bloc (B4) : quads d'identité des modèles L2 distincts de chaque bloc.
		StringBuilder blocks = new StringBuilder();
		Map<String, Long> overCap = new TreeMap<>();
		Set<String> reported = new TreeSet<>(BLOCK_CAPS.keySet());
		reported.addAll(lazyByBlock.keySet());
		for (String block : reported) {
			Set<String> models = lazyByBlock.get(block);
			Integer cap = BLOCK_CAPS.get(block);
			String capText = cap == null ? "" : " (plafond " + cap + ")";
			if (models == null) {
				blocks.append(String.format(Locale.ROOT, "%n  %-28s hors L2%s", block, capText));
				continue;
			}
			long quads = 0;
			for (String model : models) {
				quads += lazyFaces(model);
			}
			blocks.append(String.format(Locale.ROOT, "%n  %-28s %4d modèles L2, %6d quads d'identité%s", block, models.size(), quads, capText));
			if (cap != null && quads > cap) {
				overCap.put(block, quads);
			}
		}
		String report = String.format(Locale.ROOT, "%d entrées de variantes ; %d couples vanilla (%d quads, dont formes d'armure %d) ; "
			+ "%d modèles L2 (%d quads d'identité) ; tuiles connectées %d quads au pire ; peinture %d quads au pire ; "
			+ "borne du mod %d quads ; total estimé %d (états hors du mod : %d) ; cible %d%s", entries[0],
			baked.size(), vanillaQuads, armorQuads, lazy.size(), identityQuads, tileQuads, paintQuads, modQuads, total, outsideMod, target,
			lazy.isEmpty() ? " (aucune entrée L2)" : "");
		System.out.println("[ModelQuadBudget] " + report + blocks);
		assertTrue(total <= target, "budget de quads dépassé : " + report + " ; levier L2 (docs/MULTICELL_L2_DESIGN.md) avant tout nouveau bloc");
		assertTrue(overCap.isEmpty(), "plafond par bloc (B4) dépassé, quads d'identité : " + overCap + " ; plafonds " + BLOCK_CAPS);
	}

	/** Faces d'éléments d'un modèle L2 (cuit une fois, en identité) ; échec si sa géométrie n'est pas un cuboïde (forme d'armure). */
	private int lazyFaces(String model) throws IOException {
		Geometry geometry = geometry(model);
		assertTrue(geometry.shape() == null, "modèle L2 non cuboïde : " + model + " (forme d'armure " + geometry.shape() + ")");
		return geometry.faces();
	}

	/** Quads hors du mod en vanilla, lus dans {@link #REFERENCE}. */
	private int outsideMod() throws IOException {
		Path file = root.resolve(REFERENCE);
		assertTrue(Files.exists(file), "référence des quads hors du mod introuvable : " + file);
		Properties reference = new Properties();
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			reference.load(reader);
		}
		String value = reference.getProperty("outside_mod.vanilla");
		assertNotNull(value, "clé outside_mod.vanilla absente de " + file);
		return Integer.parseInt(value.trim());
	}

	/**
	 * Variantes d'un fichier d'états ({@code block} : son nom) : une entrée vanilla ajoute son couple à {@code baked}, une entrée L2 son
	 * modèle à {@code lazy} et à {@code lazyByBlock[block]}, une entrée connectée son couple à {@code baked} et
	 * elle-même à {@code connected}, par préfixe de tuiles ; {@code entries[0]} compte les entrées lues. Un autre {@code fabric:type}, ou
	 * {@code uvlock} sur une entrée L2 ou connectée, fait échouer.
	 */
	private record Variants(String block, Set<Baked> baked, Set<String> lazy, Map<String, Set<String>> lazyByBlock, Map<String, JsonObject> connected,
		int[] entries) {
		void collect(JsonElement variant) {
			if (variant.isJsonArray()) {
				// Liste pondérée : chaque variante est cuite.
				JsonArray list = variant.getAsJsonArray();
				for (JsonElement element : list) {
					collect(element);
				}
				return;
			}
			JsonObject object = variant.getAsJsonObject();
			entries[0]++;
			boolean uvlock = object.has("uvlock") && object.get("uvlock").getAsBoolean();
			String model = namespaced(object.get("model").getAsString());
			if (object.has("fabric:type")) {
				String type = object.get("fabric:type").getAsString();
				if (!LAZY_TYPE.equals(type) && !CONNECTED_TYPE.equals(type)) {
					fail("états de " + block + " : type d'état inconnu de ce test « " + type + " » (" + model + ")");
				}
				assertTrue(!uvlock, "états de " + block + " : uvlock refusé par " + type + " (" + model + ")");
				if (CONNECTED_TYPE.equals(type)) {
					JsonElement tiles = object.get("tiles");
					connected.put(tiles.isJsonObject() ? tiles.getAsJsonObject().get("sprite").getAsString() : tiles.getAsString(), object);
					baked.add(new Baked(model, angle(object, "x"), angle(object, "y"), angle(object, "z"), false));
					return;
				}
				lazy.add(model);
				lazyByBlock.computeIfAbsent(block, key -> new TreeSet<>()).add(model);
				return;
			}
			baked.add(new Baked(model, angle(object, "x"), angle(object, "y"), angle(object, "z"), uvlock));
		}
	}

	private static int angle(JsonObject object, String key) {
		return object.has(key) ? object.get(key).getAsInt() : 0;
	}

	private static String namespaced(String id) {
		return id.contains(":") ? id : "minecraft:" + id;
	}

	/** Géométrie d'un modèle : la sienne, sinon celle du premier parent qui en a une. */
	private Geometry geometry(String id) throws IOException {
		Geometry known = geometries.get(id);
		if (known != null) {
			return known;
		}
		Geometry geometry;
		if (VANILLA_FACES.containsKey(id)) {
			geometry = new Geometry(VANILLA_FACES.get(id), null);
		} else if (VANILLA_PARENT.containsKey(id)) {
			geometry = geometry(VANILLA_PARENT.get(id));
		} else {
			JsonObject model = model(id);
			if (model.has("fabric:type")) {
				String type = model.get("fabric:type").getAsString();
				if (!"spacecraft:armor_shape".equals(type)) {
					fail("modèle " + id + " : chargeur inconnu « " + type + " », à compter dans ce test");
				}
				ArmorShape shape = ArmorShape.CODEC.byName(model.get("shape").getAsString());
				assertNotNull(shape, "forme d'armure inconnue dans " + id);
				geometry = new Geometry(0, shape);
			} else if (model.has("elements")) {
				int faces = 0;
				for (JsonElement element : model.getAsJsonArray("elements")) {
					JsonObject object = element.getAsJsonObject();
					faces += object.has("faces") ? object.getAsJsonObject("faces").size() : 0;
				}
				geometry = new Geometry(faces, null);
			} else if (model.has("parent")) {
				geometry = geometry(namespaced(model.get("parent").getAsString()));
			} else {
				geometry = new Geometry(0, null);
			}
		}
		geometries.put(id, geometry);
		return geometry;
	}

	/** JSON d'un modèle du mod (généré ou écrit à la main) ; un modèle vanilla absent des tables fait échouer. */
	private JsonObject model(String id) throws IOException {
		String[] parts = id.split(":", 2);
		if (!"spacecraft".equals(parts[0])) {
			fail("modèle vanilla " + id + " absent de VANILLA_FACES / VANILLA_PARENT : relever son nombre de faces dans le jar client");
		}
		for (String root : List.of("generated", "resources")) {
			Path file = assets.resolve(root).resolve("assets/spacecraft/models").resolve(parts[1] + ".json");
			if (Files.exists(file)) {
				return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
			}
		}
		fail("modèle introuvable : " + id);
		return null;
	}

	/** Quart de tour d'un angle de variante (degrés, multiple de 90). */
	private static Quadrant quadrant(int degrees) {
		assertTrue(degrees % 90 == 0, "angle de variante hors des quarts de tour : " + degrees);
		return Quadrant.values()[Math.floorMod(degrees / 90, 4)];
	}

	/** Quads d'une forme d'armure tournée par la variante, découpés comme {@code ArmorShapeGeometry#bake}. */
	private int armorQuads(ArmorShape shape, Baked key) {
		OctahedralGroup group = Quadrant.fromXYZAngles(quadrant(key.x()), quadrant(key.y()), quadrant(key.z()));
		ShapeOrientation orientation = orientations.get(group);
		assertNotNull(orientation, "rotation de variante sans orientation : " + key);
		int quads = 0;
		for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
			quads += ShapeQuads.quads(face.vertices(), face.nearestDirection()).size();
		}
		return quads;
	}
}
