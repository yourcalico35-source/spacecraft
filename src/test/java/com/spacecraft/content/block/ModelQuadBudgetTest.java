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
	 * puis 1,25 × la mesure à l'installation de son modèle Blockbench validé (arrondi au quad supérieur). Les 18 anciens blocs redessinés
	 * le 2026-12-24 : kit de survie 522, batterie 894, batterie avancée 2 076, petit réacteur 1 655, gros réacteur 2 532, raffinerie 2 112,
	 * cockpit et cabine passager 1 203 chacun, siège de pilotage 368, siège passager 320, trieur de convoyeurs 297, petit atmosphérique 666,
	 * grand 1 212, petit ionique 609, gros 1 263, petit hydrogène 723, gros 1 401 ; commande à distance 285 et caméra 267, qui gardent leur
	 * plafond d'avant, plus bas que 1,25 × la mesure. L'assembleur, refait le 2026-12-23, mesure 1 422 : il garde son plafond
	 * d'estimation, plus bas que 1,25 × la mesure. Les 24 blocs d'une case en relief du même jour : mesures dans GUIDE_STYLE §8.
	 * Blocs agrandis (BLOCS_GRANDE_TAILLE_DESIGN) : réservoir d'oxygène 654, réservoir d'hydrogène 636,
	 * générateur O2/H2 870, moteur à hydrogène 834, balise 465, antenne 948, salle médicale 948, panneau solaire 447, panneau solaire
	 * avancé 444, grand conteneur 1 230, foreuse 807, soudeuse 753, meuleuse 711,
	 * lance-missiles 651, train d'atterrissage 597, piston 378.
	 */
	private static final Map<String, Integer> BLOCK_CAPS = Map.ofEntries(Map.entry("survival_kit", 653), Map.entry("battery", 1_118),
		Map.entry("advanced_battery", 2_595), Map.entry("small_reactor", 2_069), Map.entry("large_reactor", 3_165),
		Map.entry("assembler", 1_688), Map.entry("refinery", 2_640), Map.entry("cockpit", 1_504), Map.entry("conveyor_sorter", 372),
		Map.entry("remote_control", 353), Map.entry("camera", 278),
		Map.entry("passenger_cabin", 1_504), Map.entry("pilot_seat", 460), Map.entry("passenger_seat", 400),
		Map.entry("atmospheric_thruster", 833), Map.entry("large_atmospheric_thruster", 1_515), Map.entry("ion_thruster", 762),
		Map.entry("large_ion_thruster", 1_579), Map.entry("hydrogen_thruster", 904), Map.entry("large_hydrogen_thruster", 1_752),
		// Blocs d'une case en relief (2026-12-23) : 1,25 × la mesure.
		Map.entry("small_cargo_container", 462), Map.entry("conveyor_junction", 315), Map.entry("connector", 1_534),
		Map.entry("merge_block", 688), Map.entry("air_vent", 458), Map.entry("gyroscope", 728), Map.entry("gravity_generator", 893),
		Map.entry("interior_light", 288), Map.entry("gatling_gun", 593), Map.entry("magnetic_plate", 269), Map.entry("rotor", 323),
		Map.entry("rotor_head", 334), Map.entry("hinge", 240), Map.entry("hinge_head", 304), Map.entry("piston_head", 192),
		Map.entry("wheel_suspension_1x1", 319), Map.entry("wheel_suspension_2x2", 319), Map.entry("wheel_suspension_3x3", 319),
		Map.entry("programmable_block", 613), Map.entry("timer_block", 550), Map.entry("sensor", 482), Map.entry("event_controller", 519),
		Map.entry("button_panel", 1_224), Map.entry("projector", 738),
		// Écrans des programmes : 225, 300 et 445 mesurés à l'installation de leurs modèles validés (2026-12-25).
		Map.entry("screen_1x1", 282), Map.entry("screen_2x1", 375), Map.entry("screen_3x2", 557),
		// Successeurs des anciens blocs d'une case (2026-12-23) : 1,25 × la mesure, bloc par bloc à leur activation.
		Map.entry("oxygen_tank_1x2x1", 818), Map.entry("hydrogen_tank_1x2x1", 795),
		Map.entry("oxygen_hydrogen_generator_1x2x1", 1_088), Map.entry("hydrogen_engine_1x1x2", 1_043), Map.entry("beacon_1x2x1", 582),
		Map.entry("antenna_1x6x2", 1_185), Map.entry("medical_room_2x1x2", 1_185), Map.entry("solar_panel_4x2x1", 559),
		Map.entry("advanced_solar_panel_4x2x1", 555), Map.entry("large_cargo_container_3x3x3", 1_538),
		Map.entry("ship_drill_1x1x3", 1_009), Map.entry("ship_welder_1x1x2", 942), Map.entry("ship_grinder_1x1x2", 889),
		Map.entry("missile_launcher_1x1x2", 814), Map.entry("landing_gear_1x3x2", 747), Map.entry("piston_1x1x2", 473),
		Map.entry("gatling_turret_3x3x3", 649), Map.entry("missile_turret_3x3x3", 649));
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
