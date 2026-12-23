package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Usure des blocs vanilla d'un chunk du monde : plafond, codec tolérant, nettoyage des blocs réparés. */
class WorldVanillaWearTest {
	private static final long DELAY = 60L;
	private static final long HOUR = 72_000L;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static long pos(int index) {
		return BlockPos.asLong(index, 64, 0);
	}

	/** Carte pleine : une nouvelle entrée retire d'abord les blocs réparés, puis le moins usé ; un bloc déjà gardé ne retire rien. */
	@Test
	void capEvictsHealedThenLeastWorn() {
		WorldVanillaWear wear = new WorldVanillaWear();
		int cap = 4;
		wear.put(pos(0), 0.1F, 0L, 0L, DELAY, HOUR, cap);
		wear.put(pos(1), 0.9F, 0L, 0L, DELAY, HOUR, cap);
		wear.put(pos(2), 0.5F, 50_000L, 50_000L, DELAY, HOUR, cap);
		wear.put(pos(3), 0.6F, 50_000L, 50_000L, DELAY, HOUR, cap);
		assertEquals(4, wear.size());
		// Au tick 50 000 : le bloc 0 (0,1 au tick 0) est réparé, le bloc 1 (0,9) est encore à 0,9 − 49 940 / 72 000 ≈ 0,21.
		long now = 50_000L;
		assertTrue(wear.put(pos(4), 0.3F, now, now, DELAY, HOUR, cap));
		assertEquals(4, wear.size());
		assertNull(wear.get(pos(0)), "réparé : retiré d'abord");
		assertNotNull(wear.get(pos(1)), "encore usé : gardé");
		// Plus de bloc réparé : le moins usé part (le bloc 1, ≈ 0,21).
		assertTrue(wear.put(pos(5), 0.4F, now, now, DELAY, HOUR, cap));
		assertEquals(4, wear.size());
		assertNull(wear.get(pos(1)), "le moins usé");
		assertNotNull(wear.get(pos(4)));
		// Un bloc déjà gardé est mis à jour sans retirer personne.
		assertTrue(wear.put(pos(4), 0.8F, now, now, DELAY, HOUR, cap));
		assertEquals(4, wear.size());
		assertEquals(0.8F, wear.get(pos(4)).fraction(), 1.0e-6F);
		assertFalse(wear.put(pos(4), 0.8F, now, now, DELAY, HOUR, cap), "même valeur : inchangée");
		// Usure nulle : l'entrée est retirée.
		assertTrue(wear.put(pos(4), 0.0F, now, now, DELAY, HOUR, cap));
		assertNull(wear.get(pos(4)));
		assertEquals(1.0F, putAndRead(wear, 7.0F), 1.0e-6F, "plafonnée à 1");
	}

	/**
	 * Carte pleine de 512 entrées : une nouvelle entrée retire d'un coup les 64 moins usées (un huitième du plafond), pas une seule :
	 * les 63 suivantes entrent sans nouveau parcours.
	 */
	@Test
	void fullMapEvictsAnEighthAtOnce() {
		WorldVanillaWear wear = new WorldVanillaWear();
		int cap = 512;
		for (int i = 0; i < cap; i++) {
			wear.put(pos(i), (i + 1) / 1000.0F, 0L, 0L, DELAY, HOUR, cap);
		}
		assertEquals(cap, wear.size());
		wear.put(pos(1_000), 0.9F, 0L, 0L, DELAY, HOUR, cap);
		assertEquals(cap - 64 + 1, wear.size(), "un huitième retiré d'un coup");
		for (int i = 0; i < 64; i++) {
			assertNull(wear.get(pos(i)), "parmi les 64 moins usées : " + i);
		}
		assertNotNull(wear.get(pos(64)), "la 65e moins usée reste");
		for (int i = 1; i < 64; i++) {
			wear.put(pos(1_000 + i), 0.9F, 0L, 0L, DELAY, HOUR, cap);
		}
		assertEquals(cap, wear.size(), "les 63 suivantes entrent sans retrait");
		wear.put(pos(2_000), 0.9F, 0L, 0L, DELAY, HOUR, cap);
		assertEquals(cap - 64 + 1, wear.size());
		// Usures égales : exactement un huitième retiré quand même.
		WorldVanillaWear flat = new WorldVanillaWear();
		for (int i = 0; i <= cap; i++) {
			flat.put(pos(i), 0.5F, 0L, 0L, DELAY, HOUR, cap);
		}
		assertEquals(cap - 64 + 1, flat.size(), "usures égales");
	}

	private static float putAndRead(WorldVanillaWear wear, float fraction) {
		wear.put(pos(9), fraction, 0L, 0L, DELAY, HOUR, 512);
		return wear.get(pos(9)).fraction();
	}

	@Test
	void codecRoundTrip() {
		WorldVanillaWear wear = new WorldVanillaWear();
		wear.put(pos(1), 0.25F, 1_234L, 1_234L, DELAY, HOUR, 512);
		wear.put(BlockPos.asLong(-30_000_000, -64, 29_999_999), 1.0F, Long.MAX_VALUE, 0L, DELAY, HOUR, 512);
		Tag tag = WorldVanillaWear.CODEC.encodeStart(NbtOps.INSTANCE, wear).getOrThrow();
		WorldVanillaWear read = WorldVanillaWear.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(wear.snapshot(), read.snapshot());
		WorldVanillaWear empty = WorldVanillaWear.CODEC.parse(NbtOps.INSTANCE,
			WorldVanillaWear.CODEC.encodeStart(NbtOps.INSTANCE, new WorldVanillaWear()).getOrThrow()).getOrThrow();
		assertTrue(empty.isEmpty());
	}

