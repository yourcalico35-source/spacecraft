package com.spacecraft.ship.thrust.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.spacecraft.content.block.ship.ThrusterType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Ressources des sons des propulseurs (THRUSTER_SOUNDS_DESIGN §4.1, §7.1), lues dans les fichiers comme {@code ScriptErrorKeysTest} :
 * <ul>
 *   <li>la table {@link ThrusterSoundIds} : 12 événements, les sons absents là où le plan les écarte, les variantes étouffées
 *   calquées sur leur version normale, sans sous-titre ;</li>
 *   <li>le {@code sounds.json} généré : chaque événement, son sous-titre (aucun pour une variante étouffée), un seul fichier,
 *   préchargé, jamais en flux, volume et hauteur à 1 ;</li>
 *   <li>les langues générées : les 6 sous-titres en anglais et en français ;</li>
 *   <li>les fichiers {@code .ogg}, livrés : le dossier {@code sounds/thruster}, chacun présent, en Ogg Vorbis mono valide ({@link OggVorbisInfo}), chaque jumeau étouffé à la fréquence de sa version normale, chaque boucle du même
 *   nombre d'échantillons que sa {@code _vacuum} (les deux jouent en phase, §4.5), et des durées dans les bornes du plan.</li>
 * </ul>
 */
class ThrusterSoundAssetsTest {
	private static final Path ROOT = projectRoot();
	private static final Path GENERATED = ROOT.resolve("src/main/generated/assets/spacecraft");
	private static final Path OGG_DIR = ROOT.resolve("src/main/resources/assets/spacecraft/sounds/" + ThrusterSoundIds.FOLDER);
	/** Durées admises (s) : boucles de 1 à 8 s (§7.1), allumage de 1,5 s au plus, coupure de 4 s au plus (§4.1). */
	private static final double LOOP_MIN_SECONDS = 1.0;
	private static final double LOOP_MAX_SECONDS = 8.0;
	private static final double START_MAX_SECONDS = 1.5;
	private static final double STOP_MAX_SECONDS = 4.0;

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

