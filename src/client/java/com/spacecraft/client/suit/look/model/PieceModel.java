package com.spacecraft.client.suit.look.model;

import java.util.List;

/** Un modèle en trois parties : ce qui est fixe, ce qui bouge (visière qui se relève, cape), et les flammes du module de propulsion. */
public record PieceModel(Part fixed, Part moving, List<Quad> flames) {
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

	/** Toutes les faces du modèle, flammes comprises : ce que compte le quota ({@code SuitQuadBudgetTest}). */
	public int quads() {
		return fixed.quads() + moving.quads() + flames.size();
	}

	/** Faces dessinées de loin. */
	public int farQuads() {
		return fixed.farQuads() + moving.farQuads();
	}
}
