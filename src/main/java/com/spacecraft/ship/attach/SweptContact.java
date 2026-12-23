package com.spacecraft.ship.attach;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Premier nouveau contact d'une boîte qui se déplace en ligne droite (pur) : la règle {@code isEntityCollidingWithAnythingNew}
 * de l'anticheat vanilla, étendue à tout le chemin. Une forme (celle d'un bloc entier) que la boîte de départ recoupe déjà est
 * ignorée, comme chez vanilla ; pour les autres, on cherche la plus petite fraction {@code t} du déplacement à partir de
 * laquelle la boîte {@code départ + t·d} les recoupe (contacts de surface exclus : intervalles ouverts). Exact pour une boîte
 * alignée sur les axes, quelle que soit la longueur du déplacement : un mur d'un bloc n'est pas sauté par un pas de 4 blocs.
 *
 * <p>Usage : {@link #accept} pour chaque forme candidate (celles qui recoupent la boîte balayée), puis {@link #first()}. Un chemin
 * découpé (tronçons, détour en deux jambes) garde la boîte de départ du chemin entier pour la règle « déjà recoupée »
 * ({@link #SweptContact(AABB, AABB, Vec3)}) : il juge les mêmes formes qu'un seul balayage.
 */
final class SweptContact {
	/** Aucun nouveau contact sur le chemin. */
	static final double NONE = Double.POSITIVE_INFINITY;

	private final AABB start;
	private final AABB box;
	private final double dx;
	private final double dy;
	private final double dz;
	private double first = NONE;

	/** Boîte de départ (déjà réduite du jeu de contact s'il y a lieu) et déplacement. */
	SweptContact(AABB box, Vec3 delta) {
		this(box, box, delta);
	}

	/**
	 * Tronçon d'un chemin : {@code start}, boîte au départ du chemin entier (les formes qu'elle recoupe sont ignorées), {@code box},
	 * boîte au départ du tronçon, et déplacement du tronçon.
	 */
	SweptContact(AABB start, AABB box, Vec3 delta) {
		this.start = start;
		this.box = box;
		this.dx = delta.x;
		this.dy = delta.y;
		this.dz = delta.z;
	}

	/** Fraction du déplacement où commence le premier nouveau contact, dans {@code [0, 1]}, ou {@link #NONE}. */
	double first() {
		return first;
	}

	/** Prend en compte un contact trouvé ailleurs (même déplacement, autre repère). */
	void offer(double fraction) {
		if (fraction < first) {
			first = fraction;
		}
	}

	/** Prend en compte une forme candidate (ignorée si la boîte de départ la recoupe déjà). */
	void accept(VoxelShape shape) {
		boolean[] old = {false};
		shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
			if (!old[0] && start.intersects(x0, y0, z0, x1, y1, z1)) {
				old[0] = true;
			}
		});
		if (old[0]) {
			return;
		}
		shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
			offer(entry(x0, y0, z0, x1, y1, z1));
		});
	}

	/**
	 * Fraction d'entrée de la boîte mobile dans la boîte fixe {@code [x0, x1] × [y0, y1] × [z0, z1]} : intersection des
	 * intervalles ouverts de {@code t} où chaque axe se recoupe, ramenée à {@code [0, 1]} ; {@link #NONE} si elle est vide.
	 */
	private double entry(double x0, double y0, double z0, double x1, double y1, double z1) {
		double[] window = {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
		if (!axis(window, box.minX, box.maxX, dx, x0, x1) || !axis(window, box.minY, box.maxY, dy, y0, y1)
			|| !axis(window, box.minZ, box.maxZ, dz, z0, z1)) {
			return NONE;
		}
		double enter = window[0];
		double exit = window[1];
		if (!(enter < exit) || !(enter < 1.0) || !(exit > 0.0)) {
			return NONE;
		}
		return Math.max(enter, 0.0);
	}

	/**
	 * Restreint {@code window} aux {@code t} où {@code ]min + t·d, max + t·d[} recoupe {@code ]lo, hi[} ; faux s'il n'y en a aucun
	 * (axe immobile hors de la forme).
	 */
	private static boolean axis(double[] window, double min, double max, double d, double lo, double hi) {
		if (d == 0.0) {
			return min < hi && max > lo;
		}
		double a = (lo - max) / d;
		double b = (hi - min) / d;
		window[0] = Math.max(window[0], Math.min(a, b));
		window[1] = Math.min(window[1], Math.max(a, b));
		return true;
	}
}
