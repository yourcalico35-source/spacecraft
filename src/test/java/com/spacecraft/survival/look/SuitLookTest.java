package com.spacecraft.survival.look;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.spacecraft.client.suit.look.SuitOutfits;
import com.spacecraft.client.suit.look.SuitRender;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tenue d'un joueur : codecs, bornes de tout ce qui vient du disque ou du réseau, reprise des données de l'addon SpaceCraft Suit. */
class SuitLookTest {
	/** Une tenue où chaque champ est différent de sa valeur par défaut. */
	private static SuitLook full() {
		SuitLook look = SuitLook.DEFAULT.withEnabled(true).withLights(0x123456)
			.withVisor(new VisorLook(VisorLook.Type.TINTED, 0xABCDEF, 40))
			.withMarking(new Marking("ÉTÉ 07-X", false, true, 0x00FF7F))
			.withAccessories(0b10_0000_0100_0011);
		for (SuitSlot slot : SuitSlot.ALL) {
			int i = slot.ordinal();
			look = look.withPiece(slot, new PieceLook(slot == SuitSlot.ACCESSORY ? 0 : slot.choices() - 1, 0x010203 * (i + 1), 0x030201 * (i + 1),
				Finish.ALL[i % Finish.ALL.length]));
		}
		return look;
	}

	private static SuitLook overNetwork(SuitLook look) {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		SuitLook.STREAM_CODEC.encode(buf, look);
		assertTrue(buf.readableBytes() <= SuitLook.MAX_ENCODED_SIZE, "taille " + buf.readableBytes() + " au lieu de " + SuitLook.MAX_ENCODED_SIZE + " au plus");
		SuitLook read = SuitLook.STREAM_CODEC.decode(buf);
		assertEquals(0, buf.readableBytes(), "octets non lus");
		return read;
	}

	private static SuitLook parse(String json) {
		return SuitLook.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
	}

	@Test
	void savedAndSentLooksComeBackIdentical() {
		for (SuitLook look : List.of(SuitLook.DEFAULT, full())) {
			JsonElement saved = SuitLook.CODEC.encodeStart(JsonOps.INSTANCE, look).getOrThrow();
			assertEquals(look, SuitLook.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow());
			assertEquals(look, overNetwork(look));
		}
	}

	/** Le texte le plus long, de caractères hors du plan de base, tient encore dans la taille annoncée. */
	@Test
	void longestMarkingFitsInThePacket() {
		String letter = new String(Character.toChars(0x1D400));
		SuitLook look = full().withMarking(new Marking(letter.repeat(30), true, true, 0));
		assertEquals(Marking.MAX_LENGTH, look.marking().text().codePointCount(0, look.marking().text().length()));
		assertEquals(look, overNetwork(look));
	}

	@Test
	void outOfRangeValuesAreCorrected() {
		SuitLook look = full();
		assertEquals(0, look.withPiece(SuitSlot.HELMET, new PieceLook(99, 0, 0, Finish.MATTE)).piece(SuitSlot.HELMET).choice(), "modèle inconnu");
		assertEquals(0, look.withPiece(SuitSlot.TORSO, new PieceLook(-1, 0, 0, Finish.MATTE)).piece(SuitSlot.TORSO).choice(), "modèle négatif");
		assertEquals(SuitSlot.BACKPACK.models(), look.piece(SuitSlot.BACKPACK).choice(), "la cape, dernier choix du dos, existe");
		assertEquals(0xFFFFFF, new PieceLook(0, -1, 0, Finish.MATTE).main(), "couleur sans opacité");
		assertEquals(0xFFFFFF, look.withLights(-1).lights());
		assertEquals(Finish.MATTE, Finish.of(200));
		assertEquals(Finish.MATTE, Finish.of(-1));
		assertEquals(VisorLook.MIN_OPACITY, look.visor().withOpacity(0).opacity());
		assertEquals(VisorLook.MAX_OPACITY, look.visor().withOpacity(100).opacity());
		assertEquals(VisorLook.Type.CLEAR, VisorLook.of(12, 0, 50).type());
	}

