package com.spacecraft.ship.attach;

import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Premier nouveau contact d'une boîte orientée qui se déplace en ligne droite parmi des formes alignées sur les axes (pur) : la
 * boîte d'un joueur (alignée sur les axes du monde) vue dans le repère d'un autre vaisseau, tourné. Même règle que
 * {@link SweptContact} (forme déjà recoupée au départ ignorée, contacts de surface exclus), mais exacte quelle que soit la
 * rotation : théorème de l'axe séparateur sur les 15 axes (3 de la forme, 3 de la boîte, 9 produits vectoriels), dont chacun
 * donne un intervalle ouvert de {@code t} ; le contact est leur intersection. Une boîte locale englobante, plus large sous
 * rotation, recouperait au départ des blocs que la vraie boîte ne touche pas : ils seraient ignorés, et traversés.
 */
final class SweptObb {
	private static final Vec3[] SHAPE_AXES = {new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, 1.0)};

	/** Boîte orientée dans le repère des formes : centre, axes unitaires, demi-dimensions selon ces axes. */
	static final class Obb {
		final Vec3 center;
		final Vec3[] axes;
		final double[] half;
		/** Axes séparateurs candidats (null : produit vectoriel d'axes parallèles, inutile). */
		private final Vec3[] separating = new Vec3[15];

		/** Même boîte déplacée : axes et axes séparateurs repris tels quels. */
		private Obb(Obb from, Vec3 offset) {
			this.center = from.center.add(offset);
			this.axes = from.axes;
			this.half = from.half;
			System.arraycopy(from.separating, 0, separating, 0, separating.length);
		}

		Obb(Vec3 center, Vec3[] axes, double[] half) {
			this.center = center;
			this.axes = axes;
			this.half = half;
			int n = 0;
			for (Vec3 axis : SHAPE_AXES) {
				separating[n++] = axis;
			}
			for (Vec3 axis : axes) {
				separating[n++] = axis;
			}
			for (Vec3 a : SHAPE_AXES) {
				for (Vec3 b : axes) {
					Vec3 cross = a.cross(b);
					separating[n++] = cross.lengthSqr() < 1.0E-12 ? null : cross;
				}
			}
			// Un axe égal à un axe déjà pris, ou à son opposé, au bit près, est retiré : il donne exactement le même test et le même
			// intervalle (l'arithmétique flottante est symétrique par négation). Une boîte sans rotation, ou tournée autour d'un seul
			// axe de quarts de tour, en a beaucoup : 3 axes au lieu de 12 sans rotation. Aucun n'est retiré sous une rotation quelconque.
			for (int i = 3; i < separating.length; i++) {
				Vec3 axis = separating[i];
				if (axis == null) {
					continue;
				}
				for (int j = 0; j < i; j++) {
					Vec3 other = separating[j];
					if (other != null && (axis.x == other.x && axis.y == other.y && axis.z == other.z
						|| axis.x == -other.x && axis.y == -other.y && axis.z == -other.z)) {
						separating[i] = null;
						break;
					}
				}
			}
		}

		/** Boîte monde (alignée sur les axes du monde) vue dans le repère d'un vaisseau à la pose {@code pose}. */
		static Obb of(ShipTransform pose, AABB world) {
			Vec3[] axes = {pose.toLocalDir(SHAPE_AXES[0]), pose.toLocalDir(SHAPE_AXES[1]), pose.toLocalDir(SHAPE_AXES[2])};
			return new Obb(pose.toLocal(world.getCenter()), axes, new double[] {world.getXsize() / 2.0, world.getYsize() / 2.0,
				world.getZsize() / 2.0});
		}

		/**
		 * Boîte locale d'un vaisseau à la pose {@code carrier} (corps d'un joueur attaché, droit dans ce vaisseau) vue dans le repère
		 * du monde ({@code frame} null) ou d'un autre vaisseau à la pose {@code frame}.
		 */
		static Obb ofLocal(ShipTransform carrier, AABB local, @Nullable ShipTransform frame) {
			Vec3 center = carrier.toWorld(local.getCenter());
			Vec3[] axes = new Vec3[3];
			for (int i = 0; i < 3; i++) {
				Vec3 axis = carrier.toWorldDir(SHAPE_AXES[i]);
				axes[i] = frame == null ? axis : frame.toLocalDir(axis);
			}
			return new Obb(frame == null ? center : frame.toLocal(center), axes, new double[] {local.getXsize() / 2.0, local.getYsize() / 2.0,
				local.getZsize() / 2.0});
		}

		/** Même boîte, translatée de {@code offset} dans le repère des formes. */
		Obb moved(Vec3 offset) {
			return new Obb(this, offset);
		}

		/** Même centre, axes de {@code like} : la plus petite telle boîte qui contient celle-ci (identique si les axes le sont). */
		Obb alignedWith(Obb like) {
			double[] h = new double[3];
			for (int j = 0; j < 3; j++) {
				for (int i = 0; i < 3; i++) {
					h[j] += Math.abs(like.axes[j].dot(axes[i])) * half[i];
				}
				h[j] = Math.max(h[j], like.half[j]);
			}
			return new Obb(center, like.axes, h);
		}

		/** Boîte alignée sur les axes du repère qui la contient (projections exactes sur ces axes). */
		AABB bounds() {
			double ex = 0.0;
			double ey = 0.0;
			double ez = 0.0;
			for (int i = 0; i < 3; i++) {
				ex += Math.abs(axes[i].x) * half[i];
				ey += Math.abs(axes[i].y) * half[i];
				ez += Math.abs(axes[i].z) * half[i];
			}
			return new AABB(center.x - ex, center.y - ey, center.z - ez, center.x + ex, center.y + ey, center.z + ez);
		}

		/** Vrai si la boîte recoupe la boîte alignée {@code [x0, x1] × [y0, y1] × [z0, z1]} (contacts de surface exclus). */
		boolean overlaps(double x0, double y0, double z0, double x1, double y1, double z1) {
			Vec3 offset = center.subtract((x0 + x1) / 2.0, (y0 + y1) / 2.0, (z0 + z1) / 2.0);
			double ex = (x1 - x0) / 2.0;
			double ey = (y1 - y0) / 2.0;
			double ez = (z1 - z0) / 2.0;
			for (Vec3 axis : separating) {
				if (axis != null && !(Math.abs(axis.dot(offset)) < radius(axis, ex, ey, ez))) {
					return false;
				}
			}
			return true;
		}

		/**
		 * Vrai si la boîte recoupe l'une des {@code count} parties {@code parts} d'une forme
		 * ({@link ShipLocalCollider.PartsVisitor}) : comme {@link #overlaps(VoxelShape)}, sans allocation.
		 */
		boolean overlaps(double[] parts, int count) {
			for (int i = 0; i < 6 * count; i += 6) {
				if (overlaps(parts[i], parts[i + 1], parts[i + 2], parts[i + 3], parts[i + 4], parts[i + 5])) {
					return true;
				}
			}
			return false;
		}

		/** Vrai si la boîte recoupe une partie de la forme. */
		boolean overlaps(VoxelShape shape) {
			boolean[] hit = {false};
			shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
				if (!hit[0] && overlaps(x0, y0, z0, x1, y1, z1)) {
					hit[0] = true;
				}
			});
			return hit[0];
		}

		/** Somme des rayons de projection sur {@code axis} de la forme (demi-dimensions {@code e}) et de la boîte. */
		private double radius(Vec3 axis, double ex, double ey, double ez) {
			double r = Math.abs(axis.x) * ex + Math.abs(axis.y) * ey + Math.abs(axis.z) * ez;
			for (int i = 0; i < 3; i++) {
				r += Math.abs(axis.dot(axes[i])) * half[i];
			}
			return r;
		}
	}

	private final Obb start;
	private final Obb moving;
	private final Vec3 delta;
	private double first = SweptContact.NONE;

	/**
	 * @param start  boîte de départ réelle : les formes qu'elle recoupe déjà sont ignorées
	 * @param moving boîte balayée au départ (la même, ou une boîte qui la contient, quand l'orientation change en chemin)
	 * @param delta  déplacement du centre
	 */
	SweptObb(Obb start, Obb moving, Vec3 delta) {
		this.start = start;
		this.moving = moving;
		this.delta = delta;
	}

	/** Fraction du déplacement où commence le premier nouveau contact, dans {@code [0, 1]}, ou {@link SweptContact#NONE}. */
	double first() {
		return first;
	}

	/** Prend en compte une forme candidate (ignorée si la boîte de départ la recoupe déjà). */
	void accept(VoxelShape shape) {
		if (start.overlaps(shape)) {
			return;
		}
		shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
			double t = entry(x0, y0, z0, x1, y1, z1);
			if (t < first) {
				first = t;
			}
		});
	}

	/**
	 * Comme {@link #accept(VoxelShape)}, pour les {@code count} parties {@code parts} d'une forme ({@link ShipLocalCollider.PartsVisitor},
	 * dans l'ordre de {@link VoxelShape#toAabbs}) : sans allocation.
	 */
	void accept(double[] parts, int count) {
		if (start.overlaps(parts, count)) {
			return;
		}
		for (int i = 0; i < 6 * count; i += 6) {
			double t = entry(parts[i], parts[i + 1], parts[i + 2], parts[i + 3], parts[i + 4], parts[i + 5]);
			if (t < first) {
				first = t;
			}
		}
	}

	/** Fraction d'entrée de la boîte balayée dans la boîte fixe, dans {@code [0, 1]}, ou {@link SweptContact#NONE}. */
	private double entry(double x0, double y0, double z0, double x1, double y1, double z1) {
		Vec3 offset = moving.center.subtract((x0 + x1) / 2.0, (y0 + y1) / 2.0, (z0 + z1) / 2.0);
		double ex = (x1 - x0) / 2.0;
		double ey = (y1 - y0) / 2.0;
		double ez = (z1 - z0) / 2.0;
		double enter = Double.NEGATIVE_INFINITY;
		double exit = Double.POSITIVE_INFINITY;
		for (Vec3 axis : moving.separating) {
			if (axis == null) {
				continue;
			}
			double r = moving.radius(axis, ex, ey, ez);
			double p = axis.dot(offset);
			double v = axis.dot(delta);
			if (v == 0.0) {
				if (!(Math.abs(p) < r)) {
					return SweptContact.NONE;
				}
				continue;
			}
			double a = (-r - p) / v;
			double b = (r - p) / v;
			enter = Math.max(enter, Math.min(a, b));
			exit = Math.min(exit, Math.max(a, b));
			if (!(enter < exit)) {
				return SweptContact.NONE;
			}
		}
		if (!(enter < 1.0) || !(exit > 0.0)) {
			return SweptContact.NONE;
		}
		return Math.max(enter, 0.0);
	}
}
