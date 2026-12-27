package com.spacecraft.blueprint;

import com.spacecraft.ship.math.AxisRotation;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Plan placé dans une grille (P9_DESIGN §9.4) : {@link BlueprintData} + {@link BlueprintTransform}, avec les états tournés
 * mis en cache par état distinct du plan (une palette compte quelques dizaines d'états). Pas thread-safe : une instance par
 * fil (serveur : index des projecteurs ; client : projection reçue).
 *
 * <p>Une projection porte sur une seule grille du plan : la principale, ou une partie mobile ({@link BlueprintPart}), placée dans la grille
 * du vaisseau de sa tête. Les couches ({@link ProjectionLayers}) sont celles du plan entier, comptées au repos : {@link #layerAt}.
 */
public final class ProjectedPlan {
	/**
	 * Case projetée : état du plan (non tourné) et état prévu dans la grille ({@code projected} null : non tournable).
	 *
	 * @param head tête d'articulation qui porte cette partie mobile : créée par sa base, jamais par une soudeuse
	 */
	public record Cell(BlockState planState, @Nullable BlockState projected, boolean head) {
		public Cell(BlockState planState, @Nullable BlockState projected) {
			this(planState, projected, false);
		}

		public boolean rotatable() {
			return projected != null;
		}
	}

	/** Visite des cases du plan, en coordonnées de grille. */
	@FunctionalInterface
	public interface CellVisitor {
		void accept(BlockPos gridPos, Cell cell);
	}

	private final BlueprintData plan;
	private final int index;
	private final PlanGrid grid;
	private final BlueprintTransform transform;
	private final BlueprintTransform rest;
	private final BoundingBox gridBounds;
	/** Case de la tête qui porte la partie, repère du plan (null : grille principale). */
	private final @Nullable BlockPos head;
	/** Grille → placement au repos : rotation, et hauteur au repos de la case (0, 0, 0). */
	private final AxisRotation toRest;
	private final int restHeight;
	private final BoundingBox restBox;
	private final Map<BlockState, Optional<BlockState>> rotated = new IdentityHashMap<>();

	/** Grille principale du plan. */
	public ProjectedPlan(BlueprintData plan, BlueprintTransform transform) {
		this(plan, 0, transform, transform);
	}

	/**
	 * Grille {@code index} du plan ({@link BlueprintData#grid}).
	 *
	 * @param transform placement dans la grille qui la porte
	 * @param rest      placement au repos, dans la grille de la projection principale ({@link BlueprintData#atRest})
	 */
	public ProjectedPlan(BlueprintData plan, int index, BlueprintTransform transform, BlueprintTransform rest) {
		this.plan = plan;
		this.index = index;
		this.grid = plan.grid(index);
		this.transform = transform;
		this.rest = rest;
		this.gridBounds = transform.toGrid(grid.bounds());
		this.head = index == 0 ? null : plan.parts().get(index - 1).head();
		this.toRest = rest.rotation().compose(transform.rotation().inverse());
		this.restHeight = rest.toGrid(transform.toPlan(BlockPos.ZERO)).getY();
		BlockPos offset = plan.restOffset(index);
		this.restBox = rest.toGrid(plan.restBounds().moved(-offset.getX(), -offset.getY(), -offset.getZ()));
	}

	/**
	 * Grille {@code part} du plan, au repos, dans la même grille de vaisseau ou de monde que celle-ci : une partie qui attend sa tête se montre
	 * là où elle naîtrait, dans la grille de sa base ou de son plus proche ancêtre déjà là.
	 */
	public ProjectedPlan atRest(int part) {
		BlockPos shift = plan.restOffset(part).subtract(plan.restOffset(index));
		return new ProjectedPlan(plan, part, shifted(transform, shift), shifted(rest, shift));
	}

	private static BlueprintTransform shifted(BlueprintTransform placement, BlockPos shift) {
		return new BlueprintTransform(placement.origin(), placement.rotation(), placement.anchor().subtract(shift));
	}

	public BlueprintData plan() {
		return plan;
	}

	/** Rang de la grille projetée : 0 pour la principale, k pour la k-ième partie mobile. */
	public int index() {
		return index;
	}

	/** Grille projetée. */
	public PlanGrid grid() {
		return grid;
	}

	public BlueprintTransform transform() {
		return transform;
	}

	/** Placement au repos, dans la grille de la projection principale ; {@link #transform} pour la grille principale. */
	public BlueprintTransform rest() {
		return rest;
	}

	/** Boîte de grille de la projection (bornes comprises). */
	public BoundingBox gridBounds() {
		return gridBounds;
	}

	/** Nombre de couches du plan entier ({@link ProjectionLayers}) : le même pour toutes ses grilles. */
	public int layerCount() {
		return ProjectionLayers.count(restBox);
	}

	/**
	 * Couche de la case {@code gridPos} (1 : la plus basse) : sa hauteur au repos, dans la grille de la projection principale. Celle d'une
	 * partie mobile ne change donc pas quand son articulation bouge.
	 */
	public int layerAt(BlockPos gridPos) {
		int y = index == 0 ? gridPos.getY()
			: toRest.get(1, 0) * gridPos.getX() + toRest.get(1, 1) * gridPos.getY() + toRest.get(1, 2) * gridPos.getZ() + restHeight;
		return Math.max(1, y - restBox.minY() + 1);
	}

	/** Peinture prévue en {@code gridPos} ({@code Paint}, 0 : aucune). */
	public int paintAt(BlockPos gridPos) {
		return grid.getPaint(transform.toPlan(gridPos));
	}

	/** Case projetée en {@code gridPos}, ou null si le plan n'y a rien. */
	public @Nullable Cell cellAt(BlockPos gridPos) {
		if (!gridBounds.isInside(gridPos)) {
			return null;
		}
		BlockPos planPos = transform.toPlan(gridPos);
		BlockState state = grid.getBlockState(planPos);
		return state.isAir() ? null : new Cell(state, project(state), planPos.equals(head));
	}

	/** État tourné de l'état de plan {@code state} (null : non tournable ; format du plan : {@link BlueprintData#rotateState}). */
	public @Nullable BlockState project(BlockState state) {
		return rotated.computeIfAbsent(state, s -> Optional.ofNullable(plan.rotateState(s, transform.rotation()))).orElse(null);
	}

	/** Toutes les cases de la grille projetée (ordre du stockage). */
	public void forEachCell(CellVisitor visitor) {
		grid.forEachBlock((x, y, z, state) -> visitor.accept(transform.toGrid(x, y, z), new Cell(state, project(state),
			head != null && head.getX() == x && head.getY() == y && head.getZ() == z)));
	}
}
