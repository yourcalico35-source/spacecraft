package com.spacecraft.ship.joint;

import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Place libre dans une case de grille, du monde ou d'un vaisseau quelconque : ce qu'une autre grille y occupe, jugé en neuf points (centre et
 * coins rétrécis de 0,1 bloc, en axes du monde). Une tête d'articulation n'apparaît que dans une case libre ({@link JointHeads}). Un bloc posé
 * sur un bras est jugé plus finement, sur sa vraie forme : {@link #blockFits}.
 */
public final class CellClearance {
	/** Distance au centre de la case, par axe du monde, des huit points de coin. */
	private static final double CORNER = 0.4;

	private CellClearance() {
	}

	/** Boîte alignée sur le monde qui contient la case {@code cell} de {@code grid} (null : grille du monde). */
	public static AABB box(@Nullable ShipEntity grid, BlockPos cell) {
		return grid == null ? new AABB(cell)
			: grid.getTransform().toWorldAabb(cell.getX(), cell.getY(), cell.getZ(), cell.getX() + 1, cell.getY() + 1, cell.getZ() + 1);
	}

	/** Un des neuf points (positions du monde) de la case {@code cell} de {@code grid} passe-t-il {@code test} ? Le point n'est pas à garder. */
	public static boolean anyPoint(@Nullable ShipEntity grid, BlockPos cell, Predicate<Vector3d> test) {
		Vector3d center = new Vector3d(cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5);
		if (grid != null) {
			grid.getTransform().localToWorld(center.x, center.y, center.z, center);
		}
		Vector3d point = new Vector3d();
		for (int i = 0; i < 9; i++) {
			point.set(center);
			if (i < 8) {
				point.add((i & 1) == 0 ? -CORNER : CORNER, (i & 2) == 0 ? -CORNER : CORNER, (i & 4) == 0 ? -CORNER : CORNER);
			}
			if (test.test(point)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Le bloc {@code state}, posé en {@code cell} (case principale) à bord de {@code ship} là où est ce vaisseau, n'entrerait-il ni dans le
	 * terrain, ni dans un autre vaisseau, sa propre base comprise ? Toutes ses cases comptent ; un contact face contre face est permis ; une zone
	 * pas chargée compte comme prise. Aucun chunk n'est chargé.
	 */
	public static boolean blockFits(ServerLevel level, ShipEntity ship, BlockPos cell, BlockState state) {
		ShipBlockStorage blocks = new ShipBlockStorage();
		blocks.setBlockState(cell, state);
		for (MultiCellBlock.Cell secondary : MultiCellBlock.secondaries(state, cell)) {
			blocks.setBlockState(secondary.pos(), secondary.state());
		}
		return ArmClearance.toAdd(level, ship, blocks) == null;
	}

	/** Aucun bloc d'un autre vaisseau que {@code grid} dans la case {@code cell} de {@code grid} (null : grille du monde). */
	public static boolean freeOfShips(ServerLevel level, @Nullable ShipEntity grid, BlockPos cell) {
		Vector3d local = new Vector3d();
		for (ShipEntity other : ShipManager.get(level).intersecting(box(grid, cell).deflate(0.05))) {
			if (other != grid && !other.isRemoved() && anyPoint(grid, cell, point -> {
				other.getTransform().worldToLocal(point, local);
				return !other.getBlockState(BlockPos.containing(local.x, local.y, local.z)).isAir();
			})) {
				return false;
			}
		}
		return true;
	}
}
