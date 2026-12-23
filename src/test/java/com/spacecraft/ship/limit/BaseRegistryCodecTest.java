package com.spacecraft.ship.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Registre des bases ({@link BaseRegistry}) : il survit à un rechargement du monde (aller-retour du codec de la
 * {@code SavedData}), une base abîmée ne coûte qu'elle-même, et les index (par propriétaire, par chunk) se reconstruisent.
 */
class BaseRegistryCodecTest {
	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Tag encode(BaseRegistry registry) {
		return BaseRegistry.CODEC.encodeStart(NbtOps.INSTANCE, registry).getOrThrow();
	}

	private static BaseRegistry decode(Tag tag) {
		return BaseRegistry.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
	}

	private static LongSet chunks(long... values) {
		return new LongOpenHashSet(values);
	}

	private static CompoundTag base(long id, long chunk, UUID owner) {
		CompoundTag tag = new CompoundTag();
		tag.putLong("id", id);
		tag.putString("dimension", "minecraft:overworld");
		tag.put("anchor", new IntArrayTag(new int[] {1, 64, 2}));
		tag.put("chunks", new LongArrayTag(new long[] {chunk}));
		tag.put("owner", UUIDUtil.CODEC.encodeStart(NbtOps.INSTANCE, owner).getOrThrow());
		tag.putInt("functional", 2);
		return tag;
	}

	@Test
	void basesSurviveAReload() {
		BaseRegistry registry = new BaseRegistry();
		registry.activate();
		long a = ChunkPos.pack(0, 0);
		long b = ChunkPos.pack(1, 0);
		long owned = registry.create(Level.OVERWORLD, new BlockPos(3, 70, -4), chunks(a, b), Optional.of(OWNER), 5, false);
		long nether = registry.create(Level.NETHER, new BlockPos(-100, 40, 7), chunks(ChunkPos.pack(-7, 0)), Optional.empty(), 1, false);
		assertTrue(registry.isDirty(), "changement noté pour la sauvegarde");

		BaseRegistry again = decode(encode(registry));
		assertTrue(again.active());
		assertEquals(2, again.size());
		assertEquals(registry.get(owned), again.get(owned));
		assertEquals(registry.get(nether), again.get(nether));
		assertEquals(List.of(again.get(owned)), again.ownedBy(OWNER), "index par propriétaire reconstruit");
		assertEquals(1, again.countOf(OWNER));
		assertEquals(chunks(owned), again.idsIn(Level.OVERWORLD, chunks(b)), "index par chunk reconstruit");
		assertTrue(again.idsIn(Level.NETHER, chunks(a)).isEmpty(), "par dimension");
		long next = again.create(Level.OVERWORLD, BlockPos.ZERO, chunks(a), Optional.of(OTHER), 1, false);
		assertTrue(next > nether, "identifiants jamais réutilisés : " + next);
	}

	/** Base d'un seul bloc (2026-12-23) : gardée au registre, faux par défaut dans un registre écrit avant ce champ. */
	@Test
	void singleBlockFlagSurvivesAReload() {
		BaseRegistry registry = new BaseRegistry();
		registry.activate();
		long id = registry.create(Level.OVERWORLD, new BlockPos(3, 70, -4), chunks(ChunkPos.pack(0, 0)), Optional.of(OWNER), 1, true);
		assertTrue(decode(encode(registry)).get(id).single());
		CompoundTag root = new CompoundTag();
		ListTag list = new ListTag();
		list.add(base(3, ChunkPos.pack(0, 0), OWNER));
		root.put("bases", list);
		assertFalse(decode(root).get(3).single(), "registre d'avant : comptée jusqu'à la prochaine observation");
	}

	@Test
	void damagedBaseIsDroppedAlone() {
		CompoundTag broken = base(4, ChunkPos.pack(0, 0), OWNER);
		broken.putString("anchor", "pas une position");
		CompoundTag kept = base(9, ChunkPos.pack(2, 2), OWNER);
		kept.putString("owner", "pas un UUID");
		kept.putInt("functional", -3);
		ListTag list = new ListTag();
		list.add(broken);
		list.add(kept);
		CompoundTag root = new CompoundTag();
		root.putLong("next_id", 2L);
		root.putBoolean("active", true);
		root.put("bases", list);

		BaseRegistry registry = decode(root);
		assertNull(registry.get(4), "base illisible ignorée");
		BaseRegistry.Base base = registry.get(9);
		assertEquals(Optional.empty(), base.owner(), "propriétaire illisible : aucun, la base est gardée");
		assertEquals(0, base.functional(), "nombre illisible : 0");
		long created = registry.create(Level.OVERWORLD, BlockPos.ZERO, chunks(), Optional.empty(), 1, false);
		assertEquals(10L, created, "next_id corrigé au-delà du plus grand identifiant");
	}

