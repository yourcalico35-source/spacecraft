package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;

/**
 * Propulseur ionique (fiche 08) : 1×1×2 cases en relief, le gros ionique en petit ; nacelle claire à facettes, tuyère ronde
 * chromée au fond lumineux (grille d'émission à 4,5 px) dans la case avant, bride et dos de montage (case principale). Pas de port :
 * un propulseur ionique n'est relié qu'au réseau électrique, jamais aux convoyeurs (comme dans SE). Panache :
 * {@link ThrusterVisuals#SMALL_ION}. Règles communes : {@link FootprintThrusterBlock}.
 */
public class IonThrusterBlock extends FootprintThrusterBlock {
	public static final MapCodec<IonThrusterBlock> CODEC = simpleCodec(IonThrusterBlock::new);

	public IonThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.ION_THRUSTER, ThrusterType.ION, ThrusterVisuals.SMALL_ION);
	}

	@Override
	protected MapCodec<IonThrusterBlock> codec() {
		return CODEC;
	}
}
