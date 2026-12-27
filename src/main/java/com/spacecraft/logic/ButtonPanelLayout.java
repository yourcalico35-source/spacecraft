package com.spacecraft.logic;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Disposition des boutons du panneau sur sa face avant, calquée sur le modèle rendu (logique pure, testée en JUnit contre le
 * blockstate généré et la rotation vanilla des modèles). « Texture » : le dessin de la face avant (16 × 16 pixels, origine en haut à
 * gauche, vue de face ; touches du modèle en relief {@code template_button_panel_000}) : quatre boutons carrés de {@value #BUTTON_PX} pixels, coins
 * haut-gauche en (3, 3), (9, 3), (3, 9) et (9, 9) : 0 en haut à gauche, 1 en haut à droite, 2 en bas à gauche, 3 en bas à
 * droite. Un point ne désigne un bouton que sur la face avant (à {@value #DEPTH_TOLERANCE} bloc près) et dans le carré du
 * bouton élargi de {@value #MARGIN_PX} pixel : le liseré du panneau et la séparation entre les boutons ne désignent rien.
 *
 * <p>Repère de la texture dans la grille : celui du modèle orientable tourné par le blockstate (datagen, {@code FACING_ROLL} :
 * face et roulis ; au roulis 0, nord tel quel, sud {@code y = 180}, ouest {@code y = 270}, est {@code y = 90}, bas {@code x = 90},
 * haut {@code x = 270}), c'est-à-dire {@link FaceFrame} : droite de la texture = image de l'ouest du modèle, haut = image de son
 * haut. Au roulis 0, la face vers le haut a le haut de la texture au sud et sa droite à l'ouest.
 */
public final class ButtonPanelLayout {
	public static final int BUTTONS = 4;
	/** Côté d'un bouton, en pixels de texture. */
	public static final int BUTTON_PX = 4;
	/** Marge accordée autour de chaque bouton, en pixels de texture (la séparation de 2 pixels garde 1 pixel neutre). */
	public static final double MARGIN_PX = 0.5;
	/** Écart admis entre le point et le plan de la face avant, en blocs. */
	public static final double DEPTH_TOLERANCE = 0.02;
	/** Coins haut-gauche des boutons, en pixels de texture (u, v). */
	private static final int[][] CORNERS = {{3, 3}, {9, 3}, {3, 9}, {9, 9}};

	private ButtonPanelLayout() {
	}

	/** Direction de grille vers laquelle croît le {@code u} de la texture de face avant (sa droite, vue de face). */
	public static Direction textureRight(ShapeOrientation orientation) {
		return FaceFrame.right(orientation);
	}

	/** Direction de grille du haut de la texture de face avant ({@code v} décroissant). */
	public static Direction textureUp(ShapeOrientation orientation) {
		return FaceFrame.up(orientation);
	}

	/** {@link #textureRight(ShapeOrientation)} de la face {@code facing} au roulis 0. */
	public static Direction textureRight(Direction facing) {
		return textureRight(FacingRoll.orientation(facing, 0));
	}

	/** {@link #textureUp(ShapeOrientation)} de la face {@code facing} au roulis 0. */
	public static Direction textureUp(Direction facing) {
		return textureUp(FacingRoll.orientation(facing, 0));
	}

	/**
	 * Bouton (0 à 3) sous le point {@code (x, y, z)}, relatif au coin minimal du bloc (repère de la grille : monde, ou local à
	 * bord d'un vaisseau) ; −1 si le point n'est pas sur la face avant du panneau d'orientation {@code orientation} ou tombe hors
	 * des boutons.
	 */
	public static int buttonAt(ShapeOrientation orientation, double x, double y, double z) {
		if (Math.abs(FaceFrame.component(orientation.north(), x, y, z) - 1.0) > DEPTH_TOLERANCE) {
			return -1;
		}
		double u = 16.0 * FaceFrame.component(textureRight(orientation), x, y, z);
		double v = 16.0 * (1.0 - FaceFrame.component(textureUp(orientation), x, y, z));
		return buttonAtPixel(u, v);
	}

	/** {@link #buttonAt(ShapeOrientation, double, double, double)} d'un panneau tourné vers {@code facing}, au roulis 0. */
	public static int buttonAt(Direction facing, double x, double y, double z) {
		return buttonAt(FacingRoll.orientation(facing, 0), x, y, z);
	}

	/** Bouton sous le pixel {@code (u, v)} de la texture (0 à 16, origine en haut à gauche), ou −1. */
	public static int buttonAtPixel(double u, double v) {
		double size = BUTTON_PX + 2.0 * MARGIN_PX;
		for (int button = 0; button < BUTTONS; button++) {
			double u0 = CORNERS[button][0] - MARGIN_PX;
			double v0 = CORNERS[button][1] - MARGIN_PX;
			if (u >= u0 && u < u0 + size && v >= v0 && v < v0 + size) {
				return button;
			}
		}
		return -1;
	}

	/** Centre du bouton {@code button} en pixels de texture ({@code u}, {@code v}). */
	public static double[] centerPixel(int button) {
		return new double[] {CORNERS[button][0] + BUTTON_PX / 2.0, CORNERS[button][1] + BUTTON_PX / 2.0};
	}

	/** Point de la face avant d'un panneau d'orientation {@code orientation} sous le pixel {@code (u, v)} de sa texture, relatif au coin minimal du bloc. */
	public static Vec3 pointAt(ShapeOrientation orientation, double u, double v) {
		Vec3 right = textureRight(orientation).getUnitVec3();
		Vec3 up = textureUp(orientation).getUnitVec3();
		return new Vec3(0.5, 0.5, 0.5).add(orientation.north().getUnitVec3().scale(0.5)).add(right.scale(u / 16.0 - 0.5))
			.add(up.scale(0.5 - v / 16.0));
	}

	/** {@link #pointAt(ShapeOrientation, double, double)} d'un panneau tourné vers {@code facing}, au roulis 0. */
	public static Vec3 pointAt(Direction facing, double u, double v) {
		return pointAt(FacingRoll.orientation(facing, 0), u, v);
	}
}
