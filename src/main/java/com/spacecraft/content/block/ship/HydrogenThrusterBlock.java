package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.grid.conveyor.ConveyorConnectable;

/**
 * Propulseur à hydrogène (fiche 09) : bloc à empreinte de 1×1×2 en relief (24 orientations, pose {@code FACE_OUT}), cloche à l'avant
 * (sortie de la poussée), case principale au fond. Relié aux convoyeurs par ses seuls ports, tous sur la case du fond
 * ({@code MultiCellSpecs.HYDROGEN_THRUSTER} : dos et quatre flancs, jamais la tuyère), pour puiser l'H2 des réservoirs du vaisseau.
 * Il n'est pas volatil : comme dans SE, seuls les réservoirs d'hydrogène et les armes à missiles explosent
 * ({@code CrashBlasts#blastRadius}). Panache : {@link ThrusterVisuals#SMALL_HYDROGEN}. Règles communes : {@link FootprintThrusterBlock}.
 */
public class HydrogenThrusterBlock extends FootprintThrusterBlock implements ConveyorConnectable {
	public static final MapCodec<HydrogenThrusterBlock> CODEC = simpleCodec(HydrogenThrusterBlock::new);

	public HydrogenThrusterBlock(Properties properties) {
		super(properties, MultiCellSpecs.HYDROGEN_THRUSTER, ThrusterType.HYDROGEN, ThrusterVisuals.SMALL_HYDROGEN);
	}

	@Override
	protected MapCodec<HydrogenThrusterBlock> codec() {
		return CODEC;
	}
}
