package com.spacecraft.ship.physics;

import org.joml.Matrix3d;
import org.joml.Vector3d;

/**
 * Masse, centre de masse et tenseur d'inertie d'un ensemble de blocs, mis à jour en O(1) par bloc.
 *
 * <p>On cumule {@code M = Σm}, {@code S1 = Σ m·p} et {@code S2 = Σ m·p·pᵀ} (p = centre du bloc). On en déduit :
 * <pre>
 *   c          = S1 / M
 *   I_origine  = tr(S2)·E − S2 + (M/6)·E        (un cube unité de masse m a une inertie propre m/6 par axe)
 *   I_c        = I_origine − M·[(c·c)·E − c·cᵀ]   (théorème de Huygens)
 * </pre>
 * Coordonnées locales du vaisseau : le bloc {@code (x,y,z)} a pour centre {@code (x+½, y+½, z+½)}.
 */
public final class MassProperties {
	private int blockCount;
	private double mass;
	private double sx, sy, sz;
	private double sxx, syy, szz, sxy, sxz, syz;

	public void add(int x, int y, int z, double blockMass) {
		accumulate(x + 0.5, y + 0.5, z + 0.5, blockMass, 1);
	}

	public void remove(int x, int y, int z, double blockMass) {
		accumulate(x + 0.5, y + 0.5, z + 0.5, -blockMass, -1);
	}

	public void clear() {
		blockCount = 0;
		mass = sx = sy = sz = 0.0;
		sxx = syy = szz = sxy = sxz = syz = 0.0;
	}

	private void accumulate(double cx, double cy, double cz, double m, int countDelta) {
		blockCount += countDelta;
		if (blockCount <= 0) {
			// Évite de garder un résidu numérique quand tout a été retiré.
			clear();
			return;
		}
		mass += m;
		sx += m * cx;
		sy += m * cy;
		sz += m * cz;
		sxx += m * cx * cx;
		syy += m * cy * cy;
		szz += m * cz * cz;
		sxy += m * cx * cy;
		sxz += m * cx * cz;
		syz += m * cy * cz;
	}

	public int blockCount() {
		return blockCount;
	}

	/** Masse totale en kg. */
	public double mass() {
		return mass;
	}

	/** Centre de masse local ; origine si la masse est nulle. */
	public Vector3d centerOfMass(Vector3d dest) {
		if (mass <= 0.0) {
			return dest.zero();
		}
		return dest.set(sx / mass, sy / mass, sz / mass);
	}

	/** Tenseur d'inertie autour de l'origine locale (kg·m²). */
	public Matrix3d inertiaAboutOrigin(Matrix3d dest) {
		double trace = sxx + syy + szz;
		double own = mass / 6.0;
		// Matrix3d(m00, m01, m02, m10, ...) : colonne par colonne ; la matrice est symétrique.
		return dest.set(
			trace - sxx + own, -sxy, -sxz,
			-sxy, trace - syy + own, -syz,
			-sxz, -syz, trace - szz + own);
	}

	/** Tenseur d'inertie autour du centre de masse (kg·m²), dans le repère local. */
	public Matrix3d inertiaAboutCenterOfMass(Matrix3d dest) {
		inertiaAboutOrigin(dest);
		if (mass <= 0.0) {
			return dest;
		}
		Vector3d c = centerOfMass(new Vector3d());
		double cc = c.lengthSquared();
		dest.m00 -= mass * (cc - c.x * c.x);
		dest.m11 -= mass * (cc - c.y * c.y);
		dest.m22 -= mass * (cc - c.z * c.z);
		dest.m01 += mass * c.x * c.y;
		dest.m10 += mass * c.x * c.y;
		dest.m02 += mass * c.x * c.z;
		dest.m20 += mass * c.x * c.z;
		dest.m12 += mass * c.y * c.z;
		dest.m21 += mass * c.y * c.z;
		return dest;
	}
}
