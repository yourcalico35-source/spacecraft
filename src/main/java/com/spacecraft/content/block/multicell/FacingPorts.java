package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Ports dessinés d'un bloc d'une case orienté par {@code SEBlock#FACING} (MULTICELL_DESIGN, décision 4, « blocs d'une case
 * refaits ») : faces du <b>modèle</b> (avant = nord) qui portent un port de convoyeur, et leur image dans la grille pour chacune
 * des 24 orientations (face et roulis, FACING_ROLL_DESIGN), par la rotation de l'orientation (donc exactement comme le modèle
 * tourné ; au roulis 0, {@link FacingRotation}). Un bloc refait redéfinit {@code connectsConveyor} par
 * {@link #connects(BlockState, Direction)} ; un bloc pas encore refait ne change pas.
 */
public final class FacingPorts {
	/** Masque (bits {@code Direction#ordinal}) des faces de la grille reliées, par orientation ({@code ShapeOrientation#ordinal}). */
	private final int[] masks = new int[ShapeOrientation.values().length];
	private final int modelMask;

	private FacingPorts(int modelMask) {
		this.modelMask = modelMask;
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			int mask = 0;
			for (Direction face : Direction.values()) {
				if ((modelMask & 1 << face.ordinal()) != 0) {
					mask |= 1 << orientation.rotation().apply(face).ordinal();
				}
			}
			masks[orientation.ordinal()] = mask;
		}
	}

	/** Ports sur les faces {@code faces} du modèle (avant = nord). */
	public static FacingPorts of(Direction... faces) {
		int mask = 0;
		for (Direction face : faces) {
			mask |= 1 << face.ordinal();
		}
		return new FacingPorts(mask);
	}

	/** Le bloc d'état {@code state} (face, et roulis s'il en porte un) se relie-t-il par la face {@code side} de la grille ? */
	public boolean connects(BlockState state, Direction side) {
		return connects(FacingRollBlock.orientation(state), side);
	}

	/** Le bloc d'orientation {@code orientation} se relie-t-il par la face {@code side} de la grille ? */
	public boolean connects(ShapeOrientation orientation, Direction side) {
		return (masks[orientation.ordinal()] & 1 << side.ordinal()) != 0;
	}

	/** Le bloc dont l'avant regarde {@code facing}, au roulis 0, se relie-t-il par la face {@code side} de la grille ? */
	public boolean connects(Direction facing, Direction side) {
		return connects(FacingRoll.orientation(facing, 0), side);
	}

	/** Faces de la grille reliées pour l'orientation {@code orientation} (bits {@code Direction#ordinal}). */
	public int mask(ShapeOrientation orientation) {
		return masks[orientation.ordinal()];
	}

	/** Faces de la grille reliées pour l'avant {@code facing}, au roulis 0 (bits {@code Direction#ordinal}). */
	public int mask(Direction facing) {
		return mask(FacingRoll.orientation(facing, 0));
	}

	/** Faces du modèle (bits {@code Direction#ordinal}). */
	public int modelMask() {
		return modelMask;
	}

	@Override
	public String toString() {
		return "FacingPorts" + Arrays.stream(Direction.values()).filter(d -> (modelMask & 1 << d.ordinal()) != 0).toList();
	}
}
