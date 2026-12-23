package com.spacecraft.content.block.armor.shape;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.DoubleStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Règle de raccord des textures connectées ({@link ShapeConnections}) : cubes sur les six faces, symétrie, sens dans les 24 rotations,
 * formes voisines (pentes côte à côte et en escalier, pentes 2×1, demi-blocs, plis), et preuve géométrique qu'un côté raccordé prolonge
 * vraiment la surface.
 */
class ShapeConnectionsTest {
	/** Haut et droite de la texture vue de l'extérieur, par face du cube, écrits à la main. */
	private static final Map<Direction, Direction[]> TEXTURE_AXES = new EnumMap<>(Map.of(
		Direction.UP, new Direction[] {Direction.NORTH, Direction.EAST}, Direction.DOWN, new Direction[] {Direction.SOUTH, Direction.EAST},
		Direction.NORTH, new Direction[] {Direction.UP, Direction.WEST}, Direction.SOUTH, new Direction[] {Direction.UP, Direction.EAST},
		Direction.WEST, new Direction[] {Direction.UP, Direction.SOUTH}, Direction.EAST, new Direction[] {Direction.UP, Direction.NORTH}));

	private static int face(int geometry, Direction boundary) {
		for (int face = 0; face < ShapeConnections.faceCount(geometry); face++) {
			if (ShapeConnections.boundary(geometry, face) == boundary) {
				return face;
			}
		}
		throw new AssertionError("pas de face " + boundary + " sur la géométrie " + geometry);
	}

	/** Face inclinée (non posée sur le cube) unique de la géométrie. */
	private static int inclined(int geometry) {
		return face(geometry, null);
	}

	private static ShapeConnections.Neighbors world(Map<BlockPos, Integer> blocks, BlockPos at) {
		return (dx, dy, dz) -> {
			assertTrue(Math.abs(dx) <= 1 && Math.abs(dy) <= 1 && Math.abs(dz) <= 1, "voisin lu hors de la case voisine : " + dx + ", " + dy + ", " + dz);
			return blocks.getOrDefault(at.offset(dx, dy, dz), ShapeConnections.NONE);
		};
	}

	/** Pour chaque face d'un cube, les huit voisins du plan, un par un puis tirés au hasard : le bon bit, du bon côté. */
	@Test
	void cubesConnectOnTheRightSide() {
		Random random = new Random(6L);
		for (Direction side : Direction.values()) {
			Direction up = TEXTURE_AXES.get(side)[0];
			Direction right = TEXTURE_AXES.get(side)[1];
			BlockPos[] around = {BlockPos.ZERO.relative(up), BlockPos.ZERO.relative(up).relative(right), BlockPos.ZERO.relative(right),
				BlockPos.ZERO.relative(right).relative(up.getOpposite()), BlockPos.ZERO.relative(up.getOpposite()),
				BlockPos.ZERO.relative(up.getOpposite()).relative(right.getOpposite()), BlockPos.ZERO.relative(right.getOpposite()),
				BlockPos.ZERO.relative(right.getOpposite()).relative(up)};
			for (int run = 0; run < 256 + 64; run++) {
				int wanted = run < 256 ? run : random.nextInt(256);
				Map<BlockPos, Integer> blocks = new HashMap<>();
				blocks.put(BlockPos.ZERO, ShapeConnections.CUBE);
				for (int i = 0; i < 8; i++) {
					if ((wanted >> i & 1) != 0) {
						blocks.put(around[i], ShapeConnections.CUBE);
					}
				}
				// Un bloc posé devant ou derrière le plan ne change rien.
				blocks.put(BlockPos.ZERO.relative(side.getOpposite()).relative(up), ShapeConnections.CUBE);
				assertEquals(ConnectedTiles.normalize(wanted), ShapeConnections.mask(ShapeConnections.CUBE, face(ShapeConnections.CUBE, side),
					world(blocks, BlockPos.ZERO)), side + ", voisins " + Integer.toBinaryString(wanted));
			}
		}
	}

