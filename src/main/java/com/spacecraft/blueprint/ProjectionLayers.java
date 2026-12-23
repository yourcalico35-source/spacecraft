package com.spacecraft.blueprint;

import com.spacecraft.grid.construction.MultiCellBlock;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Affichage d'une projection couche par couche (P9_DESIGN §9.11), pur : couches horizontales de la boîte de grille du plan
 * ({@link ProjectedPlan#gridBounds}), numérotées de 1 (la plus basse) à {@link #count}. Réglage de chaque joueur, côté client : le
 * serveur ne le connaît pas.
 *
 * @param mode  couches montrées
 * @param layer numéro de la couche choisie, gardé même quand toutes sont montrées
 */
public record ProjectionLayers(Mode mode, int layer) {
	public enum Mode {
		/** Toutes les couches. */
		ALL,
		/** Seulement la couche choisie. */
		SINGLE,
		/** De la plus basse à la couche choisie. */
		UP_TO;

		public Mode next() {
			return switch (this) {
				case ALL -> SINGLE;
				case SINGLE -> UP_TO;
				case UP_TO -> ALL;
			};
		}
	}

	/** Réglage de départ : tout est montré. */
	public static final ProjectionLayers ALL = new ProjectionLayers(Mode.ALL, 1);

	/** Nombre de couches d'une projection qui occupe {@code gridBounds}. */
	public static int count(BoundingBox gridBounds) {
		return gridBounds.maxY() - gridBounds.minY() + 1;
	}

	public ProjectionLayers withMode(Mode wanted) {
		return new ProjectionLayers(wanted, layer);
	}

	/** Couche déplacée de {@code delta}, bornée ; depuis « Tout », montre d'abord la couche choisie, sans changer de numéro. */
	public ProjectionLayers moved(int delta, int count) {
		return mode == Mode.ALL ? withMode(Mode.SINGLE).clamped(count) : new ProjectionLayers(mode, layer + delta).clamped(count);
	}

	/** Même réglage, numéro ramené dans 1..{@code count}. */
	public ProjectionLayers clamped(int count) {
		return new ProjectionLayers(mode, Mth.clamp(layer, 1, Math.max(1, count)));
	}

	/** Tri des cases de {@code plan} selon ce réglage, pour une passe de comparaison. */
	public Filter filter(ProjectedPlan plan) {
		return new Filter(this, plan);
	}

	/**
	 * Cases montrées. Un bloc de plusieurs cases appartient en entier à sa couche la plus basse : jamais une moitié montrée, et il
	 * reste constructible depuis n'importe laquelle de ses cases.
	 */
	public static final class Filter {
		private final ProjectionLayers layers;
		private final ProjectedPlan plan;
		/** Couche de chaque bloc de plusieurs cases déjà vu, par case principale (0 : pas encore calculée). */
		private final Long2IntOpenHashMap blocks = new Long2IntOpenHashMap();

		private Filter(ProjectionLayers layers, ProjectedPlan plan) {
			this.layers = layers;
			this.plan = plan;
		}

		/** La case {@code cell} du plan, en {@code gridPos}, est-elle montrée ? */
		public boolean cell(BlockPos gridPos, ProjectedPlan.Cell cell) {
			return layers.mode() == Mode.ALL || shows(layerOf(gridPos, cell));
		}

		/** Le bloc en trop en {@code gridPos} est-il montré (couche de sa propre case) ? */
		public boolean extra(BlockPos gridPos) {
			return layers.mode() == Mode.ALL || shows(layerAt(gridPos.getY()));
		}

		private boolean shows(int layer) {
			return layers.mode() == Mode.SINGLE ? layer == layers.layer() : layer <= layers.layer();
		}

		private int layerAt(int y) {
			return Math.max(1, y - plan.gridBounds().minY() + 1);
		}

		private int layerOf(BlockPos gridPos, ProjectedPlan.Cell cell) {
			BlockState state = cell.projected();
			if (state == null || !(state.getBlock() instanceof MultiCellBlock)) {
				return layerAt(gridPos.getY());
			}
			// État de la case principale lu dans le plan : il ne se déduit pas toujours de la case (porte coulissante).
			BlockPos main = MultiCellBlock.mainOf(state, gridPos);
			ProjectedPlan.Cell mainCell = main.equals(gridPos) ? cell : plan.cellAt(main);
			BlockState mainState = mainCell == null ? null : mainCell.projected();
			if (mainState == null || mainState.getBlock() != state.getBlock()) {
				return layerAt(gridPos.getY());
			}
			int layer = blocks.get(main.asLong());
			if (layer == 0) {
				int lowest = main.getY();
				for (MultiCellBlock.Cell secondary : MultiCellBlock.secondaries(mainState, main)) {
					lowest = Math.min(lowest, secondary.pos().getY());
				}
				layer = layerAt(lowest);
				blocks.put(main.asLong(), layer);
			}
			return layer;
		}
	}
}
