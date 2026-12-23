package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.conveyor.ConveyorConnectable;

/**
 * Gros propulseur à hydrogène (fiche 09b) : 4 de large × 3 de haut × 4 de long, grande cloche à l'avant (sortie de la poussée), case
 * principale en bas au fond. Comme le petit, relié aux convoyeurs par ses seuls ports, tous sur la tranche du fond
 * ({@code MultiCellSpecs.LARGE_HYDROGEN_THRUSTER} : dos, dessous, deux flancs et dessus, jamais la tuyère), et pas volatil. Poussée
 * et masse propres ({@code BlockDefinitions.LARGE_HYDROGEN_THRUSTER}, valeurs proposées d'après SE) ; il brûle l'H2 en proportion de
 * sa poussée ({@code BlockDefinitions#hydrogenFlow}). Panache : {@link ThrusterVisuals#LARGE_HYDROGEN}. Règles communes :
 * {@link FootprintThrusterBlock}.
 */
public class LargeHydrogenThrusterBlock extends FootprintThrusterBlock implements ConveyorConnectable {
	public static final MapCodec<LargeHydrogenThrusterBlock> CODEC = simpleCodec(LargeHydrogenThrusterBlock::new);

	public LargeHydrogenThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.LARGE_HYDROGEN_THRUSTER, ThrusterType.HYDROGEN, BlockDefinitions.LARGE_HYDROGEN_THRUSTER,
			ThrusterVisuals.LARGE_HYDROGEN);
	}

	@Override
	protected MapCodec<LargeHydrogenThrusterBlock> codec() {
		return CODEC;
	}
}
