package com.spacecraft.paint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Réglage d'un pistolet à peinture, gardé sur l'objet ({@code ModDataComponents.PAINT_GUN}) : couleur et finition, couleur secondaire (à
 * échanger avec la première dans l'écran), et gomme, qui retire la peinture sans perdre la couleur choisie. Toujours valide : couleurs
 * ramenées à 0xRRGGBB, finition inconnue ramenée à {@link PaintFinish#STANDARD}.
 */
public record PaintGunSettings(int color, PaintFinish finish, int secondary, boolean eraser) {
	/** Pistolet neuf : rouge et blanc des teintures vanilla. */
	public static final PaintGunSettings DEFAULT = new PaintGunSettings(0xB02E26, PaintFinish.STANDARD, 0xF9FFFE, false);

	public static final Codec<PaintGunSettings> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.INT.optionalFieldOf("color", DEFAULT.color()).forGetter(PaintGunSettings::color),
		PaintFinish.CODEC.optionalFieldOf("finish", DEFAULT.finish()).forGetter(PaintGunSettings::finish),
		Codec.INT.optionalFieldOf("secondary", DEFAULT.secondary()).forGetter(PaintGunSettings::secondary),
		Codec.BOOL.optionalFieldOf("eraser", false).forGetter(PaintGunSettings::eraser)
	).apply(i, PaintGunSettings::new));

	public static final StreamCodec<ByteBuf, PaintGunSettings> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.INT, PaintGunSettings::color,
		ByteBufCodecs.VAR_INT.map(PaintFinish::byIndex, PaintFinish::ordinal), PaintGunSettings::finish,
		ByteBufCodecs.INT, PaintGunSettings::secondary,
		ByteBufCodecs.BOOL, PaintGunSettings::eraser,
		PaintGunSettings::new);

	public PaintGunSettings {
		color &= 0xFFFFFF;
		secondary &= 0xFFFFFF;
	}

	/** Peinture à poser ({@link Paint}) ; {@link Paint#NONE} pour la gomme. */
	public int paint() {
		return eraser ? Paint.NONE : Paint.of(color, finish);
	}

	/** Même pistolet réglé sur cette peinture ; un bloc non peint donne la gomme. */
	public PaintGunSettings with(int paint) {
		return Paint.isPainted(paint) ? new PaintGunSettings(Paint.rgb(paint), Paint.finish(paint), secondary, false)
			: new PaintGunSettings(color, finish, secondary, true);
	}

	/** « #B02E26, Chrome », « Gomme ». */
	public Component describe() {
		return describe(paint());
	}

	public static Component describe(int paint) {
		return Paint.isPainted(paint) ? Component.translatable("paint.spacecraft.description", Paint.hex(Paint.rgb(paint)), Paint.finish(paint).displayName())
			: Component.translatable("paint.spacecraft.eraser");
	}
}
