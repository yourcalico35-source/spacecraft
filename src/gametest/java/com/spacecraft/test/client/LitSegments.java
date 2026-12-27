package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;

/**
 * Voyants allumés d'une jauge, tels qu'on les voit : comptés sur la texture, dans la fenêtre que montrent ses quads émissifs cuits. Le nombre
 * de ces quads ne dit pas la charge : la part allumée de la jauge s'allonge, ses faces restent les mêmes.
 */
final class LitSegments {
	/** Vert (0 à 255) au-dessus duquel un pixel est allumé ; les fentes entre deux voyants sont à 34. */
	private static final int LIT = 100;
	/** Petit côté (part de la texture) au-dessous duquel un quad est une tranche de la jauge, pas sa façade. */
	private static final double EDGE = 1.5 / 16.0;
	private static final double PIXEL_EPSILON = 0.05;

	/** Fenêtre d'un quad dans sa texture, de 0 à 1. */
	private record Window(double u0, double v0, double u1, double v1) {
		static Window of(BakedQuad quad) {
			TextureAtlasSprite sprite = quad.materialInfo().sprite();
			double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
			for (int i = 0; i < 4; i++) {
				double u = (UVPair.unpackU(quad.packedUV(i)) - sprite.getU0()) / (double) (sprite.getU1() - sprite.getU0());
				double v = (UVPair.unpackV(quad.packedUV(i)) - sprite.getV0()) / (double) (sprite.getV1() - sprite.getV0());
				box[0] = Math.min(box[0], u);
				box[1] = Math.min(box[1], v);
				box[2] = Math.max(box[2], u);
				box[3] = Math.max(box[3], v);
			}
			return new Window(box[0], box[1], box[2], box[3]);
		}

		double area() {
			return (u1 - u0) * (v1 - v0);
		}

		Window union(Window other) {
			return new Window(Math.min(u0, other.u0), Math.min(v0, other.v0), Math.max(u1, other.u1), Math.max(v1, other.v1));
		}
	}

	private LitSegments() {
	}

	/**
	 * Voyants allumés par flanc (direction du quad), d'après les quads émissifs {@code emissive} d'un bloc entier : bandes de pixels allumés
	 * séparées par une fente, de bas en haut ({@code vertical}) ou de gauche à droite de la texture. Les morceaux d'une façade découpée entre
	 * deux cases doivent se suivre dans la texture.
	 */
	static Map<Direction, Integer> perSide(Minecraft minecraft, List<BakedQuad> emissive, boolean vertical) {
		Map<Direction, List<BakedQuad>> sides = new EnumMap<>(Direction.class);
		for (BakedQuad quad : emissive) {
			Window window = Window.of(quad);
			if (Math.min(window.u1() - window.u0(), window.v1() - window.v0()) > EDGE) {
				sides.computeIfAbsent(quad.direction(), side -> new ArrayList<>()).add(quad);
			}
		}
		Map<Direction, Integer> lit = new EnumMap<>(Direction.class);
		Map<Identifier, boolean[][]> textures = new HashMap<>();
		sides.forEach((side, quads) -> {
			Window all = Window.of(quads.getFirst());
			double area = 0.0;
			for (BakedQuad quad : quads) {
				all = all.union(Window.of(quad));
				area += Window.of(quad).area();
			}
			if (Math.abs(area - all.area()) > 1.0e-3) {
				throw new AssertionError("jauge du flanc " + side + " : morceaux qui ne se suivent pas dans la texture (" + quads.size() + ")");
			}
			Identifier name = quads.getFirst().materialInfo().sprite().contents().name();
			lit.put(side, bands(textures.computeIfAbsent(name, key -> read(minecraft, key)), all, vertical));
		});
		return lit;
	}

	private static int bands(boolean[][] lit, Window window, boolean vertical) {
		int height = lit.length;
		int width = lit[0].length;
		int x0 = (int) Math.floor(window.u0() * width + PIXEL_EPSILON);
		int x1 = (int) Math.ceil(window.u1() * width - PIXEL_EPSILON);
		int y0 = (int) Math.floor(window.v0() * height + PIXEL_EPSILON);
		int y1 = (int) Math.ceil(window.v1() * height - PIXEL_EPSILON);
		int bands = 0;
		boolean inside = false;
		for (int i = vertical ? y0 : x0; i < (vertical ? y1 : x1); i++) {
			boolean on = false;
			for (int j = vertical ? x0 : y0; j < (vertical ? x1 : y1); j++) {
				on |= vertical ? lit[i][j] : lit[j][i];
			}
			if (on && !inside) {
				bands++;
			}
			inside = on;
		}
		return bands;
	}

	/** Pixels allumés de la texture {@code name}, par ligne. */
	private static boolean[][] read(Minecraft minecraft, Identifier name) {
		Identifier file = Identifier.fromNamespaceAndPath(name.getNamespace(), "textures/" + name.getPath() + ".png");
		try (InputStream stream = minecraft.getResourceManager().open(file); NativeImage image = NativeImage.read(stream)) {
			boolean[][] lit = new boolean[image.getHeight()][image.getWidth()];
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					lit[y][x] = (image.getPixel(x, y) >> 8 & 0xFF) > LIT;
				}
			}
			return lit;
		} catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
	}
}
