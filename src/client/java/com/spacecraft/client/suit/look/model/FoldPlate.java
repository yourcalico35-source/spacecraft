package com.spacecraft.client.suit.look.model;

/**
 * Une plaque du casque repliable : un morceau de face, qui rétrécit autour de son centre et glisse vers l'oreille ({@link HelmetFold}).
 * Découpée une fois pour toutes à la construction du modèle ; à chaque image, des nombres seulement, aucun objet à créer. Coordonnées en blocs.
 */
public final class FoldPlate {
	private final Quad face;
	private final float x;
	private final float y;
	private final float z;
	/** Demi-côtés de la plaque, le long du haut de la face puis de son côté. */
	private final float alongX;
	private final float alongY;
	private final float alongZ;
	private final float downX;
	private final float downY;
	private final float downZ;
	/** Milieu et demi-côtés dans la face, de 0 à 1 : les carreaux de texture ne sont placés qu'une fois tous les modèles construits. */
	private final float across;
	private final float down;
	private final float halfAcross;
	private final float halfDown;
	private final float near;

	/** Morceau ({@code column}, {@code row}) d'une face découpée en {@code columns} × {@code rows}. */
	FoldPlate(Quad face, int column, int columns, int row, int rows, int seed) {
		this.face = face;
		across = (column + 0.5F) / columns;
		down = (row + 0.5F) / rows;
		halfAcross = 0.5F / columns;
		halfDown = 0.5F / rows;
		// Une face est un parallélogramme : deux côtés suffisent.
		float topX = face.x(1) - face.x(0);
		float topY = face.y(1) - face.y(0);
		float topZ = face.z(1) - face.z(0);
		float sideX = face.x(3) - face.x(0);
		float sideY = face.y(3) - face.y(0);
		float sideZ = face.z(3) - face.z(0);
		x = face.x(0) + topX * across + sideX * down;
		y = face.y(0) + topY * across + sideY * down;
		z = face.z(0) + topZ * across + sideZ * down;
		alongX = topX * halfAcross;
		alongY = topY * halfAcross;
		alongZ = topZ * halfAcross;
		downX = sideX * halfDown;
		downY = sideY * halfDown;
		downZ = sideZ * halfDown;
		near = HelmetFold.near(x * 16.0F, y * 16.0F, z * 16.0F, seed);
	}

	/** Part de la plaque en place à ce moment du repli : 1 posée, 0 rentrée dans le boîtier. */
	public float formed(float open) {
		return HelmetFold.formed(open, near);
	}

	/** @param lift écart à la surface, en blocs */
	public float x(int corner, float formed, float lift) {
		return x + (across(corner) * alongX + down(corner) * downX) * formed + face.normalX() * lift;
	}

	public float y(int corner, float formed, float lift) {
		return y + (across(corner) * alongY + down(corner) * downY) * formed + face.normalY() * lift + HelmetFold.slideY(y, formed);
	}

	public float z(int corner, float formed, float lift) {
		return z + (across(corner) * alongZ + down(corner) * downZ) * formed + face.normalZ() * lift + HelmetFold.slideZ(z, formed);
	}

	public float u(int corner, float formed) {
		return face.u(0) + (face.u(1) - face.u(0)) * (across + across(corner) * halfAcross * formed);
	}

	public float v(int corner, float formed) {
		return face.v(0) + (face.v(3) - face.v(0)) * (down + down(corner) * halfDown * formed);
	}

	private static float across(int corner) {
		return corner == 1 || corner == 2 ? 1.0F : -1.0F;
	}

	private static float down(int corner) {
		return corner >= 2 ? 1.0F : -1.0F;
	}

	/** Face d'où vient la plaque : matière et normale. */
	public Quad face() {
		return face;
	}
}