	@Test
	void fifthAccessoryIsNotWorn() {
		SuitLook look = SuitLook.DEFAULT.withAccessories(0b11111);
		assertEquals(0b01111, look.accessories());
		assertFalse(look.hasRoomForAccessory());
		assertEquals(SuitLook.MAX_ACCESSORIES, Integer.bitCount(SuitLook.DEFAULT.withAccessories(-2).accessories()), "bits hors des modèles compris");
		assertTrue(look.withAccessories(0b0111).hasRoomForAccessory());
		assertEquals(0b01111, overNetwork(look).accessories());
	}

	@Test
	void markingKeepsOnlyVisibleCharacters() {
		assertEquals("ab 12", new Marking("a\nb 1\t2\u200B", true, true, 0).text(), "sauts, tabulations et caractères invisibles");
		assertEquals("ab", new Marking("\u3164a\u115F\u1160b\uFFA0", true, true, 0).text(), "lettres hangûl dessinées vides");
		assertEquals("\uAC00", new Marking("\uAC00", true, true, 0).text(), "les autres lettres hangûl restent");
		assertEquals("cRouge", new Marking("§cRouge", true, true, 0).text(), "code de couleur");
		assertEquals(Marking.MAX_LENGTH, new Marking("ABCDEFGHIJKLMNOP", true, true, 0).text().length());
		assertEquals(0xFFFFFF, new Marking("", true, true, -1).color());
	}

	/** Données de l'addon : la 0.1 (un seul accessoire, ni finition, ni voyants, ni marquage) et le casque repliable. */
	@Test
	void looksOfTheAddonAreRead() {
		List<String> pieces = new ArrayList<>();
		for (SuitSlot slot : SuitSlot.ALL) {
			pieces.add("{\"choice\":" + (slot == SuitSlot.HELMET ? 14 : slot == SuitSlot.ACCESSORY ? 3 : 2) + ",\"main\":1193046,\"detail\":65280}");
		}
		SuitLook look = parse("{\"enabled\":true,\"pieces\":[" + String.join(",", pieces) + "],\"visor\":{\"type\":1,\"color\":255,\"opacity\":55}}");
		assertTrue(look.enabled());
		assertEquals(14, look.piece(SuitSlot.HELMET).choice(), "le casque repliable garde son numéro");
		assertEquals(0x123456, look.piece(SuitSlot.HELMET).main(), "sa peinture reste");
		assertEquals(2, look.piece(SuitSlot.LEFT_BOOT).choice());
		assertEquals(1 << 2, look.accessories(), "troisième accessoire, choix 3 de la 0.1");
		assertEquals(SuitLook.DEFAULT_LIGHTS, look.lights());
		assertEquals(Marking.NONE, look.marking());
		SuitLook tooMany = parse("{\"enabled\":true,\"pieces\":[],\"visor\":{\"type\":0,\"color\":0,\"opacity\":55},\"accessories\":16383}");
		assertEquals(0b1111, tooMany.accessories(), "l'addon les laissait tous porter");
	}

