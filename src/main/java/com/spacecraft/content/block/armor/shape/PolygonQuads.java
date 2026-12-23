package com.spacecraft.content.block.armor.shape;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Quads des polygones ({@link ShapeConnections}) sans texture : sommets, partagés entre tous, et coordonnées dans la tuile. Le client en
 * habille une face d'une texture au moment du maillage. Table fixe, qui ne dépend ni des textures ni des peintures.
 */
public final class PolygonQuads {
	/** Quatre sommets et leurs coordonnées dans la tuile, en fractions ({@link ShapeQuads#uv}). */
	public record Quad(Vector3fc[] positions, double[] us, double[] vs) {
	}

	private static final Quad[][] WHOLE = new Quad[ShapeConnections.polygonCount()][];
	/** Par polygone et quart (colonne + 2 × ligne). */
	private static final Quad[][] QUARTERS = new Quad[WHOLE.length * 4][];
	private static final int COUNT;

	static {
		Map<Vector3fc, Vector3fc> shared = new HashMap<>();
		int count = 0;
		for (int polygon = 0; polygon < WHOLE.length; polygon++) {
			Direction direction = ShapeConnections.polygonDirection(polygon);
			WHOLE[polygon] = quads(ShapeConnections.polygonQuads(polygon), direction, shared);
			count += WHOLE[polygon].length;
			for (int quarter = 0; quarter < 4; quarter++) {
				Quad[] quads = quads(ShapeQuads.quarterQuads(ShapeConnections.polygonVertices(polygon), direction, quarter & 1, quarter >> 1), direction,
					shared);
				QUARTERS[polygon * 4 + quarter] = quads;
				count += quads.length;
			}
		}
		COUNT = count;
	}

	private PolygonQuads() {
	}

	private static Quad[] quads(List<double[][]> quads, Direction direction, Map<Vector3fc, Vector3fc> shared) {
		return quads.stream().map(vertices -> {
			Vector3fc[] positions = new Vector3fc[4];
			double[] us = new double[4];
			double[] vs = new double[4];
			for (int i = 0; i < 4; i++) {
				Vector3f position = new Vector3f((float) vertices[i][0], (float) vertices[i][1], (float) vertices[i][2]);
				positions[i] = shared.computeIfAbsent(position, key -> key);
				double[] uv = ShapeQuads.uv(vertices[i], direction);
				us[i] = uv[0];
				vs[i] = uv[1];
			}
			return new Quad(positions, us, vs);
		}).toArray(Quad[]::new);
	}

	/** Quads du polygone entier ; à ne pas modifier. */
	public static Quad[] whole(int polygon) {
		return WHOLE[polygon];
	}

	/** Quads du quart {@code quarter} (colonne + 2 × ligne) du polygone, vide s'il n'y a pas de surface ; à ne pas modifier. */
	public static Quad[] quarter(int polygon, int quarter) {
		return QUARTERS[polygon * 4 + quarter];
	}

	/** Quads de toute la table (budget des modèles). */
	public static int count() {
		return COUNT;
	}
}
