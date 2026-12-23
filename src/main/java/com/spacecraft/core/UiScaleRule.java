package com.spacecraft.core;

import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Règle de l'échelle des interfaces du mod ({@code ModUiScale} côté client) : choix du joueur, borne de la fenêtre et panneau
 * trop grand. Logique pure (JUnit), sans accès à la fenêtre : le client passe ses mesures. Une échelle est le nombre de pixels
 * de l'écran par pixel d'interface, comme l'option « Échelle de l'interface » de Minecraft.
 */
public final class UiScaleRule {
	/** Choix par défaut : l'échelle de Minecraft, quelle qu'elle soit. */
	public static final int SAME_AS_MINECRAFT = 0;

	private UiScaleRule() {
	}

	/** Choix lu dans le fichier des réglages : entier positif, sinon {@link #SAME_AS_MINECRAFT} (absent, négatif, illisible). */
	public static int parse(@Nullable String text) {
		if (text == null) {
			return SAME_AS_MINECRAFT;
		}
		try {
			return Math.max(SAME_AS_MINECRAFT, Integer.parseInt(text.trim()));
		} catch (NumberFormatException e) {
			return SAME_AS_MINECRAFT;
		}
	}

	/**
	 * Échelle voulue par le choix : celle de Minecraft ({@code minecraft}), ou le nombre choisi, ramené par {@code bounded} à ce que
	 * la fenêtre permet ({@code Window#calculateScale} : 320 × 240 pixels d'interface au moins, échelle paire en police Unicode).
	 * Le choix lui-même n'est pas changé : il reprend effet dans une fenêtre plus grande.
	 */
	public static int chosen(int choice, int minecraft, IntUnaryOperator bounded) {
		return choice <= SAME_AS_MINECRAFT ? minecraft : bounded.applyAsInt(choice);
	}

	/**
	 * La plus grande échelle, {@code scale} au plus, à laquelle un panneau de {@code panelWidth} × {@code panelHeight} pixels
	 * d'interface tient en entier dans la fenêtre ({@code windowWidth} × {@code windowHeight} pixels de l'écran). Police Unicode
	 * ({@code evenOnly}) : échelles paires seulement, comme Minecraft. Si même la plus petite ne suffit pas, c'est elle.
	 */
	public static int fit(int scale, int windowWidth, int windowHeight, boolean evenOnly, int panelWidth, int panelHeight) {
		int step = evenOnly ? 2 : 1;
		int fitted = scale;
		while (fitted - step >= step && ((long) panelWidth * fitted > windowWidth || (long) panelHeight * fitted > windowHeight)) {
			fitted -= step;
		}
		return fitted;
	}

	/**
	 * Longueur de {@code pixels} pixels d'interface à l'échelle {@code from}, en pixels d'interface à l'échelle {@code to}, arrondie
	 * au-dessus : la place réservée à un élément du jeu lui suffit toujours.
	 */
	public static int convert(int pixels, int from, int to) {
		return from == to ? pixels : Math.ceilDiv(pixels * from, to);
	}
}
