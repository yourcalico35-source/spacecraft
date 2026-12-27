package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;

/**
 * Propulseur atmosphérique (fiche 07, modèle retourné le 2026-11-11) : turbosoufflante de 1×1×2 cases en relief (nacelle ronde, lèvre,
 * ventilateur de 8 pales, tuyère annulaire). Hélice dans la case arrière, contre la coque ; flamme blanche par la tuyère, à l'avant
 * (THRUSTER_DAMAGE_DESIGN §4.5, en atmosphère seulement). Case principale = la case arrière (0, 0, 1) : block entity et entrée de
 * construction. Pas de port (un propulseur atmosphérique n'est pas un bloc de convoyeur). Bouche et hélice tournante à bord d'un
 * vaisseau : {@link ThrusterVisuals#SMALL_ATMOSPHERIC}. Règles communes : {@link FootprintThrusterBlock}.
 */
public class AtmosphericThrusterBlock extends FootprintThrusterBlock {
	public static final MapCodec<AtmosphericThrusterBlock> CODEC = simpleCodec(AtmosphericThrusterBlock::new);

	public AtmosphericThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.ATMOSPHERIC_THRUSTER, ThrusterType.ATMOSPHERIC, ThrusterVisuals.SMALL_ATMOSPHERIC);
	}

	@Override
	protected MapCodec<AtmosphericThrusterBlock> codec() {
		return CODEC;
	}
}