	/**
	 * Coin intérieur fermé des deux côtés : trois cubes et, en diagonale, le flanc triangulaire d'une pente qui ne prolonge qu'un des deux
	 * cubes voisins. L'autre garde sa bordure, qui arrive au coin : la tuile du bloc doit l'y refermer, quel que soit ce côté.
	 */
	@Test
	void cornerClosesWhenOnlyOneNeighborIsBordered() {
		int checked = 0;
		for (Direction side : Direction.values()) {
			Direction up = TEXTURE_AXES.get(side)[0];
			Direction right = TEXTURE_AXES.get(side)[1];
			Direction[] sides = {up, right, up.getOpposite(), right.getOpposite()};
			for (int s = 0; s < 4; s++) {
				int next = (s + 1) % 4;
				BlockPos diagonal = BlockPos.ZERO.relative(sides[s]).relative(sides[next]);
				Map<BlockPos, Integer> blocks = new HashMap<>();
				blocks.put(BlockPos.ZERO, ShapeConnections.CUBE);
				blocks.put(BlockPos.ZERO.relative(sides[s]), ShapeConnections.CUBE);
				blocks.put(BlockPos.ZERO.relative(sides[next]), ShapeConnections.CUBE);
				for (int o = 0; o < 24; o++) {
					int slope = ShapeConnections.geometry(ArmorShape.SLOPE_1X1, ShapeOrientation.byOrdinal(o));
					for (int f = 0; f < ShapeConnections.faceCount(slope); f++) {
						ShapeConnections.Link[] links = ShapeConnections.surface(slope, f).links();
						if (ShapeConnections.boundary(slope, f) != side || Arrays.stream(links).filter(Objects::nonNull).count() != 2) {
							continue;
						}
						// Bords du triangle tournés vers les deux cubes voisins du coin.
						boolean first = links[(next + 2) % 4] != null;
						boolean second = links[(s + 2) % 4] != null;
						blocks.put(diagonal, slope);
						int mask = ShapeConnections.mask(ShapeConnections.CUBE, face(ShapeConnections.CUBE, side), world(blocks, BlockPos.ZERO));
						assertEquals(first && second, (mask & ConnectedTiles.corner(s)) != 0, side + ", coin " + s + ", pente " + ShapeOrientation.byOrdinal(o));
						checked += first != second ? 1 : 0;
					}
				}
			}
		}
		assertTrue(checked >= 6 * 4 * 2, "coins fermés d'un seul côté : " + checked);
	}

	/** Si une face se raccorde à une autre, l'autre se raccorde à elle, par la même arête, d'où que l'on regarde. */
	@Test
	void connectionIsSymmetric() {
		int connected = 0;
		for (int a = 0; a < ShapeConnections.GEOMETRIES; a++) {
			for (int f = 0; f < ShapeConnections.faceCount(a); f++) {
				for (int side = 0; side < 4; side++) {
					ShapeConnections.Link link = ShapeConnections.surface(a, f).links()[side];
					if (link == null) {
						continue;
					}
					assertTrue(link.dx() != 0 || link.dy() != 0 || link.dz() != 0, "raccord d'un bloc avec lui-même");
					if (link.wanted() < 0) {
						continue;
					}
					for (int b = 0; b < ShapeConnections.GEOMETRIES; b++) {
						int g = ShapeConnections.faceWithEdge(b, link.wanted());
						if (g < 0) {
							continue;
						}
						connected++;
						String pair = a + "/" + f + " côté " + side + " → " + b + "/" + g;
						ShapeConnections.Link back = ShapeConnections.surface(b, g).links()[(side + 2) % 4];
						assertNotNull(back, pair + " : pas d'arête en face");
						assertEquals(link.wanted(), back.own(), pair);
						assertEquals(link.own(), back.wanted(), pair);
						assertEquals(List.of(-link.dx(), -link.dy(), -link.dz()), List.of(back.dx(), back.dy(), back.dz()), pair);
						assertEquals(f, ShapeConnections.faceWithEdge(a, back.wanted()), pair);
						assertEquals(ShapeConnections.surface(a, f).direction(), ShapeConnections.surface(b, g).direction(), pair + " : même texture");
					}
				}
			}
		}
		assertTrue(connected > 10_000, "couples raccordables : " + connected);
	}

