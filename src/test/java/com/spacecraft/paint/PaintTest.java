package com.spacecraft.paint;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Peinture : valeur, sections compactées (disque et réseau), chunk peint, réglage du pistolet, anciennes marques de SC Painter. */
class PaintTest {
	private static final int VOLUME = 16 * 16 * 16;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	// --- Valeur ----------------------------------------------------------------------------------------------------------

	@Test
	void valueKeepsColorAndFinish() {
		for (PaintFinish finish : PaintFinish.values()) {
			for (int rgb : new int[] {0x000000, 0xFFFFFF, 0xD9480F}) {
				int paint = Paint.of(rgb, finish);
				assertTrue(Paint.isPainted(paint), "noir compris");
				assertEquals(rgb, Paint.rgb(paint));
				assertSame(finish, Paint.finish(paint));
				assertEquals(paint, Paint.sanitize(paint));
			}
		}
	}

	@Test
	void unsafeValuesAreCleaned() {
		assertEquals(Paint.NONE, Paint.sanitize(0));
		assertEquals(Paint.NONE, Paint.sanitize(0xD9480F), "sans le bit de présence");
		assertEquals(Paint.NONE, Paint.sanitize(-1));
		assertEquals(Paint.NONE, Paint.sanitize(Integer.MIN_VALUE | Paint.of(0xD9480F, PaintFinish.CHROME)));
		// Finition d'une version plus récente : la couleur reste.
		assertEquals(Paint.of(0xD9480F, PaintFinish.STANDARD), Paint.sanitize(1 << 30 | 31 << 24 | 0xD9480F));
	}

	@Test
	void hexadecimalRoundTrip() {
		assertEquals("#00480F", Paint.hex(0x00480F));
		assertEquals(0xD9480F, Paint.parseHex("#d9480F"));
		assertEquals(0xD9480F, Paint.parseHex("D9480F"));
		for (String wrong : List.of("", "#", "D948", "#D9480G", "D9480F0", "-9480F")) {
			assertNull(Paint.parseHex(wrong), wrong);
		}
	}

	/** Rangs sauvegardés dans les mondes : leur ordre ne change jamais, on n'ajoute qu'à la fin. */
	@Test
	void finishOrderIsFrozen() {
		assertEquals(List.of("standard", "matte", "satin", "glossy", "brushed", "chrome", "polished", "carbon", "rubber", "ceramic", "anodized",
			"pearl", "rust", "camouflage", "hazard", "neon"), java.util.Arrays.stream(PaintFinish.values()).limit(16).map(PaintFinish::getSerializedName).toList());
		assertTrue(PaintFinish.values().length <= 32, "5 bits");
	}

	// --- Section ---------------------------------------------------------------------------------------------------------

	private static PaintSection random(long seed, int painted, int colors) {
		Random random = new Random(seed);
		PaintSection section = new PaintSection();
		for (int i = 0; i < painted; i++) {
			section.set(random.nextInt(16), random.nextInt(16), random.nextInt(16),
				Paint.of(random.nextInt(colors) * 4099, PaintFinish.byIndex(random.nextInt(16))));
		}
		return section;
	}

	private static PaintSection full() {
		PaintSection section = new PaintSection();
		for (int i = 0; i < VOLUME; i++) {
			section.set(i & 15, i >> 8, i >> 4 & 15, Paint.of(i * 997, PaintFinish.NEON));
		}
		return section;
	}

	@Test
	void sectionCountsPaintedBlocks() {
		PaintSection section = new PaintSection();
		assertTrue(section.isEmpty());
		assertEquals(Paint.NONE, section.set(1, 2, 3, Paint.of(1, PaintFinish.STANDARD)));
		assertEquals(Paint.of(1, PaintFinish.STANDARD), section.set(1, 2, 3, Paint.of(2, PaintFinish.CHROME)));
		assertEquals(1, section.count());
		section.set(1, 2, 3, Paint.NONE);
		assertTrue(section.isEmpty());
	}

	@Test
	void sectionRoundTrip() {
		for (PaintSection section : List.of(new PaintSection(), random(1, 1, 1), random(2, 300, 3), random(3, 4_000, 5_000), full())) {
			assertTrue(section.contentEquals(PaintSection.unpack(section.pack())), "forme compacte, " + section.count() + " blocs");
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			section.write(buf);
			assertEquals(section.networkSize(), buf.readableBytes(), "taille annoncée, " + section.count() + " blocs");
			assertTrue(buf.readableBytes() <= 2 * VOLUME + PaintSection.MAX_BYTES_PER_BLOCK * section.count(), "borne par bloc");
			assertTrue(section.contentEquals(PaintSection.read(buf)), "réseau, " + section.count() + " blocs");
			assertEquals(0, buf.readableBytes());
		}
	}

