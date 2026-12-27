package com.spacecraft.ship.assembly;

import com.spacecraft.ship.math.BoxNeighbors;
import com.spacecraft.ship.math.PointGrid;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Paires de blocs de fusion alignés (logique pure, audit de sécurité de la 0.3.0) : règles de {@link MergeService}, sans comparer chaque
 * bloc à tous les autres. Deux élagages, qui ne changent jamais le résultat :
 * <ol>
 *   <li>{@link BoxNeighbors#anyClose} écarte les vaisseaux dont la boîte n'est proche d'aucune autre, une fois par paire de
 *       vaisseaux ;</li>
 *   <li>{@link #match} range les centres de face dans une grille du monde ({@link PointGrid}) et ne compare que les voisins.</li>
 * </ol>
 */
final class MergePairs {
	private static final int NONE = -1;

	/** Un vaisseau, à la pose et aux vitesses de ce tick. */
	record Body(AABB bounds, Vector3dc position, Quaterniondc rotation, Vector3dc velocity, Vector3dc angularVelocity) {
	}

	/** Face avant d'un bloc de fusion en marche : son vaisseau (rang dans la liste), son sens (repère du vaisseau), son centre (monde). */
	record Face(int body, Direction facing, Vector3dc center) {
	}

	/** Partenaire de chaque face (rang, ou -1 : aucun) et nombre de paires de faces comparées. */
	record Match(int[] partner, int compared) {
	}

	private MergePairs() {
	}

	/**
	 * Partenaire de chaque face : dans l'ordre de la liste, une face encore libre prend la première face libre qui la suit, d'un autre
	 * vaisseau à la boîte proche, à {@code maxDistance} blocs au plus, alignée à {@code maxAngle} radians près
	 * ({@link MergeService#alignment}) et quasi immobile par rapport à elle ({@link #slow}).
	 */
	static Match match(List<Body> bodies, List<Face> faces, double maxDistance, double maxAngle) {
		int count = faces.size();
		int[] partner = new int[count];
		Arrays.fill(partner, NONE);
		PointGrid grid = new PointGrid(count, i -> faces.get(i).center(), maxDistance);
		int[] compared = new int[1];
		int[] best = new int[1];
		for (int i = 0; i < count; i++) {
			if (partner[i] != NONE) {
				continue;
			}
			int face = i;
			Face a = faces.get(i);
			best[0] = NONE;
			grid.forNeighbors(a.center(), j -> {
				if (j <= face || best[0] != NONE && j >= best[0] || partner[j] != NONE || faces.get(j).body() == a.body()) {
					return;
				}
				compared[0]++;
				if (aligned(bodies, a, faces.get(j), maxDistance, maxAngle)) {
					best[0] = j;
				}
			});
			if (best[0] != NONE) {
				partner[i] = best[0];
				partner[best[0]] = i;
			}
		}
		return new Match(partner, compared[0]);
	}

	/** Règle d'une paire ; {@code a} est la première des deux dans la liste (la vitesse relative est prise au centre de sa face). */
	static boolean aligned(List<Body> bodies, Face a, Face b, double maxDistance, double maxAngle) {
		if (a.center().distance(b.center()) > maxDistance) {
			return false;
		}
		Body shipA = bodies.get(a.body());
		Body shipB = bodies.get(b.body());
		return BoxNeighbors.close(shipA.bounds(), shipB.bounds())
			&& MergeService.alignment(shipA.rotation(), a.facing(), shipB.rotation(), b.facing(), maxAngle) != null
			&& slow(shipA, shipB, a.center());
	}

	/** Vitesses relatives au point {@code point} sous {@link MergeService#MAX_RELATIVE_SPEED} et {@link MergeService#MAX_RELATIVE_ANGULAR}. */
	private static boolean slow(Body a, Body b, Vector3dc point) {
		double angular = new Vector3d(a.angularVelocity()).sub(b.angularVelocity()).length();
		return pointVelocity(a, point).distance(pointVelocity(b, point)) <= MergeService.MAX_RELATIVE_SPEED
			&& angular <= MergeService.MAX_RELATIVE_ANGULAR;
	}

	private static Vector3d pointVelocity(Body body, Vector3dc point) {
		Vector3d lever = new Vector3d(point).sub(body.position());
		return new Vector3d(body.angularVelocity()).cross(lever).add(body.velocity());
	}
}
