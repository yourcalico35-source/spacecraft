package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.ship.AtmosphericThrusterBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Petit propulseur atmosphérique à empreinte (fiche 07) dans les tests : 1×1×2 cases, dos (case principale) au point de montage,
 * ventilateur s'étendant vers la tuyère : cases {@code montage + k·tuyère}, k de 0 à {@link #length()} − 1. Dans le monde,
 * {@code setBlock} de {@link #state} pose l'autre case ({@code onPlace}) ; dans un stockage de vaisseau, {@link #put} les écrit
 * toutes. Raccourci de {@link FootprintThrusters} pour ce bloc.
 */
public final class AtmoThrusters {
	private AtmoThrusters() {
	}

	public static AtmosphericThrusterBlock block() {
		return (AtmosphericThrusterBlock) ModBlocks.ATMOSPHERIC_THRUSTER;
	}

	/** Profondeur du propulseur (cases), du dos au ventilateur. */
	public static int length() {
		return FootprintThrusters.length(block());
	}

	/** Orientation dont l'avant (sortie du flux) est {@code nozzle} ; haut du modèle en haut, ou au nord pour une tuyère verticale. */
	public static ShapeOrientation orientation(Direction nozzle) {
		return AutoOrientation.of(nozzle, nozzle.getAxis().isVertical() ? Direction.NORTH : Direction.UP);
	}

	/** État du dos (case principale) d'un propulseur dont la tuyère regarde {@code nozzle}. */
	public static BlockState state(Direction nozzle) {
		return block().mainState(orientation(nozzle));
	}

	/** Les cases d'un propulseur monté en {@code mount}. */
	public static List<BlockPos> cells(BlockPos mount, Direction nozzle) {
		return FootprintThrusters.cells(block(), mount, nozzle);
	}

	/** Écrit les cases d'un propulseur monté en {@code mount} dans un stockage de vaisseau. */
	public static void put(ShipBlockStorage storage, BlockPos mount, Direction nozzle) {
		FootprintThrusters.put(storage, block(), mount, nozzle);
	}
}
