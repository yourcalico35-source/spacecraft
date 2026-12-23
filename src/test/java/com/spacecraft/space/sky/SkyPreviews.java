package com.spacecraft.space.sky;

import java.awt.image.BufferedImage;

/**
 * Aperçus du ciel de l'espace hors du jeu (P6C_DESIGN, « Voie lactée ») : fond lu dans le cubemap comme le GPU (filtrage
 * linéaire dans la case de la face), étoiles ajoutées comme le mélange additif du jeu (profil du sprite, intensité, couleur).
 */
final class SkyPreviews {
	private SkyPreviews() {
	}

	/**
	 * Panoramique équirectangulaire en coordonnées galactiques : cœur au centre, l croissant vers la gauche (convention des
	 * panoramas de la Voie lactée), b de +90° en haut à −90° en bas.
	 */
	static BufferedImage galacticPanorama(GalaxyCubemap cubemap, GalaxyStars stars, int width, int height) {
		int[] pixels = new int[width * height];
		for (int py = 0; py < height; py++) {
			double b = 90.0 - (py + 0.5) * 180.0 / height;
			for (int px = 0; px < width; px++) {
				double l = 180.0 - (px + 0.5) * 360.0 / width;
				double[] d = GalaxyModel.galacticToWorld(l, b);
				pixels[py * width + px] = cubemap.sample(d[0], d[1], d[2]);
			}
		}
		double radPerPixel = Math.PI / height;
		for (int i = 0; i < stars.count(); i++) {
			double[] g = GalaxyModel.worldToGalactic(stars.x(i), stars.y(i), stars.z(i));
			double l = Math.toDegrees(Math.atan2(g[2], g[0]));
			double b = Math.toDegrees(Math.asin(Math.clamp(g[1], -1.0, 1.0)));
			double px = (180.0 - l) * width / 360.0 - 0.5;
			double py = (90.0 - b) * height / 180.0 - 0.5;
			splat(pixels, width, height, px, py, stars, i, radPerPixel, true);
		}
		return image(pixels, width, height);
	}

	/** Panoramique équirectangulaire dans le repère du monde : azimut 0 (nord) à gauche, 360 à droite ; hauteur +90° en haut. */
	static BufferedImage worldPanorama(GalaxyCubemap cubemap, GalaxyStars stars, int width, int height) {
		int[] pixels = new int[width * height];
		for (int py = 0; py < height; py++) {
			double elevation = 90.0 - (py + 0.5) * 180.0 / height;
			for (int px = 0; px < width; px++) {
				double azimuth = (px + 0.5) * 360.0 / width;
				double[] d = GalaxyModel.compass(azimuth, elevation);
				pixels[py * width + px] = cubemap.sample(d[0], d[1], d[2]);
			}
		}
		double radPerPixel = Math.PI / height;
		for (int i = 0; i < stars.count(); i++) {
			double elevation = Math.toDegrees(Math.asin(Math.clamp(stars.y(i), -1.0, 1.0)));
			double azimuth = Math.toDegrees(Math.atan2(stars.x(i), -stars.z(i)));
			azimuth = azimuth < 0.0 ? azimuth + 360.0 : azimuth;
			splat(pixels, width, height, azimuth * width / 360.0 - 0.5, (90.0 - elevation) * height / 180.0 - 0.5, stars, i, radPerPixel, true);
		}
		return image(pixels, width, height);
	}

