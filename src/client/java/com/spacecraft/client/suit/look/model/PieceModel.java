package com.spacecraft.client.suit.look.model;

import java.util.List;

/**
 * Un modèle en quatre parties : ce qui est fixe, ce qui bouge (visière qui se relève, cape), ce qui se replie plaque par plaque (casque
 * repliable), et les flammes du module de propulsion.
 */
public record PieceModel(Part fixed, Part moving, Fold folding, List<Quad> flames) {
	/**
	 * Faces opaques et vitres, rangées à part : elles vont dans deux passes de dessin. Les faces des pavés principaux viennent en premier :
	 * de loin, on ne dessine que celles-là.
	 */
	public record Part(List<Quad> solid, int farSolid, List<Quad> glass, int farGlass) {
		public boolean isEmpty() {
			return solid.isEmpty() && glass.isEmpty();
		}

		public int quads() {
			return solid.size() + glass.size();
		}

		int farQuads() {
			return farSolid + farGlass;
		}
	}

	/**
	 * Ce qui se replie ({@link HelmetFold}).
	 *
	 * @param formed    la forme fermée, dessinée d'un bloc tant que rien ne bouge
	 * @param plates    ses plaques, dessinées à la place de la forme pendant le repli : ses faces, les grandes découpées
	 * @param farPlates les mêmes de loin : les faces des pavés principaux, entières
	 */
	public record Fold(Part formed, List<FoldPlate> plates, List<FoldPlate> farPlates) {
		public boolean isEmpty() {
			return plates.isEmpty();
		}

		/** Plaques dessinées à ce moment du repli, de 0 (formé) à 1 (replié). */
		int visible(float open, boolean far) {
			if (open <= 0.0F) {
				return far ? formed.farQuads() : formed.quads();
			}
			return (int) (far ? farPlates : plates).stream().filter(plate -> plate.formed(open) > HelmetFold.GONE).count();
		}
	}

	/** Toutes les faces du modèle au repos, flammes comprises : ce que compte le quota ({@code SuitQuadBudgetTest}). */
	public int quads() {
		return quads(0.0F);
	}

	/** Les mêmes à ce moment du repli, de 0 (formé) à 1 (replié). */
	public int quads(float open) {
		return fixed.quads() + moving.quads() + folding.visible(open, false) + flames.size();
	}

	/** Faces dessinées de loin. */
	public int farQuads() {
		return farQuads(0.0F);
	}

	public int farQuads(float open) {
		return fixed.farQuads() + moving.farQuads() + folding.visible(open, true);
	}
}