	/**
	 * Un côté raccordé prolonge vraiment la surface : juste au-delà de l'arête, dans le plan de la face, il y a de la matière dessous et
	 * du vide dessus (dans le bloc voisin). Un pli ou un décalage font échouer.
	 */
	@Test
	void connectedSidesContinueTheSurface() {
		for (int a = 0; a < ShapeConnections.GEOMETRIES; a++) {
			for (int f = 0; f < ShapeConnections.faceCount(a); f++) {
				ShapeConnections.Surface surface = ShapeConnections.surface(a, f);
				double[] n = surface.face().normal();
				for (int side = 0; side < 4; side++) {
					ShapeConnections.Link link = surface.links()[side];
					if (link == null || link.wanted() < 0) {
						continue;
					}
					double[][] edge = edge(surface, side);
					double[] center = center(surface.face().vertices());
					for (int b = 0; b < ShapeConnections.GEOMETRIES; b++) {
						if (ShapeConnections.faceWithEdge(b, link.wanted()) < 0) {
							continue;
						}
						for (double t : new double[] {0.1, 0.5, 0.9}) {
							double[] below = new double[3];
							double[] above = new double[3];
							int[] cell = {link.dx(), link.dy(), link.dz()};
							for (int i = 0; i < 3; i++) {
								double on = edge[0][i] + t * (edge[1][i] - edge[0][i]);
								double beyond = on + 0.01 * (on - center[i]) - cell[i];
								below[i] = beyond - 1.0e-4 * n[i];
								above[i] = beyond + 1.0e-4 * n[i];
							}
							assertTrue(ShapeConnections.shape(b).contains(below[0], below[1], below[2], 0.0), a + "/" + f + " → " + b + " : pas de matière au-delà");
							assertTrue(!ShapeConnections.shape(b).contains(above[0], above[1], above[2], 0.0), a + "/" + f + " → " + b + " : surface plus haute au-delà");
						}
					}
				}
			}
		}
	}

	private static double[] center(double[][] vertices) {
		double[] c = new double[3];
		for (double[] v : vertices) {
			for (int i = 0; i < 3; i++) {
				c[i] += v[i] / vertices.length;
			}
		}
		return c;
	}

	/** Extrémités de l'arête de la face sur un côté de sa tuile, retrouvées par les UV. */
	private static double[][] edge(ShapeConnections.Surface surface, int side) {
		double[][] v = surface.face().vertices();
		for (int i = 0; i < v.length; i++) {
			double[] a = ShapeQuads.uv(v[i], surface.direction());
			double[] b = ShapeQuads.uv(v[(i + 1) % v.length], surface.direction());
			int axis = side % 2 == 0 ? 1 : 0;
			double at = side == 0 || side == 3 ? 0.0 : 1.0;
			if (Math.abs(a[axis] - at) < 1.0e-6 && Math.abs(b[axis] - at) < 1.0e-6) {
				return new double[][] {v[i], v[(i + 1) % v.length]};
			}
		}
		throw new AssertionError("arête introuvable");
	}

