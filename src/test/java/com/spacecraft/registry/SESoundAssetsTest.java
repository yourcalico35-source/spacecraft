package com.spacecraft.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.spacecraft.ship.thrust.sound.OggVorbisInfo;
import com.spacecraft.ship.thrust.sound.ThrusterSoundIds;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Sons des blocs, des outils, des armes et des écrans (docs/BLOCK_SOUNDS_DESIGN.md §7), lus dans les fichiers :
 * <ul>
 *   <li>{@code sounds.json} généré : chaque événement de {@link SESound}, tous ses fichiers, son volume et sa hauteur, jamais en flux ;
 *   aucun événement du mod qui ne soit pas dans une table ;</li>
 *   <li>un sous-titre par événement, en anglais et en français ;</li>
 *   <li>chaque fichier présent, en Ogg Vorbis mono à 48 kHz, sans orphelin, à la durée que demandent les sons enchaînés ;</li>
 *   <li>la hauteur entendue est celle qui a été validée : hauteur du code × hauteur de {@code sounds.json} = 1 ;</li>
 *   <li>plus aucun son de Minecraft dans le code du mod, hors {@link #VANILLA_ALLOWED}.</li>
 * </ul>
 */
class SESoundAssetsTest {
	private static final Path ROOT = projectRoot();
	private static final Path GENERATED = ROOT.resolve("src/main/generated/assets/spacecraft");
	private static final Path OGG_DIR = ROOT.resolve("src/main/resources/assets/spacecraft/sounds/" + SESound.FOLDER);
	private static final double TICK = 0.05;

	/**
	 * Sons de Minecraft gardés, par classe : aucun son du mod n'a été validé pour eux (combinaison, avis du HUD, refus d'un raccourci,
	 * téléportation), ou le bloc est de la roche (minerais) ou de Minecraft (fours à bord). {@code BlockMass} ne fait que comparer la
	 * matière des blocs des autres mods.
	 */
	private static final Map<String, Set<String>> VANILLA_ALLOWED = Map.of(
		"ConstructionShortcuts", Set.of("SoundEvents.NOTE_BLOCK_BASS"),
		"SuitAlerts", Set.of("SoundEvents.NOTE_BLOCK_BIT"),
		"SuitService", Set.of("SoundEvents.ARMOR_EQUIP_IRON", "SoundEvents.ARMOR_EQUIP_GENERIC", "SoundEvents.BEACON_ACTIVATE", "SoundEvents.BEACON_DEACTIVATE"),
		"SuitInputCollector", Set.of("SoundEvents.ARMOR_EQUIP_IRON", "SoundEvents.ARMOR_EQUIP_GENERIC", "SoundEvents.BEACON_ACTIVATE",
			"SoundEvents.BEACON_DEACTIVATE"),
		"JetpackSoundInstance", Set.of("SoundEvents.ELYTRA_FLYING"),
		"PearlLandings", Set.of("SoundEvents.PLAYER_TELEPORT"),
		"ShipFurnace", Set.of("SoundEvents.FURNACE_FIRE_CRACKLE", "SoundEvents.BLASTFURNACE_FIRE_CRACKLE", "SoundEvents.SMOKER_SMOKE"),
		"ModBlocks", Set.of("SoundType.STONE", "SoundType.DEEPSLATE"));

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

	private static JsonObject json(Path file) throws IOException {
		return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
	}

	@Test
	void whatThePlayerHearsIsTheValidatedPitch() {
		Set<String> paths = new HashSet<>();
		for (SESound sound : SESound.values()) {
			assertTrue(paths.add(sound.path()), "événement en double " + sound.path());
			assertEquals(1.0, sound.pitch() * sound.jsonPitch(), 1.0e-3, sound + " : hauteur entendue");
			assertTrue(sound.pitch() >= 0.5F && sound.pitch() * sound.jsonPitch() <= 2.0F, sound + " : hauteur hors des bornes de Minecraft");
			assertTrue(sound.volume() > 0.0F && sound.jsonVolume() > 0.0F, sound + " : muet");
		}
	}

	@Test
	void generatedSoundsJsonMatchesTheTable() throws IOException {
		JsonObject root = json(GENERATED.resolve("sounds.json"));
		List<String> problems = new ArrayList<>();
		Set<String> known = new HashSet<>(Set.of("suit.visor_open", "suit.visor_close", "suit.helmet_fold", "suit.helmet_unfold"));
		ThrusterSoundIds.ALL.forEach(entry -> known.add(entry.event()));
		for (SESound sound : SESound.values()) {
			known.add(sound.path());
			JsonElement element = root.get(sound.path());
			if (element == null) {
				problems.add(sound.path() + " : absent");
				continue;
			}
			JsonObject event = element.getAsJsonObject();
			// Le clic d'écran n'a pas de sous-titre, comme celui de Minecraft.
			if (!Objects.equals(sound.subtitle(), event.has("subtitle") ? event.get("subtitle").getAsString() : null)) {
				problems.add(sound.path() + " : sous-titre " + event.get("subtitle"));
			}
			List<String> files = new ArrayList<>();
			JsonArray sounds = event.getAsJsonArray("sounds");
			for (JsonElement entry : sounds) {
				JsonObject file = entry.isJsonObject() ? entry.getAsJsonObject() : new JsonObject();
				files.add(entry.isJsonObject() ? file.get("name").getAsString() : entry.getAsString());
				float volume = file.has("volume") ? file.get("volume").getAsFloat() : 1.0F;
				float pitch = file.has("pitch") ? file.get("pitch").getAsFloat() : 1.0F;
				if (Math.abs(volume - sound.jsonVolume()) > 1.0e-4 || Math.abs(pitch - sound.jsonPitch()) > 1.0e-4) {
					problems.add(sound.path() + " : " + entry + " au lieu du volume " + sound.jsonVolume() + " et de la hauteur " + sound.jsonPitch());
				}
				if (sound.range() != (file.has("attenuation_distance") ? file.get("attenuation_distance").getAsInt() : 16)) {
					problems.add(sound.path() + " : portée");
				}
				if (file.has("stream") && file.get("stream").getAsBoolean()) {
					problems.add(sound.path() + " : en flux");
				}
				if (sound.preload() != (file.has("preload") && file.get("preload").getAsBoolean())) {
					problems.add(sound.path() + " : préchargement");
				}
			}
			if (!files.equals(sound.files().stream().map(file -> "spacecraft:" + file).toList())) {
				problems.add(sound.path() + " : fichiers " + files);
			}
		}
		for (String key : root.keySet()) {
			if (!known.contains(key)) {
				problems.add(key + " : événement hors des tables");
			}
		}
		assertTrue(problems.isEmpty(), "sounds.json :\n" + String.join("\n", problems));
	}

	@Test
	void everySoundButTheScreenClickHasASubtitleInBothLanguages() throws IOException {
		assertEquals(List.of(SESound.UI_CLICK), Stream.of(SESound.values()).filter(sound -> sound.subtitle() == null).toList(), "sons sans sous-titre");
		for (String file : List.of("en_us.json", "fr_fr.json")) {
			JsonObject lang = json(GENERATED.resolve("lang").resolve(file));
			List<String> missing = new ArrayList<>();
			assertFalse(lang.has(SESound.SUBTITLE_PREFIX + SESound.UI_CLICK.path()), file + " : sous-titre du clic d'écran");
			for (SESound sound : SESound.values()) {
				if (sound.subtitle() != null && (!lang.has(sound.subtitle()) || lang.get(sound.subtitle()).getAsString().isBlank())) {
					missing.add(sound.subtitle());
				}
			}
			assertTrue(missing.isEmpty(), file + " : sous-titres manquants " + missing);
		}
	}

	@Test
	void everyFileIsMonoVorbisWithoutOrphans() throws IOException {
		List<String> problems = new ArrayList<>();
		Set<String> expected = new TreeSet<>();
		for (SESound sound : SESound.values()) {
			for (String file : sound.files()) {
				String name = file.substring(SESound.FOLDER.length() + 1) + ".ogg";
				expected.add(name);
				if (!Files.isRegularFile(OGG_DIR.resolve(name))) {
					problems.add(name + " : absent");
					continue;
				}
				OggVorbisInfo info = OggVorbisInfo.read(OGG_DIR.resolve(name));
				if (info.channels() != 1 || info.sampleRate() != 48_000) {
					problems.add(name + " : " + info.channels() + " canaux, " + info.sampleRate() + " Hz");
				}
				double seconds = switch (sound) {
					// Trois pas de 4 ticks par fichier (outils), six pour la gatling ; quatre cases de rideau par boucle.
					case HAND_WELDER, SHIP_WELDER, HAND_GRINDER, SHIP_GRINDER, HAND_DRILL, SHIP_DRILL -> 3 * SESound.TOOL_INTERVAL * TICK;
					case GATLING -> 6 * 4 * TICK;
					case SHUTTER_LOOP -> 32 * TICK;
					default -> info.seconds();
				};
				if (Math.abs(info.seconds() - seconds) > 1.0e-3) {
					problems.add(name + " : " + info.seconds() + " s au lieu de " + seconds);
				}
			}
		}
		try (Stream<Path> files = Files.list(OGG_DIR)) {
			files.map(path -> path.getFileName().toString()).filter(name -> !expected.contains(name)).sorted()
				.forEach(name -> problems.add(name + " : fichier d'aucun événement"));
		}
		assertTrue(problems.isEmpty(), "sons des blocs :\n" + String.join("\n", problems));
	}

	/** Code du mod sans ses commentaires, par nom de classe. */
	private static Map<String, String> sources() throws IOException {
		Map<String, String> sources = new TreeMap<>();
		for (String root : List.of("src/main/java", "src/client/java")) {
			try (Stream<Path> files = Files.walk(ROOT.resolve(root))) {
				for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
					String code = Files.readString(file, StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
					sources.put(file.getFileName().toString().replace(".java", ""), code);
				}
			}
		}
		return sources;
	}

	@Test
	void noMinecraftSoundLeftOutsideTheExceptions() throws IOException {
		Pattern vanilla = Pattern.compile("\\b(SoundEvents|SoundType)\\s*\\.\\s*([A-Z][A-Z_0-9]+)\\b");
		Map<String, Set<String>> found = new TreeMap<>();
		for (Map.Entry<String, String> source : sources().entrySet()) {
			Matcher matcher = vanilla.matcher(source.getValue());
			while (matcher.find() && !source.getKey().equals("BlockMass")) {
				found.computeIfAbsent(source.getKey(), key -> new TreeSet<>()).add(matcher.group(1) + "." + matcher.group(2));
			}
		}
		assertEquals(new TreeMap<>(VANILLA_ALLOWED), found, "sons de Minecraft dans le code du mod");
		// Boutons des écrans du mod : playDownSound redéfini (UiSounds), pas le clic de Minecraft. Seule la page du mod dans les options de
		// Minecraft garde ses boutons et leur clic.
		Pattern widget = Pattern.compile("\\bclass \\w+ extends (AbstractWidget|AbstractButton|AbstractSliderButton|Button)\\b");
		assertEquals(Set.of(), sources().entrySet().stream().filter(source -> source.getValue().contains("playButtonClickSound")
			|| widget.matcher(source.getValue()).find() && !source.getValue().contains("void playDownSound("))
			.map(Map.Entry::getKey).collect(Collectors.toSet()), "boutons au clic de Minecraft");
	}

	@Test
	void everySoundIsPlayedExceptTheFarGatling() throws IOException {
		Map<String, String> sources = sources();
		sources.remove("SESound");
		String code = String.join("\n", sources.values());
		Set<String> unused = new TreeSet<>();
		for (SESound sound : SESound.values()) {
			if (!Pattern.compile("\\bSESound\\." + sound.name() + "\\b").matcher(code).find()) {
				unused.add(sound.name());
			}
		}
		assertEquals(Set.of("GATLING_FAR"), unused, "sons sans appel (la gatling lointaine est prête mais inactive)");
	}
}
