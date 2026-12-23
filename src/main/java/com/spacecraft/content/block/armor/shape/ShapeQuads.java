package com.spacecraft.content.block.armor.shape;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;

/**
 * Découpage d'une face de forme en quads de rendu (ARMOR_SHAPES_DESIGN, décision 3, « ordre des sommets »), mathématiques
 * pures partagées par le modèle client et les tests.
 *
 * <p>L'occlusion ambiante vanilla ({@code BlockModelLighter}) attribue ses valeurs par <b>emplacement</b> de sommet, dans
 * l'ordre {@code FaceInfo} de la direction du quad, en supposant chaque sommet au coin correspondant du rectangle englobant.
 * La face (après rotation) est donc projetée sur le plan de sa direction et découpée en tranches horizontales ; chaque
 * tranche donne un rectangle et des triangles rectangles à côtés d'axe. Chaque morceau devient un quad dont les sommets
 * occupent les coins de son rectangle englobant, dans l'ordre {@code FaceInfo} ; le coin manquant d'un triangle reprend le
 * sommet précédent (quad dégénéré : un triangle plein et un triangle vide, quelle que soit la diagonale de découpe). Les
 * sommets d'une face inclinée sont relevés sur son plan.
 */
public final class ShapeQuads {
	/**
	 * Coins {@code FaceInfo} par direction (ordre de {@link Direction#values()}) : pour chaque sommet, prend-on le max en x,
	 * y, z ? Recopie de {@code net.minecraft.client.renderer.FaceInfo} (client), vérifiée par le test client de parité.
	 */
	private static final boolean[][][] FACE_INFO = {
		// DOWN
		{{false, false, true}, {false, false, false}, {true, false, false}, {true, false, true}},
		// UP
		{{false, true, false}, {false, true, true}, {true, true, true}, {true, true, false}},
		// NORTH
		{{true, true, false}, {true, false, false}, {false, false, false}, {false, true, false}},
		// SOUTH
		{{false, true, true}, {false, false, true}, {true, false, true}, {true, true, true}},
		// WEST
		{{false, true, false}, {false, false, false}, {false, false, true}, {false, true, true}},
		// EAST
		{{true, true, true}, {true, false, true}, {true, false, false}, {true, true, false}}};

	private static final double EPS = 1.0e-7;

	private ShapeQuads() {
	}

	/** Le coin {@code FaceInfo} {@code vertex} de la direction prend-il le max sur l'axe {@code axis} ? */
	public static boolean faceInfoMax(Direction direction, int vertex, int axis) {
		return FACE_INFO[direction.ordinal()][vertex][axis];
	}

	/**
	 * Quads de rendu (4 sommets chacun, ordre {@code FaceInfo} de {@code direction}) d'un polygone convexe antihoraire vu du
	 * côté de sa normale, qui doit regarder du côté de {@code direction}.
	 */
	public static List<double[][]> quads(double[][] polygon, Direction direction) {
		int axis = direction.getAxis().ordinal();
		int uAxis = axis == 0 ? 1 : 0;
		int vAxis = axis == 2 ? 1 : 2;
		double[] normal = ShapeGeometry.newell(polygon);
		double planeOffset = ShapeGeometry.dot(normal, polygon[0]);
		int n = polygon.length;
		double[] us = new double[n];
		double[] vs = new double[n];
		for (int i = 0; i < n; i++) {
			us[i] = polygon[i][uAxis];
			vs[i] = polygon[i][vAxis];
		}
		List<Double> levels = new ArrayList<>();
		for (double v : vs) {
			boolean known = false;
			for (double level : levels) {
				if (Math.abs(level - v) < EPS) {
					known = true;
					break;
				}
			}
			if (!known) {
				levels.add(v);
			}
		}
		levels.sort(Double::compare);
		List<double[][]> pieces = new ArrayList<>();
		for (int s = 0; s + 1 < levels.size(); s++) {
			double v0 = levels.get(s);
			double v1 = levels.get(s + 1);
			double[] c0 = chord(us, vs, v0);
			double[] c1 = chord(us, vs, v1);
			double l0 = c0[0], r0 = c0[1], l1 = c1[0], r1 = c1[1];
			double inL = Math.max(l0, l1);
			double inR = Math.min(r0, r1);
			if (inR < inL - EPS) {
				// Tranche en parallélogramme penché (absent du catalogue) : un seul quad, sommets aux coins les plus proches.
				pieces.add(new double[][] {{l0, v0}, {r0, v0}, {r1, v1}, {l1, v1}});
				continue;
			}
			if (inR - inL > EPS) {
				pieces.add(new double[][] {{inL, v0}, {inR, v0}, {inR, v1}, {inL, v1}});
			}
			if (Math.abs(l0 - l1) > EPS) {
				pieces.add(l0 < l1 ? new double[][] {{l0, v0}, {l1, v0}, {l1, v1}} : new double[][] {{l0, v0}, {l0, v1}, {l1, v1}});
			}
			if (Math.abs(r0 - r1) > EPS) {
				pieces.add(r0 > r1 ? new double[][] {{r1, v0}, {r0, v0}, {r1, v1}} : new double[][] {{r0, v0}, {r1, v1}, {r0, v1}});
			}
		}
		List<double[][]> quads = new ArrayList<>(pieces.size());
		for (double[][] piece : pieces) {
			quads.add(toQuad(piece, direction, axis, uAxis, vAxis, normal, planeOffset));
		}
		return quads;
	}

	/**
	 * Quads du morceau d'un polygone convexe situé dans un quart de sa tuile ({@link #uv}) : {@code column} 0 à gauche ou 1 à droite,
	 * {@code line} 0 en haut ou 1 en bas. Vide si le polygone n'y a pas de surface.
	 */
	public static List<double[][]> quarterQuads(double[][] polygon, Direction direction, int column, int line) {
		double[][] piece = clip(clip(polygon, direction, 0, column == 0), direction, 1, line == 0);
		return piece.length < 3 ? List.of() : quads(piece, direction);
	}