	@Test
	void statusFitsInOneByte() {
		for (boolean closed : new boolean[] {false, true}) {
			for (boolean thrusting : new boolean[] {false, true}) {
				for (SuitStatus.Oxygen oxygen : SuitStatus.Oxygen.values()) {
					byte status = SuitStatus.pack(closed, oxygen, thrusting);
					assertEquals(closed, SuitStatus.helmetClosed(status));
					assertEquals(thrusting, SuitStatus.thrusting(status));
					assertEquals(oxygen, SuitStatus.oxygen(status));
					assertEquals(closed && oxygen == SuitStatus.Oxygen.CRITICAL, SuitStatus.fogged(status));
					assertTrue(!SuitStatus.flying(status));
					byte flying = SuitStatus.withFlight(status, true);
					assertTrue(SuitStatus.flying(flying) && flying > 0, "le vol tient dans un bit de plus");
					assertEquals(oxygen, SuitStatus.oxygen(flying), "et ne touche à rien d'autre");
					assertEquals(status, SuitStatus.withFlight(flying, false));
				}
			}
		}
		assertTrue(SuitStatus.flying(SuitStatus.ONLY_FLYING) && !SuitStatus.helmetClosed(SuitStatus.ONLY_FLYING));
		assertEquals(SuitStatus.Oxygen.GOOD, SuitStatus.oxygen(SuitStatus.pack(true, 1.0, false, false, false)));
		assertEquals(SuitStatus.Oxygen.LOW, SuitStatus.oxygen(SuitStatus.pack(true, 0.2, false, false, false)));
		assertEquals(SuitStatus.Oxygen.CRITICAL, SuitStatus.oxygen(SuitStatus.pack(true, 0.05, false, false, false)));
		assertEquals(SuitStatus.Oxygen.LOW, SuitStatus.oxygen(SuitStatus.pack(false, 0.0, false, true, false)), "réserve vide mais air respirable");
		assertEquals(SuitStatus.Oxygen.CRITICAL, SuitStatus.oxygen(SuitStatus.pack(true, 1.0, true, false, false)), "asphyxie");
		assertEquals(SuitStatus.Oxygen.CRITICAL, SuitStatus.oxygen((byte) -1), "octet inconnu : jamais d'erreur");
	}

	/** Une vue grossie (longue-vue, caméra du mod) rend leurs détails aux tenues lointaines ; un champ élargi n'en retire pas. */
	@Test
	void detailFollowsTheZoomOfTheView() {
		assertEquals(SuitRender.Detail.FULL, SuitRender.Detail.at(23.0 * 23.0, 1.0));
		assertEquals(SuitRender.Detail.PLAIN, SuitRender.Detail.at(25.0 * 25.0, 1.0));
		assertEquals(SuitRender.Detail.FAR, SuitRender.Detail.at(49.0 * 49.0, 1.0));
		assertEquals(1.0, SuitRender.Detail.zoom(70.0, 70.0), 1.0e-9);
		assertEquals(1.0, SuitRender.Detail.zoom(70.0, 80.0), 1.0e-9);
		double spyglass = SuitRender.Detail.zoom(70.0, 7.0);
		assertEquals(11.45, spyglass, 0.01);
		assertEquals(SuitRender.Detail.FULL, SuitRender.Detail.at(200.0 * 200.0, spyglass));
		assertEquals(SuitRender.Detail.PLAIN, SuitRender.Detail.at(300.0 * 300.0, spyglass));
		assertEquals(SuitRender.Detail.FAR, SuitRender.Detail.at(600.0 * 600.0, spyglass));
	}

	private static final String OUTFITS_FILE = "spacecraft-outfits.json";

	private static Map<Integer, SuitOutfits.Outfit> read(Path folder) {
		SuitOutfits outfits = new SuitOutfits(folder);
		Map<Integer, SuitOutfits.Outfit> read = new TreeMap<>();
		for (int slot = -1; slot <= SuitOutfits.SLOTS; slot++) {
			SuitOutfits.Outfit outfit = outfits.get(slot);
			if (outfit != null) {
				read.put(slot, outfit);
			}
		}
		return read;
	}

	private static String json(SuitLook look) {
		return SuitLook.CODEC.encodeStart(JsonOps.INSTANCE, look).getOrThrow().toString();
	}

	@Test
	void keptOutfitsAreWrittenAndReadBack(@TempDir Path folder) {
		SuitOutfits outfits = new SuitOutfits(folder);
		outfits.put(0, new SuitOutfits.Outfit("Première", full()));
		outfits.put(11, new SuitOutfits.Outfit("Un nom beaucoup trop long", SuitLook.DEFAULT));
		assertFalse(Files.exists(folder.resolve(OUTFITS_FILE)), "rien sur le disque avant l'enregistrement");
		outfits.save();
		assertEquals(Map.of(0, new SuitOutfits.Outfit("Première", full()), 11, new SuitOutfits.Outfit("Un nom beaucoup ", SuitLook.DEFAULT)), read(folder));
	}

