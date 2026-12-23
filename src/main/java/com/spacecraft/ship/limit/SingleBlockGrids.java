package com.spacecraft.ship.limit;

import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Grilles d'un seul bloc : elles ne comptent pas dans la limite de vaisseaux et de bases ({@link ShipLimits}, 2026-12-23), pour que
 * les débris d'un vaisseau ne pénalisent pas son propriétaire. Un bloc de plusieurs cases (porte, réacteur, propulseur) est un seul
 * bloc, quel que soit le nombre de ses cases présentes. Règle « un groupe = une grille » : un vaisseau ou une base d'un seul bloc
 * qui porte une tête d'articulation n'est pas seul, il compte pour tout ce que sa tête porte (sinon un rotor nu garderait un
 * vaisseau entier hors du compte).
 */
public final class SingleBlockGrids {
	/**
	 * Cases au plus d'un seul bloc (grand propulseur à hydrogène : 48), et de sa boîte englobante : une grille plus grande en a
	 * plusieurs, sans parcours.
	 */
	public static final int MAX_CELLS = 64;

	private SingleBlockGrids() {
	}

	/** Ce vaisseau n'a-t-il qu'un bloc, sans tête d'articulation à porter ? Il ne compte alors pas. */
	public static boolean isSingle(ShipEntity ship) {
		return isSingleWithout(ship, null);
	}

	/** Comme {@link #isSingle(ShipEntity)}, sans compter la tête du lien {@code ignored} (détachement envisagé). */
	public static boolean isSingleWithout(ShipEntity ship, @Nullable DockLink ignored) {
		return !ship.dock().carriesHeadWithout(ignored) && isSingle(ship.getStorage());
	}

	/**
	 * Ces blocs n'en font-ils qu'un ? O(1) au-delà de {@value #MAX_CELLS} cases, ou d'une boîte de ce volume (gardée par le
	 * stockage entre deux changements de blocs) ; sinon autant de lectures au plus. Aucun bloc (vaisseau illisible) : faux, il compte.
	 */
	public static boolean isSingle(ShipBlockStorage storage) {
		int count = storage.blockCount();
		if (count <= 1 || count > MAX_CELLS) {
			return count == 1;
		}
		BoundingBox box = storage.bounds();
		if (box == null || (long) box.getXSpan() * box.getYSpan() * box.getZSpan() > MAX_CELLS) {
			return false;
		}
		Cells cells = new Cells();
		for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
			BlockState state = storage.getBlockState(pos);
			if (!state.isAir()) {
				cells.add(pos, state);
			}
		}
		return cells.single();
	}

	/** Cases d'une grille, ajoutées une à une : appartiennent-elles toutes au même bloc ? */
	public static final class Cells {
		private @Nullable BlockPos main;
		private boolean several;

		public void add(BlockPos pos, BlockState state) {
			BlockPos owner = MultiCellBlock.mainOf(state, pos);
			if (main == null) {
				main = owner.immutable();
			} else if (!main.equals(owner)) {
				several = true;
			}
		}

		/** Au moins une case, toutes du même bloc. */
		public boolean single() {
			return main != null && !several;
		}
	}
}