	@Test
	void tableListsTwelveEventsWithMatchingTwins() {
		assertEquals(ThrusterSoundIds.EVENTS, ThrusterSoundIds.ALL.size(), "événements");
		Set<String> events = new HashSet<>();
		Set<String> files = new HashSet<>();
		Set<Integer> slots = new HashSet<>();
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			assertTrue(events.add(entry.event()), "événement en double " + entry.event());
			assertTrue(files.add(entry.file()), "fichier en double " + entry.file());
			assertTrue(slots.add(entry.slot()) && entry.slot() < ThrusterSoundIds.SLOTS, "rang " + entry.slot());
			assertEquals(entry, ThrusterSoundIds.of(entry.type(), entry.kind(), entry.vacuum()), "table");
			if (entry.vacuum()) {
				ThrusterSoundIds.Entry normal = ThrusterSoundIds.of(entry.type(), entry.kind(), false);
				assertNotNull(normal, "version normale de " + entry.event());
				assertEquals(normal.event() + ThrusterSoundIds.VACUUM_SUFFIX, entry.event());
				assertEquals(normal.file() + ThrusterSoundIds.VACUUM_SUFFIX, entry.file());
				assertNull(entry.subtitle(), "la variante étouffée " + entry.event() + " n'a pas de sous-titre");
			} else {
				assertNotNull(entry.subtitle(), "sous-titre de " + entry.event());
			}
		}
		for (boolean vacuum : new boolean[] {false, true}) {
			assertNull(ThrusterSoundIds.of(ThrusterType.ATMOSPHERIC, ThrusterSoundIds.Kind.START, vacuum), "pas d'allumage atmosphérique");
			assertNull(ThrusterSoundIds.of(ThrusterType.ION, ThrusterSoundIds.Kind.START, vacuum), "pas d'allumage ionique");
			assertNull(ThrusterSoundIds.of(ThrusterType.ATMOSPHERIC, ThrusterSoundIds.Kind.STOP, vacuum), "pas de coupure atmosphérique");
			assertNotNull(ThrusterSoundIds.of(ThrusterType.HYDROGEN, ThrusterSoundIds.Kind.START, vacuum));
			assertNotNull(ThrusterSoundIds.of(ThrusterType.HYDROGEN, ThrusterSoundIds.Kind.STOP, vacuum));
			assertNotNull(ThrusterSoundIds.of(ThrusterType.ION, ThrusterSoundIds.Kind.STOP, vacuum));
			for (ThrusterType type : ThrusterType.values()) {
				assertNotNull(ThrusterSoundIds.of(type, ThrusterSoundIds.Kind.LOOP, vacuum), "boucle " + type);
			}
		}
		ThrusterSoundIds.Entry example = ThrusterSoundIds.of(ThrusterType.HYDROGEN, ThrusterSoundIds.Kind.LOOP, true);
		assertNotNull(example);
		assertEquals("thruster.hydrogen.loop_vacuum", example.event());
		assertEquals("thruster/hydrogen_loop_vacuum", example.file());
		assertNull(example.subtitle(), "pas de sous-titre étouffé");
		ThrusterSoundIds.Entry stop = ThrusterSoundIds.of(ThrusterType.ION, ThrusterSoundIds.Kind.STOP, false);
		assertNotNull(stop);
		assertEquals("subtitles.spacecraft.thruster.ion.stop", stop.subtitle());
		assertEquals(List.of("subtitles.spacecraft.thruster.atmospheric", "subtitles.spacecraft.thruster.ion",
			"subtitles.spacecraft.thruster.ion.stop", "subtitles.spacecraft.thruster.hydrogen", "subtitles.spacecraft.thruster.hydrogen.start",
			"subtitles.spacecraft.thruster.hydrogen.stop"), ThrusterSoundIds.SUBTITLES, "6 sous-titres distincts");
	}

	@Test
	void generatedSoundsJsonListsEveryEventPreloadedWithoutStream() throws IOException {
		JsonObject root = JsonParser.parseString(Files.readString(GENERATED.resolve("sounds.json"), StandardCharsets.UTF_8)).getAsJsonObject();
		List<String> problems = new ArrayList<>();
		Set<String> expected = new HashSet<>();
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			expected.add(entry.event());
			JsonElement element = root.get(entry.event());
			if (element == null || !element.isJsonObject()) {
				problems.add(entry.event() + " : absent");
				continue;
			}
			JsonObject event = element.getAsJsonObject();
			String subtitle = event.has("subtitle") ? event.get("subtitle").getAsString() : null;
			if (entry.subtitle() == null ? subtitle != null : !entry.subtitle().equals(subtitle)) {
				problems.add(entry.event() + " : sous-titre " + subtitle + " au lieu de " + entry.subtitle());
			}
			JsonArray sounds = event.getAsJsonArray("sounds");
			if (sounds == null || sounds.size() != 1) {
				problems.add(entry.event() + " : il faut un seul fichier, pas " + sounds);
				continue;
			}
			// Sans réglage, un son s'écrit comme une simple chaîne : un objet est donc requis pour porter « preload ».
			if (!sounds.get(0).isJsonObject()) {
				problems.add(entry.event() + " : " + sounds.get(0) + " sans préchargement");
				continue;
			}
			JsonObject sound = sounds.get(0).getAsJsonObject();
			String name = "spacecraft:" + entry.file();
			if (!sound.has("name") || !name.equals(sound.get("name").getAsString())) {
				problems.add(entry.event() + " : fichier " + sound.get("name") + " au lieu de " + name);
			}
			if (!sound.has("preload") || !sound.get("preload").getAsBoolean()) {
				problems.add(entry.event() + " : preload absent ou faux");
			}
			if (sound.has("stream") && sound.get("stream").getAsBoolean()) {
				problems.add(entry.event() + " : en flux (stream), interdit");
			}
			for (String unit : List.of("volume", "pitch")) {
				if (sound.has(unit) && sound.get(unit).getAsDouble() != 1.0) {
					problems.add(entry.event() + " : " + unit + " " + sound.get(unit) + " au lieu de 1 (les jumeaux divergeraient)");
				}
			}
			if (sound.has("type") && !"file".equals(sound.get("type").getAsString())) {
				problems.add(entry.event() + " : type " + sound.get("type") + " au lieu d'un fichier");
			}
		}
		for (String key : root.keySet()) {
			if (key.startsWith(ThrusterSoundIds.FOLDER + ".") && !expected.contains(key)) {
				problems.add(key + " : événement de propulseur hors de ThrusterSoundIds");
			}
		}
		assertTrue(problems.isEmpty(), "sounds.json :\n" + String.join("\n", problems));
	}

	@Test
	void everySubtitleIsTranslated() throws IOException {
		for (String file : List.of("en_us.json", "fr_fr.json")) {
			JsonObject lang = JsonParser.parseString(Files.readString(GENERATED.resolve("lang").resolve(file), StandardCharsets.UTF_8))
				.getAsJsonObject();
			List<String> missing = new ArrayList<>();
			for (String key : ThrusterSoundIds.SUBTITLES) {
				if (!lang.has(key) || lang.get(key).getAsString().isBlank()) {
					missing.add(key);
				}
			}
			assertTrue(missing.isEmpty(), file + " : sous-titres manquants " + missing);
		}
	}

	@Test
	void deliveredOggFilesAreMonoVorbisAndTwinsMatch() throws IOException {
		assertTrue(Files.isDirectory(OGG_DIR), "sons des propulseurs absents (" + OGG_DIR + ")");
		List<String> problems = new ArrayList<>();
		Map<String, OggVorbisInfo> infos = new HashMap<>();
		Set<String> expected = new HashSet<>();
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			String name = fileName(entry);
			expected.add(name);
			Path file = OGG_DIR.resolve(name);
			if (!Files.isRegularFile(file)) {
				problems.add(name + " : absent");
				continue;
			}
			OggVorbisInfo info;
			try {
				info = OggVorbisInfo.read(file);
			} catch (IllegalArgumentException e) {
				problems.add(name + " : " + e.getMessage());
				continue;
			}
			infos.put(entry.file(), info);
			if (info.channels() != 1) {
				problems.add(name + " : " + info.channels() + " canaux au lieu de 1 (OpenAL ne place pas une source stéréo)");
			}
			double seconds = info.seconds();
			switch (entry.kind()) {
				case LOOP -> {
					if (seconds < LOOP_MIN_SECONDS || seconds > LOOP_MAX_SECONDS) {
						problems.add(name + String.format(" : boucle de %.3f s hors de [%.0f ; %.0f] s", seconds, LOOP_MIN_SECONDS, LOOP_MAX_SECONDS));
					}
				}
				case START -> {
					if (seconds > START_MAX_SECONDS) {
						problems.add(name + String.format(" : allumage de %.3f s, plus de %.1f s", seconds, START_MAX_SECONDS));
					}
				}
				case STOP -> {
					if (seconds > STOP_MAX_SECONDS) {
						problems.add(name + String.format(" : coupure de %.3f s, plus de %.1f s", seconds, STOP_MAX_SECONDS));
					}
				}
			}
		}
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			ThrusterSoundIds.Entry twin = ThrusterSoundIds.of(entry.type(), entry.kind(), true);
			OggVorbisInfo normal = infos.get(entry.file());
			OggVorbisInfo muffled = twin == null ? null : infos.get(twin.file());
			if (entry.vacuum() || twin == null || normal == null || muffled == null) {
				continue;
			}
			if (normal.sampleRate() != muffled.sampleRate()) {
				problems.add(fileName(twin) + " : " + muffled.sampleRate() + " Hz au lieu de " + normal.sampleRate() + " Hz (" + fileName(entry) + ")");
			}
			if (entry.kind() == ThrusterSoundIds.Kind.LOOP && normal.samples() != muffled.samples()) {
				problems.add(fileName(twin) + " : " + muffled.samples() + " échantillons au lieu de " + normal.samples() + " (" + fileName(entry)
					+ ") : les deux boucles se décaleraient");
			}
		}
		try (Stream<Path> files = Files.list(OGG_DIR)) {
			files.map(path -> path.getFileName().toString())
				.filter(name -> name.endsWith(".ogg") && !expected.contains(name))
				.sorted()
				.forEach(name -> problems.add(name + " : fichier hors de ThrusterSoundIds (nom mal orthographié ?)"));
		}
		assertTrue(problems.isEmpty(), "sons des propulseurs :\n" + String.join("\n", problems));
	}

	/** Le lecteur d'en-têtes lui-même, sur des flux fabriqués : il sert de garde aux fichiers livrés, il ne doit pas se tromper. */
	@Test
	void vorbisHeaderReaderAcceptsValidStreamsAndRejectsBrokenOnes() {
		assertEquals(0x89A1897F, OggVorbisInfo.crcOf("123456789".getBytes(StandardCharsets.US_ASCII)), "valeur de contrôle du CRC-32 de l'Ogg");

		OggVorbisInfo mono = OggVorbisInfo.parse(stream(identification(1, 44_100), 88_200L, true));
		assertEquals(new OggVorbisInfo(1, 44_100L, 88_200L), mono);
		assertEquals(2.0, mono.seconds(), 1.0e-12);
		assertEquals(2, OggVorbisInfo.parse(stream(identification(2, 48_000), 4_800L, true)).channels(), "stéréo lue, refusée par le test");

		IllegalArgumentException noEnd = assertThrows(IllegalArgumentException.class,
			() -> OggVorbisInfo.parse(stream(identification(1, 44_100), 88_200L, false)));
		assertTrue(noEnd.getMessage().contains("EOS"), noEnd.getMessage());

		byte[] damaged = stream(identification(1, 44_100), 88_200L, true);
		damaged[damaged.length - 1] ^= 0x10;
		IllegalArgumentException crc = assertThrows(IllegalArgumentException.class, () -> OggVorbisInfo.parse(damaged));
		assertTrue(crc.getMessage().contains("somme de contrôle"), crc.getMessage());

		byte[] whole = stream(identification(1, 44_100), 88_200L, true);
		byte[] truncated = Arrays.copyOf(whole, whole.length - 10);
		IllegalArgumentException cut = assertThrows(IllegalArgumentException.class, () -> OggVorbisInfo.parse(truncated));
		assertTrue(cut.getMessage().contains("tronquée"), cut.getMessage());

		byte[] opusHead = new byte[19];
		System.arraycopy("OpusHead".getBytes(StandardCharsets.US_ASCII), 0, opusHead, 0, 8);
		opusHead[8] = 1;
		opusHead[9] = 1;
		IllegalArgumentException opus = assertThrows(IllegalArgumentException.class, () -> OggVorbisInfo.parse(stream(opusHead, 960L, true)));
		assertTrue(opus.getMessage().contains("Opus"), opus.getMessage());
	}

	private static String fileName(ThrusterSoundIds.Entry entry) {
		return entry.file().substring(entry.file().lastIndexOf('/') + 1) + ".ogg";
	}

	// --- Flux Ogg Vorbis fabriqués --------------------------------------------------------------------------------------------

	/** Paquet d'identification Vorbis I (30 octets) : version 0, canaux, fréquence, débits nuls, blocs de 256 et 2048, bit de trame. */
	private static byte[] identification(int channels, int rate) {
		byte[] packet = new byte[30];
		packet[0] = 1;
		System.arraycopy("vorbis".getBytes(StandardCharsets.US_ASCII), 0, packet, 1, 6);
		packet[11] = (byte) channels;
		putInt(packet, 12, rate);
		packet[28] = (byte) (11 << 4 | 8);
		packet[29] = 1;
		return packet;
	}

	/**
	 * Trois pages : identification seule (BOS) ; commentaires et configuration (300 octets, donc un segment de 255) ; un paquet
	 * audio qui s'achève à la granule {@code samples}, avec ou sans fin de flux (EOS).
	 */
	private static byte[] stream(byte[] identification, long samples, boolean end) {
		byte[] comments = new byte[16];
		comments[0] = 3;
		System.arraycopy("vorbis".getBytes(StandardCharsets.US_ASCII), 0, comments, 1, 6);
		comments[15] = 1;
		byte[] setup = new byte[300];
		setup[0] = 5;
		System.arraycopy("vorbis".getBytes(StandardCharsets.US_ASCII), 0, setup, 1, 6);
		byte[] audio = new byte[64];
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.writeBytes(page(0x02, 0L, 0, identification));
		out.writeBytes(page(0x00, 0L, 1, comments, setup));
		out.writeBytes(page(end ? 0x04 : 0x00, samples, 2, audio));
		return out.toByteArray();
	}

	/** Une page Ogg dont chaque paquet s'achève sur elle, avec sa somme de contrôle. */
	private static byte[] page(int flags, long granule, int sequence, byte[]... packets) {
		ByteArrayOutputStream lacing = new ByteArrayOutputStream();
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		for (byte[] packet : packets) {
			int left = packet.length;
			while (left >= 255) {
				lacing.write(255);
				left -= 255;
			}
			lacing.write(left);
			body.writeBytes(packet);
		}
		byte[] table = lacing.toByteArray();
		byte[] data = body.toByteArray();
		byte[] page = new byte[27 + table.length + data.length];
		System.arraycopy("OggS".getBytes(StandardCharsets.US_ASCII), 0, page, 0, 4);
		page[5] = (byte) flags;
		putInt(page, 6, (int) granule);
		putInt(page, 10, (int) (granule >>> 32));
		putInt(page, 14, 0x5EC0FFEE);
		putInt(page, 18, sequence);
		page[26] = (byte) table.length;
		System.arraycopy(table, 0, page, 27, table.length);
		System.arraycopy(data, 0, page, 27 + table.length, data.length);
		putInt(page, 22, OggVorbisInfo.crc(page, 0, page.length));
		return page;
	}

	private static void putInt(byte[] data, int at, int value) {
		data[at] = (byte) value;
		data[at + 1] = (byte) (value >>> 8);
		data[at + 2] = (byte) (value >>> 16);
		data[at + 3] = (byte) (value >>> 24);
	}
}
