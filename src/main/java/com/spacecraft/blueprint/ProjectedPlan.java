package com.spacecraft.blueprint;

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
 */
public final class ProjectedPlan {
	/** Case projetée : état du plan (non tourné) et état prévu dans la grille ({@code projected} null : non tournable). */
	public record Cell(BlockState planState, @Nullable BlockState projected) {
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
	private final BlueprintTransform transform;
	private final BoundingBox gridBounds;
	private final Map<BlockState, Optional<BlockState>> rotated = new IdentityHashMap<>();

	public ProjectedPlan(BlueprintData plan, BlueprintTransform transform) {
		this.plan = plan;
		this.transform = transform;
		this.gridBounds = transform.toGrid(plan.bounds());
	}

	public BlueprintData plan() {
		return plan;
	}

	public BlueprintTransform transform() {
		return transform;
	}

	/** Boîte de grille de la projection (bornes comprises). */
	public BoundingBox gridBounds() {
		return gridBounds;
	}

	/** Peinture prévue en {@code gridPos} ({@code Paint}, 0 : aucune). */
	public int paintAt(BlockPos gridPos) {
		return plan.getPaint(transform.toPlan(gridPos));
	}

	/** Case projetée en {@code gridPos}, ou null si le plan n'y a rien. */
	public @Nullable Cell cellAt(BlockPos gridPos) {
		if (!gridBounds.isInside(gridPos)) {
			return null;
		}
		BlockState state = plan.getBlockState(transform.toPlan(gridPos));
		return state.isAir() ? null : new Cell(state, project(state));
	}

	/** État tourné de l'état de plan {@code state} (null : non tournable ; format du plan : {@link BlueprintData#rotateState}). */
	public @Nullable BlockState project(BlockState state) {
		return rotated.computeIfAbsent(state, s -> Optional.ofNullable(plan.rotateState(s, transform.rotation()))).orElse(null);
	}

	/** Toutes les cases du plan (ordre du stockage). */
	public void forEachCell(CellVisitor visitor) {
		plan.forEachBlock((x, y, z, state) -> visitor.accept(transform.toGrid(x, y, z), new Cell(state, project(state))));
	}
}
