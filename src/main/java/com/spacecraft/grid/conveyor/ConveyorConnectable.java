package com.spacecraft.grid.conveyor;

import com.spacecraft.grid.construction.BuildStage;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc qui fait partie d'un réseau de convoyeurs : tubes, jonctions, conteneurs et machines.
 * Deux blocs adjacents d'une même grille sont reliés si chacun se connecte par la face commune
 * ({@link #linked}) ; un bloc orienté peut fermer certaines faces (bouche d'une arme, port d'un connecteur…).
 */
public interface ConveyorConnectable {
	default boolean connectsConveyor(BlockState state, Direction side) {
		return true;
	}

	/**
	 * Comme {@link #connectsConveyor}, en connaissant l'état du voisin {@code neighbour} de la face {@code side} : un bloc de plusieurs
	 * cases ne relie une face interne qu'à la case attendue de son propre bloc (MULTICELL_DESIGN, décision 4). Défaut : la face seule.
	 */
	default boolean connectsConveyorTo(BlockState state, Direction side, BlockState neighbour) {
		return connectsConveyor(state, side);
	}

	/**
	 * Frontière de réseau (trieur de convoyeurs) : le bloc se relie à ses voisins ({@link #linked} inchangé, les tubes gardent leurs
	 * bras vers ses ports) mais n'appartient à aucun réseau. Les constructeurs de réseaux ne le parcourent pas : ses côtés forment
	 * des réseaux distincts, que seuls franchissent les objets qu'il fait passer lui-même et ceux qu'une file de fabrication demande
	 * ({@link ConveyorGate}) ; ni gaz, ni autre tirage d'une machine. Défaut : faux.
	 */
	default boolean isConveyorBoundary(BlockState state) {
		return false;
	}

	/** Le bloc de {@code state} est-il un convoyeur frontière ({@link #isConveyorBoundary}) ? */
	static boolean isBoundary(BlockState state) {
		return state.getBlock() instanceof ConveyorConnectable connectable && connectable.isConveyorBoundary(state);
	}

	/**
	 * Changement d'état sans effet sur le réseau de convoyeurs : même bloc et, pour un convoyeur, même aptitude (palier fonctionnel ou
	 * non : un convoyeur en squelette coupe le réseau) et mêmes faces reliées dans les six directions. C'est le cas d'un état visible
	 * (cœur d'un réacteur, jauge d'une batterie) : ni réseau à refaire ni tube voisin à recalculer. Un bloc qui n'est pas un convoyeur
	 * n'a, à bloc égal, aucun effet sur le réseau.
	 */
	static boolean keepsConnections(BlockState previous, BlockState state) {
		if (previous.getBlock() != state.getBlock()) {
			return false;
		}
		if (!(state.getBlock() instanceof ConveyorConnectable connectable)) {
			return true;
		}
		if (BuildStage.isOperational(previous) != BuildStage.isOperational(state)) {
			return false;
		}
		for (Direction side : Direction.values()) {
			if (connectable.connectsConveyor(previous, side) != connectable.connectsConveyor(state, side)) {
				return false;
			}
		}
		return true;
	}

	static boolean connects(BlockState state, Direction side) {
		return state.getBlock() instanceof ConveyorConnectable connectable && connectable.connectsConveyor(state, side);
	}

	private static boolean connects(BlockState state, Direction side, BlockState neighbour) {
		return state.getBlock() instanceof ConveyorConnectable connectable && connectable.connectsConveyorTo(state, side, neighbour);
	}

	/**
	 * Liaison de réseau entre {@code state} et son voisin {@code neighbour} par la face {@code side} (vue de {@code state}) :
	 * chacun a un accès de convoyeur sur la face commune. C'est la seule règle : les réseaux des grilles du monde et des
	 * vaisseaux sont construits avec elle, et un tube montre un bras vers une face si et seulement si elle y est vraie
	 * ({@code ConveyorTubeBlock}). Seule exception : un bloc frontière ({@link #isConveyorBoundary}, trieur) est relié à ses voisins
	 * mais n'entre dans aucun réseau, ce qui sépare ses deux côtés.
	 */
	static boolean linked(BlockState state, Direction side, BlockState neighbour) {
		return connects(state, side, neighbour) && connects(neighbour, side.getOpposite(), state);
	}
}
