package com.spacecraft.grid.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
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

/** Codecs de l'état de construction : entrée seule (NBT, réseau) et carte d'un chunk (lecture tolérante). */
class ChunkConstructionCodecTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void stateRoundTripsThroughNbtAndNetwork() {
		ConstructionState state = new ConstructionState(7, 431.25F);
		Tag tag = ConstructionState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
		assertEquals(state, ConstructionState.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow());
		ByteBuf buf = Unpooled.buffer();
		ConstructionState.STREAM_CODEC.encode(buf, state);
		assertEquals(state, ConstructionState.STREAM_CODEC.decode(buf));
	}

	@Test
	void chunkMapRoundTrips() {
		ChunkConstruction map = new ChunkConstruction();
		BlockPos a = new BlockPos(-3, 70, 1_000_017);
		BlockPos b = new BlockPos(12, -60, 5);
		assertTrue(map.put(a.asLong(), new ConstructionState(1, 1.0F)));
		assertTrue(map.put(b.asLong(), new ConstructionState(5, 75.5F)));
		Tag tag = ChunkConstruction.CODEC.encodeStart(NbtOps.INSTANCE, map).getOrThrow();
		ChunkConstruction copy = ChunkConstruction.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(2, copy.size());
		assertEquals(new ConstructionState(1, 1.0F), copy.get(a.asLong()));
		assertEquals(new ConstructionState(5, 75.5F), copy.get(b.asLong()));
	}

	@Test
	void putReportsChangesAndRemovals() {
		ChunkConstruction map = new ChunkConstruction();
		long pos = BlockPos.asLong(1, 2, 3);
		assertTrue(map.put(pos, new ConstructionState(2, 30.0F)));
		assertTrue(!map.put(pos, new ConstructionState(2, 30.0F)), "même valeur : rien ne change");
		assertTrue(map.put(pos, null));
		assertTrue(map.isEmpty());
		assertTrue(!map.put(pos, null));
	}

	/** Un élément illisible est ignoré, les autres sont gardés. */
	@Test
	void unreadableElementsAreSkipped() {
		ChunkConstruction map = new ChunkConstruction();
		map.put(BlockPos.asLong(1, 2, 3), new ConstructionState(3, 40.0F));
		ListTag list = (ListTag) ChunkConstruction.CODEC.encodeStart(NbtOps.INSTANCE, map).getOrThrow();
		CompoundTag broken = new CompoundTag();
		broken.putLong("p", BlockPos.asLong(4, 5, 6));
		broken.put("m", StringTag.valueOf("trois"));
		list.add(broken);
		ChunkConstruction copy = ChunkConstruction.CODEC.parse(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(1, copy.size());
		assertEquals(new ConstructionState(3, 40.0F), copy.get(BlockPos.asLong(1, 2, 3)));
		assertNull(copy.get(BlockPos.asLong(4, 5, 6)));
	}
}