	/** Partie d'un polygone convexe où la coordonnée {@code axis} de la tuile est sous ({@code below}) ou sur son milieu ; vide si elle est plate. */
	private static double[][] clip(double[][] polygon, Direction direction, int axis, boolean below) {
		List<double[]> kept = new ArrayList<>();
		boolean surface = false;
		for (int i = 0; i < polygon.length; i++) {
			double[] a = polygon[i];
			double[] b = polygon[(i + 1) % polygon.length];
			double da = (uv(a, direction)[axis] - 0.5) * (below ? -1.0 : 1.0);
			double db = (uv(b, direction)[axis] - 0.5) * (below ? -1.0 : 1.0);
			surface |= da > EPS;
			if (da > -EPS) {
				kept.add(a);
			}
			if (Math.abs(da) > EPS && Math.abs(db) > EPS && da * db < 0.0) {
				double t = da / (da - db);
				kept.add(new double[] {a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t});
			}
		}
		return surface ? kept.toArray(double[][]::new) : new double[0][];
	}

	/** Corde du polygone à la hauteur {@code v} : u minimal et maximal. */
	private static double[] chord(double[] us, double[] vs, double v) {
		double min = Double.POSITIVE_INFINITY;
		double max = Double.NEGATIVE_INFINITY;
		int n = us.length;
		for (int i = 0; i < n; i++) {
			int j = (i + 1) % n;
			double va = vs[i], vb = vs[j];
			if (Math.abs(va - v) < EPS) {
				min = Math.min(min, us[i]);
				max = Math.max(max, us[i]);
			}
			if ((va - v) * (vb - v) < 0) {
				double u = us[i] + (us[j] - us[i]) * (v - va) / (vb - va);
				min = Math.min(min, u);
				max = Math.max(max, u);
			}
		}
		return new double[] {min, max};
	}

	private static double[][] toQuad(double[][] piece, Direction direction, int axis, int uAxis, int vAxis, double[] normal, double planeOffset) {
		double uMin = Double.POSITIVE_INFINITY, uMax = Double.NEGATIVE_INFINITY, vMin = Double.POSITIVE_INFINITY, vMax = Double.NEGATIVE_INFINITY;
		for (double[] p : piece) {
			uMin = Math.min(uMin, p[0]);
			uMax = Math.max(uMax, p[0]);
			vMin = Math.min(vMin, p[1]);
			vMax = Math.max(vMax, p[1]);
		}
		double[][] quad = new double[4][];
		boolean[] present = new boolean[4];
		double[][] corners = new double[4][];
		for (int corner = 0; corner < 4; corner++) {
			double u = faceInfoMax(direction, corner, uAxis) ? uMax : uMin;
			double v = faceInfoMax(direction, corner, vAxis) ? vMax : vMin;
			corners[corner] = new double[] {u, v};
			for (double[] p : piece) {
				if (Math.abs(p[0] - u) < EPS && Math.abs(p[1] - v) < EPS) {
					present[corner] = true;
					break;
				}
			}
		}
		boolean allPresent = present[0] && present[1] && present[2] && present[3];
		if (piece.length == 4 && !allPresent) {
			// Morceau de secours (non rectangulaire) : chaque sommet prend la place du coin le plus proche.
			for (int corner = 0; corner < 4; corner++) {
				double[] best = piece[0];
				double bestDistance = Double.POSITIVE_INFINITY;
				for (double[] p : piece) {
					double d = (p[0] - corners[corner][0]) * (p[0] - corners[corner][0]) + (p[1] - corners[corner][1]) * (p[1] - corners[corner][1]);
					if (d < bestDistance) {
						bestDistance = d;
						best = p;
					}
				}
				quad[corner] = lift(best[0], best[1], axis, uAxis, vAxis, normal, planeOffset);
			}
			return quad;
		}
		for (int corner = 0; corner < 4; corner++) {
			int source = corner;
			while (!present[source]) {
				source = (source + 3) % 4;
			}
			quad[corner] = lift(corners[source][0], corners[source][1], axis, uAxis, vAxis, normal, planeOffset);
		}
		return quad;
	}

	/** Point du plan de la face de coordonnées planes (u, v). */
	private static double[] lift(double u, double v, int axis, int uAxis, int vAxis, double[] normal, double planeOffset) {
		double[] p = new double[3];
		p[uAxis] = u;
		p[vAxis] = v;
		p[axis] = (planeOffset - normal[uAxis] * u - normal[vAxis] * v) / normal[axis];
		// Retour exact sur la grille (les sommets du catalogue sont des multiples de 1/2).
		double snapped = Math.round(p[axis] * 1024.0) / 1024.0;
		if (Math.abs(snapped - p[axis]) < 1.0e-9) {
			p[axis] = snapped == 0.0 ? 0.0 : snapped;
		}
		return p;
	}

	/** UV de texture (fractions 0..1) d'un point projeté sur le plan de {@code direction}, formules de {@code FaceBakery#defaultFaceUV}. */
	public static double[] uv(double[] p, Direction direction) {
		return switch (direction) {
			case DOWN -> new double[] {p[0], 1.0 - p[2]};
			case UP -> new double[] {p[0], p[2]};
			case NORTH -> new double[] {1.0 - p[0], 1.0 - p[1]};
			case SOUTH -> new double[] {p[0], 1.0 - p[1]};
			case WEST -> new double[] {p[2], 1.0 - p[1]};
			case EAST -> new double[] {1.0 - p[2], 1.0 - p[1]};
		};
	}
}