	/**
	 * Scène de cubes et de formes tirés au hasard, tournée par chacune des 24 rotations : chaque arête est bordée ou raccordée comme dans
	 * la scène d'origine. La bordure reste donc du côté du bord libre dans toutes les orientations. Seule exception, voulue : un pan de coin
	 * dont la normale est à égale distance de deux axes change de projection en tournant, et avec elle l'arête sans trait (l'hypoténuse de
	 * sa tuile) ; une telle arête ne peut qu'apparaître ou disparaître, jamais passer de bordée à raccordée.
	 */
	@Test
	void bordersTurnWithTheBlocks() {
		Random random = new Random(24L);
		ArmorShape[] shapes = ArmorShape.values();
		int compared = 0;
		int hidden = 0;
		for (int run = 0; run < 40; run++) {
			Map<BlockPos, Integer> scene = new HashMap<>();
			for (BlockPos pos : BlockPos.betweenClosed(-1, -1, -1, 1, 1, 1)) {
				double kind = random.nextDouble();
				if (kind < 0.45) {
					scene.put(pos.immutable(), ShapeConnections.CUBE);
				} else if (kind < 0.85) {
					scene.put(pos.immutable(), ShapeConnections.geometry(shapes[random.nextInt(shapes.length)], ShapeOrientation.byOrdinal(random.nextInt(24))));
				}
			}
			Map<String, Boolean> before = edgeStates(scene, AxisRotation.IDENTITY);
			for (AxisRotation rotation : AxisRotation.ALL) {
				Map<BlockPos, Integer> turned = new HashMap<>();
				scene.forEach((pos, geometry) -> {
					double[] p = ShapeGeometry.rotate(rotation, pos.getX(), pos.getY(), pos.getZ());
					int turnedGeometry = geometry == ShapeConnections.CUBE ? geometry : ShapeConnections.geometry(shapes[(geometry - 1) / 24],
						ShapeOrientation.byOrdinal((geometry - 1) % 24).then(rotation));
					turned.put(new BlockPos((int) Math.round(p[0]), (int) Math.round(p[1]), (int) Math.round(p[2])), turnedGeometry);
				});
				Map<String, Boolean> after = edgeStates(turned, inverse(rotation));
				String where = "scène " + run + ", rotation " + rotation + ", arête ";
				for (String edge : union(before.keySet(), after.keySet())) {
					Boolean was = before.get(edge);
					Boolean is = after.get(edge);
					if (was != null && is != null) {
						assertEquals(was, is, where + edge);
						compared++;
					} else {
						assertTrue(edge.startsWith("pan "), where + edge + " : " + was + " puis " + is);
						hidden++;
					}
				}
			}
		}
		assertTrue(compared > 10_000 && hidden < compared / 10, compared + " arêtes comparées, " + hidden + " sans trait dans une des deux projections");
	}

	private static Set<String> union(Set<String> a, Set<String> b) {
		Set<String> all = new TreeSet<>(a);
		all.addAll(b);
		return all;
	}

	private static AxisRotation inverse(AxisRotation rotation) {
		for (AxisRotation candidate : AxisRotation.ALL) {
			if (candidate.compose(rotation) == AxisRotation.IDENTITY) {
				return candidate;
			}
		}
		throw new AssertionError(rotation.toString());
	}

	/**
	 * Arêtes des faces du bloc central posées sur un côté de leur tuile : vrai si raccordée, faux si bordée. Clé : normale et milieu de
	 * l'arête, ramenés par {@code back} dans la scène d'origine, précédés de « pan » si la projection de la face dépend de l'orientation
	 * (normale à égalité entre deux axes) et qu'une de ses arêtes n'est sur aucun côté de sa tuile.
	 */
	private static Map<String, Boolean> edgeStates(Map<BlockPos, Integer> scene, AxisRotation back) {
		Map<String, Boolean> edges = new HashMap<>();
		Integer geometry = scene.get(BlockPos.ZERO);
		if (geometry == null) {
			return edges;
		}
		for (int f = 0; f < ShapeConnections.faceCount(geometry); f++) {
			ShapeConnections.Surface surface = ShapeConnections.surface(geometry, f);
			int mask = ShapeConnections.mask(geometry, f, world(scene, BlockPos.ZERO));
			double[] n = surface.face().normal();
			double largest = Math.max(Math.abs(n[0]), Math.max(Math.abs(n[1]), Math.abs(n[2])));
			long axes = DoubleStream.of(n).filter(v -> Math.abs(v) > largest - 1.0e-6).count();
			long linked = Arrays.stream(surface.links()).filter(Objects::nonNull).count();
			String kind = axes > 1 && linked < surface.face().vertices().length ? "pan " : "";
			for (int side = 0; side < 4; side++) {
				if (surface.links()[side] != null) {
					double[] normal = ShapeGeometry.rotate(back, n[0], n[1], n[2]);
					double[] middle = ShapeGeometry.rotatePoint(back, center(edge(surface, side)));
					edges.put(kind + rounded(normal) + "@" + rounded(middle), (mask & ConnectedTiles.side(side)) != 0);
				}
			}
		}
		return edges;
	}

	private static String rounded(double[] v) {
		return Math.round(v[0] * 1000) + "," + Math.round(v[1] * 1000) + "," + Math.round(v[2] * 1000);
	}

	// --- Assemblages courants --------------------------------------------------------------------------------------------