	/** Le fichier de l'addon sert tant que le nôtre n'existe pas, et n'est jamais touché. */
	@Test
	void keptOutfitsOfTheAddonAreRead(@TempDir Path folder) throws IOException {
		String json = "{\"3\":{\"name\":\"Ancienne\",\"look\":" + json(full()) + "},\"40\":{\"name\":\"Hors des cases\",\"look\":" + json(full()) + "}}";
		Path legacy = folder.resolve("spacecraft_suit_outfits.json");
		Files.writeString(legacy, json, StandardCharsets.UTF_8);
		assertEquals(Map.of(3, new SuitOutfits.Outfit("Ancienne", full())), read(folder));
		SuitOutfits outfits = new SuitOutfits(folder);
		outfits.remove(3);
		outfits.save();
		assertTrue(read(folder).isEmpty(), "notre fichier passe devant");
		assertEquals(json, Files.readString(legacy, StandardCharsets.UTF_8));
	}

	@Test
	void unreadableOutfitsArePutAside(@TempDir Path folder) throws IOException {
		String broken = "{ceci n'est pas une tenue";
		Files.writeString(folder.resolve(OUTFITS_FILE), broken, StandardCharsets.UTF_8);
		assertTrue(read(folder).isEmpty());
		assertEquals(broken, Files.readString(folder.resolve(OUTFITS_FILE + ".illisible"), StandardCharsets.UTF_8));
	}

	/** Une case abîmée est perdue seule, et l'original reste à côté après le premier enregistrement. */
	@Test
	void oneUnreadableOutfitDoesNotEmptyTheOthers(@TempDir Path folder) throws IOException {
		String good = "{\"name\":\"Bonne\",\"look\":" + json(full()) + "}";
		String original = "{\"0\":" + good + ",\"1\":{\"name\":\"Sans tenue\"},\"deux\":" + good + ",\"5\":" + good + ",\"6\":null}";
		Files.writeString(folder.resolve(OUTFITS_FILE), original, StandardCharsets.UTF_8);
		SuitOutfits outfits = new SuitOutfits(folder);
		SuitOutfits.Outfit expected = new SuitOutfits.Outfit("Bonne", full());
		assertEquals(expected, outfits.get(0));
		assertNull(outfits.get(1));
		assertEquals(expected, outfits.get(5));
		outfits.put(2, expected);
		outfits.save();
		assertEquals(Map.of(0, expected, 2, expected, 5, expected), read(folder));
		assertEquals(original, Files.readString(folder.resolve(OUTFITS_FILE + ".illisible"), StandardCharsets.UTF_8));
	}

	/** Écriture impossible (le dossier de configuration est ici un fichier) : la tenue reste à écrire, et l'essai suivant attend. */
	@Test
	void failedWriteIsRetriedLater(@TempDir Path parent) throws IOException {
		Path folder = parent.resolve("config");
		SuitOutfits outfits = new SuitOutfits(folder);
		SuitOutfits.Outfit kept = new SuitOutfits.Outfit("Gardée", full());
		outfits.put(4, kept);
		Files.writeString(folder, "", StandardCharsets.UTF_8);
		outfits.save();
		Files.delete(folder);
		for (int i = 1; i < SuitOutfits.RETRY_TICKS; i++) {
			outfits.tick();
		}
		assertFalse(Files.exists(folder), "pas de nouvel essai à chaque tick");
		outfits.tick();
		assertEquals(Map.of(4, kept), read(folder));
		Files.delete(folder.resolve(OUTFITS_FILE));
		for (int i = 0; i < 2 * SuitOutfits.RETRY_TICKS; i++) {
			outfits.tick();
		}
		assertFalse(Files.exists(folder.resolve(OUTFITS_FILE)), "une fois écrite, plus rien à écrire");
	}
}
