package com.spacecraft.ship.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.construction.ConstructionState;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Aller-retour disque (codec NBT) et réseau du stockage de blocs. Nécessite l'amorçage des registres vanilla. */
class ShipBlockStorageTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static ShipBlockStorage sample() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState[] palette = {
			Blocks.IRON_BLOCK.defaultBlockState(),
			Blocks.GLASS.defaultBlockState(),
			Blocks.WOOL.pick(DyeColor.RED).defaultBlockState(),
			Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST),
			Blocks.BARREL.defaultBlockState()
		};
		Random random = new Random(1234);
		// Plusieurs sections, coordonnées négatives comprises.
		for (int i = 0; i < 2000; i++) {
			storage.setBlockState(random.nextInt(60) - 30, random.nextInt(40) - 20, random.nextInt(60) - 30, palette[random.nextInt(palette.length)]);
		}
		CompoundTag data = new CompoundTag();
		data.putString("id", "minecraft:barrel");
		data.putInt("marker", 42);
		storage.setBlockEntityData(new BlockPos(-3, 4, 17), data);
		return storage;
	}

	private static void assertSameBlocks(ShipBlockStorage expected, ShipBlockStorage actual) {
		assertEquals(expected.blockCount(), actual.blockCount());
		expected.forEachBlock((x, y, z, state) -> assertEquals(state, actual.getBlockState(x, y, z), "bloc " + x + "," + y + "," + z));
		actual.forEachBlock((x, y, z, state) -> assertEquals(state, expected.getBlockState(x, y, z)));
		assertEquals(expected.bounds(), actual.bounds());
	}

	@Test
	void countsBoundsAndRemoval() {
		ShipBlockStorage storage = new ShipBlockStorage();
		assertNull(storage.bounds());
		storage.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
		storage.setBlockState(-17, 3, 40, Blocks.GLASS.defaultBlockState());
		assertEquals(2, storage.blockCount());
		assertEquals(new BoundingBox(-17, 0, 0, 0, 3, 40), storage.bounds());
		storage.setBlockState(-17, 3, 40, Blocks.AIR.defaultBlockState());
		assertEquals(1, storage.blockCount());
		assertEquals(1, storage.sectionKeys().size(), "section vide supprimée");
		assertEquals(new BoundingBox(0, 0, 0, 0, 0, 0), storage.bounds());
	}

	@Test
	void diskCodecRoundTrip() {
		ShipBlockStorage storage = sample();
		Tag encoded = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		ShipBlockStorage decoded = ShipBlockStorage.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
		assertSameBlocks(storage, decoded);
		CompoundTag data = decoded.getBlockEntityData(new BlockPos(-3, 4, 17));
		assertNotNull(data);
		assertEquals(42, data.getIntOr("marker", 0));
	}

	@Test
	void networkRoundTripCarriesBlocksOnly() {
		ShipBlockStorage storage = sample();
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		storage.writeBlocks(buf);
		ShipBlockStorage decoded = ShipBlockStorage.readBlocks(buf);
		assertEquals(0, buf.readableBytes());
		assertSameBlocks(storage, decoded);
		assertEquals(0, decoded.blockEntityCount(), "le NBT des block entities ne part jamais au client");
	}

	/**
	 * Taille réseau calculée sans encoder ({@code ShipContentsSync} écarte ainsi un contenu trop gros) : exacte pour des sections à
	 * petite palette, à valeur unique et à palette globale (plus de 256 états).
	 */
	@Test
	void networkSizeMatchesTheEncoding() {
		assertEquals(1L, new ShipBlockStorage().networkSize(), "vide : le nombre de sections seul");
		ShipBlockStorage storage = sample();
		for (int x = 0; x < 16; x++) {
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					storage.setBlockState(112 + x, y, z, Blocks.STONE.defaultBlockState());
				}
			}
		}
		int placed = 0;
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			if (placed == 300) {
				break;
			}
			if (!state.isAir()) {
				storage.setBlockState(208 + (placed & 15), (placed >> 4) & 15, placed >> 8, state);
				placed++;
			}
		}
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		storage.writeBlocks(buf);
		assertEquals(buf.readableBytes(), storage.networkSize());
	}

	/** Nombre de sections borné à la lecture (plans) : refusé au-delà, avant d'allouer une section ; accepté à la borne. */
	@Test
	void networkReadRefusesTooManySections() {
		ShipBlockStorage storage = sample();
		int sections = storage.sectionKeys().size();
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		storage.writeBlocks(buf);
		byte[] bytes = new byte[buf.readableBytes()];
		buf.readBytes(bytes);
		assertThrows(DecoderException.class, () -> ShipBlockStorage.readBlocks(new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes)), sections - 1));
		assertSameBlocks(storage, ShipBlockStorage.readBlocks(new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes)), sections));
	}

	@Test
	void blockEntityDataFollowsItsBlock() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos pos = new BlockPos(2, 3, 4);
		CompoundTag data = new CompoundTag();
		data.putString("id", "minecraft:barrel");
		storage.setBlockState(pos, Blocks.BARREL.defaultBlockState());
		storage.setBlockEntityData(pos, data);

		// Même bloc, autre état (orientation) : le contenu reste.
		storage.setBlockState(pos, Blocks.BARREL.defaultBlockState().setValue(net.minecraft.world.level.block.BarrelBlock.FACING, Direction.UP));
		assertNotNull(storage.getBlockEntityData(pos));
		// Retiré puis reposé : le contenu ne revient pas (pas de duplication).
		storage.setBlockState(pos, Blocks.AIR.defaultBlockState());
		assertNull(storage.getBlockEntityData(pos));
		storage.setBlockState(pos, Blocks.BARREL.defaultBlockState());
		assertNull(storage.getBlockEntityData(pos));

		// Remplacé par un autre bloc à block entity : le NBT de l'ancien est effacé.
		storage.setBlockEntityData(pos, data);
		storage.setBlockState(pos, Blocks.FURNACE.defaultBlockState());
		assertNull(storage.getBlockEntityData(pos));
		assertEquals(0, storage.blockEntityCount());
	}

	@Test
	void lenientDecodeReportsUnreadableSections() {
		ShipBlockStorage storage = sample();
		CompoundTag encoded = (CompoundTag) ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		ShipBlockStorage.DecodeResult intact = ShipBlockStorage.decode(encoded);
		assertTrue(intact.isComplete(), () -> "problèmes inattendus : " + intact.problems());
		assertSameBlocks(storage, intact.storage());

		// Un bloc inconnu dans la palette d'une section : seule cette section est perdue, et elle est signalée.
		CompoundTag corrupted = encoded.copy();
		ListTag sections = corrupted.getListOrEmpty("sections");
		CompoundTag firstStates = sections.getCompoundOrEmpty(0).getCompoundOrEmpty("states");
		CompoundTag entry = firstStates.getListOrEmpty("palette").getCompoundOrEmpty(0);
		entry.putString("Name", "spacecraft:does_not_exist");
		corrupted.putString("future_field", "x");
		ShipBlockStorage.DecodeResult partial = ShipBlockStorage.decode(corrupted);
		assertFalse(partial.isComplete());
		assertEquals(2, partial.problems().size(), () -> "problèmes : " + partial.problems());
		assertTrue(partial.problems().stream().anyMatch(p -> p.startsWith("sections[0]")), () -> "section non signalée : " + partial.problems());
		assertTrue(partial.storage().blockCount() < storage.blockCount());

		// Mauvais type de données : rien n'est lu, et c'est signalé.
		assertFalse(ShipBlockStorage.decode(StringTag.valueOf("abc")).isComplete());
		// Un stockage vide légitime n'est pas un problème.
		assertTrue(ShipBlockStorage.decode(new CompoundTag()).isComplete());
	}

	/** Entrées de construction (P4) : sauvegardées avec les blocs, jamais envoyées au client, effacées si le bloc change. */
	@Test
	void constructionEntriesRoundTripAndFollowTheirBlock() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos a = new BlockPos(1, 2, 3);
		BlockPos b = new BlockPos(-4, 0, 17);
		storage.setBlockState(a, Blocks.IRON_BLOCK.defaultBlockState());
		storage.setBlockState(b, Blocks.GLASS.defaultBlockState());
		storage.setConstructionState(a, new ConstructionState(3, 41.5F));
		storage.setConstructionState(b, new ConstructionState(1, 1.0F));

		CompoundTag encoded = (CompoundTag) ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		ShipBlockStorage.DecodeResult decoded = ShipBlockStorage.decode(encoded);
		assertTrue(decoded.isComplete(), () -> "problèmes inattendus : " + decoded.problems());
		assertEquals(new ConstructionState(3, 41.5F), decoded.storage().getConstructionState(a));
		assertEquals(new ConstructionState(1, 1.0F), decoded.storage().getConstructionState(b));
		assertEquals(2, decoded.storage().constructionCount());

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		storage.writeBlocks(buf);
		assertEquals(0, ShipBlockStorage.readBlocks(buf).constructionCount(), "le client ne reçoit jamais les entrées");

		// Bloc remplacé, ou nouvel état sans palier de construction : l'entrée ne le suit pas.
		storage.setBlockState(a, Blocks.GOLD_BLOCK.defaultBlockState());
		assertNull(storage.getConstructionState(a));
		storage.setBlockState(b, Blocks.AIR.defaultBlockState());
		assertNull(storage.getConstructionState(b));
		assertEquals(0, storage.constructionCount());
	}

	/** Une entrée de construction illisible est signalée (vaisseau figé), les autres sont relues. */
	@Test
	void unreadableConstructionEntryIsReported() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos pos = new BlockPos(0, 0, 0);
		storage.setBlockState(pos, Blocks.IRON_BLOCK.defaultBlockState());
		storage.setConstructionState(pos, new ConstructionState(2, 30.0F));
		CompoundTag encoded = (CompoundTag) ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		CompoundTag broken = new CompoundTag();
		broken.put("pos", BlockPos.CODEC.encodeStart(NbtOps.INSTANCE, new BlockPos(5, 5, 5)).getOrThrow());
		broken.put("m", StringTag.valueOf("deux"));
		encoded.getListOrEmpty("construction").add(broken);
		ShipBlockStorage.DecodeResult decoded = ShipBlockStorage.decode(encoded);
		assertFalse(decoded.isComplete());
		assertEquals(1, decoded.problems().size(), () -> "problèmes : " + decoded.problems());
		assertTrue(decoded.problems().getFirst().startsWith("construction[1] (pos 5, 5, 5)"), () -> "problème : " + decoded.problems());
		assertEquals(new ConstructionState(2, 30.0F), decoded.storage().getConstructionState(pos));
	}

	/**
	 * Usure des blocs vanilla (chantier vanilla-armor) : gardée tant que le bloc reste du même type (un autre état, escalier tourné,
	 * la garde), retirée quand il change ou disparaît ; jamais sur l'air. Le cas d'un bloc constructible (refusé) est vérifié en
	 * GameTest : les blocs du mod ne sont pas enregistrés ici.
	 */
	@Test
	void vanillaWearPurgedWhenBlockChanges() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos stairs = new BlockPos(1, 2, 3);
		BlockPos stone = new BlockPos(-4, 0, 9);
		storage.setBlockState(stairs, Blocks.OAK_STAIRS.defaultBlockState());
		storage.setBlockState(stone, Blocks.STONE.defaultBlockState());
		assertFalse(storage.setVanillaWear(new BlockPos(7, 7, 7), 0.5F), "air : aucune usure");
		assertTrue(storage.setVanillaWear(stairs, 0.4F));
		assertTrue(storage.setVanillaWear(stone, 3.0F));
		assertEquals(1.0F, storage.getVanillaWear(stone), 1.0e-6F, "plafonnée à 1");
		assertEquals(2, storage.vanillaWearCount());
		storage.setBlockState(stairs, Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST));
		assertEquals(0.4F, storage.getVanillaWear(stairs), 1.0e-6F, "autre état du même bloc : usure gardée");
		storage.setBlockState(stairs, Blocks.SPRUCE_STAIRS.defaultBlockState());
		assertEquals(0.0F, storage.getVanillaWear(stairs), "autre bloc : usure retirée");
		storage.setBlockState(stone, Blocks.AIR.defaultBlockState());
		assertEquals(0.0F, storage.getVanillaWear(stone), "bloc retiré : usure retirée");
		assertEquals(0, storage.vanillaWearCount());
		storage.setBlockState(stone, Blocks.STONE.defaultBlockState());
		assertEquals(0.0F, storage.getVanillaWear(stone), "bloc reposé : neuf");
		assertTrue(storage.setVanillaWear(stone, 0.2F));
		assertFalse(storage.setVanillaWear(stone, 0.0F), "usure nulle : retirée");
		assertFalse(storage.setVanillaWear(stone, Float.NaN));
		assertEquals(0, storage.vanillaWearCount());
	}

	/** L'usure n'entre ni dans le codec du stockage ni dans le réseau : elle est sauvegardée à part par le vaisseau. */
	@Test
	void codecIgnoresVanillaWear() {
		ShipBlockStorage storage = sample();
		BlockPos worn = new BlockPos(30, 30, 30);
		storage.setBlockState(worn, Blocks.STONE.defaultBlockState());
		assertTrue(storage.setVanillaWear(worn, 0.5F));
		Tag encoded = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow();
		ShipBlockStorage decoded = ShipBlockStorage.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
		assertSameBlocks(storage, decoded);
		assertEquals(0, decoded.vanillaWearCount(), "pas dans le codec");
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		storage.writeBlocks(buf);
		ShipBlockStorage received = ShipBlockStorage.readBlocks(buf);
		assertEquals(0, buf.readableBytes());
		assertEquals(0, received.vanillaWearCount(), "pas sur le réseau");
		ShipBlockStorage plain = sample();
		plain.setBlockState(worn, Blocks.STONE.defaultBlockState());
		assertEquals(ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, plain).getOrThrow(), encoded, "codage identique sans usure");
	}
}