	private static final int SLOPE = ShapeConnections.geometry(ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
	private static final int T = ConnectedTiles.TOP;
	private static final int R = ConnectedTiles.RIGHT;
	private static final int B = ConnectedTiles.BOTTOM;
	private static final int L = ConnectedTiles.LEFT;

	private static int mask(int geometry, int face, Map<BlockPos, Integer> blocks) {
		return ShapeConnections.mask(geometry, face, world(blocks, BlockPos.ZERO));
	}

	/** Pente montant vers le nord (dos au nord, base en bas) : sa face inclinée se projette vers le haut, nord en haut de la tuile. */
	@Test
	void slopesSideBySideAndStacked() {
		int face = inclined(SLOPE);
		assertEquals(0, mask(SLOPE, face, Map.of()), "pente seule : bordure complète");
		assertEquals(R, mask(SLOPE, face, Map.of(new BlockPos(1, 0, 0), SLOPE)), "voisine à l'est");
		assertEquals(L, mask(SLOPE, face, Map.of(new BlockPos(-1, 0, 0), SLOPE)), "voisine à l'ouest");
		// En escalier : la suite de la pente est un cran plus haut et un cran plus au nord.
		assertEquals(T, mask(SLOPE, face, Map.of(new BlockPos(0, 1, -1), SLOPE)), "suite vers le haut");
		assertEquals(B, mask(SLOPE, face, Map.of(new BlockPos(0, -1, 1), SLOPE)), "suite vers le bas");
		Map<BlockPos, Integer> ramp = new HashMap<>();
		for (int x = -1; x <= 1; x++) {
			for (int step = -1; step <= 1; step++) {
				ramp.put(new BlockPos(x, step, -step), SLOPE);
			}
		}
		assertEquals(255, mask(SLOPE, face, ramp), "milieu d'une grande rampe : aucune bordure");
		ramp.remove(new BlockPos(1, 1, -1));
		assertEquals(255 & ~ConnectedTiles.TOP_RIGHT, mask(SLOPE, face, ramp), "coin intérieur de la rampe");
	}

	/** Un vrai pli garde sa bordure : pente contre les cubes qu'elle prolonge, en haut, en bas et de l'autre côté du faîte. */
	@Test
	void foldsKeepTheirBorder() {
		int face = inclined(SLOPE);
		Map<BlockPos, Integer> cubes = new HashMap<>();
		cubes.put(new BlockPos(0, 0, -1), ShapeConnections.CUBE);
		cubes.put(new BlockPos(0, -1, 0), ShapeConnections.CUBE);
		cubes.put(new BlockPos(0, -1, 1), ShapeConnections.CUBE);
		cubes.put(new BlockPos(0, 1, -1), ShapeConnections.CUBE);
		assertEquals(0, mask(SLOPE, face, cubes), "pente entre deux cubes");
		int opposite = ShapeConnections.geometry(ArmorShape.SLOPE_1X1, ShapeOrientation.SOUTH_UP);
		assertEquals(0, mask(SLOPE, face, Map.of(new BlockPos(0, 0, -1), opposite)), "faîte de toit");
		int top = face(ShapeConnections.CUBE, Direction.UP);
		assertEquals(0, mask(ShapeConnections.CUBE, top, Map.of(new BlockPos(0, 0, 1), SLOPE)), "dessus du cube devant une pente");
	}

	/** Les flancs droits des formes prolongent les cubes : le triangle d'une pente se raccorde par ses deux côtés droits. */
	@Test
	void straightSidesOfShapesJoinTheCubes() {
		int west = face(SLOPE, Direction.WEST);
		// Vu de l'ouest, la tuile a le sud à droite : le triangle a ses côtés droits à gauche (nord) et en bas, l'hypoténuse n'a pas de trait.
		assertEquals(ConnectedTiles.normalize(T | R | ConnectedTiles.TOP_RIGHT), mask(SLOPE, west, Map.of()), "triangle seul");
		assertEquals(ConnectedTiles.normalize(T | R | L | 0x82), mask(SLOPE, west, Map.of(new BlockPos(0, 0, -1), ShapeConnections.CUBE)) | 0x80,
			"cube au nord");
		Map<BlockPos, Integer> hull = new HashMap<>();
		hull.put(new BlockPos(0, 0, -1), ShapeConnections.CUBE);
		hull.put(new BlockPos(0, -1, 0), ShapeConnections.CUBE);
		hull.put(new BlockPos(0, -1, -1), ShapeConnections.CUBE);
		int joined = mask(SLOPE, west, hull);
		assertEquals(T | R | B | L, joined & (T | R | B | L), "tous les côtés droits raccordés");
		assertTrue((joined & ConnectedTiles.BOTTOM_LEFT) != 0, "coin plein entre les trois cubes");
		// Et le cube voisin ne garde pas de bordure contre le triangle.
		assertEquals(R, mask(ShapeConnections.CUBE, face(ShapeConnections.CUBE, Direction.WEST), Map.of(new BlockPos(0, 0, 1), SLOPE)));
	}

	/** Demi-blocs : côte à côte raccordés, dessus et flancs ; contre un cube, le flanc plus court garde sa bordure. */
	@Test
	void halfBlocks() {
		int half = ShapeConnections.geometry(ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_UP);
		int south = face(half, Direction.SOUTH);
		int inner = inclined(half);
		Map<BlockPos, Integer> east = Map.of(new BlockPos(1, 0, 0), half);
		assertEquals(R, mask(half, inner, east), "dessus");
		assertEquals(R, mask(half, south, east) & (R | B | L), "flanc sud");
		Map<BlockPos, Integer> cube = Map.of(new BlockPos(1, 0, 0), ShapeConnections.CUBE);
		assertEquals(0, mask(half, inner, cube), "dessus contre un cube");
		assertEquals(0, mask(half, south, cube) & (R | B | L), "flanc contre un cube");
		assertEquals(0, mask(ShapeConnections.CUBE, face(ShapeConnections.CUBE, Direction.SOUTH), Map.of(new BlockPos(-1, 0, 0), half)), "cube contre un demi-bloc");
	}

	/** Pente 2×1 : la pointe prolonge la base, et la base du dessous reprend la pointe. */
	@Test
	void longSlopes() {
		int base = ShapeConnections.geometry(ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.NORTH_UP);
		int tip = ShapeConnections.geometry(ArmorShape.SLOPE_2X1_TIP, ShapeOrientation.NORTH_UP);
		assertEquals(B, mask(base, inclined(base), Map.of(new BlockPos(0, 0, 1), tip)));
		assertEquals(T, mask(tip, inclined(tip), Map.of(new BlockPos(0, 0, -1), base)));
		assertEquals(B, mask(tip, inclined(tip), Map.of(new BlockPos(0, -1, 1), base)));
		assertEquals(T, mask(base, inclined(base), Map.of(new BlockPos(0, 1, -1), tip)));
		assertEquals(0, mask(base, inclined(base), Map.of(new BlockPos(0, 0, 1), base)), "deux bases de suite font une marche");
	}

	/** Coin incliné : ses deux pans sont dans le plan des pentes voisines. */
	@Test
	void slopedCornerContinuesBothSlopes() {
		// Sommet en haut au nord-ouest : pan sud dans le plan de la pente dos au nord, pan est dans celui de la pente dos à l'ouest.
		int corner = ShapeConnections.geometry(ArmorShape.SLOPED_CORNER, ShapeOrientation.NORTH_UP);
		Map<BlockPos, Integer> roof = Map.of(new BlockPos(-1, 0, 0), SLOPE, new BlockPos(0, 0, -1), slopeWithBack(Direction.WEST));
		List<Integer> joined = new ArrayList<>();
		for (int f = 0; f < ShapeConnections.faceCount(corner); f++) {
			if (ShapeConnections.boundary(corner, f) == null) {
				int alone = mask(corner, f, Map.of());
				int among = mask(corner, f, roof);
				joined.add(Integer.bitCount(among & (T | R | B | L)) - Integer.bitCount(alone & (T | R | B | L)));
			}
		}
		assertEquals(List.of(1, 1), joined, "chaque pan gagne le côté de sa pente");
	}

	private static int slopeWithBack(Direction back) {
		return ShapeConnections.geometry(ArmorShape.SLOPE_1X1, ShapeOrientation.fromBaseAndBack(Direction.DOWN, back));
	}

	/** Une seule face par arête, quatre côtés au plus : la table ne perd aucune arête (deux faces ne partagent jamais plan et arête). */
	@Test
	void everyEdgeBelongsToItsFace() {
		for (int g = 0; g < ShapeConnections.GEOMETRIES; g++) {
			assertTrue(ShapeConnections.faceCount(g) <= 15);
			for (int f = 0; f < ShapeConnections.faceCount(g); f++) {
				for (ShapeConnections.Link link : ShapeConnections.surface(g, f).links()) {
					if (link != null) {
						assertEquals(f, ShapeConnections.faceWithEdge(g, link.own()), "géométrie " + g + ", face " + f);
					}
				}
			}
		}
	}

	/** Les polygones partagés rendent exactement les quads de chaque géométrie, dans le même ordre. */
	@Test
	void sharedPolygonsKeepTheQuads() {
		Set<Integer> seen = new HashSet<>();
		for (int g = 0; g < ShapeConnections.GEOMETRIES; g++) {
			List<ShapeGeometry.Face> faces = ShapeConnections.shape(g).faces();
			assertEquals(faces.size(), ShapeConnections.faceCount(g));
			for (int f = 0; f < faces.size(); f++) {
				int polygon = ShapeConnections.polygon(g, f);
				seen.add(polygon);
				List<double[][]> expected = ShapeQuads.quads(faces.get(f).vertices(), faces.get(f).nearestDirection());
				List<double[][]> actual = ShapeConnections.polygonQuads(polygon);
				assertEquals(expected.size(), actual.size());
				for (int q = 0; q < expected.size(); q++) {
					for (int v = 0; v < 4; v++) {
						for (int i = 0; i < 3; i++) {
							assertEquals(expected.get(q)[v][i], actual.get(q)[v][i], 1.0e-9, "géométrie " + g + ", face " + f);
						}
					}
				}
			}
		}
		assertEquals(ShapeConnections.polygonCount(), seen.size());
	}

	private static double area(double[][] polygon) {
		double[] sum = new double[3];
		for (int i = 1; i + 1 < polygon.length; i++) {
			double[] a = {polygon[i][0] - polygon[0][0], polygon[i][1] - polygon[0][1], polygon[i][2] - polygon[0][2]};
			double[] b = {polygon[i + 1][0] - polygon[0][0], polygon[i + 1][1] - polygon[0][1], polygon[i + 1][2] - polygon[0][2]};
			for (int k = 0; k < 3; k++) {
				sum[k] += a[(k + 1) % 3] * b[(k + 2) % 3] - a[(k + 2) % 3] * b[(k + 1) % 3];
			}
		}
		return Math.sqrt(sum[0] * sum[0] + sum[1] * sum[1] + sum[2] * sum[2]) / 2.0;
	}

	/** Découpe d'une face en quatre quarts de tuile (coins rentrants de la peinture) : rien de perdu, chaque quart chez lui. */
	@Test
	void quartersCoverTheFace() {
		for (int polygon = 0; polygon < ShapeConnections.polygonCount(); polygon++) {
			double[][] vertices = ShapeConnections.polygonVertices(polygon);
			Direction direction = ShapeConnections.polygonDirection(polygon);
			double total = 0.0;
			for (int column = 0; column < 2; column++) {
				for (int line = 0; line < 2; line++) {
					for (double[][] quad : ShapeQuads.quarterQuads(vertices, direction, column, line)) {
						total += area(quad);
						for (double[] vertex : quad) {
							double[] uv = ShapeQuads.uv(vertex, direction);
							assertTrue(uv[0] > column * 0.5 - 1.0e-6 && uv[0] < column * 0.5 + 0.5 + 1.0e-6 && uv[1] > line * 0.5 - 1.0e-6
								&& uv[1] < line * 0.5 + 0.5 + 1.0e-6, "polygone " + polygon + ", quart " + column + ", " + line + " : " + uv[0] + ", " + uv[1]);
						}
					}
				}
			}
			assertEquals(area(vertices), total, 1.0e-6, "surface du polygone " + polygon);
		}
	}
}
