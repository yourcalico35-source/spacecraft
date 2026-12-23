package com.spacecraft.client.suit.look.model;

/**
 * Une face prête à dessiner : quatre coins en blocs dans le repère de l'os, normale, matière et carreau de texture. Lue à chaque image :
 * des nombres dans un tableau, aucun objet à créer.
 */
public final class Quad {
	private final float[] corners;
	private final float normalX;
	private final float normalY;
	private final float normalZ;
	private final Material material;
	private final AtlasPlan.Tile tile;
	/** Pièce gauche, miroir de la droite : ses coins sont dans l'ordre inverse. */
	private final boolean mirrored;

	Quad(float[] corners, float normalX, float normalY, float normalZ, Material material, AtlasPlan.Tile tile, boolean mirrored) {
		this.corners = corners;
		this.normalX = normalX;
		this.normalY = normalY;
		this.normalZ = normalZ;
		this.material = material;
		this.tile = tile;
		this.mirrored = mirrored;
	}

	public float x(int corner) {
		return corners[corner * 3];
	}

	public float y(int corner) {
		return corners[corner * 3 + 1];
	}

	public float z(int corner) {
		return corners[corner * 3 + 2];
	}

	public float u(int corner) {
		return tile.u(corner == 1 || corner == 2);
	}

	public float v(int corner) {
		return tile.v(corner >= 2 != mirrored);
	}

	public float normalX() {
		return normalX;
	}

	public float normalY() {
		return normalY;
	}

	public float normalZ() {
		return normalZ;
	}

	public Material material() {
		return material;
	}
}
