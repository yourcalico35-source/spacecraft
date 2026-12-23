package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Formes par case d'un bloc de plusieurs cases (MULTICELL_DESIGN, décision 4, « collision ») : des boîtes en seizièmes dans le
 * repère de l'empreinte entière (x ∈ [0, 16·sx]…), découpées aux plans des joints, ramenées dans leur case puis tournées autour du
 * centre de la case par chacune des 24 orientations. Sans boîte, chaque case est le cube plein ({@link Shapes#block()}, instance
 * partagée). Les formes ne dépendent pas du palier : la même instance sert à tous (la comparaison de {@code changesCollisions} se
 * fait par référence).
 */
public final class MultiCellShapes {
	private MultiCellShapes() {
	}

	/**
	 * Formes {@code [orientation][case]} ; {@code boxes} : boîtes {@code {x0, y0, z0, x1, y1, z1}} en seizièmes dans le repère de
	 * l'empreinte (vide : cubes pleins).
	 */
	public static VoxelShape[][] build(Footprint footprint, List<double[]> boxes) {
		int orientations = ShapeOrientation.values().length;
		VoxelShape[][] shapes = new VoxelShape[orientations][footprint.parts()];
		for (int part = 0; part < footprint.parts(); part++) {
			List<double[]> local = boxes.isEmpty() ? List.of(new double[] {0, 0, 0, 16, 16, 16}) : cut(footprint, part, boxes);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				shapes[orientation.ordinal()][part] = shape(local, orientation.rotation());
			}
		}
		return shapes;
	}

	/** Morceaux des boîtes dans la case {@code part}, en coordonnées locales [0, 16]. */
	static List<double[]> cut(Footprint footprint, int part, List<double[]> boxes) {
		double ox = 16.0 * footprint.x(part);
		double oy = 16.0 * footprint.y(part);
		double oz = 16.0 * footprint.z(part);
		List<double[]> pieces = new ArrayList<>();
		for (double[] box : boxes) {
			double x0 = Math.max(box[0], ox) - ox;
			double y0 = Math.max(box[1], oy) - oy;
			double z0 = Math.max(box[2], oz) - oz;
			double x1 = Math.min(box[3], ox + 16.0) - ox;
			double y1 = Math.min(box[4], oy + 16.0) - oy;
			double z1 = Math.min(box[5], oz + 16.0) - oz;
			if (x1 > x0 && y1 > y0 && z1 > z0) {
				pieces.add(new double[] {x0, y0, z0, x1, y1, z1});
			}
		}
		return pieces;
	}

	/** Union des boîtes locales tournées autour du centre de la case ; cube plein partagé s'il en résulte un. */
	static VoxelShape shape(List<double[]> local, AxisRotation rotation) {
		VoxelShape shape = Shapes.empty();
		for (double[] box : local) {
			double[] r = rotate(box, rotation);
			shape = Shapes.joinUnoptimized(shape, Shapes.box(r[0] / 16.0, r[1] / 16.0, r[2] / 16.0, r[3] / 16.0, r[4] / 16.0, r[5] / 16.0), BooleanOp.OR);
		}
		shape = shape.optimize();
		if (shape.isEmpty()) {
			return Shapes.empty();
		}
		return Shapes.joinIsNotEmpty(Shapes.block(), shape, BooleanOp.ONLY_FIRST) ? shape : Shapes.block();
	}

	/** Boîte locale tournée autour de (8, 8, 8) : coins min et max de l'image. */
	public static double[] rotate(double[] box, AxisRotation rotation) {
		double[] a = {box[0] - 8.0, box[1] - 8.0, box[2] - 8.0};
		double[] b = {box[3] - 8.0, box[4] - 8.0, box[5] - 8.0};
		double[] out = new double[6];
		for (int row = 0; row < 3; row++) {
			double lo = 0.0;
			double hi = 0.0;
			for (int col = 0; col < 3; col++) {
				int m = rotation.get(row, col);
				double p = m * a[col];
				double q = m * b[col];
				lo += Math.min(p, q);
				hi += Math.max(p, q);
			}
			out[row] = lo + 8.0;
			out[row + 3] = hi + 8.0;
		}
		return out;
	}

	/**
	 * Union des formes de toutes les cases, dans le repère de la case principale (contour d'un seul tenant : monde, vaisseau,
	 * aperçu).
	 */
	public static VoxelShape union(Footprint footprint, VoxelShape[] shapes, ShapeOrientation orientation) {
		VoxelShape union = Shapes.empty();
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos offset = footprint.offset(orientation, part);
			union = Shapes.joinUnoptimized(union, shapes[part].move(offset.getX(), offset.getY(), offset.getZ()), BooleanOp.OR);
		}
		return union.optimize();
	}
}