	/** Lecture tolérante : un élément illisible, une fraction nulle, négative ou non finie est ignoré ; au-delà de 1, ramenée à 1. */
	@Test
	void codecSkipsInvalidElements() {
		ListTag list = new ListTag();
		list.add(element(1L, 0.5F, 10L));
		list.add(StringTag.valueOf("illisible"));
		CompoundTag missing = new CompoundTag();
		missing.putLong("p", 2L);
		list.add(missing);
		list.add(element(3L, 0.0F, 10L));
		list.add(element(4L, -0.5F, 10L));
		list.add(element(5L, Float.NaN, 10L));
		list.add(element(6L, Float.POSITIVE_INFINITY, 10L));
		list.add(element(7L, 4.0F, 10L));
		WorldVanillaWear read = WorldVanillaWear.CODEC.parse(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(2, read.size());
		assertEquals(new WorldVanillaWear.Entry(0.5F, 10L), read.get(1L));
		assertEquals(new WorldVanillaWear.Entry(1.0F, 10L), read.get(7L));
	}

	/**
	 * Revue du chantier, M4 : un NBT de plus de {@link WeaponSettings#maxWornBlocksPerChunk} entrées est tronqué au décodage, les plus
	 * usées gardées.
	 */
	@Test
	void codecTruncatesToCapKeepingMostWorn() {
		int cap = WeaponSettings.maxWornBlocksPerChunk;
		int count = cap + 88;
		ListTag list = new ListTag();
		for (int i = 0; i < count; i++) {
			list.add(element(pos(i), (i + 1) / (float) count, 10L));
		}
		WorldVanillaWear read = WorldVanillaWear.CODEC.parse(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(cap, read.size(), "tronqué au plafond");
		for (int i = 0; i < 88; i++) {
			assertNull(read.get(pos(i)), "une des moins usées gardée : " + i);
		}
		assertNotNull(read.get(pos(count - 1)), "la plus usée perdue");
	}

	/**
	 * Revue du chantier, M4 : au chargement (et au déchargement), une entrée hors du chunk est retirée et un dernier coup daté du
	 * futur (horloge reculée, NBT modifié) ramené au présent ; les autres entrées ne bougent pas.
	 */
	@Test
	void sanitizeDropsForeignAndClampsFuture() {
		WorldVanillaWear wear = new WorldVanillaWear();
		long inside = BlockPos.asLong(3 * 16 + 5, 64, -2 * 16 + 1);
		long future = BlockPos.asLong(3 * 16 + 6, -30, -2 * 16 + 15);
		long west = BlockPos.asLong(2 * 16 + 15, 64, -2 * 16 + 1);
		long north = BlockPos.asLong(3 * 16 + 5, 64, -3 * 16 + 15);
		wear.put(inside, 0.5F, 100L, 100L, DELAY, HOUR, 512);
		wear.put(future, 0.25F, 1_000_000L, 100L, DELAY, HOUR, 512);
		wear.put(west, 0.5F, 100L, 100L, DELAY, HOUR, 512);
		wear.put(north, 0.5F, 100L, 100L, DELAY, HOUR, 512);
		assertTrue(wear.sanitize(3, -2, 200L));
		assertEquals(2, wear.size());
		assertEquals(new WorldVanillaWear.Entry(0.5F, 100L), wear.get(inside));
		assertEquals(new WorldVanillaWear.Entry(0.25F, 200L), wear.get(future));
		assertFalse(wear.sanitize(3, -2, 200L), "rien de plus à corriger");
	}

	/** Après la réparation complète de tous ses blocs, le nettoyage vide la carte (l'attachement est alors retiré). */
	@Test
	void emptyAfterPrune() {
		WorldVanillaWear wear = new WorldVanillaWear();
		wear.put(pos(1), 0.5F, 0L, 0L, DELAY, HOUR, 512);
		wear.put(pos(2), 1.0F, 0L, 0L, DELAY, HOUR, 512);
		assertFalse(wear.prune(DELAY + HOUR / 2 - 1L, DELAY, HOUR), "rien de réparé");
		assertTrue(wear.prune(DELAY + HOUR / 2, DELAY, HOUR), "la demi-usure est réparée");
		assertEquals(1, wear.size());
		assertEquals(0.5F, wear.effective(pos(2), DELAY + HOUR / 2, DELAY, HOUR), 1.0e-6F);
		assertTrue(wear.prune(DELAY + HOUR, DELAY, HOUR));
		assertTrue(wear.isEmpty());
		WorldVanillaWear never = new WorldVanillaWear();
		never.put(pos(1), 0.1F, 0L, 0L, DELAY, 0L, 512);
		assertFalse(never.prune(Long.MAX_VALUE / 2, DELAY, 0L), "réparation à 0 : jamais");
	}

	private static CompoundTag element(long pos, float fraction, long lastHit) {
		CompoundTag tag = new CompoundTag();
		tag.putLong("p", pos);
		tag.putFloat("f", fraction);
		tag.putLong("t", lastHit);
		return tag;
	}
}
