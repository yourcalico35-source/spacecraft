package com.spacecraft.ship.dock;

import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.collision.BlockBoxes;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Volume d'un bloc pour le contrôle de recouvrement ({@link GridOverlap}), en morceaux convexes et dans le repère de sa case. Bloc
 * ordinaire : ses boîtes de collision. Forme d'armure ou de vitre blindée : sa géométrie exacte ({@link ArmorShape#geometry()}), et non ses
 * boîtes de collision, des tranches de 1/8 de bloc dont l'épaisseur cacherait la profondeur de deux pentes entrées l'une dans l'autre.
 */
final class BlockSolid {
	private static final BlockSolid FULL = new BlockSolid(BlockBoxes.FULL, null);

	/**
	 * Morceau convexe : sommets, normales de ses faces et directions de ses arêtes (unitaires, une seule de deux opposées), trois
	 * coordonnées à la suite.
	 */
	record Part(double[] vertices, double[] normals, double[] edges) {
		private static Part of(ShapeGeometry geometry) {
			List<double[]> normals = new ArrayList<>();
			List<double[]> edges = new ArrayList<>();
			for (ShapeGeometry.Face face : geometry.faces()) {
				addLine(normals, face.normal());
				double[][] v = face.vertices();
				for (int i = 0; i < v.length; i++) {
					double[] next = v[(i + 1) % v.length];
					addLine(edges, new double[] {next[0] - v[i][0], next[1] - v[i][1], next[2] - v[i][2]});
				}
			}
			return new Part(flat(List.of(geometry.vertices())), flat(normals), flat(edges));
		}

		private static void addLine(List<double[]> lines, double[] v) {
			double length = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
			for (double[] line : lines) {
				if (Math.abs(line[0] * v[0] + line[1] * v[1] + line[2] * v[2]) > (1.0 - 1.0e-9) * length) {
					return;
				}
			}
			lines.add(new double[] {v[0] / length, v[1] / length, v[2] / length});
		}

		private static double[] flat(List<double[]> points) {
			double[] all = new double[3 * points.size()];
			for (int i = 0; i < points.size(); i++) {
				System.arraycopy(points.get(i), 0, all, 3 * i, 3);
			}
			return all;
		}
	}

	/** Boîtes du bloc ; pour une forme d'armure, celle qui entoure chaque morceau. */
	private final BlockBoxes boxes;
	/** Morceaux d'une forme d'armure ; null : les boîtes sont le volume lui-même. */
	private final Part @Nullable [] parts;

	private BlockSolid(BlockBoxes boxes, Part @Nullable [] parts) {
		this.boxes = boxes;
		this.parts = parts;
	}

	static BlockSolid of(BlockState state, BlockPos pos) {
		if (state.getBlock() instanceof ArmorShapeBlock armor) {
			return of(armor.shape(), ArmorShapeBlock.orientation(state));
		}
		BlockBoxes boxes = BlockBoxes.of(state, pos);
		return boxes == BlockBoxes.FULL ? FULL : new BlockSolid(boxes, null);
	}

	static BlockSolid of(ArmorShape shape, ShapeOrientation orientation) {
		return Shapes.SOLIDS[shape.ordinal()][orientation.ordinal()];
	}

	BlockBoxes boxes() {
		return boxes;
	}

	/** Les boîtes sont-elles le volume lui-même ? */
	boolean isBoxes() {
		return parts == null;
	}

	/** Morceau de la boîte {@code box}. */
	Part part(int box) {
		if (parts != null) {
			return parts[box];
		}
		double[] vertices = new double[24];
		for (int corner = 0; corner < 8; corner++) {
			vertices[3 * corner] = boxes.get(box, (corner & 1) * 3);
			vertices[3 * corner + 1] = boxes.get(box, 1 + (corner >> 1 & 1) * 3);
			vertices[3 * corner + 2] = boxes.get(box, 2 + (corner >> 2) * 3);
		}
		return new Part(vertices, Shapes.AXES, Shapes.AXES);
	}

	/** Volumes des formes d'armure, par forme et orientation, calculés au premier accès. */
	private static final class Shapes {
		static final double[] AXES = {1, 0, 0, 0, 1, 0, 0, 0, 1};
		static final BlockSolid[][] SOLIDS = new BlockSolid[ArmorShape.values().length][ShapeOrientation.values().length];

		static {
			for (ArmorShape shape : ArmorShape.values()) {
				List<ShapeGeometry> convex = largestParts(shape.geometry());
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					Part[] parts = new Part[convex.size()];
					double[] around = new double[6 * parts.length];
					for (int i = 0; i < parts.length; i++) {
						parts[i] = Part.of(convex.get(i).rotated(orientation.rotation()));
						for (int axis = 0; axis < 3; axis++) {
							around[6 * i + axis] = 1.0;
							for (int v = axis; v < parts[i].vertices().length; v += 3) {
								around[6 * i + axis] = Math.min(around[6 * i + axis], parts[i].vertices()[v]);
								around[6 * i + 3 + axis] = Math.max(around[6 * i + 3 + axis], parts[i].vertices()[v]);
							}
						}
					}
					SOLIDS[shape.ordinal()][orientation.ordinal()] = new BlockSolid(BlockBoxes.ofBoxes(around), parts);
				}
			}
		}

		/**
		 * Parties convexes d'une forme, sans la coupe qui les sépare : la noue est l'union de deux pentes entières, qui se chevauchent.
		 * Coupées, un bloc à cheval sur les deux y paraîtrait moins profond.
		 */
		private static List<ShapeGeometry> largestParts(ShapeGeometry geometry) {
			List<ShapeGeometry> convex = new ArrayList<>();
			double[][][] parts = geometry.parts();
			for (double[][] part : parts) {
				List<double[]> kept = new ArrayList<>();
				for (double[] plane : part) {
					boolean cut = false;
					for (double[][] other : parts) {
						for (double[] facing : other) {
							cut |= facing[0] == -plane[0] && facing[1] == -plane[1] && facing[2] == -plane[2] && facing[3] == -plane[3];
						}
					}
					if (!cut) {
						kept.add(plane);
					}
				}
				convex.add(ShapeGeometry.of(kept.toArray(new double[0][])));
			}
			return convex;
		}
	}
}
