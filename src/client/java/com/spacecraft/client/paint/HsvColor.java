package com.spacecraft.client.paint;

import net.minecraft.util.Mth;

/**
 * Couleur en teinte, saturation et luminosité (chacune de 0 à 1), pour l'écran du pistolet à peinture. L'écran la garde à côté de la
 * couleur 0xRRGGBB : un gris n'a pas de teinte et un noir pas de saturation, elles se perdraient à chaque passage par ces couleurs.
 */
public record HsvColor(float hue, float saturation, float value) {
	public static final HsvColor BLACK = new HsvColor(0F, 0F, 0F);

	public HsvColor {
		hue = Mth.positiveModulo(hue, 1F);
		saturation = Math.clamp(saturation, 0F, 1F);
		value = Math.clamp(value, 0F, 1F);
	}

	/** Couleur 0xRRGGBB convertie ; la teinte d'un gris et la saturation d'un noir sont reprises de {@code previous}. */
	public static HsvColor of(int rgb, HsvColor previous) {
		int red = rgb >> 16 & 0xFF;
		int green = rgb >> 8 & 0xFF;
		int blue = rgb & 0xFF;
		int max = Math.max(red, Math.max(green, blue));
		int range = max - Math.min(red, Math.min(green, blue));
		float hue = previous.hue();
		if (range > 0) {
			float sector = max == red ? (float) (green - blue) / range
				: max == green ? 2F + (float) (blue - red) / range
				: 4F + (float) (red - green) / range;
			hue = sector / 6F;
		}
		return new HsvColor(hue, max == 0 ? previous.saturation() : (float) range / max, max / 255F);
	}

	/** Couleur 0xRRGGBB. */
	public int rgb() {
		return channel(5F) << 16 | channel(3F) << 8 | channel(1F);
	}

	/** Composante de 0 à 255 ; {@code offset} : 5 pour le rouge, 3 pour le vert, 1 pour le bleu. */
	private int channel(float offset) {
		float position = (offset + hue * 6F) % 6F;
		float drop = Math.clamp(Math.min(position, 4F - position), 0F, 1F);
		return Math.round(255F * value * (1F - saturation * drop));
	}
}