	@Test
	void uniformSectionIsTiny() {
		PaintSection section = new PaintSection();
		for (int i = 0; i < VOLUME; i++) {
			section.set(i & 15, i >> 8, i >> 4 & 15, Paint.of(0xD9480F, PaintFinish.CHROME));
		}
		assertTrue(section.networkSize() <= 10, "une couleur, une suite : " + section.networkSize());
	}

	@Test
	void malformedSectionsAreRefused() {
		int red = Paint.of(0xFF0000, PaintFinish.STANDARD);
		byte[][] wrong = {
			{}, // vide
			{1, 9}, // trop court
			{2, (byte) 0xFF, 31}, // rang hors palette
			{1, (byte) 0xFF, 32}, // suite trop longue
			{1, (byte) 0xFF, 31, 0}, // octet en trop
			{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0}, // nombre sans fin
		};
		for (byte[] runs : wrong) {
			assertThrows(IllegalArgumentException.class, () -> PaintSection.unpack(new PaintSection.Packed(new int[] {red}, runs)));
		}
		assertEquals(VOLUME, PaintSection.unpack(new PaintSection.Packed(new int[] {red}, new byte[] {1, (byte) 0xFF, 31})).count(), "témoin");
		FriendlyByteBuf huge = new FriendlyByteBuf(Unpooled.buffer());
		huge.writeVarInt(VOLUME);
		assertThrows(DecoderException.class, () -> PaintSection.read(huge), "palette annoncée mais absente");
	}

	// --- Disque ----------------------------------------------------------------------------------------------------------

	private static Tag encode(Long2ObjectMap<PaintSection> sections) {
		return PaintSections.CODEC.encodeStart(NbtOps.INSTANCE, sections).getOrThrow();
	}

	@Test
	void damagedSectionsAreSkipped() {
		Long2ObjectMap<PaintSection> sections = new Long2ObjectOpenHashMap<>();
		sections.put(SectionPos.asLong(-1, 4, 2), random(5, 500, 8));
		sections.put(SectionPos.asLong(0, 0, 0), random(6, 10, 2));
		ListTag saved = (ListTag) encode(sections);
		Long2ObjectMap<PaintSection> read = PaintSections.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		assertEquals(sections.keySet(), read.keySet());
		sections.long2ObjectEntrySet().forEach(entry -> assertTrue(entry.getValue().contentEquals(read.get(entry.getLongKey()))));

		// Une section abîmée et un élément étranger : l'autre section reste.
		CompoundTag damaged = saved.getCompoundOrEmpty(0);
		long lost = SectionPos.asLong(damaged.getIntArray("pos").orElseThrow()[0], damaged.getIntArray("pos").orElseThrow()[1],
			damaged.getIntArray("pos").orElseThrow()[2]);
		damaged.putByteArray("runs", new byte[] {1, 2, 3});
		saved.add(new CompoundTag());
		Long2ObjectMap<PaintSection> partial = PaintSections.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		assertEquals(1, partial.size());
		assertFalse(partial.containsKey(lost));
		assertTrue(PaintSections.CODEC.parse(NbtOps.INSTANCE, IntTag.valueOf(3)).result().isEmpty(), "pas une liste : refusé, sans exception");
	}

	// --- Chunk -----------------------------------------------------------------------------------------------------------

	@Test
	void editorPublishesOnceAndNeverTouchesTheOldState() {
		int red = Paint.of(0xFF0000, PaintFinish.STANDARD);
		ChunkPaint.Editor first = new ChunkPaint.Editor(ChunkPaint.Snapshot.EMPTY);
		assertTrue(first.set(-3, -60, 1_000_005, red));
		assertFalse(first.set(-3, -60, 1_000_005, red), "déjà ainsi");
		ChunkPaint.Snapshot painted = first.publish();
		assertEquals(1, painted.count());
		assertEquals(red, painted.get(-3, -60, 1_000_005));
		assertEquals(0, ChunkPaint.Snapshot.EMPTY.count());

		ChunkPaint.Editor second = new ChunkPaint.Editor(painted);
		assertTrue(second.set(-3, -60, 1_000_005, Paint.NONE));
		assertEquals(red, painted.get(-3, -60, 1_000_005), "l'état publié ne bouge pas");
		assertEquals(0, second.publish().count());
		assertTrue(second.publish().sections().isEmpty(), "section vide retirée");
		ChunkPaint.Editor idle = new ChunkPaint.Editor(painted);
		assertSame(painted, idle.publish(), "rien de changé : même état");
	}

