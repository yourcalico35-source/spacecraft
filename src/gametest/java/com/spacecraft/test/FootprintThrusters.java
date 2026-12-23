package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintPlacement;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Propulseurs à empreinte (fiches 07 à 09) dans les tests, de toutes tailles (petits 1×1×2, grand atmosphérique 2×2×4, gros ionique
 * 3×2×4, gros hydrogène 4×3×4). Un propulseur est désigné par sa case principale ({@code main}, au dos) et la direction de sa tuyère.
 * Pour le monter contre une coque comme le fait l'outil (pose {@code FACE_OUT}, dos contre la face), {@link #mainAgainst} résout la
 * case principale par {@link FootprintPlacement} ; pour un petit, c'est la case visée elle-même. Dans le monde, {@code setBlock} de
 * {@link #state} en {@code main} pose les autres cases ({@code onPlace}) ; dans un stockage de vaisseau, {@link #put} les écrit toutes.
 */
public final class FootprintThrusters {
	private FootprintThrusters() {
	}

	public static FootprintThrusterBlock block(Block block) {
		return (FootprintThrusterBlock) block;
	}

	public static Footprint footprint(Block block) {
		return block(block).spec().footprint();
	}

	/** Profondeur du propulseur (cases de l'avant au dos). */
	public static int length(Block block) {
		return footprint(block).sizeZ();
	}

	/** Orientation dont l'avant (sortie de la poussée) est {@code nozzle} ; haut du modèle en haut, ou au nord pour une tuyère verticale. */
	public static ShapeOrientation orientation(Direction nozzle) {
		return AtmoThrusters.orientation(nozzle);
	}

	/** État de la case principale d'un propulseur dont la tuyère regarde {@code nozzle}. */
	public static BlockState state(Block block, Direction nozzle) {
		return block(block).mainState(orientation(nozzle));
	}

	/**
	 * Case principale d'un propulseur monté dos contre la face {@code nozzle} d'un bloc de coque, sa tuyère dans cette direction :
	 * {@code target} est la case libre devant la face (comme l'outil, {@link FootprintPlacement#solve}).
	 */
	public static BlockPos mainAgainst(Block block, BlockPos target, Direction nozzle) {
		return FootprintPlacement.solve(footprint(block), orientation(nozzle), target, nozzle).main();
	}

	/** Toutes les cases d'un propulseur de case principale {@code main} dont la tuyère regarde {@code nozzle}. */
	public static List<BlockPos> cells(Block block, BlockPos main, Direction nozzle) {
		Footprint footprint = footprint(block);
		ShapeOrientation orientation = orientation(nozzle);
		List<BlockPos> cells = new ArrayList<>(footprint.parts());
		for (int part = 0; part < footprint.parts(); part++) {
			cells.add(footprint.cell(main, orientation, part));
		}
		return cells;
	}

	/** Écrit toutes les cases d'un propulseur de case principale {@code main} dans un stockage de vaisseau. */
	public static void put(ShipBlockStorage storage, Block block, BlockPos main, Direction nozzle) {
		BlockState state = state(block, nozzle);
		storage.setBlockState(main, state);
		for (MultiCellBlock.Cell cell : block(block).secondaryCells(state, main)) {
			storage.setBlockState(cell.pos(), cell.state());
		}
	}
}
