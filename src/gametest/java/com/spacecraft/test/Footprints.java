package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Blocs à empreinte de toutes tailles dans les tests (généralise {@code FootprintThrusters#put} et {@code MultiCellGameTests#place}) :
 * un bloc est désigné par sa case principale {@code main} (position de la grille) et son orientation. Dans le monde, {@link #place}
 * pose la case principale ({@code mainState(orientation)} au palier voulu) et {@code onPlace} pose les autres cases ; dans un stockage
 * de vaisseau (aucun {@code onPlace}), {@link #put} les écrit toutes. Les cases et leurs faces se désignent dans le repère du modèle
 * ({@link #cell}, {@link #outside} : la case voisine d'une face, celle d'un port).
 */
public final class Footprints {
	private Footprints() {
	}

	public static FootprintEntityBlock block(Block block) {
		if (!(block instanceof FootprintEntityBlock footprint)) {
			throw new IllegalArgumentException("pas un bloc à empreinte : " + block);
		}
		return footprint;
	}

	public static Footprint footprint(Block block) {
		return block(block).spec().footprint();
	}

	/** État de la case principale d'orientation {@code orientation} au palier {@code stage}. */
	public static BlockState mainState(Block block, ShapeOrientation orientation, BuildStage stage) {
		return block(block).mainState(orientation).setValue(BuildStage.PROPERTY, stage);
	}

	/** Pose le bloc complet ({@link #place(GameTestHelper, Block, BlockPos, ShapeOrientation, BuildStage)}). */
	public static void place(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation) {
		place(helper, block, main, orientation, BuildStage.COMPLETE);
	}

	/**
	 * Monde : pose la case principale (relative) au palier {@code stage} ; {@code onPlace} pose les autres cases au même palier.
	 * Échoue si une case manque ensuite (case occupée, scène trop serrée) : le test se trompe alors de disposition.
	 */
	public static void place(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, BuildStage stage) {
		helper.setBlock(main, mainState(block, orientation, stage));
		assertWhole(helper, block, main, orientation, stage);
	}

	/** Le bloc entier est là : chaque case à sa place (même bloc, même orientation, bon indice) et au palier {@code stage}. */
	public static void assertWhole(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, BuildStage stage) {
		FootprintEntityBlock footprintBlock = block(block);
		Footprint footprint = footprint(block);
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos cell = footprint.cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(footprintBlock.isCell(state, orientation, part) && BuildStage.of(state) == stage, block + " " + orientation.getSerializedName()
				+ " en " + main.toShortString() + " : case " + part + " en " + cell.toShortString() + " = " + state);
		}
	}

	/** Écrit le bloc complet dans un stockage de vaisseau ({@link #put(ShipBlockStorage, Block, BlockPos, ShapeOrientation, BuildStage)}). */
	public static void put(ShipBlockStorage storage, Block block, BlockPos main, ShapeOrientation orientation) {
		put(storage, block, main, orientation, BuildStage.COMPLETE);
	}

	/** Écrit toutes les cases d'un bloc de case principale {@code main} (position locale) dans un stockage de vaisseau. */
	public static void put(ShipBlockStorage storage, Block block, BlockPos main, ShapeOrientation orientation, BuildStage stage) {
		BlockState state = mainState(block, orientation, stage);
		storage.setBlockState(main, state);
		for (MultiCellBlock.Cell cell : block(block).secondaryCells(state, main)) {
			storage.setBlockState(cell.pos(), cell.state());
		}
	}

	/** Toutes les cases (ordre des indices) d'un bloc de case principale {@code main}. */
	public static List<BlockPos> cells(Block block, BlockPos main, ShapeOrientation orientation) {
		Footprint footprint = footprint(block);
		List<BlockPos> cells = new ArrayList<>(footprint.parts());
		for (int part = 0; part < footprint.parts(); part++) {
			cells.add(footprint.cell(main, orientation, part));
		}
		return cells;
	}

	/** Position de la case {@code (x, y, z)} du modèle d'un bloc de case principale {@code main}. */
	public static BlockPos cell(Block block, BlockPos main, ShapeOrientation orientation, int x, int y, int z) {
		Footprint footprint = footprint(block);
		return footprint.cell(main, orientation, footprint.part(x, y, z));
	}

	/**
	 * Case voisine (hors du bloc) de la face {@code modelFace} (repère du modèle) de la case {@code (x, y, z)} : là où se pose un tube,
	 * un réservoir ou un cargo contre un port.
	 */
	public static BlockPos outside(Block block, BlockPos main, ShapeOrientation orientation, int x, int y, int z, Direction modelFace) {
		return cell(block, main, orientation, x, y, z).relative(orientation.rotation().apply(modelFace));
	}

	/** Case principale d'un bloc d'orientation {@code orientation} dont la boîte des cases commence en {@code min}. */
	public static BlockPos mainAt(Block block, BlockPos min, ShapeOrientation orientation) {
		int[] box = footprint(block).bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}
}
