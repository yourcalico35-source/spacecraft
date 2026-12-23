package com.spacecraft.content.block.armor.shape;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Formes voxel des formes d'armure à 1/8 (ARMOR_SHAPES_DESIGN, décisions 3 et 4), calculées une fois sur la forme
 * canonique puis tournées cellule par cellule : les formes tournées sont exactement les rotations les unes des autres.
 * <ul>
 *   <li><b>Collision</b> (entités, raycast, visée, boîtes du moteur physique) : cellule pleine si son centre est dans la forme
 *       (au sens large) ; écart d'au plus 1/8 avec la surface vraie, une marche de 1/8 se monte au pas automatique.</li>
 *   <li><b>Occlusion</b> (masquage vanilla, lumière) : cellules entièrement dans la forme (27 points : coins, milieux,
 *       centres), donc incluses dans la forme exacte ; la tranche de chaque face est imposée ({@link FaceOcclusionShape}) :
 *       {@code Shapes.block()} pour une face pleine, vide pour une face partielle.</li>
 * </ul>
 */
public final class ShapeVoxels {
	/** Cellules par côté. */
	public static final int RESOLUTION = 8;
	private static final int CELLS = RESOLUTION * RESOLUTION * RESOLUTION;

	private ShapeVoxels() {
	}

	/** Forme de collision de la forme orientée. */
	public static VoxelShape collision(ArmorShape shape, ShapeOrientation orientation) {
		return Tables.COLLISION[shape.ordinal()][orientation.ordinal()];
	}

	/** Forme d'occlusion (voxels intérieurs) de la forme orientée. */
	public static VoxelShape occlusion(ArmorShape shape, ShapeOrientation orientation) {
		return Tables.OCCLUSION[shape.ordinal()][orientation.ordinal()];
	}

	/** Cellules de collision de la forme canonique (indice {@link #index}). */
	public static BitSet centerCells(ArmorShape shape) {
		BitSet cells = new BitSet(CELLS);
		ShapeGeometry geometry = shape.geometry();
		for (int x = 0; x < RESOLUTION; x++) {
			for (int y = 0; y < RESOLUTION; y++) {
				for (int z = 0; z < RESOLUTION; z++) {
					if (geometry.contains((x + 0.5) / RESOLUTION, (y + 0.5) / RESOLUTION, (z + 0.5) / RESOLUTION, 1.0e-9)) {
						cells.set(index(x, y, z));
					}
				}
			}
		}
		return cells;
	}

	/** Cellules entièrement dans la forme canonique. */
	public static BitSet interiorCells(ArmorShape shape) {
		BitSet cells = new BitSet(CELLS);
		ShapeGeometry geometry = shape.geometry();
		for (int x = 0; x < RESOLUTION; x++) {
			for (int y = 0; y < RESOLUTION; y++) {
				for (int z = 0; z < RESOLUTION; z++) {
					if (cellInside(geometry, x, y, z)) {
						cells.set(index(x, y, z));
					}
				}
			}
		}
		return cells;
	}

