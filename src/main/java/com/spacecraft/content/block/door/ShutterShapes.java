package com.spacecraft.content.block.door;

import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Formes du rideau de la porte de hangar à caisson (HANGAR_SHUTTER_DESIGN, décision 1), précalculées une fois par orientation :
 * <ul>
 *   <li><b>collision</b> : le panneau entier, épais de 4/16 (de 6 à 10 seizièmes) sur l'axe de la normale et plein sur les deux
 *       autres, <b>une seule instance par orientation</b> pour les quatre avancements ({@code extent}) : à bord, la coque d'un
 *       vaisseau n'est invalidée que lorsqu'une case apparaît ou disparaît (les formes y sont comparées par identité) ;</li>
 *   <li><b>contour</b> : la partie déjà déroulée, depuis le côté du caisson sur {@code extent × 4/16} le long de la sortie.</li>
 * </ul>
 * La collision sert aussi au test d'obstruction d'une case avant de la poser.
 */
public final class ShutterShapes {
	/** Épaisseur du panneau : de {@value #PANEL_MIN} à {@value #PANEL_MAX} seizièmes sur l'axe de la normale. */
	public static final int PANEL_MIN = 6;
	public static final int PANEL_MAX = 10;
	/** Quarts de case par case du rideau (propriété {@code extent} de 1 à 4). */
	public static final int QUARTERS = 4;
	private static final Map<ShutterOrientation, VoxelShape> COLLISION = new EnumMap<>(ShutterOrientation.class);
	private static final Map<ShutterOrientation, VoxelShape[]> OUTLINE = new EnumMap<>(ShutterOrientation.class);

	static {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			COLLISION.put(orientation, panel(orientation, QUARTERS));
			VoxelShape[] outlines = new VoxelShape[QUARTERS];
			for (int extent = 1; extent <= QUARTERS; extent++) {
				outlines[extent - 1] = extent == QUARTERS ? COLLISION.get(orientation) : panel(orientation, extent);
			}
			OUTLINE.put(orientation, outlines);
		}
	}

	private ShutterShapes() {
	}

	/** Collision d'une case du rideau, quel que soit son avancement (même instance pour une orientation donnée). */
	public static VoxelShape collision(ShutterOrientation orientation) {
		return COLLISION.get(orientation);
	}

	/** Contour d'une case du rideau à l'avancement {@code extent} (1 à 4 quarts, borné). */
	public static VoxelShape outline(ShutterOrientation orientation, int extent) {
		return OUTLINE.get(orientation)[Math.clamp(extent, 1, QUARTERS) - 1];
	}

	/** Panneau déroulé sur {@code extent} quarts depuis le côté du caisson (opposé à la sortie). */
	private static VoxelShape panel(ShutterOrientation orientation, int extent) {
		double[] min = new double[3];
		double[] max = {1.0, 1.0, 1.0};
		int normal = orientation.normal().ordinal();
		min[normal] = PANEL_MIN / 16.0;
		max[normal] = PANEL_MAX / 16.0;
		Direction exit = orientation.exit();
		int along = exit.getAxis().ordinal();
		double length = extent / (double) QUARTERS;
		if (exit.getAxisDirection() == Direction.AxisDirection.POSITIVE) {
			// Caisson du côté négatif : le rideau part de 0.
			max[along] = length;
		} else {
			min[along] = 1.0 - length;
		}
		return Shapes.box(min[0], min[1], min[2], max[0], max[1], max[2]);
	}
}