	/**
	 * Vue en perspective (champ vertical {@code fovDeg}, comme le réglage FOV du jeu) dans la direction du monde
	 * {@code forward}, zénith en haut.
	 */
	static BufferedImage perspective(GalaxyCubemap cubemap, GalaxyStars stars, double[] forward, double fovDeg, int width, int height) {
		double[] f = GalaxyModel.normalize(forward);
		double[] up0 = Math.abs(f[1]) > 0.99 ? new double[] {0.0, 0.0, -1.0} : new double[] {0.0, 1.0, 0.0};
		double[] right = GalaxyModel.normalize(GalaxyModel.cross(f, up0));
		double[] up = GalaxyModel.cross(right, f);
		double tanHalf = Math.tan(Math.toRadians(fovDeg) * 0.5);
		double focal = height * 0.5 / tanHalf;
		int[] pixels = new int[width * height];
		for (int py = 0; py < height; py++) {
			double sy = (height * 0.5 - (py + 0.5)) / focal;
			for (int px = 0; px < width; px++) {
				double sx = ((px + 0.5) - width * 0.5) / focal;
				double dx = f[0] + sx * right[0] + sy * up[0];
				double dy = f[1] + sx * right[1] + sy * up[1];
				double dz = f[2] + sx * right[2] + sy * up[2];
				double k = 1.0 / Math.sqrt(dx * dx + dy * dy + dz * dz);
				pixels[py * width + px] = cubemap.sample(dx * k, dy * k, dz * k);
			}
		}
		double radPerPixel = 1.0 / focal;
		for (int i = 0; i < stars.count(); i++) {
			double depth = stars.x(i) * f[0] + stars.y(i) * f[1] + stars.z(i) * f[2];
			if (depth <= 0.05) {
				continue;
			}
			double sx = (stars.x(i) * right[0] + stars.y(i) * right[1] + stars.z(i) * right[2]) / depth;
			double sy = (stars.x(i) * up[0] + stars.y(i) * up[1] + stars.z(i) * up[2]) / depth;
			splat(pixels, width, height, width * 0.5 + sx * focal - 0.5, height * 0.5 - sy * focal - 0.5, stars, i, radPerPixel, false);
		}
		return image(pixels, width, height);
	}

	/**
	 * Étoile ajoutée comme dans le jeu : sprite du cœur (et du halo) échantillonné au centre des pixels, couleur × intensité,
	 * mélange additif sur la valeur affichée. {@code points} : panoramique (sprite élargi à au moins un demi-pixel d'écart type).
	 */
	private static void splat(int[] pixels, int width, int height, double cx, double cy, GalaxyStars stars, int i, double radPerPixel, boolean points) {
		double m = stars.magnitude(i);
		int rgb = stars.rgb(i);
		double half = GalaxyStars.halfSize(m) / radPerPixel;
		if (points) {
			half = Math.max(half, 1.7);
		}
		add(pixels, width, height, cx, cy, half, GalaxyStars.intensity(m), rgb, false);
		double halo = GalaxyStars.haloIntensity(m);
		if (halo > 0.0) {
			add(pixels, width, height, cx, cy, GalaxyStars.haloHalfSize(m) / radPerPixel, halo, rgb, true);
		}
	}

	private static void add(int[] pixels, int width, int height, double cx, double cy, double half, double intensity, int rgb, boolean halo) {
		int reach = (int) Math.ceil(half);
		int x0 = (int) Math.floor(cx);
		int y0 = (int) Math.floor(cy);
		for (int y = y0 - reach; y <= y0 + reach + 1; y++) {
			if (y < 0 || y >= height) {
				continue;
			}
			for (int x = x0 - reach; x <= x0 + reach + 1; x++) {
				int wx = Math.floorMod(x, width);
				double r = Math.sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / half;
				double a = (halo ? GalaxyStars.haloProfile(r) : GalaxyStars.coreProfile(r)) * intensity;
				if (a <= 0.0) {
					continue;
				}
				int index = y * width + wx;
				int p = pixels[index];
				int nr = Math.min(255, ((p >> 16) & 0xFF) + (int) Math.round(((rgb >> 16) & 0xFF) * a));
				int ng = Math.min(255, ((p >> 8) & 0xFF) + (int) Math.round(((rgb >> 8) & 0xFF) * a));
				int nb = Math.min(255, (p & 0xFF) + (int) Math.round((rgb & 0xFF) * a));
				pixels[index] = 0xFF000000 | nr << 16 | ng << 8 | nb;
			}
		}
	}

	private static BufferedImage image(int[] pixels, int width, int height) {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		image.setRGB(0, 0, width, height, pixels, 0, width);
		return image;
	}
}
