package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Gros propulseur ionique (fiche 08b) : 3 de large × 2 de haut × 4 de long, grande tuyère ronde au fond lumineux, carter riveté,
 * arceaux cuivre massifs, radiateurs à ailettes, faisceaux de câbles, échelle et bandes de danger. Dix fois la poussée du petit
 * (comme dans SE). Panache : {@link ThrusterVisuals#LARGE_ION}. Règles communes : {@link FootprintThrusterBlock}.
 */
public class LargeIonThrusterBlock extends FootprintThrusterBlock {
	public static final MapCodec<LargeIonThrusterBlock> CODEC = simpleCodec(LargeIonThrusterBlock::new);

	public LargeIonThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.LARGE_ION_THRUSTER, ThrusterType.ION, BlockDefinitions.LARGE_ION_THRUSTER, ThrusterVisuals.LARGE_ION);
	}

	@Override
	protected MapCodec<LargeIonThrusterBlock> codec() {
		return CODEC;
	}
}
