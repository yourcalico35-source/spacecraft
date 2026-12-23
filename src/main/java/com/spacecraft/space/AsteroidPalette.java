package com.spacecraft.space;

import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.space.AsteroidMaterial.Ore;
import com.spacecraft.space.AsteroidMaterial.Rock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Codes matériau du champ d'astéroïdes vers les états de bloc. Table construite une fois, au premier
 * remplissage (l'initialisation de classe de la JVM est sûre entre threads), puis seulement lue.
 */
final class AsteroidPalette {
	private static final BlockState[] STATES = build();

	private AsteroidPalette() {
	}

	static BlockState state(int code) {
		return STATES[code];
	}

	private static BlockState[] build() {
		BlockState[] states = new BlockState[AsteroidMaterial.CODE_COUNT];
		states[AsteroidMaterial.EMPTY] = Blocks.AIR.defaultBlockState();
		for (Rock rock : Rock.values()) {
			states[rock.code()] = rockBlock(rock).defaultBlockState();
		}
		for (Ore ore : Ore.values()) {
			states[ore.code(false)] = oreBlock(ore, false).defaultBlockState();
			states[ore.code(true)] = oreBlock(ore, true).defaultBlockState();
		}
		return states;
	}

	private static Block rockBlock(Rock rock) {
		return switch (rock) {
			case STONE -> Blocks.STONE;
			case ANDESITE -> Blocks.ANDESITE;
			case CALCITE -> Blocks.CALCITE;
			case DEEPSLATE -> Blocks.DEEPSLATE;
			case TUFF -> Blocks.TUFF;
			case BASALT -> Blocks.BASALT;
			case SMOOTH_BASALT -> Blocks.SMOOTH_BASALT;
			case BLACKSTONE -> Blocks.BLACKSTONE;
			case PACKED_ICE -> Blocks.PACKED_ICE;
			case BLUE_ICE -> Blocks.BLUE_ICE;
		};
	}

	private static Block oreBlock(Ore ore, boolean deep) {
		OreType modOre = ore.modOre();
		if (modOre != null) {
			return deep ? ModBlocks.deepslateOre(modOre) : ModBlocks.ore(modOre);
		}
		return switch (ore) {
			case IRON -> deep ? Blocks.DEEPSLATE_IRON_ORE : Blocks.IRON_ORE;
			case GOLD -> deep ? Blocks.DEEPSLATE_GOLD_ORE : Blocks.GOLD_ORE;
			default -> throw new IllegalStateException("Minerai sans bloc : " + ore);
		};
	}
}
