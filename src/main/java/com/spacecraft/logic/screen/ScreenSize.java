package com.spacecraft.logic.screen;

import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Taille d'un écran (SCREENS_DESIGN §2) : son empreinte, sa définition, et la surface de sa dalle en points de police. Un pixel de
 * modèle fait {@value #POINTS_PER_PIXEL} points, soit 96 points par bloc, l'échelle des panneaux vanilla ; le cadre prend un pixel de
 * chaque côté. Une ligne de taille n occupe n rangées de {@value #ROW} points.
 */
public enum ScreenSize {
	SMALL(1, 1, MultiCellSpecs.SCREEN_1X1, BlockDefinitions.SCREEN_1X1),
	WIDE(2, 1, MultiCellSpecs.SCREEN_2X1, BlockDefinitions.SCREEN_2X1),
	LARGE(3, 2, MultiCellSpecs.SCREEN_3X2, BlockDefinitions.SCREEN_3X2);

	/** Points de police par bloc. */
	public static final int POINTS_PER_BLOCK = 96;
	private static final int POINTS_PER_PIXEL = POINTS_PER_BLOCK / 16;
	/** Hauteur d'une rangée, en points de police. */
	public static final int ROW = 10;

	private final int width;
	private final int height;
	private final MultiCellSpec spec;
	private final BlockDefinitions.LogicDefinition definition;

	ScreenSize(int wide, int high, MultiCellSpec spec, BlockDefinitions.LogicDefinition definition) {
		this.width = (16 * wide - 2) * POINTS_PER_PIXEL;
		this.height = (16 * high - 2) * POINTS_PER_PIXEL;
		this.spec = spec;
		this.definition = definition;
	}

	/** Largeur de la dalle, en points de police. */
	public int width() {
		return width;
	}

	/** Hauteur de la dalle, en points de police. */
	public int height() {
		return height;
	}

	/** Rangées de texte : la capacité que voit un programme. */
	public int rows() {
		return height / ROW;
	}

	public MultiCellSpec spec() {
		return spec;
	}

	public BlockDefinitions.LogicDefinition definition() {
		return definition;
	}
}
