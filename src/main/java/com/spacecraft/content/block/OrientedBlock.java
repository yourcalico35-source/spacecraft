package com.spacecraft.content.block;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc orienté parmi les 24 rotations axiales ({@link ShapeOrientation}), dont certaines peuvent être équivalentes et ramenées à
 * un représentant canonique (ARMOR_SHAPES_DESIGN, décision 2 ; HANGAR_SHUTTER_DESIGN, décision 4) : formes d'armure, porte de
 * hangar à caisson et son rideau ; sans équivalences, blocs à empreinte (MULTICELL_DESIGN), blocs à face et roulis
 * ({@link FacingRollBlock}, FACING_ROLL_DESIGN) et panneaux solaires ({@code SolarPanelBlock}, face active = image du dessus, même
 * document, annexe « Panneaux solaires »). Tous les chemins de l'outil de construction à 24 orientations passent par cette interface :
 * touches de rotation à la Space Engineers, pipette, sélection, rotation des vaisseaux (désassemblage, fusion) et des plans.
 */
public interface OrientedBlock {
	/** Orientation (canonique) de l'état. */
	ShapeOrientation orientationOf(BlockState state);

	/** Représentant canonique de la classe d'orientations équivalentes de {@code orientation} pour ce bloc. */
	ShapeOrientation canonicalOrientation(ShapeOrientation orientation);

	/** Même état à l'orientation {@code orientation}, ramenée à son représentant canonique (palier et autres propriétés gardés). */
	BlockState oriented(BlockState state, ShapeOrientation orientation);

	/** État tourné par une rotation axiale (désassemblage, fusion, plans), palier et autres propriétés gardés, orientation canonique. */
	BlockState rotated(BlockState state, AxisRotation rotation);

	/** Même état à son orientation canonique ({@code /setblock} peut poser une orientation équivalente). */
	default BlockState canonical(BlockState state) {
		return oriented(state, orientationOf(state));
	}
}
