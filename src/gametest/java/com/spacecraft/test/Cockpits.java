package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Postes de pilotage dans les tests (COCKPIT_L_DESIGN, lot 3) : le poste est un bloc à empreinte de 6 cases (1 × 2 × 3), désigné par
 * son siège (case principale) et la direction où regarde le pilote, haut en haut ({@code AutoOrientation.of(avant, UP)}, l'ancien
 * {@code facing}). Le bloc occupe le siège, le nez devant lui, la verrière au-dessus du siège, le pare-brise au-dessus du nez et la
 * masse arrière derrière le siège, sur deux cases de haut.
 *
 * <p>Monde : {@link #place} pose le siège, {@code onPlace} pose les autres cases. Stockage de vaisseau : {@link #put} écrit les 6.
 * Commandes : {@link #setblock} donne l'état à passer à {@code /setblock} (siège, orientation).
 */
public final class Cockpits {
	private Cockpits() {
	}

	/** Orientation d'un poste dont le pilote regarde vers {@code front} (horizontale), haut en haut. */
	public static ShapeOrientation orientation(Direction front) {
		return AutoOrientation.of(front, Direction.UP);
	}

	/** État du siège (case principale) d'un poste regardant vers {@code front}. */
	public static BlockState state(Direction front) {
		return Footprints.block(ModBlocks.COCKPIT).mainState(orientation(front));
	}

	/** Monde (position relative) : pose le poste entier, siège en {@code seat} ; échoue s'il manque une case. */
	public static void place(GameTestHelper helper, BlockPos seat, Direction front) {
		Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation(front));
	}

	/** Monde (position absolue) : pose le siège ({@code onPlace} pose les autres cases). */
	public static void place(ServerLevel level, BlockPos seat, Direction front) {
		level.setBlock(seat, state(front), Block.UPDATE_ALL);
	}

	/**
	 * Stockage de vaisseau : écrit les 6 cases du poste de siège {@code seat} (position locale). Échoue si une case est déjà prise :
	 * le poste écraserait un bloc du test (nez devant le siège, verrière au-dessus, masse arrière derrière), dont la disposition est
	 * alors à revoir.
	 */
	public static void put(ShipBlockStorage storage, BlockPos seat, Direction front) {
		for (BlockPos cell : cells(seat, front)) {
			if (!storage.getBlockState(cell).isAir()) {
				throw new IllegalStateException("poste de pilotage en " + seat.toShortString() + " vers " + front + " : case " + cell.toShortString()
					+ " déjà prise par " + storage.getBlockState(cell));
			}
		}
		Footprints.put(storage, ModBlocks.COCKPIT, seat, orientation(front));
	}

	/**
	 * Stockage de vaisseau : écrit les 6 cases du poste de siège {@code seat} à la place des blocs qui s'y trouvent (poste noyé dans
	 * un pavé plein, comme l'ancien poste d'une case qui remplaçait le bloc du centre).
	 */
	public static void replace(ShipBlockStorage storage, BlockPos seat, Direction front) {
		Footprints.put(storage, ModBlocks.COCKPIT, seat, orientation(front));
	}

	/** États des 6 cases du poste de siège {@code seat}, le siège d'abord (pour les tests qui écrivent un stockage d'une table). */
	public static Map<BlockPos, BlockState> states(BlockPos seat, Direction front) {
		BlockState main = state(front);
		Map<BlockPos, BlockState> states = new LinkedHashMap<>();
		states.put(seat, main);
		for (MultiCellBlock.Cell cell : Footprints.block(ModBlocks.COCKPIT).secondaryCells(main, seat)) {
			states.put(cell.pos(), cell.state());
		}
		return states;
	}

	/** Les 6 cases (ordre des indices : nez, pare-brise, siège, verrière, arrière bas, arrière haut) du poste de siège {@code seat}. */
	public static List<BlockPos> cells(BlockPos seat, Direction front) {
		return Footprints.cells(ModBlocks.COCKPIT, seat, orientation(front));
	}

	/**
	 * Première case hors du poste en partant du siège vers {@code direction} : deux cases devant (après le nez), derrière (après
	 * la masse arrière) et au-dessus (après la verrière), une ailleurs. Pour les croix de propulseurs posées autour du poste.
	 */
	public static BlockPos outside(BlockPos seat, Direction front, Direction direction) {
		return outside(seat, orientation(front), direction);
	}

	/** Comme {@link #outside(BlockPos, Direction, Direction)}, pour un poste d'orientation quelconque. */
	public static BlockPos outside(BlockPos seat, ShapeOrientation orientation, Direction direction) {
		List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, orientation);
		BlockPos pos = seat.relative(direction);
		while (cells.contains(pos)) {
			pos = pos.relative(direction);
		}
		return pos;
	}

	/** État à passer à {@code /setblock} pour poser le siège d'un poste regardant vers {@code front}. */
	public static String setblock(Direction front) {
		return "spacecraft:cockpit[orientation=" + orientation(front).getSerializedName() + "]";
	}
}
