package com.spacecraft.content.block.armor.shape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Raccords entre les faces des cubes et des formes d'armure (ARMOR_SHAPES_DESIGN, « Textures connectées »), mathématiques pures partagées
 * par le modèle client des textures connectées et les tests. Tout est précalculé depuis {@link ShapeGeometry} ; au maillage, un raccord
 * coûte une lecture de bloc et une lecture de table.
 *
 * <p><b>Règle.</b> Deux faces se raccordent le long d'une arête si elles sont dans le même plan, tournées du même côté, et si cette arête
 * est la même des deux côtés (mêmes extrémités). Le bloc d'en face est celui où le plan se prolonge de l'autre côté de l'arête : un voisin
 * direct pour une face posée sur le cube, parfois un voisin en diagonale pour une face inclinée (deux pentes en escalier). Un pli, une
 * arête plus courte d'un côté ou un vide ne se raccordent pas. La règle est symétrique ({@code ShapeConnectionsTest}).
 *
 * <p><b>Repère.</b> Les côtés sont ceux de la tuile de texture ({@link ShapeQuads#uv}, projection sur l'axe le plus proche de la normale) :
 * 0 haut, 1 droite, 2 bas, 3 gauche. Une face qui n'a pas d'arête sur un côté de sa tuile (le côté coupé par l'hypoténuse d'un triangle)
 * n'y porte pas de bordure.
 *
 * <p>Une géométrie est un numéro : {@link #CUBE}, ou {@link #geometry(ArmorShape, ShapeOrientation)} pour une forme orientée.
 */
public final class ShapeConnections {
	/** Géométrie du cube plein. */
	public static final int CUBE = 0;
	/** Pas de géométrie raccordable (air, autre bloc, autre matériau, bloc en chantier). */
	public static final int NONE = -1;
	private static final int ORIENTATIONS = ShapeOrientation.values().length;
	/** Nombre de géométries : le cube et chaque forme dans ses 24 orientations. */
	public static final int GEOMETRIES = 1 + ArmorShape.values().length * ORIENTATIONS;
	private static final double EPS = 1.0e-7;

	/** Géométries autour du bloc examiné, décalages dans [−1, 1] ; {@link #NONE} si le voisin ne se raccorde pas. */
	@FunctionalInterface
	public interface Neighbors {
		int geometry(int dx, int dy, int dz);
	}

	/**
	 * Arête d'une face posée sur un côté de sa tuile. {@code own} : numéro de l'arête (plan et extrémités, repère du bloc) ;
	 * {@code wanted} : numéro de l'arête que doit porter le bloc en {@code (dx, dy, dz)}, ou −1 si aucune forme du catalogue ne la porte ;
	 * {@code fromStart} et {@code toEnd} : elle touche le coin de la tuile commun avec le côté précédent, avec le suivant.
	 */
	record Link(int own, int wanted, int dx, int dy, int dz, boolean fromStart, boolean toEnd) {
	}

	/** Face d'une géométrie : même rang que dans {@link ShapeGeometry#faces()}. */
	record Surface(ShapeGeometry.Face face, Direction direction, int polygon, @Nullable Link[] links) {
	}

	private ShapeConnections() {
	}

	/** Numéro de la géométrie d'une forme orientée. */
	public static int geometry(ArmorShape shape, ShapeOrientation orientation) {
		return 1 + shape.ordinal() * ORIENTATIONS + orientation.ordinal();
	}

	/** Géométrie exacte d'un numéro. */
	public static ShapeGeometry shape(int geometry) {
		return geometry == CUBE ? Tables.CUBE_GEOMETRY
			: ArmorShape.values()[(geometry - 1) / ORIENTATIONS].geometry(ShapeOrientation.byOrdinal((geometry - 1) % ORIENTATIONS));
	}

	/** Nombre de faces d'une géométrie, dans l'ordre de {@link ShapeGeometry#faces()}. */
	public static int faceCount(int geometry) {
		return Tables.FACE_COUNTS[geometry];
	}

	/** Face du cube où est posée la face, ou null (face inclinée ou intérieure). */
	public static @Nullable Direction boundary(int geometry, int face) {
		int side = Tables.FACES[geometry << FACE_BITS | face] & FACE_SIDE;
		return side == 0 ? null : DIRECTIONS[side - 1];
	}

	/** Numéro du polygone de la face : les géométries se partagent leurs polygones identiques (toutes les faces pleines d'un côté…). */
	public static int polygon(int geometry, int face) {
		return Tables.FACES[geometry << FACE_BITS | face] >> FACE_POLYGON;
	}

	/** Nombre de polygones distincts. */
	public static int polygonCount() {
		return Tables.POLYGONS.size();
	}

	/** Direction du polygone : celle de sa texture et de ses quads. */
	public static Direction polygonDirection(int polygon) {
		return Tables.POLYGONS.get(polygon).nearestDirection();
	}

	/** Sommets du polygone, antihoraires vus du côté de sa normale. */
	public static double[][] polygonVertices(int polygon) {
		return Tables.POLYGONS.get(polygon).vertices();
	}

	/** Quads de rendu du polygone ({@link ShapeQuads#quads}). */
	public static List<double[][]> polygonQuads(int polygon) {
		return ShapeQuads.quads(Tables.POLYGONS.get(polygon).vertices(), polygonDirection(polygon));
	}

	/** Surface d'une géométrie (tests). */
	static Surface surface(int geometry, int face) {
		return Tables.SURFACES[geometry][face];
	}

	/** Face de {@code geometry} qui porte l'arête numéro {@code edge}, ou −1. */
	static int faceWithEdge(int geometry, int edge) {
		return Tables.EDGE_FACES[(geometry + 1) * EDGE_COLUMNS + edge + 1] - 1;
	}

	/**
	 * Masque ({@link ConnectedTiles}) de la face : côtés raccordés, puis coins. Un coin est ouvert (bit absent) dès qu'une des deux
	 * faces voisines y amène une bordure : le cadre y est alors fermé par la tuile de cette face. Au plus huit voisins lus, tous à une case.
	 */
	public static int mask(int geometry, int face, Neighbors neighbors) {
		int[] links = Tables.LINKS;
		int at = linkIndex(geometry << FACE_BITS | face, 0);
		int mask = 0;
		// Par côté raccordé, 16 bits : géométrie et face voisines, plus un.
		long joined = 0L;
		for (int side = 0; side < 4; side++) {
			int link = links[at + side];
			int other = across(link, 0, neighbors);
			joined |= (long) other << 16 * side;
			mask |= link == 0 || other != 0 ? ConnectedTiles.side(side) : 0;
		}
		for (int side = 0; side < 4; side++) {
			int next = (side + 1) & 3;
			if ((mask & ConnectedTiles.side(side)) != 0 && (mask & ConnectedTiles.side(next)) != 0
				&& !bordered(links[at + side], joined >>> 16 * side, next, LINK_TO_END, neighbors)
				&& !bordered(links[at + next], joined >>> 16 * next, side, LINK_FROM_START, neighbors)) {
				mask |= ConnectedTiles.corner(side);
			}
		}
		return mask;
	}

	/**
	 * La face raccordée par {@code link} porte-t-elle, sur son côté {@code side}, une bordure qui arrive au coin partagé ({@code reach} :
	 * {@link #LINK_TO_END} ou {@link #LINK_FROM_START}) ?
	 */
	private static boolean bordered(int link, long joined, int side, int reach, Neighbors neighbors) {
		int face = (int) (joined & 0xFFFF) - 1;
		if (face < 0) {
			return false;
		}
		int edge = Tables.LINKS[linkIndex(face, side)];
		return (edge & reach) != 0 && across(edge, link, neighbors) == 0;
	}

	/**
	 * Face (géométrie et rang, plus un) raccordée de l'autre côté de l'arête {@code edge} d'un bloc situé au bout de {@code from} (0 : au
	 * centre), ou 0. Sans voisin du matériau ou sans arête cherchée, la table répond zéro d'elle-même.
	 */
	private static int across(int edge, int from, Neighbors neighbors) {
		int other = neighbors.geometry(offset(edge, 0) + offset(from, 0), offset(edge, 1) + offset(from, 1), offset(edge, 2) + offset(from, 2));
		int face = Tables.EDGE_FACES[(other + 1) * EDGE_COLUMNS + (edge & LINK_WANTED)];
		return face == 0 ? 0 : (other << FACE_BITS) + face;
	}

	/** Colonnes de {@link Tables#EDGE_FACES} : plus que d'arêtes distinctes (608), vérifié à la construction. */
	private static final int EDGE_COLUMNS = 640;

	// Faces aplaties pour le maillage (une lecture au lieu de quatre objets dispersés) : direction de la face du cube plus un sur 3 bits,
	// puis numéro du polygone.
	private static final int FACE_SIDE = 7;
	private static final int FACE_POLYGON = 3;
	private static final Direction[] DIRECTIONS = Direction.values();

	// Raccords aplatis pour le maillage : un entier par côté de chaque face, nul sans arête ; sinon l'arête voulue plus un (12 bits), le
	// décalage du voisin par axe sur 2 bits (0, 1, ou 3 pour −1), puis les deux coins touchés.
	private static final int FACE_BITS = 4;
	private static final int LINK_WANTED = 0xFFF;
	private static final int LINK_OFFSET = 12;
	private static final int LINK_FROM_START = 1 << 18;
	private static final int LINK_TO_END = 1 << 19;
	private static final int LINK_PRESENT = 1 << 20;

	private static int linkIndex(int geometryAndFace, int side) {
		return geometryAndFace << 2 | side;
	}

	private static int offset(int link, int axis) {
		return link << 30 - LINK_OFFSET - 2 * axis >> 30;
	}

	private static int pack(Link link) {
		return LINK_PRESENT | link.wanted() + 1 | (link.dx() & 3) << LINK_OFFSET | (link.dy() & 3) << LINK_OFFSET + 2 | (link.dz() & 3) << LINK_OFFSET + 4
			| (link.fromStart() ? LINK_FROM_START : 0) | (link.toEnd() ? LINK_TO_END : 0);
	}

	/** Tables calculées au premier accès (chargement des modèles du client). */
	private static final class Tables {
		static final ShapeGeometry CUBE_GEOMETRY = ShapeGeometry.of(new double[0][]);
		/** Un représentant par polygone. */
		static final List<ShapeGeometry.Face> POLYGONS = new ArrayList<>();
		static final Surface[][] SURFACES = new Surface[GEOMETRIES][];
		static final byte[] FACE_COUNTS = new byte[GEOMETRIES];
		/** Par géométrie et par face : direction et polygone ({@link #FACE_SIDE}, {@link #FACE_POLYGON}). */
		static final short[] FACES = new short[GEOMETRIES << FACE_BITS];
		/**
		 * Par géométrie plus un et par arête plus un : rang plus un de la face qui la porte, ou zéro. La ligne de {@link #NONE} et la colonne
		 * « aucune arête » restent à zéro.
		 */
		static final byte[] EDGE_FACES = new byte[(GEOMETRIES + 1) * EDGE_COLUMNS];
		/** Par géométrie, face et côté ({@link #linkIndex}) : raccord aplati ({@link #pack}). */
		static final int[] LINKS = new int[GEOMETRIES << FACE_BITS + 2];

		static {
			Map<List<Long>, Integer> edges = new HashMap<>();
			for (int g = 0; g < GEOMETRIES; g++) {
				for (ShapeGeometry.Face face : shape(g).faces()) {
					for (double[][] edge : tileEdges(face)) {
						if (edge != null) {
							edges.putIfAbsent(edgeKey(face.normal(), edge[0], edge[1]), edges.size());
						}
					}
				}
			}
			if (edges.size() >= EDGE_COLUMNS) {
				throw new IllegalStateException("arêtes distinctes : " + edges.size());
			}
			Map<List<Long>, Integer> polygons = new HashMap<>();
			for (int g = 0; g < GEOMETRIES; g++) {
				List<ShapeGeometry.Face> faces = shape(g).faces();
				SURFACES[g] = new Surface[faces.size()];
				FACE_COUNTS[g] = (byte) faces.size();
				if (faces.size() > 1 << FACE_BITS) {
					throw new IllegalStateException("géométrie " + g + " : " + faces.size() + " faces");
				}
				for (int f = 0; f < faces.size(); f++) {
					ShapeGeometry.Face face = faces.get(f);
					Integer polygon = polygons.putIfAbsent(polygonKey(face), POLYGONS.size());
					if (polygon == null) {
						polygon = POLYGONS.size();
						POLYGONS.add(face);
					}
					Link[] links = new Link[4];
					double[][][] tileEdges = tileEdges(face);
					for (int side = 0; side < 4; side++) {
						if (tileEdges[side] != null) {
							links[side] = link(face, tileEdges[side], side, edges);
							EDGE_FACES[(g + 1) * EDGE_COLUMNS + links[side].own() + 1] = (byte) (f + 1);
							LINKS[linkIndex(g << FACE_BITS | f, side)] = pack(links[side]);
						}
					}
					FACES[g << FACE_BITS | f] = (short) (polygon << FACE_POLYGON | (face.boundary() == null ? 0 : face.boundary().ordinal() + 1));
					SURFACES[g][f] = new Surface(face, face.nearestDirection(), polygon, links);
				}
			}
		}

		/** Arêtes de la face posées sur chaque côté de sa tuile, {origine, extrémité} dans le sens du polygone, ou null. */
		private static double[] @Nullable [][] tileEdges(ShapeGeometry.Face face) {
			Direction direction = face.nearestDirection();
			double[][][] result = new double[4][][];
			double[][] v = face.vertices();
			for (int i = 0; i < v.length; i++) {
				double[] a = ShapeQuads.uv(v[i], direction);
				double[] b = ShapeQuads.uv(v[(i + 1) % v.length], direction);
				for (int side = 0; side < 4; side++) {
					if (Math.abs(depth(a, side)) < EPS && Math.abs(depth(b, side)) < EPS) {
						result[side] = new double[][] {v[i], v[(i + 1) % v.length]};
					}
				}
			}
			return result;
		}

		/** Distance d'un point de la tuile au côté {@code side}. */
		private static double depth(double[] uv, int side) {
			return switch (side) {
				case 0 -> uv[1];
				case 1 -> 1.0 - uv[0];
				case 2 -> 1.0 - uv[1];
				default -> uv[0];
			};
		}

		private static Link link(ShapeGeometry.Face face, double[][] edge, int side, Map<List<Long>, Integer> edges) {
			double[] a = edge[0];
			double[] b = edge[1];
			double[] n = face.normal();
			// Vers l'extérieur du polygone (antihoraire vu du côté de sa normale), dans son plan ; un rien sous la surface.
			double[] out = ShapeGeometry.cross(ShapeGeometry.sub(b, a), n);
			double length = ShapeGeometry.length(out);
			int[] cell = new int[3];
			for (int i = 0; i < 3; i++) {
				cell[i] = (int) Math.floor((a[i] + b[i]) / 2.0 + 1.0e-3 * out[i] / length - 1.0e-6 * n[i]);
			}
			double[] shift = {cell[0], cell[1], cell[2]};
			Integer wanted = edges.get(edgeKey(n, ShapeGeometry.sub(a, shift), ShapeGeometry.sub(b, shift)));
			Direction direction = face.nearestDirection();
			double[] uvA = ShapeQuads.uv(a, direction);
			double[] uvB = ShapeQuads.uv(b, direction);
			int previous = (side + 3) % 4;
			int next = (side + 1) % 4;
			return new Link(edges.get(edgeKey(n, a, b)), wanted == null ? -1 : wanted, cell[0], cell[1], cell[2],
				Math.min(depth(uvA, previous), depth(uvB, previous)) < EPS, Math.min(depth(uvA, next), depth(uvB, next)) < EPS);
		}

		private static List<Long> edgeKey(double[] normal, double[] a, double[] b) {
			long ka = ShapeGeometry.key(a);
			long kb = ShapeGeometry.key(b);
			return List.of(ShapeGeometry.key(normal), Math.min(ka, kb), Math.max(ka, kb));
		}

		private static List<Long> polygonKey(ShapeGeometry.Face face) {
			List<Long> key = new ArrayList<>();
			for (double[] vertex : face.vertices()) {
				key.add(ShapeGeometry.key(vertex));
			}
			key.sort(null);
			key.add(ShapeGeometry.key(face.normal()));
			return List.copyOf(key);
		}
	}
}
