package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.DataResult;
import com.spacecraft.blueprint.BlueprintSettings.Limits;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.paint.LegacyPainter;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Échange des plans entre client et serveur (bibliothèque côté client, 2026-12-05) : aller-retour {@link BlueprintFiles#encodeTransfer}
 * → {@link BlueprintFiles#decodeTransfer}, refus (trop gros, bombe de compression, trop de sections, entités de blocs, format
 * inconnu, plan vide, NBT illisible, géométrie forgée), bloc inconnu changé en air, géométrie des plans légitimes gardée,
 * identifiants dérivés ({@link BlueprintIds}), limites figées d'un envoi plus serrées que l'enveloppe, et mesure des pires plans
 * valides (aux valeurs par défaut et à l'enveloppe {@link Limits#CEILING}), qui fixent {@link BlueprintFiles#TRANSFER_MAX_BYTES},
 * {@link BlueprintFiles#TRANSFER_READ_QUOTA}, {@link BlueprintFiles#READ_QUOTA}, {@link BlueprintContentsPayload#MAX_SIZE},
 * {@link BlueprintPreviewShowPayload#MAX_SIZE} et {@link BlueprintSettings#previewBytes}.
 */
class BlueprintTransferTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlueprintData sample() {
		return BlueprintDataTest.capture(BlueprintDataTest.sampleShip());
	}

	private static CompoundTag tagOf(BlueprintData data) throws IOException {
		return BlueprintFiles.encode(data);
	}

	private static byte[] compress(CompoundTag tag) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		NbtIo.writeCompressed(tag, out);
		return out.toByteArray();
	}

	private static void assertSamePlan(BlueprintData expected, BlueprintData actual) {
		assertEquals(expected.id(), actual.id());
		assertEquals(expected.blockCount(), actual.blockCount());
		assertEquals(expected.anchor(), actual.anchor());
		assertEquals(expected.anchorFacing(), actual.anchorFacing());
		expected.forEachBlock((x, y, z, state) -> assertEquals(state, actual.getBlockState(x, y, z), "bloc " + x + "," + y + "," + z));
	}

	private static BlueprintFiles.Problem problemOf(byte[] bytes) {
		return assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decodeTransfer(bytes)).problem();
	}

	/** Raison du refus d'un plan reçu par le serveur avec des limites figées {@code limits}. */
	private static BlueprintFiles.Problem problemOf(byte[] bytes, Limits limits) {
		return assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decodeTransfer(bytes, limits)).problem();
	}

	/** Raison du refus d'un NBT relu comme un fichier du dossier (ou la copie d'un projecteur), dans l'enveloppe. */
	private static BlueprintFiles.Problem diskProblemOf(CompoundTag tag) {
		return assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decode(tag, Limits.CEILING)).problem();
	}

	/** Limites par défaut des réglages (4 096 blocs, 256 sections), figées comme le serveur le fait à la réception d'un envoi. */
	private static final Limits DEFAULTS = new Limits(4_096, 256);

	/** Plan capturé de deux blocs de fer, en (0, 0, 0) et {@code far}, sans projecteur (ancre sous la boîte). */
	private static BlueprintData twoBlocks(BlockPos far) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.IRON_BLOCK.defaultBlockState());
		storage.setBlockState(far, Blocks.IRON_BLOCK.defaultBlockState());
		return BlueprintData.capture(UUID.randomUUID(), "Deux blocs", null, "", 0L, storage, state -> false);
	}

	/** NBT du plan dont les blocs sont remplacés par {@code storage} (coordonnées telles quelles) et l'ancre par {@code anchor}. */
	private static CompoundTag forged(ShipBlockStorage storage, BlockPos anchor) throws IOException {
		CompoundTag tag = tagOf(twoBlocks(new BlockPos(1, 0, 0)));
		tag.put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow());
		tag.putIntArray("anchor", new int[] {anchor.getX(), anchor.getY(), anchor.getZ()});
		return tag;
	}

	private static ShipBlockStorage iron(BlockPos... positions) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : positions) {
			storage.setBlockState(pos, Blocks.IRON_BLOCK.defaultBlockState());
		}
		return storage;
	}

	@Test
	void roundTripKeepsThePlan() throws IOException {
		BlueprintData plan = sample();
		byte[] bytes = BlueprintFiles.encodeTransfer(plan);
		BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(bytes);
		assertFalse(read.repaired(), "rien de réparé");
		assertSamePlan(plan, read.data());
		assertEquals(plan.info(), read.data().info(), "métadonnées");
		assertEquals(plan.version(), read.data().version(), "format gardé");
		// Réencodé depuis le plan relu : mêmes octets (identifiant dérivé stable pour un même fichier).
		assertEquals(bytes.length, BlueprintFiles.encodeTransfer(read.data()).length, "réencodage stable");
		// Un plan valide n'a ni entités de blocs ni construction dans son NBT (pré-contrôle sans faux refus).
		CompoundTag blocks = tagOf(plan).getCompoundOrEmpty("blocks");
		assertFalse(blocks.contains("block_entities") || blocks.contains("construction"), "clés absentes d'un plan : " + blocks.keySet());
	}

	@Test
	void withIdSharesTheBlocks() {
		BlueprintData plan = sample();
		UUID other = UUID.randomUUID();
		BlueprintData renamed = plan.withId(other);
		assertEquals(other, renamed.id());
		assertEquals(plan.name(), renamed.name());
		assertEquals(plan.blockCount(), renamed.blockCount());
		assertEquals(plan.anchor(), renamed.anchor());
		assertEquals(plan.version(), renamed.version());
		assertTrue(plan.withId(plan.id()) == plan, "même identifiant : même instance");
	}

	@Test
	void refusesOversizedBytes() {
		assertEquals(BlueprintFiles.Problem.TOO_BIG, problemOf(new byte[BlueprintFiles.TRANSFER_MAX_BYTES + 1]));
	}

	@Test
	void refusesGarbageAndCompressionBomb() throws IOException {
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(new byte[] {1, 2, 3, 4}));
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(new byte[0]));
		CompoundTag bomb = new CompoundTag();
		bomb.put("pad", new ByteArrayTag(new byte[(int) BlueprintFiles.TRANSFER_READ_QUOTA + 1024]));
		byte[] compressed = compress(bomb);
		assertTrue(compressed.length < 64 * 1024, "bombe compressée : " + compressed.length + " octets");
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compressed), "NBT décompressé au-delà du quota");
	}

	/**
	 * Quota du NBT d'un envoi selon les limites figées : 16 Mio aux réglages par défaut, 48 Mio à l'enveloppe, au prorata du plus grand
	 * rapport entre les deux. Un plan valide qui porte 20 Mio de remplissage est arrêté à la lecture aux réglages par défaut (quatre
	 * décodages en parallèle ne comptent pas chacun 48 Mio), et lu jusqu'au bout du codec à l'enveloppe.
	 */
	@Test
	void transferQuotaFollowsTheFrozenLimits() throws IOException {
		assertEquals(16L << 20, BlueprintFiles.MIN_TRANSFER_READ_QUOTA);
		assertEquals(BlueprintFiles.MIN_TRANSFER_READ_QUOTA, BlueprintFiles.transferReadQuota(DEFAULTS), "réglages par défaut");
		assertEquals(BlueprintFiles.TRANSFER_READ_QUOTA, BlueprintFiles.transferReadQuota(Limits.CEILING), "enveloppe");
		assertEquals(32L << 20, BlueprintFiles.transferReadQuota(new Limits(8_192, 256)), "blocs doublés");
		assertEquals(32L << 20, BlueprintFiles.transferReadQuota(new Limits(1, 512)), "sections doublées");
		assertEquals(BlueprintFiles.MIN_TRANSFER_READ_QUOTA, BlueprintFiles.transferReadQuota(new Limits(1, 1)), "jamais sous 16 Mio");
		CompoundTag padded = tagOf(sample());
		padded.put("pad", new ByteArrayTag(new byte[20 << 20]));
		byte[] bytes = compress(padded);
		assertTrue(bytes.length <= BlueprintFiles.TRANSFER_MAX_BYTES, "remplissage compressé : " + bytes.length + " octets");
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(bytes, DEFAULTS), "20 Mio de NBT aux réglages par défaut");
		assertEquals(sample().blockCount(), BlueprintFiles.decodeTransfer(bytes, Limits.CEILING).data().blockCount(), "20 Mio à l'enveloppe");
		assertEquals(sample().blockCount(), BlueprintFiles.decodeTransfer(bytes).data().blockCount(), "client : enveloppe");
	}

	/** Une section de plus que les limites figées de l'envoi, puis que l'enveloppe : refusé avant le codec. */
	@Test
	void refusesTooManySections() throws IOException {
		assertEquals(BlueprintFiles.Problem.TOO_SPREAD, problemOf(padded(DEFAULTS.maxSections() + 1), DEFAULTS), "limites de l'envoi");
		assertEquals(BlueprintFiles.Problem.TOO_SPREAD, problemOf(padded(BlueprintSettings.MAX_SECTIONS_CEILING + 1)), "enveloppe");
	}

	/** Trop de sections peintes, minuscules sur le réseau mais de 16 Kio chacune en mémoire : refusé avant le codec. */
	@Test
	void refusesTooManyPaintedSections() throws IOException {
		assertEquals(BlueprintFiles.Problem.TOO_SPREAD, problemOf(painted(DEFAULTS.maxSections() + 1), DEFAULTS), "limites de l'envoi");
		assertEquals(BlueprintFiles.Problem.TOO_SPREAD, problemOf(painted(40_000), DEFAULTS), "plan piégé");
	}

	/** Le même plan piégé, posé à la main dans le dossier du joueur ou écrit dans un projecteur : refusé aussi, à l'enveloppe. */
	@Test
	void refusesTooManyPaintedSectionsFromDisk() throws IOException {
		assertNull(BlueprintShape.find(paintedTag(DEFAULTS.maxSections()), DEFAULTS), "juste à la limite : accepté");
		assertEquals(BlueprintFiles.Problem.TOO_SPREAD, diskProblemOf(paintedTag(BlueprintSettings.MAX_SECTIONS_CEILING + 1)), "fichier");
		assertRefusedByCodec(paintedTag(BlueprintData.HARD_MAX_SECTIONS + 1), "projecteur");
	}

	/**
	 * Tableau d'octets à la place d'une liste ou d'un petit tableau : quelques Kio dans un envoi, un élément par octet pour les codecs,
	 * donc des centaines de Mio en mémoire et un message d'erreur sans fin. Refusé avant tout décodage, par les trois chemins : envoi,
	 * fichier, copie d'un projecteur.
	 */
	@Test
	void refusesByteArraysInPlaceOfLists() throws IOException {
		for (Trap trap : TRAPS) {
			CompoundTag tag = tagOf(sample());
			trap.edit().accept(tag, new ByteArrayTag(new byte[TRAP_BYTES]));
			byte[] bytes = compress(tag);
			assertTrue(bytes.length <= 64 << 10, trap.field() + " : " + bytes.length + " octets");
			assertEquals(trap.problem(), problemOf(bytes, DEFAULTS), trap.field() + " : envoi");
			assertRefusedByCodec(tag, trap.field() + " : projecteur");
			assertEquals(trap.problem(), diskProblemOf(tag), trap.field() + " : fichier");
		}
		for (String key : List.of("block_entities", "construction")) {
			CompoundTag tag = tagOf(sample());
			tag.getCompoundOrEmpty("blocks").put(key, new ByteArrayTag(new byte[TRAP_BYTES]));
			assertEquals(BlueprintFiles.Problem.CORRUPT, diskProblemOf(tag), key + " : fichier");
			assertRefusedByCodec(tag, key + " : projecteur");
		}
	}

	private static final int TRAP_BYTES = 1 << 20;

	/** Champ d'un plan remplacé par un tableau d'octets, et la raison attendue du refus. */
	private record Trap(String field, BlueprintFiles.Problem problem, BiConsumer<CompoundTag, Tag> edit) {
	}

	private static final List<Trap> TRAPS = List.of(
		new Trap("paint", BlueprintFiles.Problem.TOO_SPREAD, (plan, bytes) -> plan.put("paint", bytes)),
		new Trap("sections", BlueprintFiles.Problem.TOO_SPREAD, (plan, bytes) -> plan.getCompoundOrEmpty("blocks").put("sections", bytes)),
		new Trap("palette", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> states(plan).put("palette", bytes)),
		new Trap("état d'une palette", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> {
			ListTag palette = new ListTag();
			palette.add(bytes);
			states(plan).put("palette", palette);
		}),
		new Trap("état d'une palette, sans nom", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> {
			CompoundTag state = new CompoundTag();
			state.put("autre", bytes);
			ListTag palette = new ListTag();
			palette.add(state);
			states(plan).put("palette", palette);
		}),
		new Trap("data", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> states(plan).put("data", bytes)),
		new Trap("pos", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> firstSection(plan).put("pos", bytes)),
		new Trap("id", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> plan.put("id", bytes)),
		new Trap("author", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> plan.put("author", bytes)),
		new Trap("anchor", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> plan.put("anchor", bytes)),
		new Trap("couleurs d'une section peinte", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> {
			CompoundTag element = new CompoundTag();
			element.put("colors", bytes);
			ListTag paint = new ListTag();
			paint.add(element);
			plan.put("paint", paint);
		}),
		new Trap("positions de SC Painter", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> legacyMarks(plan, "p", bytes)),
		new Trap("valeurs de SC Painter", BlueprintFiles.Problem.CORRUPT, (plan, bytes) -> legacyMarks(plan, "v", bytes)));

	private static CompoundTag firstSection(CompoundTag plan) {
		return plan.getCompoundOrEmpty("blocks").getListOrEmpty("sections").getCompoundOrEmpty(0);
	}

	private static CompoundTag states(CompoundTag plan) {
		return firstSection(plan).getCompoundOrEmpty("states");
	}

	private static void legacyMarks(CompoundTag plan, String key, Tag value) {
		CompoundTag marks = new CompoundTag();
		marks.put(key, value);
		CompoundTag core = new CompoundTag();
		core.put("m", marks);
		plan.put(LegacyPainter.KEY, core);
	}

	/** Copie d'un projecteur (données de bloc, qu'un joueur en créatif peut écrire) : le codec seul doit tout refuser. */
	private static void assertRefusedByCodec(CompoundTag tag, String label) {
		DataResult<BlueprintData> result = BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag);
		assertTrue(result.resultOrPartial().isEmpty(), label + " : refusé");
		assertTrue(result.error().orElseThrow().message().length() < 300, label + " : message court");
	}

	/** Palettes en vraies listes mais plus longues que ce que les blocs permis peuvent remplir, dans une section ou réparties. */
	@Test
	void refusesOverfullPalettes() throws IOException {
		CompoundTag single = tagOf(sample());
		states(single).put("palette", unknownBlocks(4_097, 1));
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compress(single), DEFAULTS), "plus d'états que de cases");
		assertRefusedByCodec(single, "plus d'états que de cases");

		CompoundTag spread = tagOf(sample());
		ListTag sections = new ListTag();
		for (int i = 0; i < 3; i++) {
			CompoundTag section = firstSection(spread).copy();
			section.getCompoundOrEmpty("states").put("palette", unknownBlocks(2_000, 1));
			sections.add(section);
		}
		spread.getCompoundOrEmpty("blocks").put("sections", sections);
		assertEquals(BlueprintFiles.Problem.TOO_MANY_BLOCKS, problemOf(compress(spread), DEFAULTS), "6 000 états pour 4 096 blocs");
	}

	/**
	 * Des milliers de blocs inconnus aux noms longs, à côté d'un bloc connu qui remplit la section : la palette est lue, sans jamais
	 * assembler leurs milliers de messages. Un nom plus long que tout identifiant réel est refusé.
	 */
	@Test
	void unknownBlocksGiveAShortMessage() throws IOException {
		CompoundTag tag = tagOf(sample());
		ListTag palette = unknownBlocks(4_000, 200);
		palette.getCompoundOrEmpty(0).putString("Name", "minecraft:iron_block");
		states(tag).put("palette", palette);
		// 12 bits par case, cinq cases par entier long, toutes à zéro : le premier état partout.
		states(tag).putLongArray("data", new long[820]);
		DataResult<BlueprintData> result = BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag);
		assertTrue(result.isError(), "signalé");
		assertTrue(result.resultOrPartial().orElseThrow().blockCount() >= 4_096, "section lue");
		assertTrue(result.error().orElseThrow().message().length() < 300, "message court");
		assertTrue(BlueprintFiles.decodeTransfer(compress(tag)).repaired(), "signalé à l'envoi");

		states(tag).put("palette", unknownBlocks(1, 1_700));
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compress(tag)), "nom démesuré");
	}

	private static ListTag unknownBlocks(int count, int nameLength) {
		String name = "spacecraft_test:" + "a".repeat(nameLength);
		ListTag palette = new ListTag();
		for (int i = 0; i < count; i++) {
			CompoundTag state = new CompoundTag();
			state.putString("Name", name + i);
			palette.add(state);
		}
		return palette;
	}

	/** Plan d'exemple avec {@code count} sections peintes de même contenu, à des positions différentes. */
	private static byte[] painted(int count) throws IOException {
		byte[] bytes = compress(paintedTag(count));
		assertTrue(bytes.length <= BlueprintFiles.TRANSFER_MAX_BYTES, "tient dans un envoi : " + bytes.length + " octets");
		return bytes;
	}

	private static CompoundTag paintedTag(int count) throws IOException {
		CompoundTag tag = tagOf(sample());
		ListTag paint = new ListTag();
		for (int i = 0; i < count; i++) {
			CompoundTag element = new CompoundTag();
			element.putIntArray("pos", new int[] {i, 0, 0});
			element.putIntArray("colors", new int[] {1 << 30});
			element.putByteArray("runs", new byte[] {1, (byte) 0xFF, 0x1F});
			paint.add(element);
		}
		tag.put("paint", paint);
		return tag;
	}

	/** Plan d'exemple dont la liste des sections est allongée à {@code count} copies (pré-contrôle du NBT brut). */
	private static byte[] padded(int count) throws IOException {
		CompoundTag tag = tagOf(sample());
		ListTag sections = tag.getCompoundOrEmpty("blocks").getListOrEmpty("sections");
		ListTag padded = new ListTag();
		for (int i = 0; i < count; i++) {
			padded.add(sections.getCompoundOrEmpty(i % sections.size()).copy());
		}
		tag.getCompoundOrEmpty("blocks").put("sections", padded);
		return compress(tag);
	}

	@Test
	void refusesBlockEntitiesAndConstruction() throws IOException {
		for (String key : List.of("block_entities", "construction")) {
			CompoundTag tag = tagOf(sample());
			tag.getCompoundOrEmpty("blocks").put(key, new ListTag());
			assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compress(tag)), key);
		}
	}

	@Test
	void refusesUnknownVersionAndEmptyPlan() throws IOException {
		CompoundTag future = tagOf(sample());
		future.putInt("version", 99);
		assertEquals(BlueprintFiles.Problem.UNKNOWN_VERSION, problemOf(compress(future)));

		CompoundTag empty = tagOf(sample());
		empty.getCompoundOrEmpty("blocks").put("sections", new ListTag());
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compress(empty)), "plan vide");

		CompoundTag noId = tagOf(sample());
		noId.remove("id");
		assertEquals(BlueprintFiles.Problem.CORRUPT, problemOf(compress(noId)), "pas un plan");
	}

	/**
	 * Cube de 17³ (4 913 blocs) : refusé avec les limites par défaut figées à la réception ({@code TOO_MANY_BLOCKS}), accepté dans
	 * l'enveloppe (client, lecture). Cube de 26³ (17 576 blocs) : au-delà de l'enveloppe, refusé partout.
	 */
	@Test
	void refusesTooManyBlocks() throws IOException {
		byte[] five = compress(tagOf(cube(17)));
		assertEquals(BlueprintFiles.Problem.TOO_MANY_BLOCKS, problemOf(five, DEFAULTS), "limites de l'envoi");
		assertEquals(4_913, BlueprintFiles.decodeTransfer(five).data().blockCount(), "accepté dans l'enveloppe");
		BlueprintData huge = cube(26);
		assertTrue(huge.blockCount() > BlueprintSettings.MAX_BLOCKS_CEILING);
		assertEquals(BlueprintFiles.Problem.TOO_MANY_BLOCKS, problemOf(compress(tagOf(huge))), "au-delà de l'enveloppe");
		assertEquals(BlueprintFiles.Problem.TOO_MANY_BLOCKS, diskProblemOf(tagOf(huge)), "fichier au-delà de l'enveloppe");
	}

	/** Plan d'un cube plein de fer de {@code side}³ blocs. */
	private static BlueprintData cube(int side) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < side; x++) {
			for (int y = 0; y < side; y++) {
				for (int z = 0; z < side; z++) {
					storage.setBlockState(new BlockPos(x, y, z), Blocks.IRON_BLOCK.defaultBlockState());
				}
			}
		}
		return BlueprintData.capture(UUID.randomUUID(), "Cube", null, "", 0L, storage, state -> false);
	}

	/**
	 * Géométries forgées (revue de la branche, S1) : (a) deux blocs, ancre à −2 147 483 647 en x et z ; (b) deux blocs aux coins
	 * d'une boîte de 2²⁵ × 16 384 × 2²⁵ ; ancre sous y = −1. Refusées par la relecture elle-même (disque, copie d'un projecteur,
	 * réseau) comme par l'échange. Dans les bornes absolues mais hors de l'enveloppe d'une capture d'au plus autant de blocs que les
	 * limites de l'échange (case ou ancre au-delà) : refusées à l'échange seulement, avec les limites figées d'un envoi comme avec
	 * l'enveloppe des plans.
	 */
	@Test
	void refusesForgedGeometry() throws IOException {
		CompoundTag farAnchor = forged(iron(BlockPos.ZERO, new BlockPos(1, 0, 0)), new BlockPos(-2_147_483_647, 0, -2_147_483_647));
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, problemOf(compress(farAnchor)), "(a) échange");
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, diskProblemOf(farAnchor), "(a) disque");
		CompoundTag huge = forged(iron(BlockPos.ZERO, new BlockPos((1 << 25) - 1, 16_383, (1 << 25) - 1)), new BlockPos(0, -1, 0));
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, problemOf(compress(huge)), "(b) échange");
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, diskProblemOf(huge), "(b) disque");

		CompoundTag below = forged(iron(BlockPos.ZERO, new BlockPos(1, 0, 0)), new BlockPos(0, -2, 0));
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, problemOf(compress(below)), "ancre sous −1, échange");
		assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, diskProblemOf(below), "ancre sous −1, disque");

		for (Limits limits : List.of(DEFAULTS, Limits.CEILING)) {
			CompoundTag wide = tagOf(twoBlocks(new BlockPos(limits.maxBlocks(), 0, 0)));
			assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, problemOf(compress(wide), limits), "case au-delà de " + limits.maxBlocks());
			BlueprintFiles.decode(wide, Limits.CEILING);
			CompoundTag far = forged(iron(BlockPos.ZERO, new BlockPos(1, 0, 0)), new BlockPos(limits.maxBlocks() + 1, 0, 0));
			assertEquals(BlueprintFiles.Problem.BAD_GEOMETRY, problemOf(compress(far), limits), "ancre au-delà de " + limits.maxBlocks());
			BlueprintFiles.decode(far, Limits.CEILING);
		}
		// Enveloppe plus large que les limites par défaut : une case au-delà de 4 096 passe à l'échange du client.
		BlueprintFiles.decodeTransfer(compress(tagOf(twoBlocks(new BlockPos(DEFAULTS.maxBlocks(), 0, 0)))));
	}

	/**
	 * La défense de la relecture ne touche à aucun plan capturé (ancre sur un projecteur, ou sous la boîte), relu du disque comme
	 * échangé ; un plan dont la couche du bas a été retirée à la relecture (coin minimal en y = 1, ancre toujours en y = −1) est
	 * relu, échangé, rangé au dépôt puis rechargé sans être refusé ni modifié (contre-revue, B1).
	 */
	@Test
	void legitimateGeometryIsKept(@TempDir Path folder) throws IOException {
		for (BlueprintData plan : List.of(sample(), twoBlocks(new BlockPos(3, 2, 1)),
			twoBlocks(new BlockPos(BlueprintSettings.MAX_BLOCKS_CEILING - 1, 0, 0)))) {
			BlueprintData disk = BlueprintFiles.decode(tagOf(plan), Limits.CEILING).data();
			assertSamePlan(plan, disk);
			assertEquals(plan.bounds(), disk.bounds(), "boîte relue");
			BlueprintData sent = BlueprintFiles.decodeTransfer(BlueprintFiles.encodeTransfer(plan)).data();
			assertSamePlan(plan, sent);
			assertEquals(plan.bounds(), sent.bounds(), "boîte échangée");
		}
		// Copie réécrite dont la couche du bas a été retirée (cases rattachées, blocs à empreinte incomplets d'un ancien plan).
		CompoundTag rewritten = forged(iron(new BlockPos(2, 1, 0), new BlockPos(3, 1, 0), new BlockPos(3, 2, 0)), new BlockPos(1, -1, 0));
		BlueprintData copy = BlueprintFiles.decode(rewritten, Limits.CEILING).data();
		assertEquals(new BlockPos(1, -1, 0), copy.anchor(), "ancre relue telle quelle");
		assertEquals(1, copy.bounds().minY(), "coin minimal relu tel quel");
		assertKeptThroughRepository(copy, folder.resolve("copie"));

		// Couche du bas faite d'un bloc inconnu du destinataire (mod absent) : changée en air à la relecture.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 2; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), Blocks.GOLD_BLOCK.defaultBlockState());
			storage.setBlockState(new BlockPos(x, 1, 0), Blocks.IRON_BLOCK.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(1, 2, 0), Blocks.IRON_BLOCK.defaultBlockState());
		BlueprintData captured = BlueprintData.capture(UUID.randomUUID(), "Couche inconnue", null, "", 0L, storage, state -> false);
		assertEquals(-1, captured.anchor().getY(), "ancre de repli sous la boîte");
		CompoundTag tag = tagOf(captured);
		ListTag sections = tag.getCompoundOrEmpty("blocks").getListOrEmpty("sections");
		int renamed = 0;
		for (int i = 0; i < sections.size(); i++) {
			ListTag palette = sections.getCompoundOrEmpty(i).getCompoundOrEmpty("states").getListOrEmpty("palette");
			for (int j = 0; j < palette.size(); j++) {
				CompoundTag entry = palette.getCompoundOrEmpty(j);
				if ("minecraft:gold_block".equals(entry.getStringOr("Name", ""))) {
					entry.put("Name", StringTag.valueOf("spacecraft_test:bloc_absent"));
					renamed++;
				}
			}
		}
		assertTrue(renamed > 0, "or trouvé dans une palette");
		BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(compress(tag));
		assertTrue(read.repaired(), "bloc inconnu signalé");
		assertEquals(1, read.data().bounds().minY(), "couche du bas changée en air");
		assertEquals(captured.anchor(), read.data().anchor(), "ancre inchangée");
		assertKeptThroughRepository(read.data(), folder.resolve("inconnu"));
	}

	/**
	 * Comme le serveur pour un plan reçu : échange, identifiant dérivé, réencodage, dépôt, puis relecture du fichier dans un dépôt
	 * rouvert (cache vide). Rien n'est refusé, déplacé ni supprimé.
	 */
	private static void assertKeptThroughRepository(BlueprintData plan, Path folder) throws IOException {
		byte[] bytes = BlueprintFiles.encodeTransfer(plan);
		BlueprintData received = BlueprintFiles.decodeTransfer(bytes).data();
		assertSamePlan(plan, received);
		assertEquals(plan.bounds(), received.bounds(), "boîte échangée");
		UUID owner = UUID.randomUUID();
		BlueprintData data = received.withId(BlueprintIds.uploadId(owner, bytes));
		UploadedBlueprints.Quota limits = new UploadedBlueprints.Quota(16, 8L << 20, 1L << 20, 1024, 256L << 20);
		UploadedBlueprints repository = UploadedBlueprints.open(folder, () -> limits);
		assertInstanceOf(UploadedBlueprints.StoreResult.Stored.class, repository.store(owner, data, BlueprintFiles.encodeTransfer(data)));
		UploadedBlueprints reopened = UploadedBlueprints.open(folder, () -> limits);
		BlueprintData loaded = reopened.load(data.id()).orElseThrow(() -> new AssertionError("plan du dépôt non rechargé"));
		assertTrue(reopened.contains(data.id()), "plan toujours au dépôt");
		assertEquals(plan.anchor(), loaded.anchor(), "ancre rechargée");
		assertEquals(plan.bounds(), loaded.bounds(), "boîte rechargée");
		plan.forEachBlock((x, y, z, state) -> assertEquals(state, loaded.getBlockState(x, y, z), "bloc " + x + "," + y + "," + z));
	}

	@Test
	void unknownBlockBecomesAir() throws IOException {
		BlueprintData plan = sample();
		CompoundTag tag = tagOf(plan);
		ListTag sections = tag.getCompoundOrEmpty("blocks").getListOrEmpty("sections");
		boolean replaced = false;
		for (int i = 0; i < sections.size() && !replaced; i++) {
			ListTag palette = sections.getCompoundOrEmpty(i).getCompoundOrEmpty("states").getListOrEmpty("palette");
			for (int j = 0; j < palette.size(); j++) {
				CompoundTag entry = palette.getCompoundOrEmpty(j);
				if ("minecraft:iron_block".equals(entry.getStringOr("Name", ""))) {
					entry.put("Name", StringTag.valueOf("spacecraft_test:bloc_inconnu"));
					replaced = true;
					break;
				}
			}
		}
		assertTrue(replaced, "fer trouvé dans une palette");
		BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(compress(tag));
		assertTrue(read.repaired(), "bloc inconnu signalé");
		assertTrue(read.data().blockCount() < plan.blockCount(), "bloc inconnu changé en air : " + read.data().blockCount());
	}

	@Test
	void uploadIdsAreStableAndPerUploader() throws IOException {
		byte[] bytes = BlueprintFiles.encodeTransfer(sample());
		UUID alice = UUID.randomUUID();
		UUID bob = UUID.randomUUID();
		UUID first = BlueprintIds.uploadId(alice, bytes);
		assertEquals(first, BlueprintIds.uploadId(alice, bytes.clone()), "même fichier, même joueur : même plan");
		assertNotEquals(first, BlueprintIds.uploadId(bob, bytes), "deux joueurs : deux plans");
		byte[] changed = bytes.clone();
		changed[changed.length / 2] ^= 1;
		assertNotEquals(first, BlueprintIds.uploadId(alice, changed), "un octet de plus ou de moins : un autre plan");
		assertEquals(8, first.version(), "UUID de version 8");
		assertEquals(2, first.variant(), "variante RFC 4122");
		assertTrue(BlueprintIds.isUploadId(first));
		assertFalse(BlueprintIds.isUploadId(UUID.randomUUID()), "les captures restent des UUID de version 4");
	}

	/**
	 * Mesure des pires plans valides (C1, tailles réglables) : aux valeurs par défaut (4 096 blocs sur 256 sections) puis à
	 * l'enveloppe ({@link Limits#CEILING}, 16 384 blocs sur 1 024 sections), en trois formes à l'enveloppe : seize états par
	 * section sur toutes les sections (palettes les plus nombreuses ; avec l'air, 17 entrées, donc des données de 5 bits), dix-sept
	 * par section (18 entrées avec l'air, 5 bits aussi, sur moins de sections) et « palette globale » (sections de 257 états
	 * distincts ou plus : identifiants du registre complet). États distincts parmi les plus longs de Minecraft (peu compressibles),
	 * répétés en boucle s'il n'y en a pas assez, en positions aléatoires. Chacun doit passer avec une marge d'au moins deux sous chaque
	 * borne : taille d'échange compressée, quota du NBT (échange et disque, et celui de ses propres limites), taille des paquets de
	 * contenu et d'aperçu, seau de l'aperçu ; enregistré dans un fichier, il se relit.
	 */
	@Test
	void worstPlansFitTheTransferBounds(@TempDir Path folder) throws IOException {
		int ceilingBlocks = BlueprintSettings.MAX_BLOCKS_CEILING;
		int ceilingSections = BlueprintSettings.MAX_SECTIONS_CEILING;
		List<BlueprintData> plans = List.of(
			worstPlan("défaut", DEFAULTS.maxBlocks(), DEFAULTS.maxSections()),
			worstPlan("enveloppe, 16 par section", ceilingBlocks, ceilingSections),
			worstPlan("enveloppe, 17 par section", ceilingBlocks, ceilingBlocks / 17),
			worstPlan("enveloppe, palette globale", ceilingBlocks, ceilingBlocks / GLOBAL_PALETTE_STATES));
		for (BlueprintData worst : plans) {
			long encodeStart = System.nanoTime();
			byte[] bytes = BlueprintFiles.encodeTransfer(worst);
			long encodeMicros = (System.nanoTime() - encodeStart) / 1000;
			NbtAccounter accounter = NbtAccounter.create(Long.MAX_VALUE);
			NbtIo.readCompressed(new ByteArrayInputStream(bytes), accounter);
			long nbt = accounter.getUsage();
			int network = worst.networkBytes().length;
			long decodeStart = System.nanoTime();
			BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(bytes);
			long decodeMicros = (System.nanoTime() - decodeStart) / 1000;
			System.out.printf(Locale.ROOT, "[BlueprintTransferTest] pire plan (%s) : %d blocs, %d sections, %d octets compressés (%.1f Kio), "
					+ "NBT compté %d octets (%.2f Mio), réseau %d octets (%.2f Mio), encodage %d µs, décodage %d µs%n", worst.name(),
				worst.blockCount(), worst.sectionCount(), bytes.length, bytes.length / 1024.0, nbt, nbt / 1048576.0, network, network / 1048576.0,
				encodeMicros, decodeMicros);
			String label = worst.name();
			assertEquals(worst.blockCount(), read.data().blockCount(), label + " : relu en entier");
			assertTrue(bytes.length * 2L <= BlueprintFiles.TRANSFER_MAX_BYTES, label + " : marge ×2 sous la taille d'échange : " + bytes.length);
			assertTrue(nbt * 2L <= BlueprintFiles.TRANSFER_READ_QUOTA, label + " : marge ×2 sous le quota du NBT échangé : " + nbt);
			Limits own = new Limits(Math.max(worst.blockCount(), 1), Math.max(worst.sectionCount(), 1));
			assertTrue(nbt * 2L <= BlueprintFiles.transferReadQuota(own), label + " : marge ×2 sous le quota de ses propres limites : " + nbt);
			assertTrue(nbt * 2L <= BlueprintFiles.READ_QUOTA, label + " : marge ×2 sous le quota du NBT relu : " + nbt);
			assertTrue(network * 2L <= BlueprintContentsPayload.MAX_SIZE, label + " : marge ×2 sous le paquet de contenu : " + network);
			assertTrue(network * 2L <= BlueprintPreviewShowPayload.MAX_SIZE, label + " : marge ×2 sous le paquet d'aperçu : " + network);
			assertTrue(network * 2L <= BlueprintSettings.previewBytes, label + " : marge ×2 sous le seau de l'aperçu : " + network);
			assertTrue(BlueprintContentsPayload.fits(worst) && BlueprintPreviewShowPayload.fits(worst), label + " : envoyé");
			// Enregistré au plafond (fichier du dossier), il se relit.
			Path file = folder.resolve(UUID.randomUUID() + ".nbt");
			try (OutputStream out = Files.newOutputStream(file)) {
				NbtIo.writeCompressed(tagOf(worst), out);
			}
			assertTrue(Files.size(file) * 2L <= BlueprintFiles.MAX_FILE_BYTES, label + " : marge ×2 sous la taille d'un fichier : " + Files.size(file));
			assertEquals(worst.blockCount(), BlueprintFiles.read(file).data().blockCount(), label + " : fichier relu");
		}
		assertEquals(ceilingSections, plans.get(1).sectionCount(), "sections du pire plan à l'enveloppe");
		assertTrue(plans.get(3).sectionCount() > 0 && plans.get(3).blockCount() / plans.get(3).sectionCount() >= 257, "palette globale");
	}

	/** États par section de la forme « palette globale » (au-delà de 256 : identifiants du registre complet). */
	private static final int GLOBAL_PALETTE_STATES = 260;

	/**
	 * Pire plan valide de {@code blocks} blocs répartis également sur {@code sections} sections (le reste dans les premières), d'états
	 * distincts parmi les plus longs de Minecraft, répétés en boucle s'il n'y en a pas assez, en positions aléatoires.
	 */
	static BlueprintData worstPlan(String name, int blocks, int sections) {
		Set<BlockState> distinct = new LinkedHashSet<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			BlockState normalized = BlueprintData.normalize(state);
			// Une case seule du grand piston de TestJoints serait retirée à la relecture.
			if (!normalized.isAir() && !(normalized.getBlock() instanceof MultiCellBlock)) {
				distinct.add(normalized);
			}
		}
		List<BlockState> states = new ArrayList<>(distinct);
		states.sort(Comparator.comparingInt((BlockState state) -> NbtUtils.writeBlockState(state).toString().length()).reversed());
		assertTrue(states.size() >= GLOBAL_PALETTE_STATES, "états distincts de Minecraft : " + states.size());
		Random random = new Random(42);
		ShipBlockStorage storage = new ShipBlockStorage();
		int next = 0;
		for (int section = 0; section < sections; section++) {
			int sx = section % 16;
			int sy = (section / 16) % 8;
			int sz = section / 128;
			int perSection = blocks / sections + (section < blocks % sections ? 1 : 0);
			Set<Integer> cells = new LinkedHashSet<>();
			while (cells.size() < perSection) {
				cells.add(random.nextInt(4096));
			}
			for (int cell : cells) {
				storage.setBlockState(new BlockPos(sx * 16 + (cell & 15), sy * 16 + ((cell >> 4) & 15), sz * 16 + (cell >> 8)),
					states.get(next++ % states.size()));
			}
		}
		return BlueprintData.capture(UUID.randomUUID(), name, UUID.randomUUID(), "Mesure", 0L, storage, state -> false);
	}
}