	@Test
	void duplicateIdKeepsTheFirst() {
		ListTag list = new ListTag();
		list.add(base(3, ChunkPos.pack(0, 0), OWNER));
		list.add(base(3, ChunkPos.pack(5, 5), OTHER));
		CompoundTag root = new CompoundTag();
		root.put("bases", list);

		BaseRegistry registry = decode(root);
		assertEquals(1, registry.size());
		assertEquals(Optional.of(OWNER), registry.get(3).owner());
		assertTrue(registry.ownedBy(OTHER).isEmpty(), "la seconde n'est pas indexée");
		assertFalse(registry.active(), "sans drapeau : inactif");
	}

	@Test
	void putAndRemoveKeepTheIndexes() {
		BaseRegistry registry = new BaseRegistry();
		long a = ChunkPos.pack(0, 0);
		long b = ChunkPos.pack(0, 1);
		long id = registry.create(Level.OVERWORLD, BlockPos.ZERO, chunks(a), Optional.of(OWNER), 1, false);
		registry.put(new BaseRegistry.Base(id, Level.OVERWORLD, BlockPos.ZERO, chunks(b), Optional.of(OTHER), 2, false));
		assertTrue(registry.ownedBy(OWNER).isEmpty());
		assertEquals(1, registry.countOf(OTHER));
		assertTrue(registry.idsIn(Level.OVERWORLD, chunks(a)).isEmpty());
		assertEquals(chunks(id), registry.idsIn(Level.OVERWORLD, chunks(b)));
		assertEquals(id, registry.remove(id).id());
		assertEquals(0, registry.countOf(OTHER));
		assertTrue(registry.idsIn(Level.OVERWORLD, chunks(b)).isEmpty());
		assertNull(registry.remove(id));
	}

	@Test
	void inactiveRegistryStaysClean() {
		BaseRegistry registry = new BaseRegistry();
		assertFalse(registry.isDirty(), "créé : rien à écrire");
		registry.create(Level.OVERWORLD, BlockPos.ZERO, chunks(), Optional.of(OWNER), 1, false);
		assertFalse(registry.isDirty(), "inactif : jamais écrit");
		registry.activate();
		assertTrue(registry.isDirty(), "démarré : écrit");
	}

	/**
	 * Revue 3, n1 : au démarrage, les bases d'une dimension absente (mod retiré, ou monde créé en cours de partie par un autre mod)
	 * sont seulement comptées pour le journal : rien n'est retiré, elles gardent leur identifiant.
	 */
	@Test
	void basesOfAnAbsentDimensionAreOnlyReported() {
		BaseRegistry registry = new BaseRegistry();
		registry.activate();
		ResourceKey<Level> absent = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("multimonde", "lune"));
		long kept = registry.create(Level.OVERWORLD, new BlockPos(1, 64, 1), chunks(ChunkPos.pack(0, 0)), Optional.of(OWNER), 1, false);
		long first = registry.create(absent, new BlockPos(1, 64, 1), chunks(ChunkPos.pack(0, 0)), Optional.of(OWNER), 1, false);
		long second = registry.create(absent, new BlockPos(40, 64, 1), chunks(ChunkPos.pack(2, 0)), Optional.empty(), 2, false);
		registry.setDirty(false);
		assertEquals(Map.of(absent, 2), registry.countOutside(Set.of(Level.OVERWORLD, Level.NETHER, Level.END)));
		assertEquals(List.of(kept, first, second), registry.bases().stream().map(BaseRegistry.Base::id).sorted().toList(), "rien retiré");
		assertEquals(2, registry.countOf(OWNER), "toujours comptées");
		assertEquals(Set.of(first, second), Set.copyOf(registry.idsIn(absent, chunks(ChunkPos.pack(0, 0), ChunkPos.pack(2, 0)))),
			"index gardé : retrouvées sous le même identifiant quand la dimension se charge");
		assertFalse(registry.isDirty(), "rien à sauvegarder");
		assertEquals(Map.of(), registry.countOutside(Set.of(Level.OVERWORLD, absent)), "dimension présente : rien à signaler");
	}
}