	@Test
	void chunkIsBounded() {
		ChunkPaint.Editor editor = new ChunkPaint.Editor(ChunkPaint.Snapshot.EMPTY);
		int painted = 0;
		for (int y = 0; y < 384; y++) {
			for (int i = 0; i < 256; i++) {
				painted += editor.set(i & 15, y, i >> 4, Paint.of(y * 256 + i, PaintFinish.NEON)) ? 1 : 0;
			}
		}
		assertEquals(ChunkPaint.MAX_BLOCKS, painted);
		assertTrue(editor.full());
		assertTrue(editor.set(0, 0, 0, Paint.of(7, PaintFinish.MATTE)), "un bloc déjà peint se repeint");
		ChunkPaint worst = new ChunkPaint(editor.publish());
		net.minecraft.network.RegistryFriendlyByteBuf buf = new net.minecraft.network.RegistryFriendlyByteBuf(Unpooled.buffer(),
			net.minecraft.core.RegistryAccess.EMPTY);
		ChunkPaint.STREAM_CODEC.encode(buf, worst);
		assertTrue(buf.readableBytes() < 1 << 20, "pire chunk sous la limite d'un attachement : " + buf.readableBytes());
		ChunkPaint read = ChunkPaint.STREAM_CODEC.decode(buf);
		assertEquals(worst.snapshot().count(), read.snapshot().count());
		assertEquals(worst.snapshot().get(5, 200, 9), read.snapshot().get(5, 200, 9));

		Tag saved = ChunkPaint.CODEC.encodeStart(NbtOps.INSTANCE, worst).getOrThrow();
		assertEquals(worst.snapshot().count(), ChunkPaint.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow().snapshot().count());
	}

	// --- Pistolet --------------------------------------------------------------------------------------------------------

	@Test
	void gunSettingsAreAlwaysValid() {
		PaintGunSettings settings = new PaintGunSettings(0xFFD9480F, PaintFinish.CHROME, -1, false);
		assertEquals(0xD9480F, settings.color());
		assertEquals(0xFFFFFF, settings.secondary());
		assertEquals(Paint.of(0xD9480F, PaintFinish.CHROME), settings.paint());
		PaintGunSettings eraser = settings.with(Paint.NONE);
		assertEquals(Paint.NONE, eraser.paint());
		assertEquals(0xD9480F, eraser.color(), "la gomme garde la couleur");
		assertFalse(eraser.with(Paint.of(1, PaintFinish.MATTE)).eraser());

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		PaintGunSettings.STREAM_CODEC.encode(buf, settings);
		assertEquals(settings, PaintGunSettings.STREAM_CODEC.decode(buf));
		buf.writeInt(-1).writeByte(120).writeInt(5).writeByte(0);
		assertEquals(new PaintGunSettings(0xFFFFFF, PaintFinish.STANDARD, 5, false), PaintGunSettings.STREAM_CODEC.decode(buf), "finition inconnue");
		Tag saved = PaintGunSettings.CODEC.encodeStart(NbtOps.INSTANCE, settings).getOrThrow();
		assertEquals(settings, PaintGunSettings.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow());
		assertEquals(PaintGunSettings.DEFAULT, PaintGunSettings.CODEC.parse(NbtOps.INSTANCE, new CompoundTag()).getOrThrow());
	}

	// --- SC Painter ------------------------------------------------------------------------------------------------------

	/** Marque de SC Painter 0.7 et plus ({@code Peinture#ecrire}) : couleur libre et finition. */
	private static int mark(int rgb, int finish) {
		return 17 + finish % 15 | rgb << 6 | finish / 15 << 30;
	}

	@Test
	void legacyMarksAreConverted() {
		assertEquals(Paint.NONE, LegacyPainter.convert(0));
		assertEquals(Paint.NONE, LegacyPainter.convert(1 << 5), "marque d'un autre mod");
		for (DyeColor dye : DyeColor.values()) {
			assertEquals(Paint.of(dye.getTextureDiffuseColor(), PaintFinish.STANDARD), LegacyPainter.convert(dye.getId() + 1), dye.getName());
		}
		for (PaintFinish finish : PaintFinish.values()) {
			assertEquals(Paint.of(0xD9480F, finish), LegacyPainter.convert(mark(0xD9480F, finish.ordinal())), finish.getSerializedName());
			assertEquals(Paint.of(0xFFFFFF, finish), LegacyPainter.convert(mark(0xFFFFFF, finish.ordinal()) | 1 << 5));
		}
		CompoundTag saved = new CompoundTag();
		saved.putLongArray("p", new long[] {4L, 5L});
		saved.putIntArray("v", new int[] {15, 1});
		LegacyPainter.Marks marks = LegacyPainter.Marks.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		assertArrayEquals(new long[] {4L, 5L}, marks.positions());
		assertArrayEquals(new int[] {15, 1}, marks.values());
	}
}
