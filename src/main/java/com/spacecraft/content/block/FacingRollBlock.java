package com.spacecraft.content.block;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc à face avant et roulis (FACING_ROLL_DESIGN) : {@link SEBlock#FACING} (image du nord du modèle) et {@link SEBlock#ROLL}
 * (quarts de tour autour de la face) donnent l'une des 24 orientations ({@link FacingRoll}). Un {@link OrientedBlock} sans
 * représentants canoniques (comme les blocs à empreinte) : tous les chemins à 24 orientations s'appliquent (touches de rotation de
 * l'outil, pipette, sélection, rotation des vaisseaux au désassemblage et à la fusion, plans).
 *
 * <p>Compatibilité : un état d'avant le roulis (propriété absente) est relu au roulis 0, l'état par défaut, dont le rendu est
 * exactement celui du dispatch {@code FACING} d'avant.
 *
 * <p>Repère du bloc : celui du modèle tourné par l'orientation ({@code orientation(state).rotation()}) : avant = image du nord,
 * haut = image du haut, droite vue de face = image de l'ouest ({@code FaceFrame}).
 */
public interface FacingRollBlock extends OrientedBlock {
	@Override
	default ShapeOrientation orientationOf(BlockState state) {
		return orientation(state);
	}

	/** Aucune symétrie : chaque orientation est son propre représentant. */
	@Override
	default ShapeOrientation canonicalOrientation(ShapeOrientation orientation) {
		return orientation;
	}

	/** Même état à l'orientation donnée : seules la face et le roulis changent. */
	@Override
	default BlockState oriented(BlockState state, ShapeOrientation orientation) {
		return withOrientation(state, orientation);
	}

	/** Rotation d'un bloc posé (désassemblage, fusion, plans) : orientation composée, autres propriétés gardées. */
	@Override
	default BlockState rotated(BlockState state, AxisRotation rotation) {
		return oriented(state, orientationOf(state).then(rotation));
	}

	/**
	 * Miroir vanilla (gabarits de structure) : avant et haut du modèle passés au miroir, la droite s'en déduit (l'orientation reste une
	 * rotation). Pour une face horizontale au roulis 0, c'est le résultat d'avant (face miroir, haut en haut).
	 */
	default BlockState mirrored(BlockState state, Mirror mirror) {
		if (mirror == Mirror.NONE) {
			return state;
		}
		ShapeOrientation orientation = orientationOf(state);
		return oriented(state, ShapeOrientation.fromBaseAndBack(mirror.mirror(orientation.up()).getOpposite(), mirror.mirror(orientation.north())));
	}

	/**
	 * Face avant de la pose automatique (main, outil de construction, monde et bord) : vers le joueur, selon la direction la plus proche
	 * de son regard (vers le haut s'il vise le sol). Un bloc à socle la garde horizontale ({@code LogicBlock}).
	 */
	default Direction autoFront(BlockPlaceContext context) {
		return context.getNearestLookingDirection().getOpposite();
	}

	/**
	 * Orientation de la pose automatique de face avant {@code front} pour un joueur qui regarde vers {@code horizontal} (direction
	 * horizontale du regard, locale à bord) : par défaut {@link FacingRoll#placement} (haut du modèle droit dans la vue). Un bloc peut
	 * choisir un autre roulis pour cette face (tourelle : canon au repos dans le sens du regard).
	 */
	default ShapeOrientation autoOrientation(Direction front, Direction horizontal) {
		return FacingRoll.placement(front, horizontal);
	}

	// --- Aides de repère -----------------------------------------------------------------------------------------

	/** Orientation d'un état (face {@link SEBlock#facing}, roulis 0 si l'état n'en porte pas) ; bloc à empreinte : la sienne. */
	static ShapeOrientation orientation(BlockState state) {
		if (state.getBlock() instanceof FootprintBlock) {
			return FootprintBlock.orientation(state);
		}
		return FacingRoll.orientation(SEBlock.facing(state), state.hasProperty(SEBlock.ROLL) ? state.getValue(SEBlock.ROLL) : 0);
	}

	/** Roulis d'un état (0 s'il n'en porte pas) ; bloc à empreinte : celui de son orientation. */
	static int roll(BlockState state) {
		if (state.getBlock() instanceof FootprintBlock) {
			return FacingRoll.roll(FootprintBlock.orientation(state));
		}
		return state.hasProperty(SEBlock.ROLL) ? state.getValue(SEBlock.ROLL) : 0;
	}

	/** Même état à l'orientation {@code orientation} (face et roulis). */
	static BlockState withOrientation(BlockState state, ShapeOrientation orientation) {
		return state.setValue(SEBlock.FACING, orientation.north()).setValue(SEBlock.ROLL, FacingRoll.roll(orientation));
	}

	/**
	 * Pose automatique de face avant {@code front} : orientation {@link #autoOrientation} du bloc de {@code state} (un bloc à face et
	 * roulis) pour la direction horizontale du regard du contexte (main, outil, dans le monde ou à bord).
	 */
	static BlockState placed(BlockState state, Direction front, BlockPlaceContext context) {
		return withOrientation(state, ((FacingRollBlock) state.getBlock()).autoOrientation(front, context.getHorizontalDirection()));
	}
}