	private static boolean cellInside(ShapeGeometry geometry, int x, int y, int z) {
		for (int i = 0; i <= 2; i++) {
			for (int j = 0; j <= 2; j++) {
				for (int k = 0; k <= 2; k++) {
					if (!geometry.contains((x + i * 0.5) / RESOLUTION, (y + j * 0.5) / RESOLUTION, (z + k * 0.5) / RESOLUTION, 1.0e-9)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	public static int index(int x, int y, int z) {
		return (x * RESOLUTION + y) * RESOLUTION + z;
	}

	/** Cellules tournées autour du centre du cube. */
	public static BitSet rotate(BitSet cells, AxisRotation rotation) {
		if (rotation == AxisRotation.IDENTITY) {
			return (BitSet) cells.clone();
		}
		BitSet result = new BitSet(CELLS);
		// Centre de cellule en demi-unités centrées : 2x + 1 − R ∈ {−7, …, 7} (impair), image entière exacte.
		for (int i = cells.nextSetBit(0); i >= 0; i = cells.nextSetBit(i + 1)) {
			int x = i / (RESOLUTION * RESOLUTION);
			int y = (i / RESOLUTION) % RESOLUTION;
			int z = i % RESOLUTION;
			int cx = 2 * x + 1 - RESOLUTION;
			int cy = 2 * y + 1 - RESOLUTION;
			int cz = 2 * z + 1 - RESOLUTION;
			int rx = rotation.get(0, 0) * cx + rotation.get(0, 1) * cy + rotation.get(0, 2) * cz;
			int ry = rotation.get(1, 0) * cx + rotation.get(1, 1) * cy + rotation.get(1, 2) * cz;
			int rz = rotation.get(2, 0) * cx + rotation.get(2, 1) * cy + rotation.get(2, 2) * cz;
			result.set(index((rx + RESOLUTION - 1) / 2, (ry + RESOLUTION - 1) / 2, (rz + RESOLUTION - 1) / 2));
		}
		return result;
	}

	/**
	 * Boîtes maximales gloutonnes (z, puis x, puis y) d'un ensemble de cellules, en unités de cellule : {@code x0, y0, z0, x1,
	 * y1, z1} par boîte.
	 */
	public static List<int[]> boxes(BitSet cells) {
		BitSet left = (BitSet) cells.clone();
		List<int[]> boxes = new ArrayList<>();
		for (int y = 0; y < RESOLUTION; y++) {
			for (int x = 0; x < RESOLUTION; x++) {
				for (int z = 0; z < RESOLUTION; z++) {
					if (!left.get(index(x, y, z))) {
						continue;
					}
					int z1 = z;
					while (z1 + 1 < RESOLUTION && left.get(index(x, y, z1 + 1))) {
						z1++;
					}
					int x1 = x;
					while (x1 + 1 < RESOLUTION && run(left, x1 + 1, y, z, z1)) {
						x1++;
					}
					int y1 = y;
					while (y1 + 1 < RESOLUTION && slab(left, x, x1, y1 + 1, z, z1)) {
						y1++;
					}
					for (int bx = x; bx <= x1; bx++) {
						for (int by = y; by <= y1; by++) {
							for (int bz = z; bz <= z1; bz++) {
								left.clear(index(bx, by, bz));
							}
						}
					}
					boxes.add(new int[] {x, y, z, x1 + 1, y1 + 1, z1 + 1});
				}
			}
		}
		return boxes;
	}

	private static boolean run(BitSet cells, int x, int y, int z0, int z1) {
		for (int z = z0; z <= z1; z++) {
			if (!cells.get(index(x, y, z))) {
				return false;
			}
		}
		return true;
	}

	private static boolean slab(BitSet cells, int x0, int x1, int y, int z0, int z1) {
		for (int x = x0; x <= x1; x++) {
			if (!run(cells, x, y, z0, z1)) {
				return false;
			}
		}
		return true;
	}

	/** Forme voxel d'un ensemble de cellules ({@code Shapes.block()} s'il est plein, {@code Shapes.empty()} s'il est vide). */
	public static VoxelShape shape(BitSet cells) {
		if (cells.cardinality() == CELLS) {
			return Shapes.block();
		}
		VoxelShape result = Shapes.empty();
		double s = 1.0 / RESOLUTION;
		for (int[] b : boxes(cells)) {
			result = Shapes.joinUnoptimized(result, Shapes.box(b[0] * s, b[1] * s, b[2] * s, b[3] * s, b[4] * s, b[5] * s), BooleanOp.OR);
		}
		return result.optimize();
	}

	/** Tables calculées au premier accès. */
	private static final class Tables {
		static final VoxelShape[][] COLLISION = new VoxelShape[ArmorShape.values().length][ShapeOrientation.values().length];
		static final VoxelShape[][] OCCLUSION = new VoxelShape[ArmorShape.values().length][ShapeOrientation.values().length];

		static {
			for (ArmorShape shape : ArmorShape.values()) {
				BitSet center = centerCells(shape);
				BitSet interior = interiorCells(shape);
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					ShapeOrientation canonical = shape.canonical(orientation);
					if (canonical != orientation) {
						// Orientation équivalente : même géométrie, mêmes formes (partagées).
						continue;
					}
					COLLISION[shape.ordinal()][orientation.ordinal()] = shape(rotate(center, orientation.rotation()));
					OCCLUSION[shape.ordinal()][orientation.ordinal()] = FaceOcclusionShape.of(rotate(interior, orientation.rotation()),
						ShapeProfiles.fullFaceMask(shape, orientation));
				}
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					ShapeOrientation canonical = shape.canonical(orientation);
					COLLISION[shape.ordinal()][orientation.ordinal()] = COLLISION[shape.ordinal()][canonical.ordinal()];
					OCCLUSION[shape.ordinal()][orientation.ordinal()] = OCCLUSION[shape.ordinal()][canonical.ordinal()];
				}
			}
		}
	}
}
