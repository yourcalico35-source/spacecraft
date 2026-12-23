package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.grid.GridContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Recopie d'un <b>état visible</b> (MULTICELL_DESIGN, décision 6 ; GUIDE §7.4) de la block entity vers l'état de son bloc, modèle
 * commun des blocs à état (batteries : {@code charge} ; réacteurs : {@code active} ; à venir : connecteur).
 *
 * <ul>
 *   <li><b>Demande</b> ({@link #invalidate}) : la valeur vient d'être fixée d'un coup (pose d'un objet qui la porte, valeur imposée,
 *       chargement) ; elle est revue <b>au tick suivant</b>, sans hystérésis ({@link #takeRequest}).</li>
 *   <li><b>Battement</b> ({@link #periodic}) : une valeur qui dérive en continu (la charge sous le réseau) n'est revue que toutes les
 *       {@code interval} ticks, avec une hystérésis propre au bloc autour de ses seuils : l'état ne clignote pas.</li>
 *   <li><b>Écriture</b> ({@link #write}, {@link #writeCells}) : seulement si la valeur affichée change, avec {@link #FLAGS} (clients
 *       prévenus, forme connue : ni voisins prévenus ni formes voisines recalculées ; la forme d'un état visible ne change pas).</li>
 * </ul>
 */
public final class VisualStateSync {
	/** Drapeaux d'écriture d'un état visible : clients prévenus, forme connue. */
	public static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

	private final int interval;
	/** Demande en attente ; vraie à la création (block entity posée ou chargée). */
	private boolean requested = true;

	public VisualStateSync(int interval) {
		if (interval < 1) {
			throw new IllegalArgumentException("intervalle de recopie < 1 : " + interval);
		}
		this.interval = interval;
	}

	/** La valeur vient d'être fixée d'un coup : à revoir au tick suivant, sans hystérésis. */
	public void invalidate() {
		requested = true;
	}

	/** Demande en attente (consommée) : la valeur affichée est à revoir sans hystérésis. */
	public boolean takeRequest() {
		boolean was = requested;
		requested = false;
		return was;
	}

	/** Tick de battement : la valeur affichée est à revoir (avec hystérésis). */
	public boolean periodic(long gameTime) {
		return gameTime % interval == 0;
	}

	/** Écrit {@code value} dans l'état du bloc en {@code gridPos} s'il porte la propriété et en diffère ; vrai si écrit. */
	public static <T extends Comparable<T>> boolean write(GridContext context, BlockPos gridPos, BlockState state, Property<T> property, T value) {
		if (!state.hasProperty(property) || state.getValue(property).equals(value)) {
			return false;
		}
		context.setBlockState(gridPos, state.setValue(property, value), FLAGS);
		return true;
	}

	/**
	 * Écrit {@code value} sur les seules cases <b>visuelles</b> ({@link MultiCellSpec#visualCell}) du bloc à empreinte dont la case
	 * principale est en {@code mainGridPos} (état {@code mainState}), dans l'ordre des indices ; vrai si au moins une case a été écrite.
	 * Les cases <b>non visuelles</b> sont ramenées au repos (valeur de {@code defaultBlockState()}) si elles en diffèrent : une case
	 * principale relue d'une ancienne sauvegarde ({@code active=true} d'un réacteur d'une case) ou des cases secondaires posées
	 * d'après une case principale qui portait une autre valeur (projection) ne restent pas figées, et la valeur ne dépend que de
	 * l'indice de la case. Une case est sautée si elle n'est pas chargée ({@link GridContext#isLoaded} : bloc à cheval sur deux
	 * chunks), si elle manque (bloc relu d'une ancienne sauvegarde en case principale seule) ou si elle n'est pas la case attendue de
	 * ce bloc (autre bloc, autre orientation, autre indice) ; chaque case n'est écrite que si sa valeur diffère ({@link #write}). Le
	 * battement de la block entity rattrape une case sautée. Un bloc d'une case (ou qui n'est pas à empreinte) : {@link #write} sur
	 * sa seule case.
	 */
	public static <T extends Comparable<T>> boolean writeCells(GridContext context, BlockPos mainGridPos, BlockState mainState, Property<T> property,
		T value) {
		if (!(mainState.getBlock() instanceof FootprintBlock block) || block.spec().footprint().single()) {
			return write(context, mainGridPos, mainState, property, value);
		}
		MultiCellSpec spec = block.spec();
		Footprint footprint = spec.footprint();
		ShapeOrientation orientation = FootprintBlock.orientation(mainState);
		BlockState rest = mainState.getBlock().defaultBlockState();
		T restValue = rest.hasProperty(property) ? rest.getValue(property) : value;
		int main = footprint.mainPart();
		boolean written = false;
		for (int part = 0; part < footprint.parts(); part++) {
			T wanted = spec.visualCell(part) ? value : restValue;
			if (part == main) {
				written |= write(context, mainGridPos, mainState, property, wanted);
				continue;
			}
			BlockPos cell = footprint.cell(mainGridPos, orientation, part);
			if (!context.isLoaded(cell)) {
				continue;
			}
			BlockState state = context.getBlockState(cell);
			if (block.isCell(state, orientation, part)) {
				written |= write(context, cell, state, property, wanted);
			}
		}
		return written;
	}
}
