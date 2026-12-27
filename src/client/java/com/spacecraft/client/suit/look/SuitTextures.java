package com.spacecraft.client.suit.look;

import com.mojang.blaze3d.platform.NativeImage;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.suit.look.model.AtlasPlan;
import com.spacecraft.client.suit.look.model.Material;
import com.spacecraft.client.suit.look.model.SuitModels;
import com.spacecraft.survival.look.Finish;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Peint la texture des tenues : chaque carreau de l'atlas en niveaux de gris (bords éclairés, ombre en bas, grain, rivets), que la
 * couleur choisie vient teinter. Une image par finition, toutes découpées pareil, peinte la première fois qu'un joueur la porte :
 * la plupart du temps, une ou deux suffisent. Thread de rendu.
 */
final class SuitTextures {
	private static final Identifier[] IDS = new Identifier[Finish.ALL.length];
	private static final @Nullable NativeImage[] PIXELS = new NativeImage[Finish.ALL.length];

	private SuitTextures() {
	}

	static Identifier texture(Finish finish) {
		pixels(finish);
		return IDS[finish.ordinal()];
	}

	/** Image de cette finition, gardée en mémoire pour les vignettes, dessinées par le processeur ({@link Thumbnail}). */
	static NativeImage pixels(Finish finish) {
		int i = finish.ordinal();
		NativeImage known = PIXELS[i];
		if (known != null) {
			return known;
		}
		NativeImage image = paint(finish);
		String name = "suit_" + finish.name().toLowerCase(Locale.ROOT);
		IDS[i] = SpaceCraft.id("dynamic/" + name);
		Minecraft.getInstance().getTextureManager().register(IDS[i], new DynamicTexture(() -> "SpaceCraft " + name, image));
		PIXELS[i] = image;
		return image;
	}

	private static NativeImage paint(Finish finish) {
		AtlasPlan atlas = SuitModels.atlas();
		NativeImage image = new NativeImage(atlas.width(), atlas.height(), true);
		List<AtlasPlan.Tile> tiles = atlas.tiles();
		for (int i = 0; i < tiles.size(); i++) {
			// Tirage propre au carreau : le même grain pour toutes les finitions, quel que soit l'ordre où elles sont peintes.
			paint(image, tiles.get(i), finish, new Random(20L + i));
		}
		return image;
	}

	private static void paint(NativeImage image, AtlasPlan.Tile tile, Finish finish, Random random) {
		int w = tile.width();
		int h = tile.height();
		boolean painted = tile.material() == Material.MAIN || tile.material() == Material.DETAIL;
		float seed = random.nextFloat() * 1000.0F;
		for (int py = 0; py < h; py++) {
			for (int px = 0; px < w; px++) {
				int base = shade(tile.material(), px, py, w, h, random.nextInt(9) - 4) - (tile.underside() ? 40 : 0);
				int grey = Math.clamp(painted ? finished(finish, tile.material(), base, px, py, w, h, seed, random) : base, 0, 255);
				image.setPixel(tile.x() + px, tile.y() + py, 0xFF000000 | grey << 16 | grey << 8 | grey);
			}
		}
	}

	private static int shade(Material material, int px, int py, int w, int h, int grain) {
		boolean top = py == 0;
		boolean left = px == 0;
		boolean bottom = py == h - 1;
		boolean right = px == w - 1;
		boolean thin = w < 4 || h < 4;
		return switch (material) {
			case GLOW, EYES, FLAME -> 255;
			// Deux reflets en diagonale sur la vitre.
			case GLASS -> {
				int diagonal = Math.floorMod(px + py, 22);
				yield diagonal < 3 || diagonal == 5 ? 255 : 205;
			}
			case FABRIC -> 205 + grain * 2 + (py % 3 == 0 ? -45 : 0) + (bottom && !thin ? -25 : 0);
			case METAL -> 215 + grain * 2 + (top || left ? 35 : 0) + (bottom || right ? -45 : 0);
			case MAIN, DETAIL -> {
				int value = 226 + grain - 14 * py / h;
				if (thin) {
					yield value;
				}
				if (top || left) {
					yield value + 24;
				}
				if (bottom || right) {
					yield value - 48;
				}
				boolean rivet = w >= 9 && h >= 7 && (px == 2 || px == w - 3) && (py == 2 || py == h - 3);
				yield rivet ? value - 60 : value;
			}
		};
	}

	private static int finished(Finish finish, Material material, int base, int px, int py, int w, int h, float seed, Random random) {
		return switch (finish) {
			case MATTE -> base;
			// Reflet large et net, comme une tôle polie.
			case METAL -> {
				float across = (px + py * 0.6F) / (w + h * 0.6F);
				float shine = Math.max(0.0F, 1.0F - Math.abs(across - 0.38F) * 5.0F);
				yield Math.round(base * 0.74F + 95.0F * shine + (py % 2 == 0 ? 5 : -5));
			}
			// Peinture écaillée sur les bords, taches et rayures ailleurs.
			case WORN -> {
				boolean edge = px < 2 || py < 2 || px >= w - 2 || py >= h - 2;
				float dirt = noise(px * 0.35F, py * 0.35F, seed);
				int value = base - Math.round(70 * Math.max(0.0F, dirt - 0.35F));
				if (random.nextFloat() < (edge ? 0.30F : 0.03F)) {
					value -= 80;
				}
				yield Math.floorMod(px * 2 + py + (int) seed, 37) == 0 && dirt > 0.4F ? value + 45 : value;
			}
			// Trois tons de la même couleur ; les détails restent unis pour garder du contraste.
			case CAMO -> {
				if (material == Material.DETAIL) {
					yield base;
				}
				float patch = noise(px * 0.22F, py * 0.30F, seed);
				yield Math.round(base * (patch > 0.58F ? 0.42F : patch > 0.42F ? 0.70F : 1.0F));
			}
		};
	}

	/** Bruit doux entre 0 et 1. */
	private static float noise(float px, float py, float seed) {
		int ix = (int) Math.floor(px);
		int iy = (int) Math.floor(py);
		float fx = px - ix;
		float fy = py - iy;
		float top = hash(ix, iy, seed) * (1 - fx) + hash(ix + 1, iy, seed) * fx;
		float bottom = hash(ix, iy + 1, seed) * (1 - fx) + hash(ix + 1, iy + 1, seed) * fx;
		return top * (1 - fy) + bottom * fy;
	}

	private static float hash(int ix, int iy, float seed) {
		int n = ix * 374761393 + iy * 668265263 + (int) (seed * 1000) * 1274126177;
		n = (n ^ n >>> 13) * 1274126177;
		return ((n ^ n >>> 16) & 0xFFFF) / 65535.0F;
	}
}
