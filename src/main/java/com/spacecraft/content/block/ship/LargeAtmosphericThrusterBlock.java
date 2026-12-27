package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Grand propulseur atmosphérique (fiche 07b, modèle retourné) : la turbosoufflante du petit, dessinée à sa taille (2 de large × 2 de haut
 * × 4 de long), ventilateur de 12 pales. Hélice dans la case arrière, contre la coque ; flamme blanche par la tuyère, à l'avant. Dix fois la poussée du petit (comme dans SE). Bouche et hélice tournante à bord d'un vaisseau :
 * {@link ThrusterVisuals#LARGE_ATMOSPHERIC}. Règles communes : {@link FootprintThrusterBlock}.
 */
public class LargeAtmosphericThrusterBlock extends FootprintThrusterBlock {
	public static final MapCodec<LargeAtmosphericThrusterBlock> CODEC = simpleCodec(LargeAtmosphericThrusterBlock::new);

	public LargeAtmosphericThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.LARGE_ATMOSPHERIC_THRUSTER, ThrusterType.ATMOSPHERIC, BlockDefinitions.LARGE_ATMOSPHERIC_THRUSTER,
			ThrusterVisuals.LARGE_ATMOSPHERIC);
	}

	@Override
	protected MapCodec<LargeAtmosphericThrusterBlock> codec() {
		return CODEC;
	}
}
