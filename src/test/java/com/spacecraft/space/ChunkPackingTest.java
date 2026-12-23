package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.CrudeIncrementalIntIdentityHashBiMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.Strategy;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Raccourci M15 ({@link ChunkPacking#singleValue}) : pour un conteneur à valeur unique, mêmes données emballées que
 * {@code PalettedContainer#pack} vanilla (les mixins ne sont pas chargés sous JUnit : {@code pack} y est le chemin vanilla).
 */
class ChunkPackingTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void singleValueBlocksMatchVanilla() {
		Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
		for (BlockState state : List.of(Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(), Blocks.PACKED_ICE.defaultBlockState())) {
			PalettedContainer<BlockState> container = new PalettedContainer<>(state, strategy);
			assertSame(container.pack(strategy), ChunkPacking.singleValue(new SingleValuePalette<>(List.of(state))));
		}
	}

	@Test
	void singleValueBiomesMatchVanilla() {
		CrudeIncrementalIntIdentityHashBiMap<String> biomes = CrudeIncrementalIntIdentityHashBiMap.create(4);
		for (String biome : List.of("plains", "space", "ocean")) {
			biomes.add(biome);
		}
		Strategy<String> strategy = Strategy.createForBiomes(biomes);
		PalettedContainer<String> container = new PalettedContainer<>("space", strategy);
		assertSame(container.pack(strategy), ChunkPacking.singleValue(new SingleValuePalette<>(List.of("space"))));
	}

	@Test
	void multiValueContainersStayOnTheVanillaPath() {
		// Témoin : un conteneur redevenu uniforme après un second état garde un stockage de 1 bit ; M15 ne le touche pas, et
		// vanilla l'emballe en valeur unique (palette réduite) : mêmes données que le raccourci.
		Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
		PalettedContainer<BlockState> container = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy);
		container.set(0, 0, 0, Blocks.STONE.defaultBlockState());
		container.set(0, 0, 0, Blocks.AIR.defaultBlockState());
		assertSame(container.pack(strategy), ChunkPacking.singleValue(new SingleValuePalette<>(List.of(Blocks.AIR.defaultBlockState()))));
	}

	private static <T> void assertSame(PalettedContainerRO.PackedData<T> vanilla, PalettedContainerRO.PackedData<T> shortcut) {
		assertEquals(vanilla.paletteEntries(), shortcut.paletteEntries());
		assertEquals(vanilla.bitsPerEntry(), shortcut.bitsPerEntry());
		assertTrue(vanilla.storage().isEmpty() && shortcut.storage().isEmpty(), "pas de tableau de données pour une valeur unique");
	}
}
